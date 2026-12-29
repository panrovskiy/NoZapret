package com.example.nozapret.core

import android.app.Application
import android.util.Log
import com.example.nozapret.MainViewModel
import com.example.nozapret.core.AppLogger
import com.example.nozapret.data.DataStoreManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.time.Duration.Companion.milliseconds

class StrategyTester(private val application: Application) {
    private val TAG = "StrategyTester"
    
    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val _isTesting = MutableStateFlow(false)
    val isTesting = _isTesting.asStateFlow()

    private val proxy = ByeDpiProxy()
    private val dnsCache = ConcurrentHashMap<String, String>()

    private fun isPortAvailable(port: Int): Boolean {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress("127.0.0.1", port), 100)
                false // If connect succeeds, port is NOT available
            }
        } catch (_: Exception) {
            true // If connect fails, port is likely available
        }
    }

    suspend fun testStrategy(
        strategyName: String,
        bypassedSites: List<String>,
        customArgs: String,
        enableQuic: Boolean = true,
        effectiveDns: String = "1.1.1.1",
        onResult: (String, MainViewModel.TlsTestResult, Int, Int, Int) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        if (strategyName == "None") {
            return@withContext runDirectTest(bypassedSites, effectiveDns, onResult)
        }

        val sitesToTest = bypassedSites.filter { it.isNotBlank() && !it.contains("/") }
        if (sitesToTest.isEmpty()) {
            Log.w(TAG, "No sites to test for $strategyName")
            return@withContext true
        }

        val dataStoreManager = DataStoreManager(application)
        val prefs = dataStoreManager.getAllSettings().first()

        val mapJsonStr = prefs[DataStoreManager.STRATEGY_FAKE_SNI_MAP]
        val strategyFakeSniMap = mutableMapOf<String, String>()
        if (!mapJsonStr.isNullOrBlank()) {
            try {
                val obj = JSONObject(mapJsonStr)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val valStr = obj.getString(key)
                    if (valStr.isNotBlank()) strategyFakeSniMap[key] = valStr
                }
            } catch (_: Exception) {}
        }

        val fakeSniPool = prefs[DataStoreManager.FAKE_SNI_POOL]?.toList() ?: listOf("google.com", "yandex.ru")

        val resolvedFakeSni = Config.resolveFakeSni(strategyName, strategyFakeSniMap, fakeSniPool)

        val customStrategiesJson = prefs[DataStoreManager.CUSTOM_STRATEGIES_JSON]
        val parsedCustomStrats = mutableListOf<Config.CustomStrategy>()
        if (!customStrategiesJson.isNullOrBlank()) {
            try {
                val arr = JSONArray(customStrategiesJson)
                for (i in 0 until arr.length()) {
                    try {
                        val obj = arr.getJSONObject(i)
                        val id = obj.optString("id", "")
                        val name = obj.optString("name", "")
                        val description = obj.optString("description", "")
                        val backend = obj.optString("backend", "ByeDPI")
                        val userArgs = obj.optString("userArgs", "")
                        val fakeSni = if (!obj.isNull("fakeSni")) obj.optString("fakeSni", "").trim().ifEmpty { null } else null
                        val customDns = if (!obj.isNull("customDns")) obj.optString("customDns", "").trim().ifEmpty { null } else null
                        val category = obj.optString("category", "User Custom")
                        val createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                        val updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())

                        parsedCustomStrats.add(
                            Config.CustomStrategy(
                                id = id,
                                name = name,
                                description = description,
                                backend = backend,
                                userArgs = userArgs,
                                fakeSni = fakeSni,
                                customDns = customDns,
                                category = category,
                                createdAt = createdAt,
                                updatedAt = updatedAt
                            )
                        )
                    } catch (_: Exception) {}
                }
            } catch (_: Exception) {}
        }

        val enableYoutubeWs = prefs[DataStoreManager.ENABLE_YOUTUBE_WS] ?: true

        val strategyArgs = try {
            Config.getStrategyArgs(strategyName, customArgs, resolvedFakeSni, enableQuic, parsedCustomStrats, enableYoutubeWs)
        } catch (e: Exception) {
            AppLogger.e("TEST", "[TEST] Failed to generate args for $strategyName: ${e.message}")
            return@withContext false
        }

        val validation = Config.validateStrategyArgs(strategyArgs)
        if (validation.isFailure) {
            AppLogger.e("TEST", "[TEST] Validation failed for $strategyName: ${validation.exceptionOrNull()?.message}")
            return@withContext false
        }

        var isFree = isPortAvailable(1081)
        var portAttempts = 0
        while (!isFree && portAttempts < 20) {
            if (proxy.isRunning()) {
                proxy.forceClose()
            }
            delay(100.milliseconds)
            isFree = isPortAvailable(1081)
            portAttempts++
        }
        if (!isFree) {
            AppLogger.e("TEST", "[TEST] Port 1081 is permanently in use for $strategyName")
            return@withContext false
        }

        _isTesting.value = true
        val total = sitesToTest.size
        val testedCount = AtomicInteger(0)
        val successCount = AtomicInteger(0)

        val startTime = System.currentTimeMillis()
        try {
            val hostlistFile = File(application.cacheDir, "test_hostlist.txt")
            hostlistFile.writeText(sitesToTest.joinToString("\n"))

            val finalArgs = mutableListOf("byedpi", "-i", "127.0.0.1", "-p", "1081", "-x", "1")
            val enableIpv6 = try {
                DataStoreManager(application).getAllSettings().first()[DataStoreManager.ENABLE_IPV6] ?: false
            } catch (_: Exception) { false }
            if (!enableIpv6) {
                finalArgs.add("-X")
            }
            finalArgs.add("--hosts")
            finalArgs.add(hostlistFile.absolutePath)
            finalArgs.addAll(strategyArgs)

            AppLogger.d("TEST", "[PERF] Starting test proxy for $strategyName")
            
            if (proxy.isRunning()) {
                proxy.forceClose()
                delay(100.milliseconds)
            }

            supervisorScope {
                var proxyJob: Job? = null
                val proxyStartTime = System.currentTimeMillis()
                try {
                    proxyJob = launch(Dispatchers.IO) {
                        try {
                            val res = proxy.start(finalArgs.toTypedArray())
                            AppLogger.d("TEST", "[TEST] Test proxy for $strategyName exited with code $res")
                        } catch (e: Exception) {
                            if (e !is CancellationException) {
                                AppLogger.e("TEST", "[TEST] Exception in test proxy for $strategyName", e)
                            }
                        }
                    }

                    // Wait for proxy to be ready using fast 15ms polling
                    var ready = false
                    val deadline = System.currentTimeMillis() + 1500
                    while (!ready && System.currentTimeMillis() < deadline && isActive) {
                        if (proxy.isRunning()) {
                            try {
                                Socket().use { s ->
                                    s.connect(InetSocketAddress("127.0.0.1", 1081), 50)
                                    ready = true
                                }
                            } catch (_: Exception) {
                                delay(15.milliseconds)
                            }
                        } else {
                            delay(15.milliseconds)
                        }
                    }
                    AppLogger.d("TEST", "[PERF] Proxy ready in ${System.currentTimeMillis() - proxyStartTime}ms")

                    if (!ready || !isActive) {
                        AppLogger.e("TEST", "[TEST] Proxy failed to start or job cancelled for $strategyName")
                        return@supervisorScope false
                    }

                    val strategyClient = okHttpClient.newBuilder()
                        .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", 1081)))
                        .connectTimeout(2500, TimeUnit.MILLISECONDS)
                        .readTimeout(2500, TimeUnit.MILLISECONDS)
                        .build()

                    val checksStartTime = System.currentTimeMillis()
                    val dnsDeferred = async { performAllDnsDiagnostics(effectiveDns) }
                    val semaphore = Semaphore(8) // Bounded concurrency

                    coroutineScope {
                        sitesToTest.forEach { site ->
                            launch {
                                semaphore.acquire()
                                try {
                                    if (!isActive) return@launch
                                    val result = try {
                                        performCombinedCheck(site, false, strategyClient) { partialRes ->
                                            if (isActive) {
                                                onResult(site, partialRes, successCount.get(), testedCount.get(), total)
                                            }
                                        }
                                    } catch (e: Exception) {
                                        if (e is CancellationException) throw e
                                        AppLogger.w("TEST", "Check failed for $site: ${e.message}")
                                        MainViewModel.TlsTestResult(
                                            success = false,
                                            error = "Check crashed: ${e.message}",
                                            httpCheck = MainViewModel.CheckDetail(MainViewModel.CheckState.FAILED, error = e.message),
                                            tls12Check = MainViewModel.CheckDetail(MainViewModel.CheckState.FAILED, error = e.message),
                                            tls13Check = MainViewModel.CheckDetail(MainViewModel.CheckState.FAILED, error = e.message)
                                        )
                                    }

                                    if (isActive) {
                                        val currentTested = testedCount.incrementAndGet()
                                        if (result.success) successCount.incrementAndGet()
                                        val dnsResults = try { dnsDeferred.await() } catch (_: Exception) { emptyList() }
                                        val resultWithDns = result.copy(dnsResults = dnsResults)
                                        onResult(site, resultWithDns, successCount.get(), currentTested, total)
                                    }
                                } finally {
                                    semaphore.release()
                                }
                            }
                        }
                    }

                    AppLogger.d("TEST", "[PERF] All checks for $strategyName finished in ${System.currentTimeMillis() - checksStartTime}ms")
                    true
                } finally {
                    withContext(NonCancellable) {
                        proxy.stop()
                        try {
                            withTimeout(2000.milliseconds) {
                                proxyJob?.join()
                            }
                        } catch (_: Exception) {
                            proxy.forceClose()
                            try {
                                withTimeout(1000.milliseconds) {
                                    proxyJob?.join()
                                }
                            } catch (_: Exception) {}
                        }
                        proxy.cleanup()

                        var releaseWait = 0
                        while ((proxy.isRunning() || !isPortAvailable(1081)) && releaseWait < 20) {
                            delay(50.milliseconds)
                            releaseWait++
                        }
                        AppLogger.d("TEST", "[PERF] Cleanup finished for $strategyName. Total strategy time: ${System.currentTimeMillis() - startTime}ms")
                    }
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "[TEST] Test failed for $strategyName", e)
            false
        } finally {
            _isTesting.value = false
            Log.d(TAG, "[CLEANUP] Test state reset for $strategyName")
        }
    }

    private suspend fun runDirectTest(
        bypassedSites: List<String>,
        effectiveDns: String = "1.1.1.1",
        onResult: (String, MainViewModel.TlsTestResult, Int, Int, Int) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        val sitesToTest = bypassedSites.filter { it.isNotBlank() && !it.contains("/") }
        if (sitesToTest.isEmpty()) return@withContext true

        val total = sitesToTest.size
        val testedCount = AtomicInteger(0)
        val successCount = AtomicInteger(0)
        val dnsDeferred = async { performAllDnsDiagnostics(effectiveDns) }
        val semaphore = Semaphore(10) // More concurrency for direct tests

        coroutineScope {
            sitesToTest.forEach { site ->
                launch {
                    semaphore.acquire()
                    try {
                        if (!isActive) return@launch
                        val result = try {
                            performCombinedCheck(site, true) { partialRes ->
                                if (isActive) {
                                    onResult(site, partialRes, successCount.get(), testedCount.get(), total)
                                }
                            }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            AppLogger.w("TEST", "Direct check failed for $site: ${e.message}")
                            MainViewModel.TlsTestResult(
                                success = false,
                                error = "Direct check crashed: ${e.message}",
                                httpCheck = MainViewModel.CheckDetail(MainViewModel.CheckState.FAILED, error = e.message),
                                tls12Check = MainViewModel.CheckDetail(MainViewModel.CheckState.FAILED, error = e.message),
                                tls13Check = MainViewModel.CheckDetail(MainViewModel.CheckState.FAILED, error = e.message)
                            )
                        }
                        if (isActive) {
                            val currentTested = testedCount.incrementAndGet()
                            if (result.success) successCount.incrementAndGet()
                            val dnsResults = try { dnsDeferred.await() } catch (_: Exception) { emptyList() }
                            val resultWithDns = result.copy(dnsResults = dnsResults)
                            onResult(site, resultWithDns, successCount.get(), currentTested, total)
                        }
                    } finally {
                        semaphore.release()
                    }
                }
            }
        }
        true
    }

    private suspend fun performCombinedCheck(
        domain: String,
        direct: Boolean,
        client: OkHttpClient? = null,
        onProgress: ((MainViewModel.TlsTestResult) -> Unit)? = null
    ): MainViewModel.TlsTestResult = coroutineScope {
        onProgress?.invoke(
            MainViewModel.TlsTestResult(
                success = false,
                httpCheck = MainViewModel.CheckDetail(MainViewModel.CheckState.RUNNING),
                tls12Check = MainViewModel.CheckDetail(MainViewModel.CheckState.RUNNING),
                tls13Check = MainViewModel.CheckDetail(MainViewModel.CheckState.RUNNING)
            )
        )

        val httpDeferred = async { checkHttp(domain, direct, client) }
        val tls12Deferred = async { checkTls12(domain, direct) }
        val tls13Deferred = async { checkTls13(domain, direct) }

        val httpRes = httpDeferred.await()
        val tls12Res = tls12Deferred.await()
        val tls13Res = tls13Deferred.await()

        val isHttpSuccess = httpRes.state == MainViewModel.CheckState.PASSED
        val isTls12Success = tls12Res.state == MainViewModel.CheckState.PASSED
        val isTls13Success = tls13Res.state == MainViewModel.CheckState.PASSED

        val overallSuccess = isHttpSuccess || isTls12Success || isTls13Success

        val validPings = listOfNotNull(tls13Res.durationMs, tls12Res.durationMs, httpRes.durationMs)
        val bestPing = validPings.minOrNull()

        val negotiatedProtocol = when {
            isTls13Success -> "TLSv1.3"
            isTls12Success -> "TLSv1.2"
            else -> null
        }

        val overallError = if (!overallSuccess) {
            httpRes.error ?: tls13Res.error ?: tls12Res.error
        } else null

        MainViewModel.TlsTestResult(
            success = overallSuccess,
            ping = bestPing,
            protocol = negotiatedProtocol,
            cipherSuite = if (isTls13Success) "TLS_AES_256_GCM_SHA384" else if (isTls12Success) "ECDHE-ECDSA-AES128-GCM-SHA256" else null,
            error = overallError,
            httpSuccess = isHttpSuccess,
            httpError = httpRes.error,
            httpCheck = httpRes,
            tls12Check = tls12Res,
            tls13Check = tls13Res
        )
    }

    private suspend fun checkTls12(domain: String, direct: Boolean): MainViewModel.CheckDetail = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        var rawSocket: Socket? = null
        var sslSocket: SSLSocket? = null
        try {
            val proxyAddr = if (direct) Proxy.NO_PROXY else Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", 1081))
            rawSocket = Socket(proxyAddr)
            
            val targetAddr = if (direct) {
                val ip = dnsCache.getOrPut(domain) { InetAddress.getByName(domain).hostAddress!! }
                InetSocketAddress(ip, 443)
            } else {
                InetSocketAddress.createUnresolved(domain, 443)
            }

            rawSocket.connect(targetAddr, 2500)
            rawSocket.soTimeout = 2500
            
            val sslSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
            sslSocket = sslSocketFactory.createSocket(rawSocket, domain, 443, true) as SSLSocket
            sslSocket.enabledProtocols = arrayOf("TLSv1.2")
            
            sslSocket.startHandshake()
            val duration = System.currentTimeMillis() - start
            val session = sslSocket.session
            if (session.protocol == "TLSv1.2") {
                MainViewModel.CheckDetail(
                    state = MainViewModel.CheckState.PASSED,
                    durationMs = duration
                )
            } else {
                MainViewModel.CheckDetail(
                    state = MainViewModel.CheckState.UNSUPPORTED,
                    durationMs = duration,
                    error = "Protocol: ${session.protocol}"
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            val duration = System.currentTimeMillis() - start
            val msg = e.message ?: "TLS 1.2 handshake failed"
            val isUnsupported = msg.contains("protocol", ignoreCase = true) ||
                                msg.contains("handshake_failure", ignoreCase = true) ||
                                msg.contains("cipher", ignoreCase = true) ||
                                msg.contains("unsupported", ignoreCase = true) ||
                                msg.contains("version", ignoreCase = true)
            val state = if (isUnsupported) MainViewModel.CheckState.UNSUPPORTED else MainViewModel.CheckState.FAILED
            MainViewModel.CheckDetail(state = state, durationMs = duration, error = msg)
        } finally {
            try { sslSocket?.close() } catch (_: Exception) {}
            try { rawSocket?.close() } catch (_: Exception) {}
        }
    }

    private suspend fun checkTls13(domain: String, direct: Boolean): MainViewModel.CheckDetail = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        var rawSocket: Socket? = null
        var sslSocket: SSLSocket? = null
        try {
            val proxyAddr = if (direct) Proxy.NO_PROXY else Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", 1081))
            rawSocket = Socket(proxyAddr)
            
            val targetAddr = if (direct) {
                val ip = dnsCache.getOrPut(domain) { InetAddress.getByName(domain).hostAddress!! }
                InetSocketAddress(ip, 443)
            } else {
                InetSocketAddress.createUnresolved(domain, 443)
            }

            rawSocket.connect(targetAddr, 2500)
            rawSocket.soTimeout = 2500
            
            val sslSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
            sslSocket = sslSocketFactory.createSocket(rawSocket, domain, 443, true) as SSLSocket
            sslSocket.enabledProtocols = arrayOf("TLSv1.3")
            
            sslSocket.startHandshake()
            val duration = System.currentTimeMillis() - start
            val session = sslSocket.session
            if (session.protocol == "TLSv1.3") {
                MainViewModel.CheckDetail(
                    state = MainViewModel.CheckState.PASSED,
                    durationMs = duration
                )
            } else {
                MainViewModel.CheckDetail(
                    state = MainViewModel.CheckState.UNSUPPORTED,
                    durationMs = duration,
                    error = "Protocol: ${session.protocol}"
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            val duration = System.currentTimeMillis() - start
            val msg = e.message ?: "TLS 1.3 handshake failed"
            val isUnsupported = msg.contains("protocol", ignoreCase = true) ||
                                msg.contains("handshake_failure", ignoreCase = true) ||
                                msg.contains("cipher", ignoreCase = true) ||
                                msg.contains("unsupported", ignoreCase = true) ||
                                msg.contains("version", ignoreCase = true)
            val state = if (isUnsupported) MainViewModel.CheckState.UNSUPPORTED else MainViewModel.CheckState.FAILED
            MainViewModel.CheckDetail(state = state, durationMs = duration, error = msg)
        } finally {
            try { sslSocket?.close() } catch (_: Exception) {}
            try { rawSocket?.close() } catch (_: Exception) {}
        }
    }

    private suspend fun checkHttp(
        domain: String,
        direct: Boolean,
        strategyClient: OkHttpClient? = null
    ): MainViewModel.CheckDetail = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val baseClient = if (direct) {
                okHttpClient.newBuilder()
                    .connectTimeout(2500, TimeUnit.MILLISECONDS)
                    .readTimeout(2500, TimeUnit.MILLISECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build()
            } else {
                (strategyClient ?: okHttpClient).newBuilder()
                    .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", 1081)))
                    .connectTimeout(2500, TimeUnit.MILLISECONDS)
                    .readTimeout(2500, TimeUnit.MILLISECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build()
            }

            val isMediaDomain = domain.contains("googlevideo") || domain.contains("gvt1") || domain.contains("discord.media")
            val schemes = if (isMediaDomain) listOf("https") else listOf("https", "http")

            var lastErr: String? = null
            for (scheme in schemes) {
                try {
                    val reqBuilder = Request.Builder()
                        .url("$scheme://$domain")
                        .header("User-Agent", "Mozilla/5.0 (Android 14)")
                        .header("Connection", "close")

                    if (isMediaDomain) {
                        reqBuilder.header("Range", "bytes=0-1023")
                    }

                    baseClient.newCall(reqBuilder.build()).execute().use { response ->
                        val duration = System.currentTimeMillis() - start
                        val isOk = response.isSuccessful || response.code == 206 || response.code in 200..499 || response.code == 520 || response.code == 522
                        if (isOk) {
                            return@withContext MainViewModel.CheckDetail(
                                state = MainViewModel.CheckState.PASSED,
                                durationMs = duration
                            )
                        } else {
                            lastErr = "HTTP ${response.code}"
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    lastErr = e.message ?: "HTTP failed"
                }
            }
            val duration = System.currentTimeMillis() - start
            MainViewModel.CheckDetail(
                state = MainViewModel.CheckState.FAILED,
                durationMs = duration,
                error = lastErr ?: "HTTP check failed"
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            val duration = System.currentTimeMillis() - start
            MainViewModel.CheckDetail(
                state = MainViewModel.CheckState.FAILED,
                durationMs = duration,
                error = e.message ?: "HTTP check error"
            )
        }
    }

    suspend fun performAllDnsDiagnostics(effectiveDns: String): List<DnsTestResult> = coroutineScope {
        val endpoints = mutableListOf(
            "Quad9 Primary" to "9.9.9.9",
            "Quad9 Backup" to "149.112.112.112",
            "Cloudflare Primary" to "1.1.1.1",
            "Cloudflare Backup" to "1.0.0.1",
            "Google Primary" to "8.8.8.8",
            "Google Backup" to "8.8.4.4"
        )
        val trimmedEffective = effectiveDns.trim()
        if (trimmedEffective.isNotEmpty() && !endpoints.any { it.second == trimmedEffective }) {
            endpoints.add("Effective DNS ($trimmedEffective)" to trimmedEffective)
        }

        val deferreds = endpoints.map { (name, ip) ->
            async { performRawDnsQuery(name, ip) }
        }
        deferreds.awaitAll()
    }

    private suspend fun performRawDnsQuery(name: String, endpointStr: String, timeoutMs: Int = 3000): DnsTestResult = withContext(Dispatchers.IO) {
        val endpointRes = Config.parseDnsEndpoint(endpointStr)
        if (endpointRes.isFailure) {
            return@withContext DnsTestResult(name = name, ip = endpointStr, success = false, error = endpointRes.exceptionOrNull()?.message ?: "Invalid endpoint")
        }
        val endpoint = endpointRes.getOrThrow()

        val randomId = (System.currentTimeMillis().toInt() and 0xFFFF)
        val domain = "wikipedia.org"
        val queryBytes = buildDnsQueryBytes(randomId, domain)

        when (endpoint.transport) {
            Config.DnsTransportType.DOH -> {
                try {
                    val startNano = System.nanoTime()
                    val dohUrl = if (endpoint.rawInput.startsWith("http")) endpoint.rawInput else "https://${endpoint.hostOrIp}${endpoint.dohPath}"
                    val mediaType = "application/dns-message".toMediaTypeOrNull()
                    val requestBody = queryBytes.toRequestBody(mediaType)
                    val request = Request.Builder()
                        .url(dohUrl)
                        .post(requestBody)
                        .header("Accept", "application/dns-message")
                        .build()

                    val client = okHttpClient.newBuilder()
                        .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                        .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                        .build()

                    client.newCall(request).execute().use { response ->
                        val latencyMs = (System.nanoTime() - startNano) / 1_000_000
                        if (response.isSuccessful) {
                            val bodyBytes = response.body.bytes()
                            if (bodyBytes.size >= 12) {
                                return@withContext DnsTestResult(
                                    name = name,
                                    ip = endpoint.hostOrIp,
                                    success = true,
                                    pingMs = maxOf(1L, latencyMs),
                                    transport = "DoH"
                                )
                            }
                        }
                        DnsTestResult(name = name, ip = endpoint.hostOrIp, success = false, error = "DoH HTTP ${response.code}", transport = "DoH")
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    DnsTestResult(name = name, ip = endpoint.hostOrIp, success = false, error = e.message ?: "DoH Failed", transport = "DoH")
                }
            }
            Config.DnsTransportType.DOT, Config.DnsTransportType.DOQ -> {
                var rawSocket: Socket? = null
                var sslSocket: SSLSocket? = null
                try {
                    val startNano = System.nanoTime()
                    val resolvedIp = InetAddress.getByName(endpoint.hostOrIp).hostAddress!!
                    rawSocket = Socket()
                    rawSocket.connect(InetSocketAddress(resolvedIp, endpoint.port), timeoutMs)
                    rawSocket.soTimeout = timeoutMs

                    val sslSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                    sslSocket = sslSocketFactory.createSocket(rawSocket, endpoint.hostOrIp, endpoint.port, true) as SSLSocket
                    sslSocket.startHandshake()

                    // Send TCP length-prefixed DNS query
                    val out = sslSocket.outputStream
                    out.write((queryBytes.size shr 8) and 0xFF)
                    out.write(queryBytes.size and 0xFF)
                    out.write(queryBytes)
                    out.flush()

                    val input = sslSocket.inputStream
                    val lenHigh = input.read()
                    val lenLow = input.read()
                    val respLen = (lenHigh shl 8) or lenLow
                    val latencyMs = (System.nanoTime() - startNano) / 1_000_000

                    if (respLen >= 12) {
                        val respBuf = ByteArray(respLen)
                        var read = 0
                        while (read < respLen) {
                            val r = input.read(respBuf, read, respLen - read)
                            if (r <= 0) break
                            read += r
                        }
                        if (read >= 12) {
                            return@withContext DnsTestResult(
                                name = name,
                                ip = endpoint.hostOrIp,
                                success = true,
                                pingMs = maxOf(1L, latencyMs),
                                transport = "DoT"
                            )
                        }
                    }
                    DnsTestResult(name = name, ip = endpoint.hostOrIp, success = false, error = "DoT Handshake/Query Failed", transport = "DoT")
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    DnsTestResult(name = name, ip = endpoint.hostOrIp, success = false, error = e.message ?: "DoT Timeout", transport = "DoT")
                } finally {
                    try { sslSocket?.close() } catch (_: Exception) {}
                    try { rawSocket?.close() } catch (_: Exception) {}
                }
            }
            Config.DnsTransportType.PLAIN -> {
                var socket: DatagramSocket? = null
                try {
                    socket = DatagramSocket()
                    socket.soTimeout = timeoutMs

                    val startNano = System.nanoTime()
                    val targetAddr = InetAddress.getByName(endpoint.hostOrIp)
                    val sendPacket = DatagramPacket(queryBytes, queryBytes.size, targetAddr, endpoint.port)
                    socket.send(sendPacket)

                    val receiveBuf = ByteArray(512)
                    val receivePacket = DatagramPacket(receiveBuf, receiveBuf.size)
                    socket.receive(receivePacket)

                    val latencyMs = (System.nanoTime() - startNano) / 1_000_000

                    if (receivePacket.length >= 12) {
                        val respId = ((receiveBuf[0].toInt() and 0xFF) shl 8) or (receiveBuf[1].toInt() and 0xFF)
                        val flags = ((receiveBuf[2].toInt() and 0xFF) shl 8) or (receiveBuf[3].toInt() and 0xFF)
                        val isResponse = (flags and 0x8000) != 0
                        val rcode = flags and 0x000F

                        if (respId == randomId && isResponse && (rcode == 0 || rcode == 3)) {
                            return@withContext DnsTestResult(
                                name = name,
                                ip = endpoint.hostOrIp,
                                success = true,
                                pingMs = maxOf(1L, latencyMs),
                                transport = "Plain"
                            )
                        }
                    }

                    DnsTestResult(name = name, ip = endpoint.hostOrIp, success = false, error = "Invalid DNS response", transport = "Plain")
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    DnsTestResult(name = name, ip = endpoint.hostOrIp, success = false, error = e.message ?: "DNS Timeout", transport = "Plain")
                } finally {
                    try { socket?.close() } catch (_: Exception) {}
                }
            }
        }
    }

    private fun buildDnsQueryBytes(id: Int, domain: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((id shr 8) and 0xFF)
        out.write(id and 0xFF)
        out.write(0x01)
        out.write(0x00)
        out.write(0x00)
        out.write(0x01)
        out.write(0x00)
        out.write(0x00)
        out.write(0x00)
        out.write(0x00)
        out.write(0x00)
        out.write(0x00)

        for (label in domain.split(".")) {
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0x00)

        out.write(0x00)
        out.write(0x01)
        out.write(0x00)
        out.write(0x01)

        return out.toByteArray()
    }
}

data class DnsTestResult(
    val name: String,
    val ip: String,
    val success: Boolean,
    val pingMs: Long? = null,
    val error: String? = null,
    val transport: String? = null
)

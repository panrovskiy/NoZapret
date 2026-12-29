package com.example.nozapret.services

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.nozapret.MainActivity
import com.example.nozapret.R
import com.example.nozapret.core.AppLogger
import com.example.nozapret.core.ByeDpiProxy
import com.example.nozapret.core.Config
import com.example.nozapret.core.HevSocks5Tunnel
import com.example.nozapret.data.DataStoreManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

class DpiVpnService : VpnService() {

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.Main + serviceJob)
    
    private var vpnInterface: ParcelFileDescriptor? = null
    private val proxy = ByeDpiProxy()
    private val tunnel = HevSocks5Tunnel()
    private var vpnWorkJob: Job? = null
    private var healthCheckJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val vpnLock = Mutex()
    private val isStopping = AtomicBoolean(false)

    private var lastStrategy: String? = null
    private var lastArgs: String? = null
    private var lastBypassedSites: ArrayList<String>? = null
    private var lastEnableYoutubeWs: Boolean? = null
    private var lastEnableQuic: Boolean? = null
    private var lastEnableIpv6: Boolean? = null
    private var lastDnsServer: String? = null
    private var lastProxyHost: String? = null
    private var lastProxyPort: Int? = null
    private var lastRunMode: String? = null

    private val queryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_QUERY_STATUS) {
                updateVpnState(isRunning, isPaused, isConnecting, isDisconnecting, isError, startTime)
            }
        }
    }

    data class VpnState(
        val isRunning: Boolean = false,
        val isPaused: Boolean = false,
        val isConnecting: Boolean = false,
        val isDisconnecting: Boolean = false,
        val isError: Boolean = false,
        val startTime: Long = 0L,
        val strategy: String? = null
    )

    companion object {
        const val ACTION_START = "ACTION_START"
        const val ACTION_STOP = "ACTION_STOP"
        const val ACTION_PAUSE = "ACTION_PAUSE"
        const val ACTION_RESUME = "ACTION_RESUME"
        const val ACTION_REAPPLY_CONFIG = "ACTION_REAPPLY_CONFIG"
        const val ACTION_VPN_STATE_CHANGED = "com.example.nozapret.VPN_STATE"
        const val EXTRA_IS_RUNNING = "running"
        const val EXTRA_IS_PAUSED = "paused"
        const val EXTRA_IS_CONNECTING = "connecting"
        const val EXTRA_IS_DISCONNECTING = "disconnecting"
        const val EXTRA_IS_ERROR = "error"
        const val EXTRA_START_TIME = "start_time"
        const val ACTION_QUERY_STATUS = "com.example.nozapret.QUERY_STATUS"

        @Volatile
        var isRunning = false
            private set
        @Volatile
        var isPaused = false
            private set
        @Volatile
        var isConnecting = false
            private set
        @Volatile
        var isDisconnecting = false
            private set
        @Volatile
        var isError = false
            private set
        @Volatile
        var startTime = 0L
            private set

        private val _vpnStateFlow = MutableStateFlow(VpnState())
        val vpnStateFlow = _vpnStateFlow.asStateFlow()
    }

    private external fun jniSetVpnService(vpnService: VpnService?)
    private external fun jniCleanup()

    private var activeSessionConfig: Config.SessionConfig? = null

    override fun onCreate() {
        super.onCreate()
        Log.d("DpiVpnService", "onCreate")
        createNotificationChannel()
        val filter = IntentFilter(ACTION_QUERY_STATUS)
        ContextCompat.registerReceiver(this, queryReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        Log.d("DpiVpnService", "onStartCommand: action=$action")
        
        when (action) {
            ACTION_START -> {
                val strategy = intent?.getStringExtra("strategy")
                val args = intent?.getStringExtra("args")
                val bypassedSites = intent?.getStringArrayListExtra("bypassedSites")

                handleStart(strategy, args, bypassedSites)
            }
            ACTION_REAPPLY_CONFIG -> {
                handleStart(null, null, null, isReapply = true)
            }
            ACTION_STOP -> {
                handleStop("Action Stop")
            }
            ACTION_PAUSE -> {
                pauseVpn()
            }
            ACTION_RESUME -> {
                resumeVpn()
            }
        }
        return START_STICKY
    }

    override fun onRevoke() {
        Log.w("DpiVpnService", "VPN permission revoked!")
        handleStop("Revoked")
        super.onRevoke()
    }

    private fun handleStart(strategy: String?, args: String?, bypassedSites: ArrayList<String>?, isReapply: Boolean = false) {
        isStopping.set(false)
        val notification = createNotification(getString(R.string.notification_connecting))
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notification)
        }

        serviceScope.launch {
            vpnLock.withLock {
                val dataStoreManager = DataStoreManager(applicationContext)
                val currentPrefs = dataStoreManager.getAllSettingsSnapshot()

                val newStrategy = strategy ?: lastStrategy ?: (currentPrefs[DataStoreManager.SELECTED_STRATEGY] as? String) ?: "Auto (Recommended)"
                val newArgs = args ?: lastArgs ?: (currentPrefs[DataStoreManager.CUSTOM_ARGS] as? String) ?: ""
                val newSites = bypassedSites ?: lastBypassedSites ?: ArrayList((currentPrefs[DataStoreManager.CUSTOM_HOST_LIST] as? String)?.split("\n")?.filter { it.isNotBlank() } ?: emptyList())

                val currentEnableYoutubeWs = (currentPrefs[DataStoreManager.ENABLE_YOUTUBE_WS] as? Boolean) ?: true
                val currentEnableQuic = (currentPrefs[DataStoreManager.ENABLE_QUIC] as? Boolean) ?: false
                val currentEnableIpv6 = (currentPrefs[DataStoreManager.ENABLE_IPV6] as? Boolean) ?: false
                val currentDnsServer = (currentPrefs[DataStoreManager.DNS_SERVER] as? String) ?: "1.1.1.1"
                val currentProxyHost = (currentPrefs[DataStoreManager.PROXY_HOST] as? String) ?: Config.DEFAULT_PROXY_HOST
                val currentProxyPort = ((currentPrefs[DataStoreManager.PROXY_PORT] as? String) ?: Config.DEFAULT_PROXY_PORT).toIntOrNull() ?: 1080
                val currentRunMode = (currentPrefs[DataStoreManager.RUN_MODE] as? String) ?: "VPN"
                val currentExcludeSelf = (currentPrefs[DataStoreManager.EXCLUDE_SELF] as? Boolean) ?: true
                val currentAllowedApps = (currentPrefs[DataStoreManager.ALLOWED_APPS] as? Set<*>)?.mapNotNull { it as? String } ?: emptyList()

                val targetConfig = Config.SessionConfig(
                    strategy = newStrategy,
                    customArgs = newArgs,
                    bypassedSites = newSites,
                    enableYoutubeWs = currentEnableYoutubeWs,
                    enableQuic = currentEnableQuic,
                    enableIpv6 = currentEnableIpv6,
                    dnsServer = currentDnsServer,
                    proxyHost = currentProxyHost,
                    proxyPort = currentProxyPort,
                    runMode = currentRunMode,
                    excludeSelf = currentExcludeSelf,
                    allowedApps = currentAllowedApps
                )

                val configChanged = isRunning && (activeSessionConfig != targetConfig || isError)

                if (isRunning && !isPaused && !configChanged && !isReapply) {
                    AppLogger.d("DpiVpnService", "VPN already running with active session snapshot")
                    updateVpnState(isRunning, isPaused, isConnecting, isDisconnecting, isError, startTime)
                    return@withLock
                }

                if (isRunning || isPaused || vpnInterface != null || proxy.isRunning() || tunnel.isRunning()) {
                    AppLogger.i("DpiVpnService", "[CONFIG] Restarting VPN engine for configuration re-apply / strategy change: $newStrategy")
                    stopVpnInternal("Strategy/Config change")
                }

                isError = false
                isConnecting = true
                updateVpnState(false, false, true, false, false, 0L)

                withContext(Dispatchers.IO) {
                    jniSetVpnService(this@DpiVpnService)
                }
                startVpnInternal(newStrategy, newArgs, newSites)
            }
        }
    }

    private suspend fun startVpnInternal(strategyIn: String?, argsIn: String?, bypassedSitesIn: ArrayList<String>?) = withContext(Dispatchers.IO) {
        val dataStoreManager = DataStoreManager(applicationContext)
        val prefs = dataStoreManager.getAllSettingsSnapshot()
        
        val runMode = (prefs[DataStoreManager.RUN_MODE] as? String) ?: "VPN"
        
        lastStrategy = strategyIn ?: (prefs[DataStoreManager.SELECTED_STRATEGY] as? String) ?: "Auto (Recommended)"
        lastArgs = argsIn ?: (prefs[DataStoreManager.CUSTOM_ARGS] as? String) ?: ""
        lastBypassedSites = bypassedSitesIn ?: ArrayList((prefs[DataStoreManager.CUSTOM_HOST_LIST] as? String)?.split("\n")?.filter { it.isNotBlank() } ?: emptyList())
        
        val mtu = 1400 
        val enableIpv6 = (prefs[DataStoreManager.ENABLE_IPV6] as? Boolean) ?: false
        val excludeSelf = (prefs[DataStoreManager.EXCLUDE_SELF] as? Boolean) ?: true
        
        val host = (prefs[DataStoreManager.PROXY_HOST] as? String) ?: Config.DEFAULT_PROXY_HOST
        val portStr = (prefs[DataStoreManager.PROXY_PORT] as? String) ?: Config.DEFAULT_PROXY_PORT
        val port = try { portStr.toInt() } catch(_: Exception) { 1080 }

        val enableQuic = (prefs[DataStoreManager.ENABLE_QUIC] as? Boolean) ?: false
        val globalDns = (prefs[DataStoreManager.DNS_SERVER] as? String) ?: "1.1.1.1"

        // Resolve Custom Strategy DNS Override if present
        val customStrategiesJson = prefs[DataStoreManager.CUSTOM_STRATEGIES_JSON] as? String
        var customDnsOverride: String? = null
        val parsedCustomStrategies = mutableListOf<Config.CustomStrategy>()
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

                        val strat = Config.CustomStrategy(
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
                        parsedCustomStrategies.add(strat)
                        if (strat.name == lastStrategy && !strat.customDns.isNullOrBlank()) {
                            customDnsOverride = strat.customDns.trim()
                        }
                    } catch (_: Exception) {}
                }
            } catch (_: Exception) {}
        }
        val effectiveDns = customDnsOverride ?: globalDns

        val mapJsonStr = prefs[DataStoreManager.STRATEGY_FAKE_SNI_MAP] as? String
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
        val fakeSniPool = (prefs[DataStoreManager.FAKE_SNI_POOL] as? Set<*>)?.mapNotNull { it as? String } ?: listOf("google.com", "yandex.ru")
        val enableYoutubeWs = (prefs[DataStoreManager.ENABLE_YOUTUBE_WS] as? Boolean) ?: true

        lastEnableYoutubeWs = enableYoutubeWs
        lastEnableQuic = enableQuic
        lastEnableIpv6 = enableIpv6
        lastDnsServer = effectiveDns
        lastProxyHost = host
        lastProxyPort = port
        lastRunMode = runMode

        val allowedAppsList = (prefs[DataStoreManager.ALLOWED_APPS] as? Set<*>)?.mapNotNull { it as? String } ?: emptyList()

        activeSessionConfig = Config.SessionConfig(
            strategy = lastStrategy!!,
            customArgs = lastArgs!!,
            bypassedSites = lastBypassedSites!!,
            enableYoutubeWs = enableYoutubeWs,
            enableQuic = enableQuic,
            enableIpv6 = enableIpv6,
            dnsServer = effectiveDns,
            proxyHost = host,
            proxyPort = port,
            runMode = runMode,
            excludeSelf = excludeSelf,
            allowedApps = allowedAppsList
        )

        val resolvedFakeSni = Config.resolveFakeSni(lastStrategy!!, strategyFakeSniMap, fakeSniPool)
        val strategyArgs = Config.getStrategyArgs(lastStrategy!!, lastArgs!!, resolvedFakeSni, enableQuic, parsedCustomStrategies, enableYoutubeWs)

        AppLogger.i("YT", "[YT][NETWORK] connection started. Strategy: $lastStrategy, Mode: $runMode, Resolved Fake SNI: $resolvedFakeSni, Effective DNS: $effectiveDns, QUIC Enabled: $enableQuic")
        AppLogger.i("FAKE_SNI", "[FAKE_SNI] resolved domain: $resolvedFakeSni")

        val resolvedDnsIp = try {
            val endpoint = Config.parseDnsEndpoint(effectiveDns).getOrNull()
            val hostOrIp = endpoint?.hostOrIp ?: effectiveDns
            val ipRes = Config.validateIpAddress(hostOrIp)
            if (ipRes.isSuccess && !ipRes.getOrNull().isNullOrBlank()) {
                ipRes.getOrNull()!!
            } else {
                InetAddress.getByName(hostOrIp).hostAddress ?: "1.1.1.1"
            }
        } catch (e: Exception) {
            AppLogger.w("VPN", "Failed to resolve DNS IP for $effectiveDns: ${e.message}", e)
            "1.1.1.1"
        }

        try {
            val powerManager = getSystemService(POWER_SERVICE) as? PowerManager
            if (powerManager != null && (wakeLock == null || wakeLock?.isHeld == false)) {
                if (checkSelfPermission(android.Manifest.permission.WAKE_LOCK) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NoZapret::VpnWakeLock").apply {
                        acquire(24 * 60 * 60 * 1000L)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("DpiVpnService", "Could not acquire WakeLock: ${e.message}")
        }

        try {
            var fd = -1
            if (runMode == "VPN") {
                val builder = Builder()
                    .setSession("NoZapret")
                    .setMtu(mtu)
                    .addAddress("10.1.1.1", 24)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer(resolvedDnsIp)

                if (enableIpv6) {
                    builder.addAddress("fd00::1", 128)
                    builder.addRoute("::", 0)
                }

                if (excludeSelf) {
                    builder.addDisallowedApplication(packageName)
                }

                val establishedInterface = builder.establish()
                if (establishedInterface == null) {
                    Log.e("DpiVpnService", "Failed to establish VPN interface")
                    isError = true
                    stopVpnAsync("Establish failed")
                    return@withContext
                }
                vpnInterface = establishedInterface
                fd = vpnInterface?.fd ?: -1
            } else {
                Log.d("DpiVpnService", "Starting in Proxy mode, skipping VPN interface")
            }
            
            val hostlistFile = File(cacheDir, "hostlist.txt")
            if (lastBypassedSites!!.isNotEmpty()) {
                hostlistFile.writeText(lastBypassedSites!!.joinToString("\n"))
            }

            vpnWorkJob = serviceScope.launch(Dispatchers.IO) {
                AppLogger.i("VPN", "Bypass Work Job started. Mode: $runMode, Strategy: $lastStrategy")
                
                val finalArgs = mutableListOf(
                    "byedpi",
                    "-i", host,
                    "-p", port.toString(),
                    "-x", "1",
                    "-P", "protect",
                    "-T", "10"
                )

                if (!enableIpv6) {
                    finalArgs.add("-X")
                }
                
                if (lastBypassedSites?.isNotEmpty() == true) {
                    finalArgs.add("-H")
                    finalArgs.add(hostlistFile.absolutePath)
                }
                
                finalArgs.addAll(strategyArgs)
                
                AppLogger.d("VPN", "[VPN] Final ByeDPI args: ${finalArgs.joinToString(" ")}")

                val proxyLaunch = launch {
                    val res = proxy.start(finalArgs.toTypedArray())
                    Log.d("DpiVpnService", "ByeDPI Proxy exited with code $res")
                    if (isRunning && !isPaused && !isStopping.get()) {
                        if (res != 0) isError = true
                        stopVpnAsync("Proxy exit")
                    }
                }
                
                val tunnelLaunch = launch {
                    if (!waitForProxy(host, port)) {
                        Log.e("DpiVpnService", "Proxy failed to start in time on $host:$port, aborting")
                        if (!isStopping.get()) {
                            isError = true
                            stopVpnAsync("Proxy timeout")
                        }
                        return@launch
                    }
                    
                    Log.d("DpiVpnService", "Proxy is ready on $host:$port")
                    
                    isRunning = true
                    isPaused = false
                    isConnecting = false
                    isError = false
                    startTime = System.currentTimeMillis()
                    
                    updateVpnState(true, false, false, false, false, startTime)
                    
                    val notificationText = if (runMode == "VPN") getString(R.string.notification_connected) else getString(R.string.run_mode_proxy)
                    updateNotification(notificationText)

                    if (runMode == "VPN") {
                        val configPath = createTunnelConfig(enableIpv6, host, port, resolvedDnsIp, enableQuic)
                        Log.d("DpiVpnService", "Starting tunnel with config: $configPath")
                        
                        startHealthCheck()
                        
                        val res = tunnel.start(configPath, fd)
                        Log.d("DpiVpnService", "HevSocks5Tunnel exited with code $res")
                        if (isRunning && !isPaused && !isStopping.get()) {
                            if (res != 0) isError = true
                            stopVpnAsync("Tunnel exit")
                        }
                    } else {
                        Log.d("DpiVpnService", "Proxy mode active, tunnel not started")
                        // In proxy mode, we just wait for proxyLaunch to finish
                    }
                }
                
                joinAll(proxyLaunch, tunnelLaunch)
            }
        } catch (e: Exception) {
            Log.e("DpiVpnService", "Error starting VPN/Proxy: ${e.message}")
            isError = true
            stopVpnAsync("Error: ${e.message}")
        }
    }

    private fun startHealthCheck() {
        healthCheckJob?.cancel()
        healthCheckJob = serviceScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(5000)
                if (isRunning && !isPaused && !isStopping.get()) {
                    val proxyAlive = proxy.isRunning()
                    val tunnelAlive = tunnel.isRunning()

                    if (!proxyAlive || !tunnelAlive) {
                        Log.w("DpiVpnService", "Health check failed: proxy=$proxyAlive, tunnel=$tunnelAlive")
                        isError = true
                        stopVpnAsync("Health check failure")
                        break
                    }

                    try {
                        val stats = tunnel.getDetailedStats()
                        AppLogger.d(
                            "VPN",
                            "[TRAFFIC] Rx: ${stats.rxBytes} B (${stats.rxPackets} pkts), Tx: ${stats.txBytes} B (${stats.txPackets} pkts), Active Sessions: ${stats.activeSessions} (Proxy: OK, Tunnel: OK)"
                        )
                    } catch (e: Exception) {
                        Log.w("DpiVpnService", "Error reading traffic stats: ${e.message}")
                    }
                }
            }
        }
    }

    private fun pauseVpn() {
        Log.d("DpiVpnService", "Pausing VPN")
        serviceScope.launch {
            vpnLock.withLock {
                isPaused = true
                isRunning = false
                isConnecting = false
                isDisconnecting = true
                updateVpnState(false, true, false, true, isError, startTime)
                
                healthCheckJob?.cancel()
                healthCheckJob = null
                
                vpnWorkJob?.cancel()
                vpnWorkJob = null
                
                withContext(Dispatchers.IO) {
                    tunnel.stop()
                    proxy.stop()
                    var wait = 0
                    while ((proxy.isRunning() || tunnel.isRunning()) && wait < 20) {
                        delay(100)
                        wait++
                    }
                }
                
                isDisconnecting = false
                updateNotification(getString(R.string.notification_paused))
                updateVpnState(false, true, false, false, isError, startTime)
            }
        }
    }

    private fun resumeVpn() {
        Log.d("DpiVpnService", "Resuming VPN")
        serviceScope.launch {
            vpnLock.withLock {
                if (isPaused) {
                    isPaused = false
                    isConnecting = true
                    updateVpnState(false, false, true, false, isError, startTime)
                    startVpnInternal(lastStrategy, lastArgs, lastBypassedSites)
                }
            }
        }
    }

    private suspend fun waitForProxy(host: String, port: Int): Boolean {
        var attempts = 100
        val startWait = System.currentTimeMillis()
        while (attempts-- > 0) {
            if (proxy.isRunning()) {
                try {
                    withContext(Dispatchers.IO) {
                        Socket().use { socket ->
                            socket.connect(InetSocketAddress(host, port), 200)
                        }
                    }
                    Log.d("DpiVpnService", "Proxy ready after ${System.currentTimeMillis() - startWait}ms")
                    return true
                } catch (e: Exception) {
                    if (attempts % 25 == 0) {
                        Log.d("DpiVpnService", "Waiting for proxy on $host:$port... (${e.message})")
                    }
                }
            }
            delay(20.milliseconds)
        }
        return false
    }

    private fun createTunnelConfig(enableIpv6: Boolean, proxyHost: String, proxyPort: Int, dnsServer: String, enableQuic: Boolean): String {
        val mtu = 1400
        val tunnelName = "tun0"
        val config = """
            tunnel:
              name: $tunnelName
              mtu: $mtu
              ipv4:
                address: 10.1.1.1
                gateway: 10.1.1.2
                netmask: 255.255.255.0
              ${if (enableIpv6) "ipv6:\n    address: fd00::1\n    gateway: fd00::2\n    prefix-length: 128" else ""}

            socks5:
              port: $proxyPort
              address: $proxyHost
              udp: udp

            misc:
              task-stack-size: 262144
              connect-timeout: 10000
              tcp-read-write-timeout: 120000
              udp-read-write-timeout: 60000
              tcp-buffer-size: 65536
              udp-recv-buffer-size: 524288
              max-session-count: 16384
              block-quic: ${!enableQuic}
              log-level: info
        """.trimIndent()

        val configFile = File(cacheDir, "tunnel.yaml")
        configFile.writeText(config)
        return configFile.absolutePath
    }

    private fun handleStop(reason: String) {
        serviceScope.launch {
            stopVpnAsync(reason)
        }
    }

    private suspend fun stopVpnInternal(reason: String) = withContext(Dispatchers.IO + NonCancellable) {
        Log.d("DpiVpnService", "stopVpnInternal: reason=$reason")
        isStopping.set(true)
        healthCheckJob?.cancel()
        healthCheckJob = null
        
        val jobToCancel = vpnWorkJob
        vpnWorkJob = null
        jobToCancel?.cancel()

        tunnel.stop()
        proxy.stop()
        
        var wait = 0
        while ((proxy.isRunning() || tunnel.isRunning()) && wait < 40) {
            delay(50.milliseconds)
            wait++
        }
        
        if (proxy.isRunning()) {
            Log.w("DpiVpnService", "Proxy still running, forcing close")
            proxy.forceClose()
        }

        jobToCancel?.join()
        
        jniSetVpnService(null)
        jniCleanup()
        proxy.cleanup()

        try {
            vpnInterface?.close()
        } catch (e: Exception) {
            Log.e("DpiVpnService", "Error closing vpnInterface: ${e.message}")
        }
        vpnInterface = null

        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {}
        wakeLock = null

        activeSessionConfig = null
        isRunning = false
        isPaused = false
        isConnecting = false
        isDisconnecting = false
    }

    private suspend fun stopVpnAsync(reason: String) {
        Log.d("DpiVpnService", "stopVpnAsync: reason=$reason")
        
        vpnLock.withLock {
            Log.d("DpiVpnService", "Stopping VPN... (Lock acquired, reason=$reason)")
            
            isDisconnecting = true
            updateVpnState(isRunning, isPaused, isConnecting, true, isError, startTime)
            
            stopVpnInternal(reason)

            updateVpnState(false, false, false, false, isError, 0L)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            isStopping.set(false)
            Log.d("DpiVpnService", "VPN Stopped.")
        }
    }

    private fun updateVpnState(running: Boolean, paused: Boolean, connecting: Boolean, disconnecting: Boolean, error: Boolean, start: Long) {
        isRunning = running
        isPaused = paused
        isConnecting = connecting
        isDisconnecting = disconnecting
        isError = error
        startTime = start

        _vpnStateFlow.value = VpnState(running, paused, connecting, disconnecting, error, start, lastStrategy)
        
        val intent = Intent(ACTION_VPN_STATE_CHANGED).apply {
            putExtra(EXTRA_IS_RUNNING, running)
            putExtra(EXTRA_IS_PAUSED, paused)
            putExtra(EXTRA_IS_CONNECTING, connecting)
            putExtra(EXTRA_IS_DISCONNECTING, disconnecting)
            putExtra(EXTRA_IS_ERROR, error)
            putExtra(EXTRA_START_TIME, start)
            `package` = packageName
        }
        sendBroadcast(intent)
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            "vpn_channel", "VPN Service", NotificationManager.IMPORTANCE_LOW
        )
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
    }

    private fun createNotification(content: String): android.app.Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, DpiVpnService::class.java).apply { action = ACTION_STOP }
        val stopPendingIntent = PendingIntent.getService(this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE)

        val pauseResumeAction = if (isPaused) {
            val resumeIntent = Intent(this, DpiVpnService::class.java).apply { action = ACTION_RESUME }
            val resumePendingIntent = PendingIntent.getService(this, 2, resumeIntent, PendingIntent.FLAG_IMMUTABLE)
            NotificationCompat.Action.Builder(
                android.R.drawable.ic_media_play, getString(R.string.btn_resume), resumePendingIntent
            ).build()
        } else {
            val pauseIntent = Intent(this, DpiVpnService::class.java).apply { action = ACTION_PAUSE }
            val pausePendingIntent = PendingIntent.getService(this, 3, pauseIntent, PendingIntent.FLAG_IMMUTABLE)
            NotificationCompat.Action.Builder(
                android.R.drawable.ic_media_pause, getString(R.string.btn_pause), pausePendingIntent,
            ).build()
        }

        val stopAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.btn_stop), stopPendingIntent
        ).build()

        return NotificationCompat.Builder(this, "vpn_channel")
            .setContentTitle("NoZapret Bypass")
            .setContentText(content)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(pauseResumeAction)
            .addAction(stopAction)
            .build()
    }

    private fun updateNotification(content: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(1, createNotification(content))
    }

    override fun onDestroy() {
        Log.d("DpiVpnService", "Service onDestroy")
        try {
            unregisterReceiver(queryReceiver)
        } catch(_: Exception) {}
        
        runBlocking {
            withContext(Dispatchers.IO + NonCancellable) {
                vpnLock.withLock {
                    stopVpnInternal("Destroyed")
                }
            }
        }
        serviceJob.cancel()
        super.onDestroy()
    }
}

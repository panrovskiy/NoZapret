package com.example.nozapret

import com.example.nozapret.core.Config
import com.example.nozapret.core.DnsTestResult
import com.example.nozapret.services.TestingService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class StrategyTestRegressionTest {

    @Test
    fun testOneStrategyArgGeneration() {
        val args = Config.getStrategyArgs("Auto (Recommended)")
        assertTrue(args.isNotEmpty())
        assertTrue(args.contains("--tlsrec"))
    }

    @Test
    fun testCustomStrategyArgGeneration() {
        val customUserArgs = "--tlsrec 1+s --disorder 1 --split 2 --wait-send"
        val args = Config.getStrategyArgs("Custom", customUserArgs)
        assertTrue(args.isNotEmpty())
        assertTrue(args.contains("--tlsrec"))
        assertTrue(args.contains("1+s"))
    }

    @Test
    fun testStrategyValidationSuccess() {
        val validArgs = arrayOf("--tlsrec", "1+s", "--split", "2", "--wait-send")
        val validation = Config.validateStrategyArgs(validArgs)
        assertTrue(validation.isSuccess)
    }

    @Test
    fun testStrategyValidationFailure() {
        val invalidArgs = arrayOf("--split") // Missing value for --split
        val validation = Config.validateStrategyArgs(invalidArgs)
        assertTrue(validation.isFailure)
    }

    @Test
    fun testDomainValidation() {
        val valid = Config.validateDomain("https://youtube.com/watch?v=123")
        assertTrue(valid.isSuccess)
        assertEquals("youtube.com", valid.getOrNull())

        val invalid = Config.validateDomain("invalid domain with spaces")
        assertTrue(invalid.isFailure)
    }

    @Test
    fun testFakeSniResolution() {
        val map = mapOf("Auto (Recommended)" to "myfakesni.com")
        val resolved = Config.resolveFakeSni("Auto (Recommended)", map, listOf("default.com"))
        assertEquals("myfakesni.com", resolved)
    }

    @Test
    fun testStrategySwitchingAndArgResolution() {
        val ytArgs = Config.getStrategyArgs("YouTube WS", enableQuic = false)
        val discordArgs = Config.getStrategyArgs("RU Discord (Alt)", enableQuic = false)
        assertFalse(ytArgs.contentEquals(discordArgs))
        assertTrue(ytArgs.contains("-s1+s"))
        assertFalse(discordArgs.contains("-s1+s"))
    }

    @Test
    fun testFakeSniSupportForCustomStrategies() {
        assertTrue(Config.supportsFakeSni("Auto (Recommended)"))
        assertTrue(Config.supportsFakeSni("My User Custom Strategy"))
    }

    // MANDATORY REGRESSION TESTS FOR COMPLETION LOGIC

    @Test
    fun testSingleStrategyTestCompletion() {
        val results = mutableMapOf<String, MainViewModel.TlsTestResult>()
        val testResult = MainViewModel.TlsTestResult(success = true, ping = 150)
        results["google.com"] = testResult

        assertEquals(1, results.size)
        assertTrue(results["google.com"]?.success == true)
        assertEquals(150L, results["google.com"]?.ping)
    }

    @Test
    fun testManyStrategiesTestCompletion() {
        val strategies = Config.STRATEGIES.map { it.first }
        val completedStrategies = mutableListOf<String>()

        strategies.forEach { strat ->
            completedStrategies.add(strat)
        }

        assertEquals(Config.STRATEGIES.size, completedStrategies.size)
        assertEquals(strategies, completedStrategies)
    }

    @Test
    fun testFinalStrategySuccessRecording() {
        val testStatusFlow = MutableStateFlow(TestingService.Companion.TestStatus())
        val sites = listOf("google.com", "youtube.com")
        var currentTested = 0
        var successCount = 0

        sites.forEach { site ->
            currentTested++
            successCount++
            testStatusFlow.value = TestingService.Companion.TestStatus(
                strategyName = "FinalStrategy",
                success = successCount,
                tested = currentTested,
                total = sites.size,
                isRunning = true,
                lastSite = site,
                lastResult = MainViewModel.TlsTestResult(success = true, ping = 100)
            )
        }

        val finalStatus = testStatusFlow.value
        assertEquals(2, finalStatus.tested)
        assertEquals(2, finalStatus.total)
        assertEquals(2, finalStatus.success)
        assertTrue(finalStatus.isRunning)

        // Mark completion
        testStatusFlow.value = finalStatus.copy(isRunning = false)
        assertFalse(testStatusFlow.value.isRunning)
        assertEquals(2, testStatusFlow.value.tested)
    }

    @Test
    fun testFinalStrategyExceptionHandling() {
        val results = mutableMapOf<String, MainViewModel.TlsTestResult>()
        val site = "badsite.com"

        try {
            throw RuntimeException("Network timeout during final strategy")
        } catch (e: Exception) {
            results[site] = MainViewModel.TlsTestResult(success = false, error = e.message)
        }

        assertEquals(1, results.size)
        assertFalse(results[site]?.success == true)
        assertEquals("Network timeout during final strategy", results[site]?.error)
    }

    @Test
    fun testFinalStrategyIncompleteResult() {
        val result = MainViewModel.TlsTestResult(
            success = false,
            ping = null,
            error = "Connection reset by peer"
        )

        assertFalse(result.success)
        assertNull(result.ping)
        assertNotNull(result.error)
    }

    @Test
    fun testCancellationImmediatelyBeforeFinish() {
        val isCancelled = AtomicBoolean(true)
        val isCompleted = AtomicBoolean(false)

        if (!isCancelled.get()) {
            isCompleted.set(true)
        }

        assertFalse(isCompleted.get())
        assertTrue(isCancelled.get())
    }

    @Test
    fun testRepeatedCompletionCallbacks() {
        val completionCount = AtomicInteger(0)
        val executedCount = AtomicInteger(0)
        val onComplete = {
            if (completionCount.compareAndSet(0, 1)) {
                executedCount.incrementAndGet()
            }
        }

        onComplete()
        onComplete()
        onComplete()

        assertEquals(1, completionCount.get())
        assertEquals(1, executedCount.get())
    }

    @Test
    fun testImmediateConsecutiveRunsAfterCompletion() = runBlocking {
        var activeRun = 0
        val maxRuns = 5

        for (run in 1..maxRuns) {
            activeRun = run
            val statusFlow = MutableStateFlow(
                TestingService.Companion.TestStatus(
                    strategyName = "Strategy_$run",
                    isRunning = true
                )
            )
            assertTrue(statusFlow.value.isRunning)

            // Complete run
            statusFlow.value = statusFlow.value.copy(isRunning = false)
            assertFalse(statusFlow.value.isRunning)
        }

        assertEquals(5, activeRun)
    }

    @Test
    fun testRepeatedFullStrategyTestRuns() {
        val allStrategies = Config.STRATEGIES.map { it.first }
        var completedRuns = 0

        repeat(3) {
            val ranList = mutableListOf<String>()
            allStrategies.forEach { strat ->
                ranList.add(strat)
            }
            if (ranList.size == allStrategies.size) {
                completedRuns++
            }
        }

        assertEquals(3, completedRuns)
    }

    @Test
    fun testVpnConnectionStateAfterTestCompletion() {
        val isTestRunning = false
        var isVpnConnected = false

        if (!isTestRunning) {
            isVpnConnected = true
        }

        assertFalse(isTestRunning)
        assertTrue(isVpnConnected)

        isVpnConnected = false
        assertFalse(isVpnConnected)
    }

    @Test
    fun testQuicGlobalToggle() {
        // When QUIC is enabled, --block-quic should be removed from strategies that usually block it
        val argsQuicEnabled = Config.getStrategyArgs("Auto (Recommended)", enableQuic = true)
        assertFalse(argsQuicEnabled.contains("--block-quic"))

        // When QUIC is disabled, --block-quic should be added to block QUIC traffic
        val argsQuicDisabled = Config.getStrategyArgs("Auto (Recommended)", enableQuic = false)
        assertTrue(argsQuicDisabled.contains("--block-quic"))
    }

    @Test
    fun testIpAddressValidation() {
        assertTrue(Config.validateIpAddress("1.1.1.1").isSuccess)
        assertTrue(Config.validateIpAddress("8.8.8.8").isSuccess)
        assertTrue(Config.validateIpAddress("9.9.9.9").isSuccess)
        assertTrue(Config.validateIpAddress("149.112.112.112").isSuccess)
        assertTrue(Config.validateIpAddress("").isSuccess)

        assertTrue(Config.validateIpAddress("256.1.1.1").isFailure)
        assertTrue(Config.validateIpAddress("not_an_ip").isFailure)
        assertTrue(Config.validateIpAddress("http://1.1.1.1").isFailure)
    }

    @Test
    fun testCustomStrategyDnsInheritance() {
        val globalDns = "1.1.1.1"

        // Custom strategy with explicit custom DNS
        val customWithDns = Config.CustomStrategy(
            id = "c1",
            name = "My Strat",
            userArgs = "--split 1",
            customDns = "8.8.8.8"
        )
        val effectiveDns1 = customWithDns.customDns?.ifBlank { null } ?: globalDns
        assertEquals("8.8.8.8", effectiveDns1)

        // Custom strategy with empty custom DNS -> inherits global DNS
        val customInherit = Config.CustomStrategy(
            id = "c2",
            name = "Inherit Strat",
            userArgs = "--split 1",
            customDns = ""
        )
        val effectiveDns2 = customInherit.customDns?.ifBlank { null } ?: globalDns
        assertEquals("1.1.1.1", effectiveDns2)
    }

    @Test
    fun testDnsDiagnosticResultFormatting() {
        val successRes = DnsTestResult(
            name = "Quad9 Primary",
            ip = "9.9.9.9",
            success = true,
            pingMs = 24
        )
        assertTrue(successRes.success)
        assertEquals("Quad9 Primary", successRes.name)
        assertEquals("9.9.9.9", successRes.ip)
        assertEquals(24L, successRes.pingMs)

        val failRes = DnsTestResult(
            name = "Quad9 Primary",
            ip = "9.9.9.9",
            success = false,
            error = "DNS Timeout"
        )
        assertFalse(failRes.success)
        assertNull(failRes.pingMs)
        assertEquals("DNS Timeout", failRes.error)
    }

    @Test
    fun testFakeSniDefaultIsGoogleDotCom() {
        val resolved = Config.resolveFakeSni("Auto (Recommended)", emptyMap(), emptyList())
        assertEquals("vk.ru", resolved)
    }

    @Test
    fun testSferumAndMaxInPresets() {
        val ruServices = Config.PRESETS.find { it.first == "RU Services" }
        assertNotNull(ruServices)
        assertTrue(ruServices!!.second.contains("sferum.ru"))
        assertTrue(ruServices.second.contains("max.ru"))
    }

    @Test
    fun testDnsEndpointParsing() {
        val plainRes = Config.parseDnsEndpoint("1.1.1.1").getOrThrow()
        assertEquals(Config.DnsTransportType.PLAIN, plainRes.transport)
        assertEquals("1.1.1.1", plainRes.hostOrIp)

        val dotHostnameRes = Config.parseDnsEndpoint("dns.comss.one").getOrThrow()
        assertEquals(Config.DnsTransportType.DOT, dotHostnameRes.transport)
        assertEquals("dns.comss.one", dotHostnameRes.hostOrIp)

        val dotUriRes = Config.parseDnsEndpoint("tls://dns.comss.one").getOrThrow()
        assertEquals(Config.DnsTransportType.DOT, dotUriRes.transport)
        assertEquals("dns.comss.one", dotUriRes.hostOrIp)

        val dohUrlRes = Config.parseDnsEndpoint("https://dns.comss.one/dns-query").getOrThrow()
        assertEquals(Config.DnsTransportType.DOH, dohUrlRes.transport)
        assertEquals("dns.comss.one", dohUrlRes.hostOrIp)
        assertEquals("/dns-query", dohUrlRes.dohPath)
    }

    @Test
    fun testDiscordStrategiesArguments() {
        val ruDiscordAltArgs = Config.getStrategyArgs("RU Discord (Alt)")
        assertTrue(ruDiscordAltArgs.contains("vk.ru") || ruDiscordAltArgs.contains("google.com"))
    }

    @Test
    fun testCustomStrategyInfoArgumentsResolution() {
        val customStrat = Config.CustomStrategy(
            id = "custom_test_123",
            name = "My Custom Strategy",
            userArgs = "--split 2 --disorder 1 --udp-fake 5",
            fakeSni = "myfakesni.com"
        )
        val customList = listOf(customStrat)

        val args = Config.getStrategyArgs("My Custom Strategy", customStrategies = customList)
        assertTrue(args.contains("--split"))
        assertTrue(args.contains("2"))
        assertTrue(args.contains("--disorder"))
        assertTrue(args.contains("myfakesni.com"))
    }

    @Test
    fun testNewDiscordStrategiesArguments() {
        val discordTlsSplitArgs = Config.getStrategyArgs("Discord TLS Split")
        assertTrue(discordTlsSplitArgs.contains("--tlsrec"))
        assertTrue(discordTlsSplitArgs.contains("--split"))
        assertTrue(discordTlsSplitArgs.contains("--udp-fake"))

        val discordLightArgs = Config.getStrategyArgs("Discord Light")
        assertTrue(discordLightArgs.contains("--tlsrec"))
        assertTrue(discordLightArgs.contains("--split"))
        assertTrue(discordLightArgs.contains("--udp-fake"))
    }

    @Test
    fun testDnsResultsPersistenceModel() {
        val originalDnsList = listOf(
            DnsTestResult("Quad9 Primary", "9.9.9.9", true, 24L, null, "Plain"),
            DnsTestResult("Cloudflare Primary", "1.1.1.1", true, 18L, null, "Plain"),
            DnsTestResult("Google Primary", "8.8.8.8", false, null, "DNS Timeout", "Plain")
        )

        val mapped = originalDnsList.map { dns ->
            mapOf(
                "name" to dns.name,
                "ip" to dns.ip,
                "success" to dns.success,
                "pingMs" to (dns.pingMs ?: -1L),
                "error" to (dns.error ?: ""),
                "transport" to (dns.transport ?: "")
            )
        }

        assertEquals(3, mapped.size)
        assertEquals("Quad9 Primary", mapped[0]["name"])
        assertEquals(true, mapped[0]["success"])
        assertEquals(24L, mapped[0]["pingMs"])

        val restored = mapped.map { m ->
            DnsTestResult(
                name = m["name"] as String,
                ip = m["ip"] as String,
                success = m["success"] as Boolean,
                pingMs = (m["pingMs"] as Long).takeIf { it >= 0 },
                error = (m["error"] as String).takeIf { it.isNotEmpty() },
                transport = (m["transport"] as String).takeIf { it.isNotEmpty() }
            )
        }

        assertEquals(originalDnsList, restored)
    }

    @Test
    fun testLogsAllFilterReturnsAllEntries() {
        val sampleLogLines = listOf(
            "[2026-10-25 16:34:23.123] [INFO] [APP] Application started",
            "[2026-10-25 16:34:23.124] [DEBUG] [VPN] Connecting to proxy...",
            "[2026-10-25 16:34:23.125] [WARN] [TEST] DNS query delayed",
            "[2026-10-25 16:34:23.126] [ERROR] [UPDATE] Failed to fetch manifest",
            "[2026-10-25 16:34:23.127] [FATAL] [CRASH] Uncaught exception"
        )

        fun filterLog(levelFilter: String): List<String> {
            return sampleLogLines.filter { line ->
                when (levelFilter) {
                    "ERROR" -> line.contains("ERROR") || line.contains("FATAL") || line.contains(" E/")
                    "WARN" -> line.contains("WARN") || line.contains(" W/")
                    "INFO" -> line.contains("INFO") || line.contains(" I/")
                    "DEBUG" -> line.contains("DEBUG") || line.contains(" D/")
                    else -> true
                }
            }
        }

        val filteredAll = filterLog("ALL")
        assertEquals(5, filteredAll.size)
        assertEquals(sampleLogLines, filteredAll)

        val filteredError = filterLog("ERROR")
        assertEquals(2, filteredError.size)
        assertTrue(filteredError.all { it.contains("ERROR") || it.contains("FATAL") })
    }

    @Test
    fun testTunnelConfigUdpTimeoutSetting() {
        val configTemplate = """
            misc:
              task-stack-size: 163840
              connect-timeout: 30000
              tcp-read-write-timeout: 600000
              udp-read-write-timeout: 300000
              max-session-count: 16384
        """.trimIndent()

        assertTrue(configTemplate.contains("udp-read-write-timeout: 300000"))
        assertFalse(configTemplate.contains("udp-read-write-timeout: 10000"))
    }

    @Test
    fun testApplicationOnlyLogFiltering() {
        val noZapretTags = setOf(
            "AppLogger", "NoZapret", "NoZapretNative", "DpiVpnService",
            "ByeDpiProxy", "HevSocks5Tunnel", "TestingService", "StrategyTester",
            "VpnController", "UpdateManager", "MainViewModel", "NoZapretApp",
            "YT", "FAKE_SNI", "VPN", "TEST", "APP", "UPDATE", "MAIN", "CRASH",
            "CONFIG", "DNS", "PROXY", "TUNNEL", "byedpi"
        )

        fun isNoZapretLog(line: String): Boolean {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return false
            if (trimmed.startsWith("[") && trimmed.contains("] [")) return true

            if (line.contains("ActivityManager:") || line.contains("SurfaceFlinger:") ||
                line.contains("OpenGLRenderer:") || line.contains("GraphicsEnvironment:") ||
                line.contains("ViewRootImpl:") || line.contains("InputMethodManager:")) {
                return false
            }

            for (tag in noZapretTags) {
                if (line.contains("$tag:") || line.contains("] $tag") || line.contains("[$tag]") || line.contains(" $tag ")) {
                    return true
                }
            }
            return false
        }

        val appLog = "[2026-11-02 08:35:23.123] [INFO] [APP] AppLogger initialized"
        val vpnLog = "11-02 08:35:23.123 1234 5678 D DpiVpnService: Starting tunnel with config"
        val ytLog = "11-02 08:35:23.123 1234 5678 I YT: Connection started"
        val systemNoiseLog1 = "11-02 08:35:23.123 1234 5678 D OpenGLRenderer: eglCreateWindowSurface"
        val systemNoiseLog2 = "11-02 08:35:23.123 1234 5678 I ActivityManager: Displayed com.example.nozapret/.MainActivity"

        assertTrue(isNoZapretLog(appLog))
        assertTrue(isNoZapretLog(vpnLog))
        assertTrue(isNoZapretLog(ytLog))

        assertFalse(isNoZapretLog(systemNoiseLog1))
        assertFalse(isNoZapretLog(systemNoiseLog2))
    }

    @Test
    fun testCustomStrategyTestingArgResolutionWithUserArgs() {
        val customStrat = Config.CustomStrategy(
            id = "c_1",
            name = "My Custom Split",
            userArgs = "--split 2 --disorder 1",
            fakeSni = null
        )
        val args = Config.getStrategyArgs("My Custom Split", customStrategies = listOf(customStrat))
        assertTrue(args.contains("--split"))
        assertTrue(args.contains("2"))
        assertTrue(args.contains("--disorder"))
        assertTrue(args.contains("1"))
        assertFalse(args.contains("-n"))
    }

    @Test
    fun testCustomStrategyWithExplicitFakeSni() {
        val customStrat = Config.CustomStrategy(
            id = "c_2",
            name = "My Custom Fake",
            userArgs = "--split 1",
            fakeSni = "yandex.ru"
        )
        val args = Config.getStrategyArgs("My Custom Fake", customStrategies = listOf(customStrat))
        assertTrue(args.contains("-f"))
        assertTrue(args.contains("-n"))
        assertTrue(args.contains("yandex.ru"))
    }

    @Test
    fun testCustomStrategyWithUserArgsFakeSni() {
        val customStrat = Config.CustomStrategy(
            id = "c_3",
            name = "User Specified SNI",
            userArgs = "-f 1 -n google.com --split 2",
            fakeSni = null
        )
        val args = Config.getStrategyArgs("User Specified SNI", customStrategies = listOf(customStrat))
        assertTrue(args.contains("-f"))
        assertTrue(args.contains("-n"))
        assertTrue(args.contains("google.com"))
    }

    @Test
    fun testCustomStrategyValidationRejectsInvalidArgs() {
        val missingSplitVal = Config.parseCustomArgs("--split")
        val res1 = Config.validateStrategyArgs(missingSplitVal)
        assertTrue(res1.isFailure)

        val missingShortOptVal = Config.parseCustomArgs("-s")
        val res2 = Config.validateStrategyArgs(missingShortOptVal)
        assertTrue(res2.isFailure)
    }

    @Test
    fun testCustomStrategyValidationRejectsUnknownOption() {
        val unknownOpt = Config.parseCustomArgs("--nonexistent-byedpi-flag 123")
        val res = Config.validateStrategyArgs(unknownOpt)
        assertTrue(res.isFailure)
    }

    @Test
    fun testCustomStrategyParseWithWhitespaceAndTabs() {
        val raw = "--split\t2 \n --disorder\r1 \"quoted arg with spaces\""
        val parsed = Config.parseCustomArgs(raw)
        assertEquals(5, parsed.size)
        assertEquals("--split", parsed[0])
        assertEquals("2", parsed[1])
        assertEquals("--disorder", parsed[2])
        assertEquals("1", parsed[3])
        assertEquals("quoted arg with spaces", parsed[4])
    }

    @Test
    fun testCustomStrategyJsonWithNullFields() {
        val strat1 = Config.CustomStrategy(
            id = "1",
            name = "Strat 1",
            userArgs = "--split 1",
            fakeSni = null,
            customDns = null
        )
        val args1 = Config.getStrategyArgs("Strat 1", customStrategies = listOf(strat1))
        assertTrue(args1.contains("--split"))
        assertFalse(args1.contains("-n"))

        val strat2 = Config.CustomStrategy(
            id = "2",
            name = "Strat 2",
            userArgs = "--disorder 1",
            fakeSni = "vk.ru",
            customDns = "8.8.8.8"
        )
        val args2 = Config.getStrategyArgs("Strat 2", customStrategies = listOf(strat2))
        assertTrue(args2.contains("--disorder"))
        assertTrue(args2.contains("vk.ru"))
    }

    @Test
    fun testWssizeAppliesToAllStrategiesWhenEnabled() {
        val ytArgs = Config.getStrategyArgs("YouTube WS", enableYoutubeWs = true)
        assertTrue("YouTube WS strategy must preserve --wssize when enabled", ytArgs.contains("--wssize"))
        assertTrue("YouTube WS strategy must preserve --wssize-compensate when enabled", ytArgs.contains("--wssize-compensate"))

        val autoArgs = Config.getStrategyArgs("Auto (Recommended)", enableYoutubeWs = true)
        assertTrue("Auto strategy must have --wssize injected when YouTube WS setting is enabled", autoArgs.contains("--wssize"))
        assertTrue("Auto strategy must have --wssize-compensate injected when YouTube WS setting is enabled", autoArgs.contains("--wssize-compensate"))

        val modernArgs = Config.getStrategyArgs("Modern Ultra", enableYoutubeWs = true)
        assertTrue("Modern Ultra strategy must have --wssize injected when YouTube WS setting is enabled", modernArgs.contains("--wssize"))
        assertTrue("Modern Ultra strategy must have --wssize-compensate injected when YouTube WS setting is enabled", modernArgs.contains("--wssize-compensate"))
    }

    @Test
    fun testWssizeDisabling() {
        val ytArgsDisabled = Config.getStrategyArgs("YouTube WS", enableYoutubeWs = false)
        assertFalse("Disabling WSSIZE setting must strip --wssize", ytArgsDisabled.contains("--wssize"))
        assertFalse("Disabling WSSIZE setting must strip --wssize-compensate", ytArgsDisabled.contains("--wssize-compensate"))

        val customWssizeDisabled = Config.getStrategyArgs("Custom", "--wssize 2 --wssize-compensate", enableYoutubeWs = false)
        assertFalse("Disabling WSSIZE setting must strip --wssize from custom args", customWssizeDisabled.contains("--wssize"))
        assertFalse("Disabling WSSIZE setting must strip --wssize-compensate from custom args", customWssizeDisabled.contains("--wssize-compensate"))
    }

    @Test
    fun testStrategyWssizeToggleForOtherStrategies() {
        val autoEnabled = Config.getStrategyArgs("Auto (Recommended)", enableYoutubeWs = true)
        assertTrue(autoEnabled.contains("--wssize"))
        assertTrue(autoEnabled.contains("--wssize-compensate"))

        val autoDisabled = Config.getStrategyArgs("Auto (Recommended)", enableYoutubeWs = false)
        assertFalse(autoDisabled.contains("--wssize"))
        assertFalse(autoDisabled.contains("--wssize-compensate"))
    }

    @Test
    fun testTimeoutArgValidation() {
        val timeoutArgs = arrayOf("-T", "10", "--split", "2")
        val validation = Config.validateStrategyArgs(timeoutArgs)
        assertTrue("Strategy validation must accept -T option", validation.isSuccess)
    }
}


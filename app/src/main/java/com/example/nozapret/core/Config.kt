package com.example.nozapret.core

import java.net.URI

object Config {
    const val DEFAULT_PROXY_HOST = "127.0.0.1"
    const val DEFAULT_PROXY_PORT = "1080"

    val BYPASS_LISTS = listOf(
        "Russia Default" to emptyArray<String>(),
        "Aggressive" to arrayOf("--drop-sack", "--mod-http", "h,d"),
    )

    data class DnsPreset(
        val name: String,
        val address: String,
        val provider: String
    )

    val PRESET_DNS_SERVERS = listOf(
        DnsPreset("Cloudflare Primary", "1.1.1.1", "Cloudflare"),
        DnsPreset("Cloudflare Secondary", "1.0.0.1", "Cloudflare"),
        DnsPreset("Google Primary", "8.8.8.8", "Google"),
        DnsPreset("Google Secondary", "8.8.4.4", "Google"),
        DnsPreset("Quad9 Primary", "9.9.9.9", "Quad9"),
        DnsPreset("Quad9 Secondary", "149.112.112.112", "Quad9"),
        DnsPreset("AdGuard Primary", "94.140.14.14", "AdGuard"),
        DnsPreset("Comss DoH", "https://dns.comss.one/dns-query", "Comss"),
        DnsPreset("Comss Primary", "195.201.201.32", "Comss"),
        DnsPreset("OpenDNS Primary", "208.67.222.222", "OpenDNS")
    )

    data class SessionConfig(
        val strategy: String,
        val customArgs: String,
        val bypassedSites: List<String>,
        val enableYoutubeWs: Boolean,
        val enableQuic: Boolean,
        val enableIpv6: Boolean,
        val dnsServer: String,
        val proxyHost: String,
        val proxyPort: Int,
        val runMode: String,
        val excludeSelf: Boolean,
        val allowedApps: List<String>
    )

    fun validatePort(portStr: String): Result<Int> {
        val port = portStr.toIntOrNull()
        return if (port != null && port in 1..65535) {
            Result.success(port)
        } else {
            Result.failure(IllegalArgumentException("Invalid port number: $portStr"))
        }
    }

    data class Strategy(
        val id: String,
        val name: String,
        val description: String,
        val category: String,
        val defaultArgs: String = ""
    )

    data class CustomStrategy(
        val id: String,
        val name: String,
        val description: String = "",
        val backend: String = "ByeDPI",
        val userArgs: String = "",
        val fakeSni: String? = null,
        val customDns: String? = null,
        val category: String = "User Custom",
        val createdAt: Long = System.currentTimeMillis(),
        val updatedAt: Long = System.currentTimeMillis()
    )

    val STRATEGIES_DATA = listOf(
        Strategy("auto", "Auto (Recommended)", "Adaptive multi-stage bypass (Split, Disorder, TLS Fragment, Fake SNI).", "General"),
        Strategy("modern_ultra", "Modern Ultra", "Aggressive combination of TLS fragmentation and multi-stage desync.", "Modern"),
        Strategy("youtube_ws", "YouTube WS", "Advanced WS multi-stage split desync strategy for YouTube.", "YouTube"),
        Strategy("youtube_ws_alt", "YouTube WS (ALT)", "Alternative WS multi-stage split desync strategy for YouTube.", "YouTube"),
        Strategy("youtube_ws_alt2", "YouTube WS (ALT 2)", "Alternative 2 WS multi-stage split desync strategy for YouTube.", "YouTube"),
        Strategy("youtube_ws_alt3", "YouTube WS (ALT 3)", "Alternative 3 WS multi-stage split desync strategy for YouTube.", "YouTube"),
        Strategy("youtube_ws_alt4", "YouTube WS (ALT 4)", "Alternative 4 WS desync strategy for YouTube.", "YouTube"),
        Strategy("youtube_ws_fake", "YouTube WS (FAKE)", "Advanced WS strategy combining Fake SNI and WS desync for YouTube.", "YouTube"),
        Strategy("youtube_light", "YouTube Light (Battery)", "Very light strategy that drains the battery less.", "YouTube"),
        Strategy("youtube_tls_split", "YouTube TLS Split", "Strategy using TLS record splitting and multi-stage disorder.", "YouTube"),
        Strategy("ru_discord_alt", "RU Discord (Alt)", "Alternative Discord bypass using fake SNI and auto-modes.", "Discord"),
        Strategy("ru_universal_powerful", "RU Universal (Powerful)", "Aggressive bypass for most blocked sites in Russia.", "General"),
        Strategy("simple_split", "Simple Split", "Basic TCP splitting at 2nd byte.", "Simple"),
        Strategy("simple_fake", "Simple Fake", "Basic fake packet with default TTL.", "Simple"),
        Strategy("torrent_p2p", "Torrent/P2P Fix", "Optimized for P2P: UDP fakes and aggressive TCP splitting.", "Other"),
        Strategy("discord_intense", "Discord UDP (Intense)", "Aggressive Discord strategy with multiple fake packets and multi-stage disorder.", "Discord"),
        Strategy("discord_mobile", "Discord Mobile (Optimized)", "Lightweight Discord bypass optimized for mobile networks.", "Discord"),
        Strategy("discord_tls_split", "Discord TLS Split", "Advanced Discord strategy combining TLS record splitting, disorder desync, and WebRTC UDP desync.", "Discord"),
        Strategy("discord_light", "Discord Light", "Lightweight Discord bypass using TLS record splitting and low-overhead UDP desync for mobile networks.", "Discord"),
        Strategy("fake_discord_intense", "Simple Fake Discord Intense", "Simple fake variant of the Intense Discord strategy.", "Simple Fake"),
        Strategy("fake_discord_mobile", "Simple Fake Discord Mobile", "Simple fake variant of the Mobile Discord strategy.", "Simple Fake"),
        Strategy("universal_web_safe", "Universal Web (Safe)", "Safe general bypass strategy for standard web browsing.", "General"),
        Strategy("custom", "Custom", "Use arguments from General settings.", "Custom"),
        Strategy("s1", "Strategy 1", "Legacy strategy 1 from byedpi presets.", "Legacy"),
        Strategy("s2", "Strategy 2", "Legacy strategy 2 from byedpi presets.", "Legacy"),
        Strategy("s3", "Strategy 3", "Legacy strategy 3 from byedpi presets.", "Legacy"),
        Strategy("s4", "Strategy 4", "Legacy strategy 4 from byedpi presets.", "Legacy"),
        Strategy("s5", "Strategy 5", "Legacy strategy 5 from byedpi presets.", "Legacy"),
        Strategy("s6", "Strategy 6", "Legacy strategy 6 from byedpi presets.", "Legacy"),
        Strategy("s7", "Strategy 7", "Legacy strategy 7 from byedpi presets.", "Legacy"),
        Strategy("s8", "Strategy 8", "Legacy strategy 8 from byedpi presets.", "Legacy"),
        Strategy("s9", "Strategy 9", "Legacy strategy 9 from byedpi presets.", "Legacy")
    )

    val STRATEGIES = STRATEGIES_DATA.map { it.name to it.description }

    fun getStrategyById(id: String): Strategy? = STRATEGIES_DATA.find { it.id == id }
    fun getStrategyByName(name: String): Strategy? = STRATEGIES_DATA.find { it.name == name }

    fun supportsFakeSni(name: String, customStrat: CustomStrategy? = null): Boolean {
        if (customStrat != null) {
            return !customStrat.fakeSni.isNullOrBlank()
        }
        val fakeSniStrategies = setOf(
            "Auto (Recommended)",
            "Modern Ultra",
            "YouTube WS (FAKE)",
            "RU Universal (Powerful)",
            "RU Discord (Alt)",
            "Simple Fake",
            "Simple Fake Discord Intense",
            "Simple Fake Discord Mobile"
        )
        if (fakeSniStrategies.contains(name)) return true
        val strat = getStrategyByName(name)
        if (strat != null && (strat.category == "Simple Fake" || strat.category == "Fake")) return true
        if (name == "Custom" || name.startsWith("custom_") || name.contains("Custom")) return true
        return false
    }

    fun resolveFakeSni(
        strategyName: String,
        strategyFakeSniMap: Map<String, String>,
        fakeSniPool: List<String>,
        customStrat: CustomStrategy? = null
    ): String? {
        if (customStrat != null || strategyName == "Custom" || strategyName.startsWith("custom_")) {
            return customStrat?.fakeSni?.trim()?.ifEmpty { null }
        }
        if (!supportsFakeSni(strategyName, customStrat)) {
            return null
        }
        val mappedValue = strategyFakeSniMap[strategyName]
        if (mappedValue != null) {
            return mappedValue.trim().ifEmpty { null }
        }
        if (fakeSniPool.isNotEmpty()) {
            return fakeSniPool.firstOrNull()?.trim()?.ifEmpty { null }
        }
        return "vk.ru"
    }

    fun getStrategyArgs(
        name: String,
        customArgs: String = "",
        fakeSni: String? = null,
        enableQuic: Boolean = true,
        customStrategies: List<CustomStrategy> = emptyList(),
        enableYoutubeWs: Boolean = true
    ): Array<String> {
        val customStrat = customStrategies.find { it.name == name || it.id == name }
        val effectiveCustomArgs = customStrat?.userArgs ?: customArgs

        val baseArgs = when (name) {
            "Auto (Recommended)" -> arrayOf(
                "--fake", "1",
                "--fake-sni", "google.com",
                "--ttl", "3",
                "--tlsrec", "1+s",
                "--disorder", "1",
                "--split", "2",
                "--mod-http", "h,d",
                "--udp-fake", "3",
                "--block-quic"
            )
            "Modern Ultra" -> arrayOf(
                "--fake", "1",
                "--fake-sni", "google.com",
                "--ttl", "3",
                "--tlsrec", "1+s",
                "--disorder", "1",
                "--split", "2",
                "--udp-fake", "5",
                "--block-quic"
            )
            "YouTube WS" -> parseCustomArgs("-o1 -d1 -s1+s -s3+s -s6+s -s9+s -s12+s -s15+s -s20+s -s30+s -a1 -Ar -s1+s -s7+s -s16+s -a1 --wssize 8 --wssize-retry --wssize-compensate --block-quic")
            "YouTube WS (ALT)" -> parseCustomArgs("-o1 -d1 -s1+s -s2+s -s4+s -s8+s -s12+s -s18+s -s24+s -s32+s -a1 -Ar -s1+s -s5+s -s12+s -a1 --wssize 2 --wssize-retry --wssize-compensate --block-quic")
            "YouTube WS (ALT 2)" -> parseCustomArgs("-o1 -d1 -s1+s -s2+s -s3+s -s5+s -s8+s -s12+s -s18+s -s26+s -a1 -Ar -s1+s -s5+s -s12+s -a1 --wssize 4 --wssize-retry --wssize-compensate --block-quic")
            "YouTube WS (ALT 3)" -> parseCustomArgs("-o1 -d1 -s1+s -s2+s -s4+s -s8+s -s12+s -s18+s -s24+s -s32+s -a1 -Ar -s1+s -s3+s -s8+s -s16+s -a1 --wssize 8 --wssize-retry --wssize-compensate --block-quic")
            "YouTube WS (ALT 4)" -> parseCustomArgs("-o1 -r-6+se -s3+s --wssize 8 --wssize-retry --wssize-compensate --block-quic")
            "YouTube WS (FAKE)" -> parseCustomArgs("-o1 -d1 -s1+s -s3+s -s6+s -s9+s -a1 -f1 -n google.com -Ar -s1+s -s7+s -s16+s -a1 --wssize 8 --wssize-retry --wssize-compensate --block-quic")
            "YouTube Light (Battery)" -> arrayOf(
                "--tlsrec", "1+s",
                "--split", "1",
                "--block-quic"
            )
            "YouTube TLS Split" -> parseCustomArgs("--fake 1 --fake-sni yandex.ru --ttl 3 --tlsrec 1+s --split 1 --block-quic")
            "RU Discord (Alt)" -> arrayOf(
                "--fake", "1",
                "--ttl", "3",
                "--disorder", "1",
                "--split", "1",
                "--udp-fake", "5"
            )
            "RU Universal (Powerful)" -> arrayOf(
                "--fake", "1",
                "--ttl", "3",
                "--tlsrec", "1+s",
                "--disorder", "1",
                "--split", "1",
                "--udp-fake", "5",
                "--block-quic"
            )
            "Simple Split" -> arrayOf("--split", "2")
            "Simple Fake" -> arrayOf("--fake", "1", "--fake-sni", "yandex.ru", "--ttl", "3", "--tlsrec", "1+s")
            "Torrent/P2P Fix" -> arrayOf("--split", "1", "--udp-fake", "10")
            "Discord UDP (Intense)" -> arrayOf(
                "--disorder", "1",
                "--oob", "1",
                "--udp-fake", "20"
            )
            "Discord Mobile (Optimized)" -> arrayOf(
                "--split", "1",
                "--udp-fake", "2"
            )
            "Discord TLS Split" -> arrayOf(
                "--tlsrec", "1+s",
                "--disorder", "1",
                "--split", "1",
                "--udp-fake", "5"
            )
            "Discord Light" -> arrayOf(
                "--tlsrec", "1+s",
                "--split", "1",
                "--udp-fake", "2"
            )
            "Simple Fake Discord Intense" -> arrayOf("--fake", "1", "--fake-sni", "yandex.ru", "--ttl", "3", "--tlsrec", "1+s", "--udp-fake", "10")
            "Simple Fake Discord Mobile" -> arrayOf("--fake", "1", "--fake-sni", "yandex.ru", "--ttl", "3", "--tlsrec", "1+s")
            "Universal Web (Safe)" -> arrayOf("--split", "1", "--tlsrec", "1+s")
            "Custom" -> parseCustomArgs(effectiveCustomArgs)
            "Strategy 1" -> parseCustomArgs("--tlsrec 1+s --disorder 1 --split 2")
            "Strategy 2" -> parseCustomArgs("--tlsrec 1+s --split 2 --oob 1")
            "Strategy 3" -> parseCustomArgs("--disorder 1 --split 2 --udp-fake 5")
            "Strategy 4" -> parseCustomArgs("--tlsrec 1+s")
            "Strategy 5" -> parseCustomArgs("--split 2")
            "Strategy 6" -> parseCustomArgs("--tlsrec 1+s --disorder 1 --split 1")
            "Strategy 7" -> parseCustomArgs("--oob 1 --split 2")
            "Strategy 8" -> parseCustomArgs("--tlsrec 1+s --split 2 --udp-fake 10")
            "Strategy 9" -> parseCustomArgs("--tlsrec 1+s --disorder 1 --oob 1 --split 2")
            else -> {
                if (customStrat != null) {
                    parseCustomArgs(customStrat.userArgs)
                } else if (effectiveCustomArgs.isNotBlank()) {
                    parseCustomArgs(effectiveCustomArgs)
                } else {
                    emptyArray()
                }
            }
        }

        val argsList = baseArgs.toMutableList()

        if (!enableQuic) {
            if (!argsList.contains("--block-quic")) {
                argsList.add("--block-quic")
            }
        } else {
            argsList.removeAll { it == "--block-quic" }
        }

        if (!enableYoutubeWs) {
            val filtered = mutableListOf<String>()
            var idx = 0
            while (idx < argsList.size) {
                val arg = argsList[idx]
                if (arg == "--wssize" || arg == "--wssize-scale" || arg == "--wssize-cutoff") {
                    idx++
                    if (idx < argsList.size && !argsList[idx].startsWith("-")) {
                        idx++
                    }
                    continue
                }
                if (arg == "--wssize-retry" || arg == "--wssize-compensate") {
                    idx++
                    continue
                }
                filtered.add(arg)
                idx++
            }
            argsList.clear()
            argsList.addAll(filtered)
        } else {
            if (!argsList.contains("--wssize")) {
                argsList.addAll(listOf("--wssize", "8", "--wssize-retry", "--wssize-compensate"))
            } else {
                val wssizeIdx = argsList.indexOf("--wssize")
                if (wssizeIdx >= 0 && (wssizeIdx + 1 >= argsList.size || argsList[wssizeIdx + 1].startsWith("-"))) {
                    argsList.add(wssizeIdx + 1, "8")
                }
                if (!argsList.contains("--wssize-retry")) {
                    argsList.add("--wssize-retry")
                }
                if (!argsList.contains("--wssize-compensate")) {
                    argsList.add("--wssize-compensate")
                }
            }
        }

        if (argsList.isEmpty() || (argsList.size == 1 && argsList[0] == "--block-quic")) {
            argsList.add(0, "-s1")
        }

        val isCustom = customStrat != null || name == "Custom" || name.startsWith("custom_")
        val activeFakeSni = if (isCustom) {
            customStrat?.fakeSni?.trim()?.ifEmpty { null }
        } else {
            fakeSni?.trim()?.ifEmpty { null } ?: "vk.ru"
        }

        val shouldApplyFakeSni = if (isCustom) {
            !activeFakeSni.isNullOrBlank()
        } else {
            supportsFakeSni(name) && !activeFakeSni.isNullOrBlank()
        }

        // Clean up dangling -n or --fake-sni flags if value is missing
        val cleanedList = mutableListOf<String>()
        var idx = 0
        while (idx < argsList.size) {
            val a = argsList[idx]
            if (a == "--fake-sni" || a == "-n") {
                if (idx + 1 < argsList.size && !argsList[idx + 1].startsWith("-")) {
                    cleanedList.add(a)
                    cleanedList.add(argsList[idx + 1])
                    idx += 2
                    continue
                } else {
                    // Skip dangling option without value
                    idx++
                    continue
                }
            }
            cleanedList.add(a)
            idx++
        }
        argsList.clear()
        argsList.addAll(cleanedList)

        if (shouldApplyFakeSni && !activeFakeSni.isNullOrBlank()) {
            val resultList = mutableListOf<String>()
            var i = 0
            var hasFake = false
            var hasFakeSni = false
            while (i < argsList.size) {
                val arg = argsList[i]
                if (arg == "--fake" || arg == "-f" || arg.startsWith("-f")) {
                    hasFake = true
                    resultList.add(arg)
                } else if (arg == "--fake-sni" || arg == "-n") {
                    hasFakeSni = true
                    resultList.add(arg)
                    if (i + 1 < argsList.size && !argsList[i + 1].startsWith("-")) {
                        i++
                        resultList.add(activeFakeSni)
                    }
                } else {
                    resultList.add(arg)
                }
                i++
            }
            if (!hasFake) {
                resultList.add(0, "1")
                resultList.add(0, "-f")
            }
            if (!hasFakeSni) {
                resultList.add("-n")
                resultList.add(activeFakeSni)
            }
            return resultList.toTypedArray()
        }

        return argsList.toTypedArray()
    }

    enum class DnsTransportType {
        PLAIN, DOT, DOH, DOQ
    }

    data class DnsEndpoint(
        val rawInput: String,
        val transport: DnsTransportType,
        val hostOrIp: String,
        val port: Int,
        val dohPath: String = "/dns-query"
    )

    fun parseDnsEndpoint(raw: String): Result<DnsEndpoint> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("DNS server cannot be empty"))

        return try {
            when {
                trimmed.startsWith("https://", ignoreCase = true) -> {
                    val uri = URI(trimmed)
                    val host = uri.host ?: return Result.failure(IllegalArgumentException("Invalid DoH host"))
                    val port = if (uri.port > 0) uri.port else 443
                    val path = if (uri.rawPath.isNullOrBlank()) "/dns-query" else uri.rawPath
                    Result.success(DnsEndpoint(trimmed, DnsTransportType.DOH, host, port, path))
                }
                trimmed.startsWith("tls://", ignoreCase = true) || trimmed.startsWith("dot://", ignoreCase = true) -> {
                    val clean = trimmed.removePrefix("tls://").removePrefix("TLS://").removePrefix("dot://").removePrefix("DOT://")
                    val parts = clean.split(":")
                    val host = parts[0].trim()
                    val port = if (parts.size > 1) parts[1].toIntOrNull() ?: 853 else 853
                    Result.success(DnsEndpoint(trimmed, DnsTransportType.DOT, host, port))
                }
                trimmed.startsWith("quic://", ignoreCase = true) || trimmed.startsWith("doq://", ignoreCase = true) -> {
                    val clean = trimmed.removePrefix("quic://").removePrefix("QUIC://").removePrefix("doq://").removePrefix("DOQ://")
                    val parts = clean.split(":")
                    val host = parts[0].trim()
                    val port = if (parts.size > 1) parts[1].toIntOrNull() ?: 853 else 853
                    Result.success(DnsEndpoint(trimmed, DnsTransportType.DOQ, host, port))
                }
                else -> {
                    val ipRes = validateIpAddress(trimmed)
                    if (ipRes.isSuccess) {
                        Result.success(DnsEndpoint(trimmed, DnsTransportType.PLAIN, trimmed, 53))
                    } else {
                        val domainRes = validateDomain(trimmed)
                        if (domainRes.isSuccess) {
                            val host = domainRes.getOrThrow()
                            Result.success(DnsEndpoint(trimmed, DnsTransportType.DOT, host, 853))
                        } else {
                            Result.failure(IllegalArgumentException("Invalid IP address, hostname, or DNS URL format"))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("Failed to parse DNS endpoint: ${e.message}"))
        }
    }

    fun validateIpAddress(ip: String): Result<String> {
        val trimmed = ip.trim()
        if (trimmed.isEmpty()) return Result.success("")
        val ipv4Regex = Regex("^([0-9]{1,3}\\.){3}[0-9]{1,3}\$")
        val ipv6Regex = Regex("^([0-9a-fA-F]{0,4}:){2,7}[0-9a-fA-F]{0,4}\$")
        if (ipv4Regex.matches(trimmed)) {
            val parts = trimmed.split(".")
            if (parts.all { it.toIntOrNull() in 0..255 }) {
                return Result.success(trimmed)
            }
        } else if (ipv6Regex.matches(trimmed) || trimmed == "::1") {
            return Result.success(trimmed)
        }
        return Result.failure(IllegalArgumentException("Invalid IPv4/IPv6 address format"))
    }

    fun validateStrategyArgs(args: Array<String>): Result<Unit> {
        if (args.isEmpty()) return Result.success(Unit)

        val valueOptions = setOf(
            "-i", "--ip",
            "-p", "--port",
            "-w", "--pidfile",
            "-I", "--conn-ip",
            "-b", "--buf-size",
            "-c", "--max-conn",
            "-x", "--debug",
            "-y", "--cache-file",
            "-u", "--cache-ttl",
            "-K", "--proto",
            "-H", "--hosts",
            "-j", "--ipset",
            "-V", "--pf",
            "-R", "--round",
            "-s", "--split",
            "-d", "--disorder",
            "-o", "--oob",
            "-q", "--disoob",
            "-f", "--fake",
            "-n", "--fake-sni",
            "-t", "--ttl",
            "-O", "--fake-offset",
            "-l", "--fake-data",
            "-Q", "--fake-tls-mod",
            "-e", "--oob-data",
            "-M", "--mod-http",
            "-r", "--tlsrec",
            "-m", "--tlsminor",
            "-a", "--udp-fake",
            "-g", "--def-ttl",
            "-W", "--await-int",
            "-P", "--protect-path",
            "-C", "--connect-to",
            "-A", "--auto",
            "-L", "--auto-mode",
            "-T", "--timeout",
            "-B", "--copy",
            "--wssize",
            "--wssize-scale",
            "--wssize-cutoff"
        )

        val flagOptions = setOf(
            "-N", "--no-domain",
            "-X", "--no-ipv6",
            "-U", "--no-udp",
            "-E", "--transparent",
            "-D", "--daemon",
            "-h", "--help",
            "-v", "--version",
            "-F", "--tfo",
            "-S", "--md5sig",
            "-J", "--block-quic",
            "-Y", "--drop-sack",
            "-Z", "--wait-send",
            "--wssize-retry",
            "--wssize-compensate"
        )

        var i = 0
        while (i < args.size) {
            val arg = args[i]
            if (arg.startsWith("-")) {
                if (flagOptions.contains(arg) || arg.startsWith("-Ar") || arg.startsWith("-At") || arg.startsWith("-As") || arg.startsWith("-An") || arg.startsWith("-Ac") || arg.startsWith("-#") || arg.startsWith("-/")) {
                    i++
                    continue
                }

                // Check attached options like -s1, -o1, -d1, -a5, -f1, -s1+s
                val isAttached = valueOptions.any { opt ->
                    opt.startsWith("-") && !opt.startsWith("--") && arg.startsWith(opt) && arg.length > opt.length
                }

                if (isAttached) {
                    i++
                    continue
                }

                if (valueOptions.contains(arg)) {
                    if (i + 1 >= args.size || args[i + 1].startsWith("-")) {
                        return Result.failure(IllegalArgumentException("Argument $arg requires a value"))
                    }
                    i += 2
                    continue
                }

                return Result.failure(IllegalArgumentException("Unknown or unsupported strategy argument: $arg"))
            }
            i++
        }
        return Result.success(Unit)
    }

    fun validateDomain(raw: String): Result<String> {
        val trimmed = raw.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("//")
            .lowercase()

        val withoutPath = trimmed.split("/", "?", "#").first().trim()
        val domainName = if (withoutPath.contains(":") && !withoutPath.startsWith("[")) {
            withoutPath.split(":").first()
        } else {
            withoutPath
        }

        if (domainName.isEmpty()) {
            return Result.failure(IllegalArgumentException("Domain name cannot be empty"))
        }

        if (domainName.contains(" ") || domainName.contains("\t") || domainName.contains("\n")) {
            return Result.failure(IllegalArgumentException("Domain name cannot contain spaces"))
        }

        val domainRegex = Regex("^[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}\$|^([0-9]{1,3}\\.){3}[0-9]{1,3}\$")
        if (!domainRegex.matches(domainName) && domainName != "localhost") {
            return Result.failure(IllegalArgumentException("Invalid hostname or IP address format"))
        }

        return Result.success(domainName)
    }

    fun parseCustomArgs(args: String): Array<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var quoteChar = '\u0000'
        var i = 0
        while (i < args.length) {
            val c = args[i]
            when {
                c == '\"' || c == '\'' -> {
                    if (inQuotes && c == quoteChar) {
                        inQuotes = false
                        quoteChar = '\u0000'
                    } else if (!inQuotes) {
                        inQuotes = true
                        quoteChar = c
                    } else {
                        current.append(c)
                    }
                }
                (c == ' ' || c == '\t' || c == '\n' || c == '\r') && !inQuotes -> {
                    if (current.isNotEmpty()) {
                        result.add(current.toString())
                        current.setLength(0)
                    }
                }
                else -> current.append(c)
            }
            i++
        }
        if (current.isNotEmpty()) result.add(current.toString())
        return result.toTypedArray()
    }

    val PRESETS = listOf(
        "Cloudflare" to listOf(
            "cloudflare.net", "cloudflare.com", "cloudflarecn.net", "cloudflare-ech.com"
        ),
        "Discord" to listOf(
            "dis.gd", "discord.co", "discord.gg", "discord.app", "discord.com", "discord.dev", "discord.new",
            "discord.gift", "discord.gifts", "discord.media", "discord.store", "discord.design", "discordapp.com",
            "discordapp.net", "discordcdn.com", "discordsez.com", "discordsays.com", "discordmerch.com", "discordpartygames.com",
            "discordactivities.com", "stable.dl2.discordapp.net", "cdn.discordapp.com", "media.discordapp.net",
            "router.discord.gg", "gateway.discord.gg", "gateway.discordapp.com",
            "discord-attachments-uploads-prd.storage.googleapis.com"
        ),
        "Torrent/Tools" to listOf(
            "rutracker.org", "nyaa.si", "rutor.org", "nnmclub.to", "speedtest.net", "ookla.com",
            "tntvillage.scambioetico.org", "piratebay.org", "thepiratebay.org", "1337x.to",
            "rarbg.to", "bt-chat.com", "torrentz.eu", "kickasstorrents.to", "extratorrent.cc",
            "torrentgalaxy.to", "yts.mx", "eztv.re", "limetorrents.pro", "zooqle.com",
            "tracker.opentrackr.org", "tracker.coppersurfer.tk", "tracker.leechers-paradise.org"
        ),
        "Socials" to listOf(
            "snapchat.com", "snap.com", "linkedin.com", "facebook.com", "fb.com", "fb.me", "fbcdn.net",
            "messenger.com", "meta.com", "instagram.com", "static.cdninstagram.com", "proton.me",
            "medium.com", "x.com", "twitter.com", "soundcloud.com"
        ),
        "Telegram" to listOf(
            "telegram.org", "core.telegram.org", "web.telegram.org", "webk.telegram.org", "my.telegram.org",
            "translations.telegram.org", "instantview.telegram.org", "blog.telegram.org", "comments.telegram.org",
            "verify.telegram.org", "login.telegram.org", "auth.telegram.org", "api.telegram.org",
            "promo.telegram.org", "desktop.telegram.org", "macos.telegram.org", "ios.telegram.org",
            "android.telegram.org", "reactions.telegram.org", "claims.telegram.org", "x.telegram.org",
            "help.telegram.org", "docs.telegram.org", "schema.telegram.org", "dev.telegram.org",
            "contest.telegram.org", "premium.telegram.org", "settings.telegram.org", "qr.telegram.org",
            "stickers.telegram.org", "emoji.telegram.org", "themes.telegram.org", "donate.telegram.org",
            "fragment.telegram.org", "ton.telegram.org", "wallet.telegram.org", "pay.telegram.org",
            "telegram.me", "telegram.dog", "telegra.ph", "telesco.pe", "web.telegram.me",
            "zws1.web.telegram.org", "zws2.web.telegram.org", "zws1.web.telegram.me", "zws2.web.telegram.me",
            "venus.web.telegram.org", "pluto.web.telegram.org", "aurora.web.telegram.org",
            "vesta.web.telegram.org", "voice.telegram.org", "cdn.telegram.org"
        ),
        "YouTube" to listOf(
            "youtu.be", "youtube.com", "googlevideo.com", "ytimg.com", "ggpht.com",
            "googleapis.com", "googleusercontent.com", "youtubei.googleapis.com",
            "yt3.ggpht.com", "yt4.ggpht.com", "i.ytimg.com", "i9.ytimg.com", "s.ytimg.com",
            "gvt1.com", "gvt2.com", "gvt3.com", "youtube-nocookie.com", "widevine.com",
            "nhacmp3.com.vn", "video.google.com"
        ),
        "RU Services" to listOf(
            "sferum.ru", "max.ru", "vk.ru", "yandex.ru", "rutube.ru", "ok.ru"
        )
    )
}

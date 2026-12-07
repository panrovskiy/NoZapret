package com.example.nozapret

import com.example.nozapret.core.Config
import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class UdpRelayAndDnsRegressionTest {

    data class Socks5UdpHeader(
        val rsv: Int,
        val frag: Int,
        val atyp: Int,
        val dstAddr: InetAddress?,
        val dstDomain: String?,
        val dstPort: Int,
        val payloadOffset: Int
    )

    private fun parseSocks5UdpHeader(buffer: ByteArray, length: Int): Socks5UdpHeader? {
        if (length < 10) return null
        val rsv = ((buffer[0].toInt() and 0xFF) shl 8) or (buffer[1].toInt() and 0xFF)
        val frag = buffer[2].toInt() and 0xFF
        val atyp = buffer[3].toInt() and 0xFF
        var offset = 4

        var dstAddr: InetAddress? = null
        var dstDomain: String? = null

        when (atyp) {
            1 -> { // IPv4
                val ipBytes = ByteArray(4)
                System.arraycopy(buffer, offset, ipBytes, 0, 4)
                dstAddr = InetAddress.getByAddress(ipBytes)
                offset += 4
            }
            3 -> { // Domain name
                val len = buffer[offset].toInt() and 0xFF
                offset += 1
                if (length < offset + len + 2) return null
                dstDomain = String(buffer, offset, len, Charsets.UTF_8)
                offset += len
            }
            4 -> { // IPv6
                if (length < 22) return null
                val ipBytes = ByteArray(16)
                System.arraycopy(buffer, offset, ipBytes, 0, 16)
                dstAddr = InetAddress.getByAddress(ipBytes)
                offset += 16
            }
            else -> return null
        }

        val port = ((buffer[offset].toInt() and 0xFF) shl 8) or (buffer[offset + 1].toInt() and 0xFF)
        offset += 2

        return Socks5UdpHeader(rsv, frag, atyp, dstAddr, dstDomain, port, offset)
    }

    private fun buildSocks5UdpHeader(dest: InetSocketAddress, payload: ByteArray): ByteArray {
        val ip = dest.address.address
        val isIpv4 = ip.size == 4
        val headerLen = if (isIpv4) 10 else 22
        val result = ByteArray(headerLen + payload.size)
        result[0] = 0 // RSV
        result[1] = 0 // RSV
        result[2] = 0 // FRAG
        result[3] = if (isIpv4) 1 else 4 // ATYP
        System.arraycopy(ip, 0, result, 4, ip.size)
        val portOffset = 4 + ip.size
        result[portOffset] = (dest.port shr 8).toByte()
        result[portOffset + 1] = (dest.port and 0xFF).toByte()
        System.arraycopy(payload, 0, result, headerLen, payload.size)
        return result
    }

    @Test
    fun testSocks5UdpHeaderParsingIpv4() {
        val payload = "Hello UDP".toByteArray()
        val dest = InetSocketAddress(InetAddress.getByName("142.250.180.206"), 443)
        val packet = buildSocks5UdpHeader(dest, payload)

        val parsed = parseSocks5UdpHeader(packet, packet.size)
        assertNotNull(parsed)
        assertEquals(0, parsed!!.rsv)
        assertEquals(0, parsed.frag)
        assertEquals(1, parsed.atyp)
        assertEquals("142.250.180.206", parsed.dstAddr?.hostAddress)
        assertEquals(443, parsed.dstPort)
        assertEquals(10, parsed.payloadOffset)
    }

    @Test
    fun testSocks5UdpHeaderParsingIpv6() {
        val payload = "IPv6 Payload".toByteArray()
        val dest = InetSocketAddress(InetAddress.getByName("2001:4860:4860::8888"), 53)
        val packet = buildSocks5UdpHeader(dest, payload)

        val parsed = parseSocks5UdpHeader(packet, packet.size)
        assertNotNull(parsed)
        assertEquals(4, parsed!!.atyp)
        assertEquals(53, parsed.dstPort)
        assertEquals(22, parsed.payloadOffset)
    }

    @Test
    fun testMultiDestinationUnconnectedUdpRelay() {
        // Create 3 independent mock destination UDP echo servers
        val server1 = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val server2 = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val server3 = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))

        val port1 = server1.localPort
        val port2 = server2.localPort
        val port3 = server3.localPort

        val latch = CountDownLatch(3)
        val serverThreads = listOf(server1, server2, server3).mapIndexed { idx, socket ->
            Thread {
                val buf = ByteArray(1024)
                val pkt = DatagramPacket(buf, buf.size)
                socket.soTimeout = 2000
                try {
                    socket.receive(pkt)
                    val resp = "RESP-$idx".toByteArray()
                    val reply = DatagramPacket(resp, resp.size, pkt.address, pkt.port)
                    socket.send(reply)
                    latch.countDown()
                } catch (_: Exception) {}
            }
        }
        serverThreads.forEach { it.start() }

        // Test relay socket (UNCONNECTED) sending interleaved traffic to all 3 servers
        val relaySocket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))

        val target1 = InetSocketAddress(InetAddress.getByName("127.0.0.1"), port1)
        val target2 = InetSocketAddress(InetAddress.getByName("127.0.0.1"), port2)
        val target3 = InetSocketAddress(InetAddress.getByName("127.0.0.1"), port3)

        val msg1 = "MSG1".toByteArray()
        val msg2 = "MSG2".toByteArray()
        val msg3 = "MSG3".toByteArray()

        relaySocket.send(DatagramPacket(msg1, msg1.size, target1.address, target1.port))
        relaySocket.send(DatagramPacket(msg2, msg2.size, target2.address, target2.port))
        relaySocket.send(DatagramPacket(msg3, msg3.size, target3.address, target3.port))

        val allServersResponded = latch.await(3, TimeUnit.SECONDS)
        assertTrue("All 3 UDP destination servers must receive and process datagrams concurrently", allServersResponded)

        // Verify incoming responses on the unconnected relay socket from all 3 sources
        val receivedSenders = mutableSetOf<Int>()
        relaySocket.soTimeout = 2000
        val rxBuf = ByteArray(1024)
        repeat(3) {
            val rxPkt = DatagramPacket(rxBuf, rxBuf.size)
            try {
                relaySocket.receive(rxPkt)
                receivedSenders.add(rxPkt.port)
            } catch (_: Exception) {}
        }

        relaySocket.close()
        server1.close()
        server2.close()
        server3.close()

        assertEquals(3, receivedSenders.size)
        assertTrue(receivedSenders.contains(port1))
        assertTrue(receivedSenders.contains(port2))
        assertTrue(receivedSenders.contains(port3))
    }

    @Test
    fun testGooglevideoHostnameSemanticsPreserved() {
        for (rr in 1..8) {
            val originalGgcHostname = "rr$rr---sn-8ph2xajvh-3ggl.googlevideo.com"
            // Ensure hostname validation is preserved for TLS SNI and HTTP Host for rr1..rr8
            val domainVal = Config.validateDomain(originalGgcHostname)
            assertTrue(domainVal.isSuccess)
            assertEquals(originalGgcHostname, domainVal.getOrNull())
        }

        // Verify that YouTube WS strategy args include WS split arguments and --block-quic
        val args = Config.getStrategyArgs("YouTube WS", enableQuic = false)
        assertTrue(args.contains("-o1"))
        assertTrue(args.contains("-d1"))
        assertTrue(args.contains("-s1+s"))
        assertTrue(args.contains("--block-quic"))
    }

    @Test
    fun testPcapdroidRr6AndRedirectorDesyncArgs() {
        val autoArgs = Config.getStrategyArgs("Auto (Recommended)", enableQuic = false)
        assertTrue("Auto strategy must include --fake flag to trigger DESYNC_FAKE", autoArgs.contains("--fake") || autoArgs.contains("-f"))
        assertTrue("Auto strategy must include fake sni domain", autoArgs.contains("-n") || autoArgs.contains("--fake-sni"))
        assertTrue("Auto strategy must block QUIC to force TCP fallback", autoArgs.contains("--block-quic"))

        val youtubeWsArgs = Config.getStrategyArgs("YouTube WS", enableQuic = false)
        assertTrue("YouTube WS strategy must contain -s1+s", youtubeWsArgs.contains("-s1+s"))

        val youtubeWsAltArgs = Config.getStrategyArgs("YouTube WS (ALT)", enableQuic = false)
        assertTrue("YouTube WS (ALT) strategy must contain -s1+s", youtubeWsAltArgs.contains("-s1+s"))

        val youtubeWsAlt2Args = Config.getStrategyArgs("YouTube WS (ALT 2)", enableQuic = false)
        assertTrue("YouTube WS (ALT 2) strategy must contain -s1+s", youtubeWsAlt2Args.contains("-s1+s"))

        val youtubeWsAlt3Args = Config.getStrategyArgs("YouTube WS (ALT 3)", enableQuic = false)
        assertTrue("YouTube WS (ALT 3) strategy must contain -s1+s", youtubeWsAlt3Args.contains("-s1+s"))
    }
}

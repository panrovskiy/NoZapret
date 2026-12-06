package com.example.nozapret.core

import android.util.Log

class HevSocks5Tunnel {
    companion object {
        private var isLoaded = false
        fun loadLibrary() {
            if (!isLoaded) {
                try {
                    // We consolidated everything into the 'byedpi' shared library in CMakeLists.txt
                    System.loadLibrary("byedpi")
                    isLoaded = true
                } catch (e: UnsatisfiedLinkError) {
                    Log.e("HevSocks5Tunnel", "Native library byedpi (with TProxy) not found: ${e.message}")
                }
            }
        }
    }

    init {
        loadLibrary()
    }


    fun start(configPath: String, fd: Int): Int {
        return if (isLoaded) {
            TProxyStartService(configPath, fd)
        } else {
            -1
        }
    }

    fun stop() {
        if (isLoaded) {
            TProxyStopService()
        }
    }

    fun isRunning(): Boolean {
        return if (isLoaded) jniIsRunning() else false
    }

    data class TunnelStats(
        val rxBytes: Long = 0L,
        val txBytes: Long = 0L,
        val rxPackets: Long = 0L,
        val txPackets: Long = 0L,
        val activeSessions: Long = 0L,
        val lastActivityMs: Long = 0L
    )

    fun getDetailedStats(): TunnelStats {
        val raw = getStats()
        return if (raw.size >= 6) {
            TunnelStats(
                rxBytes = raw[0],
                txBytes = raw[1],
                rxPackets = raw[2],
                txPackets = raw[3],
                activeSessions = raw[4],
                lastActivityMs = raw[5]
            )
        } else if (raw.size >= 2) {
            TunnelStats(rxBytes = raw[0], txBytes = raw[1])
        } else {
            TunnelStats()
        }
    }

    fun getStats(): LongArray {
        return if (isLoaded) {
            try {
                TProxyGetStats()
            } catch (_: Exception) {
                longArrayOf(0L, 0L, 0L, 0L, 0L, 0L)
            }
        } else {
            longArrayOf(0L, 0L, 0L, 0L, 0L, 0L)
        }
    }

    private external fun TProxyStartService(configPath: String, fd: Int): Int
    private external fun TProxyStopService()
    private external fun TProxyGetStats(): LongArray
    private external fun jniIsRunning(): Boolean
}

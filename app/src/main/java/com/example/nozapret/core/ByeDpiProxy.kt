package com.example.nozapret.core

class ByeDpiProxy {
    
    companion object {
        private var isLoaded = false
        fun loadLibrary() {
            if (!isLoaded) {
                try {
                    System.loadLibrary("byedpi")
                    isLoaded = true
                } catch (e: UnsatisfiedLinkError) {
                    AppLogger.e("ByeDpiProxy", "Native library byedpi not found: ${e.message}")
                }
            }
        }
    }

    init {
        loadLibrary()
    }

    fun start(args: Array<String>): Int {
        AppLogger.d("ByeDpiProxy", "Starting proxy with args: ${args.joinToString(" ")}")
        return if (isLoaded) {
            try {
                jniStartProxy(args)
            } catch (e: Exception) {
                AppLogger.e("ByeDpiProxy", "Exception in jniStartProxy", e)
                -1
            }
        } else {
            -1
        }
    }

    fun stop() {
        AppLogger.d("ByeDpiProxy", "Stopping proxy")
        if (isLoaded) {
            jniStopProxy()
        }
    }

    fun cleanup() {
        AppLogger.d("ByeDpiProxy", "Cleaning up native proxy state")
        if (isLoaded) {
            jniCleanup()
        }
    }
    
    fun forceClose(): Int {
        AppLogger.d("ByeDpiProxy", "Force closing proxy")
        return if (isLoaded) {
            jniForceClose()
        } else {
            -1
        }
    }

    fun isRunning(): Boolean {
        return if (isLoaded) jniIsRunning() else false
    }

    private external fun jniStartProxy(args: Array<String>): Int
    private external fun jniStopProxy()
    private external fun jniCleanup()
    private external fun jniForceClose(): Int
    private external fun jniIsRunning(): Boolean
}

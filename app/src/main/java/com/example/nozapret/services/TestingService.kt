package com.example.nozapret.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.nozapret.MainActivity
import com.example.nozapret.MainViewModel
import com.example.nozapret.R
import com.example.nozapret.core.StrategyTester
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class TestingService : Service() {
    private val TAG = "TestingService"
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.Main + serviceJob)
    
    private lateinit var strategyTester: StrategyTester
    private var currentTestJob: Job? = null

    companion object {
        const val ACTION_START_TEST = "ACTION_START_TEST"
        const val ACTION_START_TEST_BATCH = "ACTION_START_TEST_BATCH"
        const val ACTION_STOP_TEST = "ACTION_STOP_TEST"
        const val EXTRA_STRATEGY = "strategy"
        const val EXTRA_STRATEGIES = "strategies"
        const val EXTRA_CUSTOM_ARGS = "custom_args"
        const val EXTRA_SITES = "sites"
        const val EXTRA_ENABLE_QUIC = "enable_quic"
        const val EXTRA_DNS_SERVER = "dns_server"

        data class TestStatus(
            val strategyName: String = "",
            val success: Int = 0,
            val tested: Int = 0,
            val total: Int = 0,
            val isRunning: Boolean = false,
            val lastSite: String = "",
            val lastResult: MainViewModel.TlsTestResult? = null
        )

        private val _statusFlow = MutableStateFlow(TestStatus())
        val statusFlow = _statusFlow.asStateFlow()
        
        @Volatile
        var isRunning = false
            private set
    }

    override fun onCreate() {
        super.onCreate()
        strategyTester = StrategyTester(application)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_TEST -> {
                val strategy = intent.getStringExtra(EXTRA_STRATEGY) ?: return START_NOT_STICKY
                val customArgs = intent.getStringExtra(EXTRA_CUSTOM_ARGS) ?: ""
                val enableQuic = intent.getBooleanExtra(EXTRA_ENABLE_QUIC, true)
                val dnsServer = intent.getStringExtra(EXTRA_DNS_SERVER) ?: "1.1.1.1"
                val sites = intent.getStringArrayListExtra(EXTRA_SITES) ?: arrayListOf()
                
                handleStartTest(strategy, customArgs, enableQuic, dnsServer, sites)
            }
            ACTION_START_TEST_BATCH -> {
                val strategies = intent.getStringArrayListExtra(EXTRA_STRATEGIES) ?: return START_NOT_STICKY
                val customArgs = intent.getStringExtra(EXTRA_CUSTOM_ARGS) ?: ""
                val enableQuic = intent.getBooleanExtra(EXTRA_ENABLE_QUIC, true)
                val dnsServer = intent.getStringExtra(EXTRA_DNS_SERVER) ?: "1.1.1.1"
                val sites = intent.getStringArrayListExtra(EXTRA_SITES) ?: arrayListOf()
                
                handleStartBatch(strategies, customArgs, enableQuic, dnsServer, sites)
            }
            ACTION_STOP_TEST -> {
                handleStopTest()
            }
        }
        return START_NOT_STICKY
    }

    private fun handleStartBatch(strategies: List<String>, customArgs: String, enableQuic: Boolean, dnsServer: String, sites: List<String>) {
        val previousJob = currentTestJob
        currentTestJob = null

        val notification = createNotification(getString(R.string.testing_starting_hint))
        startForegroundServiceCompat(notification)

        var newJob: Job? = null
        newJob = serviceScope.launch {
            if (previousJob != null && previousJob.isActive) {
                previousJob.cancel()
                previousJob.join()
            }
            isRunning = true

            try {
                strategies.forEach { strategy ->
                    if (!isActive) return@forEach
                    _statusFlow.value = TestStatus(strategyName = strategy, total = sites.size, isRunning = true)
                    updateNotification(strategy, 0, 0, sites.size)

                    strategyTester.testStrategy(
                        strategy, sites, customArgs, enableQuic, dnsServer,
                        onResult = { site, result, s, t, total ->
                            if (isActive) {
                                _statusFlow.value = _statusFlow.value.copy(
                                    lastSite = site,
                                    lastResult = result,
                                    success = s,
                                    tested = t,
                                    total = total
                                )
                                updateNotification(strategy, s, t, total)
                            }
                        }
                    )
                    delay(150L)
                }
            } catch (e: Exception) {
                if (e !is CancellationException) {
                    Log.e(TAG, "Error during batch test", e)
                }
            } finally {
                withContext(NonCancellable) {
                    if (currentTestJob === newJob) {
                        val finalStatus = _statusFlow.value
                        try {
                            showBatchFinishedNotification(finalStatus.success, finalStatus.total)
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to show completion notification", e)
                        }
                        isRunning = false
                        _statusFlow.value = finalStatus.copy(isRunning = false)
                        val manager = getSystemService(NotificationManager::class.java)
                        manager.cancel(2)
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
        currentTestJob = newJob
    }

    private fun handleStartTest(strategy: String, customArgs: String, enableQuic: Boolean, dnsServer: String, sites: List<String>) {
        if (isRunning && _statusFlow.value.strategyName == strategy && _statusFlow.value.isRunning) return

        val previousJob = currentTestJob
        currentTestJob = null

        val notification = createNotification(getString(R.string.testing_starting_hint))
        startForegroundServiceCompat(notification)

        var newJob: Job? = null
        newJob = serviceScope.launch {
            if (previousJob != null && previousJob.isActive) {
                previousJob.cancel()
                previousJob.join()
            }
            isRunning = true
            _statusFlow.value = TestStatus(strategyName = strategy, total = sites.size, isRunning = true)

            try {
                strategyTester.testStrategy(
                    strategy, sites, customArgs, enableQuic, dnsServer,
                    onResult = { site, result, s, t, total ->
                        if (isActive) {
                            _statusFlow.value = _statusFlow.value.copy(
                                lastSite = site,
                                lastResult = result,
                                success = s,
                                tested = t,
                                total = total
                            )
                            updateNotification(strategy, s, t, total)
                        }
                    }
                )
            } catch (e: Exception) {
                if (e !is CancellationException) {
                    Log.e(TAG, "Error during test task", e)
                }
            } finally {
                withContext(NonCancellable) {
                    if (currentTestJob === newJob) {
                        val finalStatus = _statusFlow.value
                        try {
                            showFinishedNotification(strategy, finalStatus.success, finalStatus.total)
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to show completion notification", e)
                        }
                        isRunning = false
                        _statusFlow.value = finalStatus.copy(isRunning = false)
                        val manager = getSystemService(NotificationManager::class.java)
                        manager.cancel(2)
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
        currentTestJob = newJob
    }

    private fun startForegroundServiceCompat(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(2, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(2, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start foreground service", e)
        }
    }

    private fun handleStopTest() {
        Log.d(TAG, "[CLEANUP] Stop test requested")
        val jobToCancel = currentTestJob
        currentTestJob = null
        isRunning = false
        _statusFlow.value = _statusFlow.value.copy(isRunning = false)

        serviceScope.launch {
            withContext(NonCancellable) {
                if (jobToCancel != null && jobToCancel.isActive) {
                    jobToCancel.cancel()
                    jobToCancel.join()
                }
                if (currentTestJob == null && !isRunning) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            "testing_channel", "Strategy Testing", NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)

        val completeChannel = NotificationChannel(
            "testing_complete_channel", "Test Completion", NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Notification shown when strategy testing completes"
        }
        manager.createNotificationChannel(completeChannel)
    }

    private fun createNotification(content: String): android.app.Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)

        val stopIntent = Intent(this, TestingService::class.java).apply { action = ACTION_STOP_TEST }
        val stopPendingIntent = PendingIntent.getService(this, 4, stopIntent, PendingIntent.FLAG_IMMUTABLE)

        return NotificationCompat.Builder(this, "testing_channel")
            .setContentTitle("Testing Strategy")
            .setContentText(content)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.btn_stop), stopPendingIntent)
            .build()
    }

    private var lastNotificationUpdate = 0L

    private fun updateNotification(strategy: String, success: Int, tested: Int, total: Int) {
        try {
            val now = System.currentTimeMillis()
            if (now - lastNotificationUpdate < 1000 && tested < total) return // Throttle to 1s
            lastNotificationUpdate = now

            val content = getString(R.string.notification_testing_text, tested, total, success)
            val notification = NotificationCompat.Builder(this, "testing_channel")
                .setContentTitle(getString(R.string.notification_testing_title, strategy))
                .setContentText(content)
                .setSmallIcon(R.drawable.ic_stat_vpn)
                .setOngoing(true)
                .setProgress(total, tested, false)
                .build()
            
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(2, notification)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to update notification", e)
        }
    }

    private fun showFinishedNotification(strategy: String, success: Int, total: Int) {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(this, 1002, intent, PendingIntent.FLAG_IMMUTABLE)

        val content = getString(R.string.notification_testing_complete_text, success, total)
        val notification = NotificationCompat.Builder(this, "testing_complete_channel")
            .setContentTitle(getString(R.string.notification_testing_complete_title, strategy))
            .setContentText(content)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(3, notification)
    }

    private fun showBatchFinishedNotification(success: Int, total: Int) {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(this, 1003, intent, PendingIntent.FLAG_IMMUTABLE)

        val content = getString(R.string.notification_batch_testing_complete_text)
        val notification = NotificationCompat.Builder(this, "testing_complete_channel")
            .setContentTitle(getString(R.string.notification_batch_testing_complete_title))
            .setContentText(content)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        
        val manager = getSystemService(NotificationManager::class.java)
        manager.cancel(2)
        manager.notify(3, notification)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Log.d(TAG, "[CLEANUP] TestingService onDestroy")
        val jobToCancel = currentTestJob
        currentTestJob = null
        jobToCancel?.cancel()
        serviceJob.cancelChildren()
        isRunning = false
        _statusFlow.value = _statusFlow.value.copy(isRunning = false)
        super.onDestroy()
    }
}

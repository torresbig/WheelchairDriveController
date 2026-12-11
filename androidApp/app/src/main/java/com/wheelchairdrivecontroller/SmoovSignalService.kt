package com.wheelchairdrivecontroller

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.wheelchairdrivecontroller.ble.SmoovBleController
import com.wheelchairdrivecontroller.ble.SmoovSignalMonitor
import com.wheelchairdrivecontroller.logging.SmoovLogger
import java.lang.ref.WeakReference

class SmoovSignalService : Service() {
    companion object {
        private const val PREFS = "signal_monitor"
        private const val INTERRUPTED = "interrupted"
        private const val SERVICE_CHANNEL = "signal_service"
        private const val WARNING_CHANNEL = "signal_warning"
        private const val SERVICE_ID = 401
        private const val WARNING_ID = 402
        private const val INTERVAL_MS = 5_000L
        private const val FRESH_MS = 20_000L
        private const val CONNECT_TIMEOUT_MS = 30_000L
        private const val STANDBY_TIMEOUT_MS = 15_000L

        var active = false
            private set
        var controller: SmoovBleController? = null
            private set
        private var activityOwner: WeakReference<Any>? = null
        private var stopping = false
        private var current: SmoovSignalService? = null
        var status: String? = null
            private set
        var rssi: Int? = null
            private set
        var rssiAt: Long = -1
            private set
        var recoveryPending = false
            private set

        fun interrupted(context: Context): Boolean =
            context.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(INTERRUPTED, false)

        fun clearInterruption(context: Context): Boolean =
            context.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(INTERRUPTED, false).commit()

        fun start(context: Context, ble: SmoovBleController, standby: Int, warning: Int, recovery: Int): Boolean {
            if (active || stopping) return false
            SmoovSignalMonitor(standby, warning, recovery)
            if (!context.getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean(INTERRUPTED, true).commit()) return false
            controller = ble
            active = true
            status = context.getString(R.string.signal_starting)
            rssi = null
            rssiAt = -1
            recoveryPending = false
            SmoovLogger.i("SmoovSignalService", "Service start requested: standby=$standby warning=$warning recovery=$recovery")
            val intent = Intent(context, SmoovSignalService::class.java)
                .putExtra("standby", standby)
                .putExtra("warning", warning)
                .putExtra("recovery", recovery)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: IllegalStateException) {
                active = false
                controller = null
                clearInterruption(context)
                SmoovLogger.e("SmoovSignalService", "Failed to start foreground service: IllegalStateException", e)
                return false
            } catch (e: SecurityException) {
                active = false
                controller = null
                clearInterruption(context)
                SmoovLogger.e("SmoovSignalService", "Failed to start foreground service: SecurityException", e)
                return false
            }
            return true
        }

        fun stop(context: Context): Boolean {
            if (!clearInterruption(context)) return false
            active = false
            stopping = true
            SmoovLogger.i("SmoovSignalService", "Service stop requested")
            context.stopService(Intent(context, SmoovSignalService::class.java))
            return true
        }

        fun attachActivity(owner: Any) {
            activityOwner = WeakReference(owner)
        }

        fun detachActivity(owner: Any) {
            if (activityOwner?.get() === owner) activityOwner = null
        }

        fun isFresh(): Boolean = rssi != null && rssiAt >= 0 &&
            SystemClock.elapsedRealtime() - rssiAt in 0..FRESH_MS

        fun warningsAvailable(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !manager.areNotificationsEnabled()) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = manager.getNotificationChannel(WARNING_CHANNEL)
                if (channel != null &&
                    (channel.importance < NotificationManager.IMPORTANCE_DEFAULT || channel.sound == null)) return false
            }
            return true
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var ble: SmoovBleController
    private lateinit var monitor: SmoovSignalMonitor
    private var recovery = 0
    private var address: String? = null
    private var recovering = false
    private var standbyRequested = false
    private var standbyAt = 0L
    private var probeStarted = false
    private var wakePending = false
    private var hadControl = false
    private var connectionStartedAt = 0L
    private var nextConnectionAt = 0L
    private var connectionAttempts = 0
    private var controlConnectedAt = 0L
    private var probeStartedAt = 0L
    private var wakeStartedAt = 0L
    private var standbyUnconfirmed = false
    private var wakeTimedOut = false

    private val tick = object : Runnable {
        override fun run() {
            if (!active || current !== this@SmoovSignalService) return
            if (!bluetoothAvailable()) {
                fail(getString(R.string.signal_bluetooth_lost))
                return
            }
            val now = SystemClock.elapsedRealtime()
            val controlConnected = ble.isControlEndpointConnected
            if (hadControl && !controlConnected) {
                hadControl = false
                recovering = true
                recoveryPending = true
                probeStarted = false
                wakePending = false
                standbyUnconfirmed = true
                ble.setSignalSpeedBlocked(true)
                monitor.invalidate()
                rssi = null
                ble.disconnect()
                connectionStartedAt = 0
                controlConnectedAt = 0
                SmoovLogger.w("SmoovSignalService", "Lost control connection, starting recovery")
            }
            if (controlConnected && !hadControl) {
                hadControl = true
                controlConnectedAt = now
                SmoovLogger.i("SmoovSignalService", "Control connection established")
            }
            if (recovering && !controlConnected) {
                reconnect(now)
            }
            if (recovering && controlConnected && !wakePending && !ble.isSignalSessionPending &&
                ((probeStarted && now - probeStartedAt >= CONNECT_TIMEOUT_MS) ||
                    (!probeStarted && !ble.canStartControlEndpointProbe() &&
                        now - controlConnectedAt >= CONNECT_TIMEOUT_MS))) {
                setStatus(R.string.signal_probe_failed)
                ble.disconnect()
                hadControl = false
                controlConnectedAt = 0
                probeStarted = false
                connectionStartedAt = 0
                monitor.invalidate()
                rssi = null
                rssiAt = -1
                SmoovLogger.e("SmoovSignalService", "Recovery probe failed, disconnecting")
            } else if (standbyRequested && !recovering && !ble.isControlUnitInStandby &&
                !standbyUnconfirmed && now - standbyAt >= STANDBY_TIMEOUT_MS) {
                standbyUnconfirmed = true
                warn(R.string.signal_standby_unconfirmed)
                SmoovLogger.w("SmoovSignalService", "Standby not confirmed within timeout")
            }
            if (wakePending && !wakeTimedOut && now - wakeStartedAt >= CONNECT_TIMEOUT_MS) {
                wakeTimedOut = true
                warn(R.string.signal_resume_failed)
                SmoovLogger.e("SmoovSignalService", "Wake/resume timed out")
            }
            if (wakePending && ble.getControlUnitSystemMode() == 1 && !ble.isWakeConfirmationPending) {
                SmoovLogger.i("SmoovSignalService", "Active mode confirmed, finishing recovery")
                finishRecovery()
            }
            if (controlConnected) {
                ble.readControlSignal(object : SmoovBleController.SignalCallback {
                    override fun onSignal(value: Int) {
                        if (!active || current !== this@SmoovSignalService) return
                        rssi = value
                        rssiAt = SystemClock.elapsedRealtime()
                        if (wakePending) {
                            advanceRecovery(rssiAt)
                            return
                        }
                        val event = monitor.sample(value, rssiAt)
                        when (event) {
                            SmoovSignalMonitor.Event.WARNING -> warn(R.string.signal_weak)
                            SmoovSignalMonitor.Event.STANDBY -> requestStandby()
                            SmoovSignalMonitor.Event.RECOVERED -> {
                                if (!recovering && !standbyRequested) setStatus(R.string.signal_good)
                            }
                            SmoovSignalMonitor.Event.NONE -> Unit
                        }
                        advanceRecovery(rssiAt)
                    }

                    override fun onSignalUnavailable(reason: String) {
                        if (!active || current !== this@SmoovSignalService) return
                        rssi = null
                        rssiAt = -1
                        monitor.invalidate()
                        setStatus(getString(R.string.signal_unavailable_reason, reason))
                    }

                    override fun onSignalTimeout() {
                        if (!active || current !== this@SmoovSignalService) return
                        handleSignalTimeout()
                    }
                })
            } else {
                rssi = null
                rssiAt = -1
                monitor.invalidate()
            }
            handler.postDelayed(this, INTERVAL_MS)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val shared = controller
        if (!active || shared == null || intent == null ||
            !intent.hasExtra("standby") || !intent.hasExtra("warning") || !intent.hasExtra("recovery")) {
            SmoovLogger.w("SmoovSignalService", "onStartCommand: invalid intent or not active, stopping self")
            stopSelf()
            return START_NOT_STICKY
        }
        ble = shared
        current = this
        val standby = intent.getIntExtra("standby", 0)
        val warning = intent.getIntExtra("warning", 0)
        recovery = intent.getIntExtra("recovery", 0)
        try {
            monitor = SmoovSignalMonitor(standby, warning, recovery)
            address = ble.keyStore.loadDeviceAddress()
        } catch (e: IllegalArgumentException) {
            SmoovLogger.e("SmoovSignalService", "Invalid signal configuration", e)
            fail(getString(R.string.signal_configuration_error))
            return START_NOT_STICKY
        } catch (e: IllegalStateException) {
            SmoovLogger.e("SmoovSignalService", "Failed to read stored setup", e)
            fail(getString(R.string.saved_setup_read_error))
            return START_NOT_STICKY
        }
        if (address == null) {
            SmoovLogger.e("SmoovSignalService", "No device address stored")
            fail(getString(R.string.reconnect_no_address))
            return START_NOT_STICKY
        }
        createChannels()
        try {
            startForeground(SERVICE_ID, notification(getString(R.string.signal_running), SERVICE_CHANNEL))
        } catch (e: SecurityException) {
            SmoovLogger.e("SmoovSignalService", "SecurityException starting foreground", e)
            fail(getString(R.string.signal_bluetooth_lost))
            return START_NOT_STICKY
        } catch (e: IllegalStateException) {
            SmoovLogger.e("SmoovSignalService", "IllegalStateException starting foreground", e)
            fail(getString(R.string.signal_start_failed))
            return START_NOT_STICKY
        }
        hadControl = ble.isControlEndpointConnected
        SmoovLogger.i("SmoovSignalService", "Service started: standby=$standby warning=$warning recovery=$recovery address=$address hadControl=$hadControl")
        setStatus(R.string.signal_running)
        handler.post(tick)
        return START_NOT_STICKY
    }

    private fun reconnect(now: Long) {
        if (ble.connectionState == SmoovBleController.ConnectionState.DISCONNECTED) {
            connectionStartedAt = 0
            if (now < nextConnectionAt) return
            if (connectionAttempts >= 10) {
                fail(getString(R.string.reconnect_failed))
                return
            }
            connectionAttempts++
            nextConnectionAt = now + minOf(30_000L, connectionAttempts * 5_000L)
            setStatus(R.string.signal_reconnecting)
            if (ble.connect(address)) connectionStartedAt = now
            return
        }
        if (connectionStartedAt != 0L && now - connectionStartedAt >= CONNECT_TIMEOUT_MS) {
            setStatus(R.string.signal_connection_timeout)
            ble.disconnect()
            connectionStartedAt = 0
            return
        }
        if (ble.isAesCommunicationReady && ble.canSwitchToControlEndpoint()) {
            setStatus(R.string.signal_passive_connecting)
            if (!ble.startPassiveControlEndpoint()) setStatus(R.string.signal_passive_failed)
        }
    }

    private fun requestStandby() {
        if (recovering || standbyRequested) return
        standbyRequested = true
        recoveryPending = true
        standbyAt = SystemClock.elapsedRealtime()
        ble.setSignalSpeedBlocked(true)
        SmoovLogger.i("SmoovSignalService", "Requesting standby due to weak signal")
        warn(R.string.signal_standby_requested)
        if (!ble.stop32(true)) {
            standbyUnconfirmed = true
            warn(R.string.signal_standby_unconfirmed)
            SmoovLogger.w("SmoovSignalService", "Standby command failed")
        }
    }

    private fun handleSignalTimeout() {
        rssi = null
        rssiAt = -1
        monitor.invalidate()
        recovering = true
        recoveryPending = true
        standbyUnconfirmed = true
        probeStarted = false
        wakePending = false
        ble.setSignalSpeedBlocked(true)
        SmoovLogger.e("SmoovSignalService", "Signal measurement timeout, starting recovery")
        warn(R.string.signal_measurement_timeout)
        ble.disconnect()
        hadControl = false
        controlConnectedAt = 0
        connectionStartedAt = 0
    }

    private fun advanceRecovery(now: Long) {
        if (wakePending) {
            if (ble.getControlUnitSystemMode() == 1 && !ble.isWakeConfirmationPending) {
                SmoovLogger.i("SmoovSignalService", "Wake pending, active mode confirmed")
                finishRecovery()
            }
            return
        }
        if (!monitor.hasStableRecovery() || !isFresh() || (rssi ?: Int.MIN_VALUE) < recovery) return
        if (recovering) {
            if (ble.isSignalSessionPending) {
                if (ble.releaseSignalSession()) {
                    wakePending = true
                    wakeTimedOut = false
                    wakeStartedAt = now
                    SmoovLogger.i("SmoovSignalService", "Signal session released, requesting resume")
                    setStatus(R.string.signal_resume_requested)
                } else {
                    SmoovLogger.w("SmoovSignalService", "Failed to release signal session")
                    setStatus(R.string.signal_resume_failed)
                }
            } else if (!probeStarted && ble.canStartControlEndpointProbe()) {
                probeStarted = true
                probeStartedAt = now
                monitor.invalidate()
                SmoovLogger.i("SmoovSignalService", "Starting control endpoint probe")
                setStatus(R.string.signal_probe_started)
                if (!ble.startControlEndpointProbe()) {
                    SmoovLogger.w("SmoovSignalService", "Failed to start control endpoint probe")
                    setStatus(R.string.signal_probe_failed)
                }
            } else if (ble.isControlUnitReadyForCommands && ble.getControlUnitSystemMode() == 1) {
                SmoovLogger.i("SmoovSignalService", "Control unit ready and active, finishing recovery")
                finishRecovery()
            }
            return
        }
        if (!standbyRequested) return
        if (ble.isControlUnitInStandby) {
            standbyUnconfirmed = false
            if (ble.wakeControlUnit32()) {
                wakePending = true
                wakeTimedOut = false
                wakeStartedAt = now
                SmoovLogger.i("SmoovSignalService", "Wake command sent, waiting for confirmation")
                setStatus(R.string.signal_resume_requested)
            } else {
                SmoovLogger.w("SmoovSignalService", "Wake command failed")
                setStatus(R.string.signal_resume_failed)
            }
        } else if (now - standbyAt >= STANDBY_TIMEOUT_MS) {
            recovering = true
            probeStarted = false
            monitor.invalidate()
            rssi = null
            SmoovLogger.w("SmoovSignalService", "Standby timeout, transitioning to recovery")
            setStatus(R.string.signal_standby_unconfirmed)
            ble.disconnect()
            hadControl = false
            connectionStartedAt = 0
        }
    }

    private fun finishRecovery() {
        SmoovLogger.i("SmoovSignalService", "Recovery finished, active mode resumed")
        recovering = false
        recoveryPending = false
        standbyRequested = false
        probeStarted = false
        wakePending = false
        wakeTimedOut = false
        standbyUnconfirmed = false
        ble.setSignalSpeedBlocked(false)
        monitor.rearm()
        connectionAttempts = 0
        connectionStartedAt = 0
        setStatus(R.string.signal_resumed)
    }

    private fun bluetoothAvailable(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED) return false
        return try {
            (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter?.isEnabled == true
        } catch (e: SecurityException) {
            false
        }
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(
            SERVICE_CHANNEL, getString(R.string.signal_channel_service), NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(
            WARNING_CHANNEL, getString(R.string.signal_channel_warning), NotificationManager.IMPORTANCE_HIGH))
    }

    private fun notification(message: String, channel: String) =
        NotificationCompat.Builder(this, channel)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(PendingIntent.getActivity(this, 0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(channel == SERVICE_CHANNEL)
            .setAutoCancel(channel == WARNING_CHANNEL)
            .build()

    private fun setStatus(id: Int) = setStatus(getString(id))

    private fun setStatus(message: String) {
        val displayed = if (standbyUnconfirmed) {
            getString(R.string.signal_unconfirmed_status, message)
        } else message
        status = displayed
        getSystemService(NotificationManager::class.java)
            .notify(SERVICE_ID, notification(displayed, SERVICE_CHANNEL))
    }

    private fun warn(id: Int) {
        val message = getString(id)
        setStatus(message)
        getSystemService(NotificationManager::class.java)
            .notify(WARNING_ID, notification(status ?: message, WARNING_CHANNEL))
    }

    private fun fail(message: String) {
        status = message
        active = false
        SmoovLogger.e("SmoovSignalService", "Service failed: $message")
        if (::ble.isInitialized) {
            ble.disconnect()
            ble.setSignalSpeedBlocked(false)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) createChannels()
        getSystemService(NotificationManager::class.java)
            .notify(WARNING_ID, notification(message, WARNING_CHANNEL))
        stopSelf()
    }

    override fun onDestroy() {
        SmoovLogger.i("SmoovSignalService", "Service destroyed")
        handler.removeCallbacksAndMessages(null)
        val interrupted = active
        if (interrupted) status = getString(R.string.signal_interrupted)
        active = false
        recoveryPending = false
        rssi = null
        rssiAt = -1
        val held = controller
        controller = null
        if (current === this) current = null
        stopping = false
        if (interrupted) held?.disconnect()
        held?.setSignalSpeedBlocked(false)
        if (activityOwner?.get() == null && held != null) {
            held.disconnect()
            held.keyStore.lock()
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

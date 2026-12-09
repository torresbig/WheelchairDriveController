package com.wheelchairdrivecontroller

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.widget.Spinner
import android.widget.ArrayAdapter
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.OnBackPressedCallback
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.os.ConfigurationCompat
import androidx.core.os.LocaleListCompat
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.wheelchairdrivecontroller.ble.SmoovBleController
import com.wheelchairdrivecontroller.ble.SmoovDriveSettings
import com.wheelchairdrivecontroller.ble.SmoovBleController.ConnectionState
import com.wheelchairdrivecontroller.ble.SmoovSignalMonitor
import com.wheelchairdrivecontroller.crypto.SmoovKeyDerivation

class MainActivity : AppCompatActivity() {

    private enum class QrTarget { POWER_UNIT, CONTROL_UNIT }
    private enum class DiscoveryTarget { POWER_UNIT, CONTROL_UNIT }
    private enum class SetupStep { SEARCH_POWER, WAIT_POWER, POWER_QR, WAIT_AES, CONTROL_QR, WAIT_KEY, SEARCH_CONTROL, WAIT_CONTROL, COMPLETE }

    private lateinit var controller: SmoovBleController
    private var remoteEnabled = false
    private lateinit var btnPairControlUnit: Button
    private lateinit var btnScanPowerUnitQr: Button
    private lateinit var btnSwitchToControlEndpoint: Button
    private lateinit var btnControlPairingProbe: Button
    private lateinit var btnStopControlSession: Button
    private lateinit var btnReadErrorStatus: Button
    private lateinit var btnShortStop: Button
    private lateinit var btnLongStop: Button
    private lateinit var btnWakeControlUnit: Button
    private lateinit var switchAutoWake: SwitchCompat
    private lateinit var qrScanLauncher: ActivityResultLauncher<ScanOptions>
    private lateinit var cameraPermissionLauncher: ActivityResultLauncher<String>
    private lateinit var notificationPermissionLauncher: ActivityResultLauncher<String>
    private var qrTarget: QrTarget? = null
    private var setupStep: SetupStep? = null
    private var freshSetup = false
    private var automaticQrPending = false
    private val diagnosticEvents = java.util.ArrayDeque<String>()
    private val speedHoldHandler = Handler(Looper.getMainLooper())
    private var speedHoldButton: Button? = null
    private var speedHoldRunnable: Runnable? = null
    private var speedHoldRepeated = false
    private var speedDownAt = 0L
    private var firstStandbyPlusAt = -1L
    private var firstDisconnectedPlusAt = -1L
    private var manualDisconnected = false
    private var standbyDisconnectPending = false
    private var reconnectWakePending = false
    private var reconnectWakeSent = false
    private var connectionActionError: Int? = null
    private val standbyDisconnectTimeout = Runnable {
        if (standbyDisconnectPending) {
            standbyDisconnectPending = false
            showConnectionActionError(R.string.standby_disconnect_failed)
            updateDriveControls()
        }
    }
    private val reconnectWakeTimeout = Runnable {
        if (reconnectWakePending) {
            reconnectWakePending = false
            reconnectWakeSent = false
            if (!controller.isControlUnitReadyForCommands()) {
                autoConnectRequested = false
                autoControlRequested = false
                reconnectHandler.removeCallbacks(reconnect)
                reconnectHandler.removeCallbacks(connectionWatchdog)
                reconnectPending = false
                controller.disconnect()
            }
            showConnectionActionError(R.string.reconnect_wake_failed)
            updateDriveControls()
        }
    }
    private var stopTouchActive = false
    private var speedMonitorAttempted = false
    private var ledReadAttempted = false
    private var currentLedState = -1
    private var currentProfile = -1
    private var currentDriveSettings: SmoovDriveSettings? = null
    private var lastDisplayedSpeed: Int? = null
    private var speedInMph = false
    private var openingDeviceSetting: SmoovBleController.DeviceSetting? = null
    private var pinUnlocked = false
    private val reconnectHandler = Handler(Looper.getMainLooper())
    private val setupTimeout = Runnable {
        if (foreground && (setupStep == SetupStep.WAIT_POWER || setupStep == SetupStep.WAIT_CONTROL)) {
            setupStep = SetupStep.SEARCH_POWER
            autoConnectRequested = false
            autoControlRequested = false
            reconnectHandler.removeCallbacks(reconnect)
            reconnectHandler.removeCallbacks(connectionWatchdog)
            reconnectPending = false
            renderSetupWizard()
            findViewById<TextView>(R.id.wizardMessage).setText(R.string.wizard_timeout)
        }
    }
    private val batteryHandler = Handler(Looper.getMainLooper())
    private val signalUiHandler = Handler(Looper.getMainLooper())
    private var signalUiGeneration = 0
    private var displayedSignal: Int? = null
    private var displayedSignalAt = -1L
    private var displayedSignalError: String? = null
    private val signalUiTick = object : Runnable {
        override fun run() {
            if (!foreground || !::controller.isInitialized) return
            val generation = ++signalUiGeneration
            updateSignalSettingsLabel()
            if (SmoovSignalService.active) {
                displayedSignal = null
                displayedSignalAt = -1
                displayedSignalError = null
                renderSignal(SmoovSignalService.rssi.takeIf { SmoovSignalService.isFresh() },
                    SmoovSignalService.status)
                updateDriveControls()
            } else {
                val interrupted = SmoovSignalService.interrupted(this@MainActivity)
                val status = if (interrupted) {
                    SmoovSignalService.status ?: getString(R.string.signal_interrupted)
                } else getString(R.string.signal_disabled)
                if (!controller.isControlEndpointConnected) {
                    displayedSignal = null
                    displayedSignalAt = -1
                    displayedSignalError = null
                }
                renderSignal(displayedSignal.takeIf {
                    SystemClock.elapsedRealtime() - displayedSignalAt in 0..20_000
                }, listOfNotNull(status, displayedSignalError).joinToString("\n"))
                if (interrupted) updateDriveControls()
                if (controller.isControlEndpointConnected) {
                    controller.readControlSignal(object : SmoovBleController.SignalCallback {
                        private fun valid() = foreground && !SmoovSignalService.active &&
                            generation == signalUiGeneration && controller.isControlEndpointConnected

                        override fun onSignal(value: Int) {
                            if (!valid()) return
                            displayedSignal = value
                            displayedSignalAt = SystemClock.elapsedRealtime()
                            displayedSignalError = null
                            renderSignal(value, status)
                        }

                        override fun onSignalUnavailable(reason: String) {
                            if (!valid()) return
                            displayedSignal = null
                            displayedSignalAt = -1
                            displayedSignalError = getString(R.string.signal_unavailable_reason, reason)
                            renderSignal(null, "$status\n$displayedSignalError")
                        }
                    })
                }
            }
            signalUiHandler.postDelayed(this, 5_000)
        }
    }
    private val batteryStale = Runnable {
        findViewById<TextView>(R.id.tvCockpitBattery).setText(R.string.battery_unavailable)
        findViewById<TextView>(R.id.tvBattery).setText(R.string.battery_stale)
    }
    private val batteryPoll = object : Runnable {
        override fun run() {
            if (foreground && controller.isAesCommunicationReady) {
                if (!controller.readBattery()) batteryStale.run()
                batteryHandler.postDelayed(this, 60_000)
            }
        }
    }
    private val profileStale = Runnable {
        currentProfile = -1
        currentDriveSettings = null
        findViewById<TextView>(R.id.tvCockpitProfile).setText(R.string.profile_unavailable)
        findViewById<TextView>(R.id.tvDriveSettings).setText(R.string.profile_stale)
        updateDriveControls()
        updatePairingControls()
    }
    private val profilePoll = object : Runnable {
        override fun run() {
            if (foreground && controller.isAesCommunicationReady) {
                if (!controller.isDriveSettingsReadPending) controller.readDriveSettings()
                batteryHandler.postDelayed(this, 60_000)
            }
        }
    }
    private var autoConnectRequested = false
    private var autoControlRequested = false
    private var hadControlConnection = false
    private var hadPowerConnection = false
    private var storedSetupReady = false
    private var reconnectAddress: String? = null
    private var reconnectAttempts = 0
    private var reconnectPending = false
    private var recoveryAttempted = false
    private var restoreControlKey = false
    private var restoreControlKeyStarted = false
    private var foreground = false
    private var discoveryTarget: DiscoveryTarget? = null
    private var activeScan: ScanCallback? = null
    private var automaticControlSearchAttempted = false
    private var discoverySelectionPending = false
    private val foundDevices = linkedMapOf<String, String>()
    private var discoveryDialog: AlertDialog? = null
    private var discoveryLabels: ArrayAdapter<String>? = null
    private var discoveryStartedAt = 0L
    private var discoveryResults = 0
    private var discoveryNamedResults = 0
    private val finishDiscovery = Runnable { finishDiscovery() }
    private val reconnect = Runnable {
        reconnectPending = false
        if (!SmoovSignalService.active && !SmoovSignalService.interrupted(this@MainActivity) &&
            foreground && pinUnlocked && autoConnectRequested &&
            controller.connectionState == ConnectionState.DISCONNECTED) {
            val address = reconnectAddress
            if (address == null) {
                autoConnectRequested = false
                findViewById<TextView>(R.id.tvWorkflow).setText(R.string.reconnect_no_address)
            } else if (!connectPower(address)) scheduleReconnect() else startConnectionWatchdog()
        }
    }
    private val connectionWatchdog = Runnable {
        if (!SmoovSignalService.active && !SmoovSignalService.interrupted(this) &&
            foreground && pinUnlocked && autoConnectRequested && autoControlRequested && storedSetupReady &&
            !controller.isControlUnitReadyForCommands()) {
            hadPowerConnection = false
            hadControlConnection = false
            controller.disconnect()
            scheduleReconnect()
        }
    }

    private fun startConnectionWatchdog() {
        reconnectHandler.removeCallbacks(connectionWatchdog)
        if (SmoovSignalService.active || SmoovSignalService.interrupted(this)) return
        if (storedSetupReady && autoControlRequested && discoveryTarget == null && !discoverySelectionPending) {
            reconnectHandler.postDelayed(connectionWatchdog, 20_000)
        }
    }

    private fun connectPower(address: String): Boolean =
        if (freshSetup) controller.connectPowerUnitForSetup(address) else controller.connect(address)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        manualDisconnected = lastCustomNonConfigurationInstance == true
        setContentView(R.layout.activity_main)
        speedInMph = getSharedPreferences("display_settings", MODE_PRIVATE).getBoolean("speed_mph", false)
        updateSpeedDisplay()

        // Controller initialisieren
        controller = SmoovSignalService.controller.takeIf { SmoovSignalService.active }
            ?: SmoovBleController(this)
        SmoovSignalService.attachActivity(this)
        controller.setStatusCallback(callback)
        remoteEnabled = controller.isControlUnitReadyForCommands
        try {
            controller.keyStore.removePersonalData()
        } catch (e: IllegalStateException) {
            Toast.makeText(this, R.string.personal_delete_error, Toast.LENGTH_LONG).show()
        }

        // UI-Elemente
        val tvStatus = findViewById<TextView>(R.id.tvStatus)
        val tvBattery = findViewById<TextView>(R.id.tvBattery)
        val etDeviceMac = findViewById<EditText>(R.id.etDeviceMac)
        val btnConnect = findViewById<Button>(R.id.btnConnect)
        btnPairControlUnit = findViewById(R.id.btnPairControlUnit)
        btnScanPowerUnitQr = findViewById(R.id.btnScanPowerUnitQr)
        btnSwitchToControlEndpoint = findViewById(R.id.btnSwitchToControlEndpoint)
        btnControlPairingProbe = findViewById(R.id.btnControlPairingProbe)
        btnStopControlSession = findViewById(R.id.btnStopControlSession)
        btnReadErrorStatus = findViewById(R.id.btnReadErrorStatus)
        btnShortStop = findViewById(R.id.btnShortStop)
        btnLongStop = findViewById(R.id.btnLongStop)
        btnWakeControlUnit = findViewById(R.id.btnWakeControlUnit)
        switchAutoWake = findViewById(R.id.switchAutoWake)
        val btnSpeedUp = findViewById<Button>(R.id.btnSpeedUp)
        val btnSpeedDown = findViewById<Button>(R.id.btnSpeedDown)

        val navigation = findViewById<BottomNavigationView>(R.id.bottomNavigation)
        navigation.setOnItemSelectedListener { item ->
            if (setupStep != null || standbyDisconnectPending || reconnectWakePending) return@setOnItemSelectedListener false
            val control = item.itemId == R.id.navControl
            if (!control) {
                endSpeedHold()
                firstStandbyPlusAt = -1
            }
            findViewById<View>(R.id.cockpit).visibility = if (control) View.VISIBLE else View.GONE
            findViewById<View>(R.id.mainScroll).visibility = if (control) View.GONE else View.VISIBLE
            findViewById<View>(R.id.settingsGroup).visibility =
                if (item.itemId == R.id.navSettings) View.VISIBLE else View.GONE
            findViewById<View>(R.id.connectionGroup).visibility =
                if (item.itemId == R.id.navConnection) View.VISIBLE else View.GONE
            findViewById<android.widget.ScrollView>(R.id.mainScroll).scrollTo(0, 0)
            true
        }
        findViewById<Button>(R.id.btnOpenSettings).setOnClickListener { navigation.selectedItemId = R.id.navSettings }
        findViewById<Button>(R.id.btnBackToCockpit).setOnClickListener { navigation.selectedItemId = R.id.navControl }
        findViewById<Button>(R.id.btnSetupWizard).setOnClickListener {
            if (!stopSignalMonitoring()) return@setOnClickListener
            autoConnectRequested = false
            autoControlRequested = false
            reconnectHandler.removeCallbacks(reconnect)
            reconnectHandler.removeCallbacks(connectionWatchdog)
            controller.disconnect()
            startSetupWizard()
        }
        findViewById<Button>(R.id.wizardCancel).setOnClickListener { closeSetupWizard() }
        findViewById<Button>(R.id.wizardCopyDiagnostics).setOnClickListener { copyDiagnostics() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (standbyDisconnectPending || reconnectWakePending) return
                if (setupStep != null) closeSetupWizard()
                else if (navigation.selectedItemId != R.id.navControl) navigation.selectedItemId = R.id.navControl
                else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
        findViewById<Button>(R.id.wizardAction).setOnClickListener {
            when (setupStep) {
                SetupStep.SEARCH_POWER -> {
                    if (controller.connectionState != ConnectionState.DISCONNECTED) controller.disconnect()
                    requestDiscovery(DiscoveryTarget.POWER_UNIT)
                }
                SetupStep.POWER_QR -> btnScanPowerUnitQr.performClick()
                SetupStep.CONTROL_QR -> btnPairControlUnit.performClick()
                SetupStep.SEARCH_CONTROL -> {
                    autoControlRequested = true
                    requestDiscovery(DiscoveryTarget.CONTROL_UNIT)
                }
                SetupStep.COMPLETE -> closeSetupWizard()
                else -> Unit
            }
        }
        val toggleLight = {
            if (!standbyDisconnectPending && !reconnectWakePending) {
                if (currentLedState >= 0) controller.setTailLight(currentLedState and 4 == 0)
                else controller.readTailLight()
            }
        }
        findViewById<Button>(R.id.btnCockpitLight).setOnClickListener { toggleLight() }
        findViewById<Button>(R.id.btnCockpitConnection).setOnClickListener {
            if (SmoovSignalService.active && SmoovSignalService.recoveryPending) {
                if (!stopSignalMonitoring()) return@setOnClickListener
                controller.disconnect()
                manualDisconnected = true
                reconnectAndWake()
            } else if (controller.connectionState == ConnectionState.DISCONNECTED) reconnectAndWake()
            else requestStandbyDisconnect()
        }
        findViewById<Button>(R.id.btnSettingsLight).setOnClickListener { toggleLight() }
        findViewById<Button>(R.id.btnChargingLeds).setOnClickListener {
            if (currentLedState >= 0) controller.setChargingLeds(currentLedState and 1 == 0)
        }
        val deviceSettings = listOf(
            R.id.btnBuzzerSettings to SmoovBleController.DeviceSetting.BUZZER,
            R.id.btnMountingSettings to SmoovBleController.DeviceSetting.MOUNTING_SIDE,
            R.id.btnTimeoutSettings to SmoovBleController.DeviceSetting.INACTIVITY_TIMES
        )
        deviceSettings.forEach { (id, setting) ->
            findViewById<Button>(id).setOnClickListener {
                openingDeviceSetting = setting
                if (!controller.readDeviceSetting(setting)) openingDeviceSetting = null
            }
        }
        val profileSelector = findViewById<TextView>(R.id.tvCockpitProfile)
        ViewCompat.setAccessibilityDelegate(profileSelector, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        })
        profileSelector.setOnClickListener {
            val names = arrayOf("ECO", "TOUR", "SPORT", "MY")
            val values = intArrayOf(3, 2, 4, 5)
            val labels = names.mapIndexed { i, name ->
                if (values[i] == currentProfile) getString(R.string.active_suffix, name) else name
            }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle(R.string.driving_profile)
                .setItems(labels) { _, selected ->
                    if (values[selected] != currentProfile) {
                        if (!controller.hasDriveProfileSnapshot(values[selected])) {
                            AlertDialog.Builder(this)
                                .setTitle(R.string.profile_switch_unavailable)
                                .setMessage(R.string.profile_missing_settings)
                                .setPositiveButton("OK", null)
                                .show()
                        } else {
                            AlertDialog.Builder(this)
                                .setTitle(R.string.profile_switch_question)
                                .setMessage(R.string.profile_switch_warning)
                                .setNegativeButton(R.string.cancel, null)
                                .setPositiveButton(R.string.profile_switch) { _, _ ->
                                    if (controller.switchDriveProfile(values[selected])) {
                                        currentProfile = -1
                                        currentDriveSettings = null
                                        findViewById<TextView>(R.id.tvCockpitProfile).setText(R.string.profile_unavailable)
                                        updateDriveControls()
                                    }
                                }
                                .show()
                        }
                    } else {
                        showActiveDriveSettingsDialog()
                    }
                }
                .setNegativeButton(R.string.close, null)
                .show()
        }
        findViewById<Button>(R.id.btnMySettings).setOnClickListener { showActiveDriveSettingsDialog() }
        findViewById<Button>(R.id.btnSpeedUnit).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.speed_unit)
                .setSingleChoiceItems(arrayOf("km/h", "mph"), if (speedInMph) 1 else 0) { dialog, selected ->
                    val mph = selected == 1
                    if (getSharedPreferences("display_settings", MODE_PRIVATE).edit()
                            .putBoolean("speed_mph", mph).commit()) {
                        speedInMph = mph
                        updateSpeedDisplay()
                        dialog.dismiss()
                    } else {
                        Toast.makeText(this, R.string.unit_save_error, Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        findViewById<Button>(R.id.btnSignalMonitor).setOnClickListener { showSignalSettings() }
        findViewById<Button>(R.id.btnLanguage).setOnClickListener {
            val tags = arrayOf("de", "en")
            val current = AppCompatDelegate.getApplicationLocales()[0]?.language
                ?: ConfigurationCompat.getLocales(resources.configuration)[0]?.language
            AlertDialog.Builder(this)
                .setTitle(R.string.language)
                .setSingleChoiceItems(arrayOf("Deutsch", "English"), tags.indexOf(current)) { dialog, selected ->
                    dialog.dismiss()
                    if (tags[selected] == current) return@setSingleChoiceItems
                    AlertDialog.Builder(this)
                        .setTitle(R.string.language)
                        .setMessage(R.string.language_warning)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.apply) { _, _ ->
                            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tags[selected]))
                        }
                        .show()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
            val scannedCode = result.contents
            val scanTarget = qrTarget
            qrTarget = null
            if (scannedCode.isNullOrBlank()) {
                findViewById<TextView>(R.id.tvWorkflow).setText(R.string.qr_scan_cancelled)
                addDiagnostic("QR-Scan abgebrochen (${scanTarget?.name ?: "Ziel unbekannt"})")
                renderSetupWizard()
            } else {
                addDiagnostic("QR-Scan-Ergebnis für ${scanTarget?.name ?: "unbekanntes Ziel"} erhalten; Inhalt verborgen")
                when (scanTarget) {
                    QrTarget.POWER_UNIT -> {
                        if (!controller.canScanPowerUnitQrCode()) {
                            addDiagnostic("PU-QR verworfen: BLE/GATT momentan nicht für die PU-Key-Einrichtung bereit")
                            return@registerForActivityResult
                        }
                        try {
                            if (setupStep == SetupStep.POWER_QR) setupStep = SetupStep.WAIT_AES
                            controller.setQrCode(scannedCode.trim())
                            updateSetupWizard()
                            btnScanPowerUnitQr.setText(R.string.power_qr_captured)
                        } catch (e: IllegalArgumentException) {
                            if (setupStep == SetupStep.WAIT_AES) setupStep = SetupStep.POWER_QR
                            renderSetupWizard()
                            findViewById<TextView>(R.id.tvWorkflow).setText(R.string.power_qr_invalid)
                            addDiagnostic("PU-QR abgelehnt: Format ungültig; QR-Inhalt verborgen")
                            Toast.makeText(this, R.string.power_qr_invalid_short, Toast.LENGTH_LONG).show()
                        } catch (e: IllegalStateException) {
                            if (setupStep == SetupStep.WAIT_AES) setupStep = SetupStep.POWER_QR
                            renderSetupWizard()
                            addDiagnostic("PU-QR konnte nicht gesetzt werden; Verbindung trennen und neu starten")
                            Toast.makeText(this, R.string.restart_connection, Toast.LENGTH_LONG).show()
                        }
                    }
                    QrTarget.CONTROL_UNIT -> {
                        if (!controller.canScanControlUnitQrCode()) {
                            addDiagnostic("CU-QR verworfen: PU-AES/SOC-Bestätigung fehlt; QR nicht übertragen")
                            findViewById<TextView>(R.id.tvWorkflow).setText(R.string.control_qr_not_ready)
                            return@registerForActivityResult
                        }
                        handleControlQrCode(scannedCode.trim())
                    }
                    null -> {
                        addDiagnostic("QR-Scan verworfen: kein Scan-Ziel registriert")
                        findViewById<TextView>(R.id.tvWorkflow).setText(R.string.scan_wrong_target)
                    }
                }
            }
        }
        cameraPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                launchQrScan()
            } else {
                Toast.makeText(this, R.string.camera_required, Toast.LENGTH_LONG).show()
                qrTarget = null
                renderSetupWizard()
            }
            notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                if (!granted) Toast.makeText(this, R.string.signal_warning_silent, Toast.LENGTH_LONG).show()
            }
        }

        findViewById<Button>(R.id.btnFindPowerUnit).setOnClickListener {
            requestDiscovery(DiscoveryTarget.POWER_UNIT)
        }
        findViewById<Button>(R.id.btnFindControlUnit).setOnClickListener {
            requestDiscovery(DiscoveryTarget.CONTROL_UNIT)
        }
        btnConnect.setOnClickListener {
            if (standbyDisconnectPending || reconnectWakePending && controller.connectionState != ConnectionState.DISCONNECTED) {
                return@setOnClickListener
            }
            if (!pinUnlocked) return@setOnClickListener
            if (controller.getConnectionState() != ConnectionState.DISCONNECTED) {
                if (!stopSignalMonitoring()) return@setOnClickListener
                autoConnectRequested = false
                autoControlRequested = false
                reconnectHandler.removeCallbacks(reconnect)
                reconnectHandler.removeCallbacks(connectionWatchdog)
                reconnectPending = false
                controller.disconnect()
                remoteEnabled = false
            } else {
                if (!SmoovSignalService.active && SmoovSignalService.interrupted(this) &&
                    !SmoovSignalService.clearInterruption(this)) {
                    Toast.makeText(this, R.string.signal_save_failed, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                if (!hasBluetoothPermissions()) {
                    checkPermissions()
                    Toast.makeText(this, R.string.bluetooth_permission_connect, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val address = etDeviceMac.text.toString()
                val savedAddress = try {
                    controller.keyStore.loadDeviceAddress()
                } catch (e: IllegalStateException) {
                    tvStatus.setText(R.string.saved_setup_read_error)
                    return@setOnClickListener
                }
                val connect = {
                    remoteEnabled = false
                    recoveryAttempted = false
                    restoreControlKey = false
                    restoreControlKeyStarted = false
                    autoConnectRequested = true
                    autoControlRequested = true
                    reconnectAttempts = 0
                    reconnectAddress = address
                    tvBattery.setText(R.string.battery_not_measured)
                    tvStatus.setText(R.string.connecting_power)
                    if (!connectPower(address)) scheduleReconnect()
                    else startConnectionWatchdog()
                }
                if (setupStep == null && savedAddress != null && !savedAddress.equals(address, ignoreCase = true)) {
                    AlertDialog.Builder(this)
                        .setTitle(R.string.different_drive_question)
                        .setMessage(R.string.different_drive_warning)
                        .setNegativeButton(R.string.cancel) { _, _ ->
                            if (setupStep != null) {
                                setupStep = SetupStep.SEARCH_POWER
                                renderSetupWizard()
                            }
                        }
                        .setPositiveButton(R.string.setup) { _, _ -> connect() }
                        .show()
                } else connect()
            }
        }

        findViewById<Button>(R.id.btnEbePairingHelp).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.control_pairing_title)
                .setMessage(R.string.control_pairing_help)
                .setPositiveButton("OK", null)
                .show()
        }

        btnPairControlUnit.setOnClickListener {
            if (!controller.canScanControlUnitQrCode()) {
                Toast.makeText(this, R.string.first_power_qr, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val scan = {
                qrTarget = QrTarget.CONTROL_UNIT
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    launchQrScan()
                } else {
                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                }
            }
            if (setupStep == null && controller.hasControlUnitKey()) {
                AlertDialog.Builder(this)
                    .setTitle(R.string.repair_control_question)
                    .setMessage(R.string.repair_control_warning)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.scan_qr) { _, _ -> scan() }
                    .show()
            } else {
                scan()
            }
        }
        btnScanPowerUnitQr.setOnClickListener {
            if (!controller.canScanPowerUnitQrCode()) {
                Toast.makeText(this, R.string.first_connect_gatt, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            qrTarget = QrTarget.POWER_UNIT
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                launchQrScan()
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }

        btnSwitchToControlEndpoint.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.prepare_session_question)
                .setMessage(R.string.prepare_session_warning)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.prepare_session) { _, _ ->
                    remoteEnabled = false
                    autoControlRequested = true
                    if (controller.hasControlEndpointAddress()) controller.startControlEndpointSession()
                    else requestDiscovery(DiscoveryTarget.CONTROL_UNIT)
                    updateDriveControls()
                    updatePairingControls()
                }
                .show()
        }

        btnControlPairingProbe.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.probe_question)
                .setMessage(R.string.probe_warning)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.start) { _, _ ->
                    controller.startControlEndpointProbe()
                    updatePairingControls()
                }
                .show()
        }

        btnStopControlSession.setOnClickListener {
            if (!stopSignalMonitoring()) return@setOnClickListener
            remoteEnabled = false
            autoControlRequested = false
            reconnectHandler.removeCallbacks(connectionWatchdog)
            controller.stopControlEndpointSession()
            updateDriveControls()
            updatePairingControls()
        }

        btnReadErrorStatus.setOnClickListener {
            controller.readPowerUnitErrorStatus()
        }

        findViewById<Button>(R.id.btnMonitorSpeed).setOnClickListener {
            if (controller.isSpeedMonitoring) controller.stopSpeedMonitoring()
            else controller.startSpeedMonitoring()
        }
        findViewById<Button>(R.id.btnReadDriveSettings).setOnClickListener {
            controller.readDriveSettings()
        }

        btnSpeedUp.setOnClickListener {
            if (manualDisconnected && controller.connectionState == ConnectionState.DISCONNECTED) {
                val now = SystemClock.uptimeMillis()
                if (firstDisconnectedPlusAt >= 0 && now - firstDisconnectedPlusAt <= 2000) {
                    firstDisconnectedPlusAt = -1
                    reconnectAndWake()
                } else {
                    firstDisconnectedPlusAt = now
                    Toast.makeText(this, R.string.press_plus_again, Toast.LENGTH_SHORT).show()
                }
                return@setOnClickListener
            }
            if (controller.isControlUnitInStandby()) {
                val now = SystemClock.uptimeMillis()
                if (firstStandbyPlusAt >= 0 && now - firstStandbyPlusAt <= 2000) {
                    firstStandbyPlusAt = -1
                    if (!stopSignalMonitoring()) return@setOnClickListener
                    controller.wakeControlUnit32()
                } else {
                    firstStandbyPlusAt = now
                    Toast.makeText(this, R.string.press_plus_again, Toast.LENGTH_SHORT).show()
                }
                updateDriveControls()
                return@setOnClickListener
            }
            if (controller.stepSpeed32(1, switchAutoWake.isChecked)) {
                val message = if (controller.isWakeSpeedStepPending()) {
                    getString(R.string.speed_up_after_wake)
                } else {
                    getString(R.string.speed_up_queued)
                }
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
            updateDriveControls()
        }

        btnSpeedDown.setOnClickListener {
            if (controller.stepSpeed32(-1, switchAutoWake.isChecked)) {
                val message = if (controller.isWakeSpeedStepPending()) {
                    getString(R.string.speed_down_after_wake)
                } else {
                    getString(R.string.speed_down_queued)
                }
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
            updateDriveControls()
        }
        configureSpeedHold(btnSpeedUp, 1)
        configureSpeedHold(btnSpeedDown, -1)

        btnWakeControlUnit.setOnClickListener {
            val recoveryWasPending = SmoovSignalService.active && SmoovSignalService.recoveryPending
            if (!stopSignalMonitoring()) return@setOnClickListener
            if (recoveryWasPending) {
                reconnectAndWake()
                return@setOnClickListener
            }
            if (controller.wakeControlUnit32()) {
                Toast.makeText(this, R.string.wake_requested, Toast.LENGTH_LONG).show()
            }
            updateDriveControls()
        }

        btnShortStop.setOnClickListener {
            endSpeedHold()
            firstStandbyPlusAt = -1
            if (controller.getControlUnitSystemMode() == 1 && controller.stop32(false)) {
                Toast.makeText(this, R.string.stop_requested, Toast.LENGTH_SHORT).show()
            }
        }

        val longStopAction = action@{
            endSpeedHold()
            firstStandbyPlusAt = -1
            if (!stopSignalMonitoring()) return@action
            when {
                manualDisconnected && controller.connectionState == ConnectionState.DISCONNECTED -> reconnectAndWake()
                controller.getControlUnitSystemMode() == 1 -> if (controller.stop32(true)) {
                    Toast.makeText(this, R.string.standby_requested, Toast.LENGTH_SHORT).show()
                }
                controller.getControlUnitSystemMode() == 2 -> controller.wakeControlUnit32()
                else -> Toast.makeText(this, R.string.mode_not_known, Toast.LENGTH_SHORT).show()
            }
            updateDriveControls()
        }
        btnLongStop.setOnClickListener { longStopAction() }
        btnShortStop.setOnLongClickListener {
            longStopAction()
            true
        }
        btnShortStop.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    stopTouchActive = true
                    endSpeedHold()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> stopTouchActive = false
            }
            false
        }

        findViewById<Button>(R.id.btnCopyDiagnostics).setOnClickListener { copyDiagnostics() }
        findViewById<Button>(R.id.btnClearDiagnostics).setOnClickListener {
            diagnosticEvents.clear()
            findViewById<TextView>(R.id.tvDiagnostics).setText(R.string.no_diagnostics)
        }
        findViewById<Button>(R.id.btnLatestDiagnostics).setOnClickListener {
            val logView = findViewById<TextView>(R.id.tvDiagnostics)
            findViewById<android.widget.ScrollView>(R.id.diagnosticScroll).scrollTo(0, logView.bottom)
        }
        val diagnosticsContent = findViewById<View>(R.id.diagnosticsContent)
        findViewById<Button>(R.id.btnToggleDiagnostics).setOnClickListener { button ->
            val expanded = diagnosticsContent.visibility == View.VISIBLE
            diagnosticsContent.visibility = if (expanded) View.GONE else View.VISIBLE
            (button as Button).setText(if (expanded) R.string.show_diagnostics else R.string.diagnostics_hide)
        }
        addDiagnostic("App gestartet; Steuerung über BLE/GATT")
        updateDriveControls()
        pinUnlocked = true
        onPinUnlocked()
    }

    private fun onPinUnlocked() {
        try {
            val address = controller.keyStore.loadDeviceAddress()
            if (address != null) {
                findViewById<EditText>(R.id.etDeviceMac).setText(address)
                val paired = controller.keyStore.loadKey("PU:$address") != null &&
                    controller.keyStore.loadKey("CU:$address") != null
                storedSetupReady = paired &&
                    controller.keyStore.loadControlAddress(address) != null
                if (SmoovSignalService.interrupted(this) && !SmoovSignalService.active) {
                    manualDisconnected = true
                    connectionActionError = R.string.signal_interrupted
                }
                updateDriveControls()
                if (SmoovSignalService.active && SmoovSignalService.controller === controller) return
                if (paired && manualDisconnected && storedSetupReady) {
                    return
                } else if (paired) {
                    if (!storedSetupReady) showSetupWizard(SetupStep.WAIT_POWER)
                    autoConnectRequested = true
                    autoControlRequested = true
                    reconnectAttempts = 0
                    reconnectAddress = address
                    if (!hasBluetoothPermissions()) {
                        checkPermissions()
                    } else if (foreground) {
                        if (!controller.connect(address)) scheduleReconnect() else startConnectionWatchdog()
                    }

                } else {
                    startSetupWizard()
                }
            } else {
                startSetupWizard()
            }
        } catch (e: IllegalStateException) {
            Toast.makeText(this, R.string.saved_setup_read_error, Toast.LENGTH_LONG).show()
        }
    }

    private fun showConnectionActionError(message: Int) {
        connectionActionError = message
        findViewById<TextView>(R.id.tvWorkflow).setText(message)
        findViewById<TextView>(R.id.tvCockpitStatus).setText(message)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun requestStandbyDisconnect() {
        if (standbyDisconnectPending || reconnectWakePending) return
        if (!stopSignalMonitoring()) return
        connectionActionError = null
        endSpeedHold()
        controller.cancelQueuedSpeedSteps(false)
        if (!controller.isControlUnitReadyForCommands() || controller.isWakeConfirmationPending) {
            showConnectionActionError(R.string.standby_disconnect_failed)
            return
        }
        when (controller.getControlUnitSystemMode()) {
            2 -> finishStandbyDisconnect()
            1 -> {
                standbyDisconnectPending = true
                updateDriveControls()
                if (controller.stop32(true)) {
                    reconnectHandler.postDelayed(standbyDisconnectTimeout, 15_000)
                } else {
                    standbyDisconnectPending = false
                    showConnectionActionError(R.string.standby_disconnect_failed)
                    updateDriveControls()
                }
            }
            else -> showConnectionActionError(R.string.standby_disconnect_failed)
        }
    }

    private fun finishStandbyDisconnect() {
        standbyDisconnectPending = false
        reconnectHandler.removeCallbacks(standbyDisconnectTimeout)
        manualDisconnected = true
        autoConnectRequested = false
        autoControlRequested = false
        reconnectHandler.removeCallbacks(reconnect)
        reconnectHandler.removeCallbacks(connectionWatchdog)
        reconnectPending = false
        remoteEnabled = false
        controller.disconnect()
        updateDriveControls()
    }

    private fun reconnectAndWake() {
        if (reconnectWakePending || standbyDisconnectPending ||
            controller.connectionState != ConnectionState.DISCONNECTED) return
        if (!stopSignalMonitoring() || !SmoovSignalService.clearInterruption(this)) {
            showConnectionActionError(R.string.signal_save_failed)
            return
        }
        connectionActionError = null
        if (!storedSetupReady) {
            showConnectionActionError(R.string.reconnect_no_setup)
            return
        }
        if (!hasBluetoothPermissions()) {
            checkPermissions()
            showConnectionActionError(R.string.bluetooth_permission_connect)
            return
        }
        val address = try {
            controller.keyStore.loadDeviceAddress()
        } catch (e: IllegalStateException) {
            showConnectionActionError(R.string.saved_setup_read_error)
            return
        }
        if (address == null) {
            showConnectionActionError(R.string.reconnect_no_address)
            return
        }
        findViewById<EditText>(R.id.etDeviceMac).setText(address)
        reconnectWakePending = true
        reconnectWakeSent = false
        firstDisconnectedPlusAt = -1
        reconnectHandler.postDelayed(reconnectWakeTimeout, 60_000)
        findViewById<Button>(R.id.btnConnect).performClick()
        updateDriveControls()
    }

    private fun updateConnectionAction() {
        if (standbyDisconnectPending) {
            if (!controller.isControlUnitReadyForCommands()) {
                standbyDisconnectPending = false
                reconnectHandler.removeCallbacks(standbyDisconnectTimeout)
                showConnectionActionError(R.string.standby_disconnect_failed)
            } else if (controller.isControlUnitInStandby) {
                finishStandbyDisconnect()
                return
            }
        }
        if (!reconnectWakePending || !controller.isControlUnitReadyForCommands()) return
        when (controller.getControlUnitSystemMode()) {
            1 -> if (!controller.isWakeConfirmationPending) {
                reconnectWakePending = false
                reconnectWakeSent = false
                manualDisconnected = false
                reconnectHandler.removeCallbacks(reconnectWakeTimeout)
            }
            2 -> if (!reconnectWakeSent) {
                reconnectWakeSent = true
                if (!controller.wakeControlUnit32()) {
                    reconnectWakePending = false
                    reconnectWakeSent = false
                    reconnectHandler.removeCallbacks(reconnectWakeTimeout)
                    showConnectionActionError(R.string.reconnect_wake_failed)
                }
            }
        }
    }

    private fun scheduleReconnect() {
        if (SmoovSignalService.active || SmoovSignalService.interrupted(this)) return
        if (!foreground || !pinUnlocked || !autoConnectRequested || reconnectPending) return
        if (!hasBluetoothPermissions()) {
            findViewById<TextView>(R.id.tvWorkflow).setText(R.string.bluetooth_permission_needed)
            return
        }
        if (reconnectAttempts >= 10) {
            val message = getString(R.string.reconnect_failed)
            findViewById<TextView>(R.id.tvWorkflow).text = message
            findViewById<TextView>(R.id.tvCockpitStatus).text = message
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            autoConnectRequested = false
            reconnectWakePending = false
            reconnectWakeSent = false
            reconnectHandler.removeCallbacks(reconnectWakeTimeout)
            if (setupStep != null) {
                setupStep = SetupStep.SEARCH_POWER
                renderSetupWizard()
                findViewById<TextView>(R.id.wizardMessage).text = message
            }
            return
        }
        reconnectAttempts++
        reconnectPending = true
        reconnectHandler.postDelayed(reconnect, minOf(30_000L, reconnectAttempts * 1_000L))
    }

    private fun startAutomaticControlIfReady() {
        if (SmoovSignalService.active || SmoovSignalService.interrupted(this)) return
        if (!foreground || !pinUnlocked || !autoControlRequested || discoveryTarget != null ||
            discoverySelectionPending) return
        if (restoreControlKey) {
            if (!controller.isAesCommunicationReady || restoreControlKeyStarted) return
            restoreControlKeyStarted = true
            if (!controller.restoreStoredControlUnitKey()) stopFailedRecovery()
            return
        }
        if (!controller.canSwitchToControlEndpoint()) return
        if (!controller.hasControlEndpointAddress()) {
            if (discoveryTarget == null && !automaticControlSearchAttempted) {
                automaticControlSearchAttempted = true
                requestDiscovery(DiscoveryTarget.CONTROL_UNIT)
            }
            return
        }
        if (!controller.startControlEndpointSession()) {
            Toast.makeText(this, R.string.control_session_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun stopFailedRecovery() {
        restoreControlKey = false
        restoreControlKeyStarted = false
        autoConnectRequested = false
        autoControlRequested = false
        reconnectHandler.removeCallbacks(reconnect)
        reconnectHandler.removeCallbacks(connectionWatchdog)
        reconnectPending = false
        reconnectWakePending = false
        reconnectWakeSent = false
        reconnectHandler.removeCallbacks(reconnectWakeTimeout)
        connectionActionError = R.string.reconnect_failed
        findViewById<TextView>(R.id.tvWorkflow).setText(R.string.reconnect_failed)
        findViewById<TextView>(R.id.tvCockpitStatus).setText(R.string.reconnect_failed)
        Toast.makeText(this, R.string.reconnect_failed, Toast.LENGTH_LONG).show()
        updateDriveControls()
    }

    private val callback = object : SmoovBleController.StatusCallback {
        override fun onConnectionStateChanged(state: ConnectionState) {
            runOnUiThread {
                val controlConnected = controller.isControlEndpointConnected()
                val powerConnected = controller.isPowerUnitConnected
                if (!powerConnected && discoveryTarget == DiscoveryTarget.CONTROL_UNIT) {
                    stopDiscoveryScan()
                    discoveryTarget = null
                    clearDiscoverySelection()
                }
                if (!SmoovSignalService.active && !SmoovSignalService.interrupted(this@MainActivity) &&
                    autoConnectRequested && ((hadPowerConnection && !powerConnected) ||
                    (hadControlConnection && !controlConnected && autoControlRequested))) {
                    hadControlConnection = false
                    hadPowerConnection = false
                    controller.disconnect()
                    scheduleReconnect()
                } else {
                    hadControlConnection = controlConnected
                    hadPowerConnection = powerConnected
                }
                if (state == ConnectionState.DISCONNECTED && autoConnectRequested) scheduleReconnect()
                if (controller.isControlUnitReadyForCommands()) {
                    reconnectAttempts = 0
                    recoveryAttempted = false
                    reconnectHandler.removeCallbacks(connectionWatchdog)
                }
                startAutomaticControlIfReady()
                val tvStatus = findViewById<TextView>(R.id.tvStatus)
                tvStatus.text = when (state) {
                    ConnectionState.CONNECTED -> if (controller.isControlEndpointConnected()) {
                        getString(R.string.status_control_connected)
                    } else if (controller.isCuPaired()) {
                        getString(R.string.status_control_paired)
                    } else {
                        getString(R.string.status_connection_ready)
                    }
                    ConnectionState.CONNECTING, ConnectionState.RECONNECTING -> getString(R.string.status_connecting)
                    ConnectionState.DISCONNECTING -> getString(R.string.status_disconnecting)
                    ConnectionState.DISCONNECTED -> getString(R.string.status_disconnected)
                }
                findViewById<Button>(R.id.btnConnect).setText(
                    if (state == ConnectionState.DISCONNECTED) R.string.connect else R.string.disconnect)
                if (state == ConnectionState.DISCONNECTED) {
                    remoteEnabled = false
                }
                updateConnectionAction()
                if (!controller.isAesCommunicationReady) {
                    batteryHandler.removeCallbacks(batteryPoll)
                    batteryHandler.removeCallbacks(batteryStale)
                    batteryHandler.removeCallbacks(profilePoll)
                    batteryHandler.removeCallbacks(profileStale)
                    findViewById<TextView>(R.id.tvDriveSettings).setText(R.string.profile_disconnected)
                    findViewById<TextView>(R.id.tvCockpitBattery).setText(R.string.battery_unavailable)
                    lastDisplayedSpeed = null
                    updateSpeedDisplay()
                    findViewById<TextView>(R.id.tvCockpitProfile).setText(R.string.profile_unavailable)
                    speedMonitorAttempted = false
                    ledReadAttempted = false
                    automaticControlSearchAttempted = false
                    currentProfile = -1
                    currentDriveSettings = null
                }
                updateDriveControls()
                updatePairingControls()
                updatePowerUnitQrControls()
                updateSetupWizard()
            }

        }

        override fun onWorkflowStatus(message: String) {
            runOnUiThread {
                findViewById<TextView>(R.id.tvWorkflow).text = message
                updateConnectionAction()
                updatePairingControls()
                updatePowerUnitQrControls()
                updateDriveControls()
                startAutomaticControlIfReady()
                updateSetupWizard()
            }
        }

        override fun onDiagnostic(message: String) {
            addDiagnostic(message)
            if (message.startsWith("PU AES-Kommunikation durch gültige SOC-Antwort bestätigt")) {
                runOnUiThread {
                    findViewById<TextView>(R.id.tvStatus).setText(R.string.status_aes_confirmed)
                }
            }
        }

        override fun onReadinessChanged(ready: Boolean) {
            runOnUiThread {
                remoteEnabled = ready && controller.isControlUnitReadyForCommands()
                updateConnectionAction()
                updateDriveControls()
                updateSetupWizard()
            }
        }

        override fun onControlProbeResponseTimeout() {
            runOnUiThread {
                if (SmoovSignalService.active || SmoovSignalService.interrupted(this@MainActivity)) return@runOnUiThread
                setupDiagnostic("32-Probe: keine Anwendungsantwort; Einrichtung=$freshSetup, Wiederholung=$recoveryAttempted")
                if (!autoControlRequested || !storedSetupReady || freshSetup) return@runOnUiThread
                if (recoveryAttempted) {
                    stopFailedRecovery()
                    return@runOnUiThread
                }
                recoveryAttempted = true
                restoreControlKey = true
                restoreControlKeyStarted = false
                reconnectHandler.removeCallbacks(connectionWatchdog)
                hadPowerConnection = false
                hadControlConnection = false
                controller.disconnect()
                scheduleReconnect()
            }
        }

        override fun onStoredControlKeyRestored(success: Boolean) {
            runOnUiThread {
                if (!restoreControlKey) return@runOnUiThread
                if (!success) {
                    stopFailedRecovery()
                    return@runOnUiThread
                }
                restoreControlKey = false
                restoreControlKeyStarted = false
                startAutomaticControlIfReady()
                startConnectionWatchdog()
            }
        }

        override fun onSocReadStarted() {
            runOnUiThread {
                findViewById<TextView>(R.id.tvBattery).setText(R.string.battery_reading)
            }
        }

        override fun onSocReadFailed(message: String) {
            runOnUiThread {
                batteryHandler.removeCallbacks(batteryStale)
                findViewById<TextView>(R.id.tvBattery).text = getString(R.string.battery_status, message)
                findViewById<TextView>(R.id.tvCockpitBattery).setText(R.string.battery_unavailable)
                if (setupStep == SetupStep.WAIT_AES) {
                    setupStep = SetupStep.SEARCH_POWER
                    autoConnectRequested = false
                    autoControlRequested = false
                    renderSetupWizard()
                    findViewById<TextView>(R.id.wizardMessage).text = getString(R.string.error_value, message)
                }
            }
        }

        override fun onSocUpdate(pu: Int, cu: Int) {
            runOnUiThread {
                if (!controller.isAesCommunicationReady) return@runOnUiThread
                findViewById<TextView>(R.id.tvBattery).text = getString(R.string.last_battery_values, pu, cu)
                findViewById<TextView>(R.id.tvCockpitBattery).text = getString(R.string.battery_value, pu)
                batteryHandler.removeCallbacks(batteryStale)
                batteryHandler.postDelayed(batteryStale, 90_000)
                batteryHandler.removeCallbacks(batteryPoll)
                if (foreground && controller.isAesCommunicationReady) {
                    batteryHandler.postDelayed(batteryPoll, 60_000)
                }
                findViewById<TextView>(R.id.tvStatus).setText(R.string.battery_connected)
            }
        }

        override fun onBmsStateUpdate(state: SmoovBleController.BmsState, charging: Boolean) {
            // Optional: Lade-Status anzeigen
        }

        override fun onSpeedMonitorStateChanged(active: Boolean, message: String) {
            runOnUiThread {
                findViewById<Button>(R.id.btnMonitorSpeed).setText(
                    if (active) R.string.speed_monitor_on else R.string.speed_monitor_off)
                findViewById<TextView>(R.id.tvCurrentValues).text = getString(R.string.speed_status, message)
                lastDisplayedSpeed = null
                updateSpeedDisplay()
            }
        }

        override fun onSpeedUpdate(speedMmPerSec: Int) {
            runOnUiThread {
                lastDisplayedSpeed = speedMmPerSec
                updateSpeedDisplay()
            }
        }

        override fun onDriveSettingsReadStarted() {
            runOnUiThread {
                findViewById<Button>(R.id.btnReadDriveSettings).isEnabled = false
                findViewById<Button>(R.id.btnMySettings).isEnabled = false
                findViewById<TextView>(R.id.tvDriveSettings).setText(R.string.profile_reading)
            }
        }

        override fun onDriveSettingsRead(profile: Int, settings: SmoovDriveSettings) {
            runOnUiThread {
                currentProfile = profile
                currentDriveSettings = settings
                batteryHandler.removeCallbacks(profileStale)
                batteryHandler.postDelayed(profileStale, 90_000)
                batteryHandler.removeCallbacks(profilePoll)
                if (foreground && controller.isAesCommunicationReady) {
                    batteryHandler.postDelayed(profilePoll, 60_000)
                }
                val name = arrayOf("NOT_USED", "STANDARD", "TOUR", "ECO", "SPORT", "MY")[profile]
                val maxSpeed = settings.maxSpeedMmPerSec * 0.0036
                val step = settings.speedStepHundredthsKmh / 100.0
                findViewById<TextView>(R.id.tvDriveSettings).text =
                    getString(R.string.profile_details, name, maxSpeed, step, settings.rampUp)
                findViewById<TextView>(R.id.tvCockpitProfile).text = getString(R.string.profile_value, name)
                updatePairingControls()
                updateDriveControls()
            }
        }

        override fun onDriveSettingsReadFailed(message: String) {
            runOnUiThread {
                batteryHandler.removeCallbacks(profileStale)
                currentProfile = -1
                currentDriveSettings = null
                findViewById<TextView>(R.id.tvDriveSettings).text = getString(R.string.profile_status, message)
                findViewById<TextView>(R.id.tvCockpitProfile).setText(R.string.profile_unavailable)
                updatePairingControls()
                updateDriveControls()
                batteryHandler.removeCallbacks(profilePoll)
                if (foreground && controller.isAesCommunicationReady) {
                    batteryHandler.postDelayed(profilePoll, 60_000)
                }
            }
        }

        override fun onMySettingsWriteFinished(success: Boolean, message: String) {
            runOnUiThread {
                if (!success) {
                    currentProfile = -1
                    currentDriveSettings = null
                    findViewById<TextView>(R.id.tvCockpitProfile).setText(R.string.profile_unavailable)
                    findViewById<TextView>(R.id.tvDriveSettings).text = getString(R.string.profile_status, message)
                }

                findViewById<TextView>(R.id.tvWorkflow).text = message
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                updateDriveControls()
                updatePairingControls()
            }
        }

        override fun onProfileSwitchFinished(success: Boolean, message: String) {
            onMySettingsWriteFinished(success, message)
        }

        override fun onDeviceSettingRead(setting: SmoovBleController.DeviceSetting, value: ByteArray) {
            runOnUiThread {
                if (openingDeviceSetting == setting) {
                    openingDeviceSetting = null
                    showDeviceSettingDialog(setting, value)
                }
            }
        }

        override fun onDeviceSettingWriteFinished(
            setting: SmoovBleController.DeviceSetting, success: Boolean, message: String
        ) {
            runOnUiThread {
                findViewById<TextView>(R.id.tvDeviceSettings).text = message
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            }
        }

        override fun onDeviceSettingError(setting: SmoovBleController.DeviceSetting, message: String) {
            runOnUiThread {
                if (openingDeviceSetting == setting) openingDeviceSetting = null
                findViewById<TextView>(R.id.tvDeviceSettings).text = message
            }
        }

        override fun onTailLightStateChanged(state: Int, pending: Boolean) {
            runOnUiThread {
                currentLedState = state
                val value = when {
                    pending -> getString(R.string.updating)
                    state < 0 -> getString(R.string.unknown)
                    state and 4 != 0 -> getString(R.string.on)
                    else -> getString(R.string.off)
                }
                findViewById<Button>(R.id.btnCockpitLight).apply {
                    text = getString(R.string.light_value, value)
                    isEnabled = state >= 0 && !pending
                }
                findViewById<Button>(R.id.btnSettingsLight).apply {
                    text = getString(R.string.rear_light_value, value)
                    isEnabled = !pending && controller.isAesCommunicationReady()
                }
                findViewById<Button>(R.id.btnChargingLeds).apply {
                    text = getString(R.string.charging_leds_value, when {
                        pending -> getString(R.string.updating)
                        state < 0 -> getString(R.string.unknown)
                        state and 1 != 0 -> getString(R.string.on)
                        else -> getString(R.string.off)
                    })
                    isEnabled = state >= 0 && !pending
                }
            }
        }

        override fun onVersionInfo(pu: String, cu: String, hw: String) {
            runOnUiThread {
                Toast.makeText(this@MainActivity, "SW: $pu / $cu | HW: $hw", Toast.LENGTH_LONG).show()
            }
        }

        override fun onError(msg: String) {
            runOnUiThread {
                if (reconnectWakePending && reconnectWakeSent && !controller.isWakeConfirmationPending) {
                    reconnectWakePending = false
                    reconnectWakeSent = false
                    reconnectHandler.removeCallbacks(reconnectWakeTimeout)
                    showConnectionActionError(R.string.reconnect_wake_failed)
                }
                Toast.makeText(this@MainActivity, getString(R.string.error_value, msg), Toast.LENGTH_LONG).show()
                updatePairingControls()
                findViewById<TextView>(R.id.tvWorkflow).text = getString(R.string.error_value, msg)
                findViewById<TextView>(R.id.tvCockpitStatus).text = getString(R.string.error_value, msg)
                if (setupStep != null) {
                    if (setupStep == SetupStep.WAIT_AES && controller.canScanPowerUnitQrCode()) setupStep = SetupStep.POWER_QR
                    if (setupStep == SetupStep.WAIT_KEY && controller.canScanControlUnitQrCode()) setupStep = SetupStep.CONTROL_QR
                    if (setupStep == SetupStep.WAIT_CONTROL && controller.canSwitchToControlEndpoint()) setupStep = SetupStep.SEARCH_CONTROL
                    if ((setupStep == SetupStep.WAIT_POWER || setupStep == SetupStep.WAIT_CONTROL) &&
                        controller.connectionState == ConnectionState.DISCONNECTED) setupStep = SetupStep.SEARCH_POWER
                    renderSetupWizard()
                    findViewById<TextView>(R.id.wizardMessage).text = getString(R.string.error_value, msg)
                }
            }
        }

        override fun onNotification(spp: ByteArray) {
            // Rohdaten wenn nötig
        }
    }

    private fun updateSpeedDisplay() {
        val unit = if (speedInMph) "mph" else "km/h"
        val value = lastDisplayedSpeed
        findViewById<TextView>(R.id.tvCockpitSpeed).text = if (value == null) "-- $unit" else
            String.format(java.util.Locale.getDefault(), "%.1f %s",
                value * 0.0036 / if (speedInMph) 1.609344 else 1.0, unit)
        if (value != null) {
            findViewById<TextView>(R.id.tvCurrentValues).text = getString(R.string.last_speed,
                String.format(java.util.Locale.getDefault(), "%.2f %s",
                    value * 0.0036 / if (speedInMph) 1.609344 else 1.0, unit))
        }
    }

    private fun showDeviceSettingDialog(setting: SmoovBleController.DeviceSetting, value: ByteArray) {
        if (setting != SmoovBleController.DeviceSetting.INACTIVITY_TIMES) {
            val labels = if (setting == SmoovBleController.DeviceSetting.BUZZER)
                arrayOf(getString(R.string.off_title), getString(R.string.on_title))
                else arrayOf(getString(R.string.right), getString(R.string.left))
            val current = value[0].toInt() and 0xff
            AlertDialog.Builder(this)
                .setTitle(if (setting == SmoovBleController.DeviceSetting.BUZZER)
                    R.string.buzzer_standby else R.string.mounting_standby)
                .setSingleChoiceItems(labels, current) { dialog, selected ->
                    dialog.dismiss()
                    if (selected != current) controller.writeDeviceSetting(setting, selected, null)
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        val switchOffMinutes = intArrayOf(60, 120, 180, 240, 300, 360, 420, 480)
        val standbyMinutes = intArrayOf(10, 20, 30, 45, 60)
        fun spinner(options: IntArray) = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf(getString(R.string.unchanged)) + options.map { getString(R.string.minutes, it) })
        }
        val switchOff = spinner(switchOffMinutes)
        val standby = spinner(standbyMinutes)
        val oldSwitchOff = ((value[0].toInt() and 0xff) shl 8) or (value[1].toInt() and 0xff)
        val oldStandby = ((value[2].toInt() and 0xff) shl 8) or (value[3].toInt() and 0xff)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 0, 32, 0)
            addView(TextView(context).apply { text = getString(R.string.shutdown_current, oldSwitchOff) })
            addView(switchOff)
            addView(TextView(context).apply { text = getString(R.string.standby_current, oldStandby) })
            addView(standby)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.standby_shutdown_time)
            .setMessage(R.string.standby_only)
            .setView(content)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.send_change) { _, _ ->
                val off = switchOff.selectedItemPosition.let { if (it == 0) null else switchOffMinutes[it - 1] }
                val wait = standby.selectedItemPosition.let { if (it == 0) null else standbyMinutes[it - 1] }
                if (off == null && wait == null) {
                    Toast.makeText(this, R.string.no_change, Toast.LENGTH_SHORT).show()
                } else {
                    controller.writeDeviceSetting(setting, off, wait)
                }
            }
            .show()
    }

    private fun showActiveDriveSettingsDialog() {
        val settings = currentDriveSettings
        val profile = currentProfile
        if (profile !in 2..5 || settings == null || !controller.isControlUnitInStandby ||
            controller.isDriveSettingsReadPending) {
            Toast.makeText(this, R.string.profile_required, Toast.LENGTH_LONG).show()
            return
        }
        fun field(hintText: String) = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = hintText
        }
        val support = field(getString(R.string.support_hint, settings.motorSupport))
        val step = field(getString(R.string.step_hint, (settings.speedStepHundredthsKmh / 100.0).toString()))
        val ramp = field(getString(R.string.ramp_hint, settings.rampUp))
        val cutoff = field(getString(R.string.cutoff_hint, settings.cutoffAngle))
        val performance = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf(getString(R.string.performance_unchanged), "Soft", "Sport"))
            contentDescription = getString(R.string.performance_setting)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 0, 32, 0)
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.profile_edit_help,
                    if (profile == 5) getString(R.string.profile_support_help) else "")
            })
            if (profile == 5) addView(support)
            addView(step)
            addView(ramp)
            addView(cutoff)
            addView(performance)
        }
        val scroll = android.widget.ScrollView(this).apply { addView(content) }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.edit_active_profile)
            .setView(scroll)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.send_change, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val fields = listOf(support, step, ramp, cutoff)
                val values = fields.map { it.text.toString().trim() }
                val invalid = values.indexOfFirst { it.isNotEmpty() && it.toIntOrNull() == null }
                if (invalid >= 0) {
                    fields[invalid].error = getString(R.string.valid_number)
                    return@setOnClickListener
                }
                val selected = values.map { it.toIntOrNull() }
                val performanceMode = when (performance.selectedItemPosition) {
                    1 -> SmoovDriveSettings.PerformanceMode.SOFT
                    2 -> SmoovDriveSettings.PerformanceMode.SPORT
                    else -> null
                }
                if (selected.all { it == null } && performanceMode == null) {
                    support.error = getString(R.string.fill_one_field)
                    return@setOnClickListener
                }
                try {
                    settings.toMyWritePayload(selected[0], selected[1], selected[2], selected[3], performanceMode)
                } catch (e: IllegalArgumentException) {
                    Toast.makeText(this, e.message, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val send = {
                    if (controller.writeActiveDriveSettings(profile, selected[0], selected[1], selected[2], selected[3], performanceMode)) {
                        dialog.dismiss()
                        updateDriveControls()
                        updatePairingControls()
                    }
                }
                if (performanceMode != null || selected[3]?.let { it >= 50 } == true) {
                    AlertDialog.Builder(this)
                        .setTitle(R.string.driving_behavior_change)
                        .setMessage(R.string.driving_behavior_warning)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.send_change) { _, _ -> send() }
                        .show()
                } else send()
            }
        }
        dialog.show()
    }

    private fun requestDiscovery(target: DiscoveryTarget) {
        if (!pinUnlocked) return
        if (target == DiscoveryTarget.POWER_UNIT && controller.connectionState != ConnectionState.DISCONNECTED) {
            Toast.makeText(this, R.string.disconnect_first, Toast.LENGTH_LONG).show()
            return
        }
        if (target == DiscoveryTarget.POWER_UNIT) {
            autoConnectRequested = false
            autoControlRequested = false
            reconnectHandler.removeCallbacks(reconnect)
            reconnectHandler.removeCallbacks(connectionWatchdog)
            reconnectPending = false
        }
        if (target == DiscoveryTarget.CONTROL_UNIT && !controller.canSwitchToControlEndpoint()) {
            Toast.makeText(this, R.string.control_search_not_ready, Toast.LENGTH_LONG).show()
            return
        }
        if (target == DiscoveryTarget.CONTROL_UNIT) reconnectHandler.removeCallbacks(connectionWatchdog)
        if (target == DiscoveryTarget.CONTROL_UNIT && setupStep != null) {
            setupStep = SetupStep.SEARCH_CONTROL
        }
        stopDiscoveryScan()
        discoveryTarget = target
        if (setupStep == null) {
            findViewById<BottomNavigationView>(R.id.bottomNavigation).selectedItemId = R.id.navConnection
        }
        if (!hasBluetoothPermissions()) checkPermissions() else if (foreground) startDiscovery()
    }

    private fun startDiscovery() {
        val target = discoveryTarget ?: return
        if (!foreground || activeScan != null || !hasBluetoothPermissions()) return
        val scanner = try {
            val adapter = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
            if (adapter?.isEnabled == true) adapter.bluetoothLeScanner else null
        } catch (e: SecurityException) {
            null
        }
        if (scanner == null) {
            setupDiagnostic("Suche konnte nicht gestartet werden: Bluetooth nicht verfügbar")
            discoveryTarget = null
            clearDiscoverySelection()
            findViewById<TextView>(R.id.tvWorkflow).setText(R.string.bluetooth_unavailable)
            showSetupSearchError(getString(R.string.bluetooth_unavailable))
            return
        }
        if (!discoverySelectionPending) foundDevices.clear()
        discoveryStartedAt = SystemClock.elapsedRealtime()
        discoveryResults = 0
        discoveryNamedResults = 0
        setupDiagnostic("Suche gestartet: ${target.name}")
        val scan = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                runOnUiThread {
                    if (activeScan === this) {
                        try {
                            discoveryResults++
                            val name = result.scanRecord?.deviceName ?: result.device.name ?: return@runOnUiThread
                            discoveryNamedResults++
                            if (matchesDiscoveryName(target, name)) {
                                addDiscoveredDevice(target, result.device.address, name)
                            }
                        } catch (e: SecurityException) {
                            setupDiagnostic("Suchergebnis nicht lesbar: Bluetooth-Berechtigung fehlt")
                            stopDiscoveryScan()
                            discoveryTarget = null
                            clearDiscoverySelection()
                            findViewById<TextView>(R.id.tvWorkflow).setText(R.string.bluetooth_permission_revoked)
                            showSetupSearchError(getString(R.string.bluetooth_permission_revoked))
                        }
                    }
                }
            }

            override fun onScanFailed(errorCode: Int) {
                runOnUiThread {
                    if (activeScan === this) {
                        setupDiagnostic("Suche fehlgeschlagen: ${target.name}, Code $errorCode")
                        stopDiscoveryScan()
                        discoveryTarget = null
                        clearDiscoverySelection()
                        findViewById<TextView>(R.id.tvWorkflow).text = getString(R.string.bluetooth_scan_error, errorCode)
                        showSetupSearchError(getString(R.string.bluetooth_scan_error, errorCode))
                    }
                }
            }
        }
        activeScan = scan
        renderSetupWizard()
        findViewById<TextView>(R.id.tvWorkflow).setText(
            if (target == DiscoveryTarget.POWER_UNIT) R.string.searching_power else R.string.searching_control)
        try {
            scanner.startScan(null, ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scan)
            reconnectHandler.postDelayed(finishDiscovery, 8_000)
        } catch (e: SecurityException) {
            setupDiagnostic("Suche konnte nicht gestartet werden: Bluetooth-Berechtigung fehlt")
            activeScan = null
            discoveryTarget = null
            clearDiscoverySelection()
            findViewById<TextView>(R.id.tvWorkflow).setText(R.string.bluetooth_permission_search)
            showSetupSearchError(getString(R.string.bluetooth_permission_search))
        } catch (e: IllegalStateException) {
            setupDiagnostic("Suche konnte nicht gestartet werden: Bluetooth nicht verfügbar")
            activeScan = null
            discoveryTarget = null
            clearDiscoverySelection()
            findViewById<TextView>(R.id.tvWorkflow).setText(R.string.bluetooth_scan_unavailable)
            showSetupSearchError(getString(R.string.bluetooth_scan_unavailable))
        }
    }

    private fun stopDiscoveryScan() {
        reconnectHandler.removeCallbacks(finishDiscovery)
        val scan = activeScan ?: return
        activeScan = null
        try {
            val adapter = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
            adapter?.bluetoothLeScanner?.stopScan(scan)
        } catch (e: SecurityException) {
            setupDiagnostic("Suche konnte nicht beendet werden: Bluetooth-Berechtigung fehlt")
            findViewById<TextView>(R.id.tvWorkflow).setText(R.string.bluetooth_permission_revoked)
        }
        renderSetupWizard()
    }

    private fun clearDiscoverySelection() {
        discoveryDialog?.dismiss()
        discoveryDialog = null
        discoveryLabels = null
        discoverySelectionPending = false
    }

    private fun finishDiscovery() {
        val target = discoveryTarget ?: return
        stopDiscoveryScan()
        setupDiagnostic("Suche beendet: ${target.name}, ${SystemClock.elapsedRealtime() - discoveryStartedAt} ms, " +
            "$discoveryResults Meldungen, $discoveryNamedResults mit Namen, ${foundDevices.size} passende Geräte")
        if (foundDevices.isEmpty()) {
            discoveryTarget = null
            findViewById<TextView>(R.id.tvWorkflow).setText(R.string.no_device_found)
            if (setupStep != null) {
                renderSetupWizard()
                findViewById<TextView>(R.id.wizardMessage).setText(R.string.no_device_found)
            }
        } else if (target == DiscoveryTarget.CONTROL_UNIT && foundDevices.size == 1) {
            chooseDiscoveredDevice(target, 0)
        }
    }

    private fun addDiscoveredDevice(target: DiscoveryTarget, address: String, name: String) {
        if (foundDevices.put(address, name) != null) return
        setupDiagnostic("Passendes Gerät ${foundDevices.size} gefunden: ${target.name}, " +
            "${SystemClock.elapsedRealtime() - discoveryStartedAt} ms")
        if (target == DiscoveryTarget.CONTROL_UNIT && foundDevices.size == 1) {
            reconnectHandler.removeCallbacks(finishDiscovery)
            reconnectHandler.postDelayed(finishDiscovery, 1_500)
            return
        }
        val label = getString(if (target == DiscoveryTarget.POWER_UNIT) R.string.power_unit else R.string.control_unit)
        val labels = discoveryLabels ?: ArrayAdapter<String>(this, android.R.layout.simple_list_item_single_choice)
            .also {
                discoveryLabels = it
                foundDevices.keys.forEachIndexed { index, found ->
                    it.add("$label ${index + 1} (…${found.takeLast(5)})")
                }
            }
        val existing = discoveryDialog
        if (existing != null) {
            labels.add("$label ${foundDevices.size} (…${address.takeLast(5)})")
            existing.setTitle(R.string.select_discovered_device)
            existing.listView.clearChoices()
            existing.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
            return
        }
        discoverySelectionPending = true
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (foundDevices.size == 1) R.string.connect_discovered_device else R.string.select_discovered_device)
            .setSingleChoiceItems(labels, if (foundDevices.size == 1) 0 else -1) { dialog, _ ->
                (dialog as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
            }
            .setPositiveButton(R.string.connect) { dialog, _ ->
                chooseDiscoveredDevice(target, (dialog as AlertDialog).listView.checkedItemPosition)
            }
            .setCancelable(false)
            .setNegativeButton(R.string.cancel) { _, _ ->
                setupDiagnostic("Geräteauswahl abgebrochen: ${target.name}")
                stopDiscoveryScan()
                discoveryTarget = null
                discoverySelectionPending = false
                discoveryDialog = null
                discoveryLabels = null
                if (target == DiscoveryTarget.CONTROL_UNIT) autoControlRequested = false
                findViewById<TextView>(R.id.tvWorkflow).setText(R.string.search_cancelled)
                renderSetupWizard()
            }.create()
        discoveryDialog = dialog
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = foundDevices.size == 1
    }

    private fun chooseDiscoveredDevice(target: DiscoveryTarget, selected: Int) {
        val selectedAddress = foundDevices.keys.elementAt(selected)
        setupDiagnostic("Geräteauswahl: ${target.name}, Auswahl ${selected + 1} von ${foundDevices.size}, " +
            "${SystemClock.elapsedRealtime() - discoveryStartedAt} ms")
        stopDiscoveryScan()
        discoveryTarget = null
        discoverySelectionPending = false
        discoveryDialog = null
        discoveryLabels = null
        if (target == DiscoveryTarget.POWER_UNIT) {
            if (setupStep != null) {
                setupStep = SetupStep.WAIT_POWER
                renderSetupWizard()
            }
            findViewById<EditText>(R.id.etDeviceMac).setText(selectedAddress)
            findViewById<Button>(R.id.btnConnect).performClick()
        } else if (controller.setControlEndpointAddress(selectedAddress)) {
            if (setupStep != null) {
                setupStep = SetupStep.WAIT_CONTROL
                renderSetupWizard()
            }
            storedSetupReady = controller.hasControlUnitKey()
            startAutomaticControlIfReady()
            if (autoControlRequested && !controller.isControlUnitReadyForCommands()) startConnectionWatchdog()
        }
    }

    private fun showSetupSearchError(message: String) {
        if (setupStep == null) return
        renderSetupWizard()
        findViewById<TextView>(R.id.wizardMessage).text = message
    }

    private fun renderSignal(value: Int?, message: String?) {
        val text = if (value == null) getString(R.string.signal_unavailable)
        else getString(R.string.signal_value, value)
        val details = mutableListOf(text)
        if (!message.isNullOrBlank()) details.add(message)
        if (SmoovSignalService.active && !SmoovSignalService.warningsAvailable(this)) {
            details.add(getString(R.string.signal_warning_silent))
        }
        findViewById<TextView>(R.id.tvControlSignal).text = details.joinToString("\n")
    }

    private fun updateSignalSettingsLabel() {
        findViewById<Button>(R.id.btnSignalMonitor).setText(
            if (SmoovSignalService.active) R.string.signal_settings_on else R.string.signal_settings_off)
    }

    private fun stopSignalMonitoring(): Boolean {
        if (!SmoovSignalService.active) return true
        val recoveryWasPending = SmoovSignalService.recoveryPending
        if (!SmoovSignalService.stop(this)) {
            Toast.makeText(this, R.string.signal_save_failed, Toast.LENGTH_LONG).show()
            return false
        }
        updateSignalSettingsLabel()
        if (recoveryWasPending) {
            autoConnectRequested = false
            autoControlRequested = false
            reconnectHandler.removeCallbacks(reconnect)
            reconnectHandler.removeCallbacks(connectionWatchdog)
            reconnectPending = false
            controller.disconnect()
            manualDisconnected = true
        }
        signalUiHandler.removeCallbacks(signalUiTick)
        if (foreground) signalUiHandler.post(signalUiTick)
        updateDriveControls()
        return true
    }

    private fun showSignalSettings() {
        if (SmoovSignalService.active) {
            AlertDialog.Builder(this)
                .setTitle(R.string.signal_settings)
                .setMessage(R.string.signal_disable_question)
                .setPositiveButton(R.string.signal_disable) { _, _ -> stopSignalMonitoring() }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        val prefs = getSharedPreferences("signal_thresholds", MODE_PRIVATE)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (20 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, 0)
        }
        content.addView(TextView(this).apply { setText(R.string.signal_threshold_help) })
        fun threshold(key: String, hint: Int): EditText = EditText(this).apply {
            setHint(hint)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            if (prefs.contains(key)) setText(prefs.getInt(key, 0).toString())
            content.addView(this)
        }
        val standby = threshold("standby", R.string.signal_standby_threshold)
        val warning = threshold("warning", R.string.signal_warning_threshold)
        val recovery = threshold("recovery", R.string.signal_recovery_threshold)
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.signal_settings)
            .setView(content)
            .setPositiveButton(R.string.signal_enable, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val stopValue = standby.text.toString().toIntOrNull()
                val warningValue = warning.text.toString().toIntOrNull()
                val recoveryValue = recovery.text.toString().toIntOrNull()
                if (stopValue == null || warningValue == null || recoveryValue == null) {
                    Toast.makeText(this, R.string.signal_invalid_thresholds, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                try {
                    SmoovSignalMonitor(stopValue, warningValue, recoveryValue)
                } catch (e: IllegalArgumentException) {
                    Toast.makeText(this, R.string.signal_invalid_thresholds, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                if (!controller.isControlUnitReadyForCommands || !storedSetupReady) {
                    Toast.makeText(this, R.string.signal_not_ready, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                if (!prefs.edit().putInt("standby", stopValue).putInt("warning", warningValue)
                        .putInt("recovery", recoveryValue).commit() ||
                    !SmoovSignalService.start(this, controller, stopValue, warningValue, recoveryValue)) {
                    Toast.makeText(this, R.string.signal_save_failed, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                autoConnectRequested = false
                autoControlRequested = false
                reconnectHandler.removeCallbacks(reconnect)
                reconnectHandler.removeCallbacks(connectionWatchdog)
                reconnectPending = false
                updateSignalSettingsLabel()
                dialog.dismiss()
                signalUiHandler.removeCallbacks(signalUiTick)
                if (foreground) signalUiHandler.post(signalUiTick)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
        dialog.show()
    }

    private fun startSetupWizard() {
        freshSetup = true
        recoveryAttempted = false
        restoreControlKey = false
        restoreControlKeyStarted = false
        showSetupWizard(SetupStep.SEARCH_POWER)
        requestDiscovery(DiscoveryTarget.POWER_UNIT)
    }

    private fun handleControlQrCode(code: String) {
        val key = SmoovKeyDerivation.qrToKey(code)
        if (key == null) {
            findViewById<TextView>(R.id.tvWorkflow).setText(R.string.control_qr_invalid)
            showSetupSearchError(getString(R.string.control_qr_invalid))
            Toast.makeText(this, R.string.control_qr_invalid, Toast.LENGTH_LONG).show()
            return
        }
        java.util.Arrays.fill(key, 0.toByte())
        if (controller.isSamePowerUnitQrCode(code)) {
            AlertDialog.Builder(this)
                .setTitle(R.string.duplicate_qr_title)
                .setMessage(R.string.duplicate_qr_message)
                .setPositiveButton(R.string.duplicate_qr_rescan) { _, _ ->
                    btnPairControlUnit.performClick()
                }
                .setNegativeButton(R.string.duplicate_qr_restart) { _, _ ->
                    findViewById<Button>(R.id.btnSetupWizard).performClick()
                }
                .setNeutralButton(R.string.cancel, null)
                .show()
            return
        }
        if (setupStep == SetupStep.CONTROL_QR) setupStep = SetupStep.WAIT_KEY
        val queued = controller.pairControlUnitQrCode(code)
        if (!queued && setupStep == SetupStep.WAIT_KEY) setupStep = SetupStep.CONTROL_QR
        updateSetupWizard()
        renderSetupWizard()
        addDiagnostic(if (queued) {
            "CU-QR verarbeitet; Key-Transfer angefordert (QR-Inhalt verborgen)"
        } else {
            "CU-QR konnte nicht übertragen werden (QR-Inhalt verborgen)"
        })
    }

    private fun showSetupWizard(step: SetupStep) {
        setupStep = step
        findViewById<View>(R.id.cockpit).visibility = View.GONE
        findViewById<View>(R.id.mainScroll).visibility = View.GONE
        findViewById<View>(R.id.setupWizard).visibility = View.VISIBLE
        renderSetupWizard()
    }

    private fun closeSetupWizard() {
        controller.clearPowerQrFingerprint()
        reconnectHandler.removeCallbacks(setupTimeout)
        if (setupStep != SetupStep.COMPLETE) {
            autoConnectRequested = false
            autoControlRequested = false
            reconnectHandler.removeCallbacks(reconnect)
            reconnectHandler.removeCallbacks(connectionWatchdog)
            reconnectPending = false
        }
        setupStep = null
        freshSetup = false
        automaticQrPending = false
        stopDiscoveryScan()
        discoveryTarget = null
        clearDiscoverySelection()
        findViewById<View>(R.id.setupWizard).visibility = View.GONE
        findViewById<View>(R.id.cockpit).visibility = View.VISIBLE
        findViewById<View>(R.id.mainScroll).visibility = View.GONE
        findViewById<BottomNavigationView>(R.id.bottomNavigation).selectedItemId = R.id.navControl
    }

    private fun updateSetupWizard() {
        val step = setupStep ?: return
        setupStep = when {
            controller.isControlUnitReadyForCommands() -> SetupStep.COMPLETE
            (step == SetupStep.WAIT_POWER || step == SetupStep.WAIT_AES) && controller.canScanControlUnitQrCode() -> SetupStep.CONTROL_QR
            step == SetupStep.WAIT_POWER && controller.canScanPowerUnitQrCode() -> SetupStep.POWER_QR
            (step == SetupStep.WAIT_POWER || step == SetupStep.WAIT_AES || step == SetupStep.WAIT_KEY) &&
                controller.canSwitchToControlEndpoint() -> if (controller.hasControlEndpointAddress()) SetupStep.WAIT_CONTROL else SetupStep.SEARCH_CONTROL
            else -> step
        }
        if (step != setupStep) {
            setupDiagnostic("Einrichtung: ${step.name} -> ${setupStep?.name}")
            if (setupStep == SetupStep.COMPLETE) {
                closeSetupWizard()
                return
            }
            automaticQrPending = setupStep == SetupStep.POWER_QR
            renderSetupWizard()
            startPendingSetupQr()
        }
    }

    private fun startPendingSetupQr() {
        if (!foreground || !automaticQrPending || qrTarget != null) return
        automaticQrPending = false
        updatePowerUnitQrControls()
        updatePairingControls()
        when (setupStep) {
            SetupStep.POWER_QR -> btnScanPowerUnitQr.performClick()
            SetupStep.CONTROL_QR -> btnPairControlUnit.performClick()
            else -> Unit
        }
    }

    private fun renderSetupWizard() {
        val step = setupStep ?: return
        reconnectHandler.removeCallbacks(setupTimeout)
        if (foreground && (step == SetupStep.WAIT_POWER || step == SetupStep.WAIT_CONTROL)) {
            reconnectHandler.postDelayed(setupTimeout, 30_000)
        }
        val title = when (step) {
            SetupStep.SEARCH_POWER, SetupStep.WAIT_POWER -> R.string.wizard_search_power
            SetupStep.POWER_QR, SetupStep.WAIT_AES -> R.string.wizard_power_qr
            SetupStep.CONTROL_QR, SetupStep.WAIT_KEY -> R.string.wizard_control_qr
            SetupStep.SEARCH_CONTROL, SetupStep.WAIT_CONTROL -> R.string.wizard_search_control
            SetupStep.COMPLETE -> R.string.wizard_complete
        }
        val message = when (step) {
            SetupStep.SEARCH_POWER -> R.string.wizard_search_power_help
            SetupStep.WAIT_POWER -> R.string.wizard_wait_power
            SetupStep.POWER_QR -> R.string.wizard_power_qr_help
            SetupStep.WAIT_AES -> R.string.wizard_wait_aes
            SetupStep.CONTROL_QR -> R.string.wizard_control_qr_help
            SetupStep.WAIT_KEY -> R.string.wizard_wait_key
            SetupStep.SEARCH_CONTROL -> R.string.wizard_search_control_help
            SetupStep.WAIT_CONTROL -> R.string.wizard_wait_control
            SetupStep.COMPLETE -> R.string.wizard_complete_help
        }
        val action = when (step) {
            SetupStep.SEARCH_POWER -> R.string.find_power_unit
            SetupStep.POWER_QR -> R.string.scan_power_qr
            SetupStep.CONTROL_QR -> R.string.scan_control_qr
            SetupStep.SEARCH_CONTROL -> R.string.find_control_unit
            SetupStep.COMPLETE -> R.string.wizard_continue
            else -> null
        }
        findViewById<TextView>(R.id.wizardProgress).setText(title)
        findViewById<TextView>(R.id.wizardMessage).setText(message)
        findViewById<Button>(R.id.wizardAction).apply {
            visibility = if (action == null) View.GONE else View.VISIBLE
            isEnabled = activeScan == null && !discoverySelectionPending
            if (action != null) setText(action)
        }
    }

    private fun matchesDiscoveryName(target: DiscoveryTarget, name: String): Boolean =
        name.startsWith(if (target == DiscoveryTarget.POWER_UNIT) "smoov_" else "O10CU_", ignoreCase = true)

    private fun checkPermissions() {
        val permissions = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) { // Android 12+
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
        } else {
            permissions.add(Manifest.permission.BLUETOOTH)
            permissions.add(Manifest.permission.BLUETOOTH_ADMIN)
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        val needed = permissions.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), 100)
        }
    }

    private fun hasBluetoothPermissions(): Boolean {
        val required = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        } else {
            listOf(Manifest.permission.BLUETOOTH, Manifest.permission.BLUETOOTH_ADMIN,
                Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return required.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun updateDriveControls() {
        if (!::controller.isInitialized) return
        val cuReady = controller.isControlUnitReadyForCommands()
        if (!cuReady) remoteEnabled = false
        if (!cuReady || !remoteEnabled || controller.isWakeConfirmationPending()) endSpeedHold()
        val mode = controller.getControlUnitSystemMode()
        findViewById<Button>(R.id.btnMySettings).isEnabled =
            currentProfile in 2..5 && currentDriveSettings != null &&
                controller.isAesCommunicationReady && mode == 2 && !controller.isDriveSettingsReadPending
        if (mode != 2 || !cuReady) firstStandbyPlusAt = -1
        val actionPending = standbyDisconnectPending || reconnectWakePending
        val signalRecovery = SmoovSignalService.active && SmoovSignalService.recoveryPending
        if (signalRecovery) endSpeedHold()
        val disconnectedGestures = manualDisconnected && storedSetupReady &&
            controller.connectionState == ConnectionState.DISCONNECTED && !actionPending
        findViewById<TextView>(R.id.tvCockpitProfile).isEnabled = !actionPending
        findViewById<Button>(R.id.btnCockpitConnection).apply {
            val manualRecovery = SmoovSignalService.active && SmoovSignalService.recoveryPending
            setText(if (manualRecovery || controller.connectionState == ConnectionState.DISCONNECTED) R.string.connect else R.string.disconnect_connection)
            isEnabled = !actionPending && (manualRecovery && storedSetupReady ||
                controller.connectionState == ConnectionState.DISCONNECTED && storedSetupReady ||
                controller.connectionState == ConnectionState.CONNECTED)
        }
        findViewById<TextView>(R.id.tvCockpitStatus).text = when {
            standbyDisconnectPending -> getString(R.string.standby_disconnecting)
            reconnectWakePending -> getString(R.string.reconnect_waking)
            connectionActionError != null -> getString(connectionActionError!!)
            !cuReady -> getString(R.string.drive_disconnected)
            controller.isWakeConfirmationPending() -> getString(R.string.waking)
            mode == 1 -> getString(R.string.connected)
            mode == 2 -> getString(R.string.standby)
            else -> getString(R.string.mode_unknown)
        }
        findViewById<TextView>(R.id.tvControlMode).text = when (mode) {
            1 -> getString(R.string.control_mode_active)
            2 -> getString(R.string.control_mode_standby)
            -1 -> getString(R.string.control_mode_not_read)
            else -> getString(R.string.control_mode_value, mode)
        }
        findViewById<Button>(R.id.btnSpeedUp).apply {
            isEnabled = disconnectedGestures || (!signalRecovery && !actionPending && cuReady && remoteEnabled && mode in 1..2 && !controller.isWakeConfirmationPending())
        }
        findViewById<Button>(R.id.btnSpeedDown).apply {
            isEnabled = !signalRecovery && !actionPending && cuReady && remoteEnabled && mode == 1 && !controller.isWakeConfirmationPending()
        }

        btnShortStop.apply {
            isEnabled = disconnectedGestures || (!actionPending && cuReady && remoteEnabled && mode in 1..2 && !controller.isWakeConfirmationPending())
            setText(if (mode == 2) R.string.hold_to_wake else R.string.stop_hold_standby)
        }
        btnLongStop.apply {
            isEnabled = !actionPending && cuReady && remoteEnabled && mode in 1..2 && !controller.isWakeConfirmationPending()
            setText(if (mode == 2) R.string.wake_from_standby else R.string.standby)
        }
        btnWakeControlUnit.apply {
            isEnabled = !actionPending && cuReady && controller.isControlUnitInStandby() &&
                !controller.isWakeConfirmationPending()
            setText(if (controller.isWakeConfirmationPending()) {
                R.string.waking
            } else {
                R.string.wake_from_standby
            })
        }
    }

    private fun configureSpeedHold(button: Button, direction: Int) {
        button.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (stopTouchActive) return@setOnTouchListener true
                    endSpeedHold()
                    speedHoldButton = button
                    speedHoldRepeated = false
                    speedDownAt = SystemClock.uptimeMillis()
                    view.isPressed = true
                    if (controller.isControlUnitInStandby() || manualDisconnected &&
                        controller.connectionState == ConnectionState.DISCONNECTED) return@setOnTouchListener true
                    val repeat = object : Runnable {
                        override fun run() {
                            if (speedHoldButton !== button || !button.isEnabled) return
                            speedHoldRepeated = true
                            if (controller.stepSpeed32(direction, switchAutoWake.isChecked, true)) {
                                updateDriveControls()
                                if (speedHoldButton === button) speedHoldHandler.postDelayed(this, 150)
                            } else {
                                endSpeedHold()
                                updateDriveControls()
                            }
                        }
                    }
                    speedHoldRunnable = repeat
                    speedHoldHandler.postDelayed(repeat, 500)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (speedHoldButton === button &&
                        (event.x < 0 || event.y < 0 || event.x >= view.width || event.y >= view.height)) {
                        endSpeedHold()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val click = speedHoldButton === button && !speedHoldRepeated &&
                        (!controller.isControlUnitInStandby() ||
                            SystemClock.uptimeMillis() - speedDownAt < ViewConfiguration.getLongPressTimeout())
                    endSpeedHold()
                    if (click) view.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    endSpeedHold()
                    true
                }
                else -> true
            }
        }
    }

    private fun endSpeedHold() {
        speedHoldRunnable?.let { speedHoldHandler.removeCallbacks(it) }
        speedHoldRunnable = null
        speedHoldButton?.isPressed = false
        speedHoldButton = null
        if (::controller.isInitialized) controller.cancelQueuedSpeedSteps(true)
    }

    override fun onPause() {
        foreground = false
        signalUiGeneration++
        displayedSignal = null
        displayedSignalAt = -1
        displayedSignalError = null
        signalUiHandler.removeCallbacks(signalUiTick)
        batteryHandler.removeCallbacks(batteryPoll)
        batteryHandler.removeCallbacks(profilePoll)
        stopDiscoveryScan()
        reconnectHandler.removeCallbacks(reconnect)
        reconnectHandler.removeCallbacks(connectionWatchdog)
        reconnectHandler.removeCallbacks(setupTimeout)
        reconnectPending = false
        endSpeedHold()
        firstStandbyPlusAt = -1
        firstDisconnectedPlusAt = -1
        stopTouchActive = false
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        signalUiHandler.removeCallbacks(signalUiTick)
        signalUiHandler.post(signalUiTick)
        if (setupStep != null) renderSetupWizard()
        startPendingSetupQr()
        if (::controller.isInitialized && controller.isAesCommunicationReady) {
            batteryHandler.removeCallbacks(batteryPoll)
            batteryHandler.postDelayed(batteryPoll, 60_000)
            batteryHandler.removeCallbacks(profilePoll)
            batteryHandler.postDelayed(profilePoll, 60_000)
        }
        if (pinUnlocked && discoveryTarget != null) startDiscovery()
        if (pinUnlocked && autoConnectRequested) {
            if (controller.connectionState == ConnectionState.DISCONNECTED) scheduleReconnect()
            else {
                startAutomaticControlIfReady()
                if (!controller.isControlUnitReadyForCommands()) startConnectionWatchdog()
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) endSpeedHold()
        if (!hasFocus) firstStandbyPlusAt = -1
    }

    private fun updatePairingControls() {
        if (!::controller.isInitialized || !::btnPairControlUnit.isInitialized) return
        btnPairControlUnit.isEnabled = controller.canScanControlUnitQrCode()
        btnPairControlUnit.setText(if (controller.hasControlUnitKey()) {
            R.string.replace_control_key
        } else {
            R.string.scan_control_qr
        })
        btnSwitchToControlEndpoint.isEnabled = controller.canSwitchToControlEndpoint()
        btnControlPairingProbe.isEnabled = controller.canStartControlEndpointProbe()
        btnStopControlSession.isEnabled = controller.isControlEndpointConnected()
        btnReadErrorStatus.isEnabled = controller.isAesCommunicationReady()
        findViewById<Button>(R.id.btnMonitorSpeed).isEnabled =
            controller.isAesCommunicationReady()
        findViewById<Button>(R.id.btnReadDriveSettings).isEnabled =
            controller.isAesCommunicationReady() && !controller.isDriveSettingsReadPending
        for (id in listOf(R.id.btnBuzzerSettings, R.id.btnMountingSettings, R.id.btnTimeoutSettings)) {
            findViewById<Button>(id).isEnabled = controller.isAesCommunicationReady
        }
        if (controller.isAesCommunicationReady() && !speedMonitorAttempted) {
            speedMonitorAttempted = true
            controller.startSpeedMonitoring()
            controller.readDriveSettings()
        }
        if (controller.isAesCommunicationReady() && !ledReadAttempted) {
            ledReadAttempted = true
            controller.readTailLight()
        }
    }

    private fun updatePowerUnitQrControls() {
        if (!::controller.isInitialized || !::btnScanPowerUnitQr.isInitialized) return
        btnScanPowerUnitQr.isEnabled = controller.canScanPowerUnitQrCode()
    }

    private fun launchQrScan() {
        val target = qrTarget
        if (target == null) {
            addDiagnostic("QR-Scanner nicht gestartet: kein Scan-Ziel ausgewählt")
            return
        }
        val options = ScanOptions().apply {
            setPrompt(
                when (target) {
                    QrTarget.POWER_UNIT -> getString(R.string.scan_drive_prompt)
                    QrTarget.CONTROL_UNIT -> getString(R.string.scan_control_qr)
                }
            )
            setBeepEnabled(false)
            setOrientationLocked(true)
            setBarcodeImageEnabled(false)
        }
        qrScanLauncher.launch(options)
    }

    private fun addDiagnostic(message: String) {
        runOnUiThread {
            diagnosticEvents.addLast("${java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.getDefault()).format(java.util.Date())}  $message")
            while (diagnosticEvents.size > 100) diagnosticEvents.removeFirst()
            val logView = findViewById<TextView>(R.id.tvDiagnostics)
            logView.text = diagnosticEvents.joinToString("\n")
        }
    }

    private fun setupDiagnostic(message: String) {
        Log.i("SmoovSetup", message)
        addDiagnostic(message)
    }

    private fun copyDiagnostics() {
        val content = diagnosticEvents.joinToString("\n")
        if (content.isBlank()) {
            Toast.makeText(this, R.string.diagnostics_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("SMOOV Diagnose", content))
        Toast.makeText(this, R.string.diagnostics_copied, Toast.LENGTH_LONG).show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100 && grantResults.any { it != PackageManager.PERMISSION_GRANTED }) {
            Toast.makeText(this, R.string.bluetooth_scan_permissions, Toast.LENGTH_LONG).show()
            showSetupSearchError(getString(R.string.bluetooth_scan_permissions))
        } else if (requestCode == 100 && pinUnlocked && discoveryTarget != null) {
            startDiscovery()
        } else if (requestCode == 100 && pinUnlocked && autoConnectRequested &&
            controller.connectionState == ConnectionState.DISCONNECTED) {
            scheduleReconnect()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        signalUiHandler.removeCallbacks(signalUiTick)
        batteryHandler.removeCallbacks(batteryPoll)
        batteryHandler.removeCallbacks(batteryStale)
        batteryHandler.removeCallbacks(profilePoll)
        batteryHandler.removeCallbacks(profileStale)
        autoConnectRequested = false
        autoControlRequested = false
        reconnectHandler.removeCallbacks(reconnect)
        reconnectHandler.removeCallbacks(connectionWatchdog)
        reconnectHandler.removeCallbacks(standbyDisconnectTimeout)
        reconnectHandler.removeCallbacks(reconnectWakeTimeout)
        stopDiscoveryScan()
        clearDiscoverySelection()
        SmoovSignalService.detachActivity(this)
        if (SmoovSignalService.controller === controller) {
            controller.clearStatusCallback(callback)
        } else {
            controller.disconnect()
            controller.keyStore.lock()
        }
    }

    override fun onRetainCustomNonConfigurationInstance(): Any =
        manualDisconnected || standbyDisconnectPending || reconnectWakePending
}

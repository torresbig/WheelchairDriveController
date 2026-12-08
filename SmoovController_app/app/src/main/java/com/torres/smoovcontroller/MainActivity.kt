package com.torres.smoovcontroller

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.torres.smoovcontroller.ble.SmoovBleController
import com.torres.smoovcontroller.ble.SmoovDriveSettings
import com.torres.smoovcontroller.ble.SmoovBleController.ConnectionState
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private enum class QrTarget { POWER_UNIT, CONTROL_UNIT }
    private enum class DiscoveryTarget { POWER_UNIT, CONTROL_UNIT }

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
    private var qrTarget: QrTarget? = null
    private val diagnosticEvents = java.util.ArrayDeque<String>()
    private val speedHoldHandler = Handler(Looper.getMainLooper())
    private var speedHoldButton: Button? = null
    private var speedHoldRunnable: Runnable? = null
    private var speedHoldRepeated = false
    private var speedDownAt = 0L
    private var firstStandbyPlusAt = -1L
    private var stopTouchActive = false
    private var speedMonitorAttempted = false
    private var ledReadAttempted = false
    private var currentLedState = -1
    private var currentProfile = -1
    private var currentDriveSettings: SmoovDriveSettings? = null
    private var lastDisplayedSpeed: Int? = null
    private var speedInMph = false
    private var openingDeviceSetting: SmoovBleController.DeviceSetting? = null
    private val pinExecutor = Executors.newSingleThreadExecutor()
    private var pinUnlocked = false
    private val reconnectHandler = Handler(Looper.getMainLooper())
    private var autoConnectRequested = false
    private var autoControlRequested = false
    private var hadControlConnection = false
    private var hadPowerConnection = false
    private var storedSetupReady = false
    private var reconnectAddress: String? = null
    private var reconnectAttempts = 0
    private var reconnectPending = false
    private var foreground = false
    private var discoveryTarget: DiscoveryTarget? = null
    private var activeScan: ScanCallback? = null
    private var automaticControlSearchAttempted = false
    private var discoverySelectionPending = false
    private val foundDevices = linkedMapOf<String, String>()
    private val finishDiscovery = Runnable { finishDiscovery() }
    private val reconnect = Runnable {
        reconnectPending = false
        if (foreground && pinUnlocked && autoConnectRequested &&
            controller.connectionState == ConnectionState.DISCONNECTED) {
            val address = reconnectAddress
            if (address == null) {
                autoConnectRequested = false
                findViewById<TextView>(R.id.tvWorkflow).text = "Keine Adresse für die Wiederverbindung vorhanden."
            } else if (!controller.connect(address)) scheduleReconnect() else startConnectionWatchdog()
        }
    }
    private val connectionWatchdog = Runnable {
        if (foreground && pinUnlocked && autoConnectRequested && autoControlRequested && storedSetupReady &&
            !controller.isControlUnitReadyForCommands()) {
            hadPowerConnection = false
            hadControlConnection = false
            controller.disconnect()
            scheduleReconnect()
        }
    }

    private fun startConnectionWatchdog() {
        reconnectHandler.removeCallbacks(connectionWatchdog)
        if (storedSetupReady && autoControlRequested && discoveryTarget == null && !discoverySelectionPending) {
            reconnectHandler.postDelayed(connectionWatchdog, 20_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        speedInMph = getSharedPreferences("display_settings", MODE_PRIVATE).getBoolean("speed_mph", false)
        updateSpeedDisplay()

        // Controller initialisieren
        controller = SmoovBleController(this)
        controller.setStatusCallback(callback)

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

        findViewById<Button>(R.id.btnOpenSettings).setOnClickListener {
            endSpeedHold()
            firstStandbyPlusAt = -1
            findViewById<View>(R.id.cockpit).visibility = View.GONE
            findViewById<View>(R.id.mainScroll).visibility = View.VISIBLE
        }
        findViewById<Button>(R.id.btnBackToCockpit).setOnClickListener {
            findViewById<View>(R.id.mainScroll).visibility = View.GONE
            findViewById<View>(R.id.cockpit).visibility = View.VISIBLE
        }
        val toggleLight = {
            if (currentLedState >= 0) controller.setTailLight(currentLedState and 4 == 0)
            else controller.readTailLight()
        }
        findViewById<Button>(R.id.btnCockpitLight).setOnClickListener { toggleLight() }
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
                if (values[i] == currentProfile) "$name (aktiv)" else name
            }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("Fahrprofil")
                .setItems(labels) { _, selected ->
                    if (values[selected] != currentProfile) {
                        AlertDialog.Builder(this)
                            .setTitle("Profilwechsel nicht verfügbar")
                            .setMessage("Der vollständige Parametersatz des gewählten Profils ist nicht bekannt. " +
                                "Zum Schutz bestehender Einstellungen wird nichts an den Antrieb gesendet.")
                            .setPositiveButton("OK", null)
                            .show()
                    } else {
                        showActiveDriveSettingsDialog()
                    }
                }
                .setNegativeButton("Schließen", null)
                .show()
        }
        findViewById<Button>(R.id.btnMySettings).setOnClickListener { showActiveDriveSettingsDialog() }
        findViewById<Button>(R.id.btnPersonalData).setOnClickListener { showPersonalDataDialog() }
        findViewById<Button>(R.id.btnSpeedUnit).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Geschwindigkeitseinheit")
                .setSingleChoiceItems(arrayOf("km/h", "mph"), if (speedInMph) 1 else 0) { dialog, selected ->
                    val mph = selected == 1
                    if (getSharedPreferences("display_settings", MODE_PRIVATE).edit()
                            .putBoolean("speed_mph", mph).commit()) {
                        speedInMph = mph
                        updateSpeedDisplay()
                        dialog.dismiss()
                    } else {
                        Toast.makeText(this, "Einheit konnte nicht gespeichert werden", Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("Abbrechen", null)
                .show()
        }

        // Berechtigungen prüfen
        checkPermissions()

        qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
            val scannedCode = result.contents
            val scanTarget = qrTarget
            qrTarget = null
            if (scannedCode.isNullOrBlank()) {
                findViewById<TextView>(R.id.tvWorkflow).text = "QR-Scan abgebrochen."
                addDiagnostic("QR-Scan abgebrochen (${scanTarget?.name ?: "Ziel unbekannt"})")
            } else {
                addDiagnostic("QR-Scan-Ergebnis für ${scanTarget?.name ?: "unbekanntes Ziel"} erhalten; Inhalt verborgen")
                when (scanTarget) {
                    QrTarget.POWER_UNIT -> {
                        if (!controller.canScanPowerUnitQrCode()) {
                            addDiagnostic("PU-QR verworfen: BLE/GATT momentan nicht für die PU-Key-Einrichtung bereit")
                            return@registerForActivityResult
                        }
                        try {
                            controller.setQrCode(scannedCode.trim())
                            btnScanPowerUnitQr.text = "Antriebs-QR erfasst (erneut scannen)"
                        } catch (e: IllegalArgumentException) {
                            findViewById<TextView>(R.id.tvWorkflow).text =
                                "Antriebs-QR ungültig. Bitte QR-Code prüfen."
                            addDiagnostic("PU-QR abgelehnt: Format ungültig; QR-Inhalt verborgen")
                            Toast.makeText(this, "Ungültiger Antriebs-QR-Code", Toast.LENGTH_LONG).show()
                        } catch (e: IllegalStateException) {
                            addDiagnostic("PU-QR konnte nicht gesetzt werden; Verbindung trennen und neu starten")
                            Toast.makeText(this, "Bitte trennen und die Verbindung neu starten", Toast.LENGTH_LONG).show()
                        }
                    }
                    QrTarget.CONTROL_UNIT -> {
                        if (!controller.canScanControlUnitQrCode()) {
                            addDiagnostic("CU-QR verworfen: PU-AES/SOC-Bestätigung fehlt; QR nicht übertragen")
                            findViewById<TextView>(R.id.tvWorkflow).text =
                                "Bedieneinheit-QR noch nicht möglich. Erst verbinden, Antriebs-QR scannen und SOC-Bestätigung abwarten."
                            return@registerForActivityResult
                        }
                        val queued = controller.pairControlUnitQrCode(scannedCode.trim())
                        addDiagnostic(if (queued) {
                            "CU-QR verarbeitet; Key-Transfer angefordert (QR-Inhalt verborgen)"
                        } else {
                            "CU-QR konnte nicht übertragen werden (QR-Inhalt verborgen)"
                        })
                    }
                    null -> {
                        addDiagnostic("QR-Scan verworfen: kein Scan-Ziel registriert")
                        findViewById<TextView>(R.id.tvWorkflow).text =
                            "Scan verworfen: Bitte den passenden QR-Button in der App verwenden."
                    }
                }
            }
        }
        cameraPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                launchQrScan()
            } else {
                Toast.makeText(this, "Kamerazugriff wird zum QR-Scannen benötigt", Toast.LENGTH_LONG).show()
            }
        }

        findViewById<Button>(R.id.btnFindPowerUnit).setOnClickListener {
            requestDiscovery(DiscoveryTarget.POWER_UNIT)
        }
        findViewById<Button>(R.id.btnFindControlUnit).setOnClickListener {
            requestDiscovery(DiscoveryTarget.CONTROL_UNIT)
        }
        btnConnect.setOnClickListener {
            if (!pinUnlocked) return@setOnClickListener
            if (controller.getConnectionState() != ConnectionState.DISCONNECTED) {
                autoConnectRequested = false
                autoControlRequested = false
                reconnectHandler.removeCallbacks(reconnect)
                reconnectHandler.removeCallbacks(connectionWatchdog)
                reconnectPending = false
                controller.disconnect()
                remoteEnabled = false
            } else {
                if (!hasBluetoothPermissions()) {
                    checkPermissions()
                    Toast.makeText(this, "Bluetooth-Berechtigungen erteilen und erneut verbinden", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val address = etDeviceMac.text.toString()
                val savedAddress = try {
                    controller.keyStore.loadDeviceAddress()
                } catch (e: IllegalStateException) {
                    tvStatus.text = "Gespeicherte Einrichtung konnte nicht gelesen werden."
                    return@setOnClickListener
                }
                val connect = {
                    remoteEnabled = false
                    autoConnectRequested = true
                    autoControlRequested = true
                    reconnectAttempts = 0
                    reconnectAddress = address
                    tvBattery.text = "Akku: noch keine Messung"
                    tvStatus.text = "Status: Verbinde mit SMOOV über BLE"
                    if (!controller.connect(address)) scheduleReconnect()
                    else startConnectionWatchdog()
                }
                if (savedAddress != null && !savedAddress.equals(address, ignoreCase = true)) {
                    AlertDialog.Builder(this)
                        .setTitle("Anderen Antrieb einrichten?")
                        .setMessage("Die bisherige Einrichtung bleibt gespeichert, bis die neue Verbindung bestätigt ist.")
                        .setNegativeButton("Abbrechen", null)
                        .setPositiveButton("Einrichten") { _, _ -> connect() }
                        .show()
                } else connect()
            }
        }

        findViewById<Button>(R.id.btnEbePairingHelp).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Bedieneinheit ↔ Antrieb")
                .setMessage(
                    "Nach dem Scan des Bedieneinheit-QR sendet diese App den CU-Key über die " +
                        "bestehende BLE-Verbindung zur Power Unit. Nach dem ACK kann die " +
                            "32-Sitzung nach ausdrücklicher Bestätigung vorbereitet werden. " +
                            "Die Fahrsteuerung ist nach gestarteter 32-Sitzung verfügbar."
                )
                .setPositiveButton("OK", null)
                .show()
        }

        btnPairControlUnit.setOnClickListener {
            if (!controller.canScanControlUnitQrCode()) {
                Toast.makeText(this, "Zuerst verbinden und den Antriebs-QR scannen", Toast.LENGTH_LONG).show()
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
            if (controller.hasControlUnitKey()) {
                AlertDialog.Builder(this)
                    .setTitle("Bedieneinheit neu koppeln?")
                    .setMessage("Der vorhandene Schlüssel wird erst nach Bestätigung durch den Antrieb ersetzt.")
                    .setNegativeButton("Abbrechen", null)
                    .setPositiveButton("QR scannen") { _, _ -> scan() }
                    .show()
            } else {
                scan()
            }
        }
        btnScanPowerUnitQr.setOnClickListener {
            if (!controller.canScanPowerUnitQrCode()) {
                Toast.makeText(this, "Erst BLE verbinden und GATT/Notifications abwarten", Toast.LENGTH_LONG).show()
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
                .setTitle("32-Sitzung vorbereiten?")
                .setMessage(
                    "F6 bleibt verbunden. Nach der 32-Dienstsuche führt die App den belegten Pairing-Test " +
                        "und bei passender Antwort die Sitzungsinitialisierung automatisch aus. Dabei wird " +
                        "der vorhandene ON-Schritt gesendet und der Modus fortlaufend abgefragt. " +
                        "Die Steuerung wird nach erfolgreichem Sitzungsstart freigegeben. " +
                        "Nur mit freiem Antriebsrad ohne Person testen; die echte Fernbedienung ausschalten " +
                        "oder außer Reichweite bringen."
                )
                .setNegativeButton("Abbrechen", null)
                .setPositiveButton("Sitzung vorbereiten") { _, _ ->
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
                .setTitle("Pairing-Schritt testen und Bedieneinheit-Sitzung starten?")
                .setMessage(
                    "Nach dieser Bestätigung aktiviert die App Notifications, handelt die MTU aus und sendet zunächst genau ein " +
                        "mit dem Bedieneinheit-QR-Key verschlüsseltes Paket (SID 18, PID 11, ohne Nutzdaten). " +
                        "Antwortet der Antrieb passend, quittiert die App mit einem ACK und startet danach wie die " +
                        "echte Fernbedienung eine fortlaufende Sitzung: Identität melden (Version/Seriennummer der " +
                        "Original-Fernbedienung), Fehlerstatus, Modus und LED-Status abfragen, Antworten quittieren, " +
                        "Handy-Akkustand als Bedieneinheit-Akku melden. Dabei wird der vorhandene ON-Schritt " +
                        "gesendet; anschließend ist die Steuerung verfügbar. Die Sitzung läuft, bis du sie stoppst oder ein Fehler auftritt. " +
                        "Der Antrieb kann trotzdem rot blinken; dann am Antrieb ausschalten. Pairing-Erfolg bleibt unbekannt. " +
                        "Nur mit freiem Antriebsrad und ohne Person im Rollstuhl testen."
                )
                .setNegativeButton("Abbrechen", null)
                .setPositiveButton("Starten") { _, _ ->
                    controller.startControlEndpointProbe()
                    updatePairingControls()
                }
                .show()
        }

        btnStopControlSession.setOnClickListener {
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
            if (controller.isControlUnitInStandby()) {
                val now = SystemClock.uptimeMillis()
                if (firstStandbyPlusAt >= 0 && now - firstStandbyPlusAt <= 2000) {
                    firstStandbyPlusAt = -1
                    controller.wakeControlUnit32()
                } else {
                    firstStandbyPlusAt = now
                    Toast.makeText(this, "Erneut + drücken zum Aufwecken", Toast.LENGTH_SHORT).show()
                }
                updateDriveControls()
                return@setOnClickListener
            }
            if (controller.stepSpeed32(1, switchAutoWake.isChecked)) {
                val message = if (controller.isWakeSpeedStepPending()) {
                    "Aufwecken angefordert; Speed+ folgt erst nach bestätigtem aktivem Modus"
                } else {
                    "Speed+ eingereiht"
                }
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
            updateDriveControls()
        }

        btnSpeedDown.setOnClickListener {
            if (controller.stepSpeed32(-1, switchAutoWake.isChecked)) {
                val message = if (controller.isWakeSpeedStepPending()) {
                    "Aufwecken angefordert; Speed- folgt erst nach bestätigtem aktivem Modus"
                } else {
                    "Speed- eingereiht"
                }
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
            updateDriveControls()
        }
        configureSpeedHold(btnSpeedUp, 1)
        configureSpeedHold(btnSpeedDown, -1)

        btnWakeControlUnit.setOnClickListener {
            if (controller.wakeControlUnit32()) {
                Toast.makeText(this, "Aufwecken angefordert; Modusmeldung abwarten", Toast.LENGTH_LONG).show()
            }
            updateDriveControls()
        }

        btnShortStop.setOnClickListener {
            endSpeedHold()
            firstStandbyPlusAt = -1
            if (controller.getControlUnitSystemMode() == 1 && controller.stop32(false)) {
                Toast.makeText(this, "Stopp angefordert", Toast.LENGTH_SHORT).show()
            }
        }

        val longStopAction = {
            endSpeedHold()
            firstStandbyPlusAt = -1
            when (controller.getControlUnitSystemMode()) {
                1 -> if (controller.stop32(true)) {
                    Toast.makeText(this, "Standby angefordert", Toast.LENGTH_SHORT).show()
                }
                2 -> controller.wakeControlUnit32()
                else -> Toast.makeText(this, "Gerätemodus noch nicht bekannt", Toast.LENGTH_SHORT).show()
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
            findViewById<TextView>(R.id.tvDiagnostics).text = "Noch keine Diagnoseereignisse."
        }
        findViewById<Button>(R.id.btnLatestDiagnostics).setOnClickListener {
            val logView = findViewById<TextView>(R.id.tvDiagnostics)
            findViewById<android.widget.ScrollView>(R.id.diagnosticScroll).scrollTo(0, logView.bottom)
        }
        val diagnosticsContent = findViewById<View>(R.id.diagnosticsContent)
        findViewById<Button>(R.id.btnToggleDiagnostics).setOnClickListener { button ->
            val expanded = diagnosticsContent.visibility == View.VISIBLE
            diagnosticsContent.visibility = if (expanded) View.GONE else View.VISIBLE
            (button as Button).text = if (expanded) "Diagnose anzeigen" else "Diagnose ausblenden"
        }
        addDiagnostic("App gestartet; Steuerung über BLE/GATT")
        updateDriveControls()
        showPinDialog()
    }

    private fun showPinDialog() {
        val store = controller.keyStore
        val configured = try {
            store.isPinConfigured
        } catch (e: IllegalStateException) {
            AlertDialog.Builder(this)
                .setTitle("Sicherer Speicher nicht verfügbar")
                .setMessage("Die Einrichtung kann nicht geöffnet werden. Bitte App neu starten und Gerätespeicher prüfen.")
                .setPositiveButton("App schließen") { _, _ -> finish() }
                .setCancelable(false)
                .show()
            return
        }
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(android.text.InputFilter.LengthFilter(4))
            hint = "Vierstellige PIN"
        }
        val confirm = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(android.text.InputFilter.LengthFilter(4))
            hint = "PIN wiederholen"
        }
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 0, 32, 0)
            addView(input)
            if (!configured) addView(confirm)
        }
        val builder = AlertDialog.Builder(this)
            .setTitle(if (configured) "PIN eingeben" else "PIN einrichten")
            .setMessage(if (configured) "Entsperre die gespeicherte Einrichtung." else
                "Wähle eine vierstellige PIN. Bei vergessener PIN müssen die QR-Codes erneut gescannt werden.")
            .setView(fields)
            .setPositiveButton(if (configured) "Entsperren" else "Einrichten", null)
            .setCancelable(false)
        if (configured) builder.setNeutralButton("PIN vergessen", null)
        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val pin = input.text.toString().toCharArray()
                if (pin.size != 4 || pin.any { it !in '0'..'9' }) {
                    pin.fill('\u0000')
                    input.error = "Bitte vier Ziffern eingeben"
                    return@setOnClickListener
                }
                if (!configured && !pin.contentEquals(confirm.text.toString().toCharArray())) {
                    pin.fill('\u0000')
                    confirm.error = "PIN stimmt nicht überein"
                    return@setOnClickListener
                }
                val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                button.isEnabled = false
                if (configured) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = false
                pinExecutor.execute {
                    try {
                        val unlocked = if (configured) store.unlockPin(pin) else {
                            store.configurePin(pin)
                            true
                        }
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                button.isEnabled = true
                                if (configured) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = true
                                if (unlocked) {
                                    pinUnlocked = true
                                    dialog.dismiss()
                                    onPinUnlocked()
                                } else {
                                    input.text.clear()
                                    input.error = "PIN falsch oder gespeicherte Einrichtung beschädigt"
                                }
                            } else if (unlocked) {
                                store.lock()
                            }
                        }
                    } catch (e: IllegalStateException) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                button.isEnabled = true
                                if (configured) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = true
                                input.error = e.message ?: "Sicherer Speicher nicht verfügbar"
                            }
                        }
                    } finally {
                        pin.fill('\u0000')
                    }
                }
            }
            if (configured) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                AlertDialog.Builder(this)
                    .setTitle("Einrichtung löschen?")
                    .setMessage("Die gespeicherte Einrichtung und persönliche Daten werden gelöscht. Beide QR-Codes müssen erneut gescannt werden.")
                    .setNegativeButton("Abbrechen", null)
                    .setPositiveButton("Löschen") { _, _ ->
                        try {
                            autoConnectRequested = false
                            autoControlRequested = false
                            reconnectHandler.removeCallbacks(reconnect)
                            reconnectHandler.removeCallbacks(connectionWatchdog)
                            controller.disconnect()
                            store.reset()
                            pinUnlocked = false
                            dialog.dismiss()
                            showPinDialog()
                        } catch (e: IllegalStateException) {
                            Toast.makeText(this, "Einrichtung konnte nicht gelöscht werden", Toast.LENGTH_LONG).show()
                        }
                    }.show()
            }
        }
        dialog.show()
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
                if (paired) {
                    autoConnectRequested = true
                    autoControlRequested = true
                    reconnectAttempts = 0
                    reconnectAddress = address
                    if (foreground && hasBluetoothPermissions()) {
                        if (!controller.connect(address)) scheduleReconnect() else startConnectionWatchdog()
                    }
                } else {
                    requestDiscovery(DiscoveryTarget.POWER_UNIT)
                }
            } else {
                requestDiscovery(DiscoveryTarget.POWER_UNIT)
            }
        } catch (e: IllegalStateException) {
            Toast.makeText(this, "Gespeicherte Einrichtung konnte nicht gelesen werden", Toast.LENGTH_LONG).show()
        }
    }

    private fun scheduleReconnect() {
        if (!foreground || !pinUnlocked || !autoConnectRequested || reconnectPending) return
        if (!hasBluetoothPermissions()) {
            findViewById<TextView>(R.id.tvWorkflow).text = "Bluetooth-Berechtigung fehlt. Bitte Berechtigung erteilen."
            return
        }
        if (reconnectAttempts >= 10) {
            val message = "Wiederverbindung fehlgeschlagen. Bitte manuell verbinden."
            findViewById<TextView>(R.id.tvWorkflow).text = message
            findViewById<TextView>(R.id.tvCockpitStatus).text = message
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            autoConnectRequested = false
            return
        }
        reconnectAttempts++
        reconnectPending = true
        reconnectHandler.postDelayed(reconnect, minOf(30_000L, reconnectAttempts * 1_000L))
    }

    private fun startAutomaticControlIfReady() {
        if (!foreground || !pinUnlocked || !autoControlRequested || discoveryTarget != null ||
            discoverySelectionPending ||
            !controller.canSwitchToControlEndpoint()) return
        if (!controller.hasControlEndpointAddress()) {
            if (discoveryTarget == null && !automaticControlSearchAttempted) {
                automaticControlSearchAttempted = true
                requestDiscovery(DiscoveryTarget.CONTROL_UNIT)
            }
            return
        }
        if (!controller.startControlEndpointSession()) {
            Toast.makeText(this, "Bedieneinheit-Sitzung konnte nicht gestartet werden", Toast.LENGTH_LONG).show()
        }
    }

    private val callback = object : SmoovBleController.StatusCallback {
        override fun onConnectionStateChanged(state: ConnectionState) {
            runOnUiThread {
                val controlConnected = controller.isControlEndpointConnected()
                val powerConnected = controller.isPowerUnitConnected
                if (!powerConnected && discoveryTarget == DiscoveryTarget.CONTROL_UNIT) {
                    stopDiscoveryScan()
                    discoveryTarget = null
                }
                if (autoConnectRequested && ((hadPowerConnection && !powerConnected) ||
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
                    reconnectHandler.removeCallbacks(connectionWatchdog)
                }
                startAutomaticControlIfReady()
                val tvStatus = findViewById<TextView>(R.id.tvStatus)
                tvStatus.text = when (state) {
                    ConnectionState.CONNECTED -> if (controller.isControlEndpointConnected()) {
                        "Status: 32 BLE verbunden"
                    } else if (controller.isCuPaired()) {
                        "Status: Bedieneinheit-Pairing bestätigt; Steuerung gesperrt"
                    } else {
                        "Status: Verbindung bereit"
                    }
                    ConnectionState.CONNECTING, ConnectionState.RECONNECTING -> "Status: Verbindung läuft"
                    ConnectionState.DISCONNECTING -> "Status: Trenne …"
                    ConnectionState.DISCONNECTED -> "Status: Getrennt"
                }
                findViewById<Button>(R.id.btnConnect).text =
                    if (state == ConnectionState.DISCONNECTED) "Verbinden" else "Trennen"
                if (state == ConnectionState.DISCONNECTED) {
                    remoteEnabled = false
                }
                if (!controller.isAesCommunicationReady) {
                    findViewById<TextView>(R.id.tvDriveSettings).text = "Fahrprofil: nicht verbunden"
                    findViewById<TextView>(R.id.tvCockpitBattery).text = "Akku: --"
                    lastDisplayedSpeed = null
                    updateSpeedDisplay()
                    findViewById<TextView>(R.id.tvCockpitProfile).text = "Profil: --"
                    speedMonitorAttempted = false
                    ledReadAttempted = false
                    automaticControlSearchAttempted = false
                    currentProfile = -1
                    currentDriveSettings = null
                }
                updateDriveControls()
                updatePairingControls()
                updatePowerUnitQrControls()
            }

        }

        override fun onWorkflowStatus(message: String) {
            runOnUiThread {
                findViewById<TextView>(R.id.tvWorkflow).text = message
                updatePairingControls()
                updatePowerUnitQrControls()
                updateDriveControls()
                startAutomaticControlIfReady()
            }
        }

        override fun onDiagnostic(message: String) {
            addDiagnostic(message)
            if (message.startsWith("PU AES-Kommunikation durch gültige SOC-Antwort bestätigt")) {
                runOnUiThread {
                    findViewById<TextView>(R.id.tvStatus).text =
                        "Status: Power Unit AES bestätigt; Bedieneinheit-Schritt offen"
                }
            }
        }

        override fun onReadinessChanged(ready: Boolean) {
            runOnUiThread {
                remoteEnabled = ready && controller.isControlUnitReadyForCommands()
                updateDriveControls()
            }
        }

        override fun onSocReadStarted() {
            runOnUiThread {
                findViewById<TextView>(R.id.tvBattery).text = "Akku: Abfrage läuft …"
            }
        }

        override fun onSocReadFailed(message: String) {
            runOnUiThread {
                findViewById<TextView>(R.id.tvBattery).text = "Akku: $message"
                findViewById<TextView>(R.id.tvCockpitBattery).text = "Akku: --"
            }
        }

        override fun onSocUpdate(pu: Int, cu: Int) {
            runOnUiThread {
                findViewById<TextView>(R.id.tvBattery).text =
                    "Letzte Akku-Messung (F6): Antrieb $pu% | Bedieneinheit $cu%"
                findViewById<TextView>(R.id.tvCockpitBattery).text = "Akku: $pu%"
                findViewById<TextView>(R.id.tvStatus).text =
                    "Status: SMOOV verbunden (Akku empfangen)"
            }
        }

        override fun onBmsStateUpdate(state: SmoovBleController.BmsState, charging: Boolean) {
            // Optional: Lade-Status anzeigen
        }

        override fun onSpeedMonitorStateChanged(active: Boolean, message: String) {
            runOnUiThread {
                findViewById<Button>(R.id.btnMonitorSpeed).text =
                    if (active) "Geschwindigkeitsabfrage beenden" else "Geschwindigkeit abfragen"
                findViewById<TextView>(R.id.tvCurrentValues).text = "Geschwindigkeit: -- ($message)"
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
                findViewById<TextView>(R.id.tvDriveSettings).text = "Fahrprofil: Abfrage läuft …"
            }
        }

        override fun onDriveSettingsRead(profile: Int, settings: SmoovDriveSettings) {
            runOnUiThread {
                currentProfile = profile
                currentDriveSettings = settings
                val name = arrayOf("NOT_USED", "STANDARD", "TOUR", "ECO", "SPORT", "MY")[profile]
                val maxSpeed = settings.maxSpeedMmPerSec * 0.0036
                val step = settings.speedStepHundredthsKmh / 100.0
                findViewById<TextView>(R.id.tvDriveSettings).text =
                    String.format(java.util.Locale.getDefault(),
                        "Aktives Profil: %s | Max: %.2f km/h | Schritt: %.2f km/h | Ramp-up: %d",
                        name, maxSpeed, step, settings.rampUp)
                findViewById<TextView>(R.id.tvCockpitProfile).text = "Profil: $name"
                updatePairingControls()
                updateDriveControls()
            }
        }

        override fun onDriveSettingsReadFailed(message: String) {
            runOnUiThread {
                currentProfile = -1
                currentDriveSettings = null
                findViewById<TextView>(R.id.tvDriveSettings).text = "Fahrprofil: $message"
                findViewById<TextView>(R.id.tvCockpitProfile).text = "Profil: --"
                updatePairingControls()
                updateDriveControls()
            }
        }

        override fun onMySettingsWriteFinished(success: Boolean, message: String) {
            runOnUiThread {
                if (!success) {
                    currentProfile = -1
                    currentDriveSettings = null
                    findViewById<TextView>(R.id.tvCockpitProfile).text = "Profil: --"
                    findViewById<TextView>(R.id.tvDriveSettings).text = "Fahrprofil: $message"
                }

                findViewById<TextView>(R.id.tvWorkflow).text = message
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                updateDriveControls()
                updatePairingControls()
            }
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
                    pending -> "wird aktualisiert …"
                    state < 0 -> "unbekannt"
                    state and 4 != 0 -> "an"
                    else -> "aus"
                }
                findViewById<Button>(R.id.btnCockpitLight).apply {
                    text = "Licht: $value"
                    isEnabled = state >= 0 && !pending
                }
                findViewById<Button>(R.id.btnSettingsLight).apply {
                    text = "Rücklicht: $value"
                    isEnabled = !pending && controller.isAesCommunicationReady()
                }
                findViewById<Button>(R.id.btnChargingLeds).apply {
                    text = "Lade-LEDs: " + when {
                        pending -> "wird aktualisiert …"
                        state < 0 -> "unbekannt"
                        state and 1 != 0 -> "an"
                        else -> "aus"
                    }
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
                Toast.makeText(this@MainActivity, "Fehler: $msg", Toast.LENGTH_LONG).show()
                updatePairingControls()
                findViewById<TextView>(R.id.tvWorkflow).text = "Fehler: $msg"
                findViewById<TextView>(R.id.tvCockpitStatus).text = "Fehler: $msg"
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
            findViewById<TextView>(R.id.tvCurrentValues).text = "Letzte Geschwindigkeit (F6): " +
                String.format(java.util.Locale.getDefault(), "%.2f %s",
                    value * 0.0036 / if (speedInMph) 1.609344 else 1.0, unit)
        }
    }

    private fun showPersonalDataDialog() {
        if (!pinUnlocked) return
        val saved = try {
            val data = controller.keyStore.loadPersonalData()
            if (data == null) org.json.JSONObject() else org.json.JSONObject(data)
        } catch (e: IllegalStateException) {
            Toast.makeText(this, "Persönliche Daten konnten nicht gelesen werden", Toast.LENGTH_LONG).show()
            return
        } catch (e: org.json.JSONException) {
            Toast.makeText(this, "Gespeicherte persönliche Daten sind beschädigt", Toast.LENGTH_LONG).show()
            return
        }
        val names = listOf(
            "firstname" to "Vorname", "name" to "Nachname", "street" to "Straße",
            "houseno" to "Hausnummer", "plz" to "PLZ", "city" to "Ort", "country" to "Land",
            "phone" to "Telefon", "mobile" to "Mobil", "email" to "E-Mail"
        )
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 0, 32, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            }
        }
        val fields = names.map { (key, label) ->
            EditText(this).apply {
                hint = label
                isSaveEnabled = false
                inputType = when (key) {
                    "phone", "mobile" -> InputType.TYPE_CLASS_PHONE
                    "email" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                    else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                }
                setText(saved.optString(key, ""))
                content.addView(this)
            }
        }
        val scroll = android.widget.ScrollView(this).apply { addView(content) }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Persönliche Daten")
            .setMessage("Nur lokal und PIN-geschützt gespeichert.")
            .setView(scroll)
            .setNegativeButton("Abbrechen", null)
            .setPositiveButton("Speichern", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    val data = org.json.JSONObject()
                    names.forEachIndexed { index, (key, _) -> data.put(key, fields[index].text.toString()) }
                    controller.keyStore.savePersonalData(data.toString())
                    dialog.dismiss()
                } catch (e: IllegalStateException) {
                    Toast.makeText(this, "Persönliche Daten konnten nicht gespeichert werden", Toast.LENGTH_LONG).show()
                } catch (e: org.json.JSONException) {
                    Toast.makeText(this, "Persönliche Daten konnten nicht verarbeitet werden", Toast.LENGTH_LONG).show()
                }
            }
        }
        dialog.window?.setFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE,
            android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
    }

    private fun showDeviceSettingDialog(setting: SmoovBleController.DeviceSetting, value: ByteArray) {
        if (setting != SmoovBleController.DeviceSetting.INACTIVITY_TIMES) {
            val labels = if (setting == SmoovBleController.DeviceSetting.BUZZER)
                arrayOf("Aus", "An") else arrayOf("Rechts", "Links")
            val current = value[0].toInt() and 0xff
            AlertDialog.Builder(this)
                .setTitle(if (setting == SmoovBleController.DeviceSetting.BUZZER)
                    "Signaltöne (nur im Standby ändern)" else "Montageseite (nur im Standby ändern)")
                .setSingleChoiceItems(labels, current) { dialog, selected ->
                    dialog.dismiss()
                    if (selected != current) controller.writeDeviceSetting(setting, selected, null)
                }
                .setNegativeButton("Abbrechen", null)
                .show()
            return
        }
        val switchOffMinutes = intArrayOf(60, 120, 180, 240, 300, 360, 420, 480)
        val standbyMinutes = intArrayOf(10, 20, 30, 45, 60)
        fun spinner(options: IntArray) = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Unverändert") + options.map { "$it Minuten" })
        }
        val switchOff = spinner(switchOffMinutes)
        val standby = spinner(standbyMinutes)
        val oldSwitchOff = ((value[0].toInt() and 0xff) shl 8) or (value[1].toInt() and 0xff)
        val oldStandby = ((value[2].toInt() and 0xff) shl 8) or (value[3].toInt() and 0xff)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 0, 32, 0)
            addView(TextView(context).apply { text = "Abschalten: aktuell $oldSwitchOff Sekunden" })
            addView(switchOff)
            addView(TextView(context).apply { text = "Standby: aktuell $oldStandby Sekunden" })
            addView(standby)
        }
        AlertDialog.Builder(this)
            .setTitle("Standby- und Abschaltzeit")
            .setMessage("Änderungen sind nur bei bestätigtem Standby möglich.")
            .setView(content)
            .setNegativeButton("Abbrechen", null)
            .setPositiveButton("Änderung senden") { _, _ ->
                val off = switchOff.selectedItemPosition.let { if (it == 0) null else switchOffMinutes[it - 1] }
                val wait = standby.selectedItemPosition.let { if (it == 0) null else standbyMinutes[it - 1] }
                if (off == null && wait == null) {
                    Toast.makeText(this, "Keine Änderung ausgewählt", Toast.LENGTH_SHORT).show()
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
            Toast.makeText(this, "Aktives Fahrprofil muss gelesen und Standby bestätigt sein.", Toast.LENGTH_LONG).show()
            return
        }
        fun field(hintText: String) = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = hintText
        }
        val support = field("Unterstützung in % (aktuell ${settings.motorSupport})")
        val step = field("Schrittweite in 0,1 km/h (aktuell ${settings.speedStepHundredthsKmh / 100.0} km/h)")
        val ramp = field("Beschleunigung (aktuell ${settings.rampUp})")
        val cutoff = field("Abschaltwinkel (aktuell ${settings.cutoffAngle})")
        val performance = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("Performance unverändert", "Soft", "Sport"))
            contentDescription = "Performance-Einstellung"
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 0, 32, 0)
            addView(TextView(this@MainActivity).apply {
                text = "Leere Felder bleiben unverändert. " +
                    (if (profile == 5) "Unterstützung: 10, 20, 30, 40, 50 oder 55 %. " else "") +
                    "Schrittweite: 1–10. Beschleunigung: 10–190 in zulässigen Stufen. " +
                    "Abschaltwinkel: 35, 40, 45, 50 oder 55; dazu Soft oder Sport auswählen. " +
                    "Änderungen beeinflussen das Fahrverhalten."
            })
            if (profile == 5) addView(support)
            addView(step)
            addView(ramp)
            addView(cutoff)
            addView(performance)
        }
        val scroll = android.widget.ScrollView(this).apply { addView(content) }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Aktives Fahrprofil bearbeiten")
            .setView(scroll)
            .setNegativeButton("Abbrechen", null)
            .setPositiveButton("Änderung senden", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val fields = listOf(support, step, ramp, cutoff)
                val values = fields.map { it.text.toString().trim() }
                val invalid = values.indexOfFirst { it.isNotEmpty() && it.toIntOrNull() == null }
                if (invalid >= 0) {
                    fields[invalid].error = "Bitte eine gültige Zahl eingeben"
                    return@setOnClickListener
                }
                val selected = values.map { it.toIntOrNull() }
                val performanceMode = when (performance.selectedItemPosition) {
                    1 -> SmoovDriveSettings.PerformanceMode.SOFT
                    2 -> SmoovDriveSettings.PerformanceMode.SPORT
                    else -> null
                }
                if (selected.all { it == null } && performanceMode == null) {
                    support.error = "Mindestens ein Feld ausfüllen"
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
                        .setTitle("Fahrverhalten ändert sich")
                        .setMessage("Performance und Abschaltwinkel verändern die Kurvendynamik. " +
                            "Nur am gesicherten Werkstattaufbau prüfen; der Kurzstopp ist kein Not-Aus.")
                        .setNegativeButton("Abbrechen", null)
                        .setPositiveButton("Änderung senden") { _, _ -> send() }
                        .show()
                } else send()
            }
        }
        dialog.show()
    }

    private fun requestDiscovery(target: DiscoveryTarget) {
        if (!pinUnlocked) return
        if (target == DiscoveryTarget.POWER_UNIT && controller.connectionState != ConnectionState.DISCONNECTED) {
            Toast.makeText(this, "Bitte zuerst die bestehende Verbindung trennen.", Toast.LENGTH_LONG).show()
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
            Toast.makeText(this, "Zuerst den Antrieb verbinden, beide QR-Codes bestätigen und die 32-Sitzung beenden.", Toast.LENGTH_LONG).show()
            return
        }
        if (target == DiscoveryTarget.CONTROL_UNIT) reconnectHandler.removeCallbacks(connectionWatchdog)
        stopDiscoveryScan()
        discoveryTarget = target
        findViewById<View>(R.id.cockpit).visibility = View.GONE
        findViewById<View>(R.id.mainScroll).visibility = View.VISIBLE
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
            discoveryTarget = null
            findViewById<TextView>(R.id.tvWorkflow).text =
                "Bluetooth ist nicht verfügbar. Bluetooth einschalten und die Suche erneut starten."
            return
        }
        foundDevices.clear()
        val scan = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                runOnUiThread {
                    if (activeScan === this) {
                        try {
                            val name = result.scanRecord?.deviceName ?: result.device.name ?: return@runOnUiThread
                            if (matchesDiscoveryName(target, name)) foundDevices[result.device.address] = name
                        } catch (e: SecurityException) {
                            stopDiscoveryScan()
                            discoveryTarget = null
                            findViewById<TextView>(R.id.tvWorkflow).text = "Bluetooth-Berechtigung wurde entzogen."
                        }
                    }
                }
            }

            override fun onScanFailed(errorCode: Int) {
                runOnUiThread {
                    if (activeScan === this) {
                        stopDiscoveryScan()
                        discoveryTarget = null
                        findViewById<TextView>(R.id.tvWorkflow).text =
                            "Bluetooth-Suche fehlgeschlagen (Code $errorCode). Bitte erneut suchen."
                    }
                }
            }
        }
        activeScan = scan
        findViewById<TextView>(R.id.tvWorkflow).text =
            if (target == DiscoveryTarget.POWER_UNIT) "Suche nach SMOOV-Antrieben …"
            else "Suche nach Bedieneinheiten …"
        try {
            scanner.startScan(scan)
            reconnectHandler.postDelayed(finishDiscovery, 8_000)
        } catch (e: SecurityException) {
            activeScan = null
            discoveryTarget = null
            findViewById<TextView>(R.id.tvWorkflow).text = "Bluetooth-Berechtigung fehlt. Bitte erneut suchen."
        } catch (e: IllegalStateException) {
            activeScan = null
            discoveryTarget = null
            findViewById<TextView>(R.id.tvWorkflow).text = "Bluetooth-Suche nicht verfügbar. Bitte erneut suchen."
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
            findViewById<TextView>(R.id.tvWorkflow).text = "Bluetooth-Berechtigung wurde entzogen."
        }
    }

    private fun finishDiscovery() {
        val target = discoveryTarget ?: return
        stopDiscoveryScan()
        discoveryTarget = null
        val addresses = foundDevices.keys.toList()
        if (addresses.isEmpty()) {
            findViewById<TextView>(R.id.tvWorkflow).text =
                "Kein passendes Gerät gefunden. Gerät einschalten und die Suche erneut starten."
            return
        }
        val label = if (target == DiscoveryTarget.POWER_UNIT) "Antrieb" else "Bedieneinheit"
        discoverySelectionPending = true
        val choose: (String) -> Unit = { address ->
            discoverySelectionPending = false
            if (target == DiscoveryTarget.POWER_UNIT) {
                findViewById<EditText>(R.id.etDeviceMac).setText(address)
                findViewById<Button>(R.id.btnConnect).performClick()
            } else if (controller.setControlEndpointAddress(address)) {
                storedSetupReady = controller.hasControlUnitKey()
                startAutomaticControlIfReady()
                if (autoControlRequested && !controller.isControlUnitReadyForCommands()) startConnectionWatchdog()
            }
        }
        val builder = AlertDialog.Builder(this).setTitle("$label auswählen")
        if (addresses.size == 1) {
            builder.setMessage("$label gefunden. Mit diesem Gerät verbinden?")
                .setPositiveButton("Verbinden") { _, _ -> choose(addresses[0]) }
        } else {
            val labels = addresses.mapIndexed { index, address ->
                "$label ${index + 1} (…${address.takeLast(5)})"
            }.toTypedArray()
            builder.setItems(labels) { _, which -> choose(addresses[which]) }
        }
        builder.setCancelable(false).setNegativeButton("Abbrechen") { _, _ ->
            discoverySelectionPending = false
            if (target == DiscoveryTarget.CONTROL_UNIT) autoControlRequested = false
            findViewById<TextView>(R.id.tvWorkflow).text = "Suche abgebrochen. Bei Bedarf erneut suchen."
        }.show()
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
        findViewById<TextView>(R.id.tvCockpitStatus).text = when {
            !cuReady -> "Steuerung nicht verbunden"
            controller.isWakeConfirmationPending() -> "Aufwecken wird bestätigt …"
            mode == 1 -> "Verbunden"
            mode == 2 -> "Standby"
            else -> "Gerätemodus unbekannt"
        }
        findViewById<TextView>(R.id.tvControlMode).text = when (mode) {
            1 -> "Bedieneinheit-Modus: aktiv"
            2 -> "Bedieneinheit-Modus: Standby"
            -1 -> "Bedieneinheit-Modus: noch nicht gelesen"
            else -> "Bedieneinheit-Modus: $mode"
        }
        findViewById<Button>(R.id.btnSpeedUp).apply {
            isEnabled = cuReady && remoteEnabled && mode in 1..2 && !controller.isWakeConfirmationPending()
        }
        findViewById<Button>(R.id.btnSpeedDown).apply {
            isEnabled = cuReady && remoteEnabled && mode == 1 && !controller.isWakeConfirmationPending()
        }

        btnShortStop.apply {
            isEnabled = cuReady && remoteEnabled && mode in 1..2 && !controller.isWakeConfirmationPending()
            text = if (mode == 2) "Halten: Aufwecken" else "Stopp\nHalten: Standby"
        }
        btnLongStop.apply {
            isEnabled = cuReady && remoteEnabled && mode in 1..2 && !controller.isWakeConfirmationPending()
            text = if (mode == 2) "Aus Standby aufwecken" else "Standby"
        }
        btnWakeControlUnit.apply {
            isEnabled = cuReady && controller.isControlUnitInStandby() &&
                !controller.isWakeConfirmationPending()
            text = if (controller.isWakeConfirmationPending()) {
                "Aufwecken wird bestätigt …"
            } else {
                "Aus Standby aufwecken"
            }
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
                    if (controller.isControlUnitInStandby()) return@setOnTouchListener true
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
        stopDiscoveryScan()
        reconnectHandler.removeCallbacks(reconnect)
        reconnectHandler.removeCallbacks(connectionWatchdog)
        reconnectPending = false
        endSpeedHold()
        firstStandbyPlusAt = -1
        stopTouchActive = false
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        foreground = true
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
        btnPairControlUnit.text = if (controller.hasControlUnitKey()) {
            "Bedieneinheit-Key ersetzen (QR)"
        } else {
            "QR-Code der Bedieneinheit scannen"
        }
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
                    QrTarget.POWER_UNIT -> "QR-Code an der Antriebseinheit scannen"
                    QrTarget.CONTROL_UNIT -> "QR-Code der Bedieneinheit scannen"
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

    private fun copyDiagnostics() {
        val content = diagnosticEvents.joinToString("\n")
        if (content.isBlank()) {
            Toast.makeText(this, "Noch keine Diagnoseereignisse vorhanden", Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("SMOOV Diagnose", content))
        Toast.makeText(this, "Diagnose kopiert (QR und Schlüssel werden nicht protokolliert)", Toast.LENGTH_LONG).show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100 && grantResults.any { it != PackageManager.PERMISSION_GRANTED }) {
            Toast.makeText(this, "Bluetooth-Suche benötigt die angeforderten Berechtigungen.", Toast.LENGTH_LONG).show()
        } else if (requestCode == 100 && pinUnlocked && discoveryTarget != null) {
            startDiscovery()
        } else if (requestCode == 100 && pinUnlocked && autoConnectRequested &&
            controller.connectionState == ConnectionState.DISCONNECTED) {
            scheduleReconnect()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        autoConnectRequested = false
        autoControlRequested = false
        reconnectHandler.removeCallbacks(reconnect)
        reconnectHandler.removeCallbacks(connectionWatchdog)
        stopDiscoveryScan()
        controller.disconnect()
        controller.keyStore.lock()
        pinExecutor.shutdown()
    }
}

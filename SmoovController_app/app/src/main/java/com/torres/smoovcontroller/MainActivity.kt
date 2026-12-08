package com.torres.smoovcontroller

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.torres.smoovcontroller.ble.SmoovBleController
import com.torres.smoovcontroller.ble.SmoovDriveSettings
import com.torres.smoovcontroller.ble.SmoovBleController.ConnectionState

class MainActivity : AppCompatActivity() {

    private enum class QrTarget { POWER_UNIT, CONTROL_UNIT }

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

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
        val btnEnable = findViewById<Button>(R.id.btnEnableRemote)
        val btnSpeedUp = findViewById<Button>(R.id.btnSpeedUp)
        val btnSpeedDown = findViewById<Button>(R.id.btnSpeedDown)

        etDeviceMac.setText(SmoovBleController.MAC_DEVICE)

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

        btnConnect.setOnClickListener {
            if (controller.getConnectionState() != ConnectionState.DISCONNECTED) {
                controller.disconnect()
                remoteEnabled = false
            } else {
                if (!hasBluetoothPermissions()) {
                    checkPermissions()
                    Toast.makeText(this, "Bluetooth-Berechtigungen erteilen und erneut verbinden", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                remoteEnabled = false
                tvBattery.text = "Akku: noch keine Messung"
                tvStatus.text = "Status: Verbinde mit SMOOV über BLE"
                controller.connect(etDeviceMac.text.toString())
            }
        }

        findViewById<Button>(R.id.btnEbePairingHelp).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Bedieneinheit ↔ Antrieb")
                .setMessage(
                    "Nach dem Scan des Bedieneinheit-QR sendet diese App den CU-Key über die " +
                        "bestehende BLE-Verbindung zur Power Unit. Nach dem ACK kann die " +
                            "32-Sitzung nach ausdrücklicher Bestätigung vorbereitet werden. " +
                            "Der Pairing-Abschluss und die sichere Trennung bleiben unbekannt. " +
                            "Auto-Aufwecken ist optional und standardmäßig ausgeschaltet."
                )
                .setPositiveButton("OK", null)
                .show()
        }

        btnPairControlUnit.setOnClickListener {
            if (!controller.canScanControlUnitQrCode()) {
                Toast.makeText(this, "Zuerst verbinden und den Antriebs-QR scannen", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                qrTarget = QrTarget.CONTROL_UNIT
                launchQrScan()
            } else {
                qrTarget = QrTarget.CONTROL_UNIT
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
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
                        "der vorhandene ON-Schritt gesendet und der Modus fortlaufend abgefragt. Speed-Schritte " +
                        "bleiben bis zur manuellen Freigabe gesperrt; Auto-Aufwecken ist separat und standardmäßig " +
                        "ausgeschaltet. Der Pairing-Abschluss bleibt unbekannt. " +
                        "Nur mit freiem Antriebsrad ohne Person testen; die echte Fernbedienung ausschalten " +
                        "oder außer Reichweite bringen."
                )
                .setNegativeButton("Abbrechen", null)
                .setPositiveButton("Sitzung vorbereiten") { _, _ ->
                    remoteEnabled = false
                    controller.startControlEndpointSession()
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
                        "Handy-Akkustand als Bedieneinheit-Akku melden. Es werden keine Fahr-, Geschwindigkeits- " +
                        "oder Remote-Befehle gesendet. Die Sitzung läuft, bis du sie stoppst oder ein Fehler auftritt. " +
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

        btnEnable.setOnClickListener {
            if (!controller.isControlUnitReadyForCommands()) return@setOnClickListener
            remoteEnabled = true
            Toast.makeText(
                this,
                "32-Speed-Schritte freigegeben; kein Aktivierungs- oder Stufenpaket gesendet",
                Toast.LENGTH_LONG
            ).show()
            updateDriveControls()
        }

        btnSpeedUp.setOnClickListener {
            if (controller.stepSpeed32(1, switchAutoWake.isChecked)) {
                val message = if (controller.isWakeSpeedStepPending()) {
                    "Aufwecken angefordert; Speed+ folgt erst nach bestätigtem aktivem Modus"
                } else {
                    "Speed+ Impuls an 32 eingereiht; Wirkung nicht bestätigt"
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
                    "Speed- Impuls an 32 eingereiht; Wirkung nicht bestätigt"
                }
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
            updateDriveControls()
        }

        btnWakeControlUnit.setOnClickListener {
            if (controller.wakeControlUnit32()) {
                Toast.makeText(this, "Aufwecken angefordert; Modusmeldung abwarten", Toast.LENGTH_LONG).show()
            }
            updateDriveControls()
        }

        btnShortStop.setOnClickListener {
            if (controller.stop32(false)) {
                Toast.makeText(this, "Kurzer Stopp (F2 A,A,B) an 32 eingereiht; Fehlerstatus beobachten", Toast.LENGTH_LONG).show()
            }
        }

        btnLongStop.setOnClickListener {
            if (controller.stop32(true)) {
                Toast.makeText(this, "Langer Stopp / Standby (F2 A,A) an 32 eingereiht", Toast.LENGTH_LONG).show()
            }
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
    }

    private val callback = object : SmoovBleController.StatusCallback {
        override fun onConnectionStateChanged(state: ConnectionState) {
            runOnUiThread {
                val tvStatus = findViewById<TextView>(R.id.tvStatus)
                tvStatus.text = when (state) {
                    ConnectionState.CONNECTED -> if (controller.isControlEndpointConnected()) {
                        "Status: 32 BLE verbunden; Pairing unbekannt"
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
                if (!ready) remoteEnabled = false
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
            }
        }

        override fun onSocUpdate(pu: Int, cu: Int) {
            runOnUiThread {
                findViewById<TextView>(R.id.tvBattery).text =
                    "Letzte Akku-Messung (F6): Antrieb $pu% | Bedieneinheit $cu%"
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
            }
        }

        override fun onSpeedUpdate(speedMmPerSec: Int) {
            runOnUiThread {
                val kmh = speedMmPerSec * 0.0036
                findViewById<TextView>(R.id.tvCurrentValues).text =
                    "Letzte Geschwindigkeit (F6): " + String.format(java.util.Locale.getDefault(), "%.2f km/h", kmh)
            }
        }

        override fun onDriveSettingsReadStarted() {
            runOnUiThread {
                findViewById<Button>(R.id.btnReadDriveSettings).isEnabled = false
                findViewById<TextView>(R.id.tvDriveSettings).text = "Fahrprofil: Abfrage läuft …"
            }
        }

        override fun onDriveSettingsRead(profile: Int, settings: SmoovDriveSettings) {
            runOnUiThread {
                val name = arrayOf("NOT_USED", "STANDARD", "TOUR", "ECO", "SPORT", "MY")[profile]
                val maxSpeed = settings.maxSpeedMmPerSec * 0.0036
                val step = settings.speedStepHundredthsKmh / 100.0
                findViewById<TextView>(R.id.tvDriveSettings).text =
                    String.format(java.util.Locale.getDefault(),
                        "Aktives Profil: %s | Max: %.2f km/h | Schritt: %.2f km/h | Ramp-up: %d",
                        name, maxSpeed, step, settings.rampUp)
                updatePairingControls()
            }
        }

        override fun onDriveSettingsReadFailed(message: String) {
            runOnUiThread {
                findViewById<TextView>(R.id.tvDriveSettings).text = "Fahrprofil: $message"
                updatePairingControls()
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
            }
        }

        override fun onNotification(spp: ByteArray) {
            // Rohdaten wenn nötig
        }
    }

    private fun checkPermissions() {
        val permissions = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) { // Android 12+
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            permissions.add(Manifest.permission.BLUETOOTH)
            permissions.add(Manifest.permission.BLUETOOTH_ADMIN)
        }

        val needed = permissions.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), 100)
        }
    }

    private fun hasBluetoothPermissions(): Boolean {
        val required = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.BLUETOOTH, Manifest.permission.BLUETOOTH_ADMIN)
        }
        return required.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun updateDriveControls() {
        if (!::controller.isInitialized) return
        val cuReady = controller.isControlUnitReadyForCommands()
        if (!cuReady) remoteEnabled = false
        val mode = controller.getControlUnitSystemMode()
        findViewById<TextView>(R.id.tvControlMode).text = when (mode) {
            1 -> "Bedieneinheit-Modus: aktiv"
            2 -> "Bedieneinheit-Modus: Standby"
            -1 -> "Bedieneinheit-Modus: noch nicht gelesen"
            else -> "Bedieneinheit-Modus: $mode"
        }
        findViewById<Button>(R.id.btnEnableRemote).apply {
            isEnabled = cuReady
            text = if (cuReady) "32-Speed-Schritte freigeben (experimentell)"
                else "Steuerung nur in aktiver 32-Sitzung verfügbar"
        }
        findViewById<Button>(R.id.btnSpeedUp).apply {
            isEnabled = cuReady && remoteEnabled && !controller.isWakeConfirmationPending()
            text = "Speed+ (ein Schritt)"
        }
        findViewById<Button>(R.id.btnSpeedDown).apply {
            isEnabled = cuReady && remoteEnabled && !controller.isWakeConfirmationPending()
            text = "Speed- (ein Schritt)"
        }
        btnShortStop.apply {
            isEnabled = cuReady && remoteEnabled
            text = "Kurzer Stopp (F2 A,A,B)"
        }
        btnLongStop.apply {
            isEnabled = cuReady && remoteEnabled
            text = "Langer Stopp / Standby (F2 A,A)"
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
            Toast.makeText(this, "Bluetooth-Berechtigungen nötig!", Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        controller.disconnect()
    }
}

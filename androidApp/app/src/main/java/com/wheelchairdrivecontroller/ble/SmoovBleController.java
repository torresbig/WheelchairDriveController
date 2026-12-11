package com.wheelchairdrivecontroller.ble;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import com.wheelchairdrivecontroller.crypto.SmoovDecryptor;
import com.wheelchairdrivecontroller.crypto.SmoovEncryptor;
import com.wheelchairdrivecontroller.crypto.SmoovKeyDerivation;
import com.wheelchairdrivecontroller.crypto.SmoovPacketBuilder;
import com.wheelchairdrivecontroller.crypto.SmoovProtocol;
import com.wheelchairdrivecontroller.logging.SmoovLogger;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedList;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public class SmoovBleController {

    private static final String TAG = "SmoovBleController";

    public static final UUID SERVICE_UUID = UUID.fromString("49535343-FE7D-4AE5-8FA9-9FAFD205E455");
    public static final UUID WRITE_CHAR_UUID = UUID.fromString("49535343-8841-43F4-A8D4-ECBE34729BB3");
    public static final UUID NOTIFY_CHAR_UUID = UUID.fromString("49535343-1E4D-4BD9-BA61-23C647249616");
    public static final UUID CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");


    /** Status callback interface for monitoring controller events. */
    public interface StatusCallback {
        default void onConnectionStateChanged(ConnectionState newState) {}
        default void onWorkflowStatus(String message) {}
        default void onDiagnostic(String message) {}
        default void onReadinessChanged(boolean ready) {}
        default void onError(String message) {}
        default void onPairingStarted() {}
        default void onPairingCompleted(boolean success) {}
        default void onControlProbeResponseTimeout() {}
        default void onStoredControlKeyRestored(boolean success) {}
        default void onSocReadStarted() {}
        default void onSocReadFailed(String message) {}
        default void onSocUpdate(int puSoc, int cuSoc) {}
        default void onBmsStateUpdate(BmsState bmsState, boolean charging) {}
        default void onCurrentValuesUpdate(int speed, int assist, int driveProfile, int systemMode, int errorCode) {}
        default void onSpeedMonitorStateChanged(boolean active, String message) {}
        default void onSpeedUpdate(int speedMmPerSec) {}
        default void onDriveSettingsReadStarted() {}
        default void onDriveSettingsRead(int profile, SmoovDriveSettings settings) {}
        default void onDriveSettingsReadFailed(String message) {}
        default void onProfileSwitchFinished(boolean success, String message) {}
        default void onMySettingsWriteFinished(boolean success, String message) {}
        default void onDeviceSettingRead(DeviceSetting setting, byte[] value) {}
        default void onDeviceSettingWriteFinished(DeviceSetting setting, boolean success, String message) {}
        default void onDeviceSettingError(DeviceSetting setting, String message) {}
        default void onTailLightStateChanged(int state, boolean pending) {}
        default void onVersionInfo(String puSw, String cuSw, String hw) {}
        default void onNotification(byte[] sppData) {}
    }

    public interface SignalCallback {
        void onSignal(int rssi);
        void onSignalUnavailable(String reason);
        default void onSignalTimeout() {
            onSignalUnavailable("32-Signalmessung ohne Antwort");
        }
    }

    private void completePendingWakeSpeedStep(SmoovControlUnitSession session) {
        if (!wakeConfirmationPending
                || session.getSystemMode() != (SmoovProtocol.CONTROL_UNIT_MODE_ON & 0xFF)) {
            return;
        }
        int direction = pendingWakeSpeedDirection;
        boolean repeatedSpeed = pendingWakeSpeedRepeated;
        clearPendingWakeSpeedStep();
        if (direction == 0) {
            notifyDiagnostic("32 aktiver Modus nach Aufwecken bestätigt");
            notifyReadinessChanged();
            return;
        }
        if (!isControlUnitReadyForCommands()) {
            notifyError("Aktiver Modus bestätigt, aber der angeforderte Speed-Schritt wurde nicht gesendet");
            return;
        }
        byte[] speed = SmoovPacketBuilder.forControlUnit().buildWriteRemoteSpeed32((byte) direction);
        if (queueCommandForSession(speed, SmoovControlUnitSession.SPEED_ACK_GAP_MS,
                repeatedSpeed)) {
            notifyDiagnostic("32 aktiver Modus bestätigt; genau ein angeforderter Speed-Schritt eingereiht");
        } else {
            notifyError("Aktiver Modus bestätigt, aber der angeforderte Speed-Schritt konnte nicht eingereiht werden");
        }
    }

    private void startWakeConfirmationTimeout() {
        if (wakeConfirmationTimeout != null) mainHandler.removeCallbacks(wakeConfirmationTimeout);
        wakeConfirmationTimeout = () -> {
            wakeConfirmationTimeout = null;
            if (!wakeConfirmationPending) return;
            boolean speedWasPending = pendingWakeSpeedDirection != 0;
            wakeConfirmationPending = false;
            pendingWakeSpeedDirection = 0;
            pendingWakeSpeedRepeated = false;
            pendingWakeSpeedRepeated = false;
            notifyError(speedWasPending
                    ? "Aufwecken nicht als aktiv bestätigt; der Speed-Schritt wurde nicht gesendet"
                    : "Aufwecken nicht als aktiv bestätigt");
            notifyReadinessChanged();
        };
        mainHandler.postDelayed(wakeConfirmationTimeout, WAKE_CONFIRMATION_TIMEOUT_MS);
    }

    private void clearPendingWakeSpeedStep() {
        if (wakeConfirmationTimeout != null) mainHandler.removeCallbacks(wakeConfirmationTimeout);
        wakeConfirmationTimeout = null;
        pendingWakeSpeedDirection = 0;
        wakeConfirmationPending = false;
    }

    public enum ConnectionState {
        DISCONNECTED, CONNECTING, CONNECTED, DISCONNECTING, RECONNECTING
    }

    public enum DriveProfile {
        ECO(0), TOUR(1), SPORT(2), MY(3);
        public final byte value;
        DriveProfile(int v) { this.value = (byte) v; }
    }

    public enum SystemMode {
        OFF(0), STANDBY(1), ACTIVE(2), ERROR(3);
        public final byte value;
        SystemMode(int v) { this.value = (byte) v; }
    }

    public enum AssistLevel {
        OFF(0), ECO(1), TOUR(2), SPORT(3);
        public final byte value;
        AssistLevel(int v) { this.value = (byte) v; }
    }

    public enum BmsState {
        CHARGING(0), DISCHARGING(1), FULL(2), ERROR(3);
        public final byte value;
        BmsState(int v) { this.value = (byte) v; }
    }

    public enum PairingState {
        NOT_IN_PROGRESS(0), IN_PROGRESS(1), CONFIRMED(2), TIMEOUT(3);
        public final byte value;
        PairingState(int v) { this.value = (byte) v; }
    }

    public enum PairingPhase {
        NONE, POWER_UNIT_PAIRING, CONTROL_UNIT_PAIRING, COMPLETE
    }

    private final Context context;
    private final SmoovKeyStore keyStore;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Handler writerHandler;
    private final SmoovPacketBuilder packetBuilder = new SmoovPacketBuilder();

    private SmoovEncryptor puEncryptor;
    private SmoovDecryptor puDecryptor;
    private SmoovEncryptor cuEncryptor;
    private SmoovDecryptor cuDecryptor;

    private BluetoothManager bluetoothManager;
    private BluetoothAdapter bluetoothAdapter;

    private volatile BluetoothGatt puGatt;
    private BluetoothGattCharacteristic puWriteChar;
    private BluetoothGattCharacteristic puNotifyChar;
    private BluetoothDevice puDevice;
    private String puAddress;
    private volatile boolean puConnected = false;
    private boolean puGattReady = false;
    private boolean puPaired = false;
    private boolean puAesActive = false;
    private volatile boolean puAesConfirmed = false;
    private byte puLightEncryptKey = 0;
    private int puMtu = 23;
    private boolean puMtuPending = false;

    private volatile BluetoothGatt cuGatt;
    private BluetoothGattCharacteristic cuWriteChar;
    private BluetoothGattCharacteristic cuNotifyChar;
    private BluetoothDevice cuDevice;
    private String cuAddress;
    private boolean cuConnected = false;
    private boolean cuPaired = false;
    private boolean cuAesActive = false;
    private byte cuLightEncryptKey = 0;
    private int cuMtu = 23;
    private boolean cuMtuPending = false;

    private final Handler keepAliveHandler = new Handler(Looper.getMainLooper());
    private final Runnable keepAliveRunnable = this::sendKeepAlive;
    private static final long KEEP_ALIVE_INTERVAL_MS = 500;
    private AtomicBoolean keepAliveRunning = new AtomicBoolean(false);

    private final Handler pairingHandler = new Handler(Looper.getMainLooper());
    private Runnable pairingTimeoutRunnable;
    private static final long PAIRING_TIMEOUT_MS = 80000;
    private static final long DIRECT_KEY_TIMEOUT_MS = 5000;
    private AtomicBoolean pairingInProgress = new AtomicBoolean(false);
    private final AtomicReference<PairingState> pairingState = new AtomicReference<>(PairingState.NOT_IN_PROGRESS);
    private PairingPhase pairingPhase = PairingPhase.NONE;
    private Runnable directKeyTimeoutRunnable;

    private boolean pendingPairing = false;
    private byte[] pendingControlUnitKey = null;
    private boolean controlUnitKeyPending = false;
    private int pendingControlUnitKeyTelegramId = -1;
    private boolean pendingControlUnitKeyFromStore = false;
    private byte[] pendingEncryptionKey = null;
    private byte[] powerQrFingerprint;
    private boolean pendingKeyForControlUnit = false;
    private boolean pendingDirectKeyAttempt = false;
    private String requestedControlUnitAddress;
    private Runnable aesConfirmationTimeoutRunnable;
    private Runnable controlUnitKeyTimeoutRunnable;
    private boolean controlUnitKeyAccepted = false;
    private PairingState lastReportedControlUnitPairingState;
    private final SmoovSocRequest socRequest = new SmoovSocRequest();
    private final SmoovSocRequest batteryRefreshRequest = new SmoovSocRequest();
    private final Runnable batteryRefreshTimeout = () -> failBatteryRefresh(
            "Akkuaktualisierung: keine passende Antwort");
    private boolean switchingToControlEndpoint = false;
    private Runnable switchTimeoutRunnable;
    private enum ControlProbeStage { IDLE, CCCD, MTU, WRITE, WAIT_RESPONSE, ACK_WRITE, DONE }
    private ControlProbeStage controlProbeStage = ControlProbeStage.IDLE;
    private byte[] controlProbeKey;
    private SmoovDecryptor controlProbeDecryptor;
    private final SmoovBleFrameBuffer controlProbeFrames = new SmoovBleFrameBuffer();
    private Runnable controlProbeTimeout;
    private boolean controlProbeResponseReceived;
    private boolean controlProbeAckSent;
    private boolean automaticControlProbe;
    private boolean signalSessionHeld;
    private boolean signalSessionPending;
    private boolean signalSpeedBlocked;
    private byte[] pendingControlProbeAck;
    // The official app keeps the phone on F6 while the remote talks to 32; set false to restore the old disconnect-first switch.
    private static final boolean KEEP_POWER_UNIT_CONNECTED = true;
    private static final long CONTROL_SESSION_TICK_MS = 50;
    private static final long DRIVE_RESPONSE_TIMEOUT_MS = 10000;
    private static final long GATT_WRITE_TIMEOUT_MS = 10000;
    private static final long WAKE_CONFIRMATION_TIMEOUT_MS = 10000;
    private boolean controlProbeCompleted = false;
    private volatile SmoovControlUnitSession controlSession;
    private int pendingWakeSpeedDirection;
    private boolean wakeConfirmationPending;
    private boolean pendingWakeSpeedRepeated;
    private Runnable wakeConfirmationTimeout;
    private BluetoothGatt manualControlDisconnectGatt;
    private int postDisconnectErrorTid = -1;
    private Runnable postDisconnectErrorTimeout;
    private Runnable postDisconnectErrorFollowUp;
    private BluetoothGatt postDisconnectPowerGatt;
    private int postDisconnectErrorSample;
    private long postDisconnectStartedAt;
    private static final int POST_DISCONNECT_ERROR_SAMPLES = 3;
    private static final long POST_DISCONNECT_ERROR_INTERVAL_MS = 5000;
    private static final long SPEED_POLL_INTERVAL_MS = 1000;
    private boolean speedMonitorActive;
    private int speedRequestTid = -1;
    private int lastSystemDiagnostic = -1;
    private final Runnable speedPoll = this::requestCurrentSpeed;
    private final Runnable speedTimeout = () -> stopSpeedMonitoringWithMessage(
            "Keine passende Antwort auf die Geschwindigkeitsabfrage");
    private enum DriveSettingsReadStage { IDLE, PROFILE, PARAMETERS, VERIFY_PROFILE, WRITE_MY, WRITE_PROFILE, CONFIRM_PROFILE, WRITE_PROFILE_SETTINGS }
    private DriveSettingsReadStage driveSettingsReadStage = DriveSettingsReadStage.IDLE;
    private int driveSettingsReadTid = -1;
    private enum MyWriteStage { IDLE, READ_BEFORE, VERIFY_AFTER, SWITCH_READ_BEFORE, SWITCH_VERIFY_AFTER }
    private MyWriteStage myWriteStage = MyWriteStage.IDLE;
    private Integer mySupport;
    private Integer myStep;
    private Integer myCutoffAngle;
    private SmoovDriveSettings.PerformanceMode myPerformanceMode;
    private Integer myRamp;
    private int myTargetProfile = -1;
    private byte[] expectedMySettings;
    private final byte[][] profileSnapshots = new byte[6][];
    private volatile SettingWriteGuard myWriteGuard;
    private int ledState = -1;
    private int ledRequestTid = -1;
    private int expectedLedState = -1;
    private boolean ledWritePending;
    private volatile SettingWriteGuard ledWriteGuard;
    private final Runnable ledTimeout = () -> failLedRequest("Licht: keine passende Antwort");
    private int driveSettingsProfile = -1;
    private SmoovDriveSettings pendingDriveSettings;
    private final Runnable driveSettingsReadTimeout = () -> failDriveSettingsRead(
            driveSettingsReadStage == DriveSettingsReadStage.WRITE_MY
                    || driveSettingsReadStage == DriveSettingsReadStage.WRITE_PROFILE
                    || driveSettingsReadStage == DriveSettingsReadStage.WRITE_PROFILE_SETTINGS
                    ? "Fahrparameter: Zeitlimit überschritten; bereits gestarteter Write kann noch wirken, Gerätezustand prüfen"
                    : "Fahrparameter: keine passende Antwort innerhalb des Zeitlimits");
    public enum DeviceSetting {
        BUZZER(2, 0x21, 0x22, 0x20, 1),
        MOUNTING_SIDE(1, 0x71, 0x72, 0x70, 1),
        INACTIVITY_TIMES(1, 0x81, 0x82, 0x80, 4);

        final byte service, read, response, write;
        final int length;
        DeviceSetting(int service, int read, int response, int write, int length) {
            this.service = (byte) service;
            this.read = (byte) read;
            this.response = (byte) response;
            this.write = (byte) write;
            this.length = length;
        }
    }
    private enum DeviceSettingStage { IDLE, READ, READ_BEFORE_WRITE, WRITE, VERIFY }
    private DeviceSettingStage deviceSettingStage = DeviceSettingStage.IDLE;
    private DeviceSetting deviceSetting;
    private int deviceSettingTid = -1;
    private Integer deviceSettingFirst;
    private Integer deviceSettingSecond;
    private byte[] deviceSettingExpected;
    private volatile SettingWriteGuard deviceSettingWriteGuard;
    private final Runnable deviceSettingTimeout = () -> failDeviceSetting(
            deviceSettingStage == DeviceSettingStage.WRITE
                    ? "Geräteeinstellung: Zeitlimit überschritten; bereits gestarteter Write kann noch wirken"
                    : "Geräteeinstellung: Zeitlimit überschritten");
    private final Runnable controlSessionTick = this::runControlSessionTick;
    private long lastControlSessionDiagnosticCycle = -1;
    private final SmoovDriveCommandTracker driveCommandTracker = new SmoovDriveCommandTracker();
    private volatile StatusCallback statusCallback;

    private int lastPowerUnitSoc = -1;
    private int lastControlUnitSoc = -1;
    private BmsState lastBmsState = BmsState.ERROR;
    private boolean lastChargerPlugged = false;
    private int lastSpeedMmPerSec = 0;
    private int lastAssistLevel = 0;
    private int lastDriveProfile = 0;
    private int lastSystemMode = 0;
    private int lastErrorCode = 0;

    private boolean autoReconnectEnabled = true;

    private byte[] powerUnitKey;
    private volatile String lastPuRequestSummary;
    private volatile int lastPuRequestTelegramId = -1;

    private final Object writeLock = new Object();
    private final Queue<PendingBleWrite> writeQueue = new LinkedList<>();
    private final Set<BluetoothGatt> abandonedGatts =
            Collections.newSetFromMap(new WeakHashMap<>());
    private PendingBleWrite pendingWrite = null;
    private boolean writeQueuePaused = false;
    private PendingSignal pendingSignal;
    private BluetoothGatt timedOutSignalGatt;

    private static final class PendingSignal {
        final BluetoothGatt gatt;
        final SignalCallback callback;
        Runnable timeout;

        PendingSignal(BluetoothGatt gatt, SignalCallback callback) {
            this.gatt = gatt;
            this.callback = callback;
        }
    }

    private interface WriteCompletion {
        void onComplete(int status);
    }

    private final class SettingWriteGuard {
        private final boolean led;
        private final SmoovControlUnitSession session = controlSession;
        private final long modeRevision = session == null ? -1 : session.getModeRevision();
        private long deadline;
        private final boolean mySettings;
        private boolean active = true;

        SettingWriteGuard(boolean mySettings) {
            this.mySettings = mySettings;
            this.led = false;
        }

        SettingWriteGuard() {
            this.mySettings = false;
            this.led = true;
        }

        private void reject(String message) {
            mainHandler.post(() -> {
                if (led && ledWriteGuard == this) {
                    failLedRequest(message);
                } else if (mySettings && myWriteGuard == this) {
                    failDriveSettingsRead(message);
                } else if (!led && !mySettings && deviceSettingWriteGuard == this) {
                    failDeviceSetting(message);
                }
            });
        }

        synchronized void cancel() {
            active = false;
        }

        synchronized void arm() {
            deadline = SystemClock.elapsedRealtime() + DRIVE_RESPONSE_TIMEOUT_MS;
        }

        synchronized int start(PendingBleWrite write) {
            if (!led && session != null) {
                synchronized (session) {
                    return startChecked(write);
                }
            }
            return startChecked(write);
        }

        private int startChecked(PendingBleWrite write) {
            if (!active || SystemClock.elapsedRealtime() >= deadline ||
                    !puConnected || !puAesConfirmed || write.gatt != puGatt ||
                    (!led && (session == null || controlSession != session ||
                            !session.isStandby() || session.getModeRevision() != modeRevision))) {
                reject(led ? "LED-Änderung vor GATT-Start verworfen; Verbindung oder Zeitlimit prüfen"
                        : "Einstellungsänderung vor GATT-Start verworfen; Standby oder Zeitlimit prüfen");
                return -1;
            }
            write.characteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            write.characteristic.setValue(write.value);
            boolean started = write.gatt.writeCharacteristic(write.characteristic);
            if (!started) reject("Einstellungsänderung konnte nicht gestartet werden");
            return started ? 1 : 0;
        }
    }

    private static final class PendingBleWrite {
        final BluetoothGatt gatt;
        final BluetoothGattCharacteristic characteristic;
        final byte[] value;
        final String requestContext;
        final int telegramId;
        final int serviceId;
        final int paramId;
        final boolean quiet;
        final SmoovControlUnitSession session;
        final SmoovDriveCommandTracker.Request driveRequest;
        final WriteCompletion completion;
        final SettingWriteGuard settingGuard;
        Runnable watchdog;

        PendingBleWrite(BluetoothGatt gatt,
                        BluetoothGattCharacteristic characteristic,
                        byte[] value,
                        String requestContext,
                        int telegramId,
                        int serviceId,
                        int paramId,
                        boolean quiet,
                        SmoovControlUnitSession session,
                        SmoovDriveCommandTracker.Request driveRequest,
                        WriteCompletion completion,
                        SettingWriteGuard settingGuard) {
            this.gatt = gatt;
            this.characteristic = characteristic;
            this.value = value;
            this.requestContext = requestContext;
            this.telegramId = telegramId;
            this.serviceId = serviceId;
            this.paramId = paramId;
            this.quiet = quiet;
            this.session = session;
            this.driveRequest = driveRequest;
            this.completion = completion;
            this.settingGuard = settingGuard;
        }
    }

    private final Handler reconnectHandler = new Handler(Looper.getMainLooper());
    private Runnable reconnectRunnable;
    private int reconnectAttempts = 0;
    private static final int MAX_RECONNECT_ATTEMPTS = 10;
    private static final long BASE_RECONNECT_DELAY_MS = 1000;
    private static final long MAX_RECONNECT_DELAY_MS = 30000;

    public SmoovBleController(Context context) {
        this.context = context.getApplicationContext();
        this.bluetoothManager = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        this.bluetoothAdapter = bluetoothManager.getAdapter();
        this.keyStore = new SmoovKeyStore(this.context);

        HandlerThread writerThread = new HandlerThread("SmoovWriter") {
            @Override
            public void run() {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                super.run();
            }
        };
        writerThread.start();
        this.writerHandler = new Handler(writerThread.getLooper());
    }

    public void setQrCode(String qrCode) {
        if (qrCode == null || qrCode.length() != 22) {
            notifyDiagnostic("PU-QR abgelehnt: erwartete Länge 22; Inhalt nicht protokolliert");
            throw new IllegalArgumentException("QR code must be 22 characters");
        }
        if (puAesConfirmed || puAesActive) {
            notifyDiagnostic("PU-QR kann nach Beginn einer AES-Anfrage nicht geändert werden");
            throw new IllegalStateException("Disconnect before changing the active Power Unit QR code");
        }
        byte[] key = SmoovKeyDerivation.qrToKey(qrCode);
        if (key == null) {
            notifyDiagnostic("PU-QR abgelehnt: ungültiges Format; Inhalt nicht protokolliert");
            throw new IllegalArgumentException("Invalid QR code");
        }
        clearPowerQrFingerprint();
        powerQrFingerprint = qrFingerprint(qrCode);
        if (powerUnitKey != null) Arrays.fill(powerUnitKey, (byte) 0);
        powerUnitKey = key.clone();
        this.puEncryptor = new SmoovEncryptor(key);
        this.puDecryptor = new SmoovDecryptor(key);
        notifyDiagnostic("PU-QR übernommen; Schlüssel lokal abgeleitet (QR/Schlüssel verborgen)");
        if (puGattReady) {
            startDeviceCommunication();
        }
    }

    private static byte[] qrFingerprint(String qrCode) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(qrCode.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public boolean isSamePowerUnitQrCode(String qrCode) {
        return powerQrFingerprint != null && qrCode != null
                && MessageDigest.isEqual(powerQrFingerprint, qrFingerprint(qrCode));
    }

    public void clearPowerQrFingerprint() {
        if (powerQrFingerprint != null) Arrays.fill(powerQrFingerprint, (byte) 0);
        powerQrFingerprint = null;
    }

    public void setStatusCallback(StatusCallback callback) {
        this.statusCallback = callback;
    }

    public void clearStatusCallback(StatusCallback callback) {
        if (this.statusCallback == callback) this.statusCallback = null;
    }

    public SmoovKeyStore getKeyStore() {
        return keyStore;
    }

    public void setAutoReconnect(boolean enabled) {
        this.autoReconnectEnabled = enabled;
    }

    public boolean isPowerUnitConnected() { return puConnected; }
    public boolean isControlUnitConnected() { return puConnected && (cuPaired || controlProbeCompleted); }
    public boolean isPuPaired() { return puAesConfirmed; }
    public boolean isCuPaired() { return cuPaired; }
    public boolean hasControlUnitKey() { return controlProbeKey != null; }
    public int getControlUnitSystemMode() {
        SmoovControlUnitSession session = controlSession;
        return session == null ? -1 : session.getSystemMode();
    }
    public boolean isControlUnitInStandby() {
        SmoovControlUnitSession session = controlSession;
        return session != null && session.isStandby();
    }
    public boolean isWakeSpeedStepPending() { return pendingWakeSpeedDirection != 0; }
    public boolean isWakeConfirmationPending() { return wakeConfirmationPending; }
    public PairingPhase getPairingPhase() { return pairingPhase; }
    public boolean isAesActive() { return puAesConfirmed; }
    public boolean isAesCommunicationReady() { return puConnected && puAesConfirmed; }
    public boolean canScanControlUnitQrCode() {
        return isAesCommunicationReady() && !controlUnitKeyPending && !controlUnitKeyAccepted && !cuPaired;
    }
    public boolean canSwitchToControlEndpoint() {
        return isAesCommunicationReady() && puGatt != null && !switchingToControlEndpoint && cuGatt == null
                && controlProbeKey != null;
    }
    public boolean isControlEndpointConnected() {
        return cuConnected;
    }
    public boolean canStartControlEndpointProbe() {
        return cuConnected && cuGatt != null && cuWriteChar != null && cuNotifyChar != null
                && controlProbeKey != null && controlProbeStage == ControlProbeStage.IDLE;
    }
    public boolean canScanPowerUnitQrCode() {
        return puGattReady && !puAesConfirmed && !puAesActive;
    }

    public void readControlSignal(SignalCallback callback) {
        BluetoothGatt gatt = cuGatt;
        if (gatt == null || !cuConnected || cuWriteChar == null || cuNotifyChar == null
                || (controlProbeStage != ControlProbeStage.IDLE
                    && controlProbeStage != ControlProbeStage.DONE)) {
            callback.onSignalUnavailable("32-Signal derzeit nicht verfügbar");
            return;
        }
        writerHandler.post(() -> {
            if (timedOutSignalGatt == gatt && gatt == cuGatt) {
                mainHandler.post(() -> {
                    if (gatt == cuGatt && cuConnected) callback.onSignalTimeout();
                    else callback.onSignalUnavailable("32-Verbindung während der Signalmessung verloren");
                });
                return;
            }
            if (gatt != cuGatt || pendingSignal != null) {
                mainHandler.post(() -> callback.onSignalUnavailable("32-Signalmessung nicht verfügbar"));
                return;
            }
            synchronized (writeLock) {
                if (pendingWrite != null || !writeQueue.isEmpty() || writeQueuePaused) {
                    mainHandler.post(() -> callback.onSignalUnavailable("32-Signalmessung wegen BLE-Aktivität verschoben"));
                    return;
                }
            }
            PendingSignal request = new PendingSignal(gatt, callback);
            pendingSignal = request;
            request.timeout = () -> {
                if (pendingSignal != request) return;
                pendingSignal = null;
                timedOutSignalGatt = gatt;
                mainHandler.post(() -> {
                    if (gatt == cuGatt && cuConnected) callback.onSignalTimeout();
                    else callback.onSignalUnavailable("32-Verbindung während der Signalmessung verloren");
                });
            };
            boolean started;
            try {
                started = gatt.readRemoteRssi();
            } catch (SecurityException e) {
                pendingSignal = null;
                mainHandler.post(() -> callback.onSignalUnavailable("Bluetooth-Berechtigung für 32-Signalmessung fehlt"));
                return;
            }
            if (!started) {
                pendingSignal = null;
                mainHandler.post(() -> callback.onSignalUnavailable("32-Signalmessung konnte nicht gestartet werden"));
                return;
            }
            writerHandler.postDelayed(request.timeout, 5_000);
        });
    }

    private void completeControlSignal(BluetoothGatt gatt, int rssi, int status) {
        writerHandler.post(() -> {
            if (timedOutSignalGatt == gatt) {
                timedOutSignalGatt = null;
                return;
            }
            PendingSignal request = pendingSignal;
            if (request == null || request.gatt != gatt) return;
            pendingSignal = null;
            writerHandler.removeCallbacks(request.timeout);
            mainHandler.post(() -> {
                if (gatt != cuGatt || !cuConnected) {
                    request.callback.onSignalUnavailable("32-Verbindung während der Signalmessung verloren");
                } else if (status != BluetoothGatt.GATT_SUCCESS || rssi < -127 || rssi > 20) {
                    request.callback.onSignalUnavailable("32-Signalmessung fehlgeschlagen: Bluetooth-Status " + status);
                } else {
                    request.callback.onSignal(rssi);
                }
            });
        });
    }
    public boolean isReadyForCommands() {
        return puConnected && puAesConfirmed && (cuPaired || controlProbeCompleted);
    }

    // ========== Connect / Disconnect ==========

    public boolean connect(String macAddress) {
        return connectPowerUnit(macAddress);
    }

    public boolean connectPowerUnit(String macAddress) {
        return connectPowerUnit(macAddress, false);
    }

    public boolean connectPowerUnitForSetup(String macAddress) {
        return connectPowerUnit(macAddress, true);
    }

    private boolean connectPowerUnit(String macAddress, boolean freshSetup) {
        if (!isBluetoothEnabled()) {
            Log.e(TAG, "Bluetooth not enabled");
            SmoovLogger.log(SmoovLogger.Level.ERROR, TAG, "Bluetooth not enabled");
            notifyError("Bluetooth not enabled");
            return false;
        }

        puAddress = normalizeMacAddress(macAddress);
        if (puAddress == null) {
            SmoovLogger.log(SmoovLogger.Level.ERROR, TAG, "Invalid Power Unit MAC address");
            notifyError("Ungültige Power-Unit-MAC-Adresse");
            return false;
        }
        SmoovLogger.log(SmoovLogger.Level.INFO, TAG, "Connecting to Power Unit: " + redactAddress(puAddress) + (freshSetup ? " (fresh setup)" : ""));
        clearPowerQrFingerprint();
        if (controlProbeKey != null) Arrays.fill(controlProbeKey, (byte) 0);
        controlProbeKey = null;
        clearPendingWakeSpeedStep();
        controlUnitKeyAccepted = false;
        controlProbeCompleted = false;
        try {
            controlProbeKey = freshSetup ? null : keyStore.loadKey("CU:" + puAddress);
            if (powerUnitKey != null) Arrays.fill(powerUnitKey, (byte) 0);
            powerUnitKey = freshSetup ? null : keyStore.loadKey("PU:" + puAddress);
            String savedControlAddress = freshSetup ? null : keyStore.loadControlAddress(puAddress);
            cuAddress = savedControlAddress == null ? null : normalizeMacAddress(savedControlAddress);
            if (savedControlAddress != null && cuAddress == null) {
                throw new IllegalStateException("Gespeicherte Bedieneinheit-Adresse ist ungültig");
            }
            SmoovLogger.log(SmoovLogger.Level.DEBUG, TAG, "Loaded stored keys: PU=" + (powerUnitKey != null) + " CU=" + (controlProbeKey != null) + " CUAddr=" + (cuAddress != null));
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to read stored keys for " + redactAddress(puAddress), e);
            SmoovLogger.log(SmoovLogger.Level.ERROR, TAG, "Failed to read stored keys", e);
            notifyError("Gespeicherte Schlüssel konnten nicht gelesen werden");
            return false;
        }
        cancelPostDisconnectErrorRead("F6 wird neu verbunden");
        packetBuilder.resetTelegramId();
        socRequest.reset();
        clearBatteryRefresh();
        Arrays.fill(profileSnapshots, null);
        try {
            for (int profile = 2; profile <= 5; profile++) {
                byte[] saved = keyStore.loadDriveProfile(puAddress, profile);
                if (saved != null) {
                    new SmoovDriveSettings(saved).toMyWritePayload(null, null, null);
                    profileSnapshots[profile] = saved;
                }
            }
            SmoovLogger.log(SmoovLogger.Level.DEBUG, TAG, "Loaded drive profiles from keystore");
        } catch (IllegalArgumentException | IllegalStateException e) {
            Arrays.fill(profileSnapshots, null);
            SmoovLogger.log(SmoovLogger.Level.WARN, TAG, "Failed to load drive profiles", e);
            notifyError("Gespeicherte Fahrprofile konnten nicht geladen werden; Profilwechsel gesperrt");
        }
        notifyDiagnostic("GATT-Verbindungsversuch zur Power Unit " + redactAddress(puAddress));
        SmoovLogger.log(SmoovLogger.Level.INFO, TAG, "Starting GATT connection to " + redactAddress(puAddress));
        puConnected = false;
        puGattReady = false;
        puPaired = false;
        puAesConfirmed = false;
        lastPuRequestSummary = null;
        lastPuRequestTelegramId = -1;
        lastPowerUnitSoc = -1;
        lastControlUnitSoc = -1;
        cuPaired = false;
        puLightEncryptKey = computeLightEncryptKey(puAddress);
        puAesActive = false;
        notifyConnectionStateChanged();
        notifyReadinessChanged();
        notifyWorkflowStatus(controlProbeKey == null
                ? "Verbinde mit Power Unit " + redactAddress(puAddress)
                : "Verbinde mit Power Unit " + redactAddress(puAddress)
                        + "; gespeicherter Bedieneinheit-Key ist verfügbar");

        puDevice = bluetoothAdapter.getRemoteDevice(puAddress);
        if (puDevice == null) {
            Log.e(TAG, "Power Unit device not found: " + redactAddress(puAddress));
            SmoovLogger.log(SmoovLogger.Level.ERROR, TAG, "Power Unit device not found: " + redactAddress(puAddress));
            notifyError("Device not found");
            return false;
        }

        puGatt = puDevice.connectGatt(context, false, puGattCallback);
        if (puGatt == null) {
            SmoovLogger.log(SmoovLogger.Level.ERROR, TAG, "Failed to start GATT connection");
            notifyError("GATT-Verbindungsversuch zur Power Unit konnte nicht gestartet werden");
            notifyConnectionStateChanged();
            return false;
        }
        notifyConnectionStateChanged();
        return true;
    }

    public boolean connectControlUnit(String macAddress) {
        notifyError("Separater CU-GATT-Connect wird im offiziellen Pairing-Ablauf nicht verwendet");
        return false;
    }

    public boolean switchToControlEndpoint() {
        if (!canSwitchToControlEndpoint()) {
            notifyError("Wechsel erst nach bestätigtem CU-Key-Write und mit verfügbarem CU-Key möglich; ggf. CU-QR erneut scannen");
            return false;
        }
        cancelPostDisconnectErrorRead("eine neue 32-Verbindung wird aufgebaut");
        if (KEEP_POWER_UNIT_CONNECTED) {
            notifyDiagnostic("F6 bleibt verbunden; Verbindung zu 32 wird parallel aufgebaut");
            notifyWorkflowStatus("Verbinde zusätzlich zu 32; die Verbindung zu F6 bleibt bestehen.");
            openControlEndpointGatt(controlProbeKey == null ? null : controlProbeKey.clone());
            return cuGatt != null;
        }
        switchingToControlEndpoint = true;
        stopKeepAlive();
        stopReconnect();
        notifyDiagnostic("F6 wird getrennt; Verbindung zu 32 erst nach GATT-Trennungsbestätigung");
        notifyWorkflowStatus("Trenne Power Unit; danach Verbindungsdiagnose an 32. Pairing-Abschluss unbekannt.");
        notifyConnectionStateChanged();
        switchTimeoutRunnable = () -> {
            if (switchingToControlEndpoint) {
                switchingToControlEndpoint = false;
                switchTimeoutRunnable = null;
                notifyError("Trennung von F6 nicht bestätigt; Verbindung zu 32 wurde nicht gestartet");
                notifyWorkflowStatus("Wechsel abgebrochen. Bitte Verbindung prüfen und erneut beginnen.");
                notifyConnectionStateChanged();
            }
        };
        mainHandler.postDelayed(switchTimeoutRunnable, 10000);
        puGatt.disconnect();
        return true;
    }

    public boolean startControlEndpointSession() {
        if (!canSwitchToControlEndpoint()) {
            return switchToControlEndpoint();
        }
        automaticControlProbe = true;
        if (!switchToControlEndpoint()) {
            automaticControlProbe = false;
            return false;
        }
        return true;
    }

    public boolean startPassiveControlEndpoint() {
        automaticControlProbe = false;
        signalSessionHeld = true;
        if (switchToControlEndpoint()) return true;
        signalSessionHeld = false;
        return false;
    }

    public boolean isSignalSessionPending() {
        return signalSessionPending;
    }

    public boolean releaseSignalSession() {
        if (!signalSessionHeld || !signalSessionPending || !cuConnected || cuGatt == null) return false;
        signalSessionHeld = false;
        signalSessionPending = false;
        startControlSession();
        return true;
    }

    public boolean startControlEndpointProbe() {
        if (!canStartControlEndpointProbe()) {
            notifyError("32-Pairing-Test nicht bereit oder bereits versucht");
            return false;
        }
        controlProbeStage = ControlProbeStage.CCCD;
        controlProbeDecryptor = new SmoovDecryptor(controlProbeKey);
        controlProbeFrames.reset();
        controlProbeResponseReceived = false;
        controlProbeAckSent = false;
        pendingControlProbeAck = null;
        BluetoothGattDescriptor cccd = cuNotifyChar.getDescriptor(CCCD_UUID);
        if (cccd == null || !cuGatt.setCharacteristicNotification(cuNotifyChar, true)) {
            failControlProbe("32: Notification-Descriptor fehlt oder lokale Anmeldung fehlgeschlagen");
            return false;
        }
        cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
        startControlProbeTimeout("Notification-CCCD");
        if (!cuGatt.writeDescriptor(cccd)) {
            failControlProbe("32: Notification-CCCD-Write konnte nicht gestartet werden");
            return false;
        }
        notifyDiagnostic("32 Pairing-Test: Notification-CCCD-Write gestartet; noch kein Anwendungsbefehl");
        notifyWorkflowStatus("32 Pairing-Test: Notifications und MTU werden vorbereitet.");
        return true;
    }

    private void sendControlEndpointProbe(BluetoothGatt gatt) {
        byte[] packet = SmoovPacketBuilder.buildObservedControlUnitPairingProbe();
        byte[] wire;
        try {
            wire = new SmoovEncryptor(controlProbeKey).encryptPacket(packet);
        } catch (RuntimeException e) {
            Log.e(TAG, "32 probe encryption failed", e);
            failControlProbe("32: Pairing-Test konnte nicht verschlüsselt werden");
            return;
        }
        if (wire.length > cuMtu - 3) {
            failControlProbe("32: Pairing-Test überschreitet die ausgehandelte MTU-Nutzlast");
            return;
        }
        controlProbeStage = ControlProbeStage.WRITE;
        cuWriteChar.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        cuWriteChar.setValue(wire);
        notifyDiagnostic("32 TX Pairing-Test: proto=0x01 TID=0x80 SRC=0x04 DST=0x00 "
                + "SID=0x18 PID=0x11 Nutzdaten=0 B, CU-AES, " + wire.length
                + " B bei MTU " + cuMtu + ", Write mit Antwort");
        startControlProbeTimeout("GATT-Write-Callback");
        if (!gatt.writeCharacteristic(cuWriteChar)) {
            failControlProbe("32: Pairing-Test-GATT-Write konnte nicht gestartet werden");
        }
    }

    private void handleControlProbeNotification(byte[] data) {
        if (controlSession != null) {
            handleControlSessionNotification(data);
            return;
        }
        notifyDiagnostic("32 Notification empfangen: " + data.length + " B; Inhalt verborgen");
        try {
            for (byte[] frame : controlProbeFrames.append(data)) {
                boolean crcValid = SmoovProtocol.verifyAndDestuff(frame) != null;
                notifyDiagnostic("32 Frame vollständig: " + frame.length + " B, CRC "
                        + (crcValid ? "gültig" : "ungültig"));
                if (!crcValid) continue;
                byte[] cuSpp = describeControlProbeDecryption("CU", controlProbeDecryptor, frame);
                describeControlProbeDecryption("PU", puDecryptor, frame);
                if (controlProbeStage != ControlProbeStage.WRITE
                        && controlProbeStage != ControlProbeStage.WAIT_RESPONSE) continue;
                byte[] ack = SmoovPacketBuilder.buildObservedControlEndpointAck(cuSpp);
                if (ack == null) continue;
                if (controlProbeAckSent || controlProbeResponseReceived) {
                    notifyDiagnostic("32 passende Antwort erneut empfangen; kein weiteres ACK");
                    continue;
                }
                controlProbeResponseReceived = true;
                if (controlProbeStage == ControlProbeStage.WRITE) {
                    pendingControlProbeAck = ack;
                    notifyDiagnostic("32 exakt passende CU-Key-Antwort vor GATT-Write-Callback empfangen; ACK vorgemerkt");
                } else {
                    sendControlEndpointAck(ack);
                }
            }
        } catch (IllegalArgumentException e) {
            notifyError("32 Notification-Framing ungültig: " + e.getMessage());
        }
    }

    private byte[] describeControlProbeDecryption(String keyRole, SmoovDecryptor decryptor, byte[] frame) {
        if (decryptor == null) {
            notifyDiagnostic("32 AES-Prüfung " + keyRole + ": Key nicht verfügbar");
            return null;
        }
        byte[] spp = decryptor.decryptPacket(frame);
        if (spp == null || spp.length < SmoovProtocol.SPP_HEADER_SIZE_WITH_PROT
                || spp[SmoovProtocol.POS_PROTOCOL_ID] != SmoovProtocol.PROTOCOL_ID_STANDARD) {
            notifyDiagnostic("32 AES-Prüfung " + keyRole + ": kein gültiges Standard-SPP-Paket");
            return null;
        }
        int tid = spp[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
        int sid = spp[SmoovProtocol.POS_SERVICE_ID] & 0xFF;
        int pid = spp[SmoovProtocol.POS_PARAM_ID] & 0xFF;
        int payloadLength = spp.length - SmoovProtocol.SPP_HEADER_SIZE_WITH_PROT;
        notifyDiagnostic(String.format("32 RX SPP (%s-Key): proto=0x%02X TID=0x%02X SRC=0x%02X "
                        + "DST=0x%02X SID=0x%02X PID=0x%02X Nutzdaten=%d B, TID %s",
                keyRole, spp[SmoovProtocol.POS_PROTOCOL_ID] & 0xFF, tid,
                spp[SmoovProtocol.POS_SOURCE_ID] & 0xFF, spp[SmoovProtocol.POS_DEST_ID] & 0xFF,
                sid, pid, payloadLength, tid == 0x80 ? "passend" : "abweichend"));
        if (pid == (SmoovProtocol.PID_ACKNOWLEDGE & 0xFF) && payloadLength == 1) {
            notifyDiagnostic("32 generische Antwort erkannt; Nutzdaten verborgen, Pairing-Abschluss nicht belegt");
        }
        return spp;
    }

    private void sendControlEndpointAck(byte[] ack) {
        if (controlProbeAckSent || ack == null
                || !controlProbeResponseReceived
                || (controlProbeStage != ControlProbeStage.WRITE
                        && controlProbeStage != ControlProbeStage.WAIT_RESPONSE)) {
            return;
        }
        controlProbeAckSent = true;
        pendingControlProbeAck = null;
        if (puEncryptor == null || cuGatt == null || cuWriteChar == null || !cuConnected) {
            failControlProbe("32: PU-AES-Key oder GATT-Verbindung für korreliertes ACK fehlt; Pairing-Status unbekannt");
            return;
        }
        byte[] wire;
        try {
            wire = puEncryptor.encryptPacket(ack);
        } catch (RuntimeException e) {
            Log.e(TAG, "32 correlated ACK encryption failed", e);
            failControlProbe("32: Korrelierter ACK konnte nicht verschlüsselt werden");
            return;
        }
        if (wire.length > cuMtu - 3) {
            failControlProbe("32: Korrelierter ACK überschreitet die ausgehandelte MTU-Nutzlast");
            return;
        }
        int telegramId = ack[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
        int serviceId = ack[SmoovProtocol.POS_SERVICE_ID] & 0xFF;
        int paramId = ack[SmoovProtocol.POS_PARAM_ID] & 0xFF;
        BluetoothGatt ackGatt = cuGatt;
        controlProbeStage = ControlProbeStage.ACK_WRITE;
        startControlProbeTimeout("GATT-Write-Callback des ACK");
        if (!enqueueWrite(cuGatt, cuWriteChar, wire,
                "32 korreliertes PU-AES-ACK TID=0x" + String.format("%02X", telegramId)
                        + " SID=0x" + String.format("%02X", serviceId)
                        + " PID=0x" + String.format("%02X", paramId),
                telegramId, serviceId, paramId, false, status -> {
                    if (ackGatt != cuGatt || controlProbeStage != ControlProbeStage.ACK_WRITE) return;
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        finishControlProbe();
                    } else {
                        failControlProbe("32: Korrelierter ACK konnte nicht geschrieben werden; GATT-Status="
                                + status + "; Pairing-Status unbekannt");
                    }
                })) {
            failControlProbe("32: Korrelierter ACK konnte nicht eingereiht werden; Pairing-Status unbekannt");
        }
    }

    private void startControlProbeTimeout(String waitingFor) {
        if (controlProbeTimeout != null) mainHandler.removeCallbacks(controlProbeTimeout);
        controlProbeTimeout = () -> {
            controlProbeTimeout = null;
            boolean responseTimeout = controlProbeStage == ControlProbeStage.WAIT_RESPONSE;
            failControlProbe("32: Timeout beim Warten auf " + waitingFor + "; Pairing-Status unbekannt");
            if (responseTimeout && statusCallback != null) statusCallback.onControlProbeResponseTimeout();
        };
        mainHandler.postDelayed(controlProbeTimeout, 10000);
    }

    private void finishControlProbe() {
        if (controlProbeTimeout != null) mainHandler.removeCallbacks(controlProbeTimeout);
        controlProbeTimeout = null;
        controlProbeStage = ControlProbeStage.DONE;
        controlProbeCompleted = true;
        if (puAddress != null && cuAddress != null) {
            try {
                if (powerUnitKey == null || controlProbeKey == null ||
                        !Arrays.equals(keyStore.loadKey("PU:" + puAddress), powerUnitKey) ||
                        !Arrays.equals(keyStore.loadKey("CU:" + puAddress), controlProbeKey)) {
                    throw new IllegalStateException("Confirmed keys are not stored");
                }
                keyStore.saveControlAddress(puAddress, cuAddress);
                keyStore.saveDeviceAddress(puAddress);
            } catch (RuntimeException e) {
                Log.e(TAG, "Failed to persist confirmed device addresses", e);
                notifyError("Verbindung bestätigt, aber Geräteadressen konnten nicht sicher gespeichert werden");
            }
        }
        notifyDiagnostic("32 korreliertes ACK auf GATT-Ebene bestätigt; ACK-Inhalt verborgen");
        notifyWorkflowStatus("32 exakt passende CU-Key-verschlüsselte Antwort empfangen; ACK auf GATT-Ebene bestätigt. Pairing-Erfolg unbekannt.");
        if (signalSessionHeld) {
            signalSessionPending = true;
            notifyWorkflowStatus("32-Probe bestätigt; Einschalten wartet auf stabile Signalmessung.");
        } else {
            startControlSession();
        }
    }

    // ========== Control-unit session on endpoint 32 ==========

    private void startControlSession() {
        if (controlSession != null) return;
        controlProbeFrames.reset();
        controlSession = new SmoovControlUnitSession(this::phoneBatteryPercent);
        lastControlSessionDiagnosticCycle = -1;
        controlSession.start(SystemClock.elapsedRealtime());
        notifyDiagnostic("32 Bedieneinheit-Sitzung gestartet (Ablauf der Original-Fernbedienung; keine Fahrbefehle)");
        notifyWorkflowStatus("32 Bedieneinheit-Sitzung läuft: Identität melden, Antrieb abfragen, Antworten quittieren. Keine Fahrbefehle.");
        notifyReadinessChanged();
        mainHandler.removeCallbacks(controlSessionTick);
        mainHandler.postDelayed(controlSessionTick, CONTROL_SESSION_TICK_MS);
    }

    private int phoneBatteryPercent() {
        BatteryManager manager = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
        int percent = manager == null ? 0 : manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        return Math.max(0, Math.min(100, percent));
    }

    private void runControlSessionTick() {
        SmoovControlUnitSession session = controlSession;
        if (session == null || session.getState() != SmoovControlUnitSession.State.RUNNING) return;
        long now = SystemClock.elapsedRealtime();
        if (session.checkTimeout(now)) {
            failControlSession(session.getFailureReason());
            return;
        }
        byte[] request = session.nextRequest(now);
        if (request != null && !sendControlSessionPacket(request, "32 Sitzung")) {
            failControlSession("Paket für 32 konnte nicht gesendet werden");
            return;
        }
        mainHandler.postDelayed(controlSessionTick, CONTROL_SESSION_TICK_MS);
    }

    private boolean sendControlSessionPacket(byte[] spp, String label) {
        if (puEncryptor == null || cuGatt == null || cuWriteChar == null || !cuConnected) return false;
        try {
            int telegramId = spp[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
            int serviceId = spp[SmoovProtocol.POS_SERVICE_ID] & 0xFF;
            int paramId = spp[SmoovProtocol.POS_PARAM_ID] & 0xFF;
            SmoovDriveCommandTracker.Request speedRequest = null;
            if (serviceId == (SmoovProtocol.SERVICE_ID_DRIVE_CTRL & 0xFF)
                    && paramId == (SmoovProtocol.PID_REMOTE_SPEED_STEP & 0xFF)) {
                speedRequest = driveCommandTracker.findSpeed(telegramId);
                if (speedRequest == null) {
                    notifyError("32 Speed-Schritt kann nicht mehr verfolgt werden");
                    return false;
                }
            }
            return enqueueWrite(cuGatt, cuWriteChar, puEncryptor.encryptPacket(spp),
                    label + " TID=0x" + String.format("%02X", telegramId)
                            + " SID=0x" + String.format("%02X", serviceId)
                            + " PID=0x" + String.format("%02X", paramId),
                    telegramId, serviceId, paramId, true, null, speedRequest);
        } catch (RuntimeException e) {
            Log.e(TAG, "32 session packet encryption failed", e);
            return false;
        }
    }

    private void handleControlSessionNotification(byte[] data) {
        SmoovControlUnitSession session = controlSession;
        if (session == null || puDecryptor == null) return;
        try {
            for (byte[] frame : controlProbeFrames.append(data)) {
                byte[] spp = puDecryptor.decryptPacket(frame);
                if (spp == null) {
                    notifyDiagnostic("32 Sitzung: Frame (" + frame.length + " B) mit PU-Key nicht entschlüsselbar; ignoriert");
                    continue;
                }
                // Pass ALL decrypted 32-session SPP to dispatchNotification for drive command tracker correlation
                // (session.handleIncoming only handles polling step responses; drive command ACKs need tracker)
                // Session traffic uses PU-AES key -> decrypted SPP ALWAYS has protocol ID (0x01)
                dispatchNotification(spp, true, true);

                byte[] ack = session.handleIncoming(spp, SystemClock.elapsedRealtime());
                String ignoredResponse = session.consumeIgnoredResponse();
                if (ignoredResponse != null) notifyDiagnostic("32 Sitzung: " + ignoredResponse);
                if (ack != null && !sendControlSessionPacket(ack, "32 Sitzung ACK")) {
                    failControlSession("ACK für 32 konnte nicht gesendet werden");
                    return;
                }
                completePendingWakeSpeedStep(session);
            }
        } catch (IllegalArgumentException e) {
            notifyError("32 Sitzung: Notification-Framing ungültig: " + e.getMessage());
            return;
        }
        if (session.getState() == SmoovControlUnitSession.State.FAILED) {
            failControlSession(session.getFailureReason());
        } else if (session.consumeStatusChanged()) {
            reportControlSessionStatus(session);
        }
    }

    private void reportControlSessionStatus(SmoovControlUnitSession session) {
        notifyWorkflowStatus("32 Sitzung läuft: " + session.describe());
        int cycles = session.getCompletedCycles();
        if (cycles != lastControlSessionDiagnosticCycle && (cycles <= 2 || cycles % 10 == 0)) {
            lastControlSessionDiagnosticCycle = cycles;
            notifyDiagnostic("32 Sitzung: " + session.describe());
        }
    }

    private void failControlSession(String reason) {
        SmoovControlUnitSession session = controlSession;
        if (session == null) return;
        boolean wakeWasPending = wakeConfirmationPending;
        boolean wakeSpeedWasPending = pendingWakeSpeedDirection != 0;
        clearPendingWakeSpeedStep();
        mainHandler.removeCallbacks(controlSessionTick);
        synchronized (session) {
            session.stop();
            controlSession = null;
        }
        controlProbeCompleted = false;
        notifyError("32 Sitzung beendet: " + reason + ". Letzter Stand: " + session.describe());
        if (wakeWasPending) {
            notifyError(wakeSpeedWasPending
                    ? "Aufwecken nicht bestätigt; der angeforderte Speed-Schritt wurde nicht gesendet"
                    : "Aufwecken nicht bestätigt");
        }
        notifyWorkflowStatus("32 Sitzung beendet: " + reason);
        notifyReadinessChanged();
    }

    private void stopControlSession(String reason) {
        SmoovControlUnitSession session = controlSession;
        if (session == null) return;
        clearPendingWakeSpeedStep();
        mainHandler.removeCallbacks(controlSessionTick);
        synchronized (session) {
            session.stop();
            controlSession = null;
        }
        controlProbeCompleted = false;
        notifyDiagnostic("32 Sitzung gestoppt (" + reason + "): " + session.describe());
        notifyWorkflowStatus("32 Sitzung gestoppt (" + reason + ").");
        notifyReadinessChanged();
    }

    /** User-initiated stop: ends the session and closes the connection to 32. */
    public void stopControlEndpointSession() {
        boolean hadSession = controlSession != null;
        // Send INTENDED_DISCONNECT announcement BEFORE dropping the connection
        sendAnnounceDisconnect();
        stopControlSession("manuell");
        BluetoothGatt gatt = cuGatt;
        if (gatt != null) {
            if (hadSession) manualControlDisconnectGatt = gatt;
            notifyDiagnostic("32 wird getrennt");
            gatt.disconnect();
        }
    }

    public boolean isControlSessionRunning() {
        return controlSession != null;
    }

    private void failControlProbe(String message) {
        if (controlProbeTimeout != null) mainHandler.removeCallbacks(controlProbeTimeout);
        controlProbeTimeout = null;
        controlProbeStage = ControlProbeStage.DONE;
        controlProbeCompleted = false;
        notifyError(message);
        notifyWorkflowStatus(message);
    }

    private void clearControlProbe() {
        signalSessionHeld = false;
        signalSessionPending = false;
        clearPendingWakeSpeedStep();
        automaticControlProbe = false;
        if (controlProbeTimeout != null) mainHandler.removeCallbacks(controlProbeTimeout);
        controlProbeTimeout = null;
        controlProbeStage = ControlProbeStage.IDLE;
        controlProbeCompleted = false;
        controlProbeResponseReceived = false;
        controlProbeAckSent = false;
        pendingControlProbeAck = null;
        controlProbeFrames.reset();
        controlProbeDecryptor = null;
        if (controlProbeKey != null) Arrays.fill(controlProbeKey, (byte) 0);
        controlProbeKey = null;
    }

    private void connectControlEndpointDiagnostic() {
        byte[] key = controlProbeKey == null ? null : controlProbeKey.clone();
        disconnect();
        openControlEndpointGatt(key);
    }

    public boolean setControlEndpointAddress(String address) {
        String normalized = normalizeMacAddress(address);
        if (normalized == null) {
            notifyError("Ungültige Bedieneinheit-Adresse");
            return false;
        }
        if (!isAesCommunicationReady() || puAddress == null || cuGatt != null) {
            notifyError("Antrieb verbinden und vorhandene Bedieneinheit-Sitzung beenden");
            return false;
        }
        cuAddress = normalized;
        return true;
    }

    public boolean hasControlEndpointAddress() {
        return cuAddress != null;
    }

    private void openControlEndpointGatt(byte[] key) {
        if (cuAddress == null) {
            if (key != null) Arrays.fill(key, (byte) 0);
            notifyError("Bedieneinheit-Adresse fehlt; bitte Bluetooth-Suche starten");
            return;
        }
        controlProbeKey = key;
        notifyDiagnostic("Diagnose-Verbindungsversuch zu " + redactAddress(cuAddress)
                + "; keine Schlüssel- oder Anwendungsbefehle");
        notifyWorkflowStatus("Verbinde zu 32 für GATT-Diagnose. Pairing und Authentifizierung sind nicht bestätigt.");
        cuDevice = bluetoothAdapter.getRemoteDevice(cuAddress);
        cuGatt = cuDevice.connectGatt(context, false, cuDiagnosticCallback);
        if (cuGatt == null) {
            clearControlProbe();
            notifyError("GATT-Verbindungsversuch zu 32 konnte nicht gestartet werden");
        }
        notifyConnectionStateChanged();
    }

    public void disconnect() {
        clearPowerQrFingerprint();
        invalidateLedState();
        failDeviceSetting("F6 getrennt");
        stopSpeedMonitoringWithMessage("F6 getrennt");
        failDriveSettingsRead("F6 getrennt, Fahrparameter-Abfrage abgebrochen");
        Arrays.fill(profileSnapshots, null);
        manualControlDisconnectGatt = null;
        cancelPostDisconnectErrorRead("Verbindung wird manuell getrennt");
        switchingToControlEndpoint = false;
        if (switchTimeoutRunnable != null) {
            mainHandler.removeCallbacks(switchTimeoutRunnable);
            switchTimeoutRunnable = null;
        }
        stopKeepAlive();
        stopReconnect();
        cancelPairing();
        // Send INTENDED_DISCONNECT announcement BEFORE dropping the connection
        sendAnnounceDisconnect();
        stopControlSession("Verbindung getrennt");
        clearControlProbe();
        driveCommandTracker.clear();

        if (cuGatt != null) {
            discardWritesForGatt(cuGatt);
            cuGatt.disconnect();
            cuGatt.close();
            cuGatt = null;
        }
        cuWriteChar = null;
        cuNotifyChar = null;
        cuConnected = false;
        cuPaired = false;
        cuAesActive = false;
        cuEncryptor = null;
        cuDecryptor = null;

        if (puGatt != null) {
            discardWritesForGatt(puGatt);
            puGatt.disconnect();
            puGatt.close();
            puGatt = null;
        }
        puConnected = false;
        puGattReady = false;
        puPaired = false;
        puAesActive = false;
        if (powerUnitKey != null) Arrays.fill(powerUnitKey, (byte) 0);
        powerUnitKey = null;
        puEncryptor = null;
        puDecryptor = null;
        puWriteChar = null;
        puNotifyChar = null;
        pairingPhase = PairingPhase.NONE;
        pendingControlUnitKey = null;
        controlUnitKeyPending = false;
        pendingControlUnitKeyTelegramId = -1;
        controlUnitKeyAccepted = false;
        pendingControlUnitKeyFromStore = false;
        lastReportedControlUnitPairingState = null;
        puAesConfirmed = false;
        socRequest.reset();
        clearBatteryRefresh();
        Arrays.fill(profileSnapshots, null);
        lastPuRequestSummary = null;
        lastPuRequestTelegramId = -1;
        if (aesConfirmationTimeoutRunnable != null) {
            pairingHandler.removeCallbacks(aesConfirmationTimeoutRunnable);
            aesConfirmationTimeoutRunnable = null;
        }
        if (controlUnitKeyTimeoutRunnable != null) {
            pairingHandler.removeCallbacks(controlUnitKeyTimeoutRunnable);
            controlUnitKeyTimeoutRunnable = null;
        }
        notifyConnectionStateChanged();
        notifyReadinessChanged();
        notifyWorkflowStatus("Getrennt");
    }

    // ========== Unverified drive-test commands (routed to 32, encrypted with the PU AES context) ==========

    public boolean setSystemMode(SystemMode mode) {
        return sendDriveCommand(packetBuilder.buildWriteSystemMode(mode.value));
    }

    public boolean setDriveProfile(DriveProfile profile) {
        return sendDriveCommand(packetBuilder.buildWriteDriveProfile(profile.value));
    }

    public boolean setSpeed(int speedMmPerSec) {
        return sendDriveCommand(packetBuilder.buildWriteRemoteSpeed(speedMmPerSec));
    }

    public boolean setAssistLevel(AssistLevel level) {
        return sendDriveCommand(packetBuilder.buildWriteAssistLevel(level.value));
    }

    public boolean enableRemote() {
        if (!isReadyForCommands()) {
            notifyError("Aktivierungstest nicht gesendet: Voraussetzungen des F6-Testpfads nicht erfüllt");
            return false;
        }
        boolean ok = setSystemMode(SystemMode.ACTIVE);
        if (ok) {
            ok = setAssistLevel(AssistLevel.ECO);
        }
        return ok;
    }

    public boolean emergencyStop() {
        Log.w(TAG, "Unverified stop commands requested");
        if (!isReadyForCommands()) {
            notifyError("Stopp-Test nicht gesendet: Voraussetzungen des F6-Testpfads nicht erfüllt");
            return false;
        }
        boolean ok = setSpeed(0);
        ok &= setSystemMode(SystemMode.OFF);
        return ok;
    }

    // ========== 32-Endpoint (Control Unit) Drive Commands ==========
    // These commands are sent over the 32-endpoint (cuGatt) with Remote headers (SRC=0x04, DST=0x00)

    /** Check if 32-endpoint is ready for drive commands (paired, session running). */
    public boolean isControlUnitReadyForCommands() {
        return (cuPaired || controlProbeCompleted) && controlSession != null
                && controlSession.getState() == SmoovControlUnitSession.State.RUNNING
                && cuConnected && cuWriteChar != null && puEncryptor != null;
    }

    /** Send one captured speed-step impulse to endpoint 32. */
    public boolean stepSpeed32(int direction) {
        return stepSpeed32(direction, false);
    }

    public boolean stepSpeed32(int direction, boolean autoWake) {
        return stepSpeed32(direction, autoWake, false);
    }

    public boolean stepSpeed32(int direction, boolean autoWake, boolean repeatedSpeed) {
        if (signalSpeedBlocked) {
            notifyError("Speed-Schritt gesperrt: Signalbedingter Standby oder Wiederverbindung läuft");
            return false;
        }
        if (!isControlUnitReadyForCommands()) {
            notifyError("Speed-Schritt an 32 nicht gesendet: 32-Sitzung nicht aktiv");
            return false;
        }
        if (direction != -1 && direction != 1) {
            notifyError("Speed-Schritt an 32 nicht gesendet: Richtung muss -1 oder +1 sein");
            return false;
        }
        if (wakeConfirmationPending) {
            notifyError("Speed-Schritt nicht gesendet: Aufwecken wird noch bestätigt");
            return false;
        }
        if (repeatedSpeed && controlSession.hasQueuedSpeedCommand()) return true;
        if (!controlSession.canQueueSpeedCommand()) {
            notifyError("Speed-Schritt nicht eingereiht: zu viele wartende Speed-Schritte");
            return false;
        }
        SmoovPacketBuilder cuBuilder = SmoovPacketBuilder.forControlUnit();
        if (autoWake && isControlUnitInStandby()) {
            pendingWakeSpeedDirection = direction;
            pendingWakeSpeedRepeated = repeatedSpeed;
            wakeConfirmationPending = true;
            if (!queueCommandForSession(cuBuilder.buildWriteControlUnitMode32(
                    SmoovProtocol.CONTROL_UNIT_MODE_ON))) {
                clearPendingWakeSpeedStep();
                return false;
            }
            startWakeConfirmationTimeout();
            notifyDiagnostic("32 Wake angefordert; der Speed-Schritt wartet auf bestätigten aktiven Modus");
            return true;
        }
        byte[] packet = cuBuilder.buildWriteRemoteSpeed32((byte) direction);
        return queueCommandForSession(packet, SmoovControlUnitSession.SPEED_ACK_GAP_MS,
                repeatedSpeed);
    }

    public void cancelQueuedSpeedSteps(boolean repeatedOnly) {
        SmoovControlUnitSession session = controlSession;
        if (session == null) return;
        for (int telegramId : session.cancelQueuedSpeedCommands(repeatedOnly)) {
            driveCommandTracker.cancelQueuedSpeed(telegramId);
        }
        synchronized (writeLock) {
            int telegramId = session.pendingSpeedTelegramId(repeatedOnly);
            SmoovDriveCommandTracker.Request request = driveCommandTracker.findSpeed(telegramId);
            if (telegramId >= 0 && request != null && !request.gattStarted) {
                driveCommandTracker.cancelQueuedSpeed(telegramId);
                session.cancelPendingSpeedCommand(SystemClock.elapsedRealtime());
            }
        }
        if (!repeatedOnly || pendingWakeSpeedRepeated) {
            pendingWakeSpeedDirection = 0;
            pendingWakeSpeedRepeated = false;
        }
    }

    public void setSignalSpeedBlocked(boolean blocked) {
        signalSpeedBlocked = blocked;
        if (blocked) cancelQueuedSpeedSteps(false);
    }

    public boolean wakeControlUnit32() {
        if (!isControlUnitReadyForCommands()) {
            notifyError("Aufwecken an 32 nicht gesendet: 32-Sitzung nicht aktiv");
            return false;
        }
        if (!isControlUnitInStandby()) {
            notifyError("Aufwecken an 32 nicht gesendet: Standby ist nicht bestätigt");
            return false;
        }
        if (wakeConfirmationPending) {
            notifyError("Aufwecken an 32 nicht gesendet: eine Wake-Bestätigung steht noch aus");
            return false;
        }
        SmoovPacketBuilder cuBuilder = SmoovPacketBuilder.forControlUnit();
        if (!queueCommandForSession(cuBuilder.buildWriteControlUnitMode32(
                SmoovProtocol.CONTROL_UNIT_MODE_ON))) {
            return false;
        }
        wakeConfirmationPending = true;
        startWakeConfirmationTimeout();
        notifyDiagnostic("32 Aufwecken (vorhandener 01/10-ON-Schritt) eingereiht");
        return true;
    }

    /** Queue the existing short- or long-press F2 sequence to endpoint 32. */
    public boolean stop32(boolean longPress) {
        if (!isControlUnitReadyForCommands()) {
            notifyError("Stopp an 32 nicht gesendet: 32-Sitzung nicht aktiv");
            return false;
        }
        cancelQueuedSpeedSteps(false);
        java.util.List<Integer> cancelledWake = controlSession.cancelQueuedWakeCommands();
        for (int telegramId : cancelledWake) driveCommandTracker.cancelQueuedWake(telegramId);
        if (!cancelledWake.isEmpty()) {
            clearPendingWakeSpeedStep();
            notifyDiagnostic("32: Wartendes Aufwecken wegen Stopp verworfen");
            notifyReadinessChanged();
        }
        SmoovPacketBuilder cuBuilder = SmoovPacketBuilder.forControlUnit();
        byte[] variantA = SmoovPacketBuilder.F2_PAYLOAD_VARIANT_A;
        byte[] variantB = SmoovPacketBuilder.F2_PAYLOAD_VARIANT_B;

        if (longPress) {
            if (!queueCommandForSession(cuBuilder.buildWriteRemoteStop32(variantA))
                    || !queueCommandForSession(cuBuilder.buildWriteRemoteStop32(variantA))) {
                return false;
            }
            notifyDiagnostic("Langer Stopp / Standby (F2 A,A) an 32 eingereiht");
        } else {
            int f2AckGapMs = SmoovControlUnitSession.CAPTURED_F2_ACK_GAP_MS;
            if (!queueCommandForSession(cuBuilder.buildWriteRemoteStop32(variantA), f2AckGapMs)
                    || !queueCommandForSession(cuBuilder.buildWriteRemoteStop32(variantA), f2AckGapMs)
                    || !queueCommandForSession(cuBuilder.buildWriteRemoteStop32(variantB), f2AckGapMs)) {
                return false;
            }
            notifyDiagnostic("Kurzer Stopp (F2 A,A,B) an 32 eingereiht; Fehlerstatus beobachten");
        }
        return true;
    }

    // ========== Read Commands (sent over Power Unit F6) ==========

    public boolean readBattery() {
        if (!isAesCommunicationReady()) {
            notifyError("Akkuabfrage erst nach bestätigter AES-Verbindung zum SMOOV verfügbar");
            return false;
        }
        if (batteryRefreshRequest.isPending()) {
            notifyError("Akkuaktualisierung läuft bereits");
            return false;
        }
        byte[] request = packetBuilder.buildReadSoc();
        batteryRefreshRequest.start(request[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF);
        if (!sendEncryptedDeviceCommand(request)) {
            failBatteryRefresh("Akkuaktualisierung konnte nicht eingereiht werden");
            return false;
        }
        mainHandler.postDelayed(batteryRefreshTimeout, DRIVE_RESPONSE_TIMEOUT_MS);
        return true;
    }

    private void failBatteryRefresh(String message) {
        if (!batteryRefreshRequest.isPending()) return;
        clearBatteryRefresh();
        notifyError(message);
        if (statusCallback != null) statusCallback.onSocReadFailed(message);
    }

    private void clearBatteryRefresh() {
        mainHandler.removeCallbacks(batteryRefreshTimeout);
        batteryRefreshRequest.reset();
    }

    public boolean readTailLight() {
        if (!isAesCommunicationReady() || ledRequestTid != -1) {
            notifyError("Lichtabfrage momentan nicht verfügbar");
            return false;
        }
        return queueLedRead();
    }

    public boolean setTailLight(boolean enabled) {
        return setLedBit(4, enabled);
    }

    public boolean setChargingLeds(boolean enabled) {
        return setLedBit(1, enabled);
    }

    private boolean setLedBit(int mask, boolean enabled) {
        if (!isAesCommunicationReady() || ledState < 0 || ledRequestTid != -1) {
            notifyError("LEDs können ohne aktuellen LED-Zustand nicht geändert werden");
            return false;
        }
        expectedLedState = enabled ? ledState | mask : ledState & ~mask;
        byte[] request = packetBuilder.buildPacket((byte) 3, (byte) 0x10,
                new byte[]{(byte) expectedLedState});
        ledRequestTid = request[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
        ledWritePending = true;
        ledWriteGuard = new SettingWriteGuard();
        ledWriteGuard.arm();
        notifyLedState();
        if (!sendEncryptedDeviceCommand(request, null, ledWriteGuard)) {
            failLedRequest("Lichtänderung konnte nicht eingereiht werden");
            return false;
        }
        mainHandler.postDelayed(ledTimeout, DRIVE_RESPONSE_TIMEOUT_MS);
        return true;
    }

    private boolean queueLedRead() {
        byte[] request = packetBuilder.buildPacket((byte) 3, (byte) 0x11, null);
        ledRequestTid = request[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
        ledWritePending = false;
        notifyLedState();
        if (!sendEncryptedDeviceCommand(request)) {
            failLedRequest("Lichtabfrage konnte nicht eingereiht werden");
            return false;
        }
        mainHandler.postDelayed(ledTimeout, DRIVE_RESPONSE_TIMEOUT_MS);
        return true;
    }

    private void notifyLedState() {
        if (statusCallback != null) statusCallback.onTailLightStateChanged(ledState, ledRequestTid != -1);
    }

    private void invalidateLedState() {
        if (ledWriteGuard != null) ledWriteGuard.cancel();
        ledWriteGuard = null;
        mainHandler.removeCallbacks(ledTimeout);
        ledRequestTid = -1;
        ledState = -1;
        expectedLedState = -1;
        ledWritePending = false;
        notifyLedState();
    }

    private void failLedRequest(String message) {
        invalidateLedState();
        notifyError(message);
    }

    public boolean readDeviceSetting(DeviceSetting setting) {
        return startDeviceSetting(setting, null, null, false);
    }

    public boolean writeDeviceSetting(DeviceSetting setting, Integer first, Integer second) {
        if (setting == null || (first == null && second == null)
                || (setting != DeviceSetting.INACTIVITY_TIMES &&
                    (second != null || first == null || first < 0 || first > 1))
                || (setting == DeviceSetting.INACTIVITY_TIMES &&
                    ((first != null && (first < 60 || first > 480 || first % 60 != 0))
                    || (second != null && second != 10 && second != 20 && second != 30
                        && second != 45 && second != 60)))) {
            notifyError("Ungültige Geräteeinstellung");
            return false;
        }
        if (!isControlUnitInStandby()) {
            notifyError("Geräteeinstellungen nur bei bestätigtem Standby ändern");
            return false;
        }
        return startDeviceSetting(setting, first, second, true);
    }

    private boolean startDeviceSetting(DeviceSetting setting, Integer first, Integer second, boolean write) {
        if (setting == null || !isAesCommunicationReady() || deviceSettingStage != DeviceSettingStage.IDLE) {
            notifyError("Geräteeinstellung momentan nicht verfügbar");
            return false;
        }
        deviceSetting = setting;
        deviceSettingFirst = first;
        deviceSettingSecond = second;
        if (write) deviceSettingWriteGuard = new SettingWriteGuard(false);
        return sendDeviceSettingRequest(write ? DeviceSettingStage.READ_BEFORE_WRITE : DeviceSettingStage.READ,
                setting.read, null);
    }

    private boolean sendDeviceSettingRequest(DeviceSettingStage stage, byte parameter, byte[] payload) {
        byte[] request = packetBuilder.buildPacket(deviceSetting.service, parameter, payload);
        deviceSettingStage = stage;
        deviceSettingTid = request[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
        if (stage == DeviceSettingStage.WRITE) deviceSettingWriteGuard.arm();
        if (!sendEncryptedDeviceCommand(request, null,
                stage == DeviceSettingStage.WRITE ? deviceSettingWriteGuard : null)) {
            failDeviceSetting("Geräteeinstellung konnte nicht eingereiht werden");
            return false;
        }
        mainHandler.removeCallbacks(deviceSettingTimeout);
        mainHandler.postDelayed(deviceSettingTimeout, DRIVE_RESPONSE_TIMEOUT_MS);
        return true;
    }

    private void clearDeviceSetting() {
        if (deviceSettingWriteGuard != null) deviceSettingWriteGuard.cancel();
        deviceSettingWriteGuard = null;
        mainHandler.removeCallbacks(deviceSettingTimeout);
        deviceSettingStage = DeviceSettingStage.IDLE;
        deviceSettingTid = -1;
        deviceSetting = null;
        deviceSettingFirst = null;
        deviceSettingSecond = null;
        deviceSettingExpected = null;
    }

    private void failDeviceSetting(String message) {
        if (deviceSettingStage == DeviceSettingStage.IDLE) return;
        DeviceSetting setting = deviceSetting;
        boolean writing = deviceSettingStage != DeviceSettingStage.READ;
        clearDeviceSetting();
        if (statusCallback != null) {
            if (writing) statusCallback.onDeviceSettingWriteFinished(setting, false, message);
            else statusCallback.onDeviceSettingError(setting, message);
        }
        notifyError(message);
    }

    private void handleDeviceSettingResponse(byte[] payload) {
        if (payload.length != deviceSetting.length ||
                (deviceSetting.length == 1 && (payload[0] & 0xff) > 1)) {
            failDeviceSetting("Ungültige Antwort zur Geräteeinstellung");
            return;
        }
        if (deviceSettingStage == DeviceSettingStage.READ_BEFORE_WRITE) {
            if (!isControlUnitInStandby()) {
                failDeviceSetting("Standby nicht mehr bestätigt; keine Änderung gesendet");
                return;
            }
            byte[] updated = payload.clone();
            if (deviceSetting == DeviceSetting.INACTIVITY_TIMES) {
                if (deviceSettingFirst != null) {
                    int seconds = deviceSettingFirst * 60;
                    updated[0] = (byte) (seconds >>> 8);
                    updated[1] = (byte) seconds;
                }
                if (deviceSettingSecond != null) {
                    int seconds = deviceSettingSecond * 60;
                    updated[2] = (byte) (seconds >>> 8);
                    updated[3] = (byte) seconds;
                }
            } else {
                updated[0] = deviceSettingFirst.byteValue();
            }
            deviceSettingExpected = updated.clone();
            sendDeviceSettingRequest(DeviceSettingStage.WRITE, deviceSetting.write, updated);
        } else if (deviceSettingStage == DeviceSettingStage.READ) {
            DeviceSetting setting = deviceSetting;
            byte[] value = payload.clone();
            clearDeviceSetting();
            if (statusCallback != null) statusCallback.onDeviceSettingRead(setting, value);
        } else if (deviceSettingStage == DeviceSettingStage.VERIFY) {
            DeviceSetting setting = deviceSetting;
            boolean verified = Arrays.equals(payload, deviceSettingExpected);
            clearDeviceSetting();
            if (statusCallback != null) statusCallback.onDeviceSettingWriteFinished(setting, verified,
                    verified ? "Geräteeinstellung bestätigt" : "Rücklesen stimmt nicht überein");
            if (verified && statusCallback != null) statusCallback.onDeviceSettingRead(setting, payload.clone());
        }
    }

    public boolean isSpeedMonitoring() {
        return speedMonitorActive;
    }

    public boolean startSpeedMonitoring() {
        if (!isAesCommunicationReady()) {
            notifyError("Geschwindigkeit erst nach bestätigter F6-AES-Verbindung abfragbar");
            return false;
        }
        if (speedMonitorActive) return true;
        speedMonitorActive = true;
        lastSystemDiagnostic = -1;
        if (statusCallback != null) {
            statusCallback.onSpeedMonitorStateChanged(true, "Abfrage läuft");
        }
        requestCurrentSpeed();
        return speedMonitorActive;
    }

    public void stopSpeedMonitoring() {
        stopSpeedMonitoringWithMessage("Abfrage beendet");
    }

    private void stopSpeedMonitoringWithMessage(String message) {
        if (!speedMonitorActive) return;
        speedMonitorActive = false;
        speedRequestTid = -1;
        mainHandler.removeCallbacks(speedPoll);
        mainHandler.removeCallbacks(speedTimeout);
        if (statusCallback != null) statusCallback.onSpeedMonitorStateChanged(false, message);
    }

    private void requestCurrentSpeed() {
        if (!speedMonitorActive) return;
        if (!isAesCommunicationReady()) {
            stopSpeedMonitoringWithMessage("F6-Verbindung nicht bereit");
            return;
        }
        byte[] request = packetBuilder.buildReadObservedCurrentSystemValues();
        speedRequestTid = request[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
        if (!sendEncryptedDeviceCommand(request)) {
            stopSpeedMonitoringWithMessage("Geschwindigkeitsabfrage konnte nicht eingereiht werden");
            return;
        }
        mainHandler.postDelayed(speedTimeout, DRIVE_RESPONSE_TIMEOUT_MS);
    }

    public boolean readDriveSettings() {
        if (!isAesCommunicationReady()) {
            notifyError("Fahrparameter erst nach bestätigter F6-AES-Verbindung abfragbar");
            return false;
        }
        if (driveSettingsReadStage != DriveSettingsReadStage.IDLE) {
            notifyError("Fahrparameter-Abfrage läuft bereits");
            return false;
        }
        if (statusCallback != null) statusCallback.onDriveSettingsReadStarted();
        return sendDriveSettingsRead(DriveSettingsReadStage.PROFILE, (byte) 0x61);
    }

    public boolean isDriveSettingsReadPending() {
        return driveSettingsReadStage != DriveSettingsReadStage.IDLE;
    }

    public boolean hasDriveProfileSnapshot(int profile) {
        return profile >= 2 && profile <= 5 && profileSnapshots[profile] != null;
    }

    public boolean switchDriveProfile(int profile) {
        if (!hasDriveProfileSnapshot(profile)) {
            notifyError("Profilwechsel nicht verfügbar: vollständiger Zielparametersatz ist nicht gespeichert");
            return false;
        }
        if (!isControlUnitInStandby() || !isAesCommunicationReady()
                || isDriveSettingsReadPending() || myWriteStage != MyWriteStage.IDLE) {
            notifyError("Profilwechsel nur bei bestätigtem Standby und freier Fahrparameter-Abfrage");
            return false;
        }
        myTargetProfile = profile;
        expectedMySettings = profileSnapshots[profile].clone();
        myWriteGuard = new SettingWriteGuard(true);
        myWriteStage = MyWriteStage.SWITCH_READ_BEFORE;
        if (!readDriveSettings()) {
            clearMyWrite();
            return false;
        }
        return true;
    }

    public boolean writeMyDriveSettings(Integer support, Integer step, Integer ramp) {
        return writeActiveDriveSettings(5, support, step, ramp);
    }

    public boolean writeActiveDriveSettings(int profile, Integer support, Integer step, Integer ramp) {
        return writeActiveDriveSettings(profile, support, step, ramp, null);
    }

    public boolean writeActiveDriveSettings(int profile, Integer support, Integer step, Integer ramp,
                                            Integer cutoffAngle) {
        return writeActiveDriveSettings(profile, support, step, ramp, cutoffAngle, null);
    }

    public boolean writeActiveDriveSettings(int profile, Integer support, Integer step, Integer ramp,
                                            Integer cutoffAngle, SmoovDriveSettings.PerformanceMode performanceMode) {
        if (profile < 2 || profile > 5 || (profile != 5 && support != null)) {
            notifyError("Unzulässiges Fahrprofil oder Unterstützungswert");
            return false;
        }
        if (support == null && step == null && ramp == null && cutoffAngle == null && performanceMode == null) {
            notifyError("Keine Fahrparameter-Änderung ausgewählt");
            return false;
        }
        if (!isControlUnitInStandby()) {
            notifyError("Fahrparameter nur bei bestätigtem Standby ändern");
            return false;
        }
        if (cutoffAngle != null && performanceMode == null) {
            notifyError("Für den Abschaltwinkel Soft oder Sport auswählen");
            return false;
        }
        try {
            SmoovDriveSettings.validateMyChanges(support, step, ramp, cutoffAngle);
        } catch (IllegalArgumentException e) {
            notifyError(e.getMessage());
            return false;
        }
        if (!isAesCommunicationReady() || isDriveSettingsReadPending() || myWriteStage != MyWriteStage.IDLE) {
            notifyError("Fahrparameter sind momentan nicht verfügbar");
            return false;
        }
        mySupport = support;
        myStep = step;
        myRamp = ramp;
        myCutoffAngle = cutoffAngle;
        myPerformanceMode = performanceMode;
        myTargetProfile = profile;
        myWriteGuard = new SettingWriteGuard(true);
        myWriteStage = MyWriteStage.READ_BEFORE;
        if (!readDriveSettings()) {
            clearMyWrite();
            return false;
        }
        return true;
    }

    private void clearMyWrite() {
        if (myWriteGuard != null) myWriteGuard.cancel();
        myWriteGuard = null;
        myWriteStage = MyWriteStage.IDLE;
        mySupport = null;
        myStep = null;
        myRamp = null;
        myCutoffAngle = null;
        myPerformanceMode = null;
        myTargetProfile = -1;
        expectedMySettings = null;
    }

    private void finishMyWrite(boolean success, String message) {
        boolean switching = myWriteStage == MyWriteStage.SWITCH_READ_BEFORE
                || myWriteStage == MyWriteStage.SWITCH_VERIFY_AFTER;
        if (!success) Arrays.fill(profileSnapshots, null);
        clearMyWrite();
        if (statusCallback != null) {
            if (switching) statusCallback.onProfileSwitchFinished(success, message);
            else statusCallback.onMySettingsWriteFinished(success, message);
        }
    }

    private boolean sendGuardedDriveSettingsWrite(DriveSettingsReadStage stage, byte parameter, byte[] payload) {
        byte[] request = packetBuilder.buildPacket(SmoovProtocol.SERVICE_ID_DRIVE_CTRL, parameter, payload);
        driveSettingsReadStage = stage;
        driveSettingsReadTid = request[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
        myWriteGuard.arm();
        if (!sendEncryptedDeviceCommand(request, null, myWriteGuard)) {
            failDriveSettingsRead("Profilwechsel konnte nicht eingereiht werden");
            return false;
        }
        mainHandler.removeCallbacks(driveSettingsReadTimeout);
        mainHandler.postDelayed(driveSettingsReadTimeout, DRIVE_RESPONSE_TIMEOUT_MS);
        return true;
    }

    private boolean sendDriveSettingsRead(DriveSettingsReadStage stage, byte parameter) {
        byte[] request = packetBuilder.buildPacket(SmoovProtocol.SERVICE_ID_DRIVE_CTRL, parameter, null);
        driveSettingsReadStage = stage;
        driveSettingsReadTid = request[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
        if (!sendEncryptedDeviceCommand(request)) {
            failDriveSettingsRead("Fahrparameter-Abfrage konnte nicht eingereiht werden");
            return false;
        }
        mainHandler.removeCallbacks(driveSettingsReadTimeout);
        mainHandler.postDelayed(driveSettingsReadTimeout, DRIVE_RESPONSE_TIMEOUT_MS);
        return true;
    }

    private void failDriveSettingsRead(String message) {
        if (driveSettingsReadStage == DriveSettingsReadStage.IDLE) return;
        if ((driveSettingsReadStage == DriveSettingsReadStage.WRITE_PROFILE
                || driveSettingsReadStage == DriveSettingsReadStage.CONFIRM_PROFILE
                || driveSettingsReadStage == DriveSettingsReadStage.WRITE_PROFILE_SETTINGS
                || myWriteStage == MyWriteStage.SWITCH_VERIFY_AFTER)
                && !message.contains("Gerätezustand prüfen")) {
            message += "; Profilwechsel möglicherweise teilweise ausgeführt, Gerätezustand prüfen";
        }
        mainHandler.removeCallbacks(driveSettingsReadTimeout);
        driveSettingsReadStage = DriveSettingsReadStage.IDLE;
        driveSettingsReadTid = -1;
        driveSettingsProfile = -1;
        pendingDriveSettings = null;
        if (myWriteStage != MyWriteStage.IDLE) finishMyWrite(false, message);
        if (statusCallback != null) statusCallback.onDriveSettingsReadFailed(message);
        notifyError(message);
    }

    private void handleDriveSettingsRead(byte parameter, byte[] payload) {
        if (driveSettingsReadStage == DriveSettingsReadStage.CONFIRM_PROFILE && parameter == 0x62) {
            if (payload.length != 1 || (payload[0] & 0xFF) != myTargetProfile || !isControlUnitInStandby()) {
                failDriveSettingsRead("Profilwechsel nicht bestätigt oder Standby verloren; Gerätezustand prüfen");
                return;
            }
            byte[] writePayload = new byte[expectedMySettings.length + 1];
            System.arraycopy(expectedMySettings, 0, writePayload, 1, expectedMySettings.length);
            sendGuardedDriveSettingsWrite(DriveSettingsReadStage.WRITE_PROFILE_SETTINGS, (byte) 0x50, writePayload);
        } else if (driveSettingsReadStage == DriveSettingsReadStage.PROFILE && parameter == 0x62) {
            if (payload.length != 1 || (payload[0] & 0xFF) > 5) {
                failDriveSettingsRead("Fahrprofil-Antwort ungültig");
                return;
            }
            driveSettingsProfile = payload[0] & 0xFF;
            sendDriveSettingsRead(DriveSettingsReadStage.PARAMETERS, (byte) 0x51);
        } else if (driveSettingsReadStage == DriveSettingsReadStage.PARAMETERS && parameter == 0x52) {
            if (payload.length != 11) {
                failDriveSettingsRead("Fahrparameter-Antwort ungültig");
                return;
            }
            pendingDriveSettings = new SmoovDriveSettings(payload);
            sendDriveSettingsRead(DriveSettingsReadStage.VERIFY_PROFILE, (byte) 0x61);
        } else if (driveSettingsReadStage == DriveSettingsReadStage.VERIFY_PROFILE && parameter == 0x62) {
            if (payload.length != 1 || (payload[0] & 0xFF) != driveSettingsProfile) {
                failDriveSettingsRead("Fahrprofil hat sich während der Abfrage geändert oder Antwort ist ungültig");
                return;
            }
            SmoovDriveSettings settings = pendingDriveSettings;
            int profile = driveSettingsProfile;
            mainHandler.removeCallbacks(driveSettingsReadTimeout);
            driveSettingsReadStage = DriveSettingsReadStage.IDLE;
            driveSettingsReadTid = -1;
            driveSettingsProfile = -1;
            pendingDriveSettings = null;
            if (myWriteStage == MyWriteStage.SWITCH_READ_BEFORE) {
                byte[] current = settings.toReadPayload();
                if (profile == myTargetProfile || !isControlUnitInStandby()
                        || current[1] != expectedMySettings[1] || current[2] != expectedMySettings[2]) {
                    finishMyWrite(false, "Profilwechsel nicht möglich: Profil, Standby oder Höchstgeschwindigkeit stimmt nicht; keine Änderung gesendet");
                    return;
                }
                sendGuardedDriveSettingsWrite(DriveSettingsReadStage.WRITE_PROFILE, (byte) 0x60,
                        new byte[]{(byte) myTargetProfile});
                return;
            }
            if (myWriteStage == MyWriteStage.READ_BEFORE) {
                if (profile != myTargetProfile || !isControlUnitInStandby()) {
                    finishMyWrite(false, "Fahrprofil hat sich geändert oder Standby ist nicht bestätigt; keine Änderung gesendet");
                    return;
                }
                byte[] writePayload;
                try {
                    writePayload = settings.toMyWritePayload(mySupport, myStep, myRamp,
                            myCutoffAngle, myPerformanceMode);
                } catch (IllegalArgumentException e) {
                    finishMyWrite(false, e.getMessage());
                    return;
                }
                expectedMySettings = Arrays.copyOfRange(writePayload, 1, writePayload.length);
                byte[] request = packetBuilder.buildPacket(SmoovProtocol.SERVICE_ID_DRIVE_CTRL,
                        (byte) 0x50, writePayload);
                driveSettingsReadStage = DriveSettingsReadStage.WRITE_MY;
                driveSettingsReadTid = request[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
                myWriteGuard.arm();
                if (!sendEncryptedDeviceCommand(request, null, myWriteGuard)) {
                    failDriveSettingsRead("Fahrparameter-Änderung konnte nicht eingereiht werden");
                    return;
                }
                mainHandler.postDelayed(driveSettingsReadTimeout, DRIVE_RESPONSE_TIMEOUT_MS);
                return;
            }
            if (myWriteStage == MyWriteStage.VERIFY_AFTER || myWriteStage == MyWriteStage.SWITCH_VERIFY_AFTER) {
                boolean verified = profile == myTargetProfile && Arrays.equals(expectedMySettings, settings.toReadPayload());
                finishMyWrite(verified, verified ? "Fahrparameter zurückgelesen"
                        : "Fahrparameter-Rücklesen stimmt nicht überein; Gerätezustand prüfen");
                if (!verified) return;
            }
            if (profile >= 2 && profile <= 5) {
                try {
                    settings.toMyWritePayload(null, null, null);
                    profileSnapshots[profile] = settings.toReadPayload();
                    if (puAddress != null) {
                        try {
                            keyStore.saveDriveProfile(puAddress, profile, profileSnapshots[profile]);
                        } catch (IllegalStateException e) {
                            notifyError("Fahrprofil konnte nicht verschlüsselt gespeichert werden");
                        }
                    }
                } catch (IllegalArgumentException e) {
                    profileSnapshots[profile] = null;
                    notifyDiagnostic("Fahrprofil nicht für Wechsel vorgemerkt: unzulässiger Parametersatz");
                }
            }
            if (statusCallback != null) statusCallback.onDriveSettingsRead(profile, settings);
        }
    }

    /** Read-only query of the drive's error status over F6 (same read the real remote polls). */
    public boolean readPowerUnitErrorStatus() {
        if (!isAesCommunicationReady()) {
            notifyError("Fehlerstatus erst nach bestätigter AES-Verbindung zu F6 abfragbar");
            return false;
        }
        notifyDiagnostic("Einmaliger lesender Fehlerstatus-Request an F6 (SID 0x7F, PID 0x11)");
        return sendEncryptedDeviceCommand(packetBuilder.buildReadGeneralErrorStatus());
    }

    private void clearPostDisconnectErrorRead() {
        if (postDisconnectErrorTimeout != null) {
            mainHandler.removeCallbacks(postDisconnectErrorTimeout);
            postDisconnectErrorTimeout = null;
        }
        if (postDisconnectErrorFollowUp != null) {
            mainHandler.removeCallbacks(postDisconnectErrorFollowUp);
            postDisconnectErrorFollowUp = null;
        }
        postDisconnectErrorTid = -1;
        postDisconnectErrorSample = 0;
        postDisconnectPowerGatt = null;
    }

    private void cancelPostDisconnectErrorRead(String reason) {
        if (postDisconnectErrorSample == 0) return;
        clearPostDisconnectErrorRead();
        notifyError("F6 Fehlerstatus-Nachbeobachtung abgebrochen: " + reason);
    }

    private void readErrorAfterControlDisconnect() {
        clearPostDisconnectErrorRead();
        postDisconnectStartedAt = SystemClock.elapsedRealtime();
        postDisconnectPowerGatt = puGatt;
        postDisconnectErrorSample = 1;
        sendPostDisconnectErrorRead();
    }

    private void sendPostDisconnectErrorRead() {
        postDisconnectErrorFollowUp = null;
        if (puGatt != postDisconnectPowerGatt) {
            cancelPostDisconnectErrorRead("F6-Verbindung hat sich geändert");
            return;
        }
        if (!isAesCommunicationReady()) {
            clearPostDisconnectErrorRead();
            notifyError("Fehlerstatus nach 32-Trennung nicht abgefragt: F6-AES-Verbindung nicht bereit");
            return;
        }
        byte[] request = packetBuilder.buildReadGeneralErrorStatus();
        postDisconnectErrorTid = request[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
        if (!sendEncryptedDeviceCommand(request)) {
            clearPostDisconnectErrorRead();
            notifyError("Fehlerstatus nach 32-Trennung konnte nicht eingereiht werden");
            return;
        }
        notifyDiagnostic("F6 Fehlerstatus nach bestätigter 32-Trennung: Abfrage "
                + postDisconnectErrorSample + "/" + POST_DISCONNECT_ERROR_SAMPLES
                + " eingereiht; Antwort ausstehend");
        postDisconnectErrorTimeout = () -> {
            clearPostDisconnectErrorRead();
            notifyError("F6 Fehlerstatus nach 32-Trennung: keine passende Antwort innerhalb des Zeitlimits; "
                    + "Nachbeobachtung beendet");
        };
        mainHandler.postDelayed(postDisconnectErrorTimeout, DRIVE_RESPONSE_TIMEOUT_MS);
    }

    private void completePostDisconnectErrorRead(int status) {
        mainHandler.removeCallbacks(postDisconnectErrorTimeout);
        postDisconnectErrorTimeout = null;
        postDisconnectErrorTid = -1;
        long elapsed = SystemClock.elapsedRealtime() - postDisconnectStartedAt;
        notifyDiagnostic("F6 Fehlerstatus nach 32-Trennung bestätigt: B" + status
                + " (Messung " + postDisconnectErrorSample + "/" + POST_DISCONNECT_ERROR_SAMPLES
                + ", " + elapsed + " ms nach Trennung; Momentaufnahme)");
        if (postDisconnectErrorSample >= POST_DISCONNECT_ERROR_SAMPLES) {
            clearPostDisconnectErrorRead();
            notifyDiagnostic("F6 Fehlerstatus-Nachbeobachtung abgeschlossen; späterer Zustand unbekannt");
            return;
        }
        postDisconnectErrorFollowUp = () -> {
            postDisconnectErrorSample++;
            sendPostDisconnectErrorRead();
        };
        mainHandler.postDelayed(postDisconnectErrorFollowUp, POST_DISCONNECT_ERROR_INTERVAL_MS);
    }

    private void sendAutomaticSocRead() {
        if (socRequest.isStarted()) return;
        byte[] request = packetBuilder.buildReadSoc();
        socRequest.start(request[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF);
        notifyDiagnostic("Automatischer einmaliger SOC-Read für diese F6-Verbindung");
        if (statusCallback != null) statusCallback.onSocReadStarted();
        boolean queued = sendEncryptedDeviceCommand(request);
        if (queued) {
            notifyWorkflowStatus("Akku wird automatisch abgefragt. Für den CU-QR wird eine gültige Antwort benötigt.");
            aesConfirmationTimeoutRunnable = () -> {
                aesConfirmationTimeoutRunnable = null;
                if (!puAesConfirmed && socRequest.isPending()) {
                    socRequest.complete();
                    reportSocReadFailure("Keine Akku-Antwort innerhalb von 10 Sekunden. Bitte Verbindung prüfen und neu verbinden.");
                }
            };
            pairingHandler.postDelayed(aesConfirmationTimeoutRunnable, 10000);
        } else {
            socRequest.complete();
            reportSocReadFailure("Akkuabfrage konnte nicht eingereiht werden. Bitte neu verbinden.");
        }
    }

    private void reportSocReadFailure(String message) {
        notifyError(message);
        notifyWorkflowStatus(message);
        if (statusCallback != null) statusCallback.onSocReadFailed(message);
    }

    public boolean readBmsState() {
        return sendCommandCu(packetBuilder.buildReadBmsState());
    }

    // ========== Pairing (two-phase) ==========

    private boolean startPairingProcess(boolean forControlUnit) {
        BluetoothGatt gatt = forControlUnit ? cuGatt : puGatt;
        BluetoothGattCharacteristic characteristic = forControlUnit ? cuWriteChar : puWriteChar;
        if (gatt == null || characteristic == null) {
            notifyError(forControlUnit
                    ? "Pairing nicht gestartet: Control Unit nicht verbunden"
                    : "Pairing nicht gestartet: Power Unit nicht verbunden");
            return false;
        }
        pairingInProgress.set(true);
        pairingState.set(PairingState.NOT_IN_PROGRESS);
        pairingPhase = forControlUnit ? PairingPhase.CONTROL_UNIT_PAIRING : PairingPhase.POWER_UNIT_PAIRING;

        notifyWorkflowStatus(forControlUnit
                ? "Control Unit: Pairing gestartet. Falls verlangt, Pairing-Taste am Gerät drücken."
                : "Power Unit: Pairing gestartet. Falls verlangt, Pairing-Taste am Gerät drücken.");
        boolean ok = sendRawSpp(forControlUnit, packetBuilder.buildStartPairingProcessPacket());
        if (ok) {
            notifyPairingStarted();
            startPairingTimeout();
            pairingHandler.postDelayed(() -> readPairingProcessState(forControlUnit), 500);
        } else {
            pairingInProgress.set(false);
            notifyError("Pairing start failed");
        }
        return ok;
    }

    private boolean readPairingProcessState(boolean forControlUnit) {
        return sendRawSpp(forControlUnit, packetBuilder.buildReadPairingProcessStatePacket());
    }

    private boolean writePowerUnitEncryptionKey(byte[] key) {
        if (key == null || key.length != 16) {
            notifyError("Invalid encryption key");
            return false;
        }
        Log.d(TAG, "Writing encryption key to Power Unit...");
        this.pendingEncryptionKey = key.clone();
        this.pendingKeyForControlUnit = false;
        return sendRawSppPu(packetBuilder.buildWriteControlUnitEncryptionKeyPacket(key));
    }

    public boolean writeCuEncryptionKey(byte[] key) {
        if (key == null || key.length != 16) {
            notifyError("Invalid encryption key");
            return false;
        }
        Log.d(TAG, "Writing encryption key to Control Unit...");
        this.pendingEncryptionKey = key.clone();
        this.pendingKeyForControlUnit = true;
        return sendRawSppCu(packetBuilder.buildWriteControlUnitEncryptionKeyPacket(key));
    }

    public void cancelPairing() {
        boolean wasPairing = pairingInProgress.get();
        stopPairingTimeout();
        pairingInProgress.set(false);
        pairingState.set(PairingState.NOT_IN_PROGRESS);
        pairingPhase = PairingPhase.NONE;
        if (wasPairing && statusCallback != null) {
            statusCallback.onPairingCompleted(false);
        }
        controlUnitKeyAccepted = false;
        controlUnitKeyPending = false;
        pendingControlUnitKey = null;
        pendingControlUnitKeyFromStore = false;
    }

    // ========== Internal BLE Handling (Power Unit GATT callback) ==========

    private final BluetoothGattCallback puGattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
            String stateStr = newState == BluetoothProfile.STATE_CONNECTED ? "CONNECTED" :
                             newState == BluetoothProfile.STATE_DISCONNECTED ? "DISCONNECTED" :
                             newState == BluetoothProfile.STATE_CONNECTING ? "CONNECTING" : "DISCONNECTING";
            SmoovLogger.log(SmoovLogger.Level.DEBUG, TAG, "PU GATT connection callback: status=" + status + ", newState=" + stateStr);
            notifyDiagnostic("PU GATT callback: status=" + status + ", newState=" + newState);
            mainHandler.post(() -> {
                if (gatt != puGatt) return;
                if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                    SmoovLogger.log(SmoovLogger.Level.INFO, TAG, "PU GATT connected, discovering services...");
                    puConnected = true;
                    setConnectionState(ConnectionState.CONNECTED);
                    requestMtuBeforeDiscovery(gatt, "Power Unit");
                } else if (status != BluetoothGatt.GATT_SUCCESS
                        || newState == BluetoothProfile.STATE_DISCONNECTED) {
                    SmoovLogger.log(SmoovLogger.Level.WARN, TAG, "PU GATT disconnected, status=" + status + ", state=" + stateStr);
                    if (switchingToControlEndpoint && status == BluetoothGatt.GATT_SUCCESS) {
                        notifyDiagnostic("F6 getrennt; starte 32-GATT-Diagnose");
                        connectControlEndpointDiagnostic();
                        return;
                    }
                    if (switchingToControlEndpoint) {
                        switchingToControlEndpoint = false;
                        if (switchTimeoutRunnable != null) {
                            mainHandler.removeCallbacks(switchTimeoutRunnable);
                            switchTimeoutRunnable = null;
                        }
                    }
                    boolean disconnectedBeforeGattReady = !puGattReady;
                    puConnected = false;
                    invalidateLedState();
                    failDeviceSetting("F6 getrennt");
                    stopSpeedMonitoringWithMessage("F6 getrennt");
                    failDriveSettingsRead("F6 getrennt, Fahrparameter-Abfrage abgebrochen");
                    cancelPostDisconnectErrorRead("F6 wurde getrennt");
                    puGattReady = false;
                    puPaired = false;
                    puAesActive = false;
                    puAesConfirmed = false;
                    driveCommandTracker.clear();
                    cuPaired = false;
                    controlUnitKeyPending = false;
                    controlUnitKeyAccepted = false;
                    pendingControlUnitKey = null;
                    pendingControlUnitKeyTelegramId = -1;
                    pendingControlUnitKeyFromStore = false;
                    lastReportedControlUnitPairingState = null;
                    clearControlProbe();
                    socRequest.reset();
                    clearBatteryRefresh();
                    stopKeepAlive();
                    if (aesConfirmationTimeoutRunnable != null) {
                        pairingHandler.removeCallbacks(aesConfirmationTimeoutRunnable);
                        aesConfirmationTimeoutRunnable = null;
                    }
                    if (controlUnitKeyTimeoutRunnable != null) {
                        pairingHandler.removeCallbacks(controlUnitKeyTimeoutRunnable);
                        controlUnitKeyTimeoutRunnable = null;
                    }
                    discardWritesForGatt(gatt);
                    gatt.close();
                    puGatt = null;
                    puWriteChar = null;
                    puNotifyChar = null;
                    if (pairingPhase == PairingPhase.POWER_UNIT_PAIRING) {
                        SmoovLogger.log(SmoovLogger.Level.ERROR, TAG, "Power Unit disconnected during pairing");
                        notifyError("Power Unit disconnected during pairing");
                    }
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        SmoovLogger.log(SmoovLogger.Level.ERROR, TAG, "Connection failed: Bluetooth status " + status);
                        notifyError("Verbindung zum Antrieb fehlgeschlagen: Bluetooth-Status " + status);
                    } else if (disconnectedBeforeGattReady) {
                        SmoovLogger.log(SmoovLogger.Level.ERROR, TAG, "Disconnected before GATT ready");
                        notifyError("Verbindung zum Antrieb vor abgeschlossener Bluetooth-Einrichtung getrennt");
                    }
                    notifyConnectionStateChanged();
                }
            });
        }

        @Override
        public void onMtuChanged(BluetoothGatt gatt, int mtu, int status) {
            Log.d(TAG, "PU MTU negotiation completed: " + mtu + " (status " + status + ")");
            notifyDiagnostic("PU MTU: " + mtu + ", GATT status=" + status);
            if (gatt == puGatt && puMtuPending) {
                puMtuPending = false;
                puMtu = status == BluetoothGatt.GATT_SUCCESS ? mtu : 23;
                if (puMtu < 40) notifyError("Power Unit hat kein ausreichendes BLE-MTU für SMOOV-Pakete ausgehandelt");
                discoverServicesAfterMtu(gatt, "Power Unit");
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt gatt, int status) {
            notifyDiagnostic("PU Service Discovery: GATT status=" + status);
            mainHandler.post(() -> {
                if (gatt != puGatt || switchingToControlEndpoint) return;
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    BluetoothGattService service = gatt.getService(SERVICE_UUID);
                    if (service != null) {
                        puWriteChar = service.getCharacteristic(WRITE_CHAR_UUID);
                        puNotifyChar = service.getCharacteristic(NOTIFY_CHAR_UUID);
                        notifyDiagnostic("PU GATT-Characteristics: write=" + (puWriteChar != null)
                                + ", notify=" + (puNotifyChar != null));
                        if (puWriteChar != null && puNotifyChar != null) {
                            if (!gatt.setCharacteristicNotification(puNotifyChar, true)) {
                                notifyError("Power-Unit-Benachrichtigungen konnten nicht abonniert werden");
                                return;
                            }
                            BluetoothGattDescriptor cccd = puNotifyChar.getDescriptor(CCCD_UUID);
                            if (cccd != null) {
                                cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                                pendingPairing = true;
                                if (!gatt.writeDescriptor(cccd)) {
                                    pendingPairing = false;
                                    notifyError("Power-Unit-Benachrichtigungen konnten nicht aktiviert werden");
                                }
                                Log.d(TAG, "PU: CCCD write pending");
                            } else {
                                notifyError("Power-Unit-Notification-Descriptor fehlt; Akkuabfrage nicht gesendet");
                            }
                        } else {
                            Log.e(TAG, "PU: Characteristics not found");
                            notifyError("PU characteristics not found");
                        }
                    } else {
                        Log.e(TAG, "PU: Service not found");
                        notifyError("PU service not found");
                    }
                } else {
                    Log.e(TAG, "PU service discovery failed: " + status);
                    notifyError("PU service discovery failed: " + status);
                }
            });
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, int status) {
            completeQueuedWrite(gatt, characteristic, status);
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic) {
            if (characteristic.getUuid().equals(NOTIFY_CHAR_UUID)) {
                byte[] data = characteristic.getValue();
                if (data != null && data.length > 0) {
                    byte[] notification = data.clone();
                    notifyDiagnostic("PU Notification empfangen: " + notification.length + " Bytes");
                    mainHandler.post(() -> {
                        if (gatt == puGatt && !switchingToControlEndpoint) handlePuNotification(notification);
                    });
                }
            }
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt gatt, BluetoothGattDescriptor descriptor, int status) {
            notifyDiagnostic("PU Notification-CCCD Write: status=" + status);
            mainHandler.post(() -> {
                if (gatt != puGatt || switchingToControlEndpoint) return;
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    Log.d(TAG, "PU notifications enabled");
                    if (pendingPairing && gatt == puGatt) {
                        pendingPairing = false;
                        puGattReady = true;
                        onPowerUnitGattReady();
                    } else if (pendingPairing && gatt == cuGatt) {
                        pendingPairing = false;
                        beginKeySetup(true);
                    }
                } else {
                    if (gatt == puGatt || gatt == cuGatt) {
                        pendingPairing = false;
                        notifyError("GATT-Benachrichtigungen konnten nicht aktiviert werden: " + status);
                    }
                }
            });
        }
    };

    private final BluetoothGattCallback cuDiagnosticCallback = new BluetoothGattCallback() {
        @Override
        public void onReadRemoteRssi(BluetoothGatt gatt, int rssi, int status) {
            completeControlSignal(gatt, rssi, status);
        }

        @Override
        public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
            String stateStr = newState == BluetoothProfile.STATE_CONNECTED ? "CONNECTED" :
                             newState == BluetoothProfile.STATE_DISCONNECTED ? "DISCONNECTED" :
                             newState == BluetoothProfile.STATE_CONNECTING ? "CONNECTING" : "DISCONNECTING";
            SmoovLogger.log(SmoovLogger.Level.DEBUG, TAG, "32 GATT connection callback: status=" + status + ", newState=" + stateStr);
            mainHandler.post(() -> {
                if (gatt != cuGatt) return;
                notifyDiagnostic("32 GATT callback: status=" + status + ", newState=" + newState);
                if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                    SmoovLogger.log(SmoovLogger.Level.INFO, TAG, "32 GATT connected, discovering services...");
                    cuConnected = true;
                    notifyDiagnostic("32 Bluetooth-Bond-Status=" + gatt.getDevice().getBondState()
                            + " (getrennt vom SMOOV-Pairing)");
                    notifyConnectionStateChanged();
                    notifyWorkflowStatus("32 BLE verbunden; GATT-Dienste werden untersucht. Kein Pairing-Abschluss nachgewiesen.");
                    if (!gatt.discoverServices()) {
                        SmoovLogger.log(SmoovLogger.Level.ERROR, TAG, "Failed to start 32 GATT service discovery");
                        notifyError("32: GATT-Service-Suche konnte nicht gestartet werden");
                    }
                } else if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                    SmoovLogger.log(SmoovLogger.Level.WARN, TAG, "32 GATT disconnected, status=" + status + ", state=" + stateStr);
                    boolean manualSessionEnd = manualControlDisconnectGatt == gatt;
                    if (manualSessionEnd) manualControlDisconnectGatt = null;
                    cuConnected = false;
                    cuGatt = null;
                    discardWritesForGatt(gatt);
                    gatt.close();
                    // Send INTENDED_DISCONNECT announcement over F6 (if still connected) BEFORE stopping session
                    sendAnnounceDisconnect();
                    stopControlSession("32 getrennt");
                    clearControlProbe();
                    controlUnitKeyAccepted = false;
                    cuPaired = false;
                    if (!controlUnitKeyPending) {
                        pendingControlUnitKey = null;
                        pairingPhase = PairingPhase.NONE;
                        pairingState.set(PairingState.NOT_IN_PROGRESS);
                    }
                    notifyConnectionStateChanged();
                    notifyReadinessChanged();
                    notifyWorkflowStatus(controlUnitKeyPending
                            ? "32 getrennt; CU-Key-Übertragung läuft noch."
                            : "32 getrennt; Pairing- und Authentifizierungsstatus unbekannt. Für eine neue Sitzung den CU-QR erneut scannen.");
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        SmoovLogger.log(SmoovLogger.Level.ERROR, TAG, "32 GATT connection failed: Status " + status);
                        notifyError("32 GATT-Verbindung fehlgeschlagen: Status " + status);
                    }
                    if (manualSessionEnd) {
                        if (status == BluetoothGatt.GATT_SUCCESS
                                && newState == BluetoothProfile.STATE_DISCONNECTED) {
                            readErrorAfterControlDisconnect();
                        } else {
                            SmoovLogger.log(SmoovLogger.Level.WARN, TAG, "Manual session end not cleanly confirmed");
                            notifyError("Fehlerstatus nach 32-Trennung nicht abgefragt: Trennung nicht bestätigt");
                        }
                    }
                }
            });
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt gatt, int status) {
            mainHandler.post(() -> {
                if (gatt != cuGatt) return;
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    automaticControlProbe = false;
                    notifyError("32 GATT-Service-Suche fehlgeschlagen: Status " + status);
                    return;
                }
                BluetoothGattService service = gatt.getService(SERVICE_UUID);
                cuWriteChar = service == null ? null : service.getCharacteristic(WRITE_CHAR_UUID);
                cuNotifyChar = service == null ? null : service.getCharacteristic(NOTIFY_CHAR_UUID);
                boolean write = cuWriteChar != null;
                boolean notify = cuNotifyChar != null;
                notifyDiagnostic("32 GATT-Service: vorhanden=" + (service != null)
                        + ", write=" + write + ", notify=" + notify);
                if (!write || !notify) {
                    automaticControlProbe = false;
                    notifyError("32: SMOOV-Service oder benötigte Characteristics fehlen");
                    return;
                }
                notifyDiagnostic(String.format("32 Eigenschaften: write=0x%02X notify=0x%02X CCCD=%s",
                        cuWriteChar.getProperties(), cuNotifyChar.getProperties(),
                        cuNotifyChar.getDescriptor(CCCD_UUID) != null));
                if (automaticControlProbe) {
                    automaticControlProbe = false;
                    startControlEndpointProbe();
                } else if (controlProbeStage == ControlProbeStage.IDLE) {
                    notifyWorkflowStatus("32 GATT bereit. Der erste Pairing-Test kann ausdrücklich gestartet werden; Pairing-Status unbekannt.");
                }
            });
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt gatt, BluetoothGattDescriptor descriptor, int status) {
            mainHandler.post(() -> {
                if (gatt != cuGatt || controlProbeStage != ControlProbeStage.CCCD
                        || !CCCD_UUID.equals(descriptor.getUuid())
                        || descriptor.getCharacteristic() != cuNotifyChar) return;
                notifyDiagnostic("32 Notification-CCCD Callback: GATT-Status=" + status);
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    failControlProbe("32: Notification-Aktivierung fehlgeschlagen: " + status);
                    return;
                }
                controlProbeStage = ControlProbeStage.MTU;
                startControlProbeTimeout("MTU-Callback");
                if (!gatt.requestMtu(92)) {
                    failControlProbe("32: MTU-Anfrage wurde nicht gestartet; kein Pairing-Paket gesendet");
                } else {
                    notifyDiagnostic("32 MTU-Anfrage 92 gestartet");
                }
            });
        }

        @Override
        public void onMtuChanged(BluetoothGatt gatt, int mtu, int status) {
            mainHandler.post(() -> {
                if (gatt != cuGatt || controlProbeStage != ControlProbeStage.MTU) return;
                cuMtu = status == BluetoothGatt.GATT_SUCCESS ? mtu : 23;
                notifyDiagnostic("32 MTU-Callback: MTU=" + mtu + ", GATT-Status=" + status);
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    failControlProbe("32: MTU-Aushandlung fehlgeschlagen; kein Pairing-Paket gesendet");
                    return;
                }
                sendControlEndpointProbe(gatt);
            });
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, int status) {
            completeQueuedWrite(gatt, characteristic, status);
            mainHandler.post(() -> {
                if (gatt != cuGatt || characteristic != cuWriteChar) return;
                if (controlSession != null) return;
                notifyDiagnostic("32 " + (controlProbeAckSent ? "ACK" : "Pairing-Test")
                        + " Write-Callback: GATT-Status=" + status
                        + " (kein Pairing-Statusnachweis)");
                if (controlProbeStage != ControlProbeStage.WRITE) return;
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    failControlProbe("32: Pairing-Test-GATT-Write fehlgeschlagen: " + status);
                } else if (controlProbeResponseReceived && pendingControlProbeAck != null) {
                    sendControlEndpointAck(pendingControlProbeAck);
                } else {
                    controlProbeStage = ControlProbeStage.WAIT_RESPONSE;
                    startControlProbeTimeout("Anwendungsantwort");
                    notifyWorkflowStatus("32 GATT-Write erfolgreich; warte auf Anwendungsantwort. Pairing unbekannt.");
                }
            });
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic) {
            byte[] data = characteristic.getValue();
            if (data == null) return;
            byte[] copy = data.clone();
            mainHandler.post(() -> {
                if (gatt != cuGatt || characteristic != cuNotifyChar) return;
                handleControlProbeNotification(copy);
            });
        }
    };

    // ========== Internal BLE Handling (Control Unit GATT callback) ==========

    private final BluetoothGattCallback cuGattCallback = new BluetoothGattCallback() {
        @Override
        public void onReadRemoteRssi(BluetoothGatt gatt, int rssi, int status) {
            completeControlSignal(gatt, rssi, status);
        }

        @Override
        public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
            mainHandler.post(() -> {
                if (gatt != cuGatt) return;
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    Log.d(TAG, "CU GATT connected, discovering services...");
                    cuConnected = true;
                    setConnectionState(ConnectionState.CONNECTED);
                    requestMtuBeforeDiscovery(gatt, "Control Unit");
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    Log.w(TAG, "CU GATT disconnected");
                    discardWritesForGatt(gatt);
                    cuConnected = false;
                    cuPaired = false;
                    cuAesActive = false;
                    cuGatt = null;
                    cuWriteChar = null;
                    cuNotifyChar = null;
                    cuEncryptor = null;
                    cuDecryptor = null;
                    if (pairingPhase == PairingPhase.CONTROL_UNIT_PAIRING) {
                        notifyError("Control Unit disconnected during pairing");
                    }
                    notifyConnectionStateChanged();
                }
            });
        }

        @Override
        public void onMtuChanged(BluetoothGatt gatt, int mtu, int status) {
            Log.d(TAG, "CU MTU negotiation completed: " + mtu + " (status " + status + ")");
            if (gatt == cuGatt && cuMtuPending) {
                cuMtuPending = false;
                cuMtu = status == BluetoothGatt.GATT_SUCCESS ? mtu : 23;
                if (cuMtu < 40) notifyError("Control Unit hat kein ausreichendes BLE-MTU für SMOOV-Pakete ausgehandelt");
                discoverServicesAfterMtu(gatt, "Control Unit");
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt gatt, int status) {
            mainHandler.post(() -> {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    BluetoothGattService service = gatt.getService(SERVICE_UUID);
                    if (service != null) {
                        cuWriteChar = service.getCharacteristic(WRITE_CHAR_UUID);
                        cuNotifyChar = service.getCharacteristic(NOTIFY_CHAR_UUID);
                        if (cuWriteChar != null && cuNotifyChar != null) {
                            if (!gatt.setCharacteristicNotification(cuNotifyChar, true)) {
                                notifyError("Control-Unit-Benachrichtigungen konnten nicht abonniert werden");
                                return;
                            }
                            BluetoothGattDescriptor cccd = cuNotifyChar.getDescriptor(CCCD_UUID);
                            if (cccd != null) {
                                cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                                pendingPairing = true;
                                if (!gatt.writeDescriptor(cccd)) {
                                    pendingPairing = false;
                                    notifyError("Control-Unit-Benachrichtigungen konnten nicht aktiviert werden");
                                }
                                Log.d(TAG, "CU: CCCD write pending");
                            } else {
                                beginKeySetup(true);
                            }
                        } else {
                            Log.e(TAG, "CU: Characteristics not found");
                            notifyError("CU characteristics not found");
                        }
                    } else {
                        Log.e(TAG, "CU: Service not found");
                        notifyError("CU service not found");
                    }
                } else {
                    Log.e(TAG, "CU service discovery failed: " + status);
                    notifyError("CU service discovery failed: " + status);
                }
            });
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, int status) {
            completeQueuedWrite(gatt, characteristic, status);
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic) {
            if (characteristic.getUuid().equals(NOTIFY_CHAR_UUID)) {
                byte[] data = characteristic.getValue();
                if (data != null && data.length > 0) {
                    byte[] notification = data.clone();
                    mainHandler.post(() -> handleCuNotification(notification));
                }
            }
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt gatt, BluetoothGattDescriptor descriptor, int status) {
            mainHandler.post(() -> {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    Log.d(TAG, "CU notifications enabled");
                    if (pendingPairing && gatt == puGatt) {
                        pendingPairing = false;
                        beginKeySetup(false);
                    } else if (pendingPairing && gatt == cuGatt) {
                        pendingPairing = false;
                        beginKeySetup(true);
                    }
                } else {
                    if (gatt == puGatt || gatt == cuGatt) {
                        pendingPairing = false;
                        notifyError("GATT-Benachrichtigungen konnten nicht aktiviert werden: " + status);
                    }
                }
            });
        }
    };

    // ========== Internal Methods ==========

    private void notifyConnectionStateChanged() {
        if (statusCallback != null) {
            ConnectionState state = getConnectionState();
            mainHandler.post(() -> {
                StatusCallback callback = statusCallback;
                if (callback != null) callback.onConnectionStateChanged(state);
            });
            notifyReadinessChanged();
        }
    }

    private void notifyError(String message) {
        notifyDiagnostic("FEHLER: " + message);
        if (statusCallback != null) {
            statusCallback.onError(message);
        }
        Log.e(TAG, message);
    }

    private void notifyDiagnostic(String message) {
        Log.i(TAG, "DIAG: " + message);
        if (statusCallback != null) {
            mainHandler.post(() -> {
                StatusCallback callback = statusCallback;
                if (callback != null) callback.onDiagnostic(message);
            });
        }
    }

    private String redactAddress(String address) {
        if (address == null || address.length() < 5) return "unbekannt";
        return "**:**:**:**:" + address.substring(address.length() - 5);
    }

    private void notifyPairingStarted() {
        if (statusCallback != null) {
            statusCallback.onPairingStarted();
        }
    }

    private void notifyWorkflowStatus(String message) {
        if (statusCallback != null) {
            mainHandler.post(() -> {
                StatusCallback callback = statusCallback;
                if (callback != null) callback.onWorkflowStatus(message);
            });
        }
    }

    private void notifyReadinessChanged() {
        if (statusCallback != null) {
            boolean ready = isReadyForCommands();
            mainHandler.post(() -> {
                StatusCallback callback = statusCallback;
                if (callback != null) callback.onReadinessChanged(ready);
            });
        }
    }

    private void setConnectionState(ConnectionState state) {
        notifyConnectionStateChanged();
    }

    private boolean isBluetoothEnabled() {
        return bluetoothAdapter != null && bluetoothAdapter.isEnabled();
    }

    private void requestMtuBeforeDiscovery(BluetoothGatt gatt, String unitName) {
        boolean accepted = gatt.requestMtu(512);
        notifyDiagnostic(unitName + ": MTU-Anfrage 512 " + (accepted ? "angenommen" : "abgelehnt"));
        if (accepted) {
            if (gatt == puGatt) {
                puMtuPending = true;
            } else if (gatt == cuGatt) {
                cuMtuPending = true;
            }
            return;
        }
        notifyError(unitName + ": MTU-Anfrage wurde nicht gestartet; verwende Standard-MTU");
        discoverServicesAfterMtu(gatt, unitName);
    }

    private void discoverServicesAfterMtu(BluetoothGatt gatt, String unitName) {
        if (!gatt.discoverServices()) {
            notifyError(unitName + ": GATT-Service-Suche konnte nicht gestartet werden");
        }
    }

    public ConnectionState getConnectionState() {
        return connectionStateFor(switchingToControlEndpoint, puConnected, cuConnected,
                puGatt != null || cuGatt != null);
    }

    static ConnectionState connectionStateFor(boolean switchingToControlEndpoint,
                                               boolean puConnected, boolean cuConnected,
                                               boolean gattPresent) {
        if (switchingToControlEndpoint) return ConnectionState.DISCONNECTING;
        if (puConnected || cuConnected) return ConnectionState.CONNECTED;
        if (gattPresent) return ConnectionState.CONNECTING;
        return ConnectionState.DISCONNECTED;
    }

    public boolean isConnected() {
        return cuConnected || puConnected;
    }

    private void sendKeepAlive() {
        // Send keep-alive packet to maintain connection
        // 32-endpoint: only send during active control unit session (identity announced, polling)
        if (cuConnected && cuWriteChar != null && controlSession != null
                && controlSession.getState() == SmoovControlUnitSession.State.RUNNING) {
            sendCommandCu(packetBuilder.buildReadAutoSpeedState());
        }
        // F6-endpoint: send SOC read to keep AES channel alive
        if (puConnected && puWriteChar != null && puAesActive) {
            sendEncryptedDeviceCommand(packetBuilder.buildReadSoc());
        }
    }

    private void startKeepAlive() {
        keepAliveRunning.set(true);
        keepAliveHandler.postDelayed(keepAliveRunnable, KEEP_ALIVE_INTERVAL_MS);
    }

    private void stopKeepAlive() {
        keepAliveRunning.set(false);
        keepAliveHandler.removeCallbacks(keepAliveRunnable);
    }

    private void startReconnect() {
        reconnectAttempts = 0;
        scheduleReconnect();
    }

    private void stopReconnect() {
        reconnectHandler.removeCallbacks(reconnectRunnable);
        reconnectAttempts = 0;
    }

    private void scheduleReconnect() {
        if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) {
            if (statusCallback != null) {
                statusCallback.onError("Max reconnect attempts reached");
            }
            return;
        }
        long delay = BASE_RECONNECT_DELAY_MS;
        if (BASE_RECONNECT_DELAY_MS * reconnectAttempts < MAX_RECONNECT_DELAY_MS) {
            delay = BASE_RECONNECT_DELAY_MS * reconnectAttempts;
        }
        reconnectHandler.postDelayed(reconnectRunnable, delay);
    }

    private void startPairingTimeout() {
        stopPairingTimeout();
        pairingTimeoutRunnable = new Runnable() {
            @Override
            public void run() {
                pairingInProgress.set(false);
                pairingState.set(PairingState.TIMEOUT);
                notifyWorkflowStatus("Pairing-Zeitüberschreitung. Prüfe den Pairing-Knopf und versuche es erneut.");
                if (statusCallback != null) {
                    statusCallback.onPairingCompleted(false);
                }
            }
        };
        pairingHandler.postDelayed(pairingTimeoutRunnable, PAIRING_TIMEOUT_MS);
    }

    private void stopPairingTimeout() {
        if (pairingTimeoutRunnable != null) {
            pairingHandler.removeCallbacks(pairingTimeoutRunnable);
            pairingTimeoutRunnable = null;
        }
    }

    private byte computeLightEncryptKey(String macAddress) {
        String normalized = normalizeMacAddress(macAddress);
        if (normalized == null) {
            throw new IllegalArgumentException("Invalid MAC address");
        }
        String[] parts = normalized.split(":");
        int last = Integer.parseInt(parts[5], 16);
        int previous = Integer.parseInt(parts[4], 16);
        return (byte) (last ^ previous);
    }

    private String normalizeMacAddress(String macAddress) {
        if (macAddress == null) return null;
        String normalized = macAddress.trim().toUpperCase();
        return BluetoothAdapter.checkBluetoothAddress(normalized) ? normalized : null;
    }

    private byte[] getPairingKey(String address) {
        try {
            byte[] storedKey = keyStore.loadKey(address);
            if (storedKey != null && storedKey.length == 16) {
                return storedKey;
            }
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to read stored key for " + redactAddress(address), e);
            notifyError("Gespeicherter Schlüssel konnte nicht gelesen werden");
            return null;
        }
        return powerUnitKey == null ? null : powerUnitKey.clone();
    }

    private void startDeviceCommunication() {
        if (puAesActive || socRequest.isStarted()) return;
        byte[] deviceKey = powerUnitKey;
        if (deviceKey == null || puGatt == null || puWriteChar == null || !puConnected) {
            notifyError("Geräte-Key oder aktive BLE-Verbindung fehlt");
            return;
        }

        puEncryptor = new SmoovEncryptor(deviceKey);
        puDecryptor = new SmoovDecryptor(deviceKey);
        puAesActive = true;
        puAesConfirmed = false;
        puPaired = false;
        cuPaired = false;
        controlUnitKeyAccepted = false;
        notifyReadinessChanged();
        notifyDiagnostic("AES-Key lokal eingerichtet; automatischer einmaliger SOC-Read folgt");
        sendAutomaticSocRead();
    }

    public boolean pairControlUnitQrCode(String qrCode) {
        if (!puConnected || !puAesActive) {
            notifyError("Zuerst den Antriebs-QR scannen und den BLE-AES-Kanal vorbereiten");
            return false;
        }
        if (controlUnitKeyPending || controlUnitKeyAccepted) {
            notifyError("Die vorherige Bedieneinheit-Key-Übertragung ist noch nicht bestätigt");
            return false;
        }
        byte[] controlUnitKey = SmoovKeyDerivation.qrToKey(qrCode);
        if (controlUnitKey == null) {
            notifyError("Der Bedieneinheit-QR-Code ist ungültig (erwartet werden 22 Zeichen)");
            return false;
        }
        if (isSamePowerUnitQrCode(qrCode)) {
            Arrays.fill(controlUnitKey, (byte) 0);
            notifyError("Der Bedieneinheit-QR-Code ist mit dem Antriebs-QR-Code identisch");
            return false;
        }

        notifyDiagnostic("CU-QR gültig; Key wird über PU-AES-Kanal übertragen (QR/Schlüssel verborgen)");
        return sendControlUnitKey(controlUnitKey, false);
    }

    /**
     * Legacy diagnostic/explicit recovery API for re-sending an already stored CU key.
     * Normal 32 probe timeouts must not call this method; it is separate from reconnect.
     */
    public boolean restoreStoredControlUnitKey() {
        if (!isAesCommunicationReady() || controlProbeKey == null || cuGatt != null
                || controlUnitKeyPending || controlUnitKeyAccepted) return false;
        return sendControlUnitKey(controlProbeKey, true);
    }

    private boolean sendControlUnitKey(byte[] controlUnitKey, boolean fromStore) {
        if (controlUnitKey == null || controlUnitKey.length != 16) {
            notifyError("Bedieneinheit-Key muss genau 16 Byte enthalten");
            return false;
        }
        pendingControlUnitKey = controlUnitKey.clone();
        controlUnitKeyPending = true;
        pendingControlUnitKeyFromStore = fromStore;
        pairingState.set(PairingState.NOT_IN_PROGRESS);
        lastReportedControlUnitPairingState = null;
        pairingPhase = PairingPhase.CONTROL_UNIT_PAIRING;
        notifyWorkflowStatus(fromStore
                ? "Stelle den gespeicherten Bedieneinheit-Key wieder her …"
                : "Übertrage den Bedieneinheit-Key verschlüsselt über die aktive BLE-Verbindung …");
        byte[] keyPacket = packetBuilder.buildWriteControlUnitEncryptionKeyPacket(controlUnitKey.clone());
        pendingControlUnitKeyTelegramId = keyPacket[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
        if (!sendEncryptedDeviceCommand(keyPacket)) {
            controlUnitKeyPending = false;
            pendingControlUnitKey = null;
            pendingControlUnitKeyTelegramId = -1;
            pendingControlUnitKeyFromStore = false;
            pairingPhase = PairingPhase.NONE;
            notifyError("Bedieneinheit-Key konnte nicht übertragen werden");
            return false;
        }

        if (controlUnitKeyTimeoutRunnable != null) {
            pairingHandler.removeCallbacks(controlUnitKeyTimeoutRunnable);
        }
        controlUnitKeyTimeoutRunnable = () -> {
            if (controlUnitKeyPending) {
                boolean wasStoredKey = pendingControlUnitKeyFromStore;
                controlUnitKeyPending = false;
                pendingControlUnitKey = null;
                pendingControlUnitKeyTelegramId = -1;
                pendingControlUnitKeyFromStore = false;
                pairingPhase = PairingPhase.NONE;
                notifyError("Keine Bestätigung für den Bedieneinheit-Key erhalten");
                if (wasStoredKey) {
                    notifyWorkflowStatus("Gespeicherter Key wurde nicht bestätigt. Bitte QR-Code der Bedieneinheit scannen.");
                    if (statusCallback != null) statusCallback.onStoredControlKeyRestored(false);
                } else {
                    notifyWorkflowStatus("Keine Key-Bestätigung erhalten. Bitte Bedieneinheit-QR erneut scannen.");
                }
            }
        };
        pairingHandler.postDelayed(controlUnitKeyTimeoutRunnable, 10000);
        return true;
    }

    private void beginKeySetup(boolean forControlUnit) {
        if (forControlUnit) {
            notifyError("Separater CU-GATT-Connect wird im offiziellen Pairing-Ablauf nicht verwendet");
        } else {
            startDeviceCommunication();
        }
    }

    private void onPowerUnitGattReady() {
        notifyDiagnostic("PU GATT bereit: Service, Write-Characteristic und Notifications initialisiert");
        if (powerUnitKey == null) {
            notifyWorkflowStatus("BLE verbunden. Jetzt den QR-Code der Antriebseinheit scannen.");
            return;
        }
        startDeviceCommunication();
    }

    // ========== Notification Handling ==========

    private void handlePuNotification(byte[] data) {
        Log.d(TAG, "PU notification received: bytes=" + data.length + ", AES active=" + puAesActive);
        byte[] sppData = null;

        // Try AES decryption first (if AES is active)
        if (puAesActive && puDecryptor != null) {
            sppData = puDecryptor.decryptPacket(data);
            notifyDiagnostic(sppData == null
                    ? "PU AES-Antwort konnte nicht validiert werden (CRC/Entschlüsselung)"
                    : "PU AES-Antwort entschlüsselt und CRC gültig");
        }

        // If AES failed or not active, try light decryption (pairing mode)
        if (sppData == null && !puAesActive) {
            byte[] frame = SmoovProtocol.verifyAndDestuff(data);
            if (frame != null) {
                byte[] decrypted = SmoovProtocol.lightDecrypt(frame, puLightEncryptKey);
                int sppLen = decrypted.length - SmoovProtocol.HEADER_SIZE - SmoovProtocol.CRC_SIZE;
                if (sppLen > 0) {
                    sppData = Arrays.copyOfRange(decrypted, SmoovProtocol.HEADER_SIZE,
                            SmoovProtocol.HEADER_SIZE + sppLen);
                }
            }
        }

        if (sppData != null) {
            dispatchNotification(sppData, false);
        } else {
            Log.w(TAG, "PU notification could not be decoded with the active protocol");
            notifyDiagnostic("PU Notification nicht entschlüsselbar/validierbar");
        }
    }

    private void handleCuNotification(byte[] data) {
        byte[] sppData = null;

        // Try AES decryption first (if AES is active)
        if (cuAesActive && cuDecryptor != null) {
            sppData = cuDecryptor.decryptPacket(data);
        }

        // If AES failed or not active, try light decryption (pairing mode)
        if (sppData == null && !cuAesActive) {
            byte[] frame = SmoovProtocol.verifyAndDestuff(data);
            if (frame != null) {
                byte[] decrypted = SmoovProtocol.lightDecrypt(frame, cuLightEncryptKey);
                int sppLen = decrypted.length - SmoovProtocol.HEADER_SIZE - SmoovProtocol.CRC_SIZE;
                if (sppLen > 0) {
                    sppData = Arrays.copyOfRange(decrypted, SmoovProtocol.HEADER_SIZE,
                            SmoovProtocol.HEADER_SIZE + sppLen);
                }
            }
        }

        if (sppData != null) {
            dispatchNotification(sppData, true);
        }
    }

    private void dispatchNotification(byte[] sppData, boolean isControlUnit) {
        dispatchNotification(sppData, isControlUnit, null);
    }

    private void dispatchNotification(byte[] sppData, boolean isControlUnit, Boolean explicitHasProtoId) {
        if (sppData == null || sppData.length < SmoovProtocol.SPP_HEADER_SIZE_NO_PROT) return;

        // Determine if protocol ID is present (AES active) or not (pairing mode)
        boolean hasProtoId;
        if (explicitHasProtoId != null) {
            hasProtoId = explicitHasProtoId;
        } else {
            hasProtoId = isControlUnit ? cuAesActive : puAesActive;
        }
        int expectedHeaderLen = hasProtoId
                ? SmoovProtocol.SPP_HEADER_SIZE_WITH_PROT
                : SmoovProtocol.SPP_HEADER_SIZE_NO_PROT;
        if (sppData.length < expectedHeaderLen) return;

        byte serviceId;
        byte paramId;
        byte[] payload;

        if (hasProtoId) {
            // Format: [ProtoID=1][Telegram][Source][Dest][Service][Param][Payload...]
            serviceId = sppData[4];
            paramId = sppData[5];
            payload = Arrays.copyOfRange(sppData, 6, sppData.length);
        } else {
            // Format: [Telegram][Source][Dest][Service][Param][Payload...]
            serviceId = sppData[3];
            paramId = sppData[4];
            payload = Arrays.copyOfRange(sppData, 5, sppData.length);
        }

        // Notify with raw SPP data
        if (statusCallback != null) {
            statusCallback.onNotification(sppData);
        }

        int telegramId = sppData[hasProtoId ? 1 : 0] & 0xFF;
        int sourceId = sppData[hasProtoId ? 2 : 1] & 0xFF;
        int destId = sppData[hasProtoId ? 3 : 2] & 0xFF;
        String packetInfo = "RX SPP: " + (isControlUnit ? "CU" : "PU")
                + " proto=" + (hasProtoId ? String.format("%02X", sppData[0] & 0xFF) : "none")
                + " TID=0x" + String.format("%02X", telegramId)
                + " SRC=0x" + String.format("%02X", sourceId)
                + " DST=0x" + String.format("%02X", destId)
                + " SID=0x" + String.format("%02X", serviceId & 0xFF)
                + " PID=0x" + String.format("%02X", paramId & 0xFF)
                + " Nutzdaten=" + payload.length + " B";
        Log.d(TAG, packetInfo);
        notifyDiagnostic(packetInfo);
        if (isControlUnit && hasProtoId
                && sppData[SmoovProtocol.POS_PROTOCOL_ID] == SmoovProtocol.PROTOCOL_ID_STANDARD
                && sourceId == (SmoovProtocol.DEST_ID_SMOOV & 0xFF)
                && destId == (SmoovProtocol.SRC_ID_ECS & 0xFF)
                && serviceId == SmoovProtocol.SERVICE_ID_DRIVE_CTRL
                && paramId == 0x12 && payload.length == 1) {
            notifyDiagnostic("32 Modusantwort: elapsedRealtime=" + SystemClock.elapsedRealtime()
                    + " ms, TID=0x" + String.format("%02X", telegramId)
                    + ", Modus=" + (payload[0] & 0xFF));
        }
        if (!isControlUnit && hasProtoId && deviceSetting != null
                && deviceSettingStage != DeviceSettingStage.WRITE
                && sppData[SmoovProtocol.POS_PROTOCOL_ID] == SmoovProtocol.PROTOCOL_ID_STANDARD
                && telegramId == deviceSettingTid
                && sourceId == (SmoovProtocol.SRC_ID_SMOOV & 0xFF)
                && destId == (SmoovProtocol.SRC_ID_SMARTPHONE & 0xFF)
                && serviceId == deviceSetting.service && paramId == deviceSetting.response) {
            handleDeviceSettingResponse(payload);
            return;
        }
        if (paramId == SmoovProtocol.PID_ACKNOWLEDGE && payload.length > 0) {
            byte acknowledgement = payload[0];
            if (!isControlUnit && hasProtoId && deviceSetting != null
                    && sppData[SmoovProtocol.POS_PROTOCOL_ID] == SmoovProtocol.PROTOCOL_ID_STANDARD
                    && telegramId == deviceSettingTid
                    && sourceId == (SmoovProtocol.SRC_ID_SMOOV & 0xFF)
                    && destId == (SmoovProtocol.SRC_ID_SMARTPHONE & 0xFF)
                    && serviceId == deviceSetting.service && payload.length == 1) {
                if (acknowledgement != SmoovProtocol.ACK) {
                    failDeviceSetting("Geräteeinstellung abgelehnt (NACK "
                            + String.format("0x%02X", acknowledgement & 0xFF) + ")");
                } else if (deviceSettingStage == DeviceSettingStage.WRITE) {
                    sendDeviceSettingRequest(DeviceSettingStage.VERIFY, deviceSetting.read, null);
                }
            }
            if (!isControlUnit && hasProtoId
                    && sppData[SmoovProtocol.POS_PROTOCOL_ID] == SmoovProtocol.PROTOCOL_ID_STANDARD
                    && telegramId == ledRequestTid
                    && sourceId == (SmoovProtocol.SRC_ID_SMOOV & 0xFF)
                    && destId == (SmoovProtocol.SRC_ID_SMARTPHONE & 0xFF)
                    && serviceId == 3 && payload.length == 1) {
                if (acknowledgement != SmoovProtocol.ACK) {
                    failLedRequest("Lichtbefehl abgelehnt");
                } else if (ledWritePending) {
                    mainHandler.removeCallbacks(ledTimeout);
                    if (ledWriteGuard != null) ledWriteGuard.cancel();
                    ledWriteGuard = null;
                    queueLedRead();
                }
            }
            if (!isControlUnit && hasProtoId
                    && sppData[SmoovProtocol.POS_PROTOCOL_ID] == SmoovProtocol.PROTOCOL_ID_STANDARD
                    && telegramId == driveSettingsReadTid
                    && sourceId == (SmoovProtocol.SRC_ID_SMOOV & 0xFF)
                    && destId == (SmoovProtocol.SRC_ID_SMARTPHONE & 0xFF)
                    && serviceId == SmoovProtocol.SERVICE_ID_DRIVE_CTRL
                    && payload.length == 1) {
                if (acknowledgement != SmoovProtocol.ACK) {
                    failDriveSettingsRead("Fahrparameter-Anfrage abgelehnt (NACK "
                            + String.format("0x%02X", acknowledgement & 0xFF) + ")");
                } else if (driveSettingsReadStage == DriveSettingsReadStage.WRITE_PROFILE) {
                    sendDriveSettingsRead(DriveSettingsReadStage.CONFIRM_PROFILE, (byte) 0x61);
                } else if (driveSettingsReadStage == DriveSettingsReadStage.WRITE_PROFILE_SETTINGS) {
                    mainHandler.removeCallbacks(driveSettingsReadTimeout);
                    driveSettingsReadStage = DriveSettingsReadStage.IDLE;
                    driveSettingsReadTid = -1;
                    myWriteStage = MyWriteStage.SWITCH_VERIFY_AFTER;
                    if (!readDriveSettings() && myWriteStage != MyWriteStage.IDLE) {
                        finishMyWrite(false, "Profil-Rücklesen konnte nicht gestartet werden; Gerätezustand prüfen");
                    }
                } else if (driveSettingsReadStage == DriveSettingsReadStage.WRITE_MY) {
                    mainHandler.removeCallbacks(driveSettingsReadTimeout);
                    driveSettingsReadStage = DriveSettingsReadStage.IDLE;
                    driveSettingsReadTid = -1;
                    myWriteStage = MyWriteStage.VERIFY_AFTER;
                    if (!readDriveSettings() && myWriteStage != MyWriteStage.IDLE) {
                        finishMyWrite(false, "Fahrparameter-Rücklesen konnte nicht gestartet werden");
                    }
                }
            }
            if (!isControlUnit && hasProtoId && speedMonitorActive
                    && sppData[SmoovProtocol.POS_PROTOCOL_ID] == SmoovProtocol.PROTOCOL_ID_STANDARD
                    && telegramId == speedRequestTid
                    && sourceId == (SmoovProtocol.SRC_ID_SMOOV & 0xFF)
                    && destId == (SmoovProtocol.SRC_ID_SMARTPHONE & 0xFF)
                    && serviceId == SmoovProtocol.SERVICE_ID_DRIVE_CTRL
                    && payload.length == 1 && acknowledgement != SmoovProtocol.ACK) {
                stopSpeedMonitoringWithMessage("Geschwindigkeitsabfrage abgelehnt (NACK "
                        + String.format("0x%02X", acknowledgement & 0xFF) + ")");
            }
            if (!isControlUnit && hasProtoId
                    && sppData[SmoovProtocol.POS_PROTOCOL_ID] == SmoovProtocol.PROTOCOL_ID_STANDARD
                    && telegramId == postDisconnectErrorTid
                    && sourceId == (SmoovProtocol.SRC_ID_SMOOV & 0xFF)
                    && destId == (SmoovProtocol.SRC_ID_SMARTPHONE & 0xFF)
                    && serviceId == SmoovProtocol.SERVICE_ID_ERROR
                    && payload.length == 1
                    && acknowledgement != SmoovProtocol.ACK) {
                clearPostDisconnectErrorRead();
                notifyError("F6 Fehlerstatus nach 32-Trennung abgelehnt: NACK "
                        + String.format("0x%02X", acknowledgement & 0xFF));
            }

            // PU-endpoint (F6): response from SMOOV (SRC=0x01) to Smartphone (DST=0x05)
            if (!isControlUnit && hasProtoId
                    && sppData[SmoovProtocol.POS_PROTOCOL_ID] == SmoovProtocol.PROTOCOL_ID_STANDARD) {
                SmoovDriveCommandTracker.Request request = driveCommandTracker.complete(
                        sourceId, destId, telegramId, serviceId & 0xFF,
                        paramId & 0xFF, payload.length);
                if (request != null) {
                    String command = String.format("SID 0x%02X PID 0x%02X TID 0x%02X",
                            request.serviceId, request.paramId, request.telegramId);
                    if (acknowledgement == SmoovProtocol.ACK) {
                        notifyDiagnostic("Befehl " + command
                                + ": Anwendungs-ACK erhalten; tatsächliche Wirkung nicht bestätigt");
                    } else {
                        notifyError("Befehl " + command + " abgelehnt: NACK "
                                + String.format("0x%02X", acknowledgement & 0xFF));
                    }
                }
            }

            // 32-endpoint (Control Unit): response from SMOOV (SRC=0x01) to Remote (DST=0x04)
            // Request was sent with SRC=0x04, DST=0x00; response has SRC=0x01, DST=0x04
            if (isControlUnit && hasProtoId
                    && sppData[SmoovProtocol.POS_PROTOCOL_ID] == SmoovProtocol.PROTOCOL_ID_STANDARD
                    && sourceId == (SmoovProtocol.SRC_ID_SMOOV & 0xFF)
                    && destId == (SmoovProtocol.SRC_ID_ECS & 0xFF)) {
                // Use 32-path tracker correlation (ignores source/dest, only checks telegramId, serviceId, paramId, payload)
                SmoovDriveCommandTracker.Request request = driveCommandTracker.completeControlUnit(
                        telegramId, serviceId & 0xFF,
                        paramId & 0xFF, payload.length);
                if (request != null) {
                    String command = String.format("SID 0x%02X PID 0x%02X TID 0x%02X",
                            request.serviceId, request.paramId, request.telegramId);
                    String responseTime = request.serviceId == (SmoovProtocol.SERVICE_ID_DRIVE_CTRL & 0xFF)
                            && request.paramId == 0xF2
                            ? "; elapsedRealtime=" + SystemClock.elapsedRealtime() + " ms"
                            : "";
                    if (acknowledgement == SmoovProtocol.ACK) {
                        notifyDiagnostic("32-Befehl " + command
                                + ": ACK erhalten" + responseTime
                                + "; tatsächliche Wirkung nicht bestätigt");
                    } else {
                        notifyError("32-Befehl " + command + " abgelehnt: NACK "
                                + String.format("0x%02X", acknowledgement & 0xFF) + responseTime);
                    }
                }
            }

            notifyDiagnostic(acknowledgement == SmoovProtocol.ACK
                    ? "Generische Antwort: ACK (0x00), TID=0x" + String.format("%02X", telegramId)
                    : "Generische Antwort: NACK (0x"
                            + String.format("%02X", acknowledgement & 0xFF)
                            + "), TID=0x" + String.format("%02X", telegramId));
            if (!isControlUnit && acknowledgement != SmoovProtocol.ACK) {
                if (serviceId == SmoovProtocol.SERVICE_ID_BAT_MGMT
                        && batteryRefreshRequest.matchesResponse(telegramId, sourceId, destId)) {
                    failBatteryRefresh("Akkuaktualisierung abgelehnt");
                }
                String lastRequest = lastPuRequestSummary;
                int lastRequestTelegramId = lastPuRequestTelegramId;
                String correlation = lastRequest == null
                        ? "kein letzter PU-Request gespeichert"
                        : "letzter TX: " + lastRequest
                                + ", TID "
                                + (lastRequestTelegramId == telegramId ? "stimmt überein" : "weicht ab");
                notifyDiagnostic("NACK-Bezug: " + correlation);
                Log.w(TAG, "NACK correlation: " + correlation);
                if (!puAesConfirmed && lastRequestTelegramId == telegramId) {
                    if (serviceId == SmoovProtocol.SERVICE_ID_BAT_MGMT
                            && socRequest.matchesResponse(telegramId, sourceId, destId)) {
                        socRequest.complete();
                        if (aesConfirmationTimeoutRunnable != null) {
                            pairingHandler.removeCallbacks(aesConfirmationTimeoutRunnable);
                            aesConfirmationTimeoutRunnable = null;
                        }
                        reportSocReadFailure("Akkuabfrage abgelehnt (NACK "
                                + String.format("0x%02X", acknowledgement & 0xFF)
                                + "). Bitte Verbindung prüfen und neu verbinden.");
                    }
                }
            }
            Log.i(TAG, acknowledgement == SmoovProtocol.ACK
                    ? "Generic SPP acknowledgement: ACK"
                    : "Generic SPP acknowledgement: NACK 0x"
                            + String.format("%02X", acknowledgement & 0xFF));
        }
        if (!isControlUnit && controlUnitKeyPending
                && serviceId == SmoovProtocol.SERVICE_ID_PAIRING
                && paramId == SmoovProtocol.PID_ACKNOWLEDGE) {
            if (telegramId == pendingControlUnitKeyTelegramId) {
                Log.d(TAG, "Generic acknowledgement correlated to control-unit key: TID=0x"
                        + String.format("%02X", telegramId));
                notifyDiagnostic("CU-Key-Antwort korreliert: TID=0x"
                        + String.format("%02X", telegramId) + ", SID=0x"
                        + String.format("%02X", serviceId & 0xFF));
                handleControlUnitKeyResponse(payload);
            } else {
                notifyDiagnostic("Generische Antwort ignoriert: TID 0x"
                        + String.format("%02X", telegramId)
                        + " passt nicht zum offenen CU-Key-Write TID 0x"
                        + String.format("%02X", pendingControlUnitKeyTelegramId));
            }
        } else if (!isControlUnit
                && serviceId == SmoovProtocol.SERVICE_ID_DRIVE_CTRL
                && paramId == SmoovProtocol.PID_PAIRING_PROCESS_STATUS) {
            handleControlUnitPairingStatus(payload);
        } else if (serviceId == SmoovProtocol.SERVICE_ID_PAIRING
                && paramId == SmoovProtocol.PID_PAIRING_PROCESS) {
            if (controlUnitKeyPending && telegramId == pendingControlUnitKeyTelegramId) {
                handleControlUnitKeyResponse(payload);
            } else {
                notifyDiagnostic("CU-Key-Antwort ignoriert: keine passende offene Telegrammkennung");
            }
        } else if (!isControlUnit && hasProtoId
                && sppData[SmoovProtocol.POS_PROTOCOL_ID] == SmoovProtocol.PROTOCOL_ID_STANDARD
                && sourceId == (SmoovProtocol.SRC_ID_SMOOV & 0xFF)
                && destId == (SmoovProtocol.SRC_ID_SMARTPHONE & 0xFF)
                && serviceId == SmoovProtocol.SERVICE_ID_ERROR
                && paramId == SmoovProtocol.PID_ERROR_CODE && payload.length == 1) {
            int status = payload[0] & 0xFF;
            notifyDiagnostic("F6 Fehlerstatus: B" + status + (status == 0 ? " (kein Fehler)" : ""));
            notifyWorkflowStatus("Fehlerstatus des Antriebs (F6): B" + status);
            if (telegramId == postDisconnectErrorTid) {
                completePostDisconnectErrorRead(status);
            }
        } else if (!isControlUnit && hasProtoId
                && sppData[SmoovProtocol.POS_PROTOCOL_ID] == SmoovProtocol.PROTOCOL_ID_STANDARD
                && telegramId == driveSettingsReadTid
                && sourceId == (SmoovProtocol.SRC_ID_SMOOV & 0xFF)
                && destId == (SmoovProtocol.SRC_ID_SMARTPHONE & 0xFF)
                && serviceId == SmoovProtocol.SERVICE_ID_DRIVE_CTRL
                && (paramId == 0x62 || paramId == 0x52)) {
            handleDriveSettingsRead(paramId, payload);
        } else if (!isControlUnit && hasProtoId
                && sppData[SmoovProtocol.POS_PROTOCOL_ID] == SmoovProtocol.PROTOCOL_ID_STANDARD
                && telegramId == ledRequestTid
                && !ledWritePending && sourceId == (SmoovProtocol.SRC_ID_SMOOV & 0xFF)
                && destId == (SmoovProtocol.SRC_ID_SMARTPHONE & 0xFF)
                && serviceId == 3 && paramId == 0x12) {
            if (payload.length != 1 || (payload[0] & 0xFF) > 7
                    || (expectedLedState >= 0 && (payload[0] & 0xFF) != expectedLedState)) {
                failLedRequest("Lichtzustand ungültig oder Änderung nicht bestätigt");
            } else {
                mainHandler.removeCallbacks(ledTimeout);
                ledState = payload[0] & 0xFF;
                ledRequestTid = -1;
                expectedLedState = -1;
                notifyLedState();
            }
        } else if (!isControlUnit && hasProtoId && speedMonitorActive
                && sppData[SmoovProtocol.POS_PROTOCOL_ID] == SmoovProtocol.PROTOCOL_ID_STANDARD
                && telegramId == speedRequestTid
                && sourceId == (SmoovProtocol.SRC_ID_SMOOV & 0xFF)
                && destId == (SmoovProtocol.SRC_ID_SMARTPHONE & 0xFF)
                && serviceId == SmoovProtocol.SERVICE_ID_DRIVE_CTRL
                && paramId == SmoovProtocol.PID_CURRENT_SYSTEM_VALUES) {
            if (payload.length != 11) {
                stopSpeedMonitoringWithMessage("Ungültige Antwort auf die Geschwindigkeitsabfrage");
            } else {
                mainHandler.removeCallbacks(speedTimeout);
                speedRequestTid = -1;
                int speed = (short) (((payload[1] & 0xFF) << 8) | (payload[2] & 0xFF));
                if (statusCallback != null) statusCallback.onSpeedUpdate(speed);
                int error = payload[9] & 0xFF;
                int connection = payload[10] & 0xFF;
                int diagnostic = (error << 8) | connection;
                if (diagnostic != lastSystemDiagnostic) {
                    lastSystemDiagnostic = diagnostic;
                    String errorDescription = error == 0 ? "0 (kein Fehler laut Original-App)"
                            : error == 72 ? "72 (Kommunikation zur Bedieneinheit verloren laut Original-App)"
                            : Integer.toString(error);
                    String connectionDescription = connection == 0 ? "nicht verbunden"
                            : connection == 1 ? "verbunden" : "unbekannt (" + connection + ")";
                    notifyDiagnostic("F6 Systemwerte (Momentaufnahme): Fehlernummer "
                            + errorDescription + ", Bedieneinheit " + connectionDescription);
                }
                mainHandler.postDelayed(speedPoll, SPEED_POLL_INTERVAL_MS);
            }
        } else if (serviceId == SmoovProtocol.SERVICE_ID_SYSTEM) {
            handleSystemResponse(paramId, payload);
        } else if (serviceId == SmoovProtocol.SERVICE_ID_DRIVE_CTRL) {
            handleDriveControlResponse(isControlUnit, paramId, payload);
        } else if (serviceId == SmoovProtocol.SERVICE_ID_BAT_MGMT) {
            handleBatteryResponse(isControlUnit, telegramId, sourceId, destId, paramId, payload);
        } else if (serviceId == SmoovProtocol.SERVICE_ID_VERSION) {
            handleVersionResponse(paramId, payload);
        }
    }

    private void handleControlUnitKeyResponse(byte[] payload) {
        if (!controlUnitKeyPending) {
            Log.d(TAG, "Ignoring unsolicited control-unit key response");
            return;
        }
        if (controlUnitKeyTimeoutRunnable != null) {
            pairingHandler.removeCallbacks(controlUnitKeyTimeoutRunnable);
            controlUnitKeyTimeoutRunnable = null;
        }
        controlUnitKeyPending = false;
        pendingControlUnitKeyTelegramId = -1;
        boolean wasStoredKey = pendingControlUnitKeyFromStore;
        pendingControlUnitKeyFromStore = false;
        if (payload.length < 1) {
            notifyError("Leere Antwort auf den Bedieneinheit-Key");
            notifyWorkflowStatus("Keine gültige Key-Bestätigung. QR-Code der Bedieneinheit erneut scannen.");
            pendingControlUnitKey = null;
            if (wasStoredKey && statusCallback != null) statusCallback.onStoredControlKeyRestored(false);
            return;
        }
        if (payload[0] != SmoovProtocol.ACK) {
            notifyError("SMOOV hat den Bedieneinheit-Key abgelehnt (NACK 0x"
                    + String.format("%02X", payload[0] & 0xFF) + ")");
            notifyWorkflowStatus(wasStoredKey
                    ? "Gespeicherter Key wurde abgelehnt. Bitte QR-Code der Bedieneinheit erneut scannen."
                    : "Key abgelehnt. QR-Code prüfen und erneut scannen.");
            pendingControlUnitKey = null;
            if (wasStoredKey && statusCallback != null) statusCallback.onStoredControlKeyRestored(false);
            return;
        }
        if (pendingControlUnitKey == null || puAddress == null) {
            notifyError("Bedieneinheit-Key bestätigt, aber Schlüssel oder Geräteadresse fehlt");
            return;
        }

        controlUnitKeyAccepted = true;
        cuPaired = true; // CU-Key ACK confirms drive accepts key and switches to pairing mode on 32
        controlProbeKey = pendingControlUnitKey.clone();
        boolean keySaved = false;
        try {
            keyStore.saveKey("CU:" + puAddress, pendingControlUnitKey);
            keySaved = true;
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to persist control-unit key", e);
            notifyError("CU-Key angenommen, aber nicht sicher gespeichert; erneuter QR-Scan kann nötig sein");
        }
        notifyDiagnostic(keySaved
                ? "CU-Key nach bestätigtem Write verschlüsselt gespeichert; Inhalt verborgen"
                : "CU-Key nach bestätigtem Write nur im Sitzungsspeicher gehalten; Inhalt verborgen");
        pairingPhase = PairingPhase.CONTROL_UNIT_PAIRING;
        notifyWorkflowStatus(keySaved
                ? "CU-Key-Write bestätigt und verschlüsselt gespeichert. Pairing-Abschluss unbekannt; die 32-Sitzung kann gestartet werden."
                : "CU-Key-Write bestätigt, aber Speicherung fehlgeschlagen. Pairing-Abschluss unbekannt; die 32-Sitzung kann gestartet werden.");
        notifyDiagnostic("CU-Key-Write bestätigt; Pairing-Abschluss unbekannt, kein separater Pairing-Start gesendet");
        if (wasStoredKey && statusCallback != null) statusCallback.onStoredControlKeyRestored(true);
        notifyReadinessChanged(); // Update UI: 32 drive commands now available
    }

    private void handleControlUnitPairingStatus(byte[] payload) {
        if (!controlUnitKeyAccepted) return;
        if (payload.length < 1) {
            notifyDiagnostic("CU-Pairingstatus ignoriert: Statusbyte fehlt");
            return;
        }
        int state = payload[0] & 0xFF;
        PairingState reportedState = null;
        for (PairingState candidate : PairingState.values()) {
            if ((candidate.value & 0xFF) == state) {
                reportedState = candidate;
                break;
            }
        }
        if (reportedState == null) {
            notifyDiagnostic("Unbekannter CU-Pairingstatus: " + state);
            return;
        }
        if (reportedState != lastReportedControlUnitPairingState) {
            notifyDiagnostic("CU-Pairingstatus-Übergang: "
                    + (lastReportedControlUnitPairingState == null
                            ? "kein vorheriger Gerätestatus"
                            : lastReportedControlUnitPairingState.name())
                    + " -> " + reportedState.name());
            lastReportedControlUnitPairingState = reportedState;
        }
        pairingState.set(reportedState);
        if (state == SmoovProtocol.PAIRING_CONFIRMED) {
            if (pendingControlUnitKey == null || puAddress == null) {
                notifyError("Pairing bestätigt, aber Schlüssel oder Geräteadresse fehlt");
                return;
            }
            boolean keySaved = false;
            try {
                keyStore.saveKey("CU:" + puAddress, pendingControlUnitKey);
                keySaved = true;
            } catch (RuntimeException e) {
                Log.e(TAG, "Failed to persist control-unit key", e);
                notifyError("Pairing bestätigt, aber Schlüssel konnte nicht sicher gespeichert werden");
            }
            pendingControlUnitKey = null;
            controlUnitKeyAccepted = false;
            pendingControlUnitKeyTelegramId = -1;
            cuPaired = true;
            pairingState.set(PairingState.CONFIRMED);
            pairingPhase = PairingPhase.COMPLETE;
            notifyWorkflowStatus(keySaved
                    ? "Bedieneinheit-Pairing bestätigt und Schlüssel sicher gespeichert. Fahrsteuerung bleibt in diesem Build gesperrt."
                    : "Bedieneinheit-Pairing bestätigt. Fahrsteuerung bleibt in diesem Build gesperrt.");
            notifyDiagnostic("CU-Pairing durch Status CONFIRMED abgeschlossen");
            if (statusCallback != null) {
                statusCallback.onPairingCompleted(true);
            }
            notifyConnectionStateChanged();
            notifyReadinessChanged();
            return;
        }
        if (state == SmoovProtocol.PAIRING_TIMEOUT) {
            failControlUnitPairing("Der Antrieb meldet eine Pairing-Zeitüberschreitung. Bitte Ablauf erneut starten.");
            return;
        }
        if (state == SmoovProtocol.PAIRING_NOT_IN_PROGRESS) {
            notifyWorkflowStatus("Der Antrieb meldet noch keinen Pairing-Start. Warte auf den automatischen Start nach dem CU-Key-Transfer; das Handy bleibt an der Power Unit.");
        } else if (state == SmoovProtocol.PAIRING_IN_PROGRESS) {
            notifyWorkflowStatus("Pairing läuft laut Antriebsstatus. Der Wechsel zu 32 kann manuell gestartet werden.");
        }
    }

    private void failControlUnitPairing(String message) {
        clearControlProbe();
        controlUnitKeyAccepted = false;
        controlUnitKeyPending = false;
        pendingControlUnitKeyTelegramId = -1;
        pendingControlUnitKey = null;
        pairingState.set(PairingState.TIMEOUT);
        pairingPhase = PairingPhase.NONE;
        notifyWorkflowStatus(message);
        notifyError(message);
        notifyReadinessChanged();
        if (statusCallback != null) {
            statusCallback.onPairingCompleted(false);
        }
    }

    private void handlePairingStateResponse(boolean isControlUnit, byte[] payload) {
        if (payload.length < 1) return;
        if ((isControlUnit && pairingPhase != PairingPhase.CONTROL_UNIT_PAIRING)
                || (!isControlUnit && pairingPhase != PairingPhase.POWER_UNIT_PAIRING)) {
            return;
        }

        byte state = payload[0];
        pairingState.set(convertToPairingState(state));

        if (state == SmoovProtocol.PAIRING_CONFIRMED) {
            byte[] key = pendingEncryptionKey;
            if (key == null) {
                key = getPairingKey(isControlUnit ? cuAddress : puAddress);
            }
            if (key == null) {
                notifyError("Pairing bestätigt, aber kein gültiger Geräte-QR-Key verfügbar");
                return;
            }
            pendingDirectKeyAttempt = false;
            notifyWorkflowStatus("Pairing bestätigt. Sende den verschlüsselten Geräteschlüssel …");
            if (isControlUnit) {
                writeCuEncryptionKey(key);
            } else {
                writePowerUnitEncryptionKey(key);
            }
        } else if (state == SmoovProtocol.PAIRING_TIMEOUT) {
            stopPairingTimeout();
            pairingInProgress.set(false);
            notifyWorkflowStatus("Pairing abgelaufen. Bitte erneut starten und die Gerätetaste rechtzeitig drücken.");
            if (statusCallback != null) {
                statusCallback.onPairingCompleted(false);
            }
        } else if (pairingInProgress.get()) {
            pairingHandler.postDelayed(() -> readPairingProcessState(isControlUnit), 500);
        }
    }

    private void handlePairingKeyResponse(boolean isControlUnit, byte[] payload) {
        if (directKeyTimeoutRunnable != null) {
            pairingHandler.removeCallbacks(directKeyTimeoutRunnable);
            directKeyTimeoutRunnable = null;
        }
        if (payload.length < 1) {
            notifyError("Ungültige Antwort auf den Pairing-Key");
            return;
        }

        byte ack = payload[0];
        if (ack == SmoovProtocol.ACK) {
            byte[] key = pendingEncryptionKey;
            if (key == null || pendingKeyForControlUnit != isControlUnit) {
                notifyError("Pairing-Key bestätigt, aber der zugehörige Verbindungszustand fehlt");
                return;
            }
            activateEncryption(isControlUnit, key);
            return;
        }

        if (pendingDirectKeyAttempt && pendingKeyForControlUnit == isControlUnit) {
            pendingDirectKeyAttempt = false;
            notifyWorkflowStatus("Gespeicherter Schlüssel nicht bestätigt. Starte den Pairing-Ablauf …");
            startPairingProcess(isControlUnit);
            return;
        }

        notifyError("SMOOV hat den Pairing-Key abgelehnt (NACK 0x"
                + String.format("%02X", ack & 0xFF) + ")");
    }

    private void activateEncryption(boolean isControlUnit, byte[] key) {
        stopPairingTimeout();
        if (directKeyTimeoutRunnable != null) {
            pairingHandler.removeCallbacks(directKeyTimeoutRunnable);
            directKeyTimeoutRunnable = null;
        }
        pairingInProgress.set(false);
        pairingState.set(PairingState.CONFIRMED);
        pairingPhase = PairingPhase.COMPLETE;

        String address = isControlUnit ? cuAddress : puAddress;
        if (address == null) {
            notifyError("Pairing bestätigt, aber die MAC-Adresse fehlt");
            return;
        }

        if (isControlUnit) {
            cuEncryptor = new SmoovEncryptor(key);
            cuDecryptor = new SmoovDecryptor(key);
            cuAesActive = true;
            cuPaired = true;
        } else {
            puEncryptor = new SmoovEncryptor(key);
            puDecryptor = new SmoovDecryptor(key);
            puAesActive = true;
            puPaired = true;
        }

        pendingEncryptionKey = null;
        try {
            keyStore.saveKey(address, key);
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to persist key for " + redactAddress(address), e);
            notifyError("Kopplung aktiv, aber Schlüssel konnte nicht sicher gespeichert werden");
        }
        notifyConnectionStateChanged();
        notifyReadinessChanged();
        if (statusCallback != null) {
            statusCallback.onPairingCompleted(true);
        }

        if (isControlUnit) {
            notifyWorkflowStatus("Power Unit und Control Unit sind gekoppelt. Fahrbefehle sind bereit.");
        } else if (requestedControlUnitAddress != null) {
            notifyWorkflowStatus("Power Unit gekoppelt. Verbinde jetzt automatisch mit der Control Unit …");
            connectControlUnit(requestedControlUnitAddress);
        } else {
            notifyWorkflowStatus("Power Unit gekoppelt. Jetzt die Control Unit verbinden.");
        }
    }

    private void handleSystemResponse(byte paramId, byte[] payload) {
        if (paramId == SmoovProtocol.PID_AUTO_SPEED_STATE && payload.length >= 5) {
            // Compound response: speed(2), assist, profile, mode, error
            int speed = ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF);
            int assist = payload[2] & 0xFF;
            int profile = payload[3] & 0xFF;
            int mode = payload[4] & 0xFF;
            int error = payload.length > 5 ? payload[5] & 0xFF : 0;

            lastSpeedMmPerSec = speed;
            lastAssistLevel = assist;
            lastDriveProfile = profile;
            lastSystemMode = mode;
            lastErrorCode = error;

            if (statusCallback != null) {
                statusCallback.onCurrentValuesUpdate(speed, assist, profile, mode, error);
            }
        }
    }

    private void handleDriveControlResponse(boolean isControlUnit, byte paramId, byte[] payload) {
        if (payload.length < 1) return;

        if (isControlUnit && paramId == SmoovProtocol.PID_DRIVE_ERROR_CODE) {
            lastErrorCode = payload[0] & 0xFF;
        }
    }

    private void handleBatteryResponse(boolean isControlUnit, int telegramId, int sourceId, int destId,
                                       byte paramId, byte[] payload) {
        if (payload.length < 1) return;

        if (paramId == SmoovProtocol.PID_SOC && payload.length >= 2) {
            if (isControlUnit) return;
            if (!puAesConfirmed && puAesActive) {
                if (isControlUnit || !socRequest.matchesResponse(telegramId, sourceId, destId)) {
                    notifyDiagnostic("SOC-Antwort ignoriert: TID oder Absender/Empfänger passt nicht zur initialen Abfrage");
                    return;
                }
                puAesConfirmed = true;
                puPaired = true;
                socRequest.complete();
                if (powerUnitKey != null && puAddress != null) {
                    try {
                        keyStore.saveKey("PU:" + puAddress, powerUnitKey);
                    } catch (RuntimeException e) {
                        Log.e(TAG, "Failed to persist confirmed power-unit setup", e);
                        notifyError("Antrieb verbunden, aber Einrichtung konnte nicht sicher gespeichert werden");
                    }
                }
                if (aesConfirmationTimeoutRunnable != null) {
                    pairingHandler.removeCallbacks(aesConfirmationTimeoutRunnable);
                    aesConfirmationTimeoutRunnable = null;
                }
                notifyWorkflowStatus("AES-Kommunikation bestätigt; Akkustand empfangen. Jetzt den Bedieneinheit-QR scannen.");
                notifyDiagnostic("PU AES-Kommunikation durch gültige SOC-Antwort bestätigt");
                notifyConnectionStateChanged();
            } else if (!batteryRefreshRequest.matchesResponse(telegramId, sourceId, destId)) {
                notifyDiagnostic("Nicht zugeordnete Akkuantwort ignoriert");
                return;
            } else {
                mainHandler.removeCallbacks(batteryRefreshTimeout);
                batteryRefreshRequest.reset();
            }
            lastPowerUnitSoc = payload[0] & 0xFF;
            lastControlUnitSoc = payload[1] & 0xFF;
            notifyDiagnostic("SOC-Antwort: PU=" + lastPowerUnitSoc + "%, CU="
                    + lastControlUnitSoc + "%");
            if (statusCallback != null) {
                statusCallback.onSocUpdate(lastPowerUnitSoc, lastControlUnitSoc);
            }
        } else if (paramId == SmoovProtocol.PID_BMS_STATE && payload.length >= 2) {
            byte bmsStateVal = payload[0];
            boolean charging = (payload[1] & 0xFF) > 0;
            BmsState bmsState;
            switch (bmsStateVal) {
                case SmoovProtocol.BMS_STATE_CHARGING: bmsState = BmsState.CHARGING; break;
                case SmoovProtocol.BMS_STATE_DISCHARGING: bmsState = BmsState.DISCHARGING; break;
                case SmoovProtocol.BMS_STATE_FULL: bmsState = BmsState.FULL; break;
                default: bmsState = BmsState.ERROR; break;
            }
            lastBmsState = bmsState;
            lastChargerPlugged = charging;
            if (statusCallback != null) {
                statusCallback.onBmsStateUpdate(bmsState, charging);
            }
        }
    }

    private void handleVersionResponse(byte paramId, byte[] payload) {
        if (payload.length < 1) return;

        if (paramId == SmoovProtocol.PID_SW_VERSION) {
            String version = new String(payload);
            if (statusCallback != null) {
                statusCallback.onVersionInfo(version, "", "");
            }
        } else if (paramId == SmoovProtocol.PID_HW_VERSION) {
            String hwVersion = new String(payload);
            if (statusCallback != null) {
                statusCallback.onVersionInfo("", "", hwVersion);
            }
        }
    }

    private PairingState convertToPairingState(byte stateByte) {
        for (PairingState ps : PairingState.values()) {
            if (ps.value == stateByte) return ps;
        }
        return PairingState.NOT_IN_PROGRESS;
    }

    // ========== Command Sending Methods ==========

    private boolean sendDriveCommand(byte[] command) {
        int telegramId = command[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
        int serviceId = command[SmoovProtocol.POS_SERVICE_ID] & 0xFF;
        int paramId = command[SmoovProtocol.POS_PARAM_ID] & 0xFF;
        SmoovDriveCommandTracker.Request request =
                driveCommandTracker.add(telegramId, serviceId, paramId);
        if (request == null) {
            notifyError("Befehl nicht gesendet: Telegrammkennung ist noch ausstehend oder nach Timeout gesperrt");
            return false;
        }
        if (!sendCommandCu(command, request)) {
            driveCommandTracker.remove(request);
            return false;
        }
        writerHandler.postDelayed(() -> {
            // Only report timeout if request is still pending (not completed/correlated)
            if (driveCommandTracker.tryExpire(request)) {
                notifyError(String.format("Befehl SID 0x%02X PID 0x%02X TID 0x%02X: "
                                + "keine passende Anwendungsantwort innerhalb von %d ms nach Einreihen",
                        serviceId, paramId, telegramId, DRIVE_RESPONSE_TIMEOUT_MS));
            }
        }, DRIVE_RESPONSE_TIMEOUT_MS);
        return true;
    }

    /**
     * Send INTENDED_DISCONNECT announcement to the SMOOV (Power Unit) BEFORE dropping
     * any BLE connection.
     * <p>
     * Mirrors the original app's {@code writeDisconnect()} which sends
     * {@code DatagramPacket(tid, dst, SID=0 (ARBITRATION), PID=0x10)} with NO payload.
     * Without this announcement the SMOOV treats the lost link as an unintended failure
     * and reports an error status instead of a clean disconnect.
     * <p>
     * Sends over the F6 (Power Unit) connection using the AES context.
     */
    private boolean sendAnnounceDisconnect() {
        if (puConnected && puGatt != null && puWriteChar != null && puAesActive && puEncryptor != null) {
            byte[] packet = packetBuilder.buildAnnounceDisconnect();
            Log.d(TAG, "Sending INTENDED_DISCONNECT announcement to SMOOV (F6)");
            notifyDiagnostic("INTENDED_DISCONNECT an SMOOV (F6) gesendet");
            return sendEncryptedDeviceCommand(packet);
        } else {
            Log.w(TAG, "Cannot send INTENDED_DISCONNECT: F6 AES communication not active");
            notifyDiagnostic("INTENDED_DISCONNECT nicht gesendet: F6-AES nicht aktiv");
            return false;
        }
    }

    private boolean sendCommandCu(byte[] command) {
        return sendCommandCu(command, null);
    }

    private boolean sendCommandCu(byte[] command, SmoovDriveCommandTracker.Request request) {
        if (!isReadyForCommands()) {
            Log.w(TAG, "Cannot send command: control-unit key is not confirmed");
            return false;
        }
        // Drive commands must go to the control endpoint (32, cuGatt), not to F6 (puGatt).
        if (puEncryptor == null || cuGatt == null || cuWriteChar == null || !cuConnected) {
            Log.w(TAG, "Cannot send command: control-unit connection (32) is not available");
            notifyError("Fahrbefehl nicht gesendet: Bedieneinheit-Verbindung (32) nicht verfügbar");
            return false;
        }
        try {
            int telegramId = command[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
            int serviceId = command[SmoovProtocol.POS_SERVICE_ID] & 0xFF;
            int paramId = command[SmoovProtocol.POS_PARAM_ID] & 0xFF;
            String packetInfo = "TX encrypted SPP to 32: proto=0x"
                    + String.format("%02X", command[SmoovProtocol.POS_PROTOCOL_ID] & 0xFF)
                    + " TID=0x" + String.format("%02X", telegramId)
                    + " SRC=0x" + String.format("%02X", command[SmoovProtocol.POS_SOURCE_ID] & 0xFF)
                    + " DST=0x" + String.format("%02X", command[SmoovProtocol.POS_DEST_ID] & 0xFF)
                    + " SID=0x" + String.format("%02X", serviceId)
                    + " PID=0x" + String.format("%02X", paramId)
                    + " Nutzdaten=" + (command.length - SmoovProtocol.SPP_HEADER_SIZE_WITH_PROT) + " B";
            String requestContext = "CU(32) TID=0x" + String.format("%02X", telegramId)
                    + " SID=0x" + String.format("%02X", serviceId)
                    + " PID=0x" + String.format("%02X", paramId);
            Log.d(TAG, packetInfo);
            notifyDiagnostic(packetInfo);
            return enqueueWrite(cuGatt, cuWriteChar, puEncryptor.encryptPacket(command),
                    requestContext, telegramId, serviceId, paramId, false, null, request);
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to encrypt drive command for 32", e);
            notifyError("Fahrbefehl konnte nicht verschlüsselt werden");
            return false;
        }
    }

    /**
     * Queue a drive command for the 32-endpoint session with ACK tracking.
     * The command is injected into the session and will be sent on the next session tick.
     * A tracker request is created for ACK/NACK correlation and timeout handling.
     */
    private boolean queueCommandForSession(byte[] command) {
        return queueCommandForSession(command, SmoovControlUnitSession.LOOP_STEP_INTERVAL_MS);
    }

    private boolean queueCommandForSession(byte[] command, long ackGapMs) {
        return queueCommandForSession(command, ackGapMs, false);
    }

    private boolean queueCommandForSession(byte[] command, long ackGapMs, boolean repeatedSpeed) {
        if (!isControlUnitReadyForCommands()) {
            notifyError("Befehl nicht in 32-Sitzung eingereiht: Sitzung nicht aktiv");
            return false;
        }
        if (puEncryptor == null || cuGatt == null || cuWriteChar == null || !cuConnected) {
            notifyError("Befehl nicht in 32-Sitzung eingereiht: 32-Verbindung nicht verfügbar");
            return false;
        }
        try {
            int telegramId = command[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
            int serviceId = command[SmoovProtocol.POS_SERVICE_ID] & 0xFF;
            int paramId = command[SmoovProtocol.POS_PARAM_ID] & 0xFF;
            String packetInfo = "TX encrypted SPP to 32 (session): proto=0x"
                    + String.format("%02X", command[SmoovProtocol.POS_PROTOCOL_ID] & 0xFF)
                    + " TID=0x" + String.format("%02X", telegramId)
                    + " SRC=0x" + String.format("%02X", command[SmoovProtocol.POS_SOURCE_ID] & 0xFF)
                    + " DST=0x" + String.format("%02X", command[SmoovProtocol.POS_DEST_ID] & 0xFF)
                    + " SID=0x" + String.format("%02X", serviceId)
                    + " PID=0x" + String.format("%02X", paramId)
                    + " Nutzdaten=" + (command.length - SmoovProtocol.SPP_HEADER_SIZE_WITH_PROT) + " B";
            String requestContext = "CU(32) TID=0x" + String.format("%02X", telegramId)
                    + " SID=0x" + String.format("%02X", serviceId)
                    + " PID=0x" + String.format("%02X", paramId);
            Log.d(TAG, packetInfo);
            notifyDiagnostic(packetInfo);

            // Create tracker request for ACK/NACK correlation
            SmoovDriveCommandTracker.Request request = driveCommandTracker.add(telegramId, serviceId, paramId);
            if (request == null) {
                notifyError("Befehl konnte nicht verfolgt werden: Telegramm-ID bereits in Verwendung");
                return false;
            }

            // Inject into session for sending on next tick
            controlSession.injectDriveCommand(command, ackGapMs, repeatedSpeed);

            // Set up timeout (same as direct send)
            writerHandler.postDelayed(() -> {
                // Only report timeout if request is still pending (not completed/correlated)
                if (driveCommandTracker.tryExpire(request)) {
                    notifyError(String.format("Befehl SID 0x%02X PID 0x%02X TID 0x%02X: "
                                    + "keine passende Anwendungsantwort innerhalb von %d ms nach Einreihen",
                            serviceId, paramId, telegramId, DRIVE_RESPONSE_TIMEOUT_MS));
                }
            }, DRIVE_RESPONSE_TIMEOUT_MS);

            return true;
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to queue drive command for 32 session", e);
            notifyError("Fahrbefehl konnte nicht für 32-Sitzung vorbereitet werden");
            return false;
        }
    }

    private boolean sendEncryptedDeviceCommand(byte[] command) {
        return sendEncryptedDeviceCommand(command, null);
    }

    private boolean sendEncryptedDeviceCommand(byte[] command, SmoovDriveCommandTracker.Request request) {
        return sendEncryptedDeviceCommand(command, request, null);
    }

    private boolean sendEncryptedDeviceCommand(byte[] command, SmoovDriveCommandTracker.Request request,
                                               SettingWriteGuard settingGuard) {
        if (!puConnected || puGatt == null || puWriteChar == null || !puAesActive || puEncryptor == null) {
            Log.w(TAG, "Cannot send encrypted command: BLE/AES communication is not active");
            return false;
        }
        try {
            String requestContext = "PU encrypted SPP";
            int telegramId = -1;
            int serviceId = -1;
            int paramId = -1;
            if (command.length >= SmoovProtocol.SPP_HEADER_SIZE_WITH_PROT) {
                telegramId = command[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
                serviceId = command[SmoovProtocol.POS_SERVICE_ID] & 0xFF;
                paramId = command[SmoovProtocol.POS_PARAM_ID] & 0xFF;
                lastPuRequestTelegramId = telegramId;
                String packetInfo = "TX encrypted SPP: proto=0x"
                        + String.format("%02X", command[SmoovProtocol.POS_PROTOCOL_ID] & 0xFF)
                        + " TID=0x" + String.format("%02X", telegramId)
                        + " SRC=0x" + String.format("%02X", command[SmoovProtocol.POS_SOURCE_ID] & 0xFF)
                        + " DST=0x" + String.format("%02X", command[SmoovProtocol.POS_DEST_ID] & 0xFF)
                        + " SID=0x"
                        + String.format("%02X", serviceId)
                        + ", PID=0x" + String.format("%02X", paramId)
                        + ", Nutzdaten=" + (command.length - SmoovProtocol.SPP_HEADER_SIZE_WITH_PROT) + " B";
                lastPuRequestSummary = packetInfo.substring("TX encrypted SPP: ".length());
                requestContext = "PU TID=0x" + String.format("%02X", telegramId)
                        + " SID=0x" + String.format("%02X", serviceId)
                        + " PID=0x" + String.format("%02X", paramId);
                Log.d(TAG, packetInfo);
                notifyDiagnostic(packetInfo);
            }
            return enqueueWrite(puGatt, puWriteChar, puEncryptor.encryptPacket(command),
                    requestContext, telegramId, serviceId, paramId, false, null, request, settingGuard);
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to encrypt device command", e);
            notifyError("Befehl konnte nicht verschlüsselt werden");
            return false;
        }
    }

    private boolean sendRawSppPu(byte[] data) {
        return sendRawSpp(false, data);
    }

    private boolean sendRawSppCu(byte[] data) {
        return sendRawSpp(true, data);
    }

    private boolean sendRawSpp(boolean forControlUnit, byte[] sppData) {
        BluetoothGatt gatt = forControlUnit ? cuGatt : puGatt;
        BluetoothGattCharacteristic characteristic = forControlUnit ? cuWriteChar : puWriteChar;
        boolean connected = forControlUnit ? cuConnected : puConnected;
        byte lightKey = forControlUnit ? cuLightEncryptKey : puLightEncryptKey;
        if (gatt == null || characteristic == null || !connected) {
            notifyError(forControlUnit
                    ? "Control Unit nicht verbunden; Pairing-Paket nicht gesendet"
                    : "Power Unit nicht verbunden; Pairing-Paket nicht gesendet");
            return false;
        }
        try {
            return enqueueWrite(gatt, characteristic, SmoovProtocol.encodeLightPacket(sppData, lightKey));
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to build pairing frame", e);
            notifyError("Pairing-Paket konnte nicht erstellt werden");
            return false;
        }
    }

    private boolean enqueueWrite(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, byte[] value) {
        return enqueueWrite(gatt, characteristic, value, "BLE request", -1, -1, -1);
    }

    private boolean enqueueWrite(BluetoothGatt gatt,
                                 BluetoothGattCharacteristic characteristic,
                                 byte[] value,
                                 String requestContext,
                                 int telegramId,
                                 int serviceId,
                                 int paramId) {
        return enqueueWrite(gatt, characteristic, value, requestContext, telegramId, serviceId, paramId, false);
    }

    // quiet suppresses the per-write diagnostics of the periodic control-unit session; errors stay visible.
    private boolean enqueueWrite(BluetoothGatt gatt,
                                 BluetoothGattCharacteristic characteristic,
                                 byte[] value,
                                 String requestContext,
                                 int telegramId,
                                 int serviceId,
                                 int paramId,
                                 boolean quiet) {
        return enqueueWrite(gatt, characteristic, value, requestContext, telegramId,
                serviceId, paramId, quiet, null);
    }

    private boolean enqueueWrite(BluetoothGatt gatt,
                                 BluetoothGattCharacteristic characteristic,
                                 byte[] value,
                                 String requestContext,
                                 int telegramId,
                                 int serviceId,
                                 int paramId,
                                 boolean quiet,
                                 WriteCompletion completion) {
        return enqueueWrite(gatt, characteristic, value, requestContext, telegramId,
                serviceId, paramId, quiet, completion, null);
    }

    private boolean enqueueWrite(BluetoothGatt gatt,
                                 BluetoothGattCharacteristic characteristic,
                                 byte[] value,
                                 String requestContext,
                                 int telegramId,
                                 int serviceId,
                                 int paramId,
                                 boolean quiet,
                                 WriteCompletion completion,
                                 SmoovDriveCommandTracker.Request driveRequest) {
        return enqueueWrite(gatt, characteristic, value, requestContext, telegramId, serviceId,
                paramId, quiet, completion, driveRequest, null);
    }

    private boolean enqueueWrite(BluetoothGatt gatt,
                                 BluetoothGattCharacteristic characteristic,
                                 byte[] value,
                                 String requestContext,
                                 int telegramId,
                                 int serviceId,
                                 int paramId,
                                 boolean quiet,
                                 WriteCompletion completion,
                                 SmoovDriveCommandTracker.Request driveRequest,
                                 SettingWriteGuard settingGuard) {
        int mtu = gatt == cuGatt ? cuMtu : puMtu;
        if (value.length > mtu - 3) {
            notifyDiagnostic("BLE Write nicht eingereiht: " + requestContext + ", "
                    + value.length + " B überschreiten MTU-Nutzlast " + Math.max(0, mtu - 3) + " B");
            notifyError("BLE-Paket ist " + value.length + " Byte groß, ausgehandelte MTU erlaubt nur "
                    + Math.max(0, mtu - 3) + " Byte");
            return false;
        }
        if (!quiet) {
            notifyDiagnostic("BLE Write eingereiht: " + requestContext + ", "
                    + value.length + " B bei MTU " + mtu + ", Write mit Antwort");
        }
        PendingBleWrite write = new PendingBleWrite(gatt, characteristic, value.clone(),
                requestContext, telegramId, serviceId, paramId, quiet,
                quiet ? controlSession : null, driveRequest, completion, settingGuard);
        writerHandler.post(() -> {
            if (abandonedGatts.contains(gatt)) {
                notifyError("BLE-Schreibvorgang verworfen: Verbindung wird getrennt oder ist geschlossen");
                if (completion != null) mainHandler.post(() -> completion.onComplete(-1));
                failSocWrite(write);
                failDriveWrite(write);
                return;
            }
            synchronized (writeLock) {
                writeQueue.add(write);
            }
            startNextWrite();
        });
        return true;
    }

    private void discardWritesForGatt(BluetoothGatt gatt) {
        writerHandler.post(() -> {
            abandonedGatts.add(gatt);
            if (pendingSignal != null && pendingSignal.gatt == gatt) {
                PendingSignal cancelled = pendingSignal;
                pendingSignal = null;
                writerHandler.removeCallbacks(cancelled.timeout);
                mainHandler.post(() -> cancelled.callback.onSignalUnavailable("32-Verbindung während der Signalmessung verloren"));
            }
            if (timedOutSignalGatt == gatt) timedOutSignalGatt = null;
            int discarded = 0;
            synchronized (writeLock) {
                if (pendingWrite != null && pendingWrite.gatt == gatt) {
                    if (pendingWrite.watchdog != null) writerHandler.removeCallbacks(pendingWrite.watchdog);
                    pendingWrite = null;
                    discarded++;
                }
                java.util.Iterator<PendingBleWrite> iterator = writeQueue.iterator();
                while (iterator.hasNext()) {
                    if (iterator.next().gatt == gatt) {
                        iterator.remove();
                        discarded++;
                    }
                }
            }
            if (discarded > 0) {
                notifyDiagnostic("BLE: " + discarded + " ausstehende Schreibvorgänge der getrennten Verbindung verworfen");
            }
            startNextWrite();
        });
    }

    private void startNextWrite() {
        PendingBleWrite next;
        int discardedSessions = 0;
        int discardedCommands = 0;
        synchronized (writeLock) {
            if (pendingWrite != null || writeQueuePaused) return;
            PendingBleWrite candidate;
            do {
                candidate = writeQueue.poll();
                if (candidate != null && candidate.quiet
                        && (candidate.session == null || candidate.session != controlSession)) {
                    discardedSessions++;
                } else if (candidate != null && candidate.driveRequest != null
                        && !driveCommandTracker.isPending(candidate.driveRequest)) {
                    discardedCommands++;
                } else {
                    break;
                }
            } while (true);
            pendingWrite = candidate;
            if (candidate != null && candidate.driveRequest != null) {
                candidate.driveRequest.gattStarted = true;
            }
            next = candidate;
        }
        if (discardedSessions > 0) {
            notifyDiagnostic("32 Sitzung: " + discardedSessions + " Schreibvorgänge nach Sitzungsende verworfen");
        }
        if (discardedCommands > 0) {
            notifyDiagnostic("BLE: " + discardedCommands + " nicht mehr ausstehende Befehle vor GATT-Start verworfen");
        }
        if (next == null) return;

        long gattWriteStartedAtMs = SystemClock.elapsedRealtime();
        boolean started;
        if (next.settingGuard != null) {
            int result = next.settingGuard.start(next);
            if (result < 0) {
                synchronized (writeLock) {
                    if (pendingWrite == next) pendingWrite = null;
                }
                notifyDiagnostic("Einstellungs-Write vor GATT-Start verworfen: " + next.requestContext);
                startNextWrite();
                return;
            }
            started = result == 1;
        } else {
            next.characteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            next.characteristic.setValue(next.value);
            started = next.gatt.writeCharacteristic(next.characteristic);
        }
        if (!started) {
            synchronized (writeLock) {
                if (pendingWrite == next) pendingWrite = null;
            }
            notifyDiagnostic("BLE GATT Write-Aufruf abgelehnt: " + next.requestContext);
            notifyError("Bluetooth-GATT-Schreibvorgang konnte nicht gestartet werden");
            if (next.completion != null) {
                mainHandler.post(() -> next.completion.onComplete(-1));
            }
            failSocWrite(next);
            failDriveWrite(next);
            if (next.quiet && next.gatt == cuGatt) {
                haltControlSessionWrites(next, "GATT-Write an 32 konnte nicht gestartet werden");
            } else {
                startNextWrite();
            }
        } else {
            next.watchdog = () -> handleGattWriteTimeout(next);
            writerHandler.postDelayed(next.watchdog, GATT_WRITE_TIMEOUT_MS);
            if (next.gatt == cuGatt
                    && next.serviceId == (SmoovProtocol.SERVICE_ID_DRIVE_CTRL & 0xFF)
                    && next.paramId == 0xF2) {
                notifyDiagnostic("32 F2 GATT-Write gestartet: elapsedRealtime="
                        + gattWriteStartedAtMs + " ms, TID=0x"
                        + String.format("%02X", next.telegramId));
            }
            if (!next.quiet) {
                notifyDiagnostic("BLE GATT Write gestartet: " + next.requestContext);
            }
        }
    }

    private void completeQueuedWrite(BluetoothGatt gatt,
                                     BluetoothGattCharacteristic characteristic,
                                     int status) {
        writerHandler.post(() -> {
            boolean matched;
            PendingBleWrite completed = null;
            synchronized (writeLock) {
                matched = pendingWrite != null
                        && pendingWrite.gatt == gatt
                        && pendingWrite.characteristic.getUuid().equals(characteristic.getUuid());
                if (matched) {
                    completed = pendingWrite;
                    if (completed.watchdog != null) writerHandler.removeCallbacks(completed.watchdog);
                    pendingWrite = null;
                }
            }
            if (!matched) {
                notifyDiagnostic("BLE GATT Write-Callback ohne passendes Queue-Element: status=" + status);
                return;
            }
            if (!completed.quiet || status != BluetoothGatt.GATT_SUCCESS) {
                String result = status == BluetoothGatt.GATT_SUCCESS ? "Erfolg" : "Fehler";
                notifyDiagnostic("BLE GATT Write-Callback: " + completed.requestContext
                        + ", Ergebnis=" + result + ", GATT-Status=" + status);
            }
            boolean sessionWriteFailed = status != BluetoothGatt.GATT_SUCCESS
                    && completed.quiet && completed.gatt == cuGatt;
            if (status != BluetoothGatt.GATT_SUCCESS) {
                notifyError("Bluetooth-GATT-Schreiben fehlgeschlagen: " + status);
                if (completed.settingGuard != null) {
                    completed.settingGuard.reject("Einstellungs-Write fehlgeschlagen; Gerätezustand prüfen");
                }
                failSocWrite(completed);
                failDriveWrite(completed);
                if (completed.telegramId == pendingControlUnitKeyTelegramId
                        && completed.serviceId == (SmoovProtocol.SERVICE_ID_PAIRING & 0xFF)
                        && completed.paramId == (SmoovProtocol.PID_PAIRING_PROCESS & 0xFF)
                        && controlUnitKeyPending) {
                    if (controlUnitKeyTimeoutRunnable != null) {
                        pairingHandler.removeCallbacks(controlUnitKeyTimeoutRunnable);
                        controlUnitKeyTimeoutRunnable = null;
                    }
                    controlUnitKeyPending = false;
                    pendingControlUnitKeyTelegramId = -1;
                    pendingControlUnitKey = null;
                    pendingControlUnitKeyFromStore = false;
                    pairingPhase = PairingPhase.NONE;
                    notifyWorkflowStatus("Der CU-Key-Write wurde von BLE nicht bestätigt; es wird kein Pairing-Status erwartet.");
                }
            } else {
                Log.d(TAG, "BLE GATT Write callback succeeded: " + completed.requestContext);
            }
            if (completed.completion != null) {
                PendingBleWrite result = completed;
                mainHandler.post(() -> result.completion.onComplete(status));
            }
            if (sessionWriteFailed) {
                haltControlSessionWrites(completed, "GATT-Write an 32 fehlgeschlagen: Status " + status);
            } else {
                startNextWrite();
            }
        });
    }

    private void haltControlSessionWrites(PendingBleWrite failedWrite, String reason) {
        synchronized (writeLock) {
            writeQueuePaused = true;
        }
        mainHandler.post(() -> {
            if (failedWrite.gatt == cuGatt) failControlSession(reason);
            writerHandler.post(() -> {
                int discarded = 0;
                synchronized (writeLock) {
                    java.util.Iterator<PendingBleWrite> iterator = writeQueue.iterator();
                    while (iterator.hasNext()) {
                        PendingBleWrite queued = iterator.next();
                        if (queued.gatt == failedWrite.gatt && queued.quiet) {
                            iterator.remove();
                            discarded++;
                        }
                    }
                    writeQueuePaused = false;
                }
                if (discarded > 0) {
                    notifyDiagnostic("32 Sitzung: " + discarded + " Schreibvorgänge nach GATT-Fehler verworfen");
                }
                startNextWrite();
            });
        });
    }

    private void handleGattWriteTimeout(PendingBleWrite timedOut) {
        synchronized (writeLock) {
            if (pendingWrite != timedOut) return;
            pendingWrite = null;
            writeQueuePaused = true;
        }
        BluetoothGatt puAtTimeout = puGatt;
        BluetoothGatt cuAtTimeout = cuGatt;
        notifyError("BLE Write-Callback fehlt: " + timedOut.requestContext
                + ". Übertragungszustand unbekannt; betroffene Verbindung wird getrennt.");
        mainHandler.post(() -> {
            boolean sameConnections = puGatt == puAtTimeout && cuGatt == cuAtTimeout;
            boolean timedOutStillCurrent = timedOut.gatt == puGatt || timedOut.gatt == cuGatt;
            if (sameConnections && timedOutStillCurrent) {
                if (timedOut.completion != null) timedOut.completion.onComplete(-1);
                disconnect();
            } else if (timedOutStillCurrent) {
                timedOut.gatt.disconnect();
                notifyError("BLE-Verbindung nach Write-Timeout wird getrennt; Trennungsbestätigung steht aus.");
            }
            writerHandler.post(() -> {
                abandonedGatts.add(timedOut.gatt);
                if (sameConnections && timedOutStillCurrent) {
                    if (puAtTimeout != null) abandonedGatts.add(puAtTimeout);
                    if (cuAtTimeout != null) abandonedGatts.add(cuAtTimeout);
                }
                int discarded = 0;
                synchronized (writeLock) {
                    java.util.Iterator<PendingBleWrite> iterator = writeQueue.iterator();
                    while (iterator.hasNext()) {
                        if (abandonedGatts.contains(iterator.next().gatt)) {
                            iterator.remove();
                            discarded++;
                        }
                    }
                    writeQueuePaused = false;
                }
                if (discarded > 0) {
                    notifyDiagnostic("BLE: " + discarded + " Schreibvorgänge nach Write-Timeout verworfen");
                }
                startNextWrite();
            });
        });
    }

    private void failSocWrite(PendingBleWrite write) {
        if (write.serviceId != (SmoovProtocol.SERVICE_ID_BAT_MGMT & 0xFF)
                || write.paramId != (SmoovProtocol.PID_READ_SOC & 0xFF)) return;
        mainHandler.post(() -> {
            if (write.gatt != puGatt) return;
            if (puAesConfirmed && batteryRefreshRequest.matchesTid(write.telegramId)) {
                failBatteryRefresh("Akkuaktualisierung konnte über BLE nicht gesendet werden");
                return;
            }
            if (!socRequest.matchesTid(write.telegramId) || puAesConfirmed) return;
            socRequest.complete();
            if (aesConfirmationTimeoutRunnable != null) {
                pairingHandler.removeCallbacks(aesConfirmationTimeoutRunnable);
                aesConfirmationTimeoutRunnable = null;
            }

            reportSocReadFailure("Akkuabfrage konnte über BLE nicht gesendet werden. Bitte neu verbinden.");
        });
    }

    private void failDriveWrite(PendingBleWrite write) {
        mainHandler.post(() -> {
            if (write.gatt == puGatt && write.driveRequest != null) {
                driveCommandTracker.tryExpire(write.driveRequest);
            }
            // Also handle drive commands sent to 32-endpoint (cuGatt)
            if (write.gatt == cuGatt && write.driveRequest != null) {
                driveCommandTracker.tryExpire(write.driveRequest);
            }
        });
    }

    // ========== Remaining Reader Methods ==========

    public boolean readCurrentValues() {
        return sendCommandCu(packetBuilder.buildReadCurrentSystemValues());
    }

    public boolean readSwVersion() {
        return sendCommandCu(packetBuilder.buildReadSwVersion());
    }

    public boolean readHwVersion() {
        return sendCommandCu(packetBuilder.buildReadHwVersion());
    }
}

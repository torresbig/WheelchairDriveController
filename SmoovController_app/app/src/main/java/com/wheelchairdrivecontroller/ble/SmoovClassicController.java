package com.wheelchairdrivecontroller.ble;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.util.Log;

import com.wheelchairdrivecontroller.crypto.SmoovPacketBuilder;
import com.wheelchairdrivecontroller.crypto.SmoovProtocol;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

public final class SmoovClassicController {

    private static final String TAG = "SmoovClassicController";
    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final long PAIRING_TIMEOUT_MS = 80000;
    private static final long PAIRING_ACK_TIMEOUT_MS = 5000;
    private static final long PAIRING_POLL_INTERVAL_MS = 500;
    private static final long SOC_TIMEOUT_MS = 5000;
    private static final String PREFERENCES_NAME = "smoov_transport";
    private static final String KEY_LAST_CLASSIC_DEVICE = "last_classic_device";
    private static final byte LEGACY_SID_BATTERY = 0x08;
    private static final byte LEGACY_PID_STATUS_SOC = 0x12;
    private static final byte LEGACY_PID_PAIRING_STATUS = (byte) 0xC2;
    private static final byte LEGACY_PID_ACKNOWLEDGE = (byte) 0xFF;

    public interface Callback {
        void onConnectionChanged(boolean connected);
        void onWorkflowStatus(String message);
        void onDiagnostic(String message);
        void onError(String message);
        void onBatteryUpdate(int powerUnitSoc, int controlUnitSoc);
    }

    private void cancelSocTimeout() {
        if (socTimeoutRunnable != null) {
            handler.removeCallbacks(socTimeoutRunnable);
            socTimeoutRunnable = null;
        }
    }

    private final Context context;
    private final BluetoothAdapter adapter;
    private final SmoovPacketBuilder packetBuilder = new SmoovPacketBuilder();
    private final AtomicBoolean stopped = new AtomicBoolean(true);
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile BluetoothSocket socket;
    private volatile BluetoothSocket pendingSocket;
    private volatile OutputStream output;
    private volatile Callback callback;
    private volatile String connectedAddress;
    private volatile boolean pairingConfirmed;
    private volatile boolean pairingStartPending;
    private volatile long pairingStartedAt;
    private volatile byte lightEncryptKey;
    private Runnable pairingPollRunnable;
    private Runnable pairingAckTimeoutRunnable;
    private Runnable socTimeoutRunnable;
    private Thread readerThread;

    public SmoovClassicController(Context context) {
        this.context = context.getApplicationContext();
        BluetoothManager manager = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        this.adapter = manager != null ? manager.getAdapter() : null;
    }

    public void setCallback(Callback callback) {
        this.callback = callback;
    }

    public boolean isActive() {
        return !stopped.get();
    }

    public boolean connect(String address) {
        try {
            if (adapter == null || !adapter.isEnabled()) {
                notifyError("Bluetooth ist nicht verfügbar oder ausgeschaltet");
                return false;
            }
        } catch (SecurityException e) {
            notifyError("Bluetooth ist nicht verfügbar oder ausgeschaltet");
            return false;
        }
        String normalizedAddress = address == null
                ? ""
                : address.trim().toUpperCase(java.util.Locale.ROOT);
        if (!BluetoothAdapter.checkBluetoothAddress(normalizedAddress)) {
            notifyError("Ungültige Bluetooth-MAC-Adresse");
            return false;
        }
        disconnect();
        stopped.set(false);
        pairingConfirmed = false;
        notifyDiagnostic("Classic-SPP-Verbindungsversuch zur Power Unit " + redactAddress(normalizedAddress));
        notifyWorkflowStatus("Verbinde über Bluetooth Classic / SPP …");

        Thread connectThread = new Thread(() -> connectSocket(normalizedAddress), "SmoovClassicConnect");
        connectThread.start();
        return true;
    }

    private void connectSocket(String address) {
        BluetoothSocket newSocket = null;
        try {
            BluetoothDevice device = adapter.getRemoteDevice(address);
            newSocket = device.createRfcommSocketToServiceRecord(SPP_UUID);
            pendingSocket = newSocket;
            newSocket.connect();
            if (stopped.get()) {
                newSocket.close();
                return;
            }

            socket = newSocket;
            pendingSocket = null;
            connectedAddress = address;
            output = newSocket.getOutputStream();
            lightEncryptKey = computeLightEncryptKey(address);
            notifyDiagnostic("Classic-SPP verbunden; RFCOMM-Socket bereit");
            notifyWorkflowStatus("Antrieb am Ein-/Ausschalter bestätigen, falls er dazu auffordert.");
            notifyConnectionChanged(true);
            startReader(newSocket.getInputStream());

            if (isPreviouslyConfirmed(address)) {
                pairingConfirmed = true;
                notifyDiagnostic("Bekannte Classic-Adresse; überspringe erneute Pairing-Anfrage");
                requestBattery();
            } else {
                if (!sendLightPacket(packetBuilder.buildStartPairingProcessPacket())) {
                    throw new IOException("Pairing-Start konnte nicht gesendet werden");
                }
                pairingStartPending = true;
                pairingStartedAt = android.os.SystemClock.elapsedRealtime();
                notifyWorkflowStatus("Pairing-Anfrage gesendet. Bitte die Antriebseinheit am Ein-/Ausschalter bestätigen.");
                schedulePairingAckTimeout();
            }
        } catch (SecurityException e) {
            closeSocket(newSocket);
            failConnection("Bluetooth-Berechtigung fehlt: " + e.getMessage());
        } catch (IOException | IllegalArgumentException e) {
            closeSocket(newSocket);
            failConnection("Classic-SPP-Verbindung fehlgeschlagen: " + e.getMessage());
        }
    }

    private void requestBattery() {
        notifyWorkflowStatus("Lese den Akkustand …");
        if (!sendLightPacket(packetBuilder.buildClassicReadSocPacket())) {
            failConnection("SOC-Leseanfrage konnte nicht gesendet werden");
            return;
        }
        cancelSocTimeout();
        socTimeoutRunnable = () -> {
            if (!stopped.get()) {
                notifyError("Classic-Verbindung steht, aber innerhalb von 5 Sekunden kam keine SOC-Antwort");
            }
        };
        handler.postDelayed(socTimeoutRunnable, SOC_TIMEOUT_MS);
    }

    private boolean isPreviouslyConfirmed(String address) {
        return address.equals(context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LAST_CLASSIC_DEVICE, ""));
    }

    private void startReader(InputStream input) {
        readerThread = new Thread(() -> {
            while (!stopped.get()) {
                try {
                    handleFrame(SmoovClassicFrameReader.readFrame(input));
                } catch (IOException e) {
                    if (!stopped.get()) failConnection("Classic-SPP-Lesen fehlgeschlagen: " + e.getMessage());
                    return;
                }
            }
        }, "SmoovClassicReader");
        readerThread.start();
    }

    private void handleFrame(byte[] wireFrame) {
        byte[] frame = SmoovProtocol.verifyAndDestuff(wireFrame);
        if (frame == null) {
            notifyDiagnostic("Classic-SPP-Antwort verworfen: Frame/CRC ungültig");
            return;
        }

        byte[] plainFrame = SmoovProtocol.lightDecrypt(frame, lightEncryptKey);
        int payloadLength = plainFrame.length - SmoovProtocol.HEADER_SIZE - SmoovProtocol.CRC_SIZE;
        if (payloadLength < SmoovProtocol.SPP_HEADER_SIZE_NO_PROT) {
            notifyDiagnostic("Classic-SPP-Antwort verworfen: SPP-Header unvollständig");
            return;
        }

        byte[] spp = Arrays.copyOfRange(plainFrame, SmoovProtocol.HEADER_SIZE,
                SmoovProtocol.HEADER_SIZE + payloadLength);
        byte serviceId = spp[3];
        byte paramId = spp[4];
        int dataLength = spp.length - SmoovProtocol.SPP_HEADER_SIZE_NO_PROT;
        notifyDiagnostic("Classic RX: SID=0x" + hex(serviceId) + ", PID=0x" + hex(paramId)
                + ", Nutzdaten=" + dataLength + " B");

        if (serviceId == 0x01 && paramId == LEGACY_PID_ACKNOWLEDGE
                && pairingStartPending && dataLength >= 1) {
            handlePairingStartAcknowledgement(serviceId, paramId, new byte[]{spp[5]});
        } else if (serviceId == 0x01 && paramId == (byte) 0xC0) {
            cancelPairingAckTimeout();
            pairingStartPending = false;
            notifyDiagnostic("Classic-Pairing-Anfrage vom Antrieb bestätigt");
            notifyWorkflowStatus("Antrieb bereit. Bitte die Ein-/Ausschalttaste bestätigen.");
            schedulePairingPoll(0);
        } else if (serviceId == 0x01 && paramId == LEGACY_PID_PAIRING_STATUS && dataLength >= 1) {
            handlePairingState(spp[5]);
        } else if (serviceId == LEGACY_SID_BATTERY && paramId == LEGACY_PID_STATUS_SOC && dataLength >= 2) {
            int puSoc = spp[5] & 0xFF;
            int cuSoc = spp[6] & 0xFF;
            if (puSoc <= 100 && cuSoc <= 100) {
                cancelSocTimeout();
                notifyDiagnostic("Classic SOC-Antwort gültig");
                Callback current = callback;
                if (current != null) current.onBatteryUpdate(puSoc, cuSoc);
                notifyWorkflowStatus("Classic-Verbindung und Akkuantwort bestätigt (nur Diagnose/Lesen).");
            } else {
                notifyDiagnostic("Classic SOC-Antwort außerhalb des gültigen Bereichs");
            }
        }

    }

    private void handlePairingStartAcknowledgement(byte serviceId, byte paramId, byte[] payload) {
        cancelPairingAckTimeout();
        pairingStartPending = false;
        if (!isPositivePairingStartAck(serviceId, paramId, payload)) {
            byte acknowledgement = payload[0];
            notifyDiagnostic("Classic Pairing-Start abgelehnt: NACK 0x" + hex(acknowledgement));
            notifyError("Der Antrieb hat die Pairing-Anfrage abgelehnt (NACK 0x"
                    + hex(acknowledgement) + ")");
            return;
        }
        notifyDiagnostic("Classic Pairing-Start generisch bestätigt (ACK)");
        notifyWorkflowStatus("Antrieb piept? Jetzt die Ein-/Ausschalttaste am Antrieb drücken.");
        schedulePairingPoll(0);
    }

    static boolean isPositivePairingStartAck(byte serviceId, byte paramId, byte[] payload) {
        return serviceId == 0x01
                && paramId == LEGACY_PID_ACKNOWLEDGE
                && payload != null
                && payload.length > 0
                && payload[0] == SmoovProtocol.ACK;
    }

    private void handlePairingState(byte state) {
        if (state == 2) {
            if (pairingConfirmed) return;
            pairingConfirmed = true;
            cancelPairingPoll();
            String address = connectedAddress;
            if (address != null) {
                context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                        .edit().putString(KEY_LAST_CLASSIC_DEVICE, address).apply();
            }
            notifyDiagnostic("Classic-Pairing durch die Power Unit bestätigt");
            requestBattery();
        } else if (state == 3) {
            cancelPairingPoll();
            notifyError("Classic-Pairing abgelaufen. Verbindung trennen und erneut versuchen.");
        } else {
            notifyDiagnostic("Classic-Pairingstatus: " + state);
            schedulePairingPoll(PAIRING_POLL_INTERVAL_MS);
        }
    }

    private void schedulePairingPoll(long delayMs) {
        cancelPairingPoll();
        pairingPollRunnable = () -> {
            if (stopped.get() || pairingConfirmed) return;
            long elapsed = android.os.SystemClock.elapsedRealtime() - pairingStartedAt;
            if (elapsed >= PAIRING_TIMEOUT_MS) {
                notifyError("Classic-Pairing hat nach 80 Sekunden keine Bestätigung erhalten");
                return;
            }
            if (!sendLightPacket(packetBuilder.buildReadPairingProcessStatePacket())) {
                failConnection("Classic-Pairingstatus konnte nicht abgefragt werden");
                return;
            }
            schedulePairingPoll(PAIRING_POLL_INTERVAL_MS);
        };
        handler.postDelayed(pairingPollRunnable, delayMs);
    }

    private void schedulePairingAckTimeout() {
        cancelPairingAckTimeout();
        pairingAckTimeoutRunnable = () -> {
            if (!stopped.get() && !pairingConfirmed) {
                pairingStartPending = false;
                notifyError("Classic-Verbindung steht, aber die Pairing-Anfrage wurde nicht bestätigt");
            }
        };
        handler.postDelayed(pairingAckTimeoutRunnable, PAIRING_ACK_TIMEOUT_MS);
    }

    private void cancelPairingAckTimeout() {
        if (pairingAckTimeoutRunnable != null) {
            handler.removeCallbacks(pairingAckTimeoutRunnable);
            pairingAckTimeoutRunnable = null;
        }
    }

    private boolean sendLightPacket(byte[] spp) {
        OutputStream currentOutput = output;
        if (currentOutput == null || stopped.get()) return false;
        try {
            byte[] wire = SmoovProtocol.encodeLightPacket(spp, lightEncryptKey);
            synchronized (currentOutput) {
                currentOutput.write(wire);
                currentOutput.flush();
            }
            notifyDiagnostic("Classic TX: " + wire.length + " B (Pairing/Status-Lesen)");
            return true;
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "Classic-SPP write failed", e);
            return false;
        }
    }

    public void disconnect() {
        boolean wasActive = !stopped.getAndSet(true);
        cancelPairingPoll();
        cancelPairingAckTimeout();
        cancelSocTimeout();
        BluetoothSocket oldSocket = socket;
        BluetoothSocket connectingSocket = pendingSocket;
        socket = null;
        pendingSocket = null;
        connectedAddress = null;
        output = null;
        closeSocket(oldSocket);
        if (connectingSocket != oldSocket) closeSocket(connectingSocket);
        if (wasActive || oldSocket != null || connectingSocket != null) notifyConnectionChanged(false);
    }

    private void failConnection(String message) {
        if (stopped.getAndSet(true)) return;
        cancelPairingPoll();
        cancelPairingAckTimeout();
        closeSocket(socket);
        socket = null;
        closeSocket(pendingSocket);
        pendingSocket = null;
        connectedAddress = null;
        output = null;
        notifyError(message);
        notifyConnectionChanged(false);
    }

    private void cancelPairingPoll() {
        if (pairingPollRunnable != null) {
            handler.removeCallbacks(pairingPollRunnable);
            pairingPollRunnable = null;
        }
    }

    private byte computeLightEncryptKey(String address) {
        String[] parts = address.split(":");
        int last = Integer.parseInt(parts[5], 16);
        int previous = Integer.parseInt(parts[4], 16);
        return (byte) (last ^ previous);
    }

    private String redactAddress(String address) {
        return "**:**:**:**:" + address.substring(address.length() - 5);
    }

    private String hex(byte value) {
        return String.format(java.util.Locale.ROOT, "%02X", value & 0xFF);
    }

    private void closeSocket(BluetoothSocket target) {
        if (target == null) return;
        try {
            target.close();
        } catch (IOException e) {
            Log.w(TAG, "Could not close Classic socket", e);
        }
    }

    private void notifyConnectionChanged(boolean connected) {
        Callback current = callback;
        if (current != null) current.onConnectionChanged(connected);
    }

    private void notifyWorkflowStatus(String message) {
        Callback current = callback;
        if (current != null) current.onWorkflowStatus(message);
    }

    private void notifyDiagnostic(String message) {
        Callback current = callback;
        if (current != null) current.onDiagnostic(message);
    }

    private void notifyError(String message) {
        Callback current = callback;
        if (current != null) current.onError(message);
    }
}

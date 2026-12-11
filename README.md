# WheelchairDriveController

**An experimental open-source Android app for the Alber SMOOV One powered wheelchair drive.**

WheelchairDriveController is an independent Android application that communicates with the **Alber SMOOV One** via **Bluetooth Low Energy (BLE/GATT)**. It explores an alternative software-based control interface for the drive, including device setup, manual control, configuration and diagnostics.

The project started as a personal hobby project after the original hardware remote control failed and replacing it was prohibitively expensive. The goal is to understand the communication protocol and develop an independent control interface for a device owned by the developer.

- **Device:** Alber SMOOV One
- **Platform:** Android
- **Connection:** Bluetooth Low Energy (BLE/GATT)
- **Project type:** Independent hobby and interoperability research
- **Development status:** Early development / experimental

This project is **not affiliated with, endorsed by, or supported by Alber**. It is not a replacement for the manufacturer's app, remote control, or safety systems.

> [!CAUTION]
> **Read the safety information before building, installing, or testing this application.**
>
> This application is experimental and **not safety-certified**. The short-stop function is **not an emergency stop**. Never test the application with the drive mounted on a wheelchair or with a person sitting in the wheelchair. Testing is restricted to a secured workshop setup with the drive safely supported, the physical power switch accessible, and disconnectable cables within reach. The experimental signal monitoring is not a safety system and must not be relied upon to prevent unintended movement.

## Features

### Bluetooth connection and setup

- BLE scanning and connection to the SMOOV One Power Unit (PU, endpoint `...:7D:F6`).
- QR-code setup using the original 22-character UPK codes.
- Derivation of the local 16-byte AES key and setup of the encrypted communication channel.
- Transfer of the Control Unit (CU) key through the existing PU connection.
- Discovery of the Control Unit endpoint `...:82:32` and initialization of its session.
- Device addresses, AES keys and drive profiles are stored using Android's encrypted storage facilities.
- Setup can be cancelled and restarted.
- Normal reconnects reuse the stored PU/CU setup and do not resend the stored CU key after a 32 probe timeout.
- The 32 probe timeout causes one normal reconnect attempt; a repeated timeout stops automatic recovery without restoring key pairing.

The setup assistant checks the expected QR-code format. A correctly formatted code alone does not prove that it belongs to the intended device.

### Cockpit and manual drive control

- Drive profiles: **ECO, TOUR, SPORT and MY**.
- Speed adjustment using individual plus/minus steps, including long-press repetition.
- Short stop and long stop / standby commands.
- Manual disconnect and reconnect workflow without repeating pairing.
- Rear light, signal tones, mounting side and standby / shutdown settings.
- Battery state of charge for the Power Unit and Control Unit.
- Speed display in km/h or mph.
- Readout of drive error status and selected drive parameters.

The developer reports that the app's functions have been tested and confirmed on the actual device, except for connection quality: no signal values have yet appeared in the app.

#### Planned design

This image is a first draft of the planned control screen, not the current app design.

![First draft of the planned control screen](data/newDesign/steuerung.jpeg)

### Drive profile management

- Read and edit the active profile after retrieving its current values.
- Profile parameters include assistance level, step size, acceleration ramp, cut-off angle and Soft/Sport settings.
- Profile changes require a confirmed standby state, saved target values and a matching maximum speed.
- Profiles that have never been read remain unavailable for editing.

### Diagnostics

- Connection status for the PU and CU endpoints.
- AES readiness, pairing phases, telegram IDs and exchanged SID/PID identifiers.
- Copyable diagnostic log.
- QR contents and cryptographic keys are not written to the diagnostic log.

### Experimental signal monitoring

While the app is in the foreground, it displays the 32 endpoint's signal strength even when automatic signal monitoring is off. When connected, measurements are requested approximately every five seconds; otherwise, or if a measurement fails, the display reports that the signal is unavailable. The display has not yet been verified on the actual device.

The app also contains an optional signal-monitoring feature with configurable thresholds. It can request standby when signal measurements fall below a configured threshold and can attempt to resume the session when measurements recover.

**This feature is highly experimental and has not been tested on the actual device. It is not a safety function.**

Important limitations:

- No default or calibrated thresholds are provided. Thresholds must be determined independently.
- Three consecutive measurements in a configured range trigger the corresponding action.
- Measurements are requested approximately every five seconds and are treated as stale after 20 seconds.
- Bluetooth loss, process termination, force-stop, Android notification settings or blocked audio can prevent monitoring or warnings from working.
- RSSI is not a reliable distance measurement. Signal strength can fluctuate due to interference, shielding and environmental conditions.
- Automatic resume may enable the drive even if standby was never confirmed.
- No response time, warning reliability or protective behavior is guaranteed.
- The interaction between RSSI polling and queued BLE writes has not been validated on the actual device.

Do not use this feature as a substitute for supervision, a physical stop mechanism or any manufacturer safety feature.

## Project status

This is an early-development project. The status below distinguishes functions tested on the actual device from functions that remain experimental.

| Area | Current status |
|---|---|
| BLE communication and encrypted session | Tested during development |
| Manual speed control | Tested on the actual device |
| Short stop and long stop | Tested on the actual device |
| Speed adjustment and long-press behavior | Tested on the actual device |
| Drive profile handling | Tested on the actual device; profile editing has restrictions |
| Updated setup assistant | Tested on the actual device |
| Updated disconnect / reconnect workflow | Tested on the actual device |
| Reconnect without stored-CU-key re-transfer after 32 probe timeout | Unit-tested; device capture and hardware verification pending |
| Connection quality display | Not yet verified on the actual device |
| Experimental signal monitoring and automatic resume | Not tested on the actual device |

A successful test of one function does not validate the safety or reliability of the application as a whole.

## Build and installation

There is **no pre-built APK download provided with this project**. Anyone who wants to try the application must review the source code and build it themselves.

### Requirements

- Windows, macOS or Linux
- Android Studio
- Android SDK
- A BLE-capable Android smartphone
- An Alber SMOOV One Power Unit and Control Unit for device testing
- Both original device QR codes for setup

The Android project uses **minSdk 23 (Android 6.0)**. The current project configuration uses **targetSdk 34** and **compileSdk 34**.

### Build with Android Studio

1. Download the source code using GitHub's **Code → Download ZIP** option, or clone the repository:

   ```bash
   git clone https://github.com/torresbig/WheelchairDriveController.git
   ```

2. Open the `androidApp/` directory as a project in Android Studio.
3. Allow Android Studio to complete the Gradle sync.
4. If a copied `local.properties` file contains an SDK path from another computer, delete it and configure the local Android SDK through Android Studio. This file is machine-specific and excluded from version control.
5. Run the unit tests and build the debug APK:

   ```bash
   cd androidApp
   ./gradlew :app:testDebugUnitTest :app:assembleDebug
   ```

   On Windows, use:

   ```bat
   gradlew.bat :app:testDebugUnitTest :app:assembleDebug
   ```

6. The debug APK is generated at:

   ```
   app/build/outputs/apk/debug/app-debug.apk
   ```

7. Transfer the APK to your Android phone and install it. Android may require permission to install apps from the file manager or browser you used.

You can also build the debug APK in Android Studio using **Build → Build Bundle(s) / APK(s) → Build APK(s)**.

### Build a signed release APK

If you want to create a release build for your own use, select **Build → Generate Signed Bundle / APK** in Android Studio and follow the signing wizard. Create and protect your own keystore. Keep the keystore and its passwords secure; without them, you may not be able to publish updates signed with the same identity.

Building or installing the app does not mean that it is safe for use with a wheelchair or on public roads.

## Technical overview

The implementation reverse-engineers parts of the SMOOV One communication protocol. The BLE transport uses GATT, including a transparent UART-style service and separate PU / CU endpoints. The protocol layer handles encrypted application frames.

### Cryptography and framing

The implementation follows cryptographic and framing concepts also documented in the [m5squared / wheelchair.py project](https://github.com/roll2own/m5squared), while targeting a different Alber product and transport:

| Aspect | Implementation |
|---|---|
| QR to AES key | 22-character UPK; 6-bit encoding; first 4 bits discarded to derive a 128-bit key |
| Encryption | AES-128-ECB for IV handling and AES-128-CBC for payload, with PKCS7 padding |
| CRC | CRC-16, polynomial `0x8005`, initial value `0xFFFF` |
| Byte stuffing | `0xEF` is encoded as `0xEF 0xEF` |
| Framing | Header, length, encrypted IV, encrypted data and CRC |

The m5squared project targets the **Alber e-motion M25** using Bluetooth Classic SPP (RFCOMM). WheelchairDriveController targets the **Alber SMOOV One** using BLE GATT and also implements the separate Control Unit endpoint.

These similarities are implementation references; they do not imply that the two devices use the same transport or complete protocol.

### Main components

| Component | Responsibility |
|---|---|
| `MainActivity` | User interface, setup wizard, cockpit, settings and diagnostics |
| `SmoovSignalService` | Experimental signal monitoring and signal-triggered reconnect behavior |
| `SmoovBleController` | BLE/GATT connections, encrypted sessions, write queue, pairing and reconnect |
| `SmoovControlUnitSession` | Control Unit session state machine, initialization, polling and acknowledgements |
| `SmoovKeyStore` | Encrypted storage for device addresses, keys and drive profiles |
| `SmoovClassicController` | Legacy Bluetooth Classic / SPP implementation retained as a reference |
| `SmoovPacketBuilder` | Application packet construction |
| `SmoovEncryptor` / `SmoovDecryptor` | Encryption, decryption, CRC and byte stuffing |
| `SmoovKeyDerivation` | QR UPK to 16-byte AES key derivation |
| `SmoovProtocol` | Protocol constants, SIDs, PIDs, enums and CRC table |

### Simplified communication flow

1. Connect to the Power Unit over BLE and discover its GATT services.
2. Scan the QR code and derive the AES key.
3. Establish the encrypted communication session.
4. Transfer the Control Unit key to the Power Unit.
5. Initialize the Control Unit session and begin status polling.
6. Send manual speed or stop commands through the active session.

## Reverse-engineering notes and limitations

The protocol analysis was based on Bluetooth captures recorded with an nRF Sniffer and analyzed using Wireshark. The analysis process included ATT packet reconstruction, de-stuffing, CRC checks, AES decryption, SPP field parsing and comparison with behavior observed in the original application.

Known limitations and unresolved questions include:

- Wireshark does not expose every ATT data packet in all captures; reconstruction can recover additional packets but cannot close every gap.
- Some captures could not be reconstructed into ATT data. This does not prove that they contain no relevant traffic.
- Historical frame counts sometimes differ from the current reconstruction.
- CRC and decryption checks share local helper implementations and therefore are not an independent end-to-end cryptographic validation.
- The exact meaning of the three-byte F2 stop/standby payload has not been fully established.
- No separate, independently verified standby write has been reconstructed from the available captures.
- Some timing behavior and acknowledgement intervals remain under investigation.
- A zero-valued LED response alone does not prove that the drive is in standby.
- The state after certain manual Control Unit disconnect scenarios remains unresolved.

The source code and documentation intentionally exclude real device MAC addresses, QR contents, cryptographic keys and captured plaintext payloads.

## Safety rules

1. **Only test on a secured workshop setup.** The drive must not be mounted on a wheelchair. Keep the physical power switch and disconnectable cables within reach.
2. **The short-stop command is not an emergency stop.** Never assume that a command was executed merely because the app requested it.
3. **Do not publish device secrets.** Never put real MAC addresses, QR contents, keys or captured plaintext device data in issues, pull requests, logs or public documentation.
4. **Device setup may require scanning both QR codes again.** Older PIN-protected data is not migrated by the current setup flow.
5. **The app can change device behavior.** Profile changes, drive parameters and stop commands can affect how the drive behaves. Changes to the active profile may overwrite settings configured by another app.
6. **Do not treat untested features as device-validated.** In particular, signal quality display and signal monitoring have not been verified on the actual device.

The firmware's reported behavior or any observed automatic stop must not be treated as independently verified protection.

## Project structure

The Android application is located in `androidApp/`:

```text
androidApp/
├── app/
│   ├── src/main/
│   │   ├── java/com/wheelchairdrivecontroller/
│   │   │   ├── MainActivity.kt
│   │   │   ├── ble/
│   │   │   │   ├── SmoovBleController.java
│   │   │   │   ├── SmoovControlUnitSession.java
│   │   │   │   ├── SmoovKeyStore.java
│   │   │   │   ├── SmoovClassicController.java
│   │   │   │   └── ...
│   │   │   └── crypto/
│   │   │       ├── SmoovPacketBuilder.java
│   │   │       ├── SmoovEncryptor.java
│   │   │       ├── SmoovDecryptor.java
│   │   │       ├── SmoovKeyDerivation.java
│   │   │       └── SmoovProtocol.java
│   │   ├── res/
│   │   └── AndroidManifest.xml
│   ├── build.gradle.kts
│   └── ...
├── gradle/libs.versions.toml
├── settings.gradle.kts
└── README.md
```

## Dependencies

The project uses, among others:

- Android Gradle Plugin and Kotlin
- AndroidX AppCompat, Core KTX, Activity KTX and ConstraintLayout
- Material Components
- AndroidX Security Crypto for encrypted preferences
- ZXing Android Embedded for QR scanning
- JUnit, Robolectric and Mockito for unit tests
- Espresso for instrumented tests

Exact dependency versions are maintained in `gradle/libs.versions.toml`.

## Contributing and responsible use

This is a personal, non-commercial research project. Contributions, code review and technical discussion are welcome, but please do not submit device secrets, private captures or identifying information.

- Research and learning: welcome.
- Testing on devices you own or are explicitly authorized to use: only with appropriate precautions.
- Testing on someone else's device without permission: not permitted.
- Commercial use: not authorized by the project maintainer.

## Disclaimer

The software is provided **"as is"**, without warranty of any kind. The developer accepts no responsibility for damage, injury, loss of data or unintended device behavior. You are responsible for complying with applicable laws, manufacturer terms and insurance requirements.

**Use at your own risk. This project is not a medical device, is not safety-certified and must not be relied upon for safe wheelchair operation.**

---

## Deutsche Kurzbeschreibung

WheelchairDriveController ist eine experimentelle Open-Source-Android-App zur Kommunikation mit dem **Alber SMOOV One** über Bluetooth Low Energy (BLE/GATT). Das unabhängige Hobby- und Reverse-Engineering-Projekt untersucht eine alternative Software-Bedienoberfläche mit Einrichtung, manueller Steuerung, Konfiguration und Diagnose.

Die App ist nicht sicherheitszertifiziert und kein Ersatz für die Original-Fernbedienung oder Sicherheitseinrichtungen. Der Kurzstopp ist kein Not-Aus. Tests dürfen ausschließlich an einem gesicherten Werkstattaufbau erfolgen – niemals mit montiertem Antrieb am Rollstuhl oder mit einer Person im Rollstuhl.

Eine fertige APK wird nicht bereitgestellt. Interessierte müssen den Quellcode selbst prüfen und die App mit Android Studio bzw. Gradle bauen. Die englische Dokumentation oben enthält Funktionsumfang, Voraussetzungen, Build-Anleitung und technische Hinweise.

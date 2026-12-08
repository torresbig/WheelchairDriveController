# SMOOV Control

Android app source for a personal SMOOV One controller project.

The repository contains the Android Studio project under `SmoovController_app/`.
Local captures, device-specific analysis helpers, private notes, generated files,
and third-party reference material are intentionally excluded.

When no complete device setup is saved, the app searches for nearby SMOOV
power units. Confirm the first device as soon as it is found; if more devices
appear before confirmation, select the intended drive. Scan the drive QR code
and then the control unit QR code. The app searches for the control endpoint
in the background and connects automatically when one is found. If more than
one appears during the short discovery window, select the intended endpoint.
Keep other SMOOV devices out of range: another device may advertise after the
window. The app opens the cockpit
once the control session is ready. Both addresses are saved encrypted after the
control endpoint probe succeeds. Setup can be cancelled and started again from the settings;
the other controls remain inaccessible during setup. The device selection is replaced only after a successful new probe, but a new
pairing can affect the previous pairing even if setup is not completed. Bluetooth
permissions are required, and Android 6–11 also requires location permission
for BLE scanning. Search can be repeated from the connection menu. PIN protection
is temporarily disabled. Older PIN-protected data is left untouched but is not
migrated; scan both QR codes again and previously saved profiles are unavailable.

The settings include the light, charging LEDs, buzzer, mounting side and
standby/shutdown times. The bottom navigation separates the cockpit, settings
and connection/diagnostics; it is unavailable while setup is open. Device changes
are read back. Queued profile, buzzer, mounting-side and timer writes are
discarded before GATT start after a timeout, loss of the confirmed session or
any observed mode change. Queued LED writes are discarded after a timeout or
connection loss without requiring standby.
An already started write cannot be recalled. Personal details are stored locally
in encrypted device storage without a PIN.
The speed display can be switched between km/h and mph. Profile changes remain
unavailable when the target profile's complete parameters are unknown.
While the app is in the foreground, the battery is refreshed approximately
once per minute. A missing, rejected or mismatched response is not shown as a
new measurement; an old reading is marked unavailable.
In confirmed standby, the active profile's speed step, acceleration and
Soft/Sport performance can be edited after a fresh read; MY also allows the
support level to be edited. A cutoff-angle change requires a Soft/Sport choice,
and performance changes require a separate warning confirmation. Unsupported
Sport combinations are rejected rather than guessed.
German and English can be selected in app settings. Changing language recreates
the screen and disconnects the device after confirmation; some technical
messages remain in German. Profile data is refreshed approximately once per
minute in the foreground and marked stale when no fresh reading arrives.
Complete validated profile parameters read from the drive are saved separately
for each SMOOV and profile in encrypted device storage, and restored
when reconnecting. Switching requires confirmed standby, a saved target
snapshot and the same maximum speed as the current profile. The app can only
read the active profile; a profile that has never been observed remains
unavailable. The saved parameters may overwrite subsequent changes made by
another app, so the switch requires confirmation. After a write, the app verifies
the profile and all parameters; on failure the device state may need checking.

The user confirmed that the existing driving commands work as intended. The
new automatic setup and reconnect recovery have not yet been tested on the
device. Test only with the drive secured off the wheelchair and accessible
physical shutdown paths. The short stop is not an emergency stop.

## Build and test

Open `SmoovController_app/` as an existing project in Android Studio and let
Gradle sync. If the copied project contains a `local.properties` file with an
SDK path from another computer, delete that file in the copy and configure the
local Android SDK in Android Studio; the file is machine-specific. Use the
project's Gradle wrapper.

From `SmoovController_app/`:

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

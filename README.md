# SMOOV Control

Android app source for a personal SMOOV One controller project.

The repository contains the Android Studio project under `SmoovController_app/`.
Local captures, device-specific analysis helpers, private notes, generated files,
and third-party reference material are intentionally excluded.

After PIN setup, the app searches for nearby SMOOV power units when no device
is saved. Confirm the device, connect and scan its QR code. After the control
unit key is accepted, the app searches for the control endpoint; confirm or
select it. Both addresses are saved with the PIN-protected setup after the
control endpoint probe succeeds. Selecting a different power unit requires
confirmation; the previously selected setup remains saved until the new probe
succeeds. Bluetooth
permissions are required, and Android 6–11 also requires location permission
for BLE scanning. Search can be repeated from the connection menu.

The settings include the light, charging LEDs, buzzer, mounting side and
standby/shutdown times. Device changes are read back; they have not been tested
on the device. Queued profile, buzzer, mounting-side and timer writes are
discarded before GATT start after a timeout, loss of the confirmed session or
any observed mode change. Queued LED writes are discarded after a timeout or
connection loss without requiring standby.
An already started write cannot be recalled. Personal details are stored locally
in the PIN-protected vault.
The speed display can be switched between km/h and mph. Profile changes remain
unavailable when the target profile's complete parameters are unknown.
In confirmed standby, the active profile's speed step, acceleration and cutoff
angle can be edited after a fresh read; MY also allows the support level to be
edited. Higher cutoff values require a separate warning confirmation.
The settings redesign is incomplete: language selection, profile switching
with known target parameters, and further performance settings are not yet
available.

The cockpit and setup are still under development and have not been tested on
the device. Test only with the drive secured off the wheelchair and accessible
physical shutdown paths. The short stop is not an emergency stop.

## Build and test

From `SmoovController_app/`:

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

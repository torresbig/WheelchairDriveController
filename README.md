# SMOOV Control

Android app source for a personal SMOOV One controller project.

The repository contains the Android Studio project under `SmoovController_app/`.
Local captures, device-specific analysis helpers, private notes, generated files,
and third-party reference material are intentionally excluded.

To configure device addresses locally, create
`SmoovController_app/smoov.properties` with `smoov.powerUnitMac` and
`smoov.controlUnitMac` entries. Use the actual addresses for your own hardware;
the file is ignored by Git and must not be committed. Without it, the app still
builds, but the control-endpoint connection requires local configuration.

## Build and test

From `SmoovController_app/`:

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

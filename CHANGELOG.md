# Changelog

## Receiver 1.1.0: optional AirPlay mode, Miracast feasibility (phone app, iOS app and protocol unchanged)

### New files
- `android/airplay/`: new GPL-3.0 module: `build.gradle.kts`, `LICENSE`, `THIRD_PARTY.md`, `fetch-third-party.sh`, `consumer-rules.pro`,
  `src/main/AndroidManifest.xml`, `src/main/cpp/**` (android-airplay-server native bridge + UxPlay patches, unmodified),
  `src/main/kotlin/io/github/jqssun/airplay/**` (upstream bridge/renderer/discovery, unmodified; `viewmodel/AudioDebug.kt` extracted),
  `src/main/kotlin/com/mirrorflow/airplay/AirPlayEngine.kt`, `AirPlayService.kt`
- `android/receiver/src/main/kotlin/com/mirrorflow/receiver/ext/ReceiverExtensions.kt`: optional-mode interface
- `android/receiver/src/main/kotlin/com/mirrorflow/receiver/ui/ReceiverModes.kt`: AirPlay/Miracast cards, screens, PIN and session-switch dialogs
- `android/receiver/src/standard/.../ext/ExtensionsInstaller.kt` (no-op) and `android/receiver/src/airplay/.../ext/ExtensionsInstaller.kt` (AirPlay glue)
- `MIRACAST_FEASIBILITY.md`, `CHANGELOG.md`

### Modified files (additive)
- `android/settings.gradle.kts`: include `:airplay`
- `android/receiver/build.gradle.kts`: `standard` / `airplay` flavours, NDK version for stripping, version 1.1.0
- `Store.kt`: new AirPlay settings fields with defaults (existing settings load unchanged)
- `ReceiverHub.kt`: `Mode.AirPlay`, session switching, disconnects AirPlay when a MirrorFlow session takes over
- `ReceiverService.kt`: install extensions on app start; apply AirPlay auto-start; boot handling for AirPlay
- `ui/MainActivity.kt`: two new screens and routes, AirPlay playback mode, PIN and switch dialogs, Exit also stops AirPlay
- `ui/HomeScreen.kt`: QR 280→230 dp to make room for the two mode cards
- `ui/ManageScreens.kt`: AirPlay section in Settings; four helpers made `internal` for reuse
- `README.md`, `.gitignore`

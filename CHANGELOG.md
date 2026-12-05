# Changelog

## Receiver 1.1.2: TV home screen layout fix, VPN-proof portal check
- `ui/HomeScreen.kt`: the home screen now fits 960x540 dp (1080p TV). Instructions and network status are one line each, the PIN is slightly smaller, the QR sizes itself to the space left, and mode cards no longer collapse. Same design.
- `ui/ReceiverModes.kt`: compact AirPlay/Miracast cards (title + status line).
- `ReceiverHub.kt`: the portal self-check is bound to the LAN network (a VPN on the TV no longer routes it into the tunnel) with a loopback fallback, so a VPN no longer falsely reports "portal isn't answering".
- `src/test/.../HomeScreenshotTest.kt`: renders the home screen at TV size (build/screenshots).

## Receiver 1.1.1: bug fixes (QR browser connect, Settings remote focus, mirroring overlay remote control)

### Bug 1: QR browser connect
- `protocol/.../Pairing.kt`: `toUri(browser)` puts the pairing parameters in the query string (some scanners and browsers drop `#fragments`) and has an app-only `mirrorflow://` form. Old fragment codes still parse (test added).
- `receiver/.../ReceiverHub.kt`: `PortalStatus` + `checkPortal()` (GET `/healthz` on the TV's own LAN IP). The QR is a web link only when the portal is verified and turned on.
- `receiver/.../ReceiverService.kt`: records portal start errors and runs the check at start and on network change.
- `receiver/.../PortalServer.kt`: `/healthz`; PIN login for a manually typed address.
- `receiver/src/main/assets/portal.html`: reads query or fragment; PIN entry when no or used code.
- `receiver/.../ui/HomeScreen.kt`: portal status line (manual URL, or the reason it's unavailable) and a **New code** button.

### Bug 2: Settings focus trapped in Receiver Name
- `receiver/.../ui/ManageScreens.kt`: new `TvTextField` (focusable control, OK to edit, Done saves, Up/Down leaves, Back cancels, focus restored); used for Receiver Name.
- `receiver/.../ui/ReceiverModes.kt`: same field for the AirPlay name.

### Bug 3: Mirroring overlay not navigable
- `receiver/.../ui/PlaybackScreens.kt` (mirroring + Media Cast) and `ui/ReceiverModes.kt` (AirPlay): focus moves into the overlay only when it opens (not on every key press); the hidden full-screen layer can't steal focus while the overlay is shown; Back toggles the overlay instead of leaving the screen.
- `design/.../Components.kt`: `FlowChip` focus now scales up with a thicker border, distinct from "selected".

### Tests
- `receiver/src/test/.../TvRemoteNavigationTest.kt` (Robolectric + Compose): 6 D-pad tests; 4 fail on 1.1.0, all pass on 1.1.1.
- `receiver/build.gradle.kts`: test-only dependencies; version 1.1.1 (code 3).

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

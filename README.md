# MirrorFlow: screen mirroring and casting to Android TV

MirrorFlow mirrors Android phones and tablets, and broadcasts iPhones and iPads, to Android TV / Google TV devices (tuned for **NVIDIA Shield TV Pro** and **MINIX U8K Ultra**). It also casts photos, video and music, shares files, and has a browser upload portal. It works only on your local network: no cloud, no accounts, no telemetry.

| Component | Folder | Tech |
|---|---|---|
| **MirrorFlow Receiver** (Android TV APK) | `android/receiver` | Kotlin, Compose (10-foot UI), MediaCodec hardware decode, Media3/ExoPlayer, NanoHTTPD portal, NSD |
| **MirrorFlow Mobile** (Android phone/tablet APK) | `android/sender` | Kotlin, Compose, MediaProjection + foreground service, MediaCodec hardware encode, AudioPlaybackCapture, CameraX + ZXing |
| **MirrorFlow for iOS** + Broadcast Upload Extension | `ios/` | Swift, SwiftUI, ReplayKit, VideoToolbox, AVAudioConverter, Network.framework |
| Shared protocol | `android/protocol`, `ios/Shared` | TLS 1.2/1.3 with certificate pinning, binary framing, JSON control. See [PROTOCOL.md](PROTOCOL.md) |
| Shared design system | `android/design`, `ios/MirrorFlow/Theme.swift` | "Midnight Flow + Spectrum" |

---

## What works, and the honest limits

| Feature | Android sender | iOS sender | Notes |
|---|---|---|---|
| Live screen mirroring | ✅ MediaProjection (system consent dialog every time) | ✅ ReplayKit broadcast (started by the user from the picker or Control Center) | iOS does not let an app start screen capture from its own button. This is enforced by iOS. |
| Video codec | H.264 (HEVC optional when every TV decodes it) | H.264 | Hardware encode and decode on both ends |
| Resolution | 720p / 1080p / 1440p (encoder permitting) | 720p / 1080p | **No 4K live mirroring.** Phone encoders plus Wi-Fi can't sustain it at low latency. 4K is supported for **Media Cast** where the file and TV support it. |
| Audio while mirroring | ✅ Android 10+ (media/game audio; apps can opt out; calls never captured) | ✅ App audio (mic never captured) | |
| Rotation | ✅ re-encodes at the new size | ✅ TV rotates the picture | |
| Media Cast (photos/video/music, playlist, seek, volume, next/prev, fit/fill, slideshow) | ✅ TV streams directly from the phone (HTTP range requests) | ✅ same, while the app is in the foreground | iOS suspends background servers. For long videos keep the app open, or use File Share to copy the file to the TV. |
| File Share | ✅ | ✅ | Stored in the TV's *Received files* (play, save to Downloads, delete) |
| Browser portal | Any phone camera → scan QR → upload files and control playback | | **Not screen mirroring.** Browsers can't capture a phone screen. |
| DRM apps (Netflix, Disney+, …) | Black | Black | Enforced by Android/iOS. Use the app's own cast button. |
| Native AirPlay receiver (no app on the iPhone) | n/a | ✅ in the **"airplay" receiver build** (UxPlay, GPL-3.0) | Optional mode, see *Optional receiver modes* below. Not tested on hardware yet. |
| Samsung Smart View / Miracast receiver | ✗ | n/a | Not possible as an app on these boxes; see [MIRACAST_FEASIBILITY.md](MIRACAST_FEASIBILITY.md) |
| Google Cast receiver | ✗ | ✗ | MirrorFlow is not a Chromecast receiver (the Shield has Google Cast built in). |
| Multiple TVs | ✅ Mirror to several TVs at once; cast to a selected one | One TV per broadcast | |
| Internet / remote casting | Not included | Not included | LAN only by design. Remote casting would be a separate, opt-in feature. |

### Transport: why direct TLS + hardware codecs instead of WebRTC

The brief suggested WebRTC. I chose a different transport on purpose; the brief allowed this for iOS ("or a compatible secure real-time transport"). I applied the same choice to Android so both senders use one protocol.

* **Latency on a LAN.** The receiver feeds the H.264/HEVC stream straight into the TV's hardware decoder with **no jitter buffer**. WebRTC's receive pipeline adds a jitter buffer and frame pacing. That design suits the internet, not a living room.
* **iOS extension memory cap.** Broadcast Upload Extensions are killed at about 50 MB. A full WebRTC stack inside the extension is a known source of crashes. VideoToolbox plus Network.framework stays far below the cap.
* **No STUN/TURN/ICE** is needed on a single network, so there are fewer things to fail on mesh routers and guest networks.
* **Security is equivalent or stronger for this use:** TLS 1.2/1.3 pinned to the receiver's certificate fingerprint (from the QR code or a compared security code), plus PIN/QR pairing and approval on the TV.
* **What you give up:** WebRTC's NAT traversal and congestion controller. Both senders implement their own AIMD bitrate control (cut on queue build-up or rising RTT, recover slowly), plus frame dropping to the next key frame.

If you later want internet casting, add WebRTC as a separate optional transport. The control protocol has room for it.

---

## Building the Android apps (receiver and phone)

**Requirements:** JDK 17+ and the Android SDK (platform 35, build-tools 35). Android Studio Ladybug or newer works too: open the `android/` folder.

```bash
cd android
echo "sdk.dir=$HOME/Android/Sdk" > local.properties     # path to your SDK (Android Studio writes this for you)
./gradlew :protocol:test                                  # protocol + TLS + iOS-interop tests
./airplay/fetch-third-party.sh                            # only needed for the "airplay" receiver flavour
./gradlew assembleDebug                                   # debug APKs (both receiver flavours + phone)
./gradlew assembleRelease                                 # R8-minified release APKs
./gradlew :receiver:assembleStandardRelease               # receiver without AirPlay (no GPL code, no NDK needed)
```

Outputs:

| APK | Path | Package |
|---|---|---|
| TV receiver, standard (release) | `receiver/build/outputs/apk/standard/release/receiver-standard-release.apk` | `com.mirrorflow.tv` |
| TV receiver **with AirPlay** (release) | `receiver/build/outputs/apk/airplay/release/receiver-airplay-release.apk` | `com.mirrorflow.tv` |
| Debug builds | `receiver/build/outputs/apk/<flavour>/debug/…` | `com.mirrorflow.tv.debug` |

Both receiver flavours use the same package name, so either one updates the other in place, with settings, history and trusted devices kept. The AirPlay flavour needs the **Android NDK r27** and **CMake 3.22.1** (`sdkmanager "ndk;27.2.12479018" "cmake;3.22.1"`), plus the sources from `fetch-third-party.sh`.
| Phone (debug) | `sender/build/outputs/apk/debug/sender-debug.apk` | `com.mirrorflow.mobile.debug` |
| Phone (release) | `sender/build/outputs/apk/release/sender-release.apk` | `com.mirrorflow.mobile` |

**Release signing.** Without a keystore, release builds are signed with the debug key, so they install fine for personal use. For your own key:

```bash
keytool -genkeypair -v -keystore mirrorflow.jks -alias mirrorflow -keyalg RSA -keysize 4096 -validity 10000
cat > android/keystore.properties <<EOF
storeFile=../mirrorflow.jks
storePassword=…
keyAlias=mirrorflow
keyPassword=…
EOF
./gradlew assembleRelease
```

### Installing on NVIDIA Shield TV Pro / MINIX U8K Ultra

1. On the TV box: **Settings → Device Preferences → About**, then click **Build** 7 times. Under **Developer options**, turn on **Network debugging** (Shield) or **USB/ADB debugging** (MINIX).
2. From a computer on the same network:
   ```bash
   adb connect <tv-ip>:5555
   adb install -r receiver-release.apk
   ```
   You can also copy the APK to a USB stick and open it with a file manager such as *Files by Google* or *X-plore* (allow "Install unknown apps" for that file manager).
3. Open **MirrorFlow Receiver** from the apps row. It shows a QR code, the PIN, the security code and the network status.
4. Optional, in Receiver **Settings**:
   * **Start receiver at boot.**
   * **Display over other apps.** Lets the receiver come to the front when a phone connects while you're in another app. If the TV has no settings screen for it, run `adb shell appops set com.mirrorflow.tv SYSTEM_ALERT_WINDOW allow`.

Install `sender-release.apk` on the phone (e.g. Galaxy S24 Ultra) and allow installs from your browser or file manager.

---

## Optional receiver modes: AirPlay and Miracast

### AirPlay (Apple Screen Mirroring), "airplay" receiver build

iPhone and iPad mirror **with no MirrorFlow app**: *Control Centre → Screen Mirroring → MirrorFlow*. The engine is **UxPlay** in its Android port **android-airplay-server** (both GPL-3.0). It runs as its own `AirPlayService`, separate from MirrorFlow's receiver, and decodes H.264/HEVC on the TV's hardware decoder. Audio (AAC-ELD, AAC-LC, ALAC) plays through Oboe.

* **Turn it on:** Receiver → home screen *AirPlay* card (or Settings → *AirPlay*) → **Turn on AirPlay**. Options: AirPlay name, **Require PIN** (the TV shows a 4-digit code), start automatically (with MirrorFlow and at boot), resolution (720p / 1080p / 4K / TV native), 30/60 fps, HEVC auto/off/on, AirPlay audio (music) on/off.
* **Screens:** the AirPlay screen shows readiness, discovery state, the connected device, Start / Stop / Restart / Disconnect, diagnostics (network, VPN, port 7000, mDNS records, decoders, a **Test discovery** self-check) and the AirPlay log.
* **One session at a time:** if an iPhone starts AirPlay while a MirrorFlow session is on screen, the TV asks **Switch to AirPlay / Keep current** (30 s, keeps the current session if nobody answers). A MirrorFlow connection that's approved while AirPlay is showing disconnects the Apple device. Media Cast, file sharing and the browser portal keep working throughout.
* **Turning AirPlay off** stops its service and removes its network announcements. Nothing stays running. *Exit* on the home screen stops both receivers.
* **Licence:** the AirPlay build is GPL-3.0 when you distribute it. See [android/airplay/THIRD_PARTY.md](android/airplay/THIRD_PARTY.md). The *standard* build stays free of GPL code.

**AirPlay test on iPhone/iPad** (do this on both boxes):
1. Install `receiver-airplay-release.apk`, open MirrorFlow, then **AirPlay → Turn on AirPlay**. The card should read **Ready**, and **Test discovery** should report "OK".
2. iPhone on the same Wi-Fi: **Control Centre → Screen Mirroring**. "<receiver name>" should appear within a few seconds.
3. Select it. The TV goes full screen. Check portrait and landscape, video in Photos, sound from YouTube or Music, and the iPhone volume buttons.
4. **Stop Mirroring** on the iPhone: the TV returns to the home screen.
5. Turn on **Require PIN**, then reconnect: a 4-digit PIN appears on the TV; enter it on the iPhone.
6. Reconnection: start mirroring, then turn Wi-Fi off and on on the iPhone (or change the TV's network). The receiver re-announces itself; reconnect from Control Centre.
7. iPad: repeat steps 2–4. Music only: AirPlay a song from Apple Music. The TV shows "AirPlay audio".
8. Conflict: start MirrorFlow mirroring from the phone, then AirPlay from the iPhone. The TV should ask *Switch / Keep current*.

### Miracast / Samsung Smart View: not possible as an app

A Smart View receiver must advertise itself through a Wi-Fi Direct *Wi-Fi Display* element. On Android only system apps signed by the device maker can do that (`CONFIGURE_WIFI_DISPLAY`). I stopped at the feasibility stage as you asked. The full report is in [MIRACAST_FEASIBILITY.md](MIRACAST_FEASIBILITY.md). The home screen *Miracast* card opens a screen that explains this and checks the actual box.

**Smart View check on the Galaxy S24 Ultra:** Quick panel → Smart View. MirrorFlow is **expected not to appear**. On the TV, open the *Miracast* card: it should report Wi-Fi Direct support and "Wi-Fi Display permission: Not granted (system apps only)". To mirror the S24 Ultra, use the MirrorFlow Android app or Google Cast on the Shield.

### Compatibility results for these two features

| | MINIX U8K Ultra (Android 11, 32-bit) | NVIDIA Shield TV Pro (Android TV 11, 64-bit) |
|---|---|---|
| AirPlay native library | Built for **armeabi-v7a** ✅ | Built for **arm64-v8a** ✅ |
| AirPlay on real hardware | ⚠️ **Not tested.** No device was available here | ⚠️ **Not tested** |
| Miracast / Smart View | ❌ Not possible as an app (see report) | ❌ Not possible as an app; no built-in Miracast (Google Cast instead) |

## Building the iOS app

**Requirements:** a Mac with **Xcode 15+**, **XcodeGen** (`brew install xcodegen`), a real iPhone or iPad on **iOS 16+** (ReplayKit broadcasting does not run in the Simulator), and an **Apple Developer account**.

> **Signing requirements.** The app and its Broadcast Upload Extension must share an **App Group** so the extension can read the paired TV session. Both targets need that capability on your team's provisioning profiles. A paid Apple Developer Program membership is the reliable route. Free "Personal Team" signing has restrictions on capabilities and its builds expire after 7 days, so it may not work for this project.

1. Choose your identifiers (replace `com.yourname`):
   * App bundle ID: `com.yourname.mirrorflow` (in `project.yml`, target `MirrorFlow`)
   * Extension bundle ID: **must be** `<app bundle ID>.BroadcastUpload` (the app looks it up by that name)
   * App Group: `group.com.yourname.mirrorflow`. Change it in **four places**: `project.yml` (twice), `ios/Shared/SharedStore.swift` (`appGroup`), and both `.entitlements` files.
2. Put your Team ID in `project.yml` → `DEVELOPMENT_TEAM`.
3. Generate and open:
   ```bash
   cd ios
   xcodegen generate
   open MirrorFlow.xcodeproj
   ```
4. Select the **MirrorFlow** scheme and your device, then Run. On first launch, allow **Local Network** access; MirrorFlow needs it to find and reach the TV.
5. Mirroring: connect to a TV in the app (QR, Nearby or IP + PIN), open **Screen Mirror**, tap **Start mirroring**, choose **MirrorFlow** and tap **Start Broadcast**. You can also use Control Center: long-press Screen Recording → MirrorFlow.
6. Archive for TestFlight or Ad Hoc: **Product → Archive** with the Release configuration. Both targets must be signed with the same team.

---

## Using MirrorFlow

1. Open **MirrorFlow Receiver** on the TV.
2. On the phone, tap **Scan QR**, or **Connect to TV** → pick the TV → check that the **security code** matches the one on the TV → enter the **PIN**.
3. Accept on the TV with the remote: **Allow** (this session) or **Always allow** (trusted; no PIN next time, revocable under **History**).
4. Choose **Screen Mirror**, **Media Cast** or **File Share**.
5. On the TV during playback: **OK** shows the overlay (stats, Fit/Fill/Stretch, Disconnect). During Media Cast, **OK** plays or pauses, **Left/Right** seek ±10 s (or change photo), and **Back** shows the overlay and then stops.

No app on the phone? Scan the TV's QR code with the camera. The browser opens the upload portal; accept it on the TV, then send photos, videos or files.

### Security model

* Every control, mirror and audio byte goes over **TLS pinned to the TV's certificate**. The QR code carries the fingerprint, and PIN pairing shows a comparable security code.
* QR tokens are **single-use** and expire after 5 minutes. PINs rotate after use, every 10 minutes, and after 5 wrong tries (30 s lockout).
* **Every new device must be approved on the TV.** *Ask every time* and **Privacy mode** (hides codes, always asks, disables the portal) are optional.
* Trusted-device tokens are stored on the TV only as hashes. **Reset receiver identity** revokes every device.
* Media Cast URLs and the browser portal use **plain HTTP with random per-session tokens** and serve only the paired address or private-network clients. Browsers reject self-signed HTTPS with full-page warnings, so the portal protects against other LAN clients, not against someone sniffing your Wi-Fi.
* Nothing is recorded or stored except files you explicitly send. There's no analytics.

---

## Tests and verification status

| Check | Status |
|---|---|
| Protocol unit tests: framing, JSON, QR payload, PIN lockout, single-use QR tokens, **real TLS handshake with pinning accept/reject** | ✅ 6/6 pass |
| **Interop test:** frames and JSON produced by the iOS Swift encoder decode in the Kotlin receiver | ✅ pass |
| Android receiver and phone apps compile (debug and R8 release) | ✅ |
| Receiver "standard" and "airplay" flavours compile (debug + R8 release); AirPlay native library built for arm64-v8a and armeabi-v7a; all 21 native→Kotlin callbacks survive R8 | ✅ |
| AirPlay mirroring with a real iPhone/iPad | ⚠️ Not tested here (no Apple device or TV box available) |
| Swift sources parse-checked with the Swift 6 toolchain; Swift QR parser verified against the Kotlin QR format | ✅ |
| Full iOS build (UIKit/ReplayKit/VideoToolbox type-check) | ⚠️ Needs Xcode on a Mac; not compiled here |
| On real hardware: Shield TV Pro, MINIX U8K Ultra, phones, iPhone | ⚠️ **Not yet tested.** Run the checklist below. |

### Hardware test checklist

- [ ] Receiver launches from the TV home screen; QR, PIN, IP and "Ready to connect" are shown; the remote can reach every button.
- [ ] Phone finds the TV under Nearby (mDNS). QR pairing → approve → connected. PIN pairing with matching security code.
- [ ] Mirroring portrait and landscape; rotation mid-stream; audio from YouTube/Spotify; latency feels under ~150 ms in Smooth mode.
- [ ] Walk away from the router: bitrate adapts, picture recovers after freezes, no permanent corruption.
- [ ] Toggle Wi-Fi off and on during mirroring: the sender reconnects without a new prompt (resume token).
- [ ] Media Cast: 4K HEVC MP4, 1080p H.264 MKV, MP3/FLAC, a photo slideshow; seek, volume, next/prev, fit/fill.
- [ ] File Share and the browser portal: upload, cancel mid-way, play on arrival, Save to Downloads.
- [ ] iOS: broadcast from the picker and from Control Center; rotation; app audio; stopping from the red status pill.
- [ ] *Always allow* → reconnect without PIN → revoke in History → reconnect asks for the PIN again.
- [ ] Privacy mode hides codes and blocks the portal.

**If the TV shows corruption or a green picture** with a particular phone, turn off *Low-latency decoding* in the receiver settings. Some Amlogic firmware handles the low-latency hint poorly.

---

## Troubleshooting

| Symptom | Fix |
|---|---|
| TV not in Nearby | Same network and band? Disable "AP/client isolation" or "multicast filtering" on the router, or use the QR code or IP. Mesh and guest networks often block mDNS. |
| "Couldn't reach the TV" | VPN on the phone (allow LAN access), different subnet (e.g. 2.4 GHz vs. 5 GHz on some routers), receiver not open. Run **Diagnostics** in the app. |
| iPhone can't find or reach the TV | Settings → Privacy & Security → **Local Network** → MirrorFlow on. |
| Stutters | Use **Smooth** quality, 5 GHz Wi-Fi, or Ethernet on the TV (both boxes have gigabit Ethernet). |
| Black picture | The app shown on the phone is DRM-protected. |
| No audio (Android) | Needs Android 10+ and the *Phone audio* permission. Some apps block capture. |
| Receiver doesn't pop up when a phone connects | Allow *Display over other apps* (see above), or keep the receiver open. |

## Project layout

```
android/
  protocol/   Kotlin/JVM: framing, messages, pairing, TLS pinning (+ tests)
  design/     Compose design system (Midnight Flow + Spectrum)
  receiver/   Android TV app
  sender/     Android phone/tablet app
  airplay/    Optional AirPlay receiver module (GPL-3.0): UxPlay native engine + AirPlayEngine/AirPlayService
  receiver/src/standard, receiver/src/airplay   flavour glue (no AirPlay / AirPlay)
ios/
  project.yml XcodeGen spec (app + Broadcast Upload Extension, App Group)
  Shared/     Protocol, TLS connection, App Group store (used by both targets)
  MirrorFlow/ SwiftUI app
  BroadcastUpload/ ReplayKit SampleHandler, VideoToolbox H.264, AAC
PROTOCOL.md
```

## Future-proofing notes

* **Android 15+ boot start:** MirrorFlow's own `ReceiverService` declares `connectedDevice|mediaPlayback`; Android 15 forbids starting `mediaPlayback` services from boot. This doesn't affect your Android 11 boxes. AirPlay already uses `connectedDevice` only.

* **Android 16+ "local network" permission:** when you raise `targetSdk` past 35, add the new runtime permission request in both Android apps.
* **Google TV Streamer (Android 14):** foreground service types are already declared (`connectedDevice|mediaPlayback`).

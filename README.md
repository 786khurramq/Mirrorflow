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
| AirPlay / Google Cast receiver | ✗ | ✗ | MirrorFlow is **not** an AirPlay or Chromecast receiver and doesn't claim to be. |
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
./gradlew assembleDebug                                   # debug APKs
./gradlew assembleRelease                                 # R8-minified release APKs
```

Outputs:

| APK | Path | Package |
|---|---|---|
| TV receiver (debug) | `receiver/build/outputs/apk/debug/receiver-debug.apk` | `com.mirrorflow.tv.debug` |
| TV receiver (release) | `receiver/build/outputs/apk/release/receiver-release.apk` | `com.mirrorflow.tv` |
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
ios/
  project.yml XcodeGen spec (app + Broadcast Upload Extension, App Group)
  Shared/     Protocol, TLS connection, App Group store (used by both targets)
  MirrorFlow/ SwiftUI app
  BroadcastUpload/ ReplayKit SampleHandler, VideoToolbox H.264, AAC
PROTOCOL.md
```

## Future-proofing notes

* **Android 16+ "local network" permission:** when you raise `targetSdk` past 35, add the new runtime permission request in both Android apps.
* **Google TV Streamer (Android 14):** foreground service types are already declared (`connectedDevice|mediaPlayback`).

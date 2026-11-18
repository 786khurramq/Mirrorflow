# AirPlay module: third-party code and licensing

The `:airplay` module adds an AirPlay (Apple Screen Mirroring) receiver to the **"airplay" flavour** of MirrorFlow Receiver.
The **"standard" flavour does not include this module or any code listed here.**

## Components

| Component | Version / commit | Licence | How it is used | Source |
|---|---|---|---|---|
| **android-airplay-server** (JNI bridge, dnssd shim, native audio engine, Kotlin `bridge/`, `renderer/`, `discovery/NsdServiceManager`) | `a46cca0a6a1274e9e33c0e750f0f1c1eb1d881ea` | **GPL-3.0-only** | Copied into `src/main/cpp/*.c/*.cpp/*.h`, `src/main/cpp/cmake`, `src/main/cpp/patches`, `src/main/kotlin/io/github/jqssun/airplay/**` | https://github.com/jqssun/android-airplay-server |
| **UxPlay** (AirPlay/RAOP protocol: `lib/`) | `df67c212a433cf6dda3676dd40c097900d24e645` + 9 patches from android-airplay-server | **GPL-3.0-or-later** (files from ShairPlay/RPiPlay are LGPL-2.1+; `srp.c` MIT) | Fetched by `fetch-third-party.sh`, compiled into `libairplay_native.so` | https://github.com/FDH2/UxPlay |
| playfair (FairPlay handshake, bundled in UxPlay) | as UxPlay | GPL-3.0 | compiled in | UxPlay `lib/playfair/LICENSE.md` |
| llhttp (bundled in UxPlay) | as UxPlay | MIT | compiled in | UxPlay `lib/llhttp/LICENSE-MIT` |
| libplist | `f41b1ea67045e0c09339974d83e389972d84f166` | LGPL-2.1-or-later | compiled in (static) | https://github.com/libimobiledevice/libplist |
| OpenSSL | 3.4.4 (downloaded at build time by openssl-cmake) | Apache-2.0 | `libcrypto.so` | https://www.openssl.org |
| openssl-cmake (build scripts only) | `4edd36a8dab5f85a8f92650b5bdf6e0cab13aab8` | MIT | build only | https://github.com/viaduck/openssl-cmake |
| FFmpeg (libavcodec/libavutil, **only** ALAC + AAC decoders, no `--enable-gpl`) | `38b88335f99e76ed89ff3c93f877fdefce736c13` | LGPL-2.1-or-later | compiled in (static) | https://github.com/FFmpeg/FFmpeg |
| Oboe | 1.9.3 (Maven) | Apache-2.0 | low-latency audio output | https://github.com/google/oboe |
| DecoderSelector logic (inside android-airplay-server) | — | GPL-3.0 (derived from moonlight-android) | Kotlin | https://github.com/moonlight-stream/moonlight-android |

All licences above are compatible with GPL-3.0. OpenSSL 3.x is Apache-2.0, which GPL-3.0 accepts (OpenSSL 1.1.1 would not be).

## Changes made to third-party code

* **None to the C/C++ sources.** The native build is upstream's `CMakeLists.txt` unchanged. UxPlay gets exactly upstream's 9 patches (`src/main/cpp/patches/UxPlay`), applied by `fetch-third-party.sh` instead of a Gradle task.
* Kotlin: `bridge/`, `renderer/` (VideoRenderer, VideoPipeline, DecoderSelector, EglCore, AudioRenderer, AudioConfig) and `discovery/NsdServiceManager.kt` are copied **unmodified**. Package names are kept because the JNI symbols are bound to them.
* `viewmodel/AudioDebug.kt`: the `AudioDebug` data class extracted verbatim from upstream `viewmodel/MainViewModel.kt` (the rest of that file isn't used).
* Not used from upstream: its UI, Hilt wiring, preferences, AirPlay-video (HLS) player, DACP remote control, USB mDNS advertiser.
* New (MirrorFlow, GPL-3.0): `com/mirrorflow/airplay/AirPlayEngine.kt` and `AirPlayService.kt`, plus the receiver's `src/airplay/` flavour glue.

## What GPL-3.0 means for you

* **Personal use** (building and installing on your own MINIX/Shield) creates no obligations. The GPL's conditions apply when you **distribute** the app.
* If you **distribute the "airplay" APK** (give it to others, upload it, sell it), the whole receiver APK is a combined work under **GPL-3.0**. You must:
  1. license the receiver app (including MirrorFlow's own receiver code in that APK) under GPL-3.0;
  2. provide the **complete corresponding source**: this project, the exact third-party commits (`fetch-third-party.sh` pins them) and the build scripts, or a written offer as described in GPL-3.0 §6;
  3. keep all copyright and licence notices (`airplay/LICENSE`, this file, the components' own LICENSE/COPYING files);
  4. not add restrictions, such as DRM or terms that forbid reverse engineering, that conflict with the GPL.
* The **"standard" receiver APK, the MirrorFlow phone app and the iOS app are not affected.** They don't contain GPL code. The phone and iOS apps only talk to the TV over the network.
* **Google Play:** GPL apps are allowed. Apple does not license the AirPlay protocol, so an app store could reject or remove an AirPlay receiver. Several are published (e.g. this one on F-Droid and Google Play).

## Legal note on AirPlay

UxPlay implements AirPlay from public reverse-engineering work. It is not licensed or endorsed by Apple. It is distributed by Debian, Ubuntu, Fedora, Arch and FreeBSD. MirrorFlow does not claim Apple certification. Apple can change AirPlay in a future iOS release, which may break compatibility until UxPlay is updated. DRM-protected content (FairPlay video in Apple TV+, Netflix and other apps) is **not** decrypted and won't display.

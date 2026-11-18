# Miracast / Samsung Smart View receiver: feasibility report

**Conclusion: a genuine Samsung Smart View (Miracast) receiver can't be implemented as an installed app on the MINIX U8K Ultra or the NVIDIA Shield TV Pro without root, custom firmware or the device maker's platform signing key.** Following your instructions, I stopped at the feasibility stage. MirrorFlow shows a Miracast card and screen that explain this and run a live check on the TV. Nothing pretends to be a receiver, and no system modification was attempted.

## What Smart View needs from a receiver

1. **Discovery over Wi-Fi Direct (P2P), not over your Wi-Fi network.** The TV must include a *WFD Information Element* (device type "primary sink", session available, RTSP port 7236) in its Wi-Fi Direct probe responses. Smart View only lists devices that advertise this element. It does not look for Miracast receivers via mDNS on the LAN.
2. **Wi-Fi Direct group negotiation** (the phone and TV form a P2P group, usually with the TV as group client or owner).
3. **RTSP (TCP 7236)** capability exchange (`M1`–`M7`), then **RTP/MPEG-TS** with H.264 video and AAC/LPCM audio. Samsung devices often also expect **HDCP 2.x** for some content.

Items 2 and 3 could be written in an app. **Item 1 can't.**

## Why item 1 is blocked on Android

* The only Android API that sets the WFD information element is `WifiP2pManager.setWfdInfo(...)`. It was `@hide` until Android 10 and is `@SystemApi` from Android 11.
* Since Android 8.0 the Wi-Fi service enforces `android.permission.CONFIGURE_WIFI_DISPLAY` for it. That permission's protection level is `signature` (later `signature|knownSigner`). Only apps signed with the device's platform key, or preinstalled privileged system apps, can hold it. A sideloaded or Play-installed app is refused ("Wifi Display Permission denied for uid …").
* There is no other public route: `wpa_supplicant` (`WFD_SUBELEM_SET`) and the Wi-Fi HAL are reachable only by system processes.
* Without the element, the TV is invisible to Smart View, whatever else is implemented.

## The two devices

| | MINIX U8K Ultra | NVIDIA Shield TV Pro |
|---|---|---|
| Android | Android 11 AOSP (not Android TV), 32-bit userspace, Amlogic S928X-K | Android TV 11 |
| Wi-Fi Direct hardware | Likely (Amlogic/Wi-Fi 6 module); MirrorFlow's Miracast screen reports `FEATURE_WIFI_DIRECT` live | Yes |
| Built-in Miracast receiver | Unconfirmed; some Amlogic AOSP firmwares ship a manufacturer Miracast app. If yours does, use it. MirrorFlow can't replace it. | **No.** NVIDIA dropped Miracast and supports Google Cast (incl. screen casting) instead |
| `CONFIGURE_WIFI_DISPLAY` for MirrorFlow | Not grantable (signature permission) | Not grantable |
| Verdict | Not feasible without root or firmware | Not feasible without root or firmware |

The Miracast screen in the receiver checks Wi-Fi Direct support, the permission and system-app status on the actual box. It uses no hidden APIs and makes no changes.

## Options that would need your explicit approval (not done)

* **Root and install MirrorFlow as a privileged system app** with a permission allow-list: this requires an unlocked bootloader or root on the MINIX (voids warranty, can break OTA updates and Widevine L1). The Shield's bootloader unlock wipes the device and disables some DRM. Even then, a Miracast sink stack (P2P + RTSP + RTP/TS + optional HDCP) would be a large new component.
* **Use the box maker's own Miracast app** where it exists (MINIX firmware), outside MirrorFlow.

## What works today from a Galaxy S24 Ultra

* **MirrorFlow for Android** (already built): same Wi-Fi network, QR or PIN pairing, encrypted, hardware H.264, phone audio.
* **Google Cast** on the Shield: Google Home app → Shield → *Cast my screen*.

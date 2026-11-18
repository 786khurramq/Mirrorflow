# MirrorFlow protocol v1

One TLS connection per sender carries pairing, control, video and audio. Everything stays on the LAN.

## Ports and discovery

| What | Default | Notes |
|---|---|---|
| Control / stream (TLS 1.2+) | TCP 47800 | Falls back to a random port if busy (advertised via mDNS and QR) |
| Browser portal (HTTP) | TCP 47801 | Uploads and playback control only |
| Phone media server (HTTP) | random | Runs on the sender during Media Cast |

mDNS / DNS-SD service type `_mirrorflow._tcp` with TXT records:

| Key | Value |
|---|---|
| `v` | protocol version (`1`) |
| `id` | stable random receiver ID |
| `fp` | SHA-256 of the receiver's TLS certificate (64 hex chars) |
| `pp` | portal port |
| `md` | device model |

## Framing

All integers are big-endian.

```
u8  type
u32 payloadLength            (≤ 8 MiB)
..  payload
```

| Type | Name | Payload |
|---|---|---|
| 1 | CONTROL | UTF-8 JSON object with discriminator `"t"` |
| 2 | VIDEO_CONFIG | `u8 codec (1 H.264, 2 HEVC) · u16 width · u16 height · u16 rotation (clockwise °) · Annex-B parameter sets` |
| 3 | VIDEO_FRAME | `u64 ptsUs · u8 flags (bit0 = key frame) · Annex-B access unit` |
| 4 | AUDIO_CONFIG | `u32 sampleRate · u8 channels · AAC AudioSpecificConfig` |
| 5 | AUDIO_FRAME | `u64 ptsUs · raw AAC access unit (no ADTS)` |
| 6 / 7 | PING / PONG | `u64 opaque timestamp` (echoed back; sender computes RTT) |

Unknown frame types are skipped. Unknown JSON fields are ignored.

## Pairing and authentication

The receiver has a self-signed P-256 certificate generated on first launch. Senders never use CA validation; they **pin the certificate fingerprint**:

* **QR code**: `http://<ip>:<portalPort>/#mf=1&n=<name>&p=<port>&s=<session>&k=<token>&f=<fingerprint>&x=<expiryEpoch>`
  The fingerprint authenticates the TV. The session/token pair is random, **single-use** and expires after 5 minutes. The fragment is never sent to a server when opened in a browser. A phone camera opens this URL in the browser and gets the upload portal. The app pairs natively.
* **PIN**: 6 digits shown on the TV, rotated after use and every 10 minutes. 5 wrong attempts → 30 s lockout and a new PIN. For manual IP entry the fingerprint is learned on first connect (TOFU) and shown on both screens as a security code (`3F9A-61C2`) for the user to compare.
* **Trusted device**: if the TV user picks *Always allow*, the receiver issues a `deviceToken` (stored on the TV only as a SHA-256 hash; revocable in History).
* **Resume token**: issued in every `welcome`, valid while the device has a live session or for 10 minutes after it disconnects. Used for automatic reconnects and by the iOS broadcast extension. No new prompt.

QR and PIN pairing always require approval on the TV (Allow / Always allow / Decline, 30 s timeout).

## Control messages

Sender → receiver:

```json
{"t":"hello","v":1,"deviceId":"…","deviceName":"Galaxy S24 Ultra","platform":"android|ios",
 "purpose":"mirror|cast","auth":{"mode":"qr|pin|trusted|resume","session":"…","token":"…","pin":"…","deviceToken":"…","resumeToken":"…"}}
{"t":"mirror.start","width":1920,"height":880,"fps":60,"bitrate":10000000,"codec":1,"audio":true}
{"t":"mirror.stop"}
{"t":"cast.load","items":[{"url":"http://phone:port/c/<token>/0/clip.mp4","mime":"video/mp4","title":"clip.mp4","sizeBytes":123}],"index":0,"startMs":0,"slideshowSec":5}
{"t":"cast.cmd","cmd":"play|pause|toggle|seek|seekBy|volume|next|prev|jump|fit|slideshow|stop","value":1500}
{"t":"bye","reason":"…"}
```

Receiver → sender:

```json
{"t":"pending","timeoutSec":30}
{"t":"welcome","receiverName":"Living Room","sessionId":"…","deviceToken":"…(optional)","resumeToken":"…",
 "portalToken":"…","portalPort":47801,"maxWidth":1920,"maxHeight":1080,"maxFps":60,"maxBitrate":20000000,"hevc":true}
{"t":"reject","code":"denied|timeout|bad_pin|locked|expired|revoked|version|busy","reason":"human readable"}
{"t":"keyframe"}
{"t":"rstats","fps":59.8,"kbps":8120,"decodeMs":6.2,"dropped":0,"width":1920,"height":880,"decoder":"OMX.amlogic.avc.decoder.awesome2"}
{"t":"cast.status","state":"playing","index":0,"count":3,"positionMs":1200,"durationMs":60000,"volume":1.0,"title":"clip.mp4"}
{"t":"bye","reason":"…"}
```

## Streaming behaviour

* Receivers render each decoded frame immediately (no jitter buffer). A gap → drop until the next key frame, plus a `keyframe` request (rate-limited to one per 300 ms).
* Senders keep a per-receiver queue. If more than ~300 ms of video is queued, queued delta frames are discarded, the encoder is asked for a key frame and the bitrate is cut by 30%. Clean links raise the bitrate by 8% every few seconds (AIMD), bounded by the receiver's `maxBitrate`.
* Android encoders repeat the last frame after 100 ms of static screen, and the iOS extension re-encodes its last frame every 500 ms, so late joiners always get a picture.

## Browser portal API

`POST /api/session {"s","k","device"}` → TV approval → `{"token"}`. Then send header `X-MF-Token` on:
`GET /api/info` · `POST /api/upload?name=&mime=&play=0|1` (raw body, `Content-Length` required) · `POST /api/play?id=` · `POST /api/control?cmd=` · `POST /api/logout`.
Only private, link-local and loopback client addresses are served. Sessions expire after 30 minutes idle.

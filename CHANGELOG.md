# Changelog

## 1.8.4 (versionCode 14) – 2026-12-16

- **Streaming RAW: black TV screen after the first picture (1.8.2/1.8.3).** Pictures for the TV are decoded again the same way as in the picture view (BitmapFactory for the NEF preview), now at half resolution (about 2800 px for 20 MP) so they cannot run out of memory. The ImageDecoder path from 1.8.2 is gone.
- The web server keeps the last three pictures available instead of only the current one, in case the TV fetches a picture again.

## 1.8.3 (versionCode 13) – 2026-12-16

- **Viewer: a swipe skipped a picture now and then.** A fast swipe was recognised twice – once as a fling and once more when the finger was lifted after travelling far – so the viewer jumped two pictures. Each touch gesture now switches exactly one picture. Because the TV follows the viewer, this was also the cause of the "skipped pictures" when streaming.

## 1.8.2 (versionCode 12) – 2026-12-16

- **Streaming: RAW pictures are no longer skipped.** The NEF preview is full resolution (20+ MP); it was decoded at full size into memory for casting, which could run out of memory, and the picture silently never reached the TV. Pictures for the TV are now decoded straight to at most 3840 px (also smaller and faster to send for JPEG/HEIF). Any failure now shows a message instead of being silent.

## 1.8.1 (versionCode 11) – 2026-12-16

- **Streaming: pictures stay in order.** Each picture is sent only after the TV has fetched the previous one completely, and pictures the user has already swiped past are dropped after decoding instead of being sent late. Before, a slow picture (RAW/HEIF conversion, slow Wi-Fi) could overtake a newer one or be cut off, so the TV skipped pictures or showed them in the wrong order.
- While streaming, a video now shows its first frame on the TV when it is reached in the viewer; *Play* starts it on the TV as before. Before, the TV kept showing the previous picture.
- Test: pictures are only reported as delivered once the TV has fetched them completely; older pictures are withdrawn afterwards.
- Field report: original MOV files played when cast to a 4K Android TV (very high bit rates, e.g. 600 MB for 15 s, push the Wi-Fi to its limit).

## 1.8 (versionCode 10) – 2026-12-16

- **Stream to a TV:** *Cast* in the picture view shows the current picture or video on a Chromecast / Google TV in the same Wi-Fi. Own Cast v2 implementation (TLS, protobuf framing, Default Media Receiver) – no Google libraries. Pictures (RAW/HEIF too) are sent as JPEG up to 4K; videos are served with Range support for seeking. If a MOV with PCM sound does not play, it is sent again without its sound track and the app says so.
- Everything is bound to the Wi-Fi: device search, the connection to the TV and the small web server the TV loads from (only on the Wi-Fi address, random path). Nothing goes over mobile data.
- New test: Cast session against a simulated receiver (launch, picture, video, fallback, pause/play, heartbeat, Range requests, stop).
- Tested on a Chromecast with Google TV (HD).

## 1.7 (versionCode 9) – 2026-12-16

- **Connect through the home network:** with the default camera address the app now also looks for the camera in the network the device is already in (mDNS) – camera profile for the router's Wi-Fi instead of the direct connection. Works on phones and on Android TV (Wi-Fi or network cable). If no camera answers, a clear message says so instead of trying 192.168.1.1 through the router.
- Android TV: *Settings* and *Guide* are plain buttons next to the tabs (no menu any more); the menu key of a remote opens the same choice. The action-bar overflow is hidden on TVs.
- Android TV launcher banner: centred.
- Documentation: both connection modes tested (direct and home network, phone and Android TV); up to about 9 MB/s through the home network on 5 GHz versus about 3 MB/s in direct mode (2.4 GHz). Original videos did not play on a Chromecast with Google TV (HD).

## 1.6.1 (versionCode 8) – 2026-12-16

- Android TV: the ⋮ button now opens its own list (settings, guide). The system options menu it used before does not open on many TVs.

## 1.6 (versionCode 7) – 2026-12-16

- **Android TV / remote control:** every button shows a yellow focus ring when it is reached with the arrow keys; OK selects. Grids show the ring around the selected thumbnail. The filter sidebar keeps the focus while it is open.
- **Viewer:** left/right = previous/next picture, OK = zoom into the middle (videos: play), arrows pan while zoomed, up/down reach the buttons, Back zooms out before closing.
- **Video player:** OK / play-pause = pause or play, left/right = 10 s back/forward, rewind/fast-forward = 30 s, up/down = show the controls.
- On TVs an extra ⋮ button next to the tabs opens settings and help (TV remotes rarely have a menu key).
- The app appears in the Android TV launcher (banner) and no longer requires a touchscreen.

## 1.5 (versionCode 6) – 2026-12-16

- **11 languages:** English, German, French, Spanish, Italian, Portuguese, Dutch, Polish, Japanese, Chinese (simplified), Korean. The app follows the phone's language; on Android 13+ it can also be chosen in the app settings (and in Android's per-app language settings). Dates and numbers are shown in the local format.
- **Pure black (OLED):** new option in the settings. In addition the look can follow the system or be set to light or dark.
- **One folder per camera:** downloads go to `DCIM/<camera model>`, named after the connected camera (`Nikon Z50II` stays `DCIM/Nikon Z50II`, so nothing moves). The gallery shows all camera folders.
- Error texts from the protocol layer are now technical English; everything shown in the app comes from the translations.
- Tests: translation check (`check_strings.py`), camera names (`NamesTest`).

## 1.4 (versionCode 5) – 2026-12-16

- **Never over mobile data:** the app only connects through the camera's Wi-Fi network or the phone's hotspot interface. Without such a route it shows a clear message instead of trying anyway. The earlier fallback for VPNs that block binding to Wi-Fi was removed for the same reason: exclude Z-Transfer in the VPN instead. The camera address must be an IP address (no name lookups that could leave over mobile data).
- **Automatic reconnect:** if the Wi-Fi drops during a transfer, the app reconnects for up to about four minutes and continues at the last byte written. After a reconnect it checks that the camera still has the same file under the same number.
- Clear error when the phone's storage is full; the remaining files are not attempted.
- New tests: camera simulator with link drops (`ReconnectTest`), route rules (`RouteTest`); `test/run_tests.sh` runs everything.
- The reconnect and the mobile-data lock were tested against the camera simulator; feedback from real-world use is welcome.

## 1.3 (versionCode 4) – 2026-12

- Search field and filter side panel in both tabs: file name, type, date range, shooting day, sort order; on the camera tab "only new" / "already transferred"; in the gallery ISO, aperture, shutter speed, focal length, lens, camera, orientation, video length and resolution. Shooting data is read once in the background and cached.

## 1.2 (versionCode 3) – 2026-12

- Larger transfer chunks (16 MiB) for higher throughput.

## 1.1 (versionCode 2) – 2026-12

- Hint and workaround when an always-on VPN blocks binding to the camera Wi-Fi (replaced in 1.4).

## 1.0 (versionCode 1) – 2026-12

- First version: PTP/IP transfer in the camera's "Connect to computer" mode with Nikon pairing, resumable downloads into `DCIM/Nikon Z50II`, gallery with zoom/swipe/info/share/delete, NEF preview, MOV playback with 24-bit PCM audio.

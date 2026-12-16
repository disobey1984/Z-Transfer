<p align="center">
  <img src="fastlane/metadata/android/en-US/images/icon.png" width="128" alt="Z-Transfer app icon">
</p>

# Z-Transfer

**Wi-Fi transfer and gallery for Nikon Z cameras on Android** – built and tested with the Z50 II, and in theory
usable with every Nikon Z camera (see [Which cameras?](#which-cameras)).
Copy photos and videos from the camera to your phone over Wi-Fi and view them in a fast gallery,
including RAW (NEF), HEIF and MOV videos with their 24-bit PCM sound. No cloud and no account.
The app never uses mobile data. *(Deutsch: [weiter unten](#deutsch))*

**[⬇ Download the latest APK](../../releases/latest)** · Android 10 or newer · 11 languages

## Features

- **Transfer over Wi-Fi** with PTP/IP in the camera's *Connect to computer* mode: direct (the camera is the access point), through your home network (the app finds the camera there by itself), or with the camera joining the phone's hotspot.
- **One-time pairing** with the code shown on the camera, just like Nikon's own software.
- **Robust transfers:** they run in the background, resume where they stopped, and reconnect automatically when the Wi-Fi drops mid-transfer (for up to about four minutes).
- **Never over mobile data:** sockets are bound to the camera's Wi-Fi network (or to the phone's hotspot interface). If there is no such route, the app does not connect at all.
- **All camera formats:** JPEG, HEIF (`.HIF`), RAW (`.NEF`, shown through the embedded full-size JPEG), MOV and MP4. MOV files with 24-bit PCM audio (which Android cannot play) get their own audio decoder that stays in sync with the picture.
- **Gallery:** zoom to 100 % and beyond to check focus, swipe through images, view shooting data (camera, lens, aperture, shutter, ISO), share, *open with*, delete.
- **Search and filters** in a side panel: file name, type, date range, shooting day, new / already transferred, ISO, aperture, shutter speed, focal length, lens, camera, orientation, video length and resolution.
- Files are saved to `DCIM/<camera model>` (e.g. `DCIM/Nikon Z50II`), one folder per camera, so other gallery apps (e.g. Google Photos) see them too.
- **Languages:** English, German, French, Spanish, Italian, Portuguese, Dutch, Polish, Japanese, Chinese (simplified) and Korean. The app follows the phone's language; on Android 13+ you can also pick one in the app settings.
- **Light, dark or pure black:** follow the system or choose light/dark; the optional pure-black (OLED) look uses black surfaces with thin outlines instead of gray.
- **Stream to a TV:** show pictures and videos from the gallery on a Chromecast or Google TV in the same Wi-Fi (*Cast* in the picture view). Own implementation of the open Cast protocol – no Google libraries, no Play Services needed. Pictures (also RAW/HEIF) are sent as JPEG in up to 4K. Videos play if the TV supports their format: e.g. 4K H.265 up to 60p on a Chromecast with Google TV 4K, additionally 4K H.264 60p on the Google TV Streamer. The TV's player cannot play the PCM sound of MOV files – such videos are sent without sound; record in MP4 (AAC) to stream with sound.
- **Android TV:** works with the remote control – arrows move a highlighted focus ring, OK selects. In the viewer left/right switch pictures and OK zooms; in the video player OK pauses and left/right jump 10 s. Shows up in the TV launcher. Easiest setup on a TV: put the camera into your home Wi-Fi (camera profile for the router) – the TV finds it there, whether it uses Wi-Fi or a network cable.
- **Tiny and private:** about 1 MB, no libraries besides the Kotlin standard library, no ads, no trackers, no analytics, no server.

## Which cameras?

- **Tested:** Nikon Z50 II – both connection modes: direct connection to the camera's Wi-Fi and through the home network (router), on a phone and on Android TV (Chromecast with Google TV).
- **Should work, not tested yet:** all other Nikon Z cameras. According to Nikon's documentation for its
  Wireless Transmitter Utility, every Z model – from the Z6/Z7 to the Z6III, Zf and ZR – pairs with a computer
  over Wi-Fi the same way (network profile plus an authentication code shown on the camera). Z-Transfer uses
  exactly this mode. On older models the entry is called *Setup menu › Connect to PC* instead of
  *Network menu › Connect to computer*.
- Tried it with another camera? Please report it in the [issues](../../issues) – whether it works or not.

## Installation

1. Download `Z-Transfer-<version>.apk` from the [releases](../../releases/latest) and open it on your phone.
2. Allow installing apps from that source when Android asks.

**Automatic updates:** add this repository's URL in [Obtainium](https://github.com/ImranR98/Obtainium).

**Verify the APK** (optional): `apksigner verify --print-certs Z-Transfer-*.apk` must show this signing certificate:

```
SHA-256: D6:A1:E6:1D:A2:8C:8F:B6:91:11:EA:F1:8E:7F:38:FF:FF:59:8A:DE:BF:78:D3:F7:3B:87:ED:86:79:BD:A5:5F
```

## Camera setup (once)

1. On the camera: MENU › Network menu › **Connect to computer** › **Network settings** › **Create profile**. Pick a name (e.g. "Phone") and choose **Direct connection to computer**. The camera then shows its Wi-Fi name (SSID) and password.
2. Under **Connect to computer › Connection type**, choose **Camera Control** if possible.
3. Connect the phone to the camera's Wi-Fi: either in Android's Wi-Fi settings, or enter SSID and password in the app's settings and let the app do it.
4. Tap **Connect**. The first time, the camera shows a code: enter it in the app and confirm with OK on the camera. The camera restarts its Wi-Fi, and the app reconnects by itself.

**Through your home network instead** (handy for Android TV): create a second profile, choose **Search for Wi-Fi network**, pick your router's Wi-Fi, enter its password and let the camera **obtain** its IP address **automatically**. Leave SSID and password empty in the app – it finds the camera in the network by itself. Pair once as in step 4.

*Connect to smart device* (SnapBridge) cannot be used: Nikon reserves it for its own app.
A camera profile remembers exactly one paired device; if you also use a PC with Wireless Transmitter Utility, create a separate profile for the phone.

## Good to know

- **Speed:** in direct mode the Z50 II only offers 2.4 GHz Wi-Fi (channels 1–11); about 3 MB/s were measured. Through the home network the camera can use 5 GHz – up to about 9 MB/s were measured there. So at home the router is the faster way.
- **Videos on Android TV:** whether original videos (e.g. 4K H.265) play depends on the device's video chip. On a Chromecast with Google TV (HD) they did not play in the test; photos work.
- **VPN apps** (e.g. RethinkDNS) can intercept the connection to the camera. Exclude Z-Transfer in your VPN (split tunneling) or pause the VPN; otherwise the app refuses to connect instead of risking a route over mobile data.
- **Long transfers:** charge the camera or power it via USB-C. The camera's standby timer can end the connection.
- **Other Nikon Z cameras:** see [Which cameras?](#which-cameras).

## Permissions

| Permission | Why |
|---|---|
| Internet | Local network connection to the camera (the app contacts no server) |
| Network / Wi-Fi state, change Wi-Fi state | Find the camera's Wi-Fi and join it when SSID and password are set in the app |
| Wi-Fi multicast | "Search in Wi-Fi": finds cameras via mDNS |
| Foreground service, wake lock | Long transfers with the screen off |
| Notifications | Transfer progress |
| Photos and videos | Show the gallery of transferred files |

The camera's Wi-Fi password, if you enter it, is stored in the app's private storage (not encrypted). App backups are disabled.

## How this app was made

I (Christoph) wanted to copy photos from my Z50 II to my phone without Nikon's app and without the cloud.
The code was written by **Claude, an AI model by Anthropic**, in a conversation with me: I described what I needed,
tried the builds with my own camera and phone, and reported problems; Claude wrote and fixed the code and the tests.
I'm publishing it because it works well for me and might be useful to other Z50 II owners.
Bug reports are welcome in the [issues](../../issues).

## Building from source

The published APKs are built with `build.sh` (no Gradle, no AndroidX):

```bash
sudo apt install aapt apksigner zipalign dalvik-exchange openjdk-17-jdk-headless zip python3
# Kotlin 1.9.24:  https://github.com/JetBrains/kotlin/releases/download/v1.9.24/kotlin-compiler-1.9.24.zip
# android.jar API 34: from the Android SDK (platforms/android-34/android.jar)
KOTLIN_HOME=~/kotlinc ANDROID_JAR=~/android-34.jar ./build.sh
```

Without the maintainer's release key (it is not in the repository), `build.sh` signs with a local key.
Such an APK works, but cannot be installed as an update over an official release.

**Android Studio / Gradle:** the project also contains a standard Gradle setup (no libraries, only the Android
framework and the Kotlin standard library). It has not been run in CI yet; reports welcome.

## Tests

Everything is tested on the JVM, without phone or camera:

```bash
KOTLIN_HOME=~/kotlinc test/run_tests.sh    # needs Java 17, python3-pil, pillow-heif, ffmpeg
```

- `test/fake_camera.py` simulates a Nikon camera with PTP/IP: pairing with code, Wi-Fi restart, access denial, probe packets, *device busy*, missing transfer operations and link drops in the middle of a transfer.
- `PtpTest.kt`: pairing, reconnect, downloads with checksums, resume after cancel, and the three transfer paths (GetPartialObject, Nikon GetPartialObjectEx, GetObject).
- `ReconnectTest.kt`: two link drops during a video transfer (reset and normal close), automatic reconnect, bit-exact result; giving up when the camera stays away; no reconnect on camera error codes.
- `RouteTest.kt`: the rules that keep traffic off mobile data.
- `NamesTest.kt`: camera display names and download folders (`Z50_2` → `Nikon Z50II`).
- `check_strings.py`: every translation has all texts and the same placeholders as English.
- `MediaTest.kt`, `SearchTest.kt`: NEF previews, PCM audio formats (sowt, twos, in24, in32, fl32, lpcm v2), EXIF reader (JPEG, HEIF, NEF) and all search filters.
- `test/api_check.py <android-29.jar> <classes>` lists Android APIs newer than the minimum SDK.

## Code layout

| Package | Contents |
|---|---|
| `ptp/` | PTP/IP client (command and event channel), Nikon pairing, resumable downloads, reconnect |
| `camera/` | Wi-Fi binding and route rules (no mobile data), mDNS search, connection, file list, camera names |
| `download/` | download queue, foreground service, writing into MediaStore |
| `local/` | gallery query, download index, cache of shooting data |
| `media/` | NEF preview, EXIF reader, MOV audio parser, PCM playback |
| `search/` | search criteria, filters, sorting |
| `ui/` | camera and gallery screens, search side panel, zoom viewer with 100 % tiles, video player, themes |
| `res/values-*/` | translations (`strings.xml`; English in `values/`) |

**Translations** are welcome: copy `app/src/main/res/values/strings.xml` to `values-<language>/strings.xml`, translate the texts, keep every placeholder (`%1$s`, `%d` …) and run `python3 test/check_strings.py`.

The pairing sequence follows the analysis in [libgphoto2 issue #1314](https://github.com/gphoto/libgphoto2/issues/1314) (Nikon ZR, firmware 1.11); according to Nikon's manual the Z50 II uses the same authentication-code procedure.

## License

Copyright © 2026 Christoph. Licensed under the [GNU General Public License v3.0 or later](LICENSE).

Not affiliated with or endorsed by Nikon. Nikon and Z50 II are trademarks of Nikon Corporation.

---

## Deutsch

**Z-Transfer** überträgt Fotos und Videos per WLAN von Nikon-Z-Kameras aufs Android-Handy und zeigt sie in einer
eigenen Galerie – auch RAW (NEF), HEIF und MOV-Videos mit 24-Bit-PCM-Ton. Ohne Cloud, ohne Konto, ohne Werbung,
und nie über mobile Daten. Die App gibt es in 11 Sprachen, mit hellem, dunklem oder echt schwarzem (OLED) Design.

- **Kameras:** entwickelt und getestet mit der Nikon Z50 II – beide Verbindungsarten funktionieren: direkt mit dem WLAN der Kamera und über das Heimnetz (Router), am Handy und am Android TV (Chromecast mit Google TV). Theoretisch sollte die App mit allen Nikon-Z-Kameras funktionieren, denn laut Nikon koppeln alle Z-Modelle per WLAN auf dieselbe Weise (Profil und Authentifizierungscode). Mit anderen Modellen ist das aber noch nicht getestet. Bei älteren Modellen liegt der Menüpunkt im Systemmenü (englisch *Connect to PC*) statt im Netzwerkmenü. Erfahrungen gerne als [Issue](../../issues) melden.
- **Installation:** die neueste APK unter [Releases](../../releases/latest) herunterladen und öffnen (Android 10 oder neuer). Updates automatisch über [Obtainium](https://github.com/ImranR98/Obtainium).
- **Kamera einrichten:** MENU › Netzwerkmenü › *Verbinden mit dem Computer* › *Netzwerkeinstellungen* › *Profil erstellen* › *Direkte Verb. mit dem Computer*. Unter *Verbindungstyp* am besten *Camera Control* wählen. Handy mit dem Kamera-WLAN verbinden, in der App auf **Verbinden** tippen und beim ersten Mal den Code von der Kamera eingeben.
- **Geschwindigkeit:** Direkt funkt die Z50 II nur auf 2,4 GHz, gemessen wurden etwa 3 MB/s. Über das Heimnetz kann sie 5 GHz nutzen – dort wurden bis zu etwa 9 MB/s gemessen. Zu Hause ist der Router also der schnellere Weg.
- **Heimnetz statt Direktverbindung:** an der Kamera ein eigenes Profil fürs Router-WLAN anlegen (*Profil erstellen* › WLAN-Suche, Netz wählen, IP automatisch), *Verbindungstyp* auf *Camera Control*. In der App SSID und Kennwort leer lassen – sie findet die Kamera selbst; klappt das nicht, die IP-Adresse der Kamera unter *Einstellungen › Kamera-IP* eintragen. Jedes Profil merkt sich nur ein gekoppeltes Gerät: für Handy und Fernseher also je ein eigenes Profil.
- **Übertragung:** läuft im Hintergrund weiter, setzt nach Abbrüchen fort und verbindet sich bei WLAN-Aussetzern bis zu etwa vier Minuten lang selbst neu. Gespeichert wird in `DCIM/<Kameramodell>`, z. B. `DCIM/Nikon Z50II`.
- **Auf den Fernseher streamen:** Bilder und Videos aus der Galerie auf einem Chromecast oder Google-TV-Gerät im selben WLAN zeigen (*Streamen* in der Bildansicht). Eigene Umsetzung des offenen Cast-Protokolls – ohne Google-Bibliotheken und ohne Play-Dienste. Bilder (auch RAW/HEIF) gehen als JPEG in bis zu 4K raus. Videos laufen, wenn der Fernseher ihr Format kann: z. B. 4K H.265 bis 60p auf dem Chromecast mit Google TV 4K, auf dem Google TV Streamer zusätzlich 4K H.264 mit 60p. Den PCM-Ton von MOV-Dateien kann der Player des Fernsehers nicht – solche Videos laufen ohne Ton; für Ton an der Kamera MP4 (AAC) wählen.
- **Android TV:** mit der Fernbedienung steuerbar – die Pfeiltasten bewegen einen gelben Fokusrahmen, OK wählt aus. In der Bildansicht blättern links/rechts, OK zoomt; im Videoplayer pausiert OK, links/rechts springen 10 s. Am einfachsten verbindest du die Kamera dafür mit deinem Heim-WLAN (Kamera-Profil für den Router): Der Fernseher findet sie dort von selbst, egal ob er per WLAN oder Kabel im Netz hängt. Ob Originalvideos (z. B. 4K H.265) abspielen, hängt vom Videochip ab – auf einem Chromecast mit Google TV (HD) klappte das im Test nicht, Fotos schon.
- **VPN:** Ein aktives VPN (z. B. RethinkDNS) muss Z-Transfer ausnehmen, sonst verbindet sich die App bewusst nicht.
- **Entstehung:** Den Code hat Claude (ein KI-Modell von Anthropic) im Gespräch mit mir geschrieben; ich habe die Versionen mit meiner eigenen Kamera ausprobiert und Fehler zurückgemeldet.

Fehler und Ideen gerne als [Issue](../../issues) melden.

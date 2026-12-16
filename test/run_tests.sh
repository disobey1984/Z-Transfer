#!/usr/bin/env bash
# Runs all tests on the JVM - no phone and no camera needed.
# Needs: kotlinc 1.9.x (KOTLIN_HOME), Java 17, python3 with Pillow + pillow-heif, ffmpeg/ffprobe, openssl.
#   KOTLIN_HOME=~/kotlinc test/run_tests.sh
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
KOTLIN_HOME=${KOTLIN_HOME:-$HOME/kotlinc}
OUT="$ROOT/test/out"
SRC="$ROOT/app/src/main/java/app/ztransfer"
rm -rf "$OUT"
mkdir -p "$OUT"

# Only the Android-free parts of the app are compiled for the JVM.
PURE=("$SRC"/ptp/*.kt "$SRC/media/TiffPreview.kt" "$SRC/media/MovAudio.kt" "$SRC/media/ExifLite.kt"
      "$SRC/search/SearchQuery.kt" "$SRC/camera/Kinds.kt" "$SRC/camera/RoutePolicy.kt" "$SRC/camera/CameraNames.kt"
      "$SRC"/cast/Json.kt "$SRC"/cast/CastProto.kt "$SRC"/cast/CastSession.kt "$SRC"/cast/MediaServer.kt)
echo "== Kompiliere Tests"
"$KOTLIN_HOME/bin/kotlinc" -J-Xmx2g -include-runtime -d "$OUT/tests.jar" "${PURE[@]}" "$ROOT"/test/*.kt 2>&1 \
  | grep -v "^warning\|^Picked up" || true
test -f "$OUT/tests.jar"
run() { java -cp "$OUT/tests.jar" "$@"; }

PIDS=()
cleanup() { for p in "${PIDS[@]:-}"; do [ -n "$p" ] && kill "$p" 2>/dev/null || true; done; }
trap cleanup EXIT

# start_cam <port> <dir> <options>: starts the fake camera and waits until it listens
start_cam() {
  python3 "$ROOT/test/fake_camera.py" "$1" "$2" "$3" > "$OUT/cam-$1.log" 2>&1 &
  PIDS+=($!)
  for _ in $(seq 1 100); do
    grep -q "listening" "$OUT/cam-$1.log" 2>/dev/null && return 0
    sleep 0.1
  done
  echo "fake camera on port $1 did not start"; cat "$OUT/cam-$1.log"; exit 1
}

echo "== Übersetzungen (gleiche Texte und Platzhalter in allen Sprachen)"
python3 "$ROOT/test/check_strings.py"

echo "== Routen-Regeln (nie mobile Daten)"
run RouteTestKt

echo "== Kameranamen und Download-Ordner"
run NamesTestKt

echo "== Medien (NEF-Vorschau, PCM-Ton)"
python3 "$ROOT/test/make_test_media.py" "$OUT/media"
run MediaTestKt "$OUT/media"

echo "== EXIF + Suche"
python3 "$ROOT/test/make_exif_media.py" "$OUT/exif"
run SearchTestKt "$OUT/exif"

PORT=25740
for opts in default cap nopartial nopartial,noex nopairing busy; do
  echo "== PTP/IP gegen simulierte Kamera ($opts)"
  PORT=$((PORT + 1))
  start_cam "$PORT" "$OUT/cam-$PORT" "$opts"
  run PtpTestKt "$PORT" "$OUT/cam-$PORT"
done

echo "== Verbindungsabbruch + automatisches Neuverbinden"
start_cam 25801 "$OUT/cam-25801" nopairing,drop
start_cam 25802 "$OUT/cam-25802" nopairing,dropforever
run ReconnectTestKt 25801 "$OUT/cam-25801" 25802

echo "== Streamen auf Chromecast (simulierter Fernseher)"
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj "/CN=fake-cast" \
  -keyout "$OUT/cast.key" -out "$OUT/cast.crt" >/dev/null 2>&1
: > "$OUT/cast.log"
python3 "$ROOT/test/fake_receiver.py" 25901 "$OUT/cast.crt" "$OUT/cast.key" "$OUT/cast.log" > "$OUT/receiver.log" 2>&1 &
PIDS+=($!)
for _ in $(seq 1 100); do grep -q listening "$OUT/receiver.log" 2>/dev/null && break; sleep 0.1; done
run CastTestKt 25901 "$OUT/cast.log"

echo
echo "ALLE TESTS BESTANDEN"

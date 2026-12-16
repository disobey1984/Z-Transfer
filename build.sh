#!/usr/bin/env bash
# Builds Z-Transfer.apk without Gradle/AndroidX: kotlinc + android.jar (API 34) + dx + aapt + zipalign + apksigner.
# This is the reference build: every published APK was built with it.
# Needed tools (Ubuntu 24.04): sudo apt install aapt apksigner zipalign dalvik-exchange openjdk-17-jdk-headless zip python3
#   Kotlin 1.9.x compiler:  https://github.com/JetBrains/kotlin/releases (kotlin-compiler-1.9.24.zip)
#   android.jar API 34:     from the Android SDK (platforms/android-34/android.jar)
#
# Signing:
#   - signing/keystore.properties (+ the keystore it names) present -> release key (maintainer only, never committed)
#   - otherwise a local key is created in signing/local-dev.keystore. Such an APK works, but it cannot
#     update an installed official release (different signature).
set -euo pipefail
ROOT=$(cd "$(dirname "$0")" && pwd)
KOTLIN_HOME=${KOTLIN_HOME:-$HOME/kotlinc}
ANDROID_JAR=${ANDROID_JAR:-$HOME/android-34.jar}
DX=${DX:-$(command -v dalvik-exchange || command -v dx)}
OUT="$ROOT/build"
VERSION_CODE=14
VERSION_NAME=1.8.4

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/gen"

echo "[1/6] Manifest + Ressourcen-IDs (R.java)"
# The source manifest is Gradle-style (no package / SDK levels); add them for aapt.
python3 - "$ROOT/app/src/main/AndroidManifest.xml" "$OUT/AndroidManifest.xml" "$VERSION_CODE" "$VERSION_NAME" <<'PY'
import sys
src, dst, vc, vn = sys.argv[1:5]
s = open(src, encoding="utf-8").read()
s = s.replace('<manifest xmlns:android="http://schemas.android.com/apk/res/android">',
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="app.ztransfer" '
    'android:versionCode="%s" android:versionName="%s">\n    <uses-sdk android:minSdkVersion="29" android:targetSdkVersion="34" />' % (vc, vn), 1)
open(dst, "w", encoding="utf-8").write(s)
PY
aapt package -f -m -J "$OUT/gen" -M "$OUT/AndroidManifest.xml" -S "$ROOT/app/src/main/res" -I "$ANDROID_JAR"
javac --release 8 -nowarn -Xlint:-options -classpath "$ANDROID_JAR" -d "$OUT/classes" "$OUT/gen/app/ztransfer/R.java"

echo "[2/6] Kotlin kompilieren"
mapfile -d '' SOURCES < <(find "$ROOT/app/src/main/java" -name '*.kt' -print0)
"$KOTLIN_HOME/bin/kotlinc" -J-Xmx2g -jvm-target 1.8 -Xlambdas=class -Xsam-conversions=class -no-reflect \
  -Xno-param-assertions -Xno-call-assertions -Xno-receiver-assertions \
  -classpath "$ANDROID_JAR:$OUT/classes" -d "$OUT/classes" "${SOURCES[@]}" 2>&1 \
  | grep -v "^Picked up\|^warning: argument" || true
test -f "$OUT/classes/app/ztransfer/App.class"

echo "[3/6] Kotlin-Stdlib vorbereiten"
cp "$KOTLIN_HOME/lib/kotlin-stdlib.jar" "$OUT/stdlib.jar"
zip -q -d "$OUT/stdlib.jar" 'META-INF/versions/*' >/dev/null 2>&1 || true

echo "[4/6] DEX erzeugen"
"$DX" --dex --min-sdk-version=26 --output="$OUT/classes.dex" "$OUT/classes" "$OUT/stdlib.jar" 2>&1 | grep -v "^Picked up" || true
test -f "$OUT/classes.dex"

echo "[5/6] Ressourcen + APK packen"
aapt package -f -M "$OUT/AndroidManifest.xml" -S "$ROOT/app/src/main/res" -I "$ANDROID_JAR" -F "$OUT/unsigned.apk"
(cd "$OUT" && aapt add unsigned.apk classes.dex >/dev/null)
zipalign -p -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "[6/6] Signieren"
PROPS="$ROOT/signing/keystore.properties"
prop() { grep -E "^$1=" "$PROPS" | head -n1 | cut -d= -f2-; }
if [ -f "$PROPS" ]; then
  KS="$ROOT/signing/$(prop storeFile)"
  STOREPASS=$(prop storePassword)
  KEYPASS=$(prop keyPassword)
  ALIAS=$(prop keyAlias)
  echo "      Release-Schlüssel: $KS"
else
  KS="$ROOT/signing/local-dev.keystore"
  STOREPASS=localdev
  KEYPASS=localdev
  ALIAS=localdev
  if [ ! -f "$KS" ]; then
    mkdir -p "$(dirname "$KS")"
    keytool -genkeypair -keystore "$KS" -storetype PKCS12 -storepass "$STOREPASS" -keypass "$KEYPASS" -alias "$ALIAS" \
      -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Z-Transfer local build" 2>&1 | grep -v "^Picked up" || true
  fi
  echo "      Kein Release-Schlüssel gefunden – signiere mit lokalem Schlüssel $KS"
fi
apksigner sign --ks "$KS" --ks-pass "pass:$STOREPASS" --key-pass "pass:$KEYPASS" --ks-key-alias "$ALIAS" \
  --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true \
  --out "$OUT/Z-Transfer.apk" "$OUT/aligned.apk" 2>&1 | grep -v "^Picked up" || true
apksigner verify "$OUT/Z-Transfer.apk" 2>&1 | grep -v "^Picked up" || true
echo "Fertig: $OUT/Z-Transfer.apk (Version $VERSION_NAME / $VERSION_CODE)"

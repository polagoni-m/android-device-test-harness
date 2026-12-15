#!/usr/bin/env bash
# Build app/ into app/build/dth-probe.apk with only the SDK command-line tools
# (aapt2, javac, d8, zipalign, apksigner) - no Gradle.
# The debug keystore is generated on first build into app/build/ (gitignored).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/android-sdk}}"
API="${DTH_COMPILE_API:-34}"
BT_VER="${DTH_BUILD_TOOLS:-34.0.0}"
BT="$SDK/build-tools/$BT_VER"
JAR="$SDK/platforms/android-$API/android.jar"
APP="$ROOT/app"
OUT="$APP/build"

for f in "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner" "$JAR"; do
  [[ -e "$f" ]] || { echo "missing $f (run scripts/setup_sdk.sh)" >&2; exit 2; }
done

rm -rf "$OUT/classes" "$OUT/dex" "$OUT"/*.apk
mkdir -p "$OUT/classes" "$OUT/dex"

echo "[1/5] aapt2 link (manifest only, no resources)"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$JAR" \
  --manifest "$APP/AndroidManifest.xml" \
  --min-sdk-version 26 --target-sdk-version "$API"

echo "[2/5] javac"
mapfile -t SRCS < <(find "$APP/src" -name '*.java' | sort)
javac -source 8 -target 8 -Xlint:-options -bootclasspath "$JAR" \
  -d "$OUT/classes" "${SRCS[@]}"

echo "[3/5] d8"
mapfile -t CLASSES < <(find "$OUT/classes" -name '*.class' | sort)
"$BT/d8" --release --min-api 26 --lib "$JAR" --output "$OUT/dex" "${CLASSES[@]}"

echo "[4/5] package + zipalign"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
python3 - "$OUT/unsigned.apk" "$OUT/dex/classes.dex" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "a", zipfile.ZIP_DEFLATED) as z:
    z.write(sys.argv[2], "classes.dex")
PY
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "[5/5] sign (local debug key)"
KS="$OUT/debug.keystore"
if [[ ! -f "$KS" ]]; then
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
    -alias dthdebug -keyalg RSA -keysize 2048 -validity 3650 \
    -dname "CN=DTH Debug,O=dth,C=US" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias dthdebug --out "$OUT/dth-probe.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify "$OUT/dth-probe.apk"
rm -f "$OUT/base.apk" "$OUT/unsigned.apk" "$OUT/aligned.apk" "$OUT/dth-probe.apk.idsig"
ls -l "$OUT/dth-probe.apk" | awk '{print $5" bytes  app/build/dth-probe.apk"}'

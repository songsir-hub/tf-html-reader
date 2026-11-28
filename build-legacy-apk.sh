#!/usr/bin/env bash
# Legacy (Android 4.4 / API 19) build of the SAME source tree.
#
# Only the packaging differs from build.sh:
#   * Manifest minSdk/targetSdk 19, versionCode 25 (temporarily rewritten, then
#     restored via trap so the working copy stays clean)
#   * aapt2 --min-sdk-version 19 --target-sdk-version 19
#   * d8 --min-api 19
#   * a distinct output name so it never overwrites the main APK
#
# The shared Java source is guarded with Build.VERSION.SDK_INT at runtime, so on
# API 19 the reader takes the File-based /Books path and never touches SAF (the
# SAF picker needs API 21+). No AndroidX / DocumentFile dependency is used.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ] || [ ! -d "$SDK" ]; then
  for c in /usr/local/lib/android/sdk /opt/android-sdk "$HOME/Android/Sdk"; do
    [ -d "$c" ] && SDK="$c" && break
  done
fi
if [ -z "$SDK" ] || [ ! -d "$SDK" ]; then echo "ERROR: Android SDK not found"; exit 1; fi

# Prefer a known-stable toolchain instead of whatever bleeding-edge version the
# runner happens to ship (its 37.x aapt2 treats -R inputs strictly as overlays).
BT=""
for v in 35.0.0 34.0.0 35.0.1 36.0.0; do
  [ -d "$SDK/build-tools/$v" ] && BT="$SDK/build-tools/$v" && break
done
if [ -z "$BT" ]; then
  BT="$(ls -d "$SDK"/build-tools/*/ 2>/dev/null | sort -V | tail -1 || true)"
fi
PLAT=""
for v in android-35 android-34 android-36; do
  [ -d "$SDK/platforms/$v" ] && PLAT="$SDK/platforms/$v" && break
done
if [ -z "$PLAT" ]; then
  PLAT="$(ls -d "$SDK"/platforms/android-*/ 2>/dev/null | sort -V | tail -1 || true)"
fi
BT="${BT%/}"; PLAT="${PLAT%/}"
if [ -z "$BT" ] || [ -z "$PLAT" ] || [ ! -f "$PLAT/android.jar" ]; then
  echo "ERROR: build-tools / platform missing"; exit 1
fi
ANDROID_JAR="$PLAT/android.jar"
AAPT2="$BT/aapt2"; D8="$BT/d8"; ZIPALIGN="$BT/zipalign"; APKSIGNER="$BT/apksigner"
echo "SDK      = $SDK"
echo "tools    = $BT"
echo "platform = $PLAT"

BUILD="$ROOT/build-legacy"
OUT="$ROOT/out"
rm -rf "$BUILD"
mkdir -p "$BUILD/flat" "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$OUT"

# --- Retarget the shared manifest for the legacy package ---------------------
MANIFEST="$ROOT/AndroidManifest.xml"
MANIFEST_BAK="$BUILD/AndroidManifest.xml.orig"
cp "$MANIFEST" "$MANIFEST_BAK"
restore_manifest() { cp "$MANIFEST_BAK" "$MANIFEST"; rm -f "$MANIFEST.bak-legacy"; }
trap restore_manifest EXIT

sed -i.bak-legacy \
  -e 's/android:versionCode="[0-9]*"/android:versionCode="25"/' \
  -e 's/android:minSdkVersion="[0-9]*"/android:minSdkVersion="19"/' \
  -e 's/android:targetSdkVersion="[0-9]*"/android:targetSdkVersion="19"/' \
  "$MANIFEST"
echo "-- legacy manifest --"
grep -E 'versionCode|minSdkVersion|targetSdkVersion' "$MANIFEST"

echo "== [1/6] compile resources =="
"$AAPT2" compile --dir res -o "$BUILD/flat"
FLATS=()
for f in "$BUILD"/flat/*.flat; do FLATS+=(-R "$f"); done

echo "== [2/6] link APK skeleton (minSdk 19) =="
"$AAPT2" link \
  -o "$BUILD/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$MANIFEST" \
  -A assets \
  --auto-add-overlay \
  --java "$BUILD/gen" \
  --min-sdk-version 19 --target-sdk-version 19 \
  "${FLATS[@]}"

echo "== [3/6] javac =="
find src -name '*.java' > "$BUILD/sources.txt"
find "$BUILD/gen" -name '*.java' >> "$BUILD/sources.txt"
mapfile -t SOURCES < "$BUILD/sources.txt"
set +e
javac -source 8 -target 8 -encoding UTF-8 -nowarn \
  -bootclasspath "$ANDROID_JAR" -cp "$ANDROID_JAR" \
  -d "$BUILD/classes" "${SOURCES[@]}" > "$BUILD/javac.log" 2>&1
JAVAC_RC=$?
if [ "$JAVAC_RC" -ne 0 ]; then
  echo "-- bootclasspath mode rejected by this JDK, retrying with --release 8 --"
  javac --release 8 -encoding UTF-8 -nowarn \
    -cp "$ANDROID_JAR" -d "$BUILD/classes" "${SOURCES[@]}" > "$BUILD/javac.log" 2>&1
  JAVAC_RC=$?
fi
set -e
cat "$BUILD/javac.log"
if [ "$JAVAC_RC" -ne 0 ]; then echo "ERROR: javac failed ($JAVAC_RC)"; exit "$JAVAC_RC"; fi

echo "== [4/6] d8 -> classes.dex (min-api 19) =="
find "$BUILD/classes" -name '*.class' > "$BUILD/classes.txt"
mapfile -t CLASSES < "$BUILD/classes.txt"
"$D8" --lib "$ANDROID_JAR" --min-api 19 --output "$BUILD/dex" "${CLASSES[@]}"
cp "$BUILD/base.apk" "$BUILD/unsigned.apk"
(cd "$BUILD/dex" && zip -q "$BUILD/unsigned.apk" classes.dex)

echo "== [5/6] zipalign =="
"$ZIPALIGN" -p -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

echo "== [6/6] sign + verify =="
KS="$BUILD/signing.keystore"
if [ -n "${TF_READER_KEYSTORE_B64:-}" ]; then
  printf '%s' "$TF_READER_KEYSTORE_B64" | base64 -d > "$KS"
  echo "signing key: FIXED (TF_READER_KEYSTORE_B64)"
else
  echo "signing key: EPHEMERAL - set TF_READER_KEYSTORE_B64 for upgrade-safe builds"
  keytool -genkeypair -v \
    -keystore "$KS" \
    -storepass android -alias androiddebugkey -keypass android \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=TFCard HTML Reader, O=Personal, C=CN" >/dev/null 2>&1
fi

"$APKSIGNER" sign \
  --ks "$KS" \
  --ks-pass pass:android --key-pass pass:android \
  --out "$OUT/boya-reader-legacy.apk" "$BUILD/aligned.apk"
"$APKSIGNER" verify --verbose "$OUT/boya-reader-legacy.apk"
echo "-- signing certificate --"
"$APKSIGNER" verify --print-certs "$OUT/boya-reader-legacy.apk" | grep -E 'Signer|SHA-256|DN' || true

echo "== DONE =="
ls -lh "$OUT/boya-reader-legacy.apk"

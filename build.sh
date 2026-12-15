#!/usr/bin/env bash
# Pure command-line APK build: aapt2 + javac + d8 + zipalign + apksigner.
# Deliberately avoids Gradle/AGP and all Maven dependencies, so the cloud
# build needs nothing beyond the Android SDK preinstalled on GitHub runners.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

# Build variant (2026-12-15):
#   bash build.sh             -> standard build, offline-only switch defaults OFF
#   bash build.sh --offline   -> offline build,   offline-only switch defaults ON
# Same source tree; the only difference is the default value of the
# "offline voices only" flag in TtsBridge.java, patched temporarily and
# restored via trap (same safe pattern build-legacy-apk.sh uses for the manifest).
VARIANT="standard"
OUT_NAME="boya-reader.apk"
case "${1:-}" in
  --offline)
    VARIANT="offline"
    OUT_NAME="boya-reader-offline.apk"
    ;;
  "") ;;
  *) echo "ERROR: unknown argument: $1 (expected --offline or none)"; exit 2 ;;
esac
echo "variant  = $VARIANT  -> $OUT_NAME"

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

BUILD="$ROOT/build"
OUT="$ROOT/out"
rm -rf "$BUILD" "$OUT"
mkdir -p "$BUILD/flat" "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$OUT"

# Offline variant: flip the "offline voices only" default from false to true.
# Patch a COPY of the source tree (src -> $BUILD/src) and compile from there,
# so the real src/ is never mutated -- no trap/restore needed.
SRC_TREE="$BUILD/src"
cp -R src "$SRC_TREE"
if [ "$VARIANT" = "offline" ]; then
  PATCHED="$SRC_TREE/song/tools/tfreader/TtsBridge.java"
  BEFORE=$(grep -c 'getBoolean(KEY_OFFLINE_ONLY, false)' "$PATCHED" || true)
  if [ "$BEFORE" -ne 1 ]; then
    echo "ERROR: expected exactly 1 offline-only default in $PATCHED, found $BEFORE"
    exit 3
  fi
  sed -i 's/getBoolean(KEY_OFFLINE_ONLY, false)/getBoolean(KEY_OFFLINE_ONLY, true)/' "$PATCHED"
  echo "-- offline variant: offline-only default false -> true --"
  grep -n 'getBoolean(KEY_OFFLINE_ONLY' "$PATCHED"
fi

echo "== [1/6] compile resources =="
"$AAPT2" compile --dir res -o "$BUILD/flat"
FLATS=()
for f in "$BUILD"/flat/*.flat; do FLATS+=(-R "$f"); done

echo "== [2/6] link APK skeleton =="
# --auto-add-overlay is required when compiled .flat files are passed with -R:
# otherwise aapt2 complains that string/app_name "does not override an existing resource".
"$AAPT2" link \
  -o "$BUILD/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  -A assets \
  --auto-add-overlay \
  --java "$BUILD/gen" \
  --min-sdk-version 24 --target-sdk-version 29 \
  "${FLATS[@]}"

echo "== [3/6] javac =="
find "$SRC_TREE" -name '*.java' > "$BUILD/sources.txt"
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

echo "== [4/6] d8 -> classes.dex =="
find "$BUILD/classes" -name '*.class' > "$BUILD/classes.txt"
mapfile -t CLASSES < "$BUILD/classes.txt"
"$D8" --lib "$ANDROID_JAR" --min-api 24 --output "$BUILD/dex" "${CLASSES[@]}"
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
  --out "$OUT/$OUT_NAME" "$BUILD/aligned.apk"
"$APKSIGNER" verify --verbose "$OUT/$OUT_NAME"
echo "-- signing certificate --"
"$APKSIGNER" verify --print-certs "$OUT/$OUT_NAME" | grep -E 'Signer|SHA-256|DN' || true

echo "== DONE =="
ls -lh "$OUT/$OUT_NAME"

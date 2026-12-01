#!/bin/sh
# Immich Frame - build for Android 4.1+ (API 16).
# No Gradle: aapt2 -> javac (against the android-16 jar, so newer API calls
# cannot compile) -> d8 -> zipalign -> apksigner with a v1 JAR signature.
set -e

SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [ -z "$SDK" ]; then
    for c in "$HOME/Android/Sdk" "$HOME/.hermes/toolchain/android-sdk" /usr/lib/android-sdk /opt/android-sdk; do
        [ -x "$c/build-tools/34.0.0/aapt2" ] && SDK="$c" && break
    done
fi
if [ -z "$SDK" ]; then
    echo "Set ANDROID_HOME. Needs build-tools;34.0.0, platforms;android-34, platforms;android-16"
    exit 1
fi
BT="$SDK/build-tools/34.0.0"
AJ_LINK="$SDK/platforms/android-34/android.jar"
AJ_JAVA="$SDK/platforms/android-16/android.jar"
HERE=$(cd "$(dirname "$0")" && pwd)
OUT="$HERE/out"
KS=${KS:-$HERE/debug.keystore}

MIN=16
TARGET=34
VN=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$HERE/AndroidManifest.xml")
VC=$(sed -n 's/.*android:versionCode="\([0-9]*\)".*/\1/p' "$HERE/AndroidManifest.xml")
NAME="immich-frame-$VN.apk"

if [ ! -f "$KS" ]; then
    echo "generating debug keystore: $KS"
    keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
        -alias debug -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "[1/5] aapt2 compile"
"$BT/aapt2" compile --dir "$HERE/res" -o "$OUT/res.zip"

echo "[2/5] aapt2 link (minSdk $MIN, targetSdk $TARGET)"
"$BT/aapt2" link -o "$OUT/base.apk" \
    -I "$AJ_LINK" \
    --manifest "$HERE/AndroidManifest.xml" \
    --min-sdk-version "$MIN" --target-sdk-version "$TARGET" \
    --version-code "$VC" --version-name "$VN" \
    -A "$HERE/assets" \
    --java "$OUT/gen" \
    -R "$OUT/res.zip" --auto-add-overlay

echo "[3/5] javac (bootclasspath = android-16)"
find "$HERE/src" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
if ! javac -nowarn -source 8 -target 8 -bootclasspath "$AJ_JAVA" \
        -d "$OUT/classes" @"$OUT/sources.txt" > "$OUT/javac.log" 2>&1; then
    grep -v 'bootstrap class path' "$OUT/javac.log"
    echo "javac FAILED"
    exit 1
fi
grep -v 'bootstrap class path' "$OUT/javac.log" || true
for c in MainActivity Immich SlideshowEngine SettingsScreen BootReceiver Cfg; do
    test -f "$OUT/classes/com/vitaly/immichframe/$c.class" || { echo "missing class: $c"; exit 1; }
done

echo "[4/5] d8 (min-api $MIN)"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
"$BT/d8" --release --min-api "$MIN" --lib "$AJ_JAVA" \
    --output "$OUT/dex" @"$OUT/classes.txt"

echo "[5/5] package + sign"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q -X "$OUT/unsigned.apk" classes.dex)
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign \
    --ks "$KS" --ks-pass pass:android --key-pass pass:android --ks-key-alias debug \
    --min-sdk-version "$MIN" \
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
    --out "$HERE/$NAME" "$OUT/aligned.apk"

echo "built: $HERE/$NAME"

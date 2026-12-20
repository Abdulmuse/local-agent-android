#!/usr/bin/env bash
# Manual, dependency-free Android build: aapt2 + javac + d8 + zipalign + apksigner.
# No Gradle, no third-party libraries — nothing can merge in extra permissions.
# Requires: JDK 17, Android SDK platform 35 + build-tools 35 (ANDROID_HOME or ~/android-sdk).
set -euo pipefail
cd "$(dirname "$0")"
bash fetch-deps.sh
SDK="${ANDROID_HOME:-$HOME/android-sdk}"
BT="$SDK/build-tools/35.0.0"
AJAR="$SDK/platforms/android-35/android.jar"
OUT="build"
rm -rf "$OUT" && mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

"$BT/aapt2" compile --dir app/src/main/res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$AJAR" \
  --manifest app/src/main/AndroidManifest.xml \
  -A app/src/main/assets \
  --java "$OUT/gen" --min-sdk-version 31 --target-sdk-version 35 \
  "$OUT/res.zip"

find app/src/main/java "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 17 -target 17 -cp "$AJAR:app/libs/sherpa-onnx-1.12.34.jar:app/libs/kotlin-stdlib-1.9.24.jar" -d "$OUT/classes" @"$OUT/sources.txt"
"$BT/d8" --lib "$AJAR" --min-api 31 --output "$OUT/dex" \
  app/libs/sherpa-onnx-1.12.34.jar app/libs/kotlin-stdlib-1.9.24.jar \
  $(find "$OUT/classes" -name '*.class')
(cd "$OUT/dex" && zip -q ../unsigned.apk classes.dex)
# Native libs (arm64 only) if built via ./build-native.sh; APK is rules-only without.
if ls app/src/main/jniLibs/arm64-v8a/*.so >/dev/null 2>&1; then
  mkdir -p "$OUT/lib/arm64-v8a"
  cp app/src/main/jniLibs/arm64-v8a/*.so "$OUT/lib/arm64-v8a/"
  (cd "$OUT" && zip -q -0 unsigned.apk lib/arm64-v8a/*.so)
  echo "Packaged native libs:"; ls -lh "$OUT/lib/arm64-v8a/"
else
  echo "NOTE: no native lib (run ./build-native.sh with NDK) — rules-only APK."
fi

"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

KEYSTORE="${KEYSTORE:-$HOME/.android/localagent-debug.keystore}"
mkdir -p "$(dirname "$KEYSTORE")"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android \
    -alias localagent -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Local Agent Debug" >/dev/null 2>&1
  echo "Generated debug keystore at $KEYSTORE (back it up to keep update identity)"
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android \
  --out "$OUT/local-agent-debug.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify "$OUT/local-agent-debug.apk"
echo "APK: $OUT/local-agent-debug.apk"
"$BT/aapt2" dump permissions "$OUT/local-agent-debug.apk"
sha256sum "$OUT/local-agent-debug.apk"
ls -lh "$OUT/local-agent-debug.apk"

#!/bin/bash
# Build manual ULTRON (sem Gradle), mesma chave debug do JARVIS.
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$HOME/jdk17}"
export PATH="$JAVA_HOME/bin:$PATH"
BT="$HOME/android-sdk/build-tools/35.0.0"
ANDROID_JAR="$HOME/android-sdk/platforms/android-35/android.jar"
OUT="${1:-ultron-v1.apk}"
WORK="$(mktemp -d /tmp/ultron-build-XXXXXX)"
sed 's|<manifest xmlns:android=|<manifest package="com.wxzbuenoo.ultron" xmlns:android=|' \
  android/app/src/main/AndroidManifest.xml > "$WORK/AndroidManifest.xml"
"$BT/aapt2" compile --dir android/app/src/main/res -o "$WORK/res.zip"
mkdir -p "$WORK/gen"
"$BT/aapt2" link -o "$WORK/unsigned.apk" -I "$ANDROID_JAR" \
  --manifest "$WORK/AndroidManifest.xml" --java "$WORK/gen" \
  --min-sdk-version 26 --target-sdk-version 35 \
  -R "$WORK/res.zip" --auto-add-overlay
mkdir -p "$WORK/classes"
javac -cp "$ANDROID_JAR" -d "$WORK/classes" \
  "$WORK/gen/com/wxzbuenoo/ultron/R.java"
"$HOME/kotlinc/bin/kotlinc" -cp "$ANDROID_JAR:$WORK/classes" \
  -jvm-target 17 -d "$WORK/classes" \
  $(find android/app/src/main/java -name '*.kt')
jar cf "$WORK/classes.jar" -C "$WORK/classes" .
mkdir -p "$WORK/dex"
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$WORK/dex" \
  "$WORK/classes.jar" "$HOME/kotlinc/lib/kotlin-stdlib.jar"
(cd "$WORK/dex" && zip -q "$WORK/unsigned.apk" classes.dex)
"$BT/zipalign" -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"
"$BT/apksigner" sign --ks "$HOME/.android/debug.keystore" \
  --ks-pass pass:android --out "$OUT" "$WORK/aligned.apk"
"$BT/apksigner" verify "$OUT"
"$BT/aapt2" dump badging "$OUT" > "$WORK/badging.txt"
head -3 "$WORK/badging.txt"
sha256sum "$OUT"
echo "OK: $OUT"

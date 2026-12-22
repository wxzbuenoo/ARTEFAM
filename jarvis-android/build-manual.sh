#!/bin/bash
# Build manual do JARVIS (sem Gradle): aapt2 + kotlinc + d8 +
# zipalign + apksigner com a mesma chave debug de sempre
# (instala por cima das versões anteriores).
# Uso: ./build-manual.sh [saida.apk]
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$HOME/jdk17}"
export PATH="$JAVA_HOME/bin:$PATH"
BT="$HOME/android-sdk/build-tools/35.0.0"
ANDROID_JAR="$HOME/android-sdk/platforms/android-35/android.jar"
OUT="${1:-jarvis-v34.apk}"
WORK="$(mktemp -d /tmp/jarvis-build-XXXXXX)"
echo "build em $WORK -> $OUT"


# v29: manifest e gradle têm que concordar na versão, senão o APK
# sai com número velho e a autoevolução não instala (armadilha v29).
MANIFEST_CODE=$(grep -o 'android:versionCode="[0-9]*"' app/src/main/AndroidManifest.xml | grep -o '[0-9]*')
GRADLE_CODE=$(grep -o 'versionCode = [0-9]*' app/build.gradle.kts | grep -o '[0-9]*')
if [ "$MANIFEST_CODE" != "$GRADLE_CODE" ]; then
  echo "ERRO: versionCode manifest=$MANIFEST_CODE gradle=$GRADLE_CODE" >&2; exit 1
fi
echo "versão $MANIFEST_CODE conferida (manifest = gradle)"

# Manifest com package (o do projeto usa namespace do Gradle)
sed 's|<manifest xmlns:android=|<manifest package="com.wxzbuenoo.jarvis" xmlns:android=|' \
  app/src/main/AndroidManifest.xml > "$WORK/AndroidManifest.xml"

"$BT/aapt2" compile --dir app/src/main/res -o "$WORK/res.zip"
mkdir -p "$WORK/gen"
"$BT/aapt2" link -o "$WORK/unsigned.apk" -I "$ANDROID_JAR" \
  --manifest "$WORK/AndroidManifest.xml" --java "$WORK/gen" \
  --min-sdk-version 26 --target-sdk-version 35 \
  -R "$WORK/res.zip" --auto-add-overlay

mkdir -p "$WORK/classes"
javac -cp "$ANDROID_JAR" -d "$WORK/classes" \
  "$WORK/gen/com/wxzbuenoo/jarvis/R.java"
# shellcheck disable=SC2046
"$HOME/kotlinc/bin/kotlinc" -cp "$ANDROID_JAR:$WORK/classes" \
  -jvm-target 17 -d "$WORK/classes" \
  $(find app/src/main/java -name '*.kt')
jar cf "$WORK/classes.jar" -C "$WORK/classes" .

mkdir -p "$WORK/dex"
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$WORK/dex" \
  "$WORK/classes.jar" "$HOME/kotlinc/lib/kotlin-stdlib.jar"
(cd "$WORK/dex" && zip -q "$WORK/unsigned.apk" classes.dex)

"$BT/zipalign" -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"
"$BT/apksigner" sign --ks "$HOME/.android/debug.keystore" \
  --ks-pass pass:android --out "$OUT" "$WORK/aligned.apk"
"$BT/apksigner" verify "$OUT"
"$BT/aapt2" dump badging "$OUT" | head -3
sha256sum "$OUT"
echo "OK: $OUT (work em $WORK)"

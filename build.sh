#!/bin/bash
# 构建极米 Z4X 语音输入法（Android 4.3 / SDK 18）
# 依赖：JDK、Android SDK（android-14 的 aapt/zipalign/apksigner/d8、android.jar、ecj.jar）
set -e

SDK="${ANDROID_SDK:-$HOME/sdk}"
BT="$SDK/android-14"
PLAT="${ANDROID_JAR:-$SDK/android-33-ext4/android.jar}"
PRJ="$(cd "$(dirname "$0")" && pwd)"
OUT="$PRJ/build"

rm -rf "$OUT"; mkdir -p "$OUT/classes"

java -jar "$SDK/ecj.jar" -nowarn -encoding UTF-8 -source 8 -target 8 \
  -bootclasspath "$PLAT" -d "$OUT/classes" $(find "$PRJ/src" -name '*.java')

"$BT/d8" --min-api 18 --lib "$PLAT" --output "$OUT" $(find "$OUT/classes" -name '*.class')

"$BT/aapt" package -f -M "$PRJ/AndroidManifest.xml" -S "$PRJ/res" -A "$PRJ/assets" -I "$PLAT" -F "$OUT/base.apk"
cd "$OUT" && "$BT/aapt" add base.apk classes.dex >/dev/null
"$BT/zipalign" -f 4 base.apk aligned.apk
"$BT/apksigner" sign --ks "$PRJ/debug.keystore" --ks-pass pass:android \
  --min-sdk-version 18 --out "$PRJ/voiceime.apk" aligned.apk
ls -lh "$PRJ/voiceime.apk"
"$BT/aapt" dump badging "$PRJ/voiceime.apk" | head -8

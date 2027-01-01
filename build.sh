#!/bin/bash
# 极米语音输入法构建脚本：ECJ 编译 → d8 → aapt 打包 → zipalign → apksigner 签名
#
# 依赖：JDK 8+、Android SDK（android.jar / d8 / aapt / zipalign / apksigner）、ecj.jar
# 用法：export ANDROID_SDK=~/sdk  &&  ./build.sh
set -e

PRJ="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_SDK:-$HOME/sdk}"
BT="$SDK/android-14"
PLAT="${ANDROID_JAR:-$SDK/android-33-ext4/android.jar}"
OUT="$PRJ/build"

if [ ! -f "$PLAT" ]; then
  echo "找不到 android.jar：$PLAT"\n  echo "请设置 ANDROID_SDK 或 ANDROID_JAR"
  exit 1
fi

rm -rf "$OUT"; mkdir -p "$OUT/classes"

java -jar "$SDK/ecj.jar" -nowarn -encoding UTF-8 -source 8 -target 8 \
  -bootclasspath "$PLAT" -d "$OUT/classes" $(find "$PRJ/src" -name '*.java')

"$BT/d8" --min-api 18 --lib "$PLAT" --output "$OUT" $(find "$OUT/classes" -name '*.class')

"$BT/aapt" package -f -M "$PRJ/AndroidManifest.xml" -S "$PRJ/res" -I "$PLAT" -F "$OUT/base.apk"
cd "$OUT" && "$BT/aapt" add base.apk classes.dex >/dev/null
"$BT/zipalign" -f 4 base.apk aligned.apk
"$BT/apksigner" sign --ks "$PRJ/debug.keystore" --ks-pass pass:android \
  --min-sdk-version 18 --out "$PRJ/voiceime.apk" aligned.apk

ls -lh "$PRJ/voiceime.apk"
"$BT/aapt" dump badging "$PRJ/voiceime.apk" | head -10

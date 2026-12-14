#!/usr/bin/env bash
# 用本机便携 JDK + Android SDK 构建工具直接编译 APK（不依赖 Gradle 网络下载）。
set -euo pipefail

TOOLS=/e/wb-apk-tools
BUILD=/e/wb-apk-build
PROJECT="/e/workbuddy工作空间/2026-12-11-14-05-13/WirelessAmapLauncher"
SRC="$PROJECT/app/src/main"
OUT_APK="$PROJECT/WirelessAmapLauncher-v1.0.apk"

JDK=$(find "$TOOLS" -maxdepth 1 -type d -name 'jdk*' | head -1)
SDK="$TOOLS/android-sdk"
BT=$(find "$SDK/build-tools" -maxdepth 1 -type d -name '36.*' | sort -V | tail -1)
PLATFORM=$(find "$SDK/platforms" -maxdepth 1 -type d -name 'android-36' | head -1)
ANDROID_JAR="$PLATFORM/android.jar"

echo "JDK      = $JDK"
echo "BT       = $BT"
echo "ANDROID  = $ANDROID_JAR"

rm -rf "$BUILD"
mkdir -p "$BUILD"/{res,src,gen,classes,dex}
cp -r "$SRC/res/." "$BUILD/res/"
cp -r "$SRC/java/." "$BUILD/src/"

echo "[1/7] aapt2 compile"
"$BT/aapt2.exe" compile --dir "$BUILD/res" -o "$BUILD/compiled.zip"

echo "[2/7] aapt2 link"
"$BT/aapt2.exe" link \
  -o "$BUILD/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$SRC/AndroidManifest.xml" \
  --java "$BUILD/gen" \
  --min-sdk-version 26 \
  --target-sdk-version 36 \
  --version-code 1 \
  --version-name 1.0 \
  "$BUILD/compiled.zip"

echo "[3/7] javac"
SOURCES=$(find "$BUILD/src" "$BUILD/gen" -name '*.java' | tr '\n' ' ')
"$JDK/bin/javac.exe" -encoding UTF-8 -source 17 -target 17 \
  -cp "$ANDROID_JAR" -d "$BUILD/classes" $SOURCES

echo "[4/7] d8"
CLASSES=$(find "$BUILD/classes" -name '*.class' | tr '\n' ' ')
"$JDK/bin/java.exe" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  --lib "$ANDROID_JAR" --min-api 26 --output "$BUILD/dex" $CLASSES

echo "[5/7] package dex"
"$JDK/bin/jar.exe" uf "$BUILD/base.apk" -C "$BUILD/dex" classes.dex

echo "[6/7] zipalign + sign"
"$BT/zipalign.exe" -f -p 4 "$BUILD/base.apk" "$BUILD/aligned.apk"
if [ ! -f "$BUILD/debug.jks" ]; then
  "$JDK/bin/keytool.exe" -genkeypair \
    -keystore "$BUILD/debug.jks" -storepass android -keypass android \
    -alias androiddebugkey -dname "CN=Android Debug,O=Android,C=US" \
    -validity 10000 -keyalg RSA >/dev/null 2>&1
fi
"$JDK/bin/java.exe" -jar "$BT/lib/apksigner.jar" sign \
  --ks "$BUILD/debug.jks" --ks-pass pass:android --key-pass pass:android \
  --min-sdk-version 21 \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$OUT_APK" "$BUILD/aligned.apk"

echo "[7/7] verify"
"$JDK/bin/java.exe" -jar "$BT/lib/apksigner.jar" verify --verbose --print-certs "$OUT_APK"
ls -lh "$OUT_APK"
echo "BUILD_OK: $OUT_APK"

#!/usr/bin/env bash
# 手机蓝牙桥 · 无 Gradle 构建脚本（aapt2 + javac + d8 + apksigner）
set -euo pipefail

SDK="${ANDROID_SDK:-${ANDROID_HOME:-/home/user/android-sdk}}"
if [ -x /home/user/jdk17/bin/javac ]; then export JAVA_HOME=/home/user/jdk17; export PATH="$JAVA_HOME/bin:$PATH"; fi
BT="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
ROOT="$(cd "$(dirname "$0")" && pwd)"
MAIN="$ROOT/app/src/main"
OUT="$ROOT/build"
DIST="$ROOT/../../dist"
APK_NAME="手机蓝牙桥-v1.0.apk"

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$DIST"

echo "[1/6] aapt2 compile"
"$BT/aapt2" compile --dir "$MAIN/res" -o "$OUT/res.zip"

echo "[2/6] aapt2 link"
"$BT/aapt2" link -o "$OUT/base.apk" \
  -I "$PLATFORM" \
  --manifest "$MAIN/AndroidManifest.xml" \
  -R "$OUT/res.zip" \
  -A "$MAIN/assets" \
  --java "$OUT/gen" \
  --min-sdk-version 26 \
  --target-sdk-version 34 \
  --version-code 1 \
  --version-name 1.0 \
  --auto-add-overlay

echo "[3/6] javac"
find "$MAIN/java" "$OUT/gen" -name "*.java" > "$OUT/sources.txt"
javac -encoding UTF-8 -source 1.8 -target 1.8 \
  -bootclasspath "$PLATFORM:$BT/core-lambda-stubs.jar" -classpath "$PLATFORM" \
  -d "$OUT/classes" @"$OUT/sources.txt" 2>&1 | grep -v "bootstrap class path" | grep -v "^warning:" | grep -v "^Note:" || true
test -n "$(find "$OUT/classes" -name '*.class' | head -1)"

echo "[4/6] d8"
find "$OUT/classes" -name "*.class" > "$OUT/classes.txt"
"$BT/d8" --lib "$PLATFORM" --min-api 26 --release --output "$OUT/dex" @"$OUT/classes.txt"

echo "[5/6] package + zipalign"
python3 "$ROOT/tools_pack.py" "$OUT/base.apk" "$OUT/dex/classes.dex" "$OUT/unsigned.apk"
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "[6/6] sign"
KS="$OUT/btbridge.keystore"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias btbridge \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=BTBridge, OU=Personal, O=BTBridge, L=Xingtai, ST=Hebei, C=CN" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android --ks-key-alias btbridge \
  --out "$DIST/$APK_NAME" "$OUT/aligned.apk"
"$BT/apksigner" verify --print-certs "$DIST/$APK_NAME" | head -5
ls -lh "$DIST/$APK_NAME"
echo "BUILD OK -> $DIST/$APK_NAME"

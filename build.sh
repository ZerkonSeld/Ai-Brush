#!/usr/bin/env sh
set -eu

echo "=== AI Brush Build Script ==="
./gradlew :app:assembleDebug --console=plain

APK_SRC="app/build/outputs/apk/debug/app-debug.apk"
VERSION_NAME=$(grep -oE 'versionName = "[^"]+"' app/build.gradle.kts | head -n1 | cut -d'"' -f2)
VERSION_CODE=$(grep -oE 'versionCode = [0-9]+' app/build.gradle.kts | head -n1 | awk '{print $3}')
OUT_DIR="dist"
mkdir -p "$OUT_DIR"
OUT_APK="$OUT_DIR/AI-Brush-v${VERSION_NAME}-vc${VERSION_CODE}.apk"
cp "$APK_SRC" "$OUT_APK"

echo "versionCode=$VERSION_CODE"
echo "versionName=$VERSION_NAME"
echo "apk=$OUT_APK"
sha256sum "$OUT_APK"

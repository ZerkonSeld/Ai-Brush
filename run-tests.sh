#!/usr/bin/env sh
set -eu

echo "=== AI Brush Test Runner ==="
./gradlew :app:testDebugUnitTest --console=plain
echo "=== Tes selesai ==="

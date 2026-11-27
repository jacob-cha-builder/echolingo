#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT_DIR"

VERSION="$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts | head -n 1)"
if [[ -z "$VERSION" ]]; then
  echo "Failed to read versionName from app/build.gradle.kts" >&2
  exit 1
fi

TAG="v$VERSION"
APK="dist/EchoLingo-$TAG.apk"
NOTES="${1:-EchoLingo $TAG release}"

echo "Building EchoLingo $TAG..."
JAVA_HOME="$ROOT_DIR/.toolchain/jdk/Contents/Home" \
  "$ROOT_DIR/.toolchain/gradle-9.9.1/bin/gradle" :app:assembleDebug --offline --no-daemon

if [[ ! -f "$APK" ]]; then
  echo "Expected APK not found: $APK" >&2
  exit 1
fi

echo "Publishing GitHub Release $TAG ($APK)..."
if gh release view "$TAG" >/dev/null 2>&1; then
  gh release upload "$TAG" "$APK" --clobber
  gh release edit "$TAG" --notes "$NOTES"
else
  gh release create "$TAG" "$APK" --title "EchoLingo $TAG" --notes "$NOTES"
fi

echo "Done! Release $TAG published."

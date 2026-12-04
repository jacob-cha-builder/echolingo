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

ASSETS=("$APK")

# Generate verified binary delta patches from up to 2 most recent prior APKs in dist/
mapfile -t PREV_APKS < <(ls -1t dist/EchoLingo-v*.apk 2>/dev/null | grep -v "EchoLingo-$TAG.apk" | head -n 2 || true)
for PREV_APK in "${PREV_APKS[@]}"; do
  PREV_VER="$(basename "$PREV_APK" | sed -E 's/^EchoLingo-v(.*)\.apk$/\1/')"
  if [[ -n "$PREV_VER" && "$PREV_VER" != "$VERSION" ]]; then
    PATCH_OUT="dist/patch-from-v${PREV_VER}-to-v${VERSION}.elpatch"
    echo "Generating delta patch $PREV_VER -> $VERSION..."
    python3 "$ROOT_DIR/scripts/make_patch.py" "$PREV_APK" "$APK" "$PATCH_OUT" --verify
    ASSETS+=("$PATCH_OUT")
  fi
done

echo "Publishing GitHub Release $TAG (${ASSETS[*]})..."
if gh release view "$TAG" >/dev/null 2>&1; then
  gh release upload "$TAG" "${ASSETS[@]}" --clobber
  gh release edit "$TAG" --notes "$NOTES"
else
  gh release create "$TAG" "${ASSETS[@]}" --title "EchoLingo $TAG" --notes "$NOTES"
fi

echo "Done! Release $TAG published."

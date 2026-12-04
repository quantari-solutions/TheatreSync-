#!/usr/bin/env bash
# Builds an installable debug APK -> dist/TheatreSync-debug.apk
set -euo pipefail
source "$(dirname "$0")/_android-env.sh"
./gradlew --no-daemon :app:assembleDebug :app:assembleRelease "$@"
mkdir -p "$REPO_ROOT/dist"
cp app/build/outputs/apk/debug/app-arm64-v8a-debug.apk "$REPO_ROOT/dist/TheatreSync-debug.apk"
# Optimised (R8) build for phones (arm64): smaller and smoother. This is the one to install for real use.
cp app/build/outputs/apk/release/app-arm64-v8a-release.apk "$REPO_ROOT/dist/TheatreSync.apk"
# Files the app serves straight from itself must not be compressed (0.7.12: the live intro page was, and vanished).
if unzip -v "$REPO_ROOT/dist/TheatreSync.apk" | grep -E '\.html$' | grep -vq ' Stored '; then
  echo "BUILD CHECK FAILED: an .html resource is compressed in the APK"; unzip -v "$REPO_ROOT/dist/TheatreSync.apk" | grep -E '\.html$'; exit 1
fi
echo ">> APKs: dist/TheatreSync.apk (optimised, install this) and dist/TheatreSync-debug.apk"

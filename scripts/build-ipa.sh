#!/usr/bin/env bash
# Builds the real iPhone/iPad app (not the simulator) on a Mac with Xcode and packs it as an unsigned
# dist/TheatreSync.ipa. Unsigned on purpose: SideStore signs it on the phone with the owner's own free Apple ID
# (no paid Apple Developer account, owner: free tier only). Runs on GitHub's free Mac runners (.github/workflows/ios.yml).
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT="$PWD"; DD="${RUNNER_TEMP:-/tmp}/tsdd-device"; mkdir -p "$ROOT/dist"
cd ios/TheatreSync.swiftpm
set +e
xcodebuild -scheme TheatreSync -destination 'generic/platform=iOS' -configuration Release -derivedDataPath "$DD" \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" build > "$ROOT/dist/ipa-build.log" 2>&1
RC=$?
set -e
grep -E "error:|BUILD (SUCCEEDED|FAILED)" "$ROOT/dist/ipa-build.log" | head -60 || true
[ $RC = 0 ] || { echo "iPhone BUILD FAILED"; tail -60 "$ROOT/dist/ipa-build.log"; exit 1; }
APP=$(find "$DD/Build/Products" -path "*iphoneos*" -maxdepth 3 -name "*.app" | head -1)
[ -n "$APP" ] || { echo "No .app in $DD/Build/Products"; find "$DD/Build/Products" -maxdepth 3; exit 1; }
echo "App: $APP"
STAGE=$(mktemp -d); mkdir "$STAGE/Payload"; cp -R "$APP" "$STAGE/Payload/"
(cd "$STAGE" && zip -qry "$ROOT/dist/TheatreSync.ipa" Payload)
/usr/libexec/PlistBuddy -c "Print :CFBundleShortVersionString" "$APP/Info.plist" > "$ROOT/dist/ipa-version.txt"
/usr/libexec/PlistBuddy -c "Print :CFBundleVersion" "$APP/Info.plist" >> "$ROOT/dist/ipa-version.txt"
ls -la "$ROOT/dist/TheatreSync.ipa"; cat "$ROOT/dist/ipa-version.txt"

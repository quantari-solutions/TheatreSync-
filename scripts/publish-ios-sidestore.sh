#!/usr/bin/env bash
# Publishes an iPhone build (from the "iPhone app (IPA)" job of .github/workflows/ios.yml) for SideStore:
# copies it to releases/ios/TheatreSync.ipa and writes releases/sidestore.json, the SideStore/AltStore "source"
# the owner adds once in SideStore. SideStore then offers each new version as an update.
# Usage: scripts/publish-ios-sidestore.sh path/to/TheatreSync.ipa "What's new, in plain words"
set -euo pipefail
cd "$(dirname "$0")/.."
ipa="${1:?TheatreSync.ipa}"; notes="${2:-}"
base="https://raw.githubusercontent.com/quantari-solutions/TheatreSync-/main/releases"
pkg=ios/TheatreSync.swiftpm/Package.swift
ver=$(sed -n 's/.*displayVersion: "\(.*\)".*/\1/p' "$pkg"); build=$(sed -n 's/.*bundleVersion: "\(.*\)".*/\1/p' "$pkg")
# The IPA must be the version being announced (the Android 0.7.9 lesson).
inner=$(unzip -p "$ipa" 'Payload/*.app/Info.plist' | python3 -c "import plistlib,sys; p=plistlib.loads(sys.stdin.buffer.read()); print(p['CFBundleShortVersionString'], p['CFBundleVersion'])")
[ "$inner" = "$ver $build" ] || { echo "REFUSED: IPA is $inner, Package.swift says $ver $build"; exit 1; }
mkdir -p releases/ios && cp "$ipa" releases/ios/TheatreSync.ipa
size=$(stat -c%s releases/ios/TheatreSync.ipa)
python3 - "$ver" "$build" "$size" "$notes" "$base" <<'PY'
import json, sys, datetime
ver, build, size, notes, base = sys.argv[1:]
today = datetime.date.today().isoformat()
version = {"version": ver, "buildVersion": build, "date": today, "localizedDescription": notes,
           "downloadURL": f"{base}/ios/TheatreSync.ipa", "size": int(size), "minOSVersion": "17.0"}
app = {"name": "TheatreSync", "bundleIdentifier": "com.theatresync.ios", "developerName": "Quantari Solutions",
       "subtitle": "Picture on the big screen, sound in your headphones",
       "localizedDescription": "Cast to your TV and hear it in your headphones, perfectly in step.",
       "iconURL": f"{base}/ios/icon.png", "tintColor": "#E8B84A",
       "version": ver, "versionDate": today, "versionDescription": notes, "downloadURL": version["downloadURL"], "size": int(size),
       "versions": [version]}
src = {"name": "TheatreSync", "identifier": "com.quantari.theatresync.source", "sourceURL": f"{base}/sidestore.json",
       "iconURL": f"{base}/ios/icon.png", "apps": [app], "news": []}
json.dump(src, open("releases/sidestore.json", "w"), indent=2)
PY
echo ">> releases/ios/TheatreSync.ipa ($size bytes, $ver build $build) and releases/sidestore.json ready: commit and push."

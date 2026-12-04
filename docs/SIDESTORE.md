# TheatreSync on iPhone/iPad with SideStore (free)

SideStore installs real iPhone apps (IPA files) without Swift Playgrounds, signed with **your own free Apple ID**,
and offers updates with an **Update** button. No paid Apple Developer account. Facts from
[docs.sidestore.io](https://docs.sidestore.io/docs/installation/prerequisites) (December 2026).

## What you need (once)
- iPhone/iPad on iOS 17 or later (TheatreSync's minimum; SideStore itself needs 15+), with a passcode.
- A computer, **only for the first install**: Windows 8+, macOS, Linux or a Chromebook. Windows also needs
  iTunes or the Apple Devices app.
- Your Apple ID, and Wi-Fi.
- The free **LocalDevVPN** app from the App Store (SideStore needs it switched on to install, update or refresh).

## Install SideStore (about 10 minutes)
1. On the computer, download **iloader** from https://iloader.app and open it.
2. Connect the iPhone with a cable, unlock it, tap **Trust**.
3. In iloader: sign in with your Apple ID (exactly as typed, it's case-sensitive), pick your iPhone,
   choose **Install SideStore (Stable)**.
4. On the iPhone: Settings → General → VPN & Device Management → your Apple ID → **Trust**.
   (On some iOS versions also: Settings → Privacy & Security → **Developer Mode** on, then restart.)
5. Open **LocalDevVPN** and connect. Open **SideStore**, sign in with the same Apple ID, tap the **7 DAYS** counter.

## Add TheatreSync
1. In SideStore: **Sources → +** and paste:
   `https://raw.githubusercontent.com/quantari-solutions/TheatreSync-/main/releases/sidestore.json`
2. Open the TheatreSync source and tap **Get** / **Free** (LocalDevVPN on).
3. Updates: when there's a new version, SideStore shows **Update**. Tap it (LocalDevVPN on).

## Good to know
- Free Apple ID apps last **7 days**; SideStore refreshes them in the background (keep LocalDevVPN on, or open
  SideStore and tap the 7 DAYS counter now and then). If one expires, it just won't open until refreshed; nothing is lost.
- Free Apple ID limits: **3 apps at a time** (SideStore counts as one) and **10 new app IDs a week**.
- Updating or resetting the iPhone can expire SideStore's pairing file; SideStore's guide explains replacing it.
- The old Swift Playgrounds way still works; you don't need both.

## How the IPA is made (for Claude)
`.github/workflows/ios.yml` job **ipa** (GitHub's free Mac) runs `scripts/build-ipa.sh`: Xcode builds the real
device app from `ios/TheatreSync.swiftpm` unsigned (`CODE_SIGNING_ALLOWED=NO`) and zips `Payload/TheatreSync.app`
as `TheatreSync.ipa` (artifact **TheatreSync-ipa**). SideStore signs it on the phone. To publish: download that
artifact from the run on `main`, then `scripts/publish-ios-sidestore.sh TheatreSync.ipa "notes"` (refuses an IPA
whose version doesn't match `Package.swift`), which writes `releases/ios/TheatreSync.ipa` and the source
`releases/sidestore.json`; commit through a release PR.

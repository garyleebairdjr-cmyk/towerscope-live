# TowerScope Live on iPhone

This is my plan and checklist for getting TowerScope Live onto the App Store. The code is ready to build on
a Mac; the Apple account steps below still need doing.

## What the iPhone version can and can't do

I want to be upfront about this, because it's very different from Android.

Apple doesn't give apps a way to see which cell tower an iPhone is connected to, the cell ID, the
neighbouring cells, or signal strength (RSRP, RSRQ, SINR and the rest). The carrier details Apple used to
offer (`CTCarrier`) were deprecated in iOS 16 with no replacement. What an app can still read is the network
type, such as LTE or 5G. References:
[CTTelephonyNetworkInfo](https://developer.apple.com/documentation/coretelephony/cttelephonynetworkinfo) and
[serviceSubscriberCellularProviders (deprecated)](https://developer.apple.com/documentation/coretelephony/cttelephonynetworkinfo/servicesubscribercellularproviders).

So on iPhone, TowerScope Live offers:

- Your location while the app is open, to find the towers recorded near you in OpenCelliD and show how far
  away they are and which way to face (with the compass)
- Your network type (LTE, 5G and so on), when iOS reports it
- The full speed test (it asks before using mobile data)
- A clear note in the app that it can't see your serving tower or live signal, and that the Android app can

It does not offer, and doesn't pretend to:

- The tower you're actually connected to, cell ID, PCI or TAC
- Live signal strength or quality
- A list of cells the phone can hear
- Background location or long-term history (the same as the Google Play edition)

I won't use private APIs, Field Test Mode tricks, or anything else to get around this.

## How it compares

| | iPhone (App Store) | Android (Google Play) | Android (open source) |
|---|---|---|---|
| Price | Free 7-day trial, then $1.99 once | Free 7-day trial, then $1.99 once | Free |
| Identifies your serving tower | No (iOS doesn't allow it) | Yes | Yes |
| Live signal strength | No | Yes | Yes |
| Nearby towers from OpenCelliD | Yes | Yes | Yes |
| Distance and direction | To the nearest known tower | To your serving tower | To your serving tower |
| Speed test | Yes | Yes | Yes |
| Location | Precise, only while the app is open | Precise, only while the app is open | Precise, plus optional background recording |
| History and export | No | No | Optional |
| Bundle or package ID | `com.wildhorsepm.towerscope` | `io.towerscope.live` | `io.towerscope.android` |

More in [EDITIONS.md](EDITIONS.md).

## Building it

This Ubuntu machine can't build an iPhone app; that takes a Mac with Xcode, or the macOS job on GitHub
Actions (`.github/workflows/ios.yml`). On Linux I can only check that the shared Kotlin code compiles
(`./gradlew :shared:compileKotlinMetadata :shared:compileIosMainKotlinMetadata :shared:testAndroidHostTest`).

On a Mac:

```bash
brew install xcodegen
cd iosApp
echo 'DEVELOPMENT_TEAM = YOURTEAMID' > Signing.local.xcconfig   # gitignored
xcodegen                                      # generates TowerScope.xcodeproj
open TowerScope.xcodeproj                     # pick an iPhone, then Run
```

- **Xcode version.** Since April 28, 2026, App Store uploads must be built with Xcode 26 or later and the iOS 26
  SDK ([Apple](https://developer.apple.com/news/upcoming-requirements/?id=04282026a)). The app still runs on
  iOS 16 and newer; that's only the deployment target.
- **Java:** the Xcode build step runs Gradle, so a JDK must be visible to Xcode (for Homebrew's `openjdk@21`,
  link it into `/Library/Java/JavaVirtualMachines`). Plain-language steps for building it yourself are on the
  wiki's [Installing on iPhone](https://github.com/garyleebairdjr-cmyk/towerscope-live/wiki/Installing-on-iPhone) page.
- **Bundle ID:** `com.wildhorsepm.towerscope` (the Android app IDs are different and haven't changed).
  **Team ID:** `YOUR_APPLE_TEAM_ID` in the committed `Signing.xcconfig`; the real one goes in
  `Signing.local.xcconfig`.
- **Testing purchases without App Store Connect.** The Run scheme uses `iosApp/TowerScope/TowerScope.storekit`,
  a local StoreKit configuration with both products. In Xcode, Debug, StoreKit, Manage Transactions lets you
  refund, delete or expire test purchases. A real sandbox purchase needs the products created in App Store
  Connect first.
- **Encryption.** `Info.plist` sets `ITSAppUsesNonExemptEncryption` to false: the app only uses the HTTPS
  built into iOS.

## The account: Wildhorse Performance LLC, and I publish

I'm not enrolling in the Apple Developer Program myself. TowerScope Live goes out on the Wildhorse
Performance LLC team, which is an Organization account (Team ID `34C3WF9YLQ`). Art (Carlos Nevarez) is the
Account Holder, and the team already has other apps on it. I'm an **Admin** on that team, so I do the App ID,
App Store Connect record, signing, TestFlight and submission work. The code stays in my GitHub repo.

**The seller name** on the App Store will be the team's legal name, Wildhorse Performance LLC. It won't be my
name.

**The App ID** `com.wildhorsepm.towerscope` is registered on the team as an explicit ID, to match the team's
other apps. In-App Purchase is on by default for an explicit App ID. The app doesn't need Push Notifications,
Background Modes, Associated Domains or Sign in with Apple.

### What only Art can do (Account Holder)

- Sign and renew the **Paid Apps agreement**, which has to be active before the $1.99 unlock can be sold
  ([agreements](https://developer.apple.com/help/app-store-connect/manage-agreements/sign-and-update-agreements/)).
- Banking, tax forms and payouts. **Apple pays the $1.99 proceeds to the team's bank account, not mine.**
- Renew the membership ($99 a year, [Apple Developer Program](https://developer.apple.com/programs/)).
- Request App Store Connect API access, if it isn't on, before anyone can create a Team API key for CI.

**A decision for Art and me, not for the code:** who keeps the App Store proceeds, and whether and how we
share them. Apple will pay the team's bank account. The app can't split payments, so we'll agree this between us.

## The trial and the unlock (StoreKit 2)

The iPhone offer matches Google Play: free to download, 7 days of everything, then a one-time $1.99 unlock.

Apple has no built-in free trial for a one-time purchase, but App Store Review Guideline 3.1.1 allows a free,
time-based trial for a non-subscription app through a free (Price Tier 0) non-consumable named "XX-day Trial"
([guidelines](https://developer.apple.com/app-store/review/guidelines/)). So there are two products:

| Product ID | Type | Price | Reference name |
|---|---|---|---|
| `towerscope_7_day_trial` | Non-consumable | Free (Tier 0) | 7-day Trial |
| `towerscope_unlock` | Non-consumable | $1.99 (US) | TowerScope Live Unlock |

How it works in the app (`iosApp/TowerScope/StoreKitBridge.swift`):

- On first launch, the app shows what the trial includes **before** it starts: it lasts 7 days, the app stops
  working when it ends until you unlock it, and the full version is a one-time purchase at the price from the
  App Store (shown in the local currency). It says it isn't a subscription and nothing renews.
- "Start my free 7-day trial" gets the free trial product. Its purchase date is the start of the trial, so it
  follows the person's Apple Account.
- If the trial product isn't available, the app falls back to a start date kept on the device (Keychain and
  UserDefaults). That can be reset on a new device, and the paywall says so. I don't claim it can't be reset.
- The app is unlocked whenever `Transaction.currentEntitlements` includes `towerscope_unlock`. It listens to
  `Transaction.updates` and finishes verified transactions. **Restore purchase** is always on the paywall.

The text the paywall shows before the trial:

> Everything in the app is included during the trial. It lasts 7 days from when you start it. When it ends,
> the app stops working until you unlock it with a one-time purchase of $1.99. This is not a subscription,
> and nothing renews or charges you automatically.

## Privacy

- `Info.plist` asks only for location **when in use**. There's no "always" purpose string and no background
  location mode.
- The purpose string says what's true: "While the app is open, TowerScope uses your location to find the
  cell towers recorded near you in OpenCelliD and show how far away they are and which way to face. iPhones
  don't let apps read which tower you're connected to."
- `iosApp/TowerScope/PrivacyInfo.xcprivacy` declares precise location, used for app functionality only, not
  linked to identity, no tracking. It's declared as precise because the OpenCelliD area search is centred on
  your position. TODO: compare its required-reason API entries with Xcode's privacy report on the first archive.
- **App Privacy answers in App Store Connect** should match ([App privacy details](https://developer.apple.com/app-store/app-privacy-details/)):
  Precise Location, App Functionality, not linked to you, not used for tracking. Purchases go through Apple.
  Nothing else is collected. See [PRIVACY.md](PRIVACY.md).

## Signing on CI (later, never in git)

- `iosApp/fastlane/` has placeholder `Appfile`, `Matchfile` and `Fastfile`. Certificates and profiles live in
  a **private** repo managed by [fastlane match](https://docs.fastlane.tools/actions/match/), never in this
  public one. The first `match` run happens once, and is easiest on a Mac.
- Use a **Team** App Store Connect API key, not an Individual key: fastlane notes that Individual keys can't
  call the provisioning endpoints match needs ([fastlane](https://docs.fastlane.tools/app-store-connect-api/)).
- GitHub secrets on `garyleebairdjr-cmyk/towerscope-live`, once they exist:

| Secret | What it is |
|---|---|
| `ASC_KEY_ID` | App Store Connect API key ID |
| `ASC_ISSUER_ID` | App Store Connect issuer ID |
| `ASC_KEY_P8_BASE64` | The `.p8` key file, base64-encoded |
| `MATCH_PASSWORD` | Encryption password for the match repo |
| `MATCH_GIT_URL` | URL of the private certificates repo |
| `MATCH_GIT_BASIC_AUTHORIZATION` | base64 of `username:token` with read access to that repo |
| `APPLE_TEAM_ID` | The team's ID, `34C3WF9YLQ` |

- Real keys never go in git, in a gist, or in a chat. The `.gitignore` blocks `.p8`, `.p12`, `.cer` and
  provisioning profiles.
- The iOS workflow's simulator job needs none of these. The TestFlight job only runs when started by hand,
  and skips with a notice if any secret is missing.

## TestFlight versus Google Play testing

They work differently, and Apple has no 12-tester, 14-day rule (that's a Google Play requirement for new
personal accounts). Details are in [TESTERS.md](TESTERS.md).

## Checklist (Gary, and Art where noted)

Done:

- [x] The account is an **Organization**: Wildhorse Performance LLC, Team ID `34C3WF9YLQ`.
- [x] I'm on the team as **Admin**.
- [x] The explicit App ID `com.wildhorsepm.towerscope` is registered on the team.

Still to do:

1. I create the App Store Connect app record with the bundle ID `com.wildhorsepm.towerscope`. The seller is
   Wildhorse Performance LLC.
2. Art, as Account Holder, makes sure the Paid Apps agreement is active and banking and tax are finished, and
   keeps the membership renewed.
3. Art and I agree what happens to the $1.99 proceeds. Apple pays the team's bank account; the app can't
   split it.
4. I make a **private** git repo for the fastlane match certificates (not this one), then run
   `bundle exec fastlane match appstore` once to fill it. That's easiest on a Mac.
   Without a Mac, I can do that one run by hand on a GitHub macOS runner from a **private** repo, with the
   same secrets stored there and a token that can write to the certificates repo. Afterwards I remove that
   job and token. The TestFlight job here only ever reads the certificates.
5. Art requests App Store Connect API access if it isn't on. I create a **Team** API key, download the `.p8`
   once, and add the secrets above to GitHub myself. Never pasted into a chat
   ([creating API keys](https://developer.apple.com/documentation/appstoreconnectapi/creating-api-keys-for-app-store-connect-api)).
6. If I build on a Mac, I put `DEVELOPMENT_TEAM = 34C3WF9YLQ` in `iosApp/Signing.local.xcconfig` (gitignored).
7. I add an app icon to the Xcode project, which doesn't have one yet. App Store uploads need it.
8. I create the two In-App Purchase products once the Paid Apps agreement is active, then test with sandbox
   and TestFlight on a real iPhone.
9. Internal TestFlight first, then an external group (its first build goes through TestFlight App Review),
   then App Review for the public listing.
10. I fill in the App Privacy answers, check the location purpose string, and submit when the build is honest
    and complete.

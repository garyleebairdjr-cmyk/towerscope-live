# TowerScope Live privacy policy (Google Play and App Store editions)

**Draft.** Effective date: [EFFECTIVE DATE]

This policy covers **TowerScope Live** as distributed on Google Play (package `io.towerscope.live`) and on
the Apple App Store (bundle ID `com.wildhorsepm.towerscope`). The two work the same way except where the
[iPhone section](#on-iphone) says otherwise. The open-source Android edition you can build or download from
GitHub works differently; see [EDITIONS.md](EDITIONS.md).

## Who I am

I'm Gary Lee Baird Jr., and I make TowerScope Live on my own. If you have a question about this policy or
about your data, write to me at [CONTACT EMAIL].

## The short version

- TowerScope Live shows the cell tower your phone is using, how strong the signal is, and how fast your
  connection is.
- It uses your location only while the app is open on your screen. It never runs in the background.
- It doesn't keep a history of where you've been, and it has no way to export one.
- It doesn't need an account, shows no ads, and has no analytics or tracking code.
- I don't sell personal data. I don't receive your readings at all: they stay on your phone.

## Permissions and why the app asks for them

The app explains each permission on its own screen first, and Android only asks after you tap **Continue**.

| Permission | What it's used for |
|---|---|
| Location (precise) | Android only tells an app which cell tower the phone is connected to when the app has precise location. TowerScope also uses your position to work out the distance and direction to the tower. Android also requires it before it lets any app list nearby Wi-Fi networks. Used only while the app is open. |
| Phone (`READ_PHONE_STATE`) | Optional. Android's dialog calls this "make and manage phone calls", but TowerScope only reads the network type (for example LTE or 5G), whether 5G is active, and carrier-aggregation bandwidths. It is never used to read your phone number, calls, contacts or call log, and never to identify you. The app works without it, with fewer details. |
| Internet and network state | Tower lookups (if you add an OpenCelliD key), speed tests you start, and telling Wi-Fi from mobile data. |
| Google Play billing | The one-time unlock described below. |
| Wi-Fi state (`ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE`) | Wireless mode only. Lists nearby Wi-Fi networks, asks Android for a fresh scan, and reads the signal of the network you're connected to. The app never connects to, changes or disconnects a network. Android doesn't show a prompt for these. |
| Nearby devices / Bluetooth (`BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`) | Wireless mode only. Lists nearby Bluetooth devices and their signal strength, and reads a device's name and type when it shares them. The app never pairs with or connects to a device. Declared to Android as never used for location, which also makes Android leave out some location beacons. Asked for only when you open the Bluetooth list. On Android 11 and older, Bluetooth scanning uses the older Bluetooth permissions and location instead. |
| Biometric or device unlock (`USE_BIOMETRIC`) | Wireless mode only. Protects the Wi-Fi vault so saved passwords can only be viewed after you unlock. |

The Play edition does **not** request background location, does not run a background service, and does
not keep long-term location history.

## What stays on your phone

- Your settings, including the OpenCelliD API key if you add one. The key is excluded from Android's
  cloud backup.
- Live readings and speed-test results for the current session, such as the signal chart on the Signal
  tab, and tower positions looked up from OpenCelliD. These are kept in memory and are gone when the app closes.
- Any "best spot" readings you choose to save: the name you give the spot, its average signal, and the
  time. Saved spots don't include a location.
- The date you first opened the app, for the free trial, and a note that you've unlocked the app.

All of this is removed when you uninstall the app or clear its storage in Android settings.

## Services the app talks to

**Towers in the app (Android).** US tower positions come with the app. They're looked up on your phone, and nothing
is sent.

**OpenCelliD (optional).** To get the latest towers, if you add your own free OpenCelliD API key, the app sends the identifiers of
the cells your phone can hear (country and network codes, area code and cell ID) to opencellid.org to get
the towers' positions. To list nearby towers, it also sends a square about 2 km across, centred on your
position. Because it's centred on you, it reveals where you are. Nothing is sent to OpenCelliD unless you
add a key. Tower data comes from [OpenCelliD](https://opencellid.org) and is
licensed under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). OpenCelliD's own privacy
policy applies to those requests.

**Speed test (only when you start one).** The test downloads and uploads test data from
`speed.cloudflare.com`. Like any website, Cloudflare sees your IP address when you do this. If you're on
mobile data, the app asks before it starts, because a test can use a fair amount of data.

**Google Play or the App Store.** The store you got the app from handles installing and updating it, and
the one-time purchase.

## Wi-Fi and Bluetooth scanning

Wireless mode is on Android only. It can list nearby Wi-Fi networks (including hidden networks, which appear without a name) and
nearby Bluetooth devices, estimate how far away they are, and point you toward one.

- Network and device details, such as names, hardware addresses and signal strength, are processed on your
  phone only.
- They are kept in memory while you use Wireless mode and are not stored, unless you type one into the Wi-Fi
  vault yourself.
- The maker of a device is looked up in a list built into the app, not online.
- The app does save your Wireless mode settings and the times of its recent Wi-Fi scans (times only), so it
  can keep to Android's scan limit.
- They are never uploaded, shared or sent anywhere.
- The app does not try to reveal the names of hidden networks.
- Scanning happens only while the app is open on your screen. It never scans in the background.

## Wi-Fi vault

The Wi-Fi vault lets you keep a list of network names (SSIDs) and passwords for your own reference.

- You add entries yourself, by typing them in or by importing a Wi-Fi QR code from a photo you take, a picture
  you choose or text you paste. The app has no access to the
  Wi-Fi passwords Android has already saved on your phone.
- The app has no camera permission. **Take photo** opens your camera app; the photo it hands back is deleted
  after the code is read. Your camera app may have its own settings about keeping copies. **Choose picture**
  gives the app only the picture you pick.
- Entries are stored only on your phone, encrypted with a key held in Android Keystore.
- Opening the vault requires your fingerprint, face or device unlock. It locks again when you leave it, and
  after 4 minutes. While it's open, Android blocks screenshots of it.
- Vault entries are never uploaded, shared, synced, included in Android's cloud backup, written to logs or
  included in any export.
- If you choose to share an entry as a QR code, the code is shown on your screen only. Nothing is sent.
- Deleting an entry removes it permanently. Clearing the app's storage or uninstalling the app removes the
  whole vault. Removing your phone's screen lock makes Android destroy the vault's key. None of these can be
  undone.

## Free trial and the one-time unlock

- The app is free for 7 days from the first time you open it. After that, a one-time purchase of $1.99
  (or the price Google Play shows in your currency) unlocks it for good. There's no subscription.
- Google Play processes the payment. I never see your full card or payment details.
- The trial start date is stored only on your phone. Uninstalling the app may reset the trial.
- If you've bought the unlock, it's tied to your Google account, and the app restores it from Google Play
  when you reinstall it or use a new phone signed in to the same account.

## On iPhone

- iPhones don't let apps read which tower you're connected to, the cell ID or signal strength, and
  TowerScope doesn't try. It uses your location (only while the app is open, "While Using the App") to find
  the towers recorded near you in OpenCelliD and show their distance and direction.
- There's no phone permission on iPhone. The app reads only the network type (for example LTE or 5G) that
  iOS makes available.
- The free trial is a free "7-day Trial" item from the App Store. Starting it records the start date with your
  Apple Account. If that item isn't available, the start date is kept on the iPhone instead (in the Keychain),
  and a new device may get a new trial.
- The $1.99 unlock is processed by Apple. I never see your payment details. It's tied to your Apple Account,
  and Restore purchase brings it back on a new iPhone.
- On the App Store, the app is published under the Apple Developer account of my collaborator, Art (Carlos
  Nevarez). The seller name shown on the App Store is that account's name. Apple pays proceeds from the unlock
  to that account. This doesn't change what the app collects: Art doesn't receive your data any more than I do.

## Children

TowerScope Live is a technical tool for people who want to understand their mobile signal. It isn't
aimed at children, and I don't knowingly collect information from anyone, children included.

## Changes to this policy

If the app starts handling data differently, I'll update this policy and the effective date above before
that version goes out.

## Contact

[CONTACT EMAIL]

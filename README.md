<p align="center">
  <img src="docs/images/ios-icon.png" width="120" alt="WatchBridge iPhone icon">
  &nbsp;&nbsp;&nbsp;
  <img src="docs/images/watch-icon.png" width="120" alt="WatchBridge watch icon">
</p>

<h1 align="center">WatchBridge</h1>

<p align="center">
  Use a <b>Wear OS watch with an iPhone</b>, built and tested on the <b>OnePlus Watch 2R</b>.<br>
  Health data, iPhone notifications, music control and caller ID, all directly over Bluetooth with no server or account.
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue.svg" alt="MIT license"></a>
  <img src="https://img.shields.io/badge/Wear%20OS-4%2B-green.svg" alt="Wear OS 4+">
  <img src="https://img.shields.io/badge/iOS-17%2B-black.svg" alt="iOS 17+">
</p>

---

Wear OS 3+ watches officially work only with Android phones. WatchBridge is a pair of apps, one for the watch (Kotlin) and one for the iPhone (SwiftUI), that fill most of that gap:

| | |
|---|---|
| ❤️ **Health → Apple Health** | Heart rate, steps, calories, distance and sleep from the watch's sensors are saved to Apple Health. Nothing is lost while the phone is locked or out of range. |
| 🔔 **iPhone notifications on the watch** | Every iPhone notification, with the real app name and icon, grouped per app. Clear it on the iPhone from the watch, or answer and decline calls. |
| 🎵 **Music control** | Now-playing info and play/pause, next/previous and volume for any iPhone player (Spotify, Apple Music, YouTube…). Available in the app and as a **tile**. |
| 📇 **Contacts & calling** | iPhone contacts are copied to the watch, so incoming calls show names and you can call from the watch's Phone app through the iPhone. |
| 📊 **Dashboards** | Watch app: activity rings, live heart rate, sleep, music. iPhone app: heart, activity and sleep charts from Apple Health. |
| 🔋 **Battery-aware, self-healing** | Low-power Bluetooth settings and batched sync. Reconnects on its own after you go out of range, toggle Bluetooth, reboot or update. |

> **Not affiliated with OnePlus, Google or Apple.** This is a hobby project, not a medical device. Don't rely on it for health decisions.

## Contents

- [What works and what doesn't](#what-works-and-what-doesnt)
- [Requirements](#requirements)
- [Setup](#setup)
  - [1. Prepare the watch (one-time, needs an Android phone)](#1-prepare-the-watch-one-time-needs-an-android-phone)
  - [2. Install the watch app](#2-install-the-watch-app)
  - [3. Install the iPhone app](#3-install-the-iphone-app)
  - [4. Connect them](#4-connect-them)
- [Using it](#using-it)
- [Battery & background behaviour](#battery--background-behaviour)
- [Troubleshooting](#troubleshooting)
- [How it works](#how-it-works)
- [Project layout](#project-layout)
- [Contributing](#contributing)
- [License](#license)

## What works and what doesn't

**Works**
- Heart rate (background once a minute; live, about once a second, while the iPhone app is open)
- Steps, calories and distance (daily totals, backfilled from midnight)
- Sleep sessions from the watch's own asleep/awake detection
- iPhone notifications with app names and icons, plus clear/answer/decline actions
- Music now-playing and controls, including a Wear OS tile
- Caller names from synced contacts, and calling through the iPhone (Bluetooth hands-free)
- Background operation and automatic reconnect on both sides

**Limits** (from Apple's and Google's platforms, not bugs)
- **The watch must be set up once with an Android phone.** Wear OS can't be set up from an iPhone. You can borrow a phone for 15 minutes; after that, the watch runs without it.
- **No quick replies.** iOS only lets accessories clear or perform the default action on a notification, not reply.
- **Steps may differ from the OnePlus/OHealth counter.** Its own step counter isn't readable by other apps. WatchBridge uses Wear OS's step counter, which starts counting when the app is first installed.
- **No sleep stages** (deep/REM), only asleep/awake. **No SpO₂ or stress**, since Wear OS doesn't expose them on this watch.
- **No internet over Bluetooth.** Wear OS has no Bluetooth tethering. Use the iPhone's Wi-Fi Personal Hotspot if the watch needs internet. WatchBridge itself doesn't need it, except to download app icons once.
- **Free Apple ID:** apps you install from Xcode stop opening after **7 days**; reinstall from Xcode. A paid developer account extends this to a year.
- **Calories:** Wear OS reports *total* calories, including resting burn. They're currently saved to Apple Health as *Active Energy*, which overstates it (see [#issues](../../issues)).

Other Wear OS 4+ watches should work, but only the OnePlus Watch 2R has been tested.

## Requirements

- An **iPhone** on iOS 17 or later
- A **Wear OS 4+ watch**, such as the OnePlus Watch 2R
- A **Mac** with:
  - [Xcode](https://apps.apple.com/app/xcode/id497799835) 15 or later, signed in with any Apple ID (free works)
  - [Android Studio](https://developer.android.com/studio), which provides the Android SDK and Java runtime
  - Optional: [Homebrew](https://brew.sh) for `xcodegen` and `android-platform-tools` (`adb`)
- **An Android phone for 15 minutes**, only to set up the watch the first time

## Setup

### 1. Prepare the watch (one-time, needs an Android phone)

1. On the Android phone, install your watch's companion app (**OHealth** for OnePlus) and pair the watch. Sign in to Google on the watch and connect it to your **Wi-Fi**.
2. On the watch, enable **Developer options**: **Settings › System › About › Versions** › tap **Build number** 7 times.
3. In **Settings › Developer options**, turn on **ADB debugging** and **Wireless debugging**.
4. You can give the phone back now.

### 2. Install the watch app

Connect to the watch over Wi-Fi from your Mac. The Mac and watch must be on the same network:

```sh
brew install --cask android-platform-tools   # if you do not have adb yet

# On the watch: Developer options › Wireless debugging › Pair new device
adb pair <watch-ip>:<pairing-port>     # enter the 6-digit code shown on the watch
adb connect <watch-ip>:<port>          # IP and port shown on the Wireless debugging screen
adb devices                            # the watch should be listed
```

Then build and install. **Either** open `wear/` in Android Studio and press **Run ▶** with the watch selected, **or** use the terminal:

```sh
cd wear
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

> The release build is small (about 2 MB), which matters because Wi-Fi debugging on watches is flaky. It's signed with the standard debug key, so it installs over a debug build. If an install stops halfway, wake the watch, keep it on its charger, and run `adb connect` again.

Open **WatchBridge** on the watch and tap **Get started**. Allow everything: sensors (choose **All the time**), Bluetooth (Nearby devices), physical activity and notifications. Then go to the last page and tap **Allow contacts**.

### 3. Install the iPhone app

1. **Set your signing identity.** Apps you install yourself must be signed with your Apple ID:
   ```sh
   cd ios
   cp Local.xcconfig.example Local.xcconfig
   ```
   Edit `Local.xcconfig`:
   - `DEVELOPMENT_TEAM`: your Team ID. In Xcode, go to **Settings › Accounts**, select your Apple ID, and look at the team, for example *Your Name (Personal Team)*. Or pick the team once under *Signing & Capabilities* and copy the ID Xcode shows.
   - `PRODUCT_BUNDLE_IDENTIFIER`: anything unique, for example `com.yourname.watchbridge`.

   `Local.xcconfig` is git-ignored, so your details never get committed.

2. **Open and run.** Open `ios/WatchBridge.xcodeproj`, plug in your iPhone, select it as the run destination, and press **Run ▶**.
   - First time only: on the iPhone, turn on **Settings › Privacy & Security › Developer Mode**. The iPhone restarts.
   - When asked, trust your certificate: **Settings › General › VPN & Device Management** › *your Apple ID* › **Trust**.

   Command-line alternative (after the first run from Xcode):
   ```sh
   xcodebuild -project WatchBridge.xcodeproj -scheme WatchBridge \
     -destination 'platform=iOS,name=<your iPhone name>' -allowProvisioningUpdates build
   ```

3. Open the app and allow **Bluetooth**, **Apple Health** (turn on all categories) and **Contacts**.

> Changed `project.yml`? Regenerate the Xcode project with `brew install xcodegen && xcodegen` in `ios/`.

### 4. Connect them

1. With the watch app running and the iPhone app open, they find each other automatically. The iPhone shows **Connected**, and the watch's last page shows **iPhone connected**.
2. **iOS asks to pair with the watch. Tap Pair.** This one-time pairing is what lets the watch receive notifications and music info.
3. On the iPhone, go to **Settings › Bluetooth**, tap **ⓘ** next to the watch, and turn on **Share System Notifications**.
4. Contacts sync by themselves within a few seconds. The iPhone's **Watch** tab shows the count.
5. Optional: add the music tile. On the watch, long-press a tile › **+** › **Now Playing**. Or from the Mac:
   ```sh
   adb shell am broadcast -a com.google.android.wearable.app.DEBUG_SURFACE \
     --es operation add-tile --ecn component com.watchbridge.wear/.MusicTileService
   ```

That's it. From now on, both apps run in the background and reconnect on their own.

## Using it

### On the watch

Swipe left and right between five pages:

| Page | What's on it |
|---|---|
| **Activity** | Rings for steps (goal synced from the iPhone), calories and distance, with today's step count |
| **Heart** | A heart that beats at your pulse, BPM, a **LIVE** badge while the iPhone app is open, today's chart, and min/avg/max |
| **Sleep** | Last night's duration, bedtime and wake time, and a bar showing where it fell between 8 pm and noon |
| **Now Playing** | Player app, scrolling title and artist, progress, previous / play-pause / next, volume |
| **iPhone** | Connection, notifications, contacts and health-sync status; Start/Stop |

**Notifications** buzz the watch with the app's name and icon. Swiping one away also clears it on the iPhone. Calls show **Answer** and **Decline**. To mute a single app, go to the watch's notification settings › WatchBridge, where each iPhone app has its own channel.

**Calling:** use the watch's built-in **Phone** app. Pick a contact, the keypad or recents. The call goes out through your iPhone, with audio on the watch.

### On the iPhone

| Tab | What's on it |
|---|---|
| **Summary** | Live heart rate, step goal ring, last night's sleep |
| **Heart** | A day chart in 10-minute steps (range band and average line), resting/avg/min/max, and the last 7 days |
| **Activity** | Steps by hour, the last 7 days vs. your goal (tap the goal to change it), distance and energy |
| **Sleep** | Hours asleep, bedtime and wake time, efficiency, a timeline, and 14-night history (tap a bar for that night) |
| **Watch** | Connection, live heart rate on/off, contacts sync on/off, log, Forget watch |

Charts read from Apple Health, so steps your iPhone counted are included. Apple Health removes duplicates.

## Battery & background behaviour

| | In the background (default) | While the iPhone app is on screen |
|---|---|---|
| Heart rate | Saved once a minute | Streamed about once a second ("live") |
| Steps / energy / distance | Sent in 5-minute chunks | Step total streamed live |
| Sending to the iPhone | Batched, about once a minute | Immediate |
| Bluetooth link | 120 ms interval, slave latency 2 (requested by the watch) | Same |
| Watch advertising | Off while connected; balanced for 60 s after a disconnect, then low-power | — |
| iPhone | Pending connection only, no scanning; Apple Health writes about every 10 s | Short scan if not connected |

Live mode switches itself off after 15 minutes as a safety net.

**Auto-reconnect** covers:
- going out of range and coming back
- Bluetooth toggled on either device
- watch reboots and app updates (the bridge restarts itself)
- iOS suspending or relaunching the iPhone app (Bluetooth state restoration)

Notifications reconnect even without the iPhone app, because the watch reconnects to the paired iPhone directly.

> ⚠️ **Don't swipe the iPhone app away in the app switcher.** iOS won't relaunch it in the background after that, so health sync pauses until you open it again. Notifications keep working.

## Troubleshooting

| Problem | Fix |
|---|---|
| Watch says "Looking for iPhone…" | Open the iPhone app once. Check Bluetooth is on for both. On the iPhone's **Watch** tab, try **Forget watch**. |
| No notifications on the watch | **Settings › Bluetooth › ⓘ (watch) › Share System Notifications** must be on. If the watch was never paired, the pairing prompt appears when the iPhone app connects. |
| Notifications stopped after re-pairing | On both devices, remove (forget) the Bluetooth pairing, then connect again via the iPhone app. |
| Incoming calls show numbers instead of names | iPhone **Watch** tab › **Sync contacts to watch** on. Allow contacts on both devices (watch: last page › **Allow contacts**). |
| Steps much lower than the OnePlus counter | Expected on the first day; see [limits](#what-works-and-what-doesnt). Counting runs from midnight after that. |
| Watch app stops after an update | The bridge restarts itself. If not, open the app once. |
| iPhone app won't open after a week | Free-account signing expired. Plug in the iPhone and press Run in Xcode again. |
| `adb install` fails halfway | Wake the watch and keep it on its charger. Run `adb connect <ip>:<port>` again, then retry. Use the small release APK. |
| Gradle: "Unsupported class file major version" | Use Android Studio's bundled JDK: `export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"` |
| Watch Bluetooth stuck (nothing reconnects) | `adb shell cmd bluetooth_manager disable && adb shell cmd bluetooth_manager enable`, or toggle Bluetooth on the watch. |

The iPhone app writes a diagnostics log to its Documents folder (`watchbridge.log`). With the iPhone connected to your Mac, read it with:
```sh
xcrun devicectl device copy from --device <udid> --domain-type appDataContainer \
  --domain-identifier <your bundle id> --source Documents/watchbridge.log --destination ./watchbridge.log
```
On the watch, filter `adb logcat` for `WB-`.

## How it works

```
 Wear OS watch                                              iPhone
┌────────────────────────────────────┐                ┌─────────────────────────────────┐
│ HealthCollector (Health Services)  │                │                                 │
│        │ JSON messages             │  WatchBridge   │ BridgeManager (CoreBluetooth)   │
│        ▼                           │  GATT service  │        │                        │
│ Outbox (persistent) → BlePeripheral├───notify──────►│        ▼                        │
│                       (GATT server)│◄──write────────┤ HealthWriter ──► Apple Health   │
│                                    │  ack/live/     │ ContactsSync ──► (contacts out) │
│ ContactsSync ◄─────────────────────┤  contacts      │                                 │
│                                    │                │                                 │
│ AncsClient (GATT client) ──────────┼─ ANCS ────────►│ iOS notifications (built in)    │
│   ├─ WatchNotifier + AppIcons      │─ AMS ─────────►│ iOS now playing (built in)      │
│   └─ MediaControl / Tile           │                │                                 │
│                                    │                │                                 │
│ Phone app (Wear OS) ───────────────┼─ HFP ─────────►│ cellular calls (built in)       │
└────────────────────────────────────┘                └─────────────────────────────────┘
```

- **Health:** the watch is a BLE peripheral with a custom GATT service. Health messages are newline-delimited JSON, split into MTU-sized notifications. Each one has an id and stays in a persistent outbox until the iPhone **acknowledges** it, which happens only after the Apple Health write succeeds. HealthKit sync identifiers make resends harmless.
- **Notifications:** the watch connects back to the iPhone as a GATT client and subscribes to Apple's [Notification Center Service (ANCS)](https://developer.apple.com/library/archive/documentation/CoreBluetooth/Reference/AppleNotificationCenterServiceSpecification/Introduction/Introduction.html). App display names come from ANCS. Icons are looked up once per app from the public App Store lookup API (bundle id only) and cached.
- **Music:** Apple Media Service (AMS) on the same connection.
- **Contacts:** the iPhone sends name+number chunks, one BLE packet each. The watch writes them to its contacts store as tagged local contacts, and reports a fingerprint on every connect so the iPhone re-sends only when they change.
- **Calls:** handled by Wear OS's built-in Bluetooth hands-free (HFP) support. WatchBridge only supplies the contacts.

### Protocol

GATT service `7a1e0001-5c3b-4f2a-9b8e-2d6f0c9a1b00`

| Characteristic | Direction | Content |
|---|---|---|
| `…0002` notify | watch → iPhone | newline-delimited JSON (below) |
| `…0003` write | iPhone → watch | one JSON command per write |

Watch → iPhone:
```jsonc
{"t":"hr","v":72,"ts":1735000000000,"id":42,"src":"a1b2c3d4"}   // "live":true and no id for live samples
{"t":"steps","v":120,"s":<ms>,"e":<ms>,"today":5432,"id":43}    // also "cal" (kcal) and "dist" (m)
{"t":"sleep","s":<ms>,"e":<ms>,"by":"watch","id":44}
{"t":"today","steps":5432}                                      // live mode only
{"t":"hello","contacts":"<hash>","contactsPerm":true}           // after each subscribe
```
iPhone → watch:
```jsonc
{"cmd":"ack","id":44}                    // drop everything ≤ 44 from the outbox
{"cmd":"live","on":true}
{"cmd":"goals","steps":10000}
{"cmd":"contacts","h":"<hash>","i":0,"n":12,"c":[["Name","+1 555…"],…]}
```

## Project layout

```
wear/app/src/main/java/com/watchbridge/wear/
  BridgeService.kt     foreground service: wires everything, live mode, Bluetooth toggles
  HealthCollector.kt   Health Services (passive + live HR), daily totals, sleep detection
  BlePeripheral.kt     GATT server, adaptive advertising, batching, chunked notifications
  Outbox.kt            persistent queue of unacknowledged messages
  AncsClient.kt        ANCS (notifications, app names) + AMS (music) client, reconnect logic
  WatchNotifier.kt     posts mirrored notifications (per-app channels, actions)
  AppIcons.kt          App Store icon lookup + cache, lettered fallback
  ContactsSync.kt      writes synced contacts to the watch's contacts store
  MusicTileService.kt  Now Playing tile
  WatchUi.kt           Compose for Wear OS UI (5 pages)
  MainActivity.kt      permissions + entry point
  BootReceiver.kt      restart after reboot / app update
  Core.kt              shared state, UUIDs, helpers

ios/WatchBridge/
  BridgeManager.swift    CoreBluetooth central, state restoration, write queue, contacts
  HealthWriter.swift     batched HealthKit writes + acks
  HealthDashboard.swift  HealthKit queries behind the charts
  ContactsSync.swift     reads + packs contacts
  ContentView.swift      tabs + Summary
  HeartView / ActivityView / SleepView / DeviceView.swift
ios/tools/make-icon.swift  renders the app icon
ios/project.yml            XcodeGen spec (signing via Signing.xcconfig + your Local.xcconfig)
```

## Contributing

Issues and pull requests are welcome, especially:
- test reports from other Wear OS watches
- splitting total calories into resting and active energy for Apple Health
- sleep stages, if a watch exposes them

Please keep personal identifiers out of commits. Signing goes in your own `ios/Local.xcconfig`, which git ignores.

## License

[MIT](LICENSE)

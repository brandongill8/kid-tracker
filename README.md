# Kid Tracker

Live location and battery from the kids' Android phones into Home Assistant, with a map app for the parent's phone and remote lock / ringer / volume control.

| Part | Folder | Goes on |
|---|---|---|
| **Kid Tracker** (sender app) | `sender/` | Each child's phone |
| **Kids Map** (receiver app) | `receiver/` | Parent's phone |
| **Kid Tracker integration** | `homeassistant/custom_components/kid_tracker/` | Home Assistant |

Ready-to-install APKs and the Home Assistant zip are on the [Releases](../../releases) page.

## How it works

```
Kid's phone ──POST every ~1 min──▶ Home Assistant webhook ──▶ device_tracker / sensors
      ▲                                    │
      └──── commands in the reply ◀────────┘◀── Kids Map app / HA automations
```

The sender posts location, battery, ringer mode and volume to a private webhook. Home Assistant answers with any queued commands (lock, ringer, volume), so no push service or Google account is needed.

## Setup

### 1. Home Assistant
1. Copy `homeassistant/custom_components/kid_tracker` into `/config/custom_components/` and restart.
2. Settings → Devices & services → Add integration → **Kid Tracker** → Submit.
3. A notification shows the webhook URL to enter on each phone. (With Nabu Casa it also shows a URL that works away from home.)

Each phone then gets:

| Entity | What it does |
|---|---|
| `device_tracker.<name>` | GPS location (home/away/zones), battery and ringer as attributes |
| `sensor.<name>_battery` | Battery % |
| `sensor.<name>_last_seen` | Last check-in time |
| `select.<name>_ringer` | Ring / vibrate / silent |
| `number.<name>_ring_volume` | Ring volume 0–100 % |
| `switch.<name>_phone_lock` | Full phone lock: covers the whole screen until turned off (or the parent PIN is typed on the phone) |
| `event.<name>_phone_alert` | Fires on wrong PIN, PIN unlock, power off, restart, airplane mode on/off, Call parent and Emergency 911 from the lock screen (also sent as the `kid_tracker_event` bus event) |
| `update.<name>_kid_tracker_app` | Installs the newest Kid Tracker app on that phone remotely |
| `switch.<name>_ring_when_home` | Turns the ringer back on when the phone arrives home (on by default) |

There's also a service, `kid_tracker.command` (`kid`, `command`: lock/unlock/ringer/volume/update, `mode`, `level`), for automations.

### Instant commands
Each phone keeps a connection open to its own private, random [ntfy.sh](https://ntfy.sh) topic. When a command is queued, Home Assistant posts a bare "check in" ping there and the phone checks in within a second or two. The ping carries no command, so the topic can't be used to control the phone. Without it, phones still check in every minute.

### Full phone lock
The lock is a full-screen cover drawn over every app (needs *Display over other apps*). It survives reboots and is removed by the switch, the Kids Map Unlock button, or the parent PIN on the phone. *Emergency call* turns the screen off so the phone's own lock screen emergency dialer can be used.

### Kids Map updates
Kids Map checks `/config/www/kid_tracker/receiver.json` (same format as `sender.json`) each time it opens, downloads a newer build, checks its SHA-256 and opens Android's installer.

### Publishing an app update
1. Build a new sender APK with a higher `versionCode`, signed with the same keystore.
2. Copy it to `/config/www/kid_tracker/` and update `/config/www/kid_tracker/sender.json`:
   ```json
   {"version": 4, "version_name": "1.3", "file": "KidTracker-Sender-1.3.apk", "sha256": "<sha256 of the apk>"}
   ```
3. Call `kid_tracker.check_app_update` (or wait 5 minutes); each phone's update entity shows the new version → **Install**.

### 2. Each child's phone (Kid Tracker)
1. Install `KidTracker-Sender.apk`.
2. Paste the webhook URL, enter the name, optionally set a parent PIN (needed to stop sharing).
3. **Start sharing** → allow location **"Allow all the time"**, notifications, and the battery exemption.
4. **Set up remote control** → activate the device admin, allow Do Not Disturb access, *Display over other apps*, and *Install unknown apps*.
5. Samsung: Settings → Battery → Background usage limits → **Never sleeping apps** → add Kid Tracker.

### 3. Parent's phone (Kids Map)
1. Install `KidsMap-Receiver.apk`.
2. ⚙ → Home Assistant URL + a long-lived access token (HA profile → Security). Optional Google Maps API key; otherwise it uses OpenStreetMap.

## Building

Plain Java, no Gradle. Needs `aapt`, `dx` (dalvik-exchange), `zipalign`, `apksigner` (Ubuntu: `apt install aapt dalvik-exchange zipalign apksigner`) and an Android 34 `android.jar`.

```bash
ANDROID_JAR=/path/to/android34.jar KEYSTORE=/path/to/kidtracker.keystore ./build_apk.sh sender KidTracker-Sender.apk
ANDROID_JAR=/path/to/android34.jar KEYSTORE=/path/to/kidtracker.keystore ./build_apk.sh receiver KidsMap-Receiver.apk
```

The signing keystore is **not** in this repo. Use the same one for every build so updates install over the existing apps.

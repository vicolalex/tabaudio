# TabAudio

Stream **all audio from an Android tablet in your car** (Waze, Spotify, YouTube Music…) to your phone over **Wi-Fi Direct**. The phone plays it to the car through its normal Bluetooth connection, so the car only needs to be paired with the phone.

```
Tablet (own SIM / data)  --Wi-Fi Direct, Opus-->  Phone  --Bluetooth (A2DP/HFP)-->  Car
      TabAudio Tx                               TabAudio Rx
```

Made for a Tesla with an aftermarket Android screen, but it works with any car that plays music from a Bluetooth phone.

## Features

- **All tablet audio goes to the car**, including Spotify and YouTube Music, compressed with Opus and protected against Wi-Fi hiccups by redundancy and an adaptive buffer.
- **Phone calls stay native on the phone.** Tablet audio pauses during a call and resumes afterwards.
- **Car media buttons** (play/pause, next, previous) control the tablet, and the **song title and cover** show up in the car.
- **Phone notifications on the tablet** for apps you choose, with direct reply.
- **Incoming calls on the tablet**, with Answer / Decline / Hang up buttons.
- **Phone page on the tablet** (separate "TA Phone" icon): the phone's recent calls and contacts, with search. Tap to call from the phone.
- **Automatic start:** Rx turns on only while the phone is connected to your car's Bluetooth, so it doesn't drain the battery the rest of the time.
- **Optional:** when the tablet boots, Spotify resumes the last track and opens its now playing screen.
- **No internet needed.** Wi-Fi Direct is a local link. The tablet keeps using its own SIM and the phone its own data.

## Requirements

| | Tablet (Tx) | Phone (Rx) |
|---|---|---|
| Android | 10 or newer | 13 or newer |
| Other | **Local adb over TCP** enabled (see below), Wi-Fi and Location on | Wi-Fi on (it doesn't need to be connected to a network), paired with the car over Bluetooth |

**Why adb?** Normal apps are not allowed to record what other apps play, and Spotify and YouTube Music block it explicitly. TabAudio Tx connects to the tablet's own adb daemon (`127.0.0.1:5555`) and runs [scrcpy-server](https://github.com/Genymobile/scrcpy) as the `shell` user, which can capture the full audio output. Nothing in `/system` is modified, and it keeps working after system updates.

## Installation

Download the APKs from [**Releases**](../../releases):
- `TabAudio-Tx-….apk` → **tablet**
- `TabAudio-Rx-….apk` → **phone**

**Automatic updates (recommended):** use [Obtainium](https://github.com/ImranR98/Obtainium). Add this repository's URL, set *"Filter release titles by regex"* to `TabAudio-Tx` on the tablet or `TabAudio-Rx` on the phone, and turn on *"Fallback to older releases"*.

### 1. Phone – TabAudio Rx

1. **Install the APK.** Google Play Protect may block it because the app reads notifications. Choose *"Install anyway"*, or temporarily turn off scanning in Play Store → Play Protect. You can also install it with `adb install`.
2. **Open the app** and allow the requested permissions (nearby devices, notifications, Bluetooth, phone calls, call log, contacts). Call log and contacts are only used for the Phone page on the tablet.
3. Tap **Notification access** and enable TabAudio Rx. On Android 13+ this may be greyed out at first. If so, go to Settings → Apps → TabAudio Rx → ⋮ → **Allow restricted settings**, then try again.
4. Tap **Battery optimization** and set it to **Unrestricted**.
5. Tap **Car (auto start)** and choose your car from the list of paired Bluetooth devices.
6. Note the **password** shown in the app (generated automatically). Tap **Copy password** if you want to send it to the tablet.
7. Optional: under **Apps shown on the tablet**, choose which apps' notifications appear on the tablet (WhatsApp, Messages…).

### 2. Tablet – enable local adb (once)

Enable **Developer options** and **USB debugging**, then turn on adb over TCP port 5555. Use one of these:
- **Rooted tablet or tablet with "adb root":** set `persist.adb.tcp.port=5555`, which survives reboots.
- **Otherwise:** from a computer, run `adb tcpip 5555`. Some tablets lose this setting after a reboot.

### 3. Tablet – TabAudio Tx

1. **Install the APK** and open it.
2. Enter the **password** from the phone. Leave the group name the same on both devices.
3. Turn on **Start at boot**.
4. Tap **Start**. The first time, the tablet asks **"Allow USB debugging?"**: tick **Always allow** and confirm.
5. Tx then grants itself everything else it needs through adb: location, notification listener for media info, notification pop-up duration, and the accessibility service used for the Spotify option.

Keep **Wi-Fi** and **Location** on, on the tablet. Wi-Fi Direct needs them.

### 4. In the car

1. Connect the phone to the car's Bluetooth as usual. Rx starts by itself and the tablet connects within a few seconds.
2. Choose **Bluetooth** (your phone) as the audio source in the car.
3. If the tablet itself is also paired with the car, unpair it, so the car only uses the phone.

## Troubleshooting

| Problem | What to check |
|---|---|
| Tx says *"Looking for the phone…"* | The phone must be connected to the car (or press **Start now** in Rx). Wi-Fi must be on, and Location too on the tablet. |
| *"Connection rejected (wrong password)"* | The password in Tx must match Rx exactly. |
| No sound, but status is green | Make sure the car's audio source is Bluetooth/phone. Open **Diagnostics** in both apps and check that bytes are flowing. |
| Spotify / YouTube Music are silent | Capture via local adb must be on, and adb must be reachable on port 5555 (Tx → Diagnostics → `adb:` line). |
| Notifications don't appear on the tablet | Rx needs notification access, and the app must be selected in **Apps shown on the tablet**. |
| Short dropouts | In Rx, choose a larger buffer (300–500 ms) under **Wi-Fi Direct band / buffer**. |

Navigation voice prompts may not be capturable on some systems. Tx → Diagnostics shows whether they are.

## Security

- The password is generated randomly on the phone. It is also the WPA2 passphrase of the Wi-Fi Direct group.
- Every connection from the tablet is authenticated with an HMAC-SHA256 challenge, and the password is never sent over the network. Audio packets that don't belong to the authenticated session are dropped.
- The Wi-Fi Direct group only exists while the phone is connected to the car, or while you start it manually.

## Building from source

Use Android Studio or `./gradlew assembleDebug` (JDK 17). Local builds without signing variables use the Android debug key.

GitHub Actions builds every push to `main` and publishes the `TabAudio-Tx 1.N` and `TabAudio-Rx 1.N` releases. To build in your own fork, add your signing key under **Settings → Secrets and variables → Actions**:

| Secret | Value |
|---|---|
| `TA_KEYSTORE_B64` | the keystore file, base64-encoded |
| `TA_KEYSTORE_PASS` | keystore password |
| `TA_KEY_ALIAS` | key alias |
| `TA_KEY_PASS` | key password (optional, defaults to the keystore password) |

Create a key with:

```sh
keytool -genkeypair -keystore tabaudio-release.jks -alias tabaudio -keyalg RSA -keysize 4096 -validity 36500
base64 -w0 tabaudio-release.jks          # Linux / macOS
# Windows PowerShell:
# [Convert]::ToBase64String([IO.File]::ReadAllBytes("tabaudio-release.jks")) | Set-Clipboard
```

Keep the keystore and its password safe. Without them, future updates cannot be installed over existing ones.

## License

MIT, see [LICENSE](LICENSE). Uses [scrcpy-server](https://github.com/Genymobile/scrcpy) (Apache-2.0, downloaded at build time) and [dadb](https://github.com/mobile-dev-inc/dadb) (Apache-2.0).

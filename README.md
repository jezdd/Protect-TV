# Protect TV

<p align="center"><img src="art/banner.svg" alt="Protect TV" width="400"></p>

Watch your **UniFi Protect** cameras on your TV. Protect TV is a free, stand-alone app for
**Amazon Fire TV / FireStick**, **Android TV** and **Google TV**.

It talks directly to your UniFi console on your home network using the official Protect and Network
Integration APIs. There's no cloud account, no extra server, and nothing to install on the console.

**Read-only.** Protect TV only reads from your console. It never changes any Protect setting, and
it never creates, changes or removes RTSP streams, so links used by your other apps stay exactly as they are.

> **Upgrading from 1.2.1 or earlier?** Those versions switched on missing RTSP stream qualities
> (High / Medium / Low) for you. In some setups that can change existing RTSP links. If another app
> uses your camera links, check them against the ones shown in Protect. From 1.2.2 on, the app never does this.

> Not affiliated with or endorsed by Ubiquiti. UniFi and UniFi Protect are trademarks of Ubiquiti Inc.

## Features
- Finds every connected camera automatically
- Camera grid you move around with the remote, sized to fit your screen
- Grid tiles show live video with a **LIVE** badge (setups of up to 4 cameras), or snapshots that refresh every 1–60 seconds (30 by default)
- Press OK on a camera for full-screen, high-quality live video
- In full screen, use ◀ / ▶ to switch camera and Back to return to the grid
- Keeps the TV awake while open, and stops all streams when you leave the app
- Optional camera audio in full screen
- **Network** section: whether every UniFi device is online, gateway throughput now with a 30-minute trend,
  connected clients (wireless / wired), and a device table with CPU, memory, uptime and firmware
- **Device detail**: a port map with link speed and PoE for switches and gateways, and channel, width and
  transmit-retry rating per radio for access points
- **Clients** section: every connected client, with sort, group and filter controls made for a remote
- **Wall** section: cameras and a network status rail on one screen, for a TV left on all day
- Points out things worth a look, worked out in the app: a device offline, a firmware update available, high CPU
  or memory, a port linked far below its speed, limited PoE, high Wi-Fi retries
- Network sections can be turned off in Settings, and are hidden if the API key has no UniFi Network access
- Optional **update check** (off by default): looks for a newer release of Protect TV on this project's GitHub page,
  and installs it only when you ask, after checking that it is signed by the same key as the app you have
- Shows **RTSP OFF** on any camera without a stream switched on, and tells you how to turn it on in Protect

## Screenshots
The screenshots below predate the new interface introduced in 1.4.0.

**Camera grid.** All your cameras at a glance, with the console name and app version in the header.

![Camera grid](docs/screenshots/grid.jpg)

**Full screen.** Press OK on any camera; use ◀ / ▶ to flick between cameras.

![Full-screen camera](docs/screenshots/fullscreen.jpg)

**Settings.** One-time setup with your console's IP address and API key.

![Settings](docs/screenshots/settings.jpg)

## What you need
- **UniFi Protect 5.3 or later**, on any UniFi OS console: Dream Machine, Cloud Gateway, UNVR / UNVR Pro, Cloud Key Gen2+ and so on
- **An API key.** In your console's web page, go to **Settings → Control Plane → Integrations → Create API Key**
- **RTSP switched on for each camera you want to watch live**, in UniFi Protect → camera → **Settings → Advanced → RTSP**.
  High is enough for full screen. For live video in the grid, also turn on Medium (or Low). Cameras without RTSP still show snapshots.
- **A TV device on the same network as the console**, running Android 8 or later:
  - Amazon Fire TV / FireStick (Android-based models; not the newer *Vega OS* devices)
  - Android TV / Google TV: Chromecast with Google TV, Google TV Streamer, Nvidia Shield, Sony / TCL / Hisense / Philips TVs

## Install
1. Download the latest `ProtectTV-x.y.z.apk` from the [**Releases**](../../releases/latest) page.
2. Get it onto your TV device, using one of these:
   - **Downloader app** (easiest on Fire TV): install *Downloader* from the Amazon Appstore, allow it to
     install unknown apps (**Settings → My Fire TV → Developer Options → Install unknown apps**), then enter
     the APK's download link.
   - **ADB from a computer:** turn on **ADB debugging** in Developer Options, then run
     `adb connect <tv-ip>` and `adb install ProtectTV-x.y.z.apk`.
3. Open **Protect TV** from your apps, then enter the console's IP address and your API key.

> **Fire TV:** if you don't see Developer Options, go to **Settings → My Fire TV → About** and click the
> device name 7 times.

To update, install the newer APK over the old one. Your settings are kept.

## Troubleshooting
- **"API key was rejected":** create a new key under Settings → Control Plane → Integrations.
- **"Integration API not found":** update UniFi Protect to 5.3 or later.
- **A camera shows RTSP OFF:** turn on RTSP for that camera in Protect (camera → Settings → Advanced), then press Refresh.
- **A camera won't play full screen:** try switching **Encrypted stream (RTSPS)** in Settings.
- **The grid is slow on an older device:** turn off **Live video in grid** to use snapshots instead. With 5 or more cameras the grid always uses snapshots, because a FireStick can't decode that many live streams at once.

## How it works
- The app uses the console's plain RTSP stream on port **7447** by default, which Android players handle best
  on a home network. Encrypted RTSPS (port 7441) is an option in Settings.
- The app only uses the streams you've already switched on. The grid uses Medium (or Low with more than 4 cameras)
  and shows snapshots if neither is on; full screen uses the best stream that's on.
- It only ever sends read requests (GET) to the console.
- Network monitoring comes from the console's **UniFi Network** Integration API, read-only, using the same API
  key. Devices and their statistics are read about every 30 seconds and clients every minute; slower-changing
  details (ports, radios, Wi-Fi networks) every 5 minutes. After a failed read it waits longer, up to 5 minutes. If your key or console has
  no Network API access, those sections explain what to enable and the cameras keep working.
- The official Network API has no internet health (latency, speed tests), no per-client usage or signal, and no
  alerts, so the app doesn't show them.
- **The console's certificate is remembered the first time you connect.** UniFi consoles use a self-signed
  certificate, so the app can't check it against a public authority; instead it saves the certificate's
  fingerprint at setup and refuses to talk to anything presenting a different one. If the console's certificate
  really does change, the app stops and asks before trusting the new one.
- Towards your console, it only ever connects to the address you enter: redirects are not followed, and any request
  that isn't a GET to that address is blocked inside the app.
- **Updates (the one exception, and it is off by default).** If you switch on *Check for updates* in Settings, the app
  asks `api.github.com` once a day for the latest release of `jezdd/Protect-TV` (the *Check now* row does it on
  demand). That request carries no console address, no API key and nothing about you, only the app name and
  version in the User-Agent. Nothing is downloaded until you choose *Download and install*. With the setting off the
  app never contacts GitHub unless you press *Check now*. GitHub allows about 60 anonymous requests an hour per
  address, so the app checks at most daily and backs off when GitHub says so.
  - The update is fetched from `github.com/jezdd/Protect-TV/releases/download/...`; GitHub redirects that to a signed
    address on a `githubusercontent.com` host, which the app checks itself before following. A separate, locked-down
    connection is used for this, with Android's normal certificate checks. It is never used for your console and
    never sees the console's certificate pinning or key. Files over 60 MB are refused.
  - Before offering to install, the app checks that the file is an Android app with this app's package name, a
    higher version than the one installed, and signed with **the same certificate** as the copy you have. Anything
    else is deleted. So a copy you built yourself or one signed by someone else is told "signed with a different key"
    and never offered an update from the official releases.
  - Installing is done by Android's own installer and you confirm on the TV. Android may first ask you to allow
    *Install unknown apps* for Protect TV. The app never installs silently.
- The API key is stored in the app's private storage. Once saved it is never shown again (only its last four
  characters), and changing the console address means typing the key again.

## Building from source
Requirements: JDK 17, the Android SDK (platform 34), Gradle 8.7.

```
gradle assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. You can also open the folder in Android Studio.

Every push to `main` builds a debug APK in GitHub Actions; download it from the run's **Artifacts** section.

### Before pushing (maintainers)
Run `git config core.hooksPath tools/hooks` once per clone. The pre-push hook then refuses any push whose commits
contain a credential, a keystore or APK, or anything on your local denylist (`.git/secret-denylist`, one value
per line, never committed): your real API keys, addresses and device names.
The hook is optional. If you enable it, create that file first: it refuses every push while the file is
missing or empty.

### Publishing a release (maintainers)
Pushing a tag such as `v1.0.0` makes GitHub Actions build a **signed** APK and attach it to a new GitHub Release.
This needs four repository secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`.
For local release builds, put the same values in a `keystore.properties` file in the project root (`storeFile`,
`storePassword`, `keyAlias`, `keyPassword`). It's ignored by git and must never be committed.

## Licence
Apache License 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).

The app includes the AndroidX Media3 RTSP module as source (also Apache 2.0), with one change so it can play
UniFi Protect's Opus audio. See NOTICE for details.

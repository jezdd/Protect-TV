# Protect TV

<p align="center"><img src="art/banner.svg" alt="Protect TV" width="400"></p>

Watch your **UniFi Protect** cameras on your TV. Protect TV is a free, stand-alone app for
**Amazon Fire TV / FireStick**, **Android TV** and **Google TV**.

It talks directly to your UniFi console on your home network using the official Protect
Integration API. There's no cloud account, no extra server, and nothing to install on the console.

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
- Console status on the grid header: **CPU, memory and uptime**, updated every 30 seconds, with a warning if
  the console is busy (CPU 85%+ for about a minute) or low on memory (90%+). Can be turned off in Settings.
- Shows **RTSP OFF** on any camera without a stream switched on, and tells you how to turn it on in Protect

## Screenshots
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
- It only ever sends read requests (GET) to the console. A built-in check blocks anything else, and any request to a
  different address. Redirects aren't followed, so your API key can't be passed on.
- Console status (CPU, memory, uptime) comes from the console's **UniFi Network** Integration API, read-only, using
  the same API key. If your key or console has no Network API access, the status is simply not shown.
- The console uses a self-signed certificate, so the app accepts it. It only ever connects to the address you enter.

## Building from source
Requirements: JDK 17, the Android SDK (platform 34), Gradle 8.7.

```
gradle assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. You can also open the folder in Android Studio.

Every push to `main` builds a debug APK in GitHub Actions; download it from the run's **Artifacts** section.

### Publishing a release (maintainers)
Pushing a tag such as `v1.0.0` makes GitHub Actions build a **signed** APK and attach it to a new GitHub Release.
This needs four repository secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`.
For local release builds, put the same values in a `keystore.properties` file in the project root (`storeFile`,
`storePassword`, `keyAlias`, `keyPassword`). It's ignored by git and must never be committed.

## Licence
Apache License 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).

The app includes the AndroidX Media3 RTSP module as source (also Apache 2.0), with two small changes so it can play
UniFi Protect's Opus audio. See NOTICE for details.

# ShieldHero

An Android app that blocks adult content, distracting apps and short-video feeds, and makes the block hard to undo on impulse. All filtering runs on the phone, with no ads, accounts or tracking. It connects out only for updates and shared lists from GitHub, and for DNS lookups if you turn on the DNS filter.

**Download:** grab the latest APK from [Releases](../../releases) and install it (allow "Install unknown apps" for your browser or file manager). Updates install over the previous version and keep your settings. ShieldHero then updates itself in the background, without being opened (Android 12 and newer, once it may install apps; older versions download the update and ask for one tap).

**Android 13 or newer:** use the ShieldHero Installer from the newest `installer-v*` release (see [ShieldHero Installer](#shieldhero-installer)).

Requires Android 8.0 (API 26) or newer. Tested on an Android 17 emulator and written with older Xiaomi/MIUI phones in mind.

---

## Features

### Websites and browsers
- **Built-in blocklists** by category (adult content, social media, video & streaming, gambling & betting, dating, games), plus your own domains, keywords and allowlist.
- **Page-text scanning**: blocks explicit pages that no list knows about, by reading the visible page text. Sensitivity can be Relaxed, Balanced or Strict. Detected sites are added to your blocklist automatically.
- **SafeSearch, always on**, for Google, Bing, DuckDuckGo, Yahoo and Brave Search. With the DNS filter on, Google and Bing are also forced into safe mode at network level.
- **Gentle escape**: on a blocked page ShieldHero goes back two pages, checks again, and lands on google.com instead of throwing you to the home screen.
- **Browsers it can't read are blocked.** Supported: Brave, Chrome, Firefox, Firefox Focus, Edge, Samsung Internet, Opera, Opera Mini, Vivaldi, Kiwi, DuckDuckGo and Mi Browser. Any other browser is blocked, and so is a supported one whose address bar can't be read (for example after an update).
- **Optional DNS filter**: a local VPN that blocks domains in every app. Allowed lookups go to the family resolver you choose (AdGuard Family by default); other traffic does not pass through it.

### Apps and feeds
- Block apps outright or give them a daily time limit.
- Block short-video feeds inside apps (YouTube Shorts, Instagram and Facebook Reels, Snapchat Spotlight, X video, TikTok), plus custom view-id rules.
- **Reddit NSFW guard**: skips posts tagged NSFW and backs out of NSFW posts, videos, search results and 18+ communities. It keeps Safe Search and "Blur mature images" on and "Show mature content" off, blocks explicit searches, and covers reddit.com in browsers.
- **Safe apps**: apps that are never filtered. A new safe app only takes effect after a 2-day cooldown, or immediately with an accountability partner's code. An app that is also on the blocklist or Scroll limit is still blocked or limited.
- **Payment apps**: UPI and bank apps refuse to run while an accessibility service is on. ShieldHero can switch its own off while one is open and back on when you leave it. This needs Usage access and one command, once, from a computer: `adb shell pm grant com.shieldhero.app android.permission.WRITE_SECURE_SETTINGS`.

### Keywords
- Keyword blocking with a built-in word list, including 100 performer names.
- **Keyword allowlist** that overrides built-in words too (for example, to stop a common word from blocking).

### Staying on track
- **Focus sessions** (Pomodoro, deep work, custom) and **schedules** for profiles that switch on automatically.
- **Insights**: blocks per day, screen time, clean streak, journal and milestones.

---

## Anti-bypass protection

| Protection | What it does |
|---|---|
| **Strict Mode** | A fixed 48-hour lock that nothing ends early. The normal unlock rules apply after it. |
| **Unlock requests** | While protection is on, each change that weakens it needs its own request: type 200+ words by hand, wait 24 hours, then make that one change within 24 hours. |
| **Accountability partners** | A partner's one-time code approves a new safe app at once instead of after 2 days. It does not shorten any other wait. |
| **Uninstall protection** | Device administrator, so ShieldHero can't be uninstalled until it is turned off. |
| **Settings tamper guard** | While Strict Mode is on, or protection and uninstall protection are both on, screens that would switch ShieldHero off are covered instantly and closed. This includes App info, Force stop, Uninstall, Clear data, the accessibility switch and device-admin removal. Granting a missing permission is never blocked. |
| **Permission watchdog** | If accessibility, notifications, the VPN, autostart or another permission is turned off, a high-priority notification appears within seconds with a one-tap fix. It is also re-checked every 15 minutes and after a restart. |

---

## Setup

The first launch walks through the permissions:

| Permission | Why |
|---|---|
| Accessibility service | Reads browser address bars and page text, detects blocked apps and feeds, guards Settings. Required. |
| Display over other apps | Shows the block screen. Required. |
| Notifications | Focus timer, alerts, permission watchdog. Required. |
| Usage access | Daily time limits and screen-time insights. |
| Uninstall protection | Device administrator. |
| Ignore battery optimisation | Keeps protection alive in the background. |
| DNS filter (VPN) | Optional network-level blocking. |
| Autostart (Xiaomi only) | MIUI kills background apps without it. |

**On Xiaomi / MIUI phones,** also do the following:
- Turn on **Autostart** for ShieldHero (the setup screen links to it).
- Set **Battery saver → No restrictions**.
- Lock ShieldHero in the recent-apps screen.

---

## Privacy

- All filtering, page scanning and statistics happen on the device.
- The app has no analytics, no ads and no account.
- The DNS filter is a local VPN that answers DNS on the phone. It forwards allowed DNS lookups to the family resolver you choose; your other traffic does not go through it.
- Backups are plain JSON files you export and import yourself.

---

## Building from source

Requirements:
- JDK 17 or newer (Android Studio's bundled JBR works).
- Android SDK with platform 37.

```sh
./gradlew assembleDebug           # debug APK: app/build/outputs/apk/debug/
./gradlew testDebugUnitTest       # unit tests
./gradlew connectedDebugAndroidTest  # instrumented tests (device or emulator)
```

### Release builds

Release builds are minified with R8 and signed with a keystore described in `signing/keystore.properties`. That folder is git-ignored and never committed.

```properties
storeFile=signing/shieldhero-release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

```sh
./gradlew assembleRelease                 # app/build/outputs/apk/release/app-release.apk
./gradlew assembleRelease -Psmoke=true    # side-by-side copy (com.shieldhero.app.smoke) for testing the shrunk build
```

Without `signing/keystore.properties` the release APK is built unsigned.

### ShieldHero Installer

`installer/` is a small separate app (`com.shieldhero.installer`) that carries the signed ShieldHero APK and installs it through Android's `PackageInstaller` session API. It does not disable any Android protection: Android still asks to confirm the install, and the user still turns on Accessibility personally. 

Android 13+ refuses Accessibility to an app opened from a downloaded file. Emulator results for 1.5.7:

| | Plain APK (Files app) | Installer |
|---|---|---|
| Android 13 | Refused: "Restricted setting" | Accessibility can be turned on directly |
| Android 17 | Refused: "App was denied access" | Still refused until allowed |

Where it is refused: try once, then App info → ⋮ → **Allow restricted settings**. Android 14–16 have not been tested.

```sh
./gradlew :installer:assembleRelease      # signed with the same key as ShieldHero
```

The finished file is kept as `release/ShieldHero-Installer-<version>.apk`.

**Release it under its own tag,** `installer-v<version>`, and not as "Latest" (`gh release create ... --latest=false`). Never attach it to a `v*` release: the in-app updater takes the first `.apk` of a `v*` release, and would reject the installer as "not ShieldHero".

### Project layout

```
app/src/main/java/com/shieldhero/app/
  domain/    pure logic: blocklists, keyword and domain matching, content classifier,
             Strict Mode policy, safe apps, schedules, streaks (unit tested)
  engine/    BlockingEngine (active policy) and ProtectionGuard (unlock decisions)
  services/  accessibility service, tamper cover, DNS VPN, permission watchdog,
             focus timer, boot receiver, WorkManager jobs
  data/      Room database, DataStore settings, backup import/export
  ui/        Jetpack Compose screens (Material 3, light and dark)
  di/        AppContainer (manual dependency injection)
```

Stack: Kotlin, Jetpack Compose, Material 3, MVVM, Room, DataStore, WorkManager.

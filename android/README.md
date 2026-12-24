# ShieldHero

An Android app that blocks adult content, distracting apps and short-video feeds, and makes the block hard to undo on impulse. Everything runs on the phone: nothing is sent to a server, and there are no ads, accounts or paid features.

**Download:** grab the latest APK from [Releases](../../releases) and install it (allow "Install unknown apps" for your browser or file manager). Updates install over the previous version and keep your settings. ShieldHero then updates itself in the background, without being opened (Android 12 and newer, once it may install apps; older versions download the update and ask for one tap).

Requires Android 8.0 (API 26) or newer. Tested on an Android 17 emulator and written with older Xiaomi/MIUI phones in mind.

---

## Features

### Websites and browsers
- **Built-in blocklists** by category (adult content, social media, video & streaming, gambling & betting, dating, games), plus your own domains, keywords and allowlist.
- **Page-text scanning**: blocks explicit pages that no list knows about, by reading the visible page text. Sensitivity can be Relaxed, Balanced or Strict. Detected sites are added to your blocklist automatically.
- **SafeSearch, always on**, for Google, Bing, DuckDuckGo, Yahoo and Brave Search. With the DNS filter on, Google and Bing are also forced into safe mode at network level.
- **Gentle escape**: on a blocked page ShieldHero goes back two pages, checks again, and lands on google.com instead of throwing you to the home screen.
- **Browsers it can't read are blocked.** Supported: Brave, Chrome, Firefox, Firefox Focus, Edge, Samsung Internet, Opera, Opera Mini, Vivaldi, Kiwi, DuckDuckGo and Mi Browser. Any other browser is blocked, and so is a supported one whose address bar can't be read (for example after an update).
- **Optional DNS filter**: a local VPN that blocks domains in every app. No traffic leaves the phone through it.

### Apps and feeds
- Block apps outright or give them a daily time limit.
- Block short-video feeds inside apps (YouTube Shorts, Instagram and Facebook Reels, Snapchat Spotlight, X video, TikTok), plus custom view-id rules.
- **Reddit NSFW guard**: skips posts tagged NSFW and backs out of NSFW posts, videos and 18+ communities in the Reddit app.
- **Safe apps**: apps that are never filtered. A new safe app only takes effect after a 2-day cooldown, or immediately with an accountability partner's code.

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
| **Strict Mode** | Changes that weaken protection need an unlock first: a cooldown delay, a timed commitment (up to 2 days), a typing challenge of 5–8 lines, or PIN/biometric. |
| **Accountability partners** | A partner's one-time code can be required to weaken protection, with an emergency cooldown (up to 2 days) as a fallback. |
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
- The DNS filter is a local VPN that answers DNS on the phone. It does not route your traffic anywhere.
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

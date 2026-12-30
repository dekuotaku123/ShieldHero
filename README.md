<div align="center">

<img src="docs/images/logo.png" width="128" alt="ShieldHero logo">

# ShieldHero

### 🛡️ A free, open blocker for porn and distractions, on your phone *and* your computer

**No ads · No accounts · No tracking · Every feature free**

<p>
<img alt="Android" src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white">
<img alt="Windows: coming soon" src="https://img.shields.io/badge/Windows-coming%20soon-0078D4?style=for-the-badge&logo=windows&logoColor=white">
<img alt="Linux: coming soon" src="https://img.shields.io/badge/Linux-coming%20soon-FCC624?style=for-the-badge&logo=linux&logoColor=black">
</p>
<p>
<a href="../../releases"><img alt="Latest Android release" src="https://img.shields.io/github/v/release/dekuotaku123/ShieldHero?filter=v*&label=android%20release&style=flat-square&color=9B87F5"></a>
<img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white">
<img alt="C#" src="https://img.shields.io/badge/C%23-.NET%20Framework-512BD4?style=flat-square&logo=dotnet&logoColor=white">
<img alt="Python" src="https://img.shields.io/badge/Python-stdlib%20only-3776AB?style=flat-square&logo=python&logoColor=white">
<img alt="Privacy" src="https://img.shields.io/badge/tracking-none-FF6B6B?style=flat-square">
</p>

<a href="../../releases"><img alt="Download for Android" src="https://img.shields.io/badge/⬇%20Download-Android%20APK-3DDC84?style=for-the-badge"></a>
<img alt="Windows: coming soon" src="https://img.shields.io/badge/🪟%20Windows-coming%20soon-0078D4?style=for-the-badge">
<img alt="Linux: coming soon" src="https://img.shields.io/badge/🐧%20Linux-coming%20soon-FCC624?style=for-the-badge">

</div>

---

## 📸 Screenshots

<div align="center">

### 📱 Android

| 🛡️ Home | 🚫 Blocklist | ⏱️ Focus | 📊 Insights | ⚙️ Settings |
|:---:|:---:|:---:|:---:|:---:|
| <img src="docs/images/android-home.png" width="160" alt="Home: protection is on, clean streak"> | <img src="docs/images/android-blocklist.png" width="160" alt="Blocklist: apps, websites, keywords, feeds"> | <img src="docs/images/android-focus.png" width="160" alt="Focus sessions and blocking profiles"> | <img src="docs/images/android-insights.png" width="160" alt="Insights: streak and what got blocked"> | <img src="docs/images/android-settings.png" width="160" alt="Settings: protection, setup, DNS filter"> |

### 💻 Desktop

| 🪟 Windows dashboard | 🐧 Linux dashboard |
|:---:|:---:|
| <img src="docs/images/windows-dashboard.png" width="420" alt="ShieldHero PC dashboard"> | <img src="docs/images/linux-dashboard.png" width="420" alt="ShieldHero Linux control page"> |

| 🚫 What a blocked page looks like |
|:---:|
| <img src="docs/images/block-page.png" width="560" alt="ShieldHero block page: Access Denied"> |

</div>

<sub>Desktop screenshots use sample data; Android screenshots are from a test phone.</sub>

---

## 🎯 Pick your platform

<table>
<tr>
<td width="33%" valign="top">

### 📱 Android
**Status:** ✅ Released

- 🌐 Website, keyword and app blocking
- 🔍 Reads page text to catch unknown adult sites
- 🔒 SafeSearch always on
- 🎬 Blocks Shorts, Reels and other short-video feeds
- ⏱️ Focus sessions, schedules and daily app limits
- 💳 Makes way for UPI and bank apps ([one-time setup](android/README.md#apps-and-feeds))
- 🟠 Reddit NSFW guard, in the app and the browser
- 🔒 Strict Mode: a fixed 48-hour lock
- 🔄 **Updates itself** from GitHub Releases
- 📦 [Installer](https://dekuotaku123.github.io/ShieldHero/#installer) for Android 13 and newer

👉 [Android guide](android/README.md)

</td>
<td width="33%" valign="top">

### 🪟 Windows
**Status:** 🔜 Coming soon

- 🔐 Every network adapter locked to family DNS
- 🧱 Firewall rules stop DNS workarounds
- 📄 Hosts-file blocklist with ~920 sites
- 🧭 Browser policies: no incognito, SafeSearch
- 🧩 Blocker extension for Brave, Chrome and Edge
- 📦 One-click Setup installer
- 🚪 Closes unapproved browsers

👉 [Windows guide](pc/README.md)

</td>
<td width="33%" valign="top">

### 🐧 Linux
**Status:** 🔜 Coming soon

- 🔐 nftables sends all DNS through ShieldHero
- 🧹 Local DNS filter blocks whole sites *and* subdomains
- 🧩 Extension force-installed in Chrome, Brave, Edge
- 📦 apt and pacman refuse unapproved browsers
- 🚪 Other browsers are closed or uninstalled
- 🛡️ systemd lock that survives reboots

👉 [Linux guide](linux/README.md)

</td>
</tr>
</table>

---

## 🧠 How it works

```mermaid
flowchart LR
    U([🙋 You open a site]) --> B{🧩 Browser<br/>check}
    B -- keyword or<br/>your blocklist --> X[🚫 Access Denied]
    B -- looks fine --> D{🔐 Local<br/>DNS filter}
    D -- adult site or<br/>subdomain --> X
    D -- clean --> C{☁️ Family DNS<br/>resolver}
    C -- adult --> X
    C -- clean --> OK([✅ Page loads])

    classDef you fill:#9B87F5,stroke:#111,color:#fff,font-weight:bold
    classDef check fill:#FFD93D,stroke:#111,color:#111
    classDef block fill:#FF6B6B,stroke:#111,color:#fff,font-weight:bold
    classDef ok fill:#4ECDC4,stroke:#111,color:#111,font-weight:bold
    class U you
    class B,D,C check
    class X block
    class OK ok
```

| | Browser check | DNS filter | Family DNS resolver |
|---|---|---|---|
| 📱 Android | Accessibility service | Optional, a local VPN | AdGuard Family by default; you can pick another |
| 🪟 Windows, 🐧 Linux | Browser extension | Hosts file on Windows, local filter on Linux; DNS settings locked | Cloudflare for Families (1.1.1.3) |

Each layer catches what the one before it misses. Removing any of them on impulse is made slow on purpose.

---

## 🛡️ Hard to switch off on impulse

| | Protection | What it does |
|:---:|---|---|
| ⌨️ | **Typed challenge** | Pausing, turning off or loosening a rule means typing a long text by hand, with no pasting: 200+ words and then a 24-hour wait on Android, 5–10 lines on Windows and Linux. |
| 🔒 | **Strict Mode** *(Android)* | A fixed 48-hour lock that nothing ends early. The typed text and 24-hour wait still apply afterwards. |
| 🕵️ | **Tamper guard** | Screens that would stop, uninstall or clear ShieldHero are covered and closed. |
| 🔁 | **Self-repair** | DNS, hosts file, policies and services are put back within seconds if changed. |
| 🚪 | **Browser control** | Incognito is off, and a browser without the ShieldHero extension is closed. |
| 📦 | **Install blocking** *(Linux)* | Opera, Tor Browser, VPN apps and other workarounds can't be installed. |

> [!NOTE]
> Someone with full admin rights who is determined enough can always remove software from their own device. ShieldHero's goal is to make that **slow and deliberate**, so a moment of temptation passes before it works.

---

## 🛠️ Build it yourself

| Platform | Command | Needs |
|---|---|---|
| 📱 Android | `cd android` then `gradlew assembleRelease` | Android Studio / JDK 17 |
| 🪟 Windows | `powershell -ExecutionPolicy Bypass -File pc\build.ps1` | Nothing extra: uses the C# compiler built into Windows |
| 🐧 Linux | `sudo linux/install.sh` | Python 3, nftables, openssl |

All three share the same built-in adult site list (`android/.../domain/BuiltInLists.kt`, exported by `pc/tools/gen_domains.py`).

<div align="center">

---

Made with 💜 to help people take back their time and attention.

</div>

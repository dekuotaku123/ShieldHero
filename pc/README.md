# ShieldHero PC

Whole-PC porn blocker for Windows 10/11, the desktop companion of the ShieldHero Android app.
A background Windows service (runs as SYSTEM) keeps these protections on:

| Layer | What it does |
|---|---|
| Locked family DNS | Every network adapter uses Cloudflare's family resolver (1.1.1.3 / 1.0.0.3, IPv6 too). Changes are undone within ~15 s, or immediately when the network changes. |
| Firewall | Plain DNS (port 53) only to the family resolver, DNS-over-TLS (853) blocked, popular public resolvers (Google, Cloudflare 1.1.1.1, Quad9, OpenDNS, AdGuard, NextDNS...) blocked so apps cannot bypass it. |
| Hosts file | The ~920 built-in adult sites from the Android app (plus your own list) point nowhere; Google, Bing, DuckDuckGo and YouTube resolve to their SafeSearch / Restricted Mode addresses. |
| Browser policies | Brave, Chrome, Chromium, Edge and Firefox: SafeSearch forced, YouTube Restricted Mode, no incognito / InPrivate / private windows / guest mode, browser "secure DNS" locked off, Brave Tor off, your sites in the URL block list. Applies to browsers installed later too. Developer-mode (unpacked) extensions are off. |
| Other browsers | Opera, Vivaldi, Tor Browser, portable Chromium/Firefox builds and other forks are closed when they start (detected by name and by their Chromium `*_elf.dll` / Gecko `xul.dll` engine files). Chrome, Brave, Edge and Firefox only count when their exe carries the vendor's valid code signature, so a renamed portable build in the right folder is closed too. |
| Browser extension | The ShieldHero extension (`extension/` at the repo root; third-party licences in `extension/NOTICE.md`): 4,700+ porn-site rules, adult words in addresses and page text, proxy/translate/cache gateways, unsafe search engines, Facebook/Instagram Reels, porn results hidden from searches, and nude images blurred by an on-device AI model. It makes no internet requests and checks in with the service; only the ShieldHero app can turn it off. Load it once per browser with Load unpacked (steps in the app). |
| Extension check-in | Per browser (off by default): the browser stays open only while our extension checks in from inside it. The service reads which process owns the check-in connection and credits that browser's main process, so another program cannot check in for it. A browser that has not checked in for 150 s (90 s grace after it starts) is closed: disabled extension, `--disable-extensions`, a changed profile. |
| Tamper resistance | Administrators cannot stop, reconfigure or delete the service, or edit its files, while protection is on. A SYSTEM scheduled task restarts it every minute if needed. Pausing, turning off, removing a site or loosening a setting needs a typed challenge (5-10 lines, no paste). |

No paid store account needed. Nothing is sent anywhere; the control page is served on
`127.0.0.1:47613` only and needs a local secret token.

## Install

1. Download **ShieldHeroPC-Setup-<version>.exe** from the GitHub release (or build it, below).
2. Run it, accept the administrator prompt and press **Install**. Running a newer Setup later updates the app
   (only while protection is off).
3. Open **ShieldHero PC** from the Start menu or the desktop. It opens in its own window.

ShieldHero PC shows up in **Settings > Apps > Installed apps** like any other program.

## Uninstall

Settings > Apps > Installed apps > ShieldHero PC > **Uninstall**. While protection is on the uninstaller refuses
and removes nothing: open ShieldHero PC, choose **Turn off** (typed challenge), then uninstall again. It puts DNS,
browser settings, the hosts file and the firewall back the way they were.

## Build

Uses the C# compiler that ships with Windows, no downloads:
`powershell -ExecutionPolicy Bypass -File build.ps1` makes `dist\` (the app's files) and `out\ShieldHeroPC-Setup-<version>.exe`.
The version is in `src/Common/AppInfo.cs`.

## Test without changing anything

```
ShieldHeroPC.exe --self-test   # built-in tests
ShieldHeroPC.exe --dry-run     # lists what the service would change on this PC
```

## Limits

- A determined administrator can still undo it (take ownership, boot into safe mode, reinstall Windows); the goal is enough friction to stop impulses.
- VPN apps and phone hotspots with their own DNS settings are outside its control; captive Wi-Fi portals (hotels, airports) may need a short pause.
- Chrome, Brave and Edge only force-install extensions from their stores on a home PC, so the ShieldHero extension is loaded unpacked once per browser (Developer mode). With "close it unless the extension is running" on, removing or disabling it closes that browser. Firefox only runs Mozilla-signed extensions, so it relies on policies and DNS.
- Turn on "require the extension" for a browser only after the extension shows up on that browser's extensions page.

## Layout

```
src/Service/   ShieldHeroPC.exe: service, guards (DNS, firewall, hosts, policies, browsers), control server, self-tests
src/Launcher/  ShieldHeroPC-Launcher.exe: the dashboard app (its own window, drawn with Windows' WebView2)
src/Setup/     ShieldHeroPC-Setup-<version>.exe: installer with every file inside; adds the Installed apps entry
src/Uninstall/ "Uninstall ShieldHero PC.exe": removes everything, only after protection was turned off
src/Common/    AppInfo.cs (version, names, folders) and the administrator manifest
lib/webview2/  WebView2 SDK DLLs (Microsoft-signed)
ui/index.html  dashboard page
data/          adult-domains.txt (generated from the Android app by tools/gen_domains.py), shieldhero.ico (tools/make-icon.ps1)
build.ps1
```

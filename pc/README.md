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
| Browser extension | The ShieldHero extension (shared with ShieldHero Linux: your sites and adult keywords in URLs and page text) is packed and signed on this PC and force-installed by policy: no Remove or Disable button. On a home PC, Chrome only accepts it after it joins a free Chrome Enterprise Core organization (paste the enrollment token in the app); Brave and Edge may refuse it, check in a VM first. |
| Extension check-in | Per browser (off by default): the browser stays open only while our extension checks in from inside it. The service reads which process owns the check-in connection and credits that browser's main process, so another program cannot check in for it. A browser that has not checked in for 150 s (90 s grace after it starts) is closed: disabled extension, `--disable-extensions`, a changed profile. |
| Tamper resistance | Administrators cannot stop, reconfigure or delete the service, or edit its files, while protection is on. A SYSTEM scheduled task restarts it every minute if needed. Pausing, turning off, removing a site or loosening a setting needs a typed challenge (5-10 lines, no paste). |

No paid store account needed. Nothing is sent anywhere; the control page is served on
`127.0.0.1:47613` only and needs a local secret token.

## Install

1. Build (uses the C# compiler that ships with Windows, no downloads): `powershell -ExecutionPolicy Bypass -File build.ps1`
2. In `dist\`, double-click **Install ShieldHero PC.cmd** and accept the administrator prompt.
3. Open **ShieldHero PC** from the Start menu to see the status, add sites, pause or turn off.

## Uninstall

Open ShieldHero PC, choose **Turn off** (typed challenge), then run as administrator:
`powershell -ExecutionPolicy Bypass -File "C:\Program Files\ShieldHero PC\uninstall.ps1"`

## Test without changing anything

```
ShieldHeroPC.exe --self-test   # built-in tests
ShieldHeroPC.exe --dry-run     # lists what the service would change on this PC
```

## Limits

- A determined administrator can still undo it (take ownership, boot into safe mode, reinstall Windows); the goal is enough friction to stop impulses.
- VPN apps and phone hotspots with their own DNS settings are outside its control; captive Wi-Fi portals (hotels, airports) may need a short pause.
- The extension needs Chrome Enterprise Core for Chrome. Brave and Edge on an unmanaged PC probably refuse self-hosted extensions; until a VM test shows otherwise, leave "require the extension" off for them (or they would be closed 90 s after starting). Firefox would need a Mozilla-signed build, so it relies on policies only.
- Turn on "require the extension" for a browser only after the extension shows up on that browser's extensions page.

## Layout

```
src/Service/   ShieldHeroPC.exe: service, guards (DNS, firewall, hosts, policies, browsers), control server, self-tests
src/Launcher/  ShieldHeroPC-Launcher.exe: Start menu shortcut that opens the control page
ui/index.html  control page
data/          adult-domains.txt (generated from the Android app by tools/gen_domains.py)
build.ps1, install.ps1, uninstall.ps1, "Install ShieldHero PC.cmd"
```

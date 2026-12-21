# ShieldHero

A free, open blocker for porn and distractions, with no ads, accounts or tracking.

| Folder | What it is | Status |
|---|---|---|
| [`android/`](android/) | ShieldHero for Android: app, website and keyword blocking, page scanning, SafeSearch, Strict Mode, focus sessions, partners | Released, see [Releases](../../releases) for the APK |
| [`pc/`](pc/) | ShieldHero PC for Windows 10/11: locked family DNS, firewall rules against DNS bypass, hosts-file blocklist, browser policies (Brave, Chrome, Edge, Firefox), closes other browsers, typed-challenge unlock | In testing, not released yet |
| [`linux/`](linux/) | ShieldHero Linux: nftables DNS lock to family DNS, hosts-file blocklist and SafeSearch, browser policies, closes other browsers, systemd lock with typed-challenge unlock | In testing, not released yet |

All three share the same built-in adult site list (`android/.../domain/BuiltInLists.kt`; `pc/tools/gen_domains.py` exports it for Windows and Linux).

## Build

- **Android:** open `android/` in Android Studio, or `cd android` then `gradlew assembleRelease`. See [android/README.md](android/README.md).
- **PC:** `powershell -ExecutionPolicy Bypass -File pc\build.ps1` (uses the C# compiler built into Windows). See [pc/README.md](pc/README.md).
- **Linux:** no build step: `sudo linux/install.sh`. See [linux/README.md](linux/README.md).

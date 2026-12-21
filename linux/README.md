# ShieldHero Linux

Whole-computer porn blocker for Linux (Ubuntu, Debian, Fedora, Arch and others with systemd).
It works like the Windows version and needs no browser extension. It is one Python 3 script that uses only the standard library.

## What it does

| Layer | How |
|---|---|
| DNS lock | An nftables table (`inet shieldhero`) sends **every** DNS query (port 53, from this computer, VMs and containers) to Cloudflare for Families (1.1.1.3). It also blocks DNS-over-TLS (853) and the well-known public DNS-over-HTTPS resolvers. |
| Hosts file | A managed section in `/etc/hosts` blocks about 900 adult sites plus your own list. It forces Google, YouTube, Bing and DuckDuckGo SafeSearch, and turns off browser DoH (via the `use-application-dns.net` canary and the DoH hostnames). |
| Browser policies | Chrome, Chromium, Brave and Edge get managed policies: SafeSearch, YouTube Restricted, no incognito or guest mode, no secure DNS, plus your blocklist. Brave also gets no Tor windows. Firefox gets no private windows, no about:config, DoH off and a website filter. |
| Proxy / VPN | Browser policies pin the proxy to the system setting, so proxy and VPN extensions cannot route around DNS. Brave VPN and Brave's Tor windows are off. |
| Other browsers and tunnels | Opera, Vivaldi, LibreWolf, Tor Browser, Flatpak browsers and other forks are closed as soon as they start (checked every 2 s in `/proc`). So are Tor, dnscrypt-proxy, cloudflared, Cloudflare WARP and similar encrypted-DNS proxies. Electron and CEF apps are left alone. |
| Tamper protection | While protection is on: `systemctl stop`, `mask` and adding drop-ins in `/etc` are refused, and disabling is undone. Runtime or global drop-in overrides are removed, and a stopped service restarts itself within about 10 s. A frozen daemon (`kill -STOP`) is restarted by the systemd watchdog. Its files and settings are immutable, and a hand-edited settings file is restored. `/etc/hosts`, `/etc/nsswitch.conf`, the nftables table and browser policy files are repaired within 15 s, even if made immutable or bind-mounted over. Turning it off requires the typed challenge (5–10 lines, no paste). |

## Install

```sh
sudo ./install.sh
```

Then open **ShieldHero** from the app menu, or run `shieldhero open`. The control page runs on `http://127.0.0.1:47613`.

## Uninstall

Turn protection off in the app (typed challenge) first, then run:

```sh
sudo /opt/shieldhero/uninstall.sh
```

## Commands

| Command | |
|---|---|
| `shieldhero open` | open the control page |
| `sudo shieldhero status` | show what is enforced |
| `sudo shieldhero dry-run` | show what it would change, without changing anything |
| `shieldhero demo [secs]` | run the control page on simulated settings (writes nothing to the system) |

## Limits

Someone with root access who is determined enough can always remove software from their own computer. ShieldHero makes that slow and deliberate, not impossible. Things it cannot stop:

- Booting into recovery mode or from a live USB.
- A remote SSH tunnel used as a SOCKS proxy (`ssh -D`).
- A home-made DNS-over-HTTPS client that talks to a server not on its list.
- Firefox extensions that use the `proxy.onRequest` API (Chromium browsers are covered by policy).

## Tests

```sh
python3 -m unittest discover -s tests -v
```

The unit tests use only a scratch folder; run as root, they also check that the nftables ruleset loads.

`tests/vm_test.py` (install, checks, turn off, uninstall) and `tests/vm_edge_test.py` (about 60 bypass attempts, across a reboot) **install ShieldHero**. Run them only in a throwaway VM:

```sh
sudo python3 tests/vm_test.py
sudo python3 tests/vm_edge_test.py phase1 && sudo reboot
sudo python3 tests/vm_edge_test.py phase2
```

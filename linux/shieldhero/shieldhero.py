#!/usr/bin/env python3
"""ShieldHero Linux: whole-system porn blocker (the Linux companion of ShieldHero for Android/Windows).

Runs as a root systemd service and keeps these protections on:
  * nftables: every DNS query on the machine (and from containers/VMs it routes) is redirected to
    Cloudflare's family resolver; DNS-over-TLS/QUIC and well-known public resolvers are blocked.
  * /etc/hosts: built-in adult list + your own sites point nowhere; search engines and YouTube point
    at their SafeSearch / Restricted Mode addresses; DNS-over-HTTPS endpoints are blocked.
  * Browser policies for Chrome, Chromium, Brave, Edge and Firefox (SafeSearch, no incognito/private
    windows, browser secure-DNS off, your sites in their block lists).
  * Local DNS filter (127.0.0.1:5399): blocks listed sites and all their subdomains, forwards the rest
    to the family resolver. nftables sends this computer's DNS to it (straight to 1.1.1.3 if it is down).
  * The ShieldHero browser extension is force-installed by policy in Chrome, Chromium, Brave and Edge
    (cannot be disabled or removed): keyword and page-content blocking. A policy browser whose
    extension stops checking in is closed.
  * Other browsers (Opera, Vivaldi, Tor Browser, Flatpak browsers, forks...) are closed when they start;
    apt and pacman refuse to install them and they are uninstalled if they get installed another way.
  * Weakening anything needs a typed challenge on the local control page (127.0.0.1:47613).

Only the Python 3 standard library is used. Commands:
  shieldhero daemon | open | status | dry-run | cleanup
"""
import errno
import hashlib
import http.server
import json
import os
import random
import re
import secrets
import shutil
import signal
import socket
import subprocess
import sys
import threading
import time
import uuid
from datetime import datetime

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import crx           # noqa: E402  packs the browser extension (CRX3)
import dnsfilter     # noqa: E402  local filtering DNS forwarder
import installguard  # noqa: E402  blocks installing unauthorized browsers
import listsync      # noqa: E402  shared blocklist/whitelist from GitHub

VERSION = "1.1.0"
PORT = 47613
EXT_UPDATE_URL = "http://127.0.0.1:%d/ext/update.xml" % PORT
DNS_FILTER_PORT = 5399
DNS_MARK = 0x5348   # set on the DNS filter's own upstream queries so nftables lets them through
INSTALL_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_DATA_DIR = "/var/lib/shieldhero"
DATA_DIR = os.environ.get("SHIELDHERO_DATA", DEFAULT_DATA_DIR)
HOSTS_PATH = os.environ.get("SHIELDHERO_HOSTS", "/etc/hosts")
# Prefix for every /etc policy path, so tests can write into a scratch folder.
POLICY_ROOT = os.environ.get("SHIELDHERO_POLICY_ROOT", "")
NSS_PATH = os.environ.get("SHIELDHERO_NSSWITCH", "/etc/nsswitch.conf")
TICK_SECONDS = 15
SERVICE = "shieldhero.service"

FAMILY_V4 = ["1.1.1.3", "1.0.0.3"]
FAMILY_V6 = ["2606:4700:4700::1113", "2606:4700:4700::1003"]

PUBLIC_RESOLVERS_V4 = [
    "8.8.8.8", "8.8.4.4", "1.1.1.1", "1.0.0.1", "1.1.1.2", "1.0.0.2", "9.9.9.9", "149.112.112.112",
    "9.9.9.10", "149.112.112.10", "208.67.222.222", "208.67.220.220", "208.67.222.2", "208.67.220.2",
    "94.140.14.14", "94.140.15.15", "94.140.14.140", "94.140.14.141", "76.76.2.0", "76.76.10.0",
    "76.76.2.2", "76.76.10.2", "185.228.168.9", "185.228.169.9", "45.90.28.0", "45.90.30.0",
    "8.26.56.26", "8.20.247.20", "64.6.64.6", "64.6.65.6", "4.2.2.1", "4.2.2.2", "77.88.8.8",
    "77.88.8.1", "223.5.5.5", "223.6.6.6", "119.29.29.29", "180.76.76.76", "156.154.70.1",
    "156.154.71.1", "84.200.69.80", "84.200.70.40", "195.46.39.39", "195.46.39.40", "162.159.36.1", "162.159.46.1",
    "185.222.222.222", "45.11.45.11", "193.110.81.0", "185.253.5.0", "194.242.2.2", "194.242.2.3",
    "194.242.2.4", "9.9.9.11", "149.112.112.11", "76.223.122.150", "76.76.19.19", "176.103.130.130",
]
PUBLIC_RESOLVERS_V6 = [
    "2001:4860:4860::8888", "2001:4860:4860::8844", "2606:4700:4700::1111", "2606:4700:4700::1001",
    "2606:4700:4700::1112", "2606:4700:4700::1002", "2620:fe::fe", "2620:fe::9",
]

# DNS-over-HTTPS endpoints (hosts file can only block exact names). The Firefox canary domain makes
# Firefox switch off its own DoH by default.
DOH_HOSTS = [
    "use-application-dns.net", "dns.google", "dns.google.com", "cloudflare-dns.com",
    "mozilla.cloudflare-dns.com", "chrome.cloudflare-dns.com", "one.one.one.one",
    "1dot1dot1dot1.cloudflare-dns.com", "security.cloudflare-dns.com", "dns.quad9.net",
    "dns9.quad9.net", "dns10.quad9.net", "dns11.quad9.net", "doh.opendns.com", "dns.adguard.com",
    "dns.adguard-dns.com", "unfiltered.adguard-dns.com", "dns.nextdns.io", "doh.cleanbrowsing.org",
    "freedns.controld.com", "dns.controld.com", "doh.mullvad.net", "dns.mullvad.net",
    "base.dns.mullvad.net", "adblock.dns.mullvad.net", "doh.dns.sb", "dns.alidns.com", "doh.pub",
    "dns.twnic.tw", "doh.libredns.gr", "dns0.eu", "zero.dns0.eu", "open.dns0.eu",
    "dns.cloudflare.com", "family.cloudflare-dns.com", "doh.ffmuc.net", "dns.digitale-gesellschaft.ch",
    "doh.applied-privacy.net", "dns.switch.ch", "odvr.nic.cz", "dns.njal.la", "doh.360.cn",
    "dns.rabbitdns.org", "dns.brahma.world", "doh.tiar.app", "puredns.org", "doh.xfinity.com",
    "anycast.dns.nextdns.io", "doh.familyshield.opendns.com",
    "dns.decloudus.com", "doh.post-quantum.dns.sb", "max.rethinkdns.com", "sky.rethinkdns.com",
    "basic.rethinkdns.com", "dns.mullvad.net", "all.dns.mullvad.net", "dns.bebasid.com",
    "doh.opendns.com", "dns.surfsharkdns.com", "dns.yandex.ru", "common.dot.dns.yandex.net",
    "cloudflare-gateway.com", "dns.comss.one", "router.comss.one", "dns.malw.link",
    "1.1.1.1.cloudflare-dns.com", "dns64.dns.google", "8888.google",
]

SAFE_MAP = {
    "forcesafesearch.google.com": ["www.google.com", "google.com", "www.google.co.in", "google.co.in",
                                   "www.google.co.uk", "google.co.uk"],
    "strict.bing.com": ["www.bing.com", "bing.com"],
    "safe.duckduckgo.com": ["duckduckgo.com", "www.duckduckgo.com"],
    "restrictmoderate.youtube.com": ["www.youtube.com", "m.youtube.com", "youtubei.googleapis.com",
                                     "youtube.googleapis.com", "www.youtube-nocookie.com"],
}

HOSTS_BEGIN = "# >>> ShieldHero (managed automatically, do not edit)"
HOSTS_END = "# <<< ShieldHero"

CHALLENGE_BANK = [
    "I installed ShieldHero because I care about who I am becoming.",
    "This urge is temporary and it will pass if I give it a few minutes.",
    "I am choosing to turn off protection and I take responsibility for it.",
    "Every time I hold the line it gets a little easier the next time.",
    "My future self will thank me for the discipline I show right now.",
    "I can go for a walk, drink some water and come back with a clear head.",
    "Real connection matters more than a few minutes of cheap distraction.",
    "I am stronger than a habit that only wants me to feel worse later.",
    "If I am bored, lonely or stressed, I can name it and deal with it honestly.",
    "Turning this off will not fix the feeling I am trying to escape.",
    "I respect my time, my focus and the people who depend on me.",
    "One good decision now protects a streak I worked hard to build.",
]


def now_ms():
    return int(time.time() * 1000)


# ---- settings & log ---------------------------------------------------------------------------

class Settings:
    FIELDS = {"enabled": True, "pausedUntil": 0, "lockDns": True, "blockOtherBrowsers": True,
              "challengeLines": 5, "custom": [], "safeIps": {}, "safeIpsAt": 0}

    def __init__(self, **kw):
        for k, v in self.FIELDS.items():
            setattr(self, k, kw.get(k, json.loads(json.dumps(v))))
        self.challengeLines = max(5, int(self.challengeLines))

    def active(self, now):
        # A pause is at most 120 minutes; if it seems longer the clock was moved back.
        return bool(self.enabled) and (now >= self.pausedUntil or self.pausedUntil - now > 121 * 60000)

    def to_dict(self):
        return {k: getattr(self, k) for k in self.FIELDS}


def settings_path():
    return os.path.join(DATA_DIR, "settings.json")


def load_settings():
    try:
        with open(settings_path(), encoding="utf-8") as f:
            return Settings(**json.load(f))
    except FileNotFoundError:
        return Settings()
    except Exception as e:  # corrupt file: fall back to safe defaults (protection on)
        log("Settings unreadable, using defaults: %s" % e)
        return Settings()


def save_settings(s):
    os.makedirs(DATA_DIR, exist_ok=True)
    real = DATA_DIR == DEFAULT_DATA_DIR
    tmp = settings_path() + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(s.to_dict(), f)
    if real:
        set_immutable(settings_path(), False)
    os.replace(tmp, settings_path())
    if real and s.enabled:
        set_immutable(settings_path(), True)   # while on, a plain edit of the file fails


def last_state_event():
    """'off' if the last on/off event in the log is a challenge-passed turn-off, else 'on' or None."""
    try:
        with open(os.path.join(DATA_DIR, "events.log"), encoding="utf-8") as f:
            for line in reversed(f.readlines()):
                if "Turned off with the challenge" in line:
                    return "off"
                if "Protection is ON" in line or "Turned on from the control page" in line:
                    return "on"
    except OSError:
        pass
    return None


def set_immutable(path, on):
    if os.geteuid() == 0 and shutil.which("chattr") and os.path.lexists(path) and not os.path.islink(path):
        run(["chattr", "+i" if on else "-i", path])


def unmount_over(path):
    """Removes anything bind-mounted over one of our files, so we read and repair the real one."""
    for _ in range(5):
        try:
            with open("/proc/self/mountinfo", encoding="utf-8") as f:
                mounted = any(line.split()[4] == path for line in f if len(line.split()) > 4)
        except OSError:
            return
        if not mounted:
            return
        run(["umount", "-l", path])
        log("Something was mounted over %s; removed it" % path)


def replace_file(tmp, path):
    """os.replace that undoes the usual tricks: an immutable target or something mounted over it."""
    try:
        os.replace(tmp, path)
        return
    except OSError as e:
        if e.errno in (errno.EPERM, errno.EACCES):
            run(["chattr", "-i", path])
            log("%s had been made immutable; unlocked it to repair it" % path)
        elif e.errno == errno.EBUSY:
            run(["umount", "-l", path])
            log("Something was mounted over %s; removed it" % path)
        else:
            raise
    os.replace(tmp, path)


_log_lock = threading.Lock()
LOG_TO_CONSOLE = False


def log(msg):
    line = datetime.now().strftime("%Y-%m-%d %H:%M:%S") + "  " + msg
    if LOG_TO_CONSOLE:
        print(line, flush=True)
    with _log_lock:
        try:
            os.makedirs(DATA_DIR, exist_ok=True)
            path = os.path.join(DATA_DIR, "events.log")
            with open(path, "a", encoding="utf-8") as f:
                f.write(line + "\n")
            if os.path.getsize(path) > 96 * 1024:
                with open(path, encoding="utf-8") as f:
                    lines = f.readlines()[-400:]
                with open(path, "w", encoding="utf-8") as f:
                    f.writelines(lines)
        except OSError:
            pass


def recent_events(n):
    try:
        with open(os.path.join(DATA_DIR, "events.log"), encoding="utf-8") as f:
            return [l.rstrip("\n") for l in f.readlines()[-n:]][::-1]
    except OSError:
        return []


def run(cmd, input_text=None):
    try:
        p = subprocess.run(cmd, input=input_text, capture_output=True, text=True, timeout=20)
        return p.returncode, (p.stdout or "") + (p.stderr or "")
    except (OSError, subprocess.TimeoutExpired) as e:
        return 1, str(e)


# ---- challenge --------------------------------------------------------------------------------

def normalize(text):
    return re.sub(r"\s+", " ", (text or "").strip().lower())


class Challenge:
    def __init__(self, lines, now):
        picked = random.sample(CHALLENGE_BANK, max(5, min(lines, len(CHALLENGE_BANK))))
        self.id = uuid.uuid4().hex
        self.text = "\n".join(picked)
        self.expires_at = now + 15 * 60 * 1000

    def accepts(self, cid, answer, now):
        return cid == self.id and now <= self.expires_at and normalize(answer) == normalize(self.text)


def clean_domain(value):
    d = (value or "").strip().lower()
    d = re.sub(r"^[a-z]+://", "", d)
    d = re.split(r"[/?#]", d)[0].split(":")[0]
    if d.startswith("www."):
        d = d[4:]
    return d if re.fullmatch(r"([a-z0-9-]+\.)+[a-z0-9-]{2,}", d) else None


# ---- nftables DNS lock ------------------------------------------------------------------------

class DnsGuard:
    TABLE = "shieldhero"

    def __init__(self):
        self.filter_v4 = False   # local DNS filter answering on 127.0.0.1:DNS_FILTER_PORT
        self.filter_v6 = False   # ... and on [::1]:DNS_FILTER_PORT

    @staticmethod
    def ruleset(filter_v4=False, filter_v6=False):
        fam4, fam6 = ", ".join(FAMILY_V4), ", ".join(FAMILY_V6)
        pub4, pub6 = ", ".join(PUBLIC_RESOLVERS_V4), ", ".join(PUBLIC_RESOLVERS_V6)
        # With the local filter running, every DNS query from this computer goes to it (it blocks listed
        # sites and all their subdomains, then asks the family resolver). Its own queries carry DNS_MARK.
        # Without it, queries go straight to the family resolver as before.
        if filter_v4:
            out4 = f"meta nfproto ipv4 meta l4proto {{ tcp, udp }} th dport 53 dnat ip to 127.0.0.1:{DNS_FILTER_PORT}"
        else:
            out4 = f"meta l4proto {{ tcp, udp }} th dport 53 ip daddr != @family4 dnat ip to {FAMILY_V4[0]}"
        if filter_v6:
            out6 = f"meta nfproto ipv6 meta l4proto {{ tcp, udp }} th dport 53 dnat ip6 to [::1]:{DNS_FILTER_PORT}"
        else:
            out6 = f"meta l4proto {{ tcp, udp }} th dport 53 ip6 daddr != @family6 dnat ip6 to {FAMILY_V6[0]}"
        body = f"""table inet {DnsGuard.TABLE} {{
	set family4 {{ type ipv4_addr; elements = {{ {fam4} }} }}
	set family6 {{ type ipv6_addr; elements = {{ {fam6} }} }}
	set resolvers4 {{ type ipv4_addr; elements = {{ {pub4} }} }}
	set resolvers6 {{ type ipv6_addr; elements = {{ {pub6} }} }}
	chain dns_out {{
		type nat hook output priority -100; policy accept;
		meta mark {DNS_MARK:#x} ip daddr @family4 return
		meta mark {DNS_MARK:#x} ip6 daddr @family6 return
		ip daddr 127.0.0.0/8 return
		ip6 daddr ::1 return
		{out4}
		{out6}
	}}
	chain dns_forward {{
		type nat hook prerouting priority -100; policy accept;
		meta l4proto {{ tcp, udp }} th dport 53 ip daddr != @family4 fib daddr type != local dnat ip to {FAMILY_V4[0]}
		meta l4proto {{ tcp, udp }} th dport 53 ip6 daddr != @family6 fib daddr type != local dnat ip6 to {FAMILY_V6[0]}
	}}
	chain block_out {{
		type filter hook output priority 0; policy accept;
		meta l4proto {{ tcp, udp }} th dport 853 reject
		ip daddr @resolvers4 reject
		ip6 daddr @resolvers6 reject
		meta l4proto {{ tcp, udp }} th dport 53 ip daddr != @family4 ip daddr != 127.0.0.0/8 reject
		meta l4proto {{ tcp, udp }} th dport 53 ip6 daddr != @family6 ip6 daddr != ::1 reject
		ct direction original meta l4proto {{ tcp, udp }} ct original proto-dst 53 ip daddr != @family4 ip daddr != 127.0.0.0/8 reject
		ct direction original meta l4proto {{ tcp, udp }} ct original proto-dst 53 ip6 daddr != @family6 ip6 daddr != ::1 reject
	}}
	chain block_forward {{
		type filter hook forward priority 0; policy accept;
		meta l4proto {{ tcp, udp }} th dport 853 reject
		ip daddr @resolvers4 reject
		ip6 daddr @resolvers6 reject
		meta l4proto {{ tcp, udp }} th dport 53 ip daddr != @family4 reject
		meta l4proto {{ tcp, udp }} th dport 53 ip6 daddr != @family6 reject
		ct direction original meta l4proto {{ tcp, udp }} ct original proto-dst 53 ip daddr != @family4 reject
		ct direction original meta l4proto {{ tcp, udp }} ct original proto-dst 53 ip6 daddr != @family6 reject
	}}
}}
"""
        return body

    def status(self):
        """True when our table is loaded, still has all its rules and sends DNS where it should now."""
        code, out = run(["nft", "list", "table", "inet", self.TABLE])
        if code != 0:
            return False
        local4 = "dnat ip to 127.0.0.1:%d" % DNS_FILTER_PORT in out
        local6 = "dnat ip6 to [::1]:%d" % DNS_FILTER_PORT in out
        return local4 == self.filter_v4 and local6 == self.filter_v6 \
            and (local4 or "dnat ip to %s" % FAMILY_V4[0] in out) and (local6 or "dnat ip6 to %s" % FAMILY_V6[0] in out) \
            and out.count("dnat ip") >= 2 and out.count("reject") >= 14 and out.count("ct original") >= 4 \
            and out.count("meta mark") >= 2

    def target(self):
        return "local filter, then %s" % FAMILY_V4[0] if self.filter_v4 else FAMILY_V4[0]

    def enforce(self, on, dry_run, report):
        if not shutil.which("nft"):
            report.append("DNS lock: nftables (nft) is not installed")
            return
        loaded = self.status()
        if on and not loaded:
            report.append(("WOULD load" if dry_run else "Loading") + " nftables DNS lock (redirect to %s)" % self.target())
            if not dry_run:
                script = f"table inet {self.TABLE}\ndelete table inet {self.TABLE}\n" + \
                    self.ruleset(self.filter_v4, self.filter_v6)
                code, out = run(["nft", "-f", "-"], script)
                log("DNS lock applied" if code == 0 else "DNS lock failed: " + out.strip())
                if code == 0 and shutil.which("resolvectl"):
                    run(["resolvectl", "flush-caches"])   # forget answers cached before the lock
        elif not on and run(["nft", "list", "table", "inet", self.TABLE])[0] == 0:
            report.append(("WOULD remove" if dry_run else "Removing") + " nftables DNS lock")
            if not dry_run:
                run(["nft", "delete", "table", "inet", self.TABLE])
                log("DNS lock removed")
        else:
            report.append("DNS lock: " + ("ok" if on else "off"))


# ---- hosts file -------------------------------------------------------------------------------

class HostsGuard:
    def __init__(self, built_in):
        self.built_in = built_in

    @staticmethod
    def refresh_safe_ips(s, now):
        if now - s.safeIpsAt < 6 * 3600 * 1000 and len(s.safeIps) == len(SAFE_MAP):
            return False
        changed = False
        for target in SAFE_MAP:
            try:
                ips = sorted({ai[4][0] for ai in socket.getaddrinfo(target, 443, proto=socket.IPPROTO_TCP)})
                if ips:
                    s.safeIps[target] = ips
                    changed = True
            except OSError:
                pass  # offline: keep cached addresses
        s.safeIpsAt = now
        return changed

    def build_section(self, custom, safe_ips):
        out = [HOSTS_BEGIN]
        for target, hosts in SAFE_MAP.items():
            ips = safe_ips.get(target) or []
            v4 = next((i for i in ips if "." in i and ":" not in i), None)
            v6 = next((i for i in ips if ":" in i), None)
            for h in hosts:
                if v4:
                    out.append(f"{v4} {h}")
                if v6:
                    out.append(f"{v6} {h}")
        names = set()
        for d in list(self.built_in) + list(custom) + DOH_HOSTS:
            h = d.strip().lower()
            if not h or h.startswith("."):
                continue
            names.add(h)
            if not h.startswith("www.") and h not in DOH_HOSTS:
                names.add("www." + h)
        ordered = sorted(names)
        out += ["0.0.0.0 " + h for h in ordered]
        out += [":: " + h for h in ordered]
        out.append(HOSTS_END)
        return "\n".join(out)

    @staticmethod
    def merge(existing, section):
        text = existing or ""
        b, e = text.find(HOSTS_BEGIN), text.find(HOSTS_END)
        if b >= 0 and e > b:
            outside = text[:b].rstrip("\n") + text[e + len(HOSTS_END):].rstrip("\n")
        else:
            outside = text.rstrip("\n")
        if section is None:
            return outside + "\n" if outside else ""
        return (outside + "\n\n" if outside else "") + section + "\n"

    def enforce(self, on, s, dry_run, report, extra=()):
        try:
            if not dry_run and os.geteuid() == 0:
                unmount_over(HOSTS_PATH)
            try:
                with open(HOSTS_PATH, encoding="utf-8") as f:
                    current = f.read()
            except FileNotFoundError:
                current = ""
            wanted = self.merge(current, self.build_section(list(s.custom) + [d for d in extra if d not in s.custom], s.safeIps) if on else None)
            same = current.rstrip() == wanted.rstrip()
            report.append("Hosts: " + ("ok" if same else ("WOULD update" if dry_run else "updated")) + " (%d lines)" % wanted.count("\n"))
            if same or dry_run:
                return
            tmp = HOSTS_PATH + ".shieldhero.tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                f.write(wanted)
            os.chmod(tmp, 0o644)
            replace_file(tmp, HOSTS_PATH)
            log("Hosts file blocklist applied" if on else "Hosts file blocklist removed")
        except OSError as e:
            report.append("Hosts: %s" % e)


def fix_nss_hosts(text):
    """Make sure name lookups read /etc/hosts first. Returns the fixed text, or None if it was fine."""
    lines = (text or "").split("\n")
    for i, line in enumerate(lines):
        m = re.match(r"^\s*hosts\s*:(.*)$", line)
        if not m:
            continue
        tokens = m.group(1).split("#")[0].split()
        if tokens and tokens[0] == "files":
            return None
        rest, skip = [], False
        for tok in tokens:
            if skip and tok.startswith("["):
                continue
            skip = tok == "files"
            if not skip:
                rest.append(tok)
        lines[i] = "hosts:          " + " ".join(["files"] + (rest or ["dns"]))
        return "\n".join(lines)
    return (text.rstrip("\n") + "\n" if text else "") + "hosts:          files dns\n"


def enforce_nss(dry_run, report):
    if not dry_run and os.geteuid() == 0:
        unmount_over(NSS_PATH)
    try:
        with open(NSS_PATH, encoding="utf-8") as f:
            current = f.read()
    except FileNotFoundError:
        current = ""
    except OSError as e:
        report.append("nsswitch: %s" % e)
        return
    fixed = fix_nss_hosts(current)
    if fixed is None:
        report.append("nsswitch: ok")
        return
    report.append("nsswitch: " + ("WOULD repair" if dry_run else "repaired") + " (hosts file must be read first)")
    if dry_run:
        return
    try:
        tmp = NSS_PATH + ".shieldhero.tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            f.write(fixed)
        os.chmod(tmp, 0o644)
        replace_file(tmp, NSS_PATH)
        log("Repaired %s so the hosts file is used" % NSS_PATH)
    except OSError as e:
        report.append("nsswitch: %s" % e)


# ---- browser policies -------------------------------------------------------------------------

CHROMIUM_POLICY_DIRS = {
    "Chrome": "/etc/opt/chrome/policies/managed",
    "Chromium": "/etc/chromium/policies/managed",
    "Chromium (Ubuntu/snap)": "/etc/chromium-browser/policies/managed",
    "Brave": "/etc/brave/policies/managed",
    "Edge": "/etc/opt/edge/policies/managed",
}
FIREFOX_POLICY_FILES = ["/etc/firefox/policies/policies.json"]
FIREFOX_INSTALL_DIRS = ["/usr/lib/firefox", "/usr/lib64/firefox", "/opt/firefox", "/usr/lib/firefox-esr"]
POLICY_FILE = "shieldhero.json"
FIREFOX_KEYS = ["DisablePrivateBrowsing", "BlockAboutConfig", "DNSOverHTTPS", "WebsiteFilter", "Proxy"]


def chromium_policy(name, blocked, ext_id=None):
    p = {
        "ForceGoogleSafeSearch": True,
        "ForceYouTubeRestrict": 1,
        "IncognitoModeAvailability": 1,
        "BrowserGuestModeEnabled": False,
        "DnsOverHttpsMode": "off",
        "BuiltInDnsClientEnabled": False,
        "URLBlocklist": list(blocked),
        # Policy beats extensions: proxy/VPN extensions cannot route around DNS and the hosts file.
        "ProxySettings": {"ProxyMode": "system"},
        # No unpacked ("developer mode") extensions, which could also act as a proxy.
        "ExtensionDeveloperModeSettings": 1,
    }
    if ext_id:
        # Our extension is installed by policy: it cannot be disabled or removed from the browser.
        p["ExtensionInstallForcelist"] = ["%s;%s" % (ext_id, EXT_UPDATE_URL)]
        p["ExtensionSettings"] = {ext_id: {"installation_mode": "force_installed", "update_url": EXT_UPDATE_URL,
                                           "toolbar_pin": "force_pinned"}}
        # DevTools stay available for web pages, but not for policy-installed extensions (ours).
        p["DeveloperToolsAvailability"] = 1
    if name == "Brave":
        p["TorDisabled"] = True
        p["BraveVPNDisabled"] = True
    if name == "Edge":
        p["ForceBingSafeSearch"] = 2
        p["InPrivateModeAvailability"] = 1
    return p


def firefox_policy(blocked):
    patterns = []
    for d in blocked:
        patterns += ["*://%s/*" % d, "*://*.%s/*" % d]
    return {
        "DisablePrivateBrowsing": True,
        "BlockAboutConfig": True,
        "DNSOverHTTPS": {"Enabled": False, "Locked": True},
        "WebsiteFilter": {"Block": patterns},
        "Proxy": {"Mode": "system", "Locked": True},
    }


def rooted(path):
    return POLICY_ROOT + path if POLICY_ROOT else path


class PolicyGuard:
    def firefox_files(self):
        files = [rooted(f) for f in FIREFOX_POLICY_FILES]
        for d in FIREFOX_INSTALL_DIRS:
            if os.path.isdir(rooted(d)):
                files.append(rooted(os.path.join(d, "distribution", "policies.json")))
        return files

    @staticmethod
    def _strip_conflicts(folder, ours, report):
        """Another JSON file in the managed folder could set the same policies differently."""
        try:
            names = [n for n in os.listdir(folder) if n.endswith(".json") and n != POLICY_FILE]
        except OSError:
            return
        for n in names:
            path = os.path.join(folder, n)
            try:
                with open(path, encoding="utf-8") as f:
                    data = json.load(f)
                if not isinstance(data, dict):
                    continue
                bad = [k for k in ours if k in data and data[k] != ours[k]]
                if not bad:
                    continue
                for k in bad:
                    del data[k]
                tmp = path + ".shieldhero.tmp"
                with open(tmp, "w", encoding="utf-8") as f:
                    json.dump(data, f, indent=2)
                os.chmod(tmp, 0o644)
                replace_file(tmp, path)
                report.append("Policies: removed %s from %s" % (", ".join(bad), path))
                log("Removed overriding policies %s from %s" % (", ".join(bad), path))
            except (OSError, ValueError):
                continue

    def enforce(self, on, blocked, dry_run, report, ext_id=None):
        for name, d in CHROMIUM_POLICY_DIRS.items():
            path = os.path.join(rooted(d), POLICY_FILE)
            try:
                wanted = json.dumps(chromium_policy(name, blocked, ext_id), indent=2, sort_keys=True) + "\n"
                current = None
                if os.path.exists(path):
                    with open(path, encoding="utf-8") as f:
                        current = f.read()
                if on:
                    if current != wanted:
                        report.append("Policies %s: %s" % (name, "WOULD write" if dry_run else "written"))
                        if not dry_run:
                            os.makedirs(os.path.dirname(path), exist_ok=True)
                            write_file(path, wanted)
                            log("Applied %s policies" % name)
                    else:
                        report.append("Policies %s: ok" % name)
                    if not dry_run:
                        self._strip_conflicts(rooted(d), json.loads(wanted), report)
                elif current is not None:
                    report.append("Policies %s: %s" % (name, "WOULD remove" if dry_run else "removed"))
                    if not dry_run:
                        os.remove(path)
                else:
                    report.append("Policies %s: off" % name)
            except OSError as e:
                report.append("Policies %s: %s" % (name, e))
        for path in self.firefox_files():
            try:
                data = {}
                if os.path.exists(path):
                    with open(path, encoding="utf-8") as f:
                        data = json.load(f) or {}
                policies = data.setdefault("policies", {})
                before = json.dumps(data, sort_keys=True)
                if on:
                    policies.update(firefox_policy(blocked))
                else:
                    for k in FIREFOX_KEYS:
                        policies.pop(k, None)
                after = json.dumps(data, sort_keys=True)
                if before == after:
                    report.append("Policies Firefox (%s): ok" % path)
                    continue
                report.append("Policies Firefox (%s): %s" % (path, "WOULD update" if dry_run else "updated"))
                if dry_run:
                    continue
                if not on and not policies and set(data) == {"policies"}:
                    os.remove(path)  # only our keys were in it
                else:
                    os.makedirs(os.path.dirname(path), exist_ok=True)
                    write_file(path, json.dumps(data, indent=2) + "\n")
                log(("Applied" if on else "Removed") + " Firefox policies")
            except (OSError, ValueError) as e:
                report.append("Policies Firefox (%s): %s" % (path, e))


def write_file(path, text):
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        f.write(text)
    os.chmod(tmp, 0o644)
    replace_file(tmp, path)


# ---- other browsers ---------------------------------------------------------------------------

MANAGED_PATTERNS = [
    r"^/opt/google/chrome[^/]*/chrome$",
    r"^/usr/lib(64)?/chromium(-browser)?/chrom(e|ium|ium-browser)$",
    r"^/snap/chromium/[^/]+/usr/lib/chromium-browser/chrome$",
    r"^/opt/brave\.com/brave[^/]*/brave$",
    r"^/opt/brave-bin/brave$",   # Arch (AUR brave-bin); reads the same /etc/brave policies
    r"^/opt/microsoft/msedge[^/]*/msedge$",
    r"^/usr/lib(64)?/firefox(-esr)?/firefox(-esr|-bin)?$",
    r"^/opt/firefox/firefox(-bin)?$",
    r"^/snap/firefox/[^/]+/usr/lib/firefox/firefox$",
]
IGNORE_NAMES = {"thunderbird", "thunderbird-bin", "betterbird", "chrome_crashpad_handler", "chrome-sandbox",
                "crashpad_handler", "plugin-container", "pingsender", "steamwebhelper", "spotify",
                "nacl_helper", "chrome-management-service", "msedge_crashpad_handler", "brave_crashpad_handler"}
KNOWN_OTHER = {"opera", "vivaldi-bin", "vivaldi", "librewolf", "waterfox", "floorp", "zen", "zen-bin",
               "palemoon", "basilisk", "seamonkey", "thorium", "yandex_browser", "midori", "epiphany",
               "falkon", "konqueror", "firefox.real", "mullvadbrowser", "mullvadbrowser.real",
               "min", "qutebrowser", "nyxt", "surf", "badwolf", "luakit", "ungoogled-chromium",
               "cromite", "supermium", "ladybird", "netsurf", "dillo", "otter-browser", "icecat",
               # tunnels and encrypted-DNS proxies that would carry lookups around the DNS lock
               "tor", "obfs4proxy", "lyrebird", "snowflake-client", "webtunnel-client", "torbrowser-launcher",
               "dnscrypt-proxy", "cloudflared", "warp-svc", "stubby", "dnsproxy", "doh-client",
               "https_dns_proxy", "psiphon-tunnel-core", "psiphon", "i2pd", "lantern"}


def classify(exe, root="/"):
    """Returns 'managed', 'unmanaged' or None for an executable path (root = /proc/PID/root)."""
    if not exe:
        return None
    exe = exe.replace(" (deleted)", "")
    name = os.path.basename(exe)
    if name in IGNORE_NAMES:
        return None
    for pat in MANAGED_PATTERNS:
        if re.match(pat, exe):
            return "managed"
    if name in KNOWN_OTHER:
        return "unmanaged"

    def has(rel):
        return os.path.exists(os.path.join(root, os.path.dirname(exe).lstrip("/"), rel))

    try:
        if has("libxul.so"):
            return "unmanaged"   # Gecko engine (Firefox forks, Tor Browser)
        if has("chrome_100_percent.pak") and has("icudtl.dat") and not has("libcef.so") \
                and not has("resources/app.asar") and not has("resources/app"):
            return "unmanaged"   # Chromium engine that is not CEF/Electron
    except OSError:
        pass
    return None


def is_gecko(exe):
    return "firefox" in os.path.basename(exe or "")


def proc_stat(pid):
    """(parent pid, start time in clock ticks since boot) of a process, or None."""
    try:
        with open("/proc/%s/stat" % pid, encoding="utf-8", errors="replace") as f:
            fields = f.read().rsplit(")", 1)[1].split()
        return int(fields[1]), int(fields[19])
    except (OSError, IndexError, ValueError):
        return None


def proc_exe(pid):
    try:
        return os.readlink("/proc/%s/exe" % pid).replace(" (deleted)", "")
    except OSError:
        return None


def is_helper_process(pid):
    """Chromium helpers (zygote, renderer, GPU, utility...) run with --type=; the main process does not.
    The sandboxed zygote's parent is not the browser, so it must never be judged as a browser itself."""
    try:
        with open("/proc/%s/cmdline" % pid, "rb") as f:
            return any(a.startswith(b"--type=") for a in f.read().split(b"\0"))
    except OSError:
        return True


def instance_root(pid):
    """The main process of a browser: the highest ancestor that runs the same program. The walk goes
    through other programs too (Chromium's setuid chrome-sandbox sits between the browser and its
    sandboxed zygote), so a helper is never mistaken for a browser of its own."""
    pid, exe = int(pid), proc_exe(pid)
    if exe is None:
        return None
    root, cur = pid, pid
    for _ in range(64):
        st = proc_stat(cur)
        if st is None or st[0] <= 1:
            break
        cur = st[0]
        if proc_exe(cur) == exe:
            root = cur
    return root


def seconds_since_boot(ticks):
    try:
        with open("/proc/uptime") as f:
            up = float(f.read().split()[0])
        return up - ticks / os.sysconf("SC_CLK_TCK")
    except (OSError, ValueError):
        return 0.0


def peer_pid(client_port, server_port=PORT):
    """The process that owns the local TCP connection 127.0.0.1:client_port -> 127.0.0.1:server_port."""
    want_local, want_remote = "0100007F:%04X" % client_port, "0100007F:%04X" % server_port
    inode = None
    try:
        with open("/proc/net/tcp", encoding="utf-8") as f:
            for line in f.readlines()[1:]:
                parts = line.split()
                if len(parts) > 9 and parts[1] == want_local and parts[2] == want_remote:
                    inode = parts[9]
                    break
    except OSError:
        return None
    if not inode or inode == "0":
        return None
    target = "socket:[%s]" % inode
    for pid in os.listdir("/proc"):
        if not pid.isdigit():
            continue
        try:
            for fd in os.listdir("/proc/%s/fd" % pid):
                try:
                    if os.readlink("/proc/%s/fd/%s" % (pid, fd)) == target:
                        return int(pid)
                except OSError:
                    continue
        except OSError:
            continue
    return None


class BrowserGuard:
    POLL_SECONDS = 2
    GRACE_SECONDS = 90    # time a browser gets to load our extension and check in
    STALE_SECONDS = 150   # the extension checks in every 30 s; silence this long means it is gone

    def __init__(self):
        self.active = False
        self.require_extension = False   # Chromium browsers must run our extension (set when it is packed)
        self.seen = {}
        self.cache = {}
        self.roots = {}      # main pid of each running policy browser -> (exe, start ticks)
        self.hellos = {}     # main pid -> (start ticks, last check-in time.monotonic())
        self.since = time.monotonic()   # grace also counts from when the rule was switched on
        self._lock = threading.Lock()
        self._stop = threading.Event()

    def note_hello(self, pid):
        """Called when our extension checks in from a connection owned by `pid`. Returns the browser exe."""
        root = instance_root(pid)
        st = proc_stat(root) if root else None
        if st is None:
            return None
        with self._lock:
            self.hellos[root] = (st[1], time.monotonic())
        return proc_exe(root)

    def set_require(self, on):
        if on and not self.require_extension:
            self.since = time.monotonic()
        self.require_extension = on

    def check_extension(self, dry_run, report):
        """Closes policy browsers (Chrome, Brave, Edge, Chromium) whose ShieldHero extension is not running."""
        now = time.monotonic()
        with self._lock:
            for root, (exe, start) in list(self.roots.items()):
                st = proc_stat(root)
                if st is None or st[1] != start:
                    self.roots.pop(root, None)
                    self.hellos.pop(root, None)
                    continue
                hello = self.hellos.get(root)
                if hello and hello[0] != start:
                    hello = None   # left over from an earlier process with the same pid
                if hello:
                    if now - hello[1] < self.STALE_SECONDS:   # checked in recently
                        continue
                elif min(seconds_since_boot(start), now - self.since) < self.GRACE_SECONDS:
                    continue   # still starting up and loading the extension
                if is_helper_process(root) or instance_root(root) != root:
                    self.roots.pop(root, None)   # a helper process after all, not a browser of its own
                    continue
                if report is not None:
                    report.append("Browser without the ShieldHero extension: %s %s" % (exe, "WOULD close" if dry_run else "closing"))
                if dry_run:
                    continue
                try:
                    os.kill(root, getattr(signal, "SIGKILL", 9))
                    log("Closed %s (pid %d): the ShieldHero extension was not running in it" % (exe, root))
                except OSError:
                    pass
                self.roots.pop(root, None)
                self.hellos.pop(root, None)

    def start(self):
        threading.Thread(target=self._loop, name="browsers", daemon=True).start()

    def stop(self):
        self._stop.set()

    def _loop(self):
        while not self._stop.wait(self.POLL_SECONDS):
            if self.active:
                try:
                    self.sweep(False, None, only_new=True)
                except Exception as e:  # never let the watcher die
                    log("Browser watcher error: %s" % e)

    def sweep(self, dry_run, report, only_new=False):
        pids = [p for p in os.listdir("/proc") if p.isdigit()]
        alive = set(pids)
        for pid in pids:
            if only_new and pid in self.seen:
                continue
            try:
                exe = os.readlink("/proc/%s/exe" % pid)
            except OSError:
                self.seen[pid] = None
                continue
            self.seen[pid] = exe
            key = (exe, self._is_container(pid))
            kind = self.cache.get(key)
            if kind is None and key not in self.cache:
                root = "/proc/%s/root" % pid if key[1] else "/"
                kind = classify(exe, root)
                if key[1] and kind == "managed":
                    kind = "unmanaged"   # Flatpak/sandboxed browsers ignore the host's policies
                self.cache[key] = kind
            if kind is None:
                continue
            if kind == "managed" and not is_gecko(exe) and not is_helper_process(pid):
                root = instance_root(pid)
                st = proc_stat(root) if root else None
                if st is not None:
                    with self._lock:
                        if root not in self.roots:
                            self.roots[root] = (proc_exe(root), st[1])
            if report is not None:
                report.append("Browser %s: %s" % ("protected" if kind == "managed" else ("WOULD close" if dry_run else "closing"), exe))
            if kind == "unmanaged" and not dry_run and self.active:
                try:
                    os.kill(int(pid), signal.SIGKILL)
                    log("Closed blocked program: %s" % exe)
                except OSError:
                    pass
        for pid in list(self.seen):
            if pid not in alive:
                del self.seen[pid]
        if self.require_extension and (self.active or dry_run):
            self.check_extension(dry_run, report)

    @staticmethod
    def _is_container(pid):
        try:
            with open("/proc/%s/cgroup" % pid, encoding="utf-8") as f:
                cg = f.read()
            return "app-flatpak" in cg or "/flatpak" in cg
        except OSError:
            return False


# ---- browser extension ------------------------------------------------------------------------

class ExtGuard:
    """Packs the ShieldHero extension (signed with a key made on this computer) and serves it to browsers."""

    def __init__(self):
        self.src = os.path.join(INSTALL_DIR, "extension")
        self.id = None
        self.version = None
        self.error = None
        self.tried = 0.0
        self.keywords = load_domains(os.path.join(INSTALL_DIR, "data", "adult-keywords.txt"))

    def folder(self):
        return os.path.join(DATA_DIR, "ext")

    def crx_path(self):
        return os.path.join(self.folder(), "shieldhero.crx")

    def prepare(self):
        """Repacks the extension when its source changed. Returns True when an extension is ready."""
        self.tried = time.monotonic()
        if not os.path.isdir(self.src):
            self.error = "extension source missing"
            return False
        state_path = os.path.join(self.folder(), "state.json")
        try:
            want = crx.source_hash(self.src)
            try:
                with open(state_path, encoding="utf-8") as f:
                    state = json.load(f)
            except (OSError, ValueError):
                state = {}
            if state.get("hash") == want and state.get("id") and os.path.exists(self.crx_path()):
                self.id, self.version = state["id"], state["version"]
                return True
            os.makedirs(self.folder(), exist_ok=True)
            os.chmod(self.folder(), 0o700)
            key = os.path.join(self.folder(), "key.pem")
            crx.ensure_key(key)
            self.id, self.version = crx.pack(self.src, key, self.crx_path())
            with open(state_path, "w", encoding="utf-8") as f:
                json.dump({"hash": want, "id": self.id, "version": self.version}, f)
            log("Browser extension %s packed (id %s)" % (self.version, self.id))
            self.error = None
            return True
        except Exception as e:   # no openssl, disk full...: keep the other protections running
            if self.error != str(e):
                log("Could not pack the browser extension: %s" % e)
            self.error = str(e)
            return bool(self.id)

    def update_xml(self):
        return crx.update_manifest(self.id, self.version, "http://127.0.0.1:%d/ext/shieldhero.crx" % PORT)


# ---- unauthorized browser installs --------------------------------------------------------------

HOOK_CMD = "/usr/bin/python3 /opt/shieldhero/shieldhero/shieldhero.py"
HOOK_FILES = ["/etc/apt/apt.conf.d/05shieldhero", "/etc/pacman.d/hooks/00-shieldhero.hook"]
PKG_DB_PATHS = ["/var/lib/dpkg/status", "/var/lib/rpm", "/usr/lib/sysimage/rpm", "/var/lib/pacman/local",
                "/var/lib/flatpak/app", "/var/lib/snapd/snaps"]


def enforce_install_hooks(on, dry_run, report):
    """apt and pacman refuse to install unauthorized browsers while protection is on."""
    real = not POLICY_ROOT
    if real and not dry_run:
        for f in HOOK_FILES:
            set_immutable(f, False)
    installguard.install_hooks(on, dry_run, report, HOOK_CMD, root=POLICY_ROOT)
    if real and on and not dry_run:
        for f in HOOK_FILES:
            set_immutable(f, True)


class InstallWatch:
    """Removes unauthorized browsers that were installed anyway (dpkg -i, dnf, Flatpak, Snap...)."""
    POLL_SECONDS = 10
    FULL_SWEEP_SECONDS = 600

    def __init__(self):
        self.active = False
        self.last_sig = None
        self.last_sweep = 0.0
        self._stop = threading.Event()

    def start(self):
        threading.Thread(target=self._loop, name="installs", daemon=True).start()

    def stop(self):
        self._stop.set()

    @staticmethod
    def signature():
        sig = []
        homes = []
        try:
            homes = [os.path.join("/home", h, ".local/share/flatpak/app") for h in os.listdir("/home")]
        except OSError:
            pass
        for p in PKG_DB_PATHS + homes:
            try:
                sig.append((p, os.stat(p).st_mtime_ns))
            except OSError:
                pass
        return sig

    def _loop(self):
        while not self._stop.wait(self.POLL_SECONDS):
            if not self.active:
                continue
            try:
                sig = self.signature()
                if sig != self.last_sig or time.monotonic() - self.last_sweep > self.FULL_SWEEP_SECONDS:
                    self.last_sig, self.last_sweep = sig, time.monotonic()
                    self.sweep(False, [])
            except Exception as e:
                log("Install watcher error: %s" % e)

    def sweep(self, dry_run, report):
        items = installguard.find_installed(run)
        if items:
            installguard.remove_installed(items, run, dry_run, report, log)
        elif report is not None:
            report.append("Unauthorized browsers installed: none")


# ---- lockdown ---------------------------------------------------------------------------------

LOCK_FILE = "10-shieldhero-lock.conf"
UNITS = [SERVICE, "shieldhero-watchdog.timer", "shieldhero-watchdog.service"]
REFUSE_STOP = [SERVICE, "shieldhero-watchdog.timer"]
UNIT_DIR = "/etc/systemd/system"
OLD_UNLOCK_DROPIN = "/run/systemd/system/%s.d/shieldhero-unlocked.conf" % SERVICE
# Settings in a drop-in that could switch off or neuter our units.
RISKY_KEYS = re.compile(r"^\s*(RefuseManual\w+|Exec\w+|Restart\w*|StartLimit\w*|Condition\w+|Assert\w+|Type|"
                        r"Watchdog\w*|Environment\w*|User|Group|DynamicUser|Root\w+|Unit|On\w+Sec|OnCalendar|"
                        r"Kill\w+|SuccessExitStatus|Bind\w*|\w*Paths|TemporaryFileSystem|Private\w+|Protect\w+|"
                        r"Capability\w+|SystemCall\w+|NetworkNamespacePath|IPAddress\w+|Restrict\w+)\s*=",
                        re.M | re.I)


def lockdown(locked):
    """While on: our files and unit folders are immutable and systemd refuses a manual stop."""
    for u in UNITS:
        d = os.path.join(UNIT_DIR, u + ".d")
        f = os.path.join(d, LOCK_FILE)
        set_immutable(d, False)
        set_immutable(f, False)
        if locked:
            os.makedirs(d, exist_ok=True)
            if u in REFUSE_STOP:
                with open(f, "w") as fh:
                    fh.write("# Added by ShieldHero while protection is on.\n[Unit]\nRefuseManualStop=yes\n")
        elif os.path.exists(f):
            os.remove(f)
    if os.path.exists(OLD_UNLOCK_DROPIN):
        os.remove(OLD_UNLOCK_DROPIN)
    run(["systemctl", "daemon-reload"])
    targets = [INSTALL_DIR] + [os.path.join(UNIT_DIR, u) for u in UNITS]
    if shutil.which("chattr"):
        flag = "+i" if locked else "-i"
        for t in targets:
            if os.path.isdir(t):
                run(["chattr", "-R", flag, t])
            elif os.path.exists(t):
                run(["chattr", flag, t])
    if locked:
        for u in UNITS:   # an immutable folder means no new drop-ins can be added in /etc
            d = os.path.join(UNIT_DIR, u + ".d")
            set_immutable(os.path.join(d, LOCK_FILE), True)
            set_immutable(d, True)


def remove_forced(path):
    set_immutable(path, False)
    try:
        os.remove(path)
        return True
    except OSError:
        return False


def unit_info():
    code, out = run(["systemctl", "show"] + UNITS + ["-p", "Id", "-p", "FragmentPath", "-p", "DropInPaths",
                                                     "-p", "UnitFileState", "-p", "LoadState", "-p", "ActiveState"])
    units, cur = {}, {}
    for line in out.splitlines() + [""]:
        if not line.strip():
            if cur.get("Id"):
                units[cur["Id"]] = cur
            cur = {}
            continue
        k, _, v = line.partition("=")
        cur[k] = v
    return units


def repair_units(report):
    """Undo overrides of our systemd units (drop-ins, runtime masks, disabled units)."""
    if not shutil.which("systemctl"):
        return
    ours = {os.path.join(UNIT_DIR, u + ".d", LOCK_FILE) for u in REFUSE_STOP}
    fixed = []
    if not all(os.path.exists(f) for f in ours):
        lockdown(True)
        fixed.append("restored the stop lock")
    for u, info in unit_info().items():
        expected = os.path.join(UNIT_DIR, u)
        if info.get("UnitFileState") in ("masked", "masked-runtime") or info.get("LoadState") == "masked":
            run(["systemctl", "unmask", u])
            run(["systemctl", "unmask", "--runtime", u])
            fixed.append("unmasked " + u)
        frag = info.get("FragmentPath", "")
        if frag and frag != expected and os.path.exists(expected) and \
                (frag.startswith("/run/") or frag.startswith("/etc/")) and remove_forced(frag):
            fixed.append("removed unit override " + frag)
        for dp in info.get("DropInPaths", "").split():
            if dp in ours:
                continue
            folder = os.path.basename(os.path.dirname(dp))
            specific = folder.startswith("shieldhero")
            try:
                with open(dp, encoding="utf-8", errors="replace") as f:
                    risky = bool(RISKY_KEYS.search(f.read()))
            except OSError:
                risky = False
            if (specific or risky) and remove_forced(dp):
                fixed.append("removed drop-in " + dp)
    if fixed:
        run(["systemctl", "daemon-reload"])
    info = unit_info()
    for u in (SERVICE, "shieldhero-watchdog.timer"):
        if info.get(u, {}).get("UnitFileState") not in ("enabled", None):
            run(["systemctl", "enable", u])
            fixed.append("re-enabled " + u)
    if info.get("shieldhero-watchdog.timer", {}).get("ActiveState") not in ("active", None):
        run(["systemctl", "start", "shieldhero-watchdog.timer"])
        fixed.append("restarted the watchdog timer")
    for f in fixed:
        log("Tamper repair: " + f)
    report.append("Units: " + (", ".join(fixed) if fixed else "ok"))


def sd_notify(msg):
    addr = os.environ.get("NOTIFY_SOCKET")
    if not addr:
        return
    if addr.startswith("@"):
        addr = "\0" + addr[1:]
    try:
        s = socket.socket(socket.AF_UNIX, socket.SOCK_DGRAM)
        s.connect(addr)
        s.sendall(msg.encode())
        s.close()
    except OSError:
        pass


# ---- engine -----------------------------------------------------------------------------------

def load_domains(path):
    try:
        with open(path, encoding="utf-8") as f:
            return [l.strip().lower() for l in f if l.strip() and not l.startswith("#")]
    except OSError:
        return []


class Shield:
    def __init__(self, simulate=False):
        self.simulate = simulate
        self.built_in = load_domains(os.path.join(INSTALL_DIR, "data", "adult-domains.txt"))
        self.dns = DnsGuard()
        self.hosts = HostsGuard(self.built_in)
        self.policies = PolicyGuard()
        self.browsers = BrowserGuard()
        self.ext = ExtGuard()
        self.installs = InstallWatch()
        self.lists = listsync.ListSync(DATA_DIR if not simulate else None,
                                       load_domains(os.path.join(INSTALL_DIR, "data", "whitelist-builtin.txt")),
                                       self.built_in, log=log)
        self.lists.changed = lambda: self.wake.set()
        self.filters = []          # local DNS filters (IPv4, IPv6)
        self.filter_list = None    # the blocklist they were last given
        self.settings = load_settings()
        self.challenge = None
        self.last_active = None
        self.lock = threading.RLock()
        self.wake = threading.Event()
        self.stopped = threading.Event()

    def start(self):
        log("ShieldHero Linux %s started (%d built-in sites)" % (VERSION, len(self.built_in)))
        if not self.simulate:
            self.browsers.start()
            self.installs.start()
            self._start_filters()
        threading.Thread(target=self._loop, name="enforce", daemon=True).start()
        if not self.simulate:
            # Making the signing key takes a few seconds: do it after the first enforcement, not before.
            def pack():
                if self.ext.prepare():
                    self.wake.set()
            threading.Thread(target=pack, name="extension", daemon=True).start()
        if not self.simulate:
            threading.Thread(target=self._integrity, name="integrity", daemon=True).start()

    def stop(self):
        self.stopped.set()
        self.wake.set()
        self.browsers.stop()
        self.installs.stop()
        for f in self.filters:
            try:
                f.stop()
            except Exception:
                pass

    def all_blocked(self):
        """Your own sites plus the shared GitHub blocklist."""
        own = list(self.settings.custom)
        return own + [d for d in self.lists.blocked() if d not in own]

    def _start_filters(self):
        """Starts the local DNS filter on 127.0.0.1 and ::1 (whichever can be bound)."""
        for f in self.filters:
            try:
                f.stop()
            except Exception:
                pass
        self.filters, self.filter_list = [], None
        for host in ("127.0.0.1", "::1"):
            ups = FAMILY_V4 if host == "127.0.0.1" else FAMILY_V6 + FAMILY_V4
            try:
                f = dnsfilter.DnsFilter(listen_host=host, port=DNS_FILTER_PORT, upstreams=tuple(ups), mark=DNS_MARK, log=log)
                f.start()
                self.filters.append(f)
            except Exception as e:
                log("Local DNS filter on %s unavailable: %s" % (host, e))

    def _update_filters(self, active, report):
        """Keeps the filters' blocklist current, restarts them if stuck, and tells nftables what to use."""
        wanted = tuple(sorted(set(self.built_in) | set(self.all_blocked()) | set(DOH_HOSTS)))
        if self.filter_list != wanted:
            for f in self.filters:
                f.set_blocklist(wanted)
            self.filter_list = wanted
        ok = {f.listen_host for f in self.filters if f.healthy()}
        if active and len(ok) < len(self.filters):
            log("Local DNS filter stopped answering; restarting it")
            self._start_filters()
            for f in self.filters:
                f.set_blocklist(wanted)
            self.filter_list = wanted
            ok = {f.listen_host for f in self.filters if f.healthy()}
        # If a filter is down, nftables sends that DNS straight to the family resolver instead.
        self.dns.filter_v4 = "127.0.0.1" in ok
        self.dns.filter_v6 = "::1" in ok
        report.append("DNS filter: " + (", ".join(sorted(ok)) if ok else "not running (DNS goes straight to %s)" % FAMILY_V4[0]))

    def _loop(self):
        while not self.stopped.is_set():
            try:
                self.tick(False, [])
            except Exception as e:   # keep enforcing whatever happens
                log("Enforce error: %s" % e)
            sd_notify("WATCHDOG=1")   # a frozen daemon (kill -STOP) is restarted by systemd
            self.wake.wait(TICK_SECONDS)
            self.wake.clear()

    def _integrity(self):
        """While on, the settings file can only change through the control page."""
        while not self.stopped.wait(2):
            with self.lock:
                s = self.settings
                if not s.enabled:
                    continue
                try:
                    with open(settings_path(), encoding="utf-8") as f:
                        on_disk = json.load(f)
                except (OSError, ValueError):
                    on_disk = None
                if on_disk != s.to_dict():
                    log("Settings file was changed outside ShieldHero; restored it")
                    try:
                        save_settings(s)
                    except OSError as e:
                        log("Could not restore settings: %s" % e)

    def tick(self, dry_run, report):
        dry_run = dry_run or self.simulate
        with self.lock:
            now = now_ms()
            s = self.settings
            active = s.active(now)
            changed = active != self.last_active
            if changed and not dry_run:
                if active:
                    log("Protection is ON")
                elif s.enabled:
                    log("Protection paused until " + datetime.fromtimestamp(s.pausedUntil / 1000).strftime("%H:%M"))
                else:
                    log("Protection is OFF")
            # The DNS lock and hosts file come first: they are what matters in the first seconds after start.
            if not self.simulate:
                self._update_filters(active, report)
            self.dns.enforce(active and s.lockDns, dry_run, report)
            self.hosts.enforce(active, s, dry_run, report, self.lists.blocked())
            if active:
                enforce_nss(dry_run, report)
            if active and not dry_run:
                self.lists.maybe_check(now)   # every 3 h in the background (15 min after a failure)
            self.policies.enforce(active, self.all_blocked(), dry_run, report, self.ext.id)
            report.append("Extension: " + ("force-installed (id %s)" % self.ext.id if self.ext.id else
                                           "not available (%s)" % (self.ext.error or "not packed")))
            if changed and not dry_run:
                lockdown(s.enabled)
            # Slower steps (DNS lookups, openssl) after the protections are in place.
            if active and HostsGuard.refresh_safe_ips(s, now) and not dry_run:
                save_settings(s)
                self.hosts.enforce(active, s, dry_run, [], self.lists.blocked())
            if not dry_run and not self.ext.id and self.ext.error and time.monotonic() - self.ext.tried > 300:
                self.ext.prepare()   # failed before (e.g. no openssl yet): retry every 5 minutes
            guard_browsers = active and s.blockOtherBrowsers
            enforce_install_hooks(guard_browsers, dry_run, report)
            if s.enabled and not dry_run:
                repair_units(report)
            self.browsers.active = guard_browsers and not dry_run
            # Only demand the extension once it can actually be installed, or every browser would close.
            self.browsers.set_require(guard_browsers and bool(self.ext.id))
            self.installs.active = guard_browsers and not dry_run
            if dry_run:
                self.browsers.sweep(True, report)
                if guard_browsers:
                    self.installs.sweep(True, report)
            elif changed and self.browsers.active:
                self.browsers.sweep(False, None)
            if not dry_run:
                self.last_active = active

    # API
    def status(self):
        s = self.settings
        n = now_ms()
        dns_ok = self.dns.status() if (s.active(n) and s.lockDns and shutil.which("nft")) else False
        return {
            "enabled": s.enabled, "pausedUntil": s.pausedUntil, "now": n, "active": s.active(n),
            "lockDns": s.lockDns, "blockOtherBrowsers": s.blockOtherBrowsers, "custom": s.custom,
            "builtInCount": len(self.built_in), "challengeLines": s.challengeLines,
            "adapters": [{"name": "All DNS traffic", "dns": "redirected to %s" % self.dns.target() if dns_ok else "not redirected", "locked": dns_ok}],
            "extension": {"id": self.ext.id, "version": self.ext.version, "error": self.ext.error,
                          "browsersCheckedIn": len(self.browsers.hellos)},
            "dnsFilter": [dict(f.stats, host=f.listen_host) for f in self.filters],
            "lists": self.lists.status(),
            "events": recent_events(40), "platform": "linux",
        }

    def ext_config(self):
        """What the browser extension needs. Nothing secret: the built-in keywords and your own sites."""
        s = self.settings
        active = s.active(now_ms())
        return {"active": active, "custom": self.all_blocked() if active else [],
                "keywords": self.ext.keywords if active else [], "scanPages": active,
                # Shared whitelist ("name only"): these pages are exempt from word rules, not from site lists.
                "allowPaths": self.lists.allow_paths() if active else []}

    def new_challenge(self):
        with self.lock:
            self.challenge = Challenge(self.settings.challengeLines, now_ms())
            return {"id": self.challenge.id, "text": self.challenge.text}

    def _passed(self, cid, answer):
        with self.lock:
            c = self.challenge
            if c is None or not c.accepts(cid, answer, now_ms()):
                return False
            self.challenge = None
            return True

    def apply(self, action, body):
        body = body or {}
        val = body.get("value")
        weakening = action in ("pause", "off", "remove") or (action == "setting" and val is False) or \
            (action == "lines" and int(val or 5) < self.settings.challengeLines)
        if weakening and not self._passed(body.get("id"), body.get("answer")):
            return "The typed text does not match. Try again."
        with self.lock:
            s = Settings(**self.settings.to_dict())
            if action == "add":
                d = clean_domain(body.get("domain"))
                if d is None:
                    return "That does not look like a website address."
                if d not in s.custom:
                    s.custom.append(d)
                log("Added to blocklist: " + d)
            elif action == "remove":
                d = clean_domain(body.get("domain"))
                if d in s.custom:
                    s.custom.remove(d)
                log("Removed from blocklist: %s" % d)
            elif action == "pause":
                minutes = max(5, min(120, int(body.get("minutes") or 15)))
                s.pausedUntil = now_ms() + minutes * 60000
                log("Paused for %d minutes (challenge passed)" % minutes)
            elif action == "resume":
                s.pausedUntil, s.enabled = 0, True
            elif action == "off":
                s.enabled = False
                log("Turned off with the challenge; ShieldHero can now be uninstalled")
            elif action == "on":
                s.enabled, s.pausedUntil = True, 0
                log("Turned on from the control page")
            elif action == "setting":
                key = body.get("key")
                if key not in ("lockDns", "blockOtherBrowsers"):
                    return "Unknown setting"
                setattr(s, key, bool(val))
                log("Setting %s = %s" % (key, bool(val)))
            elif action == "lines":
                s.challengeLines = max(5, min(10, int(val or 5)))
            elif action == "listcheck":
                if not self.lists.maybe_check(now_ms(), force=True):
                    return "Checked less than a minute ago. Try again in a moment."
                return None
            else:
                return "Unknown action"
            save_settings(s)
            self.settings = s
        self.wake.set()
        return None


# ---- control page -----------------------------------------------------------------------------

def ensure_token():
    path = os.path.join(DATA_DIR, "ui-token")
    try:
        with open(path) as f:
            t = f.read().strip()
            if len(t) >= 32:
                return t
    except OSError:
        pass
    os.makedirs(DATA_DIR, exist_ok=True)
    t = secrets.token_hex(24)
    with open(path, "w") as f:
        f.write(t)
    os.chmod(path, 0o644)   # readable by local users (like the Windows version); websites cannot read it
    return t


def make_handler(shield, token):
    class Handler(http.server.BaseHTTPRequestHandler):
        server_version = "ShieldHero"

        def log_message(self, *args):
            pass

        def _send(self, code, ctype, body):
            data = body.encode("utf-8") if isinstance(body, str) else body
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Frame-Options", "DENY")
            self.end_headers()
            self.wfile.write(data)

        def _authorized(self):
            from urllib.parse import urlparse, parse_qs
            host = self.headers.get("Host", "")
            t = self.headers.get("X-Token") or (parse_qs(urlparse(self.path).query).get("t") or [None])[0]
            return host == "127.0.0.1:%d" % PORT and t is not None and secrets.compare_digest(t, token)

        def _local_host(self):
            return self.headers.get("Host", "") == "127.0.0.1:%d" % PORT

        def do_GET(self):
            path = self.path.split("?")[0]
            # The browsers fetch the force-installed extension from here (no token: browsers cannot send one).
            if path in ("/ext/update.xml", "/ext/shieldhero.crx") and self._local_host():
                if not shield.ext.id:
                    return self._send(404, "text/plain", "Not ready")
                if path == "/ext/update.xml":
                    return self._send(200, "text/xml", shield.ext.update_xml())
                try:
                    with open(shield.ext.crx_path(), "rb") as f:
                        return self._send(200, "application/x-chrome-extension", f.read())
                except OSError:
                    return self._send(404, "text/plain", "Not ready")
            if not self._authorized():
                return self._send(403, "text/plain", "Forbidden")
            if path in ("/", "/index.html"):
                with open(os.path.join(INSTALL_DIR, "ui", "index.html"), encoding="utf-8") as f:
                    return self._send(200, "text/html; charset=utf-8", f.read())
            if path == "/api/status":
                return self._send(200, "application/json", json.dumps(shield.status()))
            self._send(404, "text/plain", "Not found")

        def do_POST(self):
            path = self.path.split("?")[0]
            if path == "/ext/hello":
                # Only our extension can send this Origin (web pages cannot fake it). Which browser it runs
                # in is read from the connection itself, so another program cannot check in for a browser.
                origin = self.headers.get("Origin", "")
                if not self._local_host() or not shield.ext.id or origin != "chrome-extension://" + shield.ext.id:
                    return self._send(403, "text/plain", "Forbidden")
                self.rfile.read(min(int(self.headers.get("Content-Length") or 0), 4096))
                pid = peer_pid(self.client_address[1])
                if pid is not None:
                    shield.browsers.note_hello(pid)
                return self._send(200, "application/json", json.dumps(shield.ext_config()))
            if not self._authorized():
                return self._send(403, "text/plain", "Forbidden")
            length = min(int(self.headers.get("Content-Length") or 0), 64 * 1024)
            raw = self.rfile.read(length) if length else b""
            try:
                body = json.loads(raw.decode("utf-8")) if raw else {}
            except ValueError:
                return self._send(400, "application/json", json.dumps({"ok": False, "error": "Bad JSON"}))
            if path == "/api/challenge":
                return self._send(200, "application/json", json.dumps(shield.new_challenge()))
            if path.startswith("/api/do/"):
                err = shield.apply(path[len("/api/do/"):], body)
                return self._send(200 if err is None else 400, "application/json", json.dumps({"ok": err is None, "error": err}))
            self._send(404, "text/plain", "Not found")

    return Handler


def serve(shield):
    token = ensure_token()
    httpd = http.server.ThreadingHTTPServer(("127.0.0.1", PORT), make_handler(shield, token))
    httpd.daemon_threads = True
    threading.Thread(target=httpd.serve_forever, name="control", daemon=True).start()
    return httpd, token


# ---- commands ---------------------------------------------------------------------------------

def cmd_daemon(simulate=False, seconds=None):
    if not simulate:
        s = load_settings()
        if not s.enabled and last_state_event() != "off":
            log("Settings say off, but protection was never turned off with the challenge; turning it back on")
            s.enabled, s.pausedUntil = True, 0
            save_settings(s)
    shield = Shield(simulate=simulate)
    shield.start()
    try:
        httpd, token = serve(shield)
        if simulate:
            print("DEMO http://127.0.0.1:%d/?t=%s" % (PORT, token), flush=True)
    except OSError as e:
        log("Control page unavailable: %s" % e)
    sd_notify("READY=1")
    done = threading.Event()

    def on_term(*_):
        # Stopped while protection is on (e.g. after a drop-in override): come back in a few seconds.
        # The restart runs as a separate transient unit, so stopping this service cannot cancel it.
        if not simulate and shutil.which("systemd-run"):
            try:
                if load_settings().enabled:
                    run(["systemd-run", "--quiet", "--collect", "--on-active=3",
                         "--timer-property=AccuracySec=500ms", "--unit=shieldhero-revive-%d" % int(time.time()),
                         "/usr/bin/python3", os.path.join(INSTALL_DIR, "shieldhero", "shieldhero.py"), "guard"])
                    log("Stopped while protection is on; scheduled a restart")
            except Exception:
                pass
        done.set()

    signal.signal(signal.SIGTERM, on_term)
    signal.signal(signal.SIGINT, lambda *a: done.set())
    done.wait(seconds)
    log("ShieldHero Linux stopping")
    shield.stop()


def cmd_guard():
    """Run by the watchdog timer: undo unit overrides and make sure the service runs."""
    report = []
    if load_settings().enabled:
        repair_units(report)
    run(["systemctl", "reset-failed", SERVICE])
    if run(["systemctl", "is-active", "--quiet", SERVICE])[0] != 0:
        run(["systemctl", "start", "--no-block", SERVICE])
        log("Watchdog started the service again")
    return 0


def cmd_open():
    try:
        with open(os.path.join(DATA_DIR, "ui-token")) as f:
            token = f.read().strip()
    except OSError:
        print("ShieldHero is not running yet.")
        return 1
    url = "http://127.0.0.1:%d/?t=%s" % (PORT, token)
    for opener in ("xdg-open", "gio", "sensible-browser"):
        if shutil.which(opener):
            subprocess.Popen([opener, "open", url] if opener == "gio" else [opener, url],
                             stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            return 0
    print(url)
    return 0


def main(argv):
    global LOG_TO_CONSOLE, DATA_DIR, HOSTS_PATH, POLICY_ROOT, NSS_PATH
    cmd = argv[1] if len(argv) > 1 else "help"
    if cmd in ("daemon", "guard"):
        # The real service never follows the test overrides (a drop-in could otherwise point it elsewhere).
        DATA_DIR, HOSTS_PATH, POLICY_ROOT, NSS_PATH = DEFAULT_DATA_DIR, "/etc/hosts", "", "/etc/nsswitch.conf"
        if cmd == "guard":
            return cmd_guard()
        cmd_daemon()
        return 0
    if cmd in ("apt-hook", "pacman-hook"):
        # Run by apt / pacman before installing packages: refuses unauthorized browsers while protection is on.
        DATA_DIR = DEFAULT_DATA_DIR
        try:
            s = load_settings()
            active = s.active(now_ms()) and s.blockOtherBrowsers
        except Exception:
            active = True
        hook = installguard.apt_hook if cmd == "apt-hook" else installguard.pacman_hook
        return hook(sys.stdin.read(), active)
    if cmd == "demo":   # control page with simulated guards (for testing)
        LOG_TO_CONSOLE = True
        cmd_daemon(simulate=True, seconds=float(argv[2]) if len(argv) > 2 else None)
        return 0
    if cmd == "open":
        return cmd_open()
    if cmd == "dry-run":
        report = []
        Shield().tick(True, report)
        print("\n".join(report))
        return 0
    if cmd == "status":
        s = load_settings()
        print("Protection:", "on" if s.active(now_ms()) else ("paused" if s.enabled else "off"))
        print("DNS lock:", "loaded" if DnsGuard().status() else "not loaded (run as root to check)")
        return 0
    if cmd == "cleanup":
        if load_settings().enabled:
            print("Protection is still on. Turn it off in the ShieldHero app first (needs the typed challenge).")
            return 2
        report = []
        DnsGuard().enforce(False, False, report)
        PolicyGuard().enforce(False, [], False, report)
        HostsGuard([]).enforce(False, load_settings(), False, report)
        enforce_install_hooks(False, False, report)
        print("\n".join(report))
        return 0
    print(__doc__)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))

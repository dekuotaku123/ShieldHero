#!/usr/bin/env python3
"""ShieldHero Linux: whole-system porn blocker (the Linux companion of ShieldHero for Android/Windows).

Runs as a root systemd service and keeps these protections on:
  * nftables: every DNS query on the machine (and from containers/VMs it routes) is redirected to
    Cloudflare's family resolver; DNS-over-TLS/QUIC and well-known public resolvers are blocked.
  * /etc/hosts: built-in adult list + your own sites point nowhere; search engines and YouTube point
    at their SafeSearch / Restricted Mode addresses; DNS-over-HTTPS endpoints are blocked.
  * Browser policies for Chrome, Chromium, Brave, Edge and Firefox (SafeSearch, no incognito/private
    windows, browser secure-DNS off, your sites in their block lists).
  * Other browsers (Opera, Vivaldi, Tor Browser, Flatpak browsers, forks...) are closed when they start.
  * Weakening anything needs a typed challenge on the local control page (127.0.0.1:47613).

Only the Python 3 standard library is used. Commands:
  shieldhero daemon | open | status | dry-run | cleanup
"""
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

VERSION = "1.0.0"
PORT = 47613
INSTALL_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DATA_DIR = os.environ.get("SHIELDHERO_DATA", "/var/lib/shieldhero")
HOSTS_PATH = os.environ.get("SHIELDHERO_HOSTS", "/etc/hosts")
# Prefix for every /etc policy path, so tests can write into a scratch folder.
POLICY_ROOT = os.environ.get("SHIELDHERO_POLICY_ROOT", "")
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
    "156.154.71.1", "84.200.69.80", "84.200.70.40", "195.46.39.39", "195.46.39.40",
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
        return bool(self.enabled) and now >= self.pausedUntil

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
    tmp = settings_path() + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(s.to_dict(), f)
    os.replace(tmp, settings_path())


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

    @staticmethod
    def ruleset():
        fam4, fam6 = ", ".join(FAMILY_V4), ", ".join(FAMILY_V6)
        pub4, pub6 = ", ".join(PUBLIC_RESOLVERS_V4), ", ".join(PUBLIC_RESOLVERS_V6)
        body = f"""table inet {DnsGuard.TABLE} {{
	set family4 {{ type ipv4_addr; elements = {{ {fam4} }} }}
	set family6 {{ type ipv6_addr; elements = {{ {fam6} }} }}
	set resolvers4 {{ type ipv4_addr; elements = {{ {pub4} }} }}
	set resolvers6 {{ type ipv6_addr; elements = {{ {pub6} }} }}
	chain dns_out {{
		type nat hook output priority -100; policy accept;
		ip daddr 127.0.0.0/8 return
		ip6 daddr ::1 return
		meta l4proto {{ tcp, udp }} th dport 53 ip daddr != @family4 dnat ip to {FAMILY_V4[0]}
		meta l4proto {{ tcp, udp }} th dport 53 ip6 daddr != @family6 dnat ip6 to {FAMILY_V6[0]}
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
	}}
	chain block_forward {{
		type filter hook forward priority 0; policy accept;
		meta l4proto {{ tcp, udp }} th dport 853 reject
		ip daddr @resolvers4 reject
		ip6 daddr @resolvers6 reject
	}}
}}
"""
        return body

    @staticmethod
    def fingerprint():
        return hashlib.sha256(DnsGuard.ruleset().encode()).hexdigest()[:16]

    def status(self):
        """True when our table is loaded and still has all its rules."""
        code, out = run(["nft", "list", "table", "inet", self.TABLE])
        if code != 0:
            return False
        return out.count("dnat ip") >= 2 and out.count("dnat ip6") >= 2 and out.count("reject") >= 6

    def enforce(self, on, dry_run, report):
        if not shutil.which("nft"):
            report.append("DNS lock: nftables (nft) is not installed")
            return
        loaded = self.status()
        if on and not loaded:
            report.append(("WOULD load" if dry_run else "Loading") + " nftables DNS lock (redirect to %s)" % FAMILY_V4[0])
            if not dry_run:
                script = f"table inet {self.TABLE}\ndelete table inet {self.TABLE}\n" + self.ruleset()
                code, out = run(["nft", "-f", "-"], script)
                log("DNS lock applied" if code == 0 else "DNS lock failed: " + out.strip())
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

    def enforce(self, on, s, dry_run, report):
        try:
            try:
                with open(HOSTS_PATH, encoding="utf-8") as f:
                    current = f.read()
            except FileNotFoundError:
                current = ""
            wanted = self.merge(current, self.build_section(s.custom, s.safeIps) if on else None)
            same = current.rstrip() == wanted.rstrip()
            report.append("Hosts: " + ("ok" if same else ("WOULD update" if dry_run else "updated")) + " (%d lines)" % wanted.count("\n"))
            if same or dry_run:
                return
            tmp = HOSTS_PATH + ".shieldhero.tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                f.write(wanted)
            try:
                st = os.stat(HOSTS_PATH)
                os.chmod(tmp, st.st_mode & 0o7777)
            except OSError:
                os.chmod(tmp, 0o644)
            os.replace(tmp, HOSTS_PATH)
            log("Hosts file blocklist applied" if on else "Hosts file blocklist removed")
        except OSError as e:
            report.append("Hosts: %s" % e)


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
FIREFOX_KEYS = ["DisablePrivateBrowsing", "BlockAboutConfig", "DNSOverHTTPS", "WebsiteFilter"]


def chromium_policy(name, blocked):
    p = {
        "ForceGoogleSafeSearch": True,
        "ForceYouTubeRestrict": 1,
        "IncognitoModeAvailability": 1,
        "BrowserGuestModeEnabled": False,
        "DnsOverHttpsMode": "off",
        "BuiltInDnsClientEnabled": False,
        "URLBlocklist": list(blocked),
    }
    if name == "Brave":
        p["TorDisabled"] = True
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

    def enforce(self, on, blocked, dry_run, report):
        for name, d in CHROMIUM_POLICY_DIRS.items():
            path = os.path.join(rooted(d), POLICY_FILE)
            try:
                wanted = json.dumps(chromium_policy(name, blocked), indent=2, sort_keys=True) + "\n"
                current = None
                if os.path.exists(path):
                    with open(path, encoding="utf-8") as f:
                        current = f.read()
                if on and current != wanted:
                    report.append("Policies %s: %s" % (name, "WOULD write" if dry_run else "written"))
                    if not dry_run:
                        os.makedirs(os.path.dirname(path), exist_ok=True)
                        write_file(path, wanted)
                        log("Applied %s policies" % name)
                elif not on and current is not None:
                    report.append("Policies %s: %s" % (name, "WOULD remove" if dry_run else "removed"))
                    if not dry_run:
                        os.remove(path)
                else:
                    report.append("Policies %s: ok" % name)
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
    os.replace(tmp, path)


# ---- other browsers ---------------------------------------------------------------------------

MANAGED_PATTERNS = [
    r"^/opt/google/chrome[^/]*/chrome$",
    r"^/usr/lib(64)?/chromium(-browser)?/chrom(e|ium|ium-browser)$",
    r"^/snap/chromium/[^/]+/usr/lib/chromium-browser/chrome$",
    r"^/opt/brave\.com/brave[^/]*/brave$",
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
               "cromite", "supermium", "ladybird", "netsurf", "dillo", "otter-browser", "icecat"}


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


class BrowserGuard:
    POLL_SECONDS = 2

    def __init__(self):
        self.active = False
        self.seen = {}
        self.cache = {}
        self._stop = threading.Event()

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
            if report is not None:
                report.append("Browser %s: %s" % ("protected" if kind == "managed" else ("WOULD close" if dry_run else "closing"), exe))
            if kind == "unmanaged" and not dry_run and self.active:
                try:
                    os.kill(int(pid), signal.SIGKILL)
                    log("Closed unsupported browser: %s" % exe)
                except OSError:
                    pass
        for pid in list(self.seen):
            if pid not in alive:
                del self.seen[pid]

    @staticmethod
    def _is_container(pid):
        try:
            with open("/proc/%s/cgroup" % pid, encoding="utf-8") as f:
                cg = f.read()
            return "app-flatpak" in cg or "/flatpak" in cg
        except OSError:
            return False


# ---- lockdown ---------------------------------------------------------------------------------

UNLOCK_DROPIN = "/run/systemd/system/%s.d/shieldhero-unlocked.conf" % SERVICE


def lockdown(locked):
    """While on: our files are immutable and systemd refuses a manual stop. Off: both relaxed."""
    targets = [INSTALL_DIR, "/etc/systemd/system/shieldhero.service",
               "/etc/systemd/system/shieldhero-watchdog.service", "/etc/systemd/system/shieldhero-watchdog.timer"]
    if shutil.which("chattr"):
        flag = "+i" if locked else "-i"
        for t in targets:
            if os.path.isdir(t):
                run(["chattr", "-R", flag, t])
            elif os.path.exists(t):
                run(["chattr", flag, t])
    if locked:
        if os.path.exists(UNLOCK_DROPIN):
            os.remove(UNLOCK_DROPIN)
            run(["systemctl", "daemon-reload"])
    else:
        os.makedirs(os.path.dirname(UNLOCK_DROPIN), exist_ok=True)
        with open(UNLOCK_DROPIN, "w") as f:
            f.write("[Unit]\nRefuseManualStop=no\n")
        run(["systemctl", "daemon-reload"])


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
        threading.Thread(target=self._loop, name="enforce", daemon=True).start()

    def stop(self):
        self.stopped.set()
        self.wake.set()
        self.browsers.stop()

    def _loop(self):
        while not self.stopped.is_set():
            self.tick(False, [])
            self.wake.wait(TICK_SECONDS)
            self.wake.clear()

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
                lockdown(s.enabled)
            if active and HostsGuard.refresh_safe_ips(s, now) and not dry_run:
                save_settings(s)
            self.dns.enforce(active and s.lockDns, dry_run, report)
            self.policies.enforce(active, list(s.custom), dry_run, report)
            self.hosts.enforce(active, s, dry_run, report)
            self.browsers.active = active and s.blockOtherBrowsers and not dry_run
            if dry_run:
                self.browsers.sweep(True, report)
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
            "adapters": [{"name": "All DNS traffic", "dns": "redirected to %s" % FAMILY_V4[0] if dns_ok else "not redirected", "locked": dns_ok}],
            "events": recent_events(40), "platform": "linux",
        }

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
            s = load_settings()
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
            elif action == "setting":
                key = body.get("key")
                if key not in ("lockDns", "blockOtherBrowsers"):
                    return "Unknown setting"
                setattr(s, key, bool(val))
                log("Setting %s = %s" % (key, bool(val)))
            elif action == "lines":
                s.challengeLines = max(5, min(10, int(val or 5)))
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

        def do_GET(self):
            if not self._authorized():
                return self._send(403, "text/plain", "Forbidden")
            path = self.path.split("?")[0]
            if path in ("/", "/index.html"):
                with open(os.path.join(INSTALL_DIR, "ui", "index.html"), encoding="utf-8") as f:
                    return self._send(200, "text/html; charset=utf-8", f.read())
            if path == "/api/status":
                return self._send(200, "application/json", json.dumps(shield.status()))
            self._send(404, "text/plain", "Not found")

        def do_POST(self):
            if not self._authorized():
                return self._send(403, "text/plain", "Forbidden")
            path = self.path.split("?")[0]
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
    shield = Shield(simulate=simulate)
    shield.start()
    try:
        httpd, token = serve(shield)
        if simulate:
            print("DEMO http://127.0.0.1:%d/?t=%s" % (PORT, token), flush=True)
    except OSError as e:
        log("Control page unavailable: %s" % e)
    done = threading.Event()
    signal.signal(signal.SIGTERM, lambda *a: done.set())
    signal.signal(signal.SIGINT, lambda *a: done.set())
    done.wait(seconds)
    log("ShieldHero Linux stopping")
    shield.stop()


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
    global LOG_TO_CONSOLE
    cmd = argv[1] if len(argv) > 1 else "help"
    if cmd == "daemon":
        cmd_daemon()
        return 0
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
        print("\n".join(report))
        return 0
    print(__doc__)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))

"""ShieldHero install guard: keep unauthorized browsers and DNS/anonymity tunnels off the machine.

Authorized browsers obey our enterprise policies and the force-installed extension:
Google Chrome, Chromium, Brave, Microsoft Edge and Firefox (native packages, plus the
chromium/firefox snaps). Everything in the curated lists below is unauthorized.

What this module can and cannot do
----------------------------------
* apt / apt-get / aptitude / synaptic / unattended-upgrades: stopped at install time by a
  DPkg::Pre-Install-Pkgs hook (apt aborts the whole run when the hook exits non-zero).
* pacman (and AUR helpers, which call pacman): stopped at install time by a PreTransaction
  hook with AbortOnFail.
* NOT stoppable at install time: `dpkg -i`, dnf/yum/zypper/rpm, flatpak, snap, AppImages and
  tarballs unpacked anywhere. For those the service runs a sweep (find_installed +
  remove_installed) that uninstalls curated packages after the fact, and the process watcher
  (BrowserGuard in shieldhero.py) closes any browser it does not manage, including ones that
  were never "installed" at all.
* Removals are never blocked. Nothing outside the curated lists is ever removed, and a
  removal that would drag other (non-curated) packages with it is skipped and reported.

Text-mode browsers (lynx, w3m, links, elinks) are deliberately left allowed: they cannot show
images or video. links2 is blocked because its `-g` mode renders images.
"""

import glob
import os
import re
import shutil
import sys

# ---- curated lists ------------------------------------------------------------------------------
# Exact names only (no globs): each must be unambiguous so that we never hit an unrelated package.
# Authorized (never listed): google-chrome-stable/beta/unstable, google-chrome* (AUR), chromium,
# chromium-browser, brave-browser(-beta/-nightly), microsoft-edge-stable/beta/dev, firefox,
# firefox-esr, and the chromium/firefox snaps.

# Native package names (deb, rpm and pacman/AUR spellings mixed: names are distinct enough).
BLOCKED_BROWSER_PACKAGES = frozenset({
    # Opera / Vivaldi / Yandex
    "opera", "opera-stable", "opera-beta", "opera-developer",
    "vivaldi", "vivaldi-stable", "vivaldi-snapshot",
    "yandex-browser", "yandex-browser-stable", "yandex-browser-beta", "yandex-browser-corporate",
    # Firefox forks and Firefox channels whose paths/policies we do not manage
    "librewolf", "librewolf-bin", "waterfox", "waterfox-bin", "waterfox-g", "waterfox-g-bin",
    "floorp", "floorp-bin", "zen-browser", "zen-browser-bin", "zen-browser-avx2-bin",
    "palemoon", "palemoon-bin", "basilisk", "seamonkey", "icecat", "gnuzilla-icecat",
    "firefox-beta", "firefox-nightly", "firefox-devedition", "firefox-developer-edition",
    "firefox-trunk", "mullvad-browser", "mullvad-browser-bin",
    # Chromium forks
    "ungoogled-chromium", "ungoogled-chromium-bin", "cromite", "cromite-bin",
    "thorium-browser", "thorium-browser-bin", "supermium", "supermium-bin",
    # Tor
    "torbrowser-launcher", "tor-browser", "tor-browser-bin",
    # WebKit / Qt / other graphical browsers
    "epiphany-browser", "midori", "falkon", "qupzilla", "konqueror", "angelfish",
    "qutebrowser", "min", "nyxt", "otter-browser", "surf", "luakit", "badwolf", "vimb",
    "ladybird", "netsurf", "netsurf-gtk", "netsurf-fb", "dillo", "links2",
})

# Tunnels, anonymity networks and encrypted-DNS proxies: they carry lookups around the DNS lock.
BLOCKED_TUNNEL_PACKAGES = frozenset({
    "tor", "obfs4proxy", "lyrebird", "snowflake-client",
    "dnscrypt-proxy", "dnscrypt-proxy2", "cloudflared", "cloudflare-warp", "cloudflare-warp-bin",
    "stubby", "getdns-stubby", "dnsproxy", "doh-client", "https-dns-proxy",
    "i2pd", "i2p", "i2p-router", "psiphon", "psiphon-tunnel-core", "lantern",
})

# Consumer VPN clients: each one tunnels DNS past the blocker. Work VPN tooling (openvpn,
# openconnect, wireguard-tools, network-manager-*) is deliberately NOT listed.
BLOCKED_VPN_PACKAGES = frozenset({
    "mullvad-vpn", "nordvpn", "expressvpn", "windscribe", "windscribe-cli",
    "protonvpn", "proton-vpn-gnome-desktop", "protonvpn-cli",
})

# Names that mean a browser only for some package managers (Debian's "epiphany" is a game).
BLOCKED_BY_MANAGER = {
    "rpm": frozenset({"epiphany"}),
    "pacman": frozenset({"epiphany"}),
}

# Flatpak app IDs. Flatpaks of even the authorized browsers are blocked: the sandbox hides the
# host's /etc policy directories, so they ignore our policies and the forced extension.
BLOCKED_FLATPAKS = frozenset({
    "com.opera.Opera", "com.vivaldi.Vivaldi", "ru.yandex.Browser",
    "io.gitlab.librewolf-community", "net.waterfox.waterfox", "one.ablaze.floorp",
    "app.zen_browser.zen", "io.github.zen_browser.zen", "net.mullvad.MullvadBrowser",
    "org.torproject.torbrowser-launcher", "com.github.micahflee.torbrowser-launcher",
    "org.gnome.Epiphany", "org.kde.falkon", "org.kde.konqueror", "org.kde.angelfish",
    "org.qutebrowser.qutebrowser", "org.midori_browser.Midori", "engineer.atlas.Nyxt",
    "io.github.ungoogled_software.ungoogled_chromium", "com.github.Eloston.UngoogledChromium",
    # authorized browsers, but sandboxed builds escape policies
    "com.brave.Browser", "org.mozilla.firefox", "com.google.Chrome", "com.google.ChromeDev",
    "org.chromium.Chromium", "com.microsoft.Edge", "com.microsoft.EdgeDev",
})

# Snap names. chromium and firefox snaps read /etc policies and are authorized. The brave snap is
# blocked: its binary lives under /snap/brave, which BrowserGuard does not treat as managed.
BLOCKED_SNAPS = frozenset({
    "opera", "opera-beta", "opera-developer", "vivaldi", "brave", "librewolf",
    "falkon", "konqueror", "midori", "cloudflared",
})

BLOCKED_PACKAGES = BLOCKED_BROWSER_PACKAGES | BLOCKED_TUNNEL_PACKAGES | BLOCKED_VPN_PACKAGES

_NATIVE = {None, "dpkg", "apt", "rpm", "dnf", "pacman"}
_SAFE_NAME = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._+-]*$")


def _base_name(name):
    name = (name or "").strip()
    # dpkg multiarch "pkg:amd64"
    return name.split(":", 1)[0] if ":" in name else name


def is_blocked_package(name, manager=None):
    """True if `name` is in the curated lists. manager: None (any), "dpkg", "rpm", "pacman",
    "flatpak" or "snap" (a manager narrows the check to that manager's names)."""
    if not name:
        return False
    if manager == "flatpak":
        return name.strip() in BLOCKED_FLATPAKS
    if manager == "snap":
        return name.strip() in BLOCKED_SNAPS
    base = _base_name(name)
    if base in BLOCKED_PACKAGES:
        return True
    if manager is None:
        return name.strip() in BLOCKED_FLATPAKS or base in BLOCKED_SNAPS
    key = "rpm" if manager == "dnf" else manager
    return base in BLOCKED_BY_MANAGER.get(key, ())


# ---- install-time hooks -------------------------------------------------------------------------

APT_HOOK = "etc/apt/apt.conf.d/05shieldhero"
PACMAN_HOOK = "etc/pacman.d/hooks/00-shieldhero.hook"


def apt_hook_text(hook_cmd):
    if '"' in hook_cmd or "\n" in hook_cmd:
        raise ValueError("hook_cmd must not contain quotes or newlines")
    # apt looks up DPkg::Tools::Options by the first word of the hook command.
    first = hook_cmd.split()[0]
    return ("// ShieldHero: refuse to install unauthorized browsers while protection is on.\n"
            "// Managed by ShieldHero; removed automatically on uninstall.\n"
            'DPkg::Pre-Install-Pkgs { "%s apt-hook"; };\n'
            'DPkg::Tools::Options::%s::Version "2";\n') % (hook_cmd, first)


def pacman_hook_text(hook_cmd):
    targets = sorted(BLOCKED_PACKAGES | BLOCKED_BY_MANAGER["pacman"])
    lines = ["# ShieldHero: refuse to install unauthorized browsers while protection is on.",
             "# Managed by ShieldHero; removed automatically on uninstall.",
             "[Trigger]", "Operation = Install", "Operation = Upgrade", "Type = Package"]
    lines += ["Target = " + t for t in targets]
    lines += ["", "[Action]", "Description = ShieldHero: checking for blocked browsers...",
              "When = PreTransaction", "Exec = %s pacman-hook" % hook_cmd,
              "NeedsTargets", "AbortOnFail", ""]
    return "\n".join(lines)


def _sync_file(path, content, on, dry_run, report, label):
    exists = os.path.exists(path)
    if on:
        try:
            with open(path, encoding="utf-8") as f:
                if f.read() == content:
                    report.append(label + ": ok")
                    return
        except OSError:
            pass
        if dry_run:
            report.append(label + ": WOULD write " + path)
            return
        os.makedirs(os.path.dirname(path), exist_ok=True)
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8", newline="\n") as f:
            f.write(content)
        try:
            os.chmod(tmp, 0o644)
        except OSError:
            pass
        os.replace(tmp, path)
        report.append(label + ": written")
    elif exists:
        if dry_run:
            report.append(label + ": WOULD remove " + path)
            return
        os.remove(path)
        report.append(label + ": removed")


def install_hooks(on, dry_run, report, hook_cmd, root=""):
    """on=True writes the apt/pacman hooks (only where that package manager exists),
    on=False removes them. Appends human-readable lines to `report`."""
    apt_dir = os.path.join(root + "/", "etc/apt")
    pac_dir = os.path.join(root + "/", "etc/pacman.d")
    apt_path = os.path.join(root + "/", APT_HOOK)
    pac_path = os.path.join(root + "/", PACMAN_HOOK)
    if os.path.isdir(apt_dir) or (not on and os.path.exists(apt_path)):
        _sync_file(apt_path, apt_hook_text(hook_cmd), on, dry_run, report, "Install hooks apt")
    if os.path.isdir(pac_dir) or (not on and os.path.exists(pac_path)):
        _sync_file(pac_path, pacman_hook_text(hook_cmd), on, dry_run, report, "Install hooks pacman")


def _refuse(names, how):
    for n in names:
        sys.stderr.write("ShieldHero: installing %s is blocked while protection is on\n" % n)
    sys.stderr.write("ShieldHero: only Chrome, Chromium, Brave, Edge and Firefox are allowed. "
                     "Nothing was changed (%s aborted).\n" % how)
    sys.stderr.flush()


def _deb_name_from_path(path):
    # /var/cache/apt/archives/name_version_arch.deb
    return os.path.basename(path).split("_", 1)[0]


def parse_apt_hook(stdin_text):
    """Returns the package names apt is about to install/upgrade/reinstall/configure.
    Understands hook protocol v1 (bare .deb paths), v2 and v3. Removals are ignored."""
    lines = (stdin_text or "").splitlines()
    first = lines[0].strip() if lines else ""
    names = []
    if not first.startswith("VERSION "):
        # v1: one .deb path per line
        for ln in lines:
            ln = ln.strip()
            if ln.endswith(".deb"):
                names.append(_deb_name_from_path(ln))
        return names
    try:
        blank = next(i for i, ln in enumerate(lines) if not ln.strip())
    except StopIteration:
        return names
    for ln in lines[blank + 1:]:
        tok = ln.split()
        if len(tok) < 3:
            continue
        name, action = _base_name(tok[0]), tok[-1]
        if action == "**REMOVE**":
            continue
        if not (action == "**CONFIGURE**" or action.endswith(".deb")):
            continue
        # v2: name old < new action ; v3: name old oarch oma < new narch nma action
        new = None
        for i in range(2, len(tok) - 1):
            if tok[i] in ("<", ">", "=") and i + 1 < len(tok) - 1:
                new = tok[i + 1]
                break
        if new == "-":
            continue   # package goes away
        names.append(name)
    return names


def apt_hook(stdin_text, active):
    """DPkg::Pre-Install-Pkgs entry point. Returns the exit code (1 aborts apt)."""
    if not active:
        return 0
    try:
        names = parse_apt_hook(stdin_text)
    except Exception as e:   # fail open, never brick apt on a format we do not know
        sys.stderr.write("ShieldHero: apt hook could not parse input (%s); allowing\n" % e)
        return 0
    blocked = sorted({n for n in names if is_blocked_package(n, "dpkg")})
    if blocked:
        _refuse(blocked, "apt")
        return 1
    return 0


def pacman_hook(stdin_text, active):
    """pacman PreTransaction hook entry point (NeedsTargets: one name per line on stdin)."""
    if not active:
        return 0
    try:
        names = [ln.strip() for ln in (stdin_text or "").splitlines() if ln.strip()]
    except Exception as e:
        sys.stderr.write("ShieldHero: pacman hook could not parse input (%s); allowing\n" % e)
        return 0
    blocked = sorted({n for n in names if is_blocked_package(n, "pacman")})
    if blocked:
        _refuse(blocked, "pacman transaction")
        return 1
    return 0


# ---- sweep: find and remove what slipped through ------------------------------------------------

def _which(binary):
    return shutil.which(binary) is not None


def find_installed(run, root=""):
    """Lists installed curated packages: [{"manager", "name", "scope"}]. root is for tests."""
    found = []

    def add(manager, name, scope="system"):
        if is_blocked_package(name, manager):
            item = {"manager": manager, "name": name, "scope": scope}
            if item not in found:
                found.append(item)

    if _which("dpkg-query"):
        code, out = run(["dpkg-query", "-W", "-f=${Package}\t${db:Status-Abbrev}\n"])
        if code == 0:
            for ln in out.splitlines():
                parts = ln.split("\t")
                if len(parts) >= 2 and parts[1].strip()[:2] in ("ii", "iU", "iF", "iH", "hi"):
                    add("dpkg", _base_name(parts[0]))
    if _which("rpm"):
        code, out = run(["rpm", "-qa", "--qf", "%{NAME}\n"])
        if code == 0:
            for ln in out.splitlines():
                add("rpm", ln.strip())
    if _which("pacman"):
        code, out = run(["pacman", "-Qq"])
        if code == 0:
            for ln in out.splitlines():
                add("pacman", ln.strip())
    if _which("flatpak"):
        code, out = run(["flatpak", "list", "--system", "--app", "--columns=application"])
        if code == 0:
            for ln in out.splitlines():
                add("flatpak", ln.strip())
        for appdir in sorted(glob.glob(os.path.join(root + "/", "home", "*", ".local", "share",
                                                    "flatpak", "app", "*"))):
            if os.path.isdir(appdir):
                home = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(
                    os.path.dirname(appdir)))))
                home = "/home/" + os.path.basename(home)
                add("flatpak", os.path.basename(appdir), "user:" + home)
    if _which("snap"):
        code, out = run(["snap", "list"])
        if code == 0:
            for ln in out.splitlines()[1:]:
                tok = ln.split()
                if tok:
                    add("snap", tok[0])
    return found


_BUSY = re.compile(r"could not get lock|unable to acquire the dpkg|dpkg frontend lock|"
                   r"unable to lock database|db\.lck|waiting for process|lock file|"
                   r"another process|change in progress|is locked", re.I)


def _user_for_home(home):
    try:
        import pwd
        for pw in pwd.getpwall():
            if pw.pw_dir.rstrip("/") == home.rstrip("/"):
                return pw.pw_name
    except (ImportError, KeyError):
        pass
    return os.path.basename(home.rstrip("/"))


def remove_installed(items, run, dry_run, report, log, root=""):
    """Uninstalls each item from find_installed. Busy package-manager locks are reported and left
    for the next sweep. Never removes anything outside the curated lists."""
    for item in items:
        mgr, name, scope = item.get("manager"), item.get("name", ""), item.get("scope", "system")
        label = "%s %s%s" % (mgr, name, "" if scope == "system" else " (" + scope + ")")
        if not _SAFE_NAME.match(name or "") or not is_blocked_package(name, mgr):
            report.append("Remove %s: skipped (not on the blocked list)" % label)
            continue
        if dry_run:
            report.append("Remove %s: WOULD remove" % label)
            continue
        try:
            status = _remove_one(mgr, name, scope, run, log, root)
        except OSError as e:
            status = "failed (%s)" % e
        report.append("Remove %s: %s" % (label, status))
        log("Install guard: remove %s: %s" % (label, status))


def _busy_or(code, out, ok="removed"):
    if code == 0:
        return ok
    if _BUSY.search(out or ""):
        return "busy (package manager locked), will retry"
    return None


def _remove_one(mgr, name, scope, run, log, root):
    if mgr in ("dpkg", "apt"):
        if _which("apt-get"):
            env = ["env", "DEBIAN_FRONTEND=noninteractive"]
            code, out = run(env + ["apt-get", "-s", "remove", name])
            if code == 0:
                gone = re.findall(r"^Remv (\S+)", out, re.M)
                extra = sorted({g for g in gone if not is_blocked_package(_base_name(g), "dpkg")})
                if extra:
                    return "skipped (would also remove %s)" % ", ".join(extra)
                code, out = run(env + ["apt-get", "remove", "-y", "-o", "Dpkg::Options::=--force-confdef",
                                       "-o", "Dpkg::Options::=--force-confold", name])
                st = _busy_or(code, out)
                if st:
                    return st
            elif _BUSY.search(out or ""):
                return "busy (package manager locked), will retry"
        code, out = run(["dpkg", "-r", name])   # refuses if anything depends on it
        return _busy_or(code, out) or "failed: " + _tail(out)
    if mgr in ("rpm", "dnf"):
        code, out = run(["rpm", "-e", "--test", name])   # only if nothing depends on it
        if code != 0:
            return _busy_or(code, out) or "skipped (other packages depend on it): " + _tail(out)
        for tool in ("dnf", "yum"):
            if _which(tool):
                code, out = run([tool, "remove", "-y", name])
                st = _busy_or(code, out)
                if st:
                    return st
                break
        code, out = run(["rpm", "-e", name])
        return _busy_or(code, out) or "failed: " + _tail(out)
    if mgr == "pacman":
        code, out = run(["pacman", "-R", "--noconfirm", name])   # -R refuses if depended on
        return _busy_or(code, out) or "failed: " + _tail(out)
    if mgr == "flatpak":
        if scope == "system":
            code, out = run(["flatpak", "uninstall", "--system", "-y", "--noninteractive", name])
            return _busy_or(code, out) or "failed: " + _tail(out)
        home = scope.split(":", 1)[1] if ":" in scope else ""
        if not home.startswith("/home/"):
            return "skipped (bad scope)"
        if _which("runuser"):
            user = _user_for_home(home)
            code, out = run(["runuser", "-u", user, "--", "flatpak", "uninstall", "--user", "-y",
                             "--noninteractive", name])
            st = _busy_or(code, out)
            if st:
                return st
        appdir = os.path.join(root + home, ".local", "share", "flatpak", "app", name)
        if os.path.isdir(appdir):
            shutil.rmtree(appdir)
            return "removed (deleted app folder)"
        return "failed"
    if mgr == "snap":
        code, out = run(["snap", "remove", name])
        return _busy_or(code, out) or "failed: " + _tail(out)
    return "skipped (unknown manager)"


def _tail(out):
    out = (out or "").strip().splitlines()
    return out[-1][:200] if out else "no output"

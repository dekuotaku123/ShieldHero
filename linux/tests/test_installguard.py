"""Unit tests for installguard. Only a temp folder and a fake `run` are used.
Run: cd linux && python -m unittest tests.test_installguard -v"""
import contextlib, io, os, shutil, sys, tempfile, unittest
from unittest import mock

sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "shieldhero"))
import installguard as ig  # noqa: E402

HOOK_CMD = "/usr/bin/python3 /opt/shieldhero/shieldhero/shieldhero.py"


class FakeRun:
    """Records commands; answers from a {tuple-prefix: (code, output)} table (longest prefix wins)."""

    def __init__(self, answers=None):
        self.answers = answers or {}
        self.calls = []

    def __call__(self, cmd):
        self.calls.append(list(cmd))
        best = None
        for key, val in self.answers.items():
            if tuple(cmd[:len(key)]) == key and (best is None or len(key) > len(best[0])):
                best = (key, val)
        return best[1] if best else (0, "")


def only(*binaries):
    return mock.patch.object(ig, "_which", side_effect=lambda b: b in binaries)


def quiet():
    return contextlib.redirect_stderr(io.StringIO())


class IsBlockedTest(unittest.TestCase):
    def test_blocked(self):
        for n in ["opera-stable", "vivaldi-stable", "librewolf", "torbrowser-launcher", "tor",
                  "cloudflared", "dnscrypt-proxy", "ungoogled-chromium", "mullvad-browser",
                  "links2", "zen-browser-bin", "opera-stable:amd64"]:
            self.assertTrue(ig.is_blocked_package(n), n)

    def test_authorized(self):
        for n in ["google-chrome-stable", "google-chrome-beta", "google-chrome-unstable", "chromium",
                  "chromium-browser", "brave-browser", "brave-browser-nightly", "microsoft-edge-stable",
                  "microsoft-edge-dev", "firefox", "firefox-esr", "google-chrome"]:
            self.assertFalse(ig.is_blocked_package(n), n)
        self.assertFalse(ig.is_blocked_package("firefox", "snap"))
        self.assertFalse(ig.is_blocked_package("chromium", "snap"))

    def test_unrelated(self):
        for n in ["operator", "thunderbird", "torsocks", "lynx", "w3m", "links", "elinks", "openvpn",
                  "wireguard-tools", "tor-geoipdb2", "minicom", "", None]:
            self.assertFalse(ig.is_blocked_package(n), n)

    def test_manager_specific(self):
        self.assertFalse(ig.is_blocked_package("epiphany", "dpkg"))   # Debian game
        self.assertTrue(ig.is_blocked_package("epiphany", "pacman"))
        self.assertTrue(ig.is_blocked_package("epiphany", "rpm"))
        self.assertTrue(ig.is_blocked_package("epiphany-browser", "dpkg"))

    def test_flatpak_and_snap(self):
        for n in ["com.opera.Opera", "org.mozilla.firefox", "com.google.Chrome", "com.brave.Browser",
                  "org.chromium.Chromium", "com.microsoft.Edge"]:
            self.assertTrue(ig.is_blocked_package(n, "flatpak"), n)
        self.assertFalse(ig.is_blocked_package("org.gnome.Calculator", "flatpak"))
        self.assertTrue(ig.is_blocked_package("opera", "snap"))
        self.assertFalse(ig.is_blocked_package("opera-stable", "snap"))
        self.assertFalse(ig.is_blocked_package("com.opera.Opera", "dpkg"))
        self.assertTrue(ig.is_blocked_package("com.opera.Opera"))

    def test_lists_are_exact_names(self):
        allowed = {"google-chrome-stable", "chromium", "brave-browser", "microsoft-edge-stable",
                   "firefox", "firefox-esr"}
        for n in ig.BLOCKED_PACKAGES | ig.BLOCKED_FLATPAKS | ig.BLOCKED_SNAPS:
            self.assertRegex(n, ig._SAFE_NAME.pattern)
            self.assertNotIn(n, allowed)


class HooksTest(unittest.TestCase):
    def setUp(self):
        self.root = tempfile.mkdtemp(prefix="ig-test-")
        self.addCleanup(shutil.rmtree, self.root, True)
        self.apt = os.path.join(self.root, ig.APT_HOOK)
        self.pac = os.path.join(self.root, ig.PACMAN_HOOK)

    def test_nothing_without_managers(self):
        r = []
        ig.install_hooks(True, False, r, HOOK_CMD, root=self.root)
        self.assertEqual(r, [])
        self.assertFalse(os.path.exists(self.apt) or os.path.exists(self.pac))

    def test_apt_only(self):
        os.makedirs(os.path.join(self.root, "etc", "apt", "apt.conf.d"))
        r = []
        ig.install_hooks(True, False, r, HOOK_CMD, root=self.root)
        self.assertEqual(r, ["Install hooks apt: written"])
        self.assertFalse(os.path.exists(self.pac))
        with open(self.apt) as f:
            text = f.read()
        self.assertIn('DPkg::Pre-Install-Pkgs { "%s apt-hook"; };' % HOOK_CMD, text)
        self.assertIn('DPkg::Tools::Options::/usr/bin/python3::Version "2";', text)
        r = []
        ig.install_hooks(True, False, r, HOOK_CMD, root=self.root)
        self.assertEqual(r, ["Install hooks apt: ok"])
        r = []
        ig.install_hooks(False, False, r, HOOK_CMD, root=self.root)
        self.assertEqual(r, ["Install hooks apt: removed"])
        self.assertFalse(os.path.exists(self.apt))

    def test_pacman_only(self):
        os.makedirs(os.path.join(self.root, "etc", "pacman.d"))   # hooks/ subdir created on demand
        r = []
        ig.install_hooks(True, False, r, HOOK_CMD, root=self.root)
        self.assertEqual(r, ["Install hooks pacman: written"])
        self.assertFalse(os.path.exists(self.apt))
        with open(self.pac) as f:
            text = f.read()
        for line in ["[Trigger]", "Operation = Install", "Operation = Upgrade", "Type = Package",
                     "Target = opera", "Target = epiphany", "Target = tor", "[Action]",
                     "When = PreTransaction", "Exec = %s pacman-hook" % HOOK_CMD, "NeedsTargets",
                     "AbortOnFail"]:
            self.assertIn(line + "\n", text)
        self.assertNotIn("Target = firefox\n", text)
        self.assertNotIn("*", text)
        ig.install_hooks(False, False, [], HOOK_CMD, root=self.root)
        self.assertFalse(os.path.exists(self.pac))

    def test_dry_run_writes_nothing(self):
        os.makedirs(os.path.join(self.root, "etc", "apt"))
        os.makedirs(os.path.join(self.root, "etc", "pacman.d"))
        r = []
        ig.install_hooks(True, True, r, HOOK_CMD, root=self.root)
        self.assertEqual(len(r), 2)
        self.assertTrue(all("WOULD write" in x for x in r))
        self.assertFalse(os.path.exists(self.apt) or os.path.exists(self.pac))
        ig.install_hooks(True, False, [], HOOK_CMD, root=self.root)
        r = []
        ig.install_hooks(False, True, r, HOOK_CMD, root=self.root)
        self.assertTrue(all("WOULD remove" in x for x in r) and len(r) == 2)
        self.assertTrue(os.path.exists(self.apt) and os.path.exists(self.pac))

    def test_rejects_quotes(self):
        os.makedirs(os.path.join(self.root, "etc", "apt"))
        with self.assertRaises(ValueError):
            ig.install_hooks(True, False, [], '/bin/sh -c "x"', root=self.root)


V2_HEAD = ("VERSION 2\nAPT::Architecture=amd64\nDir=/\nDPkg::Pre-Install-Pkgs::=/usr/bin/x apt-hook\n"
           "Unattended-Upgrade::Foo=a b c\n\n")
V3_HEAD = V2_HEAD.replace("VERSION 2", "VERSION 3")


class AptHookTest(unittest.TestCase):
    def hook(self, text, active=True):
        err = io.StringIO()
        with contextlib.redirect_stderr(err):
            code = ig.apt_hook(text, active)
        return code, err.getvalue()

    def test_v2_install_blocked(self):
        code, err = self.hook(V2_HEAD +
                              "libfoo 1.0 < 1.1 /var/cache/apt/archives/libfoo_1.1_amd64.deb\n"
                              "opera-stable - < 115.0 /var/cache/apt/archives/opera-stable_115.0_amd64.deb\n"
                              "opera-stable - < 115.0 **CONFIGURE**\n")
        self.assertEqual(code, 1)
        self.assertIn("ShieldHero: installing opera-stable is blocked while protection is on", err)

    def test_v2_upgrade_and_reinstall_blocked(self):
        self.assertEqual(self.hook(V2_HEAD + "tor 0.4.7 < 0.4.8 /x/tor_0.4.8_amd64.deb\n")[0], 1)
        self.assertEqual(self.hook(V2_HEAD + "tor 0.4.8 = 0.4.8 /x/tor_0.4.8_amd64.deb\n")[0], 1)

    def test_v2_authorized(self):
        self.assertEqual(self.hook(V2_HEAD +
                                   "google-chrome-stable - < 131.0 /x/google-chrome-stable_131.0_amd64.deb\n"
                                   "google-chrome-stable - < 131.0 **CONFIGURE**\n")[0], 0)

    def test_v2_removal_of_blocked(self):
        self.assertEqual(self.hook(V2_HEAD + "opera-stable 115.0 > - **REMOVE**\n")[0], 0)
        self.assertEqual(self.hook(V2_HEAD + "librewolf 1.0 > - **REMOVE**\n"
                                   "firefox - < 133 /x/firefox_133_amd64.deb\n")[0], 0)

    def test_v3(self):
        self.assertEqual(self.hook(V3_HEAD + "vivaldi-stable - - none < 7.0 amd64 none "
                                   "/x/vivaldi-stable_7.0_amd64.deb\n")[0], 1)
        self.assertEqual(self.hook(V3_HEAD + "vivaldi-stable 7.0 amd64 none > - - none **REMOVE**\n")[0], 0)
        self.assertEqual(self.hook(V3_HEAD + "libc6:amd64 2.36 amd64 same < 2.37 amd64 same "
                                   "/x/libc6_2.37_amd64.deb\n")[0], 0)

    def test_v1_paths(self):
        self.assertEqual(self.hook("/var/cache/apt/archives/torbrowser-launcher_0.3_amd64.deb\n")[0], 1)
        self.assertEqual(self.hook("/var/cache/apt/archives/firefox_133_amd64.deb\n")[0], 0)

    def test_inactive(self):
        self.assertEqual(self.hook(V2_HEAD + "opera-stable - < 1 /x/opera-stable_1_amd64.deb\n", False)[0], 0)

    def test_garbage(self):
        for text in ["", "\x00\x01garbage", "VERSION 9\nno blank line opera-stable", "VERSION 2\n\n???\n",
                     "VERSION 2\n\nopera-stable\n", None]:
            self.assertEqual(self.hook(text)[0], 0, repr(text))

    def test_parse_error_fails_open(self):
        with mock.patch.object(ig, "parse_apt_hook", side_effect=RuntimeError("boom")):
            code, err = self.hook(V2_HEAD)
        self.assertEqual(code, 0)
        self.assertIn("could not parse", err)


class PacmanHookTest(unittest.TestCase):
    def test_pacman(self):
        with quiet():
            self.assertEqual(ig.pacman_hook("firefox\nopera\n", True), 1)
            self.assertEqual(ig.pacman_hook("epiphany\n", True), 1)
            self.assertEqual(ig.pacman_hook("firefox\nchromium\n", True), 0)
            self.assertEqual(ig.pacman_hook("opera\n", False), 0)
            self.assertEqual(ig.pacman_hook("", True), 0)


class FindInstalledTest(unittest.TestCase):
    def setUp(self):
        self.root = tempfile.mkdtemp(prefix="ig-test-")
        self.addCleanup(shutil.rmtree, self.root, True)

    def test_dpkg(self):
        run = FakeRun({("dpkg-query",): (0, "firefox\tii \nopera-stable\tii \ntor\trc \n"
                                             "libc6:amd64\tii \nepiphany\tii \nvivaldi-stable\tiU \n")})
        with only("dpkg-query"):
            got = ig.find_installed(run, root=self.root)
        self.assertEqual(got, [{"manager": "dpkg", "name": "opera-stable", "scope": "system"},
                               {"manager": "dpkg", "name": "vivaldi-stable", "scope": "system"}])
        self.assertEqual(len(run.calls), 1)

    def test_rpm_pacman_snap(self):
        run = FakeRun({("rpm",): (0, "firefox\nepiphany\ncloudflared\n"),
                       ("pacman",): (0, "linux\nlibrewolf-bin\n"),
                       ("snap",): (0, "Name  Version Rev Tracking Publisher Notes\nfirefox 133 1 latest/stable mozilla** -\n"
                                      "opera 115 9 latest/stable opera-software** -\nbrave 1.7 4 latest/stable brave** -\n")})
        with only("rpm", "pacman", "snap"):
            got = ig.find_installed(run, root=self.root)
        names = [(g["manager"], g["name"]) for g in got]
        self.assertEqual(names, [("rpm", "epiphany"), ("rpm", "cloudflared"), ("pacman", "librewolf-bin"),
                                 ("snap", "opera"), ("snap", "brave")])

    def test_flatpak_system_and_user(self):
        for d in ["home/alice/.local/share/flatpak/app/com.opera.Opera",
                  "home/alice/.local/share/flatpak/app/org.gnome.Calculator",
                  "home/bob/.local/share/flatpak/app/org.mozilla.firefox"]:
            os.makedirs(os.path.join(self.root, d))
        run = FakeRun({("flatpak", "list"): (0, "org.gnome.Calculator\ncom.vivaldi.Vivaldi\n")})
        with only("flatpak"):
            got = ig.find_installed(run, root=self.root)
        self.assertEqual(got, [
            {"manager": "flatpak", "name": "com.vivaldi.Vivaldi", "scope": "system"},
            {"manager": "flatpak", "name": "com.opera.Opera", "scope": "user:/home/alice"},
            {"manager": "flatpak", "name": "org.mozilla.firefox", "scope": "user:/home/bob"}])
        self.assertIn("--system", run.calls[0])

    def test_manager_missing_or_failing(self):
        run = FakeRun({("rpm",): (1, "error: rpmdb open failed")})
        with only("rpm"):
            self.assertEqual(ig.find_installed(run, root=self.root), [])
        with only():
            self.assertEqual(ig.find_installed(run, root=self.root), [])


class RemoveInstalledTest(unittest.TestCase):
    def setUp(self):
        self.root = tempfile.mkdtemp(prefix="ig-test-")
        self.addCleanup(shutil.rmtree, self.root, True)
        self.report, self.logs = [], []

    def remove(self, items, run, dry=False):
        ig.remove_installed(items, run, dry, self.report, self.logs.append, root=self.root)

    def test_apt(self):
        run = FakeRun({("env", "DEBIAN_FRONTEND=noninteractive", "apt-get", "-s"):
                       (0, "Remv opera-stable [115.0]\n")})
        with only("apt-get"):
            self.remove([{"manager": "dpkg", "name": "opera-stable", "scope": "system"}], run)
        self.assertEqual(run.calls[1][:5], ["env", "DEBIAN_FRONTEND=noninteractive", "apt-get", "remove", "-y"])
        self.assertEqual(run.calls[1][-1], "opera-stable")
        self.assertEqual(self.report, ["Remove dpkg opera-stable: removed"])
        self.assertTrue(self.logs)

    def test_apt_would_take_others(self):
        run = FakeRun({("env", "DEBIAN_FRONTEND=noninteractive", "apt-get", "-s"):
                       (0, "Remv konqueror [1]\nRemv kde-standard [1]\n")})
        with only("apt-get"):
            self.remove([{"manager": "dpkg", "name": "konqueror", "scope": "system"}], run)
        self.assertEqual(len(run.calls), 1)
        self.assertIn("would also remove kde-standard", self.report[0])

    def test_apt_busy_and_dpkg_fallback(self):
        run = FakeRun({("env", "DEBIAN_FRONTEND=noninteractive", "apt-get", "-s"): (0, ""),
                       ("env", "DEBIAN_FRONTEND=noninteractive", "apt-get", "remove"):
                       (100, "E: Could not get lock /var/lib/dpkg/lock-frontend")})
        with only("apt-get"):
            self.remove([{"manager": "dpkg", "name": "tor", "scope": "system"}], run)
        self.assertIn("busy", self.report[0])
        self.assertFalse(any(c[0] == "dpkg" for c in run.calls))
        run = FakeRun()
        with only():
            self.remove([{"manager": "dpkg", "name": "tor", "scope": "system"}], run)
        self.assertEqual(run.calls, [["dpkg", "-r", "tor"]])

    def test_rpm(self):
        run = FakeRun()
        with only("dnf"):
            self.remove([{"manager": "rpm", "name": "epiphany", "scope": "system"}], run)
        self.assertEqual(run.calls, [["rpm", "-e", "--test", "epiphany"], ["dnf", "remove", "-y", "epiphany"]])
        run = FakeRun({("rpm", "-e", "--test"): (1, "error: Failed dependencies: x is needed by y")})
        with only("dnf"):
            self.remove([{"manager": "rpm", "name": "tor", "scope": "system"}], run)
        self.assertEqual(len(run.calls), 1)
        self.assertIn("skipped", self.report[-1])
        run = FakeRun({("dnf",): (1, "Error: something")})
        with only("dnf"):
            self.remove([{"manager": "rpm", "name": "tor", "scope": "system"}], run)
        self.assertEqual(run.calls[-1], ["rpm", "-e", "tor"])

    def test_pacman_snap_flatpak_system(self):
        run = FakeRun()
        with only():
            self.remove([{"manager": "pacman", "name": "librewolf", "scope": "system"},
                         {"manager": "snap", "name": "opera", "scope": "system"},
                         {"manager": "flatpak", "name": "com.opera.Opera", "scope": "system"}], run)
        self.assertEqual(run.calls, [["pacman", "-R", "--noconfirm", "librewolf"], ["snap", "remove", "opera"],
                                     ["flatpak", "uninstall", "--system", "-y", "--noninteractive",
                                      "com.opera.Opera"]])
        self.assertEqual(len(self.report), 3)

    def test_flatpak_user(self):
        run = FakeRun()
        with only("runuser"), mock.patch.object(ig, "_user_for_home", return_value="alice"):
            self.remove([{"manager": "flatpak", "name": "com.opera.Opera", "scope": "user:/home/alice"}], run)
        self.assertEqual(run.calls, [["runuser", "-u", "alice", "--", "flatpak", "uninstall", "--user", "-y",
                                      "--noninteractive", "com.opera.Opera"]])
        app = os.path.join(self.root, "home", "bob", ".local", "share", "flatpak", "app", "org.mozilla.firefox")
        os.makedirs(os.path.join(app, "current"))
        with only():
            self.remove([{"manager": "flatpak", "name": "org.mozilla.firefox", "scope": "user:/home/bob"}],
                        FakeRun())
        self.assertFalse(os.path.exists(app))
        self.assertIn("deleted app folder", self.report[-1])

    def test_never_removes_uncurated(self):
        run = FakeRun()
        items = [{"manager": "dpkg", "name": "firefox", "scope": "system"},
                 {"manager": "dpkg", "name": "epiphany", "scope": "system"},
                 {"manager": "snap", "name": "chromium", "scope": "system"},
                 {"manager": "flatpak", "name": "org.gnome.Calculator", "scope": "system"},
                 {"manager": "pacman", "name": "-Rdd", "scope": "system"},
                 {"manager": "rpm", "name": "thunderbird", "scope": "system"},
                 {"manager": "flatpak", "name": "com.opera.Opera", "scope": "user:/etc"}]
        with only("apt-get", "dnf", "runuser"):
            self.remove(items, run)
        self.assertEqual(run.calls, [])
        self.assertEqual(len(self.report), 7)
        self.assertTrue(all("skipped" in r for r in self.report))

    def test_dry_run(self):
        run = FakeRun()
        with only("apt-get"):
            self.remove([{"manager": "dpkg", "name": "opera-stable", "scope": "system"}], run, dry=True)
        self.assertEqual(run.calls, [])
        self.assertEqual(self.report, ["Remove dpkg opera-stable: WOULD remove"])


if __name__ == "__main__":
    unittest.main()

"""Unit tests for ShieldHero Linux. They only touch a scratch folder, never the real system.
Run: python3 -m unittest discover -s tests -v   (the nftables test also needs root or `unshare`)"""
import json, os, shutil, subprocess, sys, tempfile, unittest

SCRATCH = tempfile.mkdtemp(prefix="shieldhero-test-")
os.environ["SHIELDHERO_DATA"] = os.path.join(SCRATCH, "data")
os.environ["SHIELDHERO_HOSTS"] = os.path.join(SCRATCH, "hosts")
os.environ["SHIELDHERO_POLICY_ROOT"] = os.path.join(SCRATCH, "root")
sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "shieldhero"))
import shieldhero as sh  # noqa: E402


def touch(path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    open(path, "w").close()


class ChallengeTest(unittest.TestCase):
    def test_lines_and_answer(self):
        c = sh.Challenge(7, 1000)
        self.assertEqual(len(c.text.split("\n")), 7)
        self.assertTrue(c.accepts(c.id, "  " + c.text.upper().replace("\n", "   ") + " ", 2000))
        self.assertFalse(c.accepts(c.id, c.text + " x", 2000))
        self.assertFalse(c.accepts("other", c.text, 2000))
        self.assertFalse(c.accepts(c.id, c.text, 1000 + 16 * 60 * 1000))

    def test_minimum_five_lines(self):
        self.assertEqual(len(sh.Challenge(1, 0).text.split("\n")), 5)


class DomainTest(unittest.TestCase):
    def test_clean(self):
        self.assertEqual(sh.clean_domain("https://www.Example.com/path?q=1"), "example.com")
        self.assertEqual(sh.clean_domain("sub.site.co.uk:8080"), "sub.site.co.uk")
        self.assertIsNone(sh.clean_domain("not a domain"))
        self.assertIsNone(sh.clean_domain(""))

    def test_builtin_list(self):
        d = sh.load_domains(os.path.join(sh.INSTALL_DIR, "data", "adult-domains.txt"))
        self.assertGreater(len(d), 800)
        self.assertIn("pornhub.com", d)


class HostsTest(unittest.TestCase):
    def setUp(self):
        self.g = sh.HostsGuard(["bad.com"])
        self.safe = {"forcesafesearch.google.com": ["216.239.38.120"], "restrict.youtube.com": ["216.239.38.120"],
                     "strict.bing.com": ["204.79.197.220"], "safe.duckduckgo.com": ["52.142.124.215"]}

    def test_section(self):
        s = self.g.build_section(["mine.org"], self.safe)
        for line in ["0.0.0.0 bad.com", "0.0.0.0 www.bad.com", "0.0.0.0 mine.org", ":: bad.com",
                     "216.239.38.120 www.google.com", "0.0.0.0 use-application-dns.net"]:
            self.assertIn(line + "\n", s + "\n")

    def test_merge_keeps_user_lines_and_removes_cleanly(self):
        original = "127.0.0.1 localhost\n::1 ip6-localhost\n"
        merged = sh.HostsGuard.merge(original, self.g.build_section([], self.safe))
        self.assertTrue(merged.startswith(original))
        again = sh.HostsGuard.merge(merged, self.g.build_section(["x.com"], self.safe))
        self.assertEqual(again.count(sh.HOSTS_BEGIN), 1)
        self.assertEqual(sh.HostsGuard.merge(again, None), original)

    def test_enforce_repairs(self):
        with open(sh.HOSTS_PATH, "w") as f:
            f.write("127.0.0.1 localhost\n")
        st = sh.Settings(safeIps=self.safe, safeIpsAt=sh.now_ms())
        rep = []
        self.g.enforce(True, st, False, rep)
        text = open(sh.HOSTS_PATH).read()
        self.assertIn("0.0.0.0 bad.com", text)
        with open(sh.HOSTS_PATH, "w") as f:
            f.write(text.replace("0.0.0.0 bad.com\n", ""))   # tamper
        self.g.enforce(True, st, False, rep)
        self.assertIn("0.0.0.0 bad.com", open(sh.HOSTS_PATH).read())
        self.g.enforce(False, st, False, rep)
        self.assertEqual(open(sh.HOSTS_PATH).read(), "127.0.0.1 localhost\n")


class PolicyTest(unittest.TestCase):
    def test_apply_and_remove(self):
        root = sh.POLICY_ROOT
        shutil.rmtree(root, ignore_errors=True)
        ff = sh.rooted("/etc/firefox/policies/policies.json")
        os.makedirs(os.path.dirname(ff))
        with open(ff, "w") as f:
            json.dump({"policies": {"DisableTelemetry": True}}, f)
        g, rep = sh.PolicyGuard(), []
        g.enforce(True, ["bad.com"], False, rep)
        with open(sh.rooted("/etc/brave/policies/managed/shieldhero.json")) as f:
            brave = json.load(f)
        self.assertTrue(brave["ForceGoogleSafeSearch"])
        self.assertTrue(brave["TorDisabled"])
        self.assertEqual(brave["URLBlocklist"], ["bad.com"])
        with open(ff) as f:
            p = json.load(f)["policies"]
        self.assertTrue(p["DisableTelemetry"])
        self.assertTrue(p["DisablePrivateBrowsing"])
        self.assertIn("*://*.bad.com/*", p["WebsiteFilter"]["Block"])
        os.remove(sh.rooted("/etc/opt/chrome/policies/managed/shieldhero.json"))   # tamper
        g.enforce(True, ["bad.com"], False, rep)
        self.assertTrue(os.path.exists(sh.rooted("/etc/opt/chrome/policies/managed/shieldhero.json")))
        g.enforce(False, [], False, rep)
        self.assertFalse(os.path.exists(sh.rooted("/etc/brave/policies/managed/shieldhero.json")))
        with open(ff) as f:
            self.assertEqual(json.load(f), {"policies": {"DisableTelemetry": True}})


class ClassifyTest(unittest.TestCase):
    def test_paths(self):
        r = os.path.join(SCRATCH, "fs")
        self.assertEqual(sh.classify("/opt/google/chrome/chrome", r), "managed")
        self.assertEqual(sh.classify("/opt/brave.com/brave/brave", r), "managed")
        self.assertEqual(sh.classify("/usr/lib/firefox/firefox", r), "managed")
        self.assertEqual(sh.classify("/snap/firefox/5000/usr/lib/firefox/firefox", r), "managed")
        self.assertEqual(sh.classify("/opt/vivaldi/vivaldi-bin", r), "unmanaged")
        self.assertIsNone(sh.classify("/usr/lib/thunderbird/thunderbird", r))
        # unknown names, judged by their files
        touch(os.path.join(r, "home/u/tor-browser/Browser/libxul.so"))
        self.assertEqual(sh.classify("/home/u/tor-browser/Browser/firefox.real2", r), "unmanaged")
        for f in ("chrome_100_percent.pak", "icudtl.dat"):
            touch(os.path.join(r, "home/u/fork", f))
            touch(os.path.join(r, "opt/someapp", f))
        touch(os.path.join(r, "opt/someapp/resources/app.asar"))
        self.assertEqual(sh.classify("/home/u/fork/fork", r), "unmanaged")
        self.assertIsNone(sh.classify("/opt/someapp/someapp", r))      # Electron app
        self.assertIsNone(sh.classify("/usr/bin/bash", r))


class ShieldApiTest(unittest.TestCase):
    def test_weakening_needs_challenge(self):
        s = sh.Shield(simulate=True)
        self.assertIsNone(s.apply("add", {"domain": "https://www.foo.com/x"}))
        self.assertIn("foo.com", s.settings.custom)
        self.assertIsNotNone(s.apply("off", {}))
        self.assertTrue(s.settings.enabled)
        c = s.new_challenge()
        self.assertIsNotNone(s.apply("off", {"id": c["id"], "answer": "wrong"}))
        self.assertIsNone(s.apply("off", {"id": c["id"], "answer": c["text"]}))
        self.assertFalse(s.settings.enabled)
        self.assertIsNotNone(s.apply("pause", {"id": c["id"], "answer": c["text"]}))  # single use
        self.assertIsNone(s.apply("on", {}))
        c = s.new_challenge()
        s.apply("pause", {"id": c["id"], "answer": c["text"], "minutes": 999})
        self.assertLessEqual(s.settings.pausedUntil - sh.now_ms(), 120 * 60000 + 1000)
        self.assertIsNone(s.apply("lines", {"value": 8}))
        self.assertEqual(s.settings.challengeLines, 8)
        self.assertIsNotNone(s.apply("lines", {"value": 5}))   # loosening needs the challenge

    def test_ext_config_shared_lists(self):
        s = sh.Shield(simulate=True)
        s.lists.apply("badsite.example\n", "e1", "reddit.com/r/aww\n", "e2", 1000)
        cfg = s.ext_config()
        self.assertIn("badsite.example", cfg["custom"])          # shared blocklist applies at once
        self.assertNotIn("reddit.com/r/aww", cfg["allowPaths"])  # new whitelist line waits 24 h
        self.assertEqual(cfg["allowPaths"], s.lists.allow_paths())
        self.assertIn("lists", s.status())


class EdgeCaseTest(unittest.TestCase):
    def test_clock_moved_back_ends_pause(self):
        now = 10 ** 12
        self.assertFalse(sh.Settings(pausedUntil=now + 30 * 60000).active(now))
        self.assertTrue(sh.Settings(pausedUntil=now + 30 * 60000).active(now - 365 * 86400000))
        self.assertFalse(sh.Settings(enabled=False).active(now))

    def test_nsswitch(self):
        ok = "passwd: files\nhosts:          files mdns4_minimal [NOTFOUND=return] dns\n"
        self.assertIsNone(sh.fix_nss_hosts(ok))
        bad = "passwd: files\nhosts: dns files [NOTFOUND=return] mdns4\n"
        self.assertIn("hosts:          files dns mdns4", sh.fix_nss_hosts(bad))
        self.assertIn("hosts:          files dns", sh.fix_nss_hosts("hosts: dns\n"))
        self.assertIn("hosts:          files dns", sh.fix_nss_hosts("passwd: files\n"))

    def test_proxy_locked(self):
        self.assertEqual(sh.chromium_policy("Chrome", [])["ProxySettings"], {"ProxyMode": "system"})
        self.assertTrue(sh.chromium_policy("Brave", [])["BraveVPNDisabled"])
        self.assertTrue(sh.firefox_policy([])["Proxy"]["Locked"])

    def test_conflicting_policy_file_is_neutralised(self):
        folder = os.path.join(SCRATCH, "managed")
        os.makedirs(folder, exist_ok=True)
        other = os.path.join(folder, "zz-mine.json")
        with open(other, "w") as f:
            json.dump({"IncognitoModeAvailability": 0, "HomepageLocation": "https://example.com"}, f)
        sh.PolicyGuard._strip_conflicts(folder, sh.chromium_policy("Chrome", []), [])
        with open(other) as f:
            self.assertEqual(json.load(f), {"HomepageLocation": "https://example.com"})

    def test_ruleset_rejects_dns_that_escaped_nat(self):
        r = sh.DnsGuard.ruleset()
        self.assertEqual(r.count("ct original proto-dst 53"), 4)
        self.assertIn("th dport 53 ip daddr != @family4 ip daddr != 127.0.0.0/8 reject", r)

    def test_ruleset_with_local_filter(self):
        r = sh.DnsGuard.ruleset(True, True)
        self.assertIn("dnat ip to 127.0.0.1:%d" % sh.DNS_FILTER_PORT, r)
        self.assertIn("dnat ip6 to [::1]:%d" % sh.DNS_FILTER_PORT, r)
        # the filter's own (marked) queries to the family resolver must not loop back to it
        self.assertLess(r.index("meta mark 0x5348 ip daddr @family4 return"), r.index("dnat ip to 127.0.0.1"))
        self.assertNotIn("dnat ip to 1.1.1.3", r.split("chain dns_forward")[0])
        r = sh.DnsGuard.ruleset(True, False)   # IPv6 filter down: IPv6 DNS goes straight to the family resolver
        self.assertIn("dnat ip6 to %s" % sh.FAMILY_V6[0], r)

    def test_extension_policy(self):
        self.assertNotIn("ExtensionInstallForcelist", sh.chromium_policy("Chrome", []))
        p = sh.chromium_policy("Edge", [], "a" * 32)
        self.assertEqual(p["ExtensionInstallForcelist"], ["a" * 32 + ";" + sh.EXT_UPDATE_URL])
        self.assertEqual(p["ExtensionSettings"]["a" * 32]["installation_mode"], "force_installed")
        self.assertEqual(p["DeveloperToolsAvailability"], 1)
        self.assertEqual(p["ExtensionDeveloperModeSettings"], 1)
        self.assertEqual(p["IncognitoModeAvailability"], 1)
        self.assertEqual(p["InPrivateModeAvailability"], 1)

    def test_browser_without_extension_is_closed(self):
        g = sh.BrowserGuard()
        stats = {100: (1, 5000), 200: (1, 6000), 300: (1, 7000)}
        killed = []
        orig = (sh.proc_stat, sh.seconds_since_boot, sh.instance_root, sh.proc_exe, os.kill, sh.is_helper_process)
        sh.is_helper_process = lambda pid: False
        sh.proc_stat = lambda pid: stats.get(int(pid))
        sh.seconds_since_boot = lambda ticks: 10_000.0
        sh.instance_root = lambda pid: int(pid)
        sh.proc_exe = lambda pid: "/opt/google/chrome/chrome"
        os.kill = lambda pid, sig: killed.append(pid)
        try:
            for root in stats:
                g.roots[root] = ("/opt/google/chrome/chrome", stats[root][1])
            g.set_require(True)
            g.check_extension(False, [])
            self.assertEqual(killed, [])                      # just switched on: grace period
            g.since -= g.GRACE_SECONDS + 1
            g.note_hello(100)                                 # extension checked in
            g.hellos[200] = (6000, sh.time.monotonic() - g.STALE_SECONDS - 1)   # went quiet
            g.check_extension(False, [])
            self.assertEqual(sorted(killed), [200, 300])
            killed.clear()
            stats[100] = (1, 9999)                            # pid reused by a new process
            g.roots[100] = ("/opt/google/chrome/chrome", 9999)
            g.check_extension(False, [])
            self.assertEqual(killed, [100])
        finally:
            sh.proc_stat, sh.seconds_since_boot, sh.instance_root, sh.proc_exe, os.kill, sh.is_helper_process = orig

    def test_sandboxed_zygote_belongs_to_its_browser(self):
        # brave(10) -> chrome-sandbox(11) -> brave zygote(12) -> brave zygote(13); parent of 10 is a shell (9)
        parents = {10: 9, 11: 10, 12: 11, 13: 12, 9: 1}
        exes = {9: "/usr/bin/bash", 10: "/opt/brave.com/brave/brave", 11: "/opt/brave.com/brave/chrome-sandbox",
                12: "/opt/brave.com/brave/brave", 13: "/opt/brave.com/brave/brave"}
        orig = (sh.proc_stat, sh.proc_exe)
        sh.proc_stat = lambda pid: (parents[int(pid)], 100) if int(pid) in parents else None
        sh.proc_exe = lambda pid: exes.get(int(pid))
        try:
            self.assertEqual(sh.instance_root(13), 10)
            self.assertEqual(sh.instance_root(12), 10)
            self.assertEqual(sh.instance_root(10), 10)
        finally:
            sh.proc_stat, sh.proc_exe = orig

    def test_tunnels_are_blocked(self):
        for name in ("tor", "dnscrypt-proxy", "warp-svc", "cloudflared"):
            self.assertEqual(sh.classify("/usr/bin/" + name, SCRATCH), "unmanaged")

    def test_last_state_event(self):
        os.makedirs(sh.DATA_DIR, exist_ok=True)
        path = os.path.join(sh.DATA_DIR, "events.log")
        with open(path, "w") as f:
            f.write("x  Protection is ON\n")
        self.assertEqual(sh.last_state_event(), "on")
        with open(path, "a") as f:
            f.write("x  Turned off with the challenge; ShieldHero can now be uninstalled\nx  Protection is OFF\n")
        self.assertEqual(sh.last_state_event(), "off")
        os.remove(path)
        self.assertIsNone(sh.last_state_event())


@unittest.skipUnless(shutil.which("nft"), "nftables not installed")
class NftTest(unittest.TestCase):
    def test_ruleset_loads(self):
        cmd = ["nft", "-c", "-f", "-"]
        if os.geteuid() != 0:
            if not shutil.which("unshare"):
                self.skipTest("needs root or unshare")
            cmd = ["unshare", "-rn"] + cmd
        for args in ((), (True, False), (True, True)):
            r = subprocess.run(cmd, input=sh.DnsGuard.ruleset(*args), capture_output=True, text=True)
            if r.returncode and "Operation not permitted" in r.stderr:
                self.skipTest("user namespaces not allowed here")
            self.assertEqual(r.returncode, 0, r.stderr)


def tearDownModule():
    shutil.rmtree(SCRATCH, ignore_errors=True)


if __name__ == "__main__":
    unittest.main()

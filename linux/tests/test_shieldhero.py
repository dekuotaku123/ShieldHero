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
        brave = json.load(open(sh.rooted("/etc/brave/policies/managed/shieldhero.json")))
        self.assertTrue(brave["ForceGoogleSafeSearch"])
        self.assertTrue(brave["TorDisabled"])
        self.assertEqual(brave["URLBlocklist"], ["bad.com"])
        p = json.load(open(ff))["policies"]
        self.assertTrue(p["DisableTelemetry"])
        self.assertTrue(p["DisablePrivateBrowsing"])
        self.assertIn("*://*.bad.com/*", p["WebsiteFilter"]["Block"])
        os.remove(sh.rooted("/etc/opt/chrome/policies/managed/shieldhero.json"))   # tamper
        g.enforce(True, ["bad.com"], False, rep)
        self.assertTrue(os.path.exists(sh.rooted("/etc/opt/chrome/policies/managed/shieldhero.json")))
        g.enforce(False, [], False, rep)
        self.assertFalse(os.path.exists(sh.rooted("/etc/brave/policies/managed/shieldhero.json")))
        self.assertEqual(json.load(open(ff)), {"policies": {"DisableTelemetry": True}})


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


@unittest.skipUnless(shutil.which("nft"), "nftables not installed")
class NftTest(unittest.TestCase):
    def test_ruleset_loads(self):
        cmd = ["nft", "-c", "-f", "-"]
        if os.geteuid() != 0:
            if not shutil.which("unshare"):
                self.skipTest("needs root or unshare")
            cmd = ["unshare", "-rn"] + cmd
        r = subprocess.run(cmd, input=sh.DnsGuard.ruleset(), capture_output=True, text=True)
        if r.returncode and "Operation not permitted" in r.stderr:
            self.skipTest("user namespaces not allowed here")
        self.assertEqual(r.returncode, 0, r.stderr)


def tearDownModule():
    shutil.rmtree(SCRATCH, ignore_errors=True)


if __name__ == "__main__":
    unittest.main()

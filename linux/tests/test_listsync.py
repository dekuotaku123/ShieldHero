"""Unit tests for the shared GitHub lists (no network: the download is replaced)."""
import os, shutil, sys, tempfile, unittest

sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "shieldhero"))
import listsync as ls  # noqa: E402

HOUR = 3600 * 1000
T0 = 1_766_000_000_000   # some GitHub time


class FakeGitHub:
    def __init__(self):
        self.files = {"blocklist.txt": "", "whitelist.txt": ""}
        self.time = T0
        self.fail = False
        self.calls = []

    def __call__(self, name, etag):
        self.calls.append((name, etag))
        if self.fail:
            raise OSError("offline")
        tag = '"%d"' % hash(self.files[name])
        if etag == tag:
            return None, etag, self.time       # 304 Not Modified (still has a Date)
        return self.files[name], tag, self.time


class ListSyncTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp(prefix="shieldhero-lists-")
        self.gh = FakeGitHub()
        self.logs = []
        self.s = self.make()

    def tearDown(self):
        shutil.rmtree(self.dir, ignore_errors=True)

    def make(self):
        s = ls.ListSync(self.dir, ["reddit.com/r/EarthPorn", "# note", "pornhub.com/x"], ["pornhub.com", "xvideos.com"], log=self.logs.append)
        s.fetcher = self.gh
        return s

    def test_normalize(self):
        self.assertEqual(ls.normalize_domain("https://www.Example.com/x?y"), "example.com")
        self.assertIsNone(ls.normalize_domain("not a domain"))
        self.assertEqual(ls.normalize_white("https://old.reddit.com/r/SpacePorn/"), "reddit.com/r/spaceporn")
        self.assertEqual(ls.normalize_white("np.reddit.com/r/A #comment"), "reddit.com/r/a")
        self.assertIsNone(ls.normalize_white("reddit.com/r/*"))
        self.assertIsNone(ls.normalize_white("reddit.com/../x"))

    def test_builtin_whitelist_is_active_at_once_and_adult_hosts_are_ignored(self):
        self.assertEqual(self.s.allow_paths(), ["reddit.com/r/earthporn"])

    def test_blocklist_applies_at_once_and_removal_unblocks(self):
        self.gh.files["blocklist.txt"] = "# notes\nExample.com\nhttps://www.bad.org/page\n\nnot a domain\n"
        self.assertTrue(self.s.check_now(1))
        self.assertEqual(self.s.blocked(), ["example.com", "bad.org"])
        self.gh.files["blocklist.txt"] = "bad.org\n"
        self.s.check_now(2)
        self.assertEqual(self.s.blocked(), ["bad.org"])

    def test_new_whitelist_line_waits_24h_by_github_time(self):
        self.gh.files["whitelist.txt"] = "reddit.com/r/SkyPorn\n"
        self.s.check_now(1)
        st = self.s.status()
        self.assertNotIn("reddit.com/r/skyporn", self.s.allow_paths())
        self.assertEqual(st["waiting"], 1)
        self.assertEqual(st["nextActiveInMs"], 24 * HOUR)
        self.gh.time = T0 + 23 * HOUR
        self.s.check_now(2)                        # 304 still moves GitHub time on
        self.assertNotIn("reddit.com/r/skyporn", self.s.allow_paths())
        self.gh.time = T0 + 24 * HOUR
        self.s.check_now(3)
        self.assertIn("reddit.com/r/skyporn", self.s.allow_paths())
        self.assertEqual(self.s.status()["waiting"], 0)

    def test_without_date_header_nothing_matures(self):
        self.gh.files["whitelist.txt"] = "reddit.com/r/SkyPorn\n"
        self.gh.time = 0
        for i in range(3):
            self.s.check_now(i)
        self.assertNotIn("reddit.com/r/skyporn", self.s.allow_paths())

    def test_removed_line_waits_again_when_readded(self):
        self.gh.files["whitelist.txt"] = "reddit.com/r/SkyPorn\n"
        self.s.check_now(1)
        self.gh.files["whitelist.txt"] = ""
        self.gh.time += HOUR
        self.s.check_now(2)
        self.gh.files["whitelist.txt"] = "reddit.com/r/SkyPorn\n"
        self.gh.time = T0 + 30 * HOUR
        self.s.check_now(3)
        self.assertNotIn("reddit.com/r/skyporn", self.s.allow_paths())   # first seen again at T0+30h

    def test_adult_entries_never_whitelisted(self):
        self.gh.files["whitelist.txt"] = "pornhub.com/x\nwww.sub.xvideos.com/y\n"
        self.s.check_now(1)
        self.gh.time += 48 * HOUR
        self.s.check_now(2)
        self.assertEqual(self.s.allow_paths(), ["reddit.com/r/earthporn"])

    def test_oversized_file_is_ignored(self):
        self.gh.files["blocklist.txt"] = "ok.com\n"
        self.s.check_now(1)
        self.gh.files["blocklist.txt"] = "\n".join("s%d.com" % i for i in range(ls.MAX_LINES + 1))
        self.s.check_now(2)
        self.assertEqual(self.s.blocked(), ["ok.com"])
        self.assertIsNone(ls.parse_lines("x" * (ls.MAX_BYTES + 1)))

    def test_failure_keeps_lists_and_state_survives_restart(self):
        self.gh.files["blocklist.txt"] = "kept.com\n"
        self.s.check_now(1)
        self.gh.fail = True
        self.assertFalse(self.s.check_now(2))
        self.assertEqual(self.s.blocked(), ["kept.com"])
        self.assertEqual(self.s.status()["error"], "offline")
        again = self.make()
        self.assertEqual(again.blocked(), ["kept.com"])

    def test_conditional_get_sends_etag(self):
        self.gh.files["blocklist.txt"] = "a.com\n"
        self.s.check_now(1)
        self.s.check_now(2)
        self.assertIsNotNone(self.gh.calls[-2][1])   # second blocklist request carried the stored ETag

    def test_schedule_and_check_now_limit(self):
        self.s.state["lastCheck"] = 10 * HOUR
        self.assertTrue(self.s.maybe_check(10 * HOUR + 30000))        # not due: nothing started
        self.assertFalse(self.s.maybe_check(10 * HOUR + 30000, force=True))   # "Check now" twice within a minute
        self.assertTrue(self.s.maybe_check(10 * HOUR + 61000, force=True))

    def test_server_time_from_date_header(self):
        self.assertEqual(ls.server_time_ms("Tue, 22 Dec 2026 10:00:00 GMT"), 1797933600000)
        self.assertEqual(ls.server_time_ms(None), 0)
        self.assertEqual(ls.server_time_ms("garbage"), 0)


if __name__ == "__main__":
    unittest.main()

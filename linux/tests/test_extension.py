"""Tests for the browser extension source and the CRX3 packer (shieldhero/crx.py).

Run: cd linux && python -m unittest tests.test_extension -v
openssl tests are skipped when openssl is not installed; JS syntax checks need node.
"""
import hashlib
import io
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
EXT = os.path.join(ROOT, "extension")
sys.path.insert(0, os.path.join(ROOT, "shieldhero"))
import crx  # noqa: E402
MANIFEST_VERSION = json.load(open(os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "extension", "manifest.json"), encoding="utf-8"))["version"]

OPENSSL = shutil.which("openssl")
NODE = shutil.which("node")


# ---- tiny protobuf reader -----------------------------------------------------------------------

def read_varint(buf, i):
    shift = n = 0
    while True:
        b = buf[i]
        i += 1
        n |= (b & 0x7F) << shift
        if not b & 0x80:
            return n, i
        shift += 7


def parse_pb(buf):
    """Returns {field_number: [bytes or int, ...]} for wire types 0 and 2."""
    out = {}
    i = 0
    while i < len(buf):
        key, i = read_varint(buf, i)
        field, wire = key >> 3, key & 7
        if wire == 0:
            val, i = read_varint(buf, i)
        elif wire == 2:
            n, i = read_varint(buf, i)
            val = buf[i:i + n]
            if len(val) != n:
                raise ValueError("truncated field %d" % field)
            i += n
        else:
            raise ValueError("unexpected wire type %d" % wire)
        out.setdefault(field, []).append(val)
    return out


# ---- extension source ---------------------------------------------------------------------------

class ExtensionSourceTest(unittest.TestCase):
    def setUp(self):
        with open(os.path.join(EXT, "manifest.json"), encoding="utf-8") as f:
            self.m = json.load(f)

    def test_manifest_basics(self):
        m = self.m
        self.assertEqual(m["manifest_version"], 3)
        self.assertEqual(m["name"], "ShieldHero")
        self.assertEqual(m["version"], MANIFEST_VERSION)
        self.assertEqual(m["incognito"], "not_allowed")
        self.assertEqual(m["browser_specific_settings"]["gecko"]["id"], "shieldhero@shieldhero.app")
        for p in ("storage", "alarms", "declarativeNetRequest", "tabs", "webNavigation"):
            self.assertIn(p, m["permissions"])
        self.assertIn("<all_urls>", m["host_permissions"])
        self.assertIn("http://127.0.0.1:47613/*", m["host_permissions"])

    def referenced_files(self):
        m = self.m
        files = set(m["icons"].values())
        files |= set(m["action"]["default_icon"].values())
        files.add(m["background"]["service_worker"])
        for cs in m["content_scripts"]:
            files |= set(cs.get("js", [])) | set(cs.get("css", []))
        for war in m["web_accessible_resources"]:
            files |= set(war["resources"])
        files |= {"blocked.html", "blocked.js", "blocked.css"}
        return files

    def test_referenced_files_exist(self):
        for rel in sorted(self.referenced_files()):
            self.assertTrue(os.path.isfile(os.path.join(EXT, rel)), rel)

    def test_icons_are_png_of_right_size(self):
        for size, rel in self.m["icons"].items():
            with open(os.path.join(EXT, rel), "rb") as f:
                head = f.read(24)
            self.assertEqual(head[:8], b"\x89PNG\r\n\x1a\n")
            w, h = struct.unpack(">II", head[16:24])
            self.assertEqual((w, h), (int(size), int(size)))

    def test_blocked_page_has_no_inline_script(self):
        with open(os.path.join(EXT, "blocked.html"), encoding="utf-8") as f:
            html = f.read()
        for tag in re.findall(r"<script\b[^>]*>(.*?)</script>", html, re.S | re.I):
            self.assertEqual(tag.strip(), "", "inline script in blocked.html")
        self.assertNotRegex(html, r"\son[a-z]+\s*=", "inline event handler in blocked.html")
        self.assertIn("Access Denied", html)

    def test_hello_endpoint_and_alarm(self):
        with open(os.path.join(EXT, "background.js"), encoding="utf-8") as f:
            js = f.read()
        self.assertIn('"http://127.0.0.1:47613"', js)
        self.assertIn('"/ext/hello"', js)
        self.assertIn("periodInMinutes: 0.5", js)

    @unittest.skipUnless(NODE, "node not installed")
    def test_js_syntax(self):
        for name in sorted(os.listdir(EXT)):
            if name.endswith(".js"):
                p = subprocess.run([NODE, "--check", os.path.join(EXT, name)],
                                   stdout=subprocess.PIPE, stderr=subprocess.PIPE)
                self.assertEqual(p.returncode, 0, name + ": " + p.stderr.decode("utf-8", "replace"))

    @unittest.skipUnless(NODE, "node not installed")
    def test_keyword_regexes_in_node(self):
        """The URL regex (RE2 subset) and the text regex match on word boundaries only."""
        script = r"""
const fs = require("fs");
const src = fs.readFileSync(process.argv[1], "utf8");
const grab = (name) => JSON.parse(src.match(new RegExp("const " + name + " = (\"[^\\n]*\");"))[1]);
const L = grab("RE_LEFT"), R = grab("RE_RIGHT"), G = grab("RE_GAP");
const esc = (s) => s.replace(/[.*+?^${}()|[\]\\\/]/g, "\\$&");
const url = (ks) => new RegExp(L + "(?:" + ks.map(k => k.split(" ").map(esc).join(G)).join("|") + ")" + R, "i");
const text = (ks) => new RegExp("(?<![\\p{L}\\p{N}])(?:" + ks.map(k => k.split(" ").map(esc).join("[^\\p{L}\\p{N}]+")).join("|") + ")(?![\\p{L}\\p{N}])", "iu");
const u = url(["sex", "lana rhoades", "porn"]), t = text(["sex", "lana rhoades"]);
const out = {
  google: u.test("https://www.google.com/search?q=free+porn&hl=en"),
  bing: u.test("https://www.bing.com/search?q=lana%20rhoades"),
  ddg: u.test("https://duckduckgo.com/?q=Lana+Rhoades"),
  yt: u.test("https://www.youtube.com/results?search_query=lana-rhoades"),
  path: u.test("https://example.com/videos/porn/123"),
  host: u.test("https://porn.example.com/"),
  essex: u.test("https://www.google.com/search?q=essex+county"),
  sussex: u.test("https://en.wikipedia.org/wiki/Sussex"),
  pornography_word: u.test("https://example.com/pornography-law"),
  textHit: t.test("Watch LANA  Rhoades now"),
  textEssex: t.test("Essex and Sussex are counties"),
  textAccent: t.test("sexé"),
};
console.log(JSON.stringify(out));
"""
        p = subprocess.run([NODE, "-e", script, os.path.join(EXT, "background.js")],
                           stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.assertEqual(p.returncode, 0, p.stderr.decode("utf-8", "replace"))
        r = json.loads(p.stdout)
        for k in ("google", "bing", "ddg", "yt", "path", "host", "textHit"):
            self.assertTrue(r[k], k)
        for k in ("essex", "sussex", "pornography_word", "textEssex", "textAccent"):
            self.assertFalse(r[k], k)


class KeywordDataTest(unittest.TestCase):
    def test_keywords_file(self):
        with open(os.path.join(ROOT, "data", "adult-keywords.txt"), encoding="utf-8") as f:
            lines = f.read().splitlines()
        self.assertTrue(lines[0].startswith("#"))
        words = [l for l in lines if l and not l.startswith("#")]
        self.assertGreater(len(words), 20)
        self.assertEqual(len(words), len(set(words)))
        for w in words:
            self.assertEqual(w, w.lower())
            self.assertEqual(w, w.strip())
        for w in ("porn", "hentai", "lana rhoades", "lanarhoades"):
            self.assertIn(w, words)
        for w in ("casino", "facebook.com"):   # other categories must not leak in
            self.assertNotIn(w, words)


# ---- packer -------------------------------------------------------------------------------------

class PackerNoOpensslTest(unittest.TestCase):
    def test_update_manifest(self):
        xml = crx.update_manifest("abcdefghijklmnopabcdefghijklmnop", MANIFEST_VERSION,
                                  "http://127.0.0.1:47613/ext/shieldhero.crx?a=1&b=2")
        self.assertIn("http://www.google.com/update2/response", xml)
        self.assertIn('appid="abcdefghijklmnopabcdefghijklmnop"', xml)
        self.assertIn('version="%s"' % MANIFEST_VERSION, xml)
        self.assertIn('codebase="http://127.0.0.1:47613/ext/shieldhero.crx?a=1&amp;b=2"', xml)
        from xml.dom import minidom
        doc = minidom.parseString(xml.encode("utf-8"))   # well formed
        self.assertEqual(doc.getElementsByTagName("updatecheck")[0].getAttribute("codebase"),
                         "http://127.0.0.1:47613/ext/shieldhero.crx?a=1&b=2")

    def test_source_hash_changes(self):
        tmp = tempfile.mkdtemp()
        try:
            d = os.path.join(tmp, "ext")
            shutil.copytree(EXT, d)
            h1 = crx.source_hash(d)
            self.assertEqual(h1, crx.source_hash(d))
            self.assertEqual(len(h1), 64)
            with open(os.path.join(d, "background.js"), "a", encoding="utf-8") as f:
                f.write("\n// change\n")
            self.assertNotEqual(h1, crx.source_hash(d))
        finally:
            shutil.rmtree(tmp, ignore_errors=True)

    def test_missing_openssl_is_clear(self):
        old = os.environ.get("PATH", "")
        os.environ["PATH"] = ""
        try:
            with self.assertRaises(crx.OpensslMissing) as cm:
                crx.ensure_key(os.path.join(tempfile.gettempdir(), "shieldhero-nokey.pem"))
            self.assertIn("openssl", str(cm.exception))
        finally:
            os.environ["PATH"] = old


@unittest.skipUnless(OPENSSL, "openssl not installed")
class PackerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.mkdtemp()
        cls.key = os.path.join(cls.tmp, "key.pem")
        cls.out = os.path.join(cls.tmp, "out", "shieldhero.crx")
        crx.ensure_key(cls.key)
        cls.ext_id, cls.version = crx.pack(EXT, cls.key, cls.out)
        with open(cls.out, "rb") as f:
            cls.data = f.read()
        hlen = struct.unpack("<I", cls.data[8:12])[0]
        cls.header = parse_pb(cls.data[12:12 + hlen])
        cls.archive = cls.data[12 + hlen:]

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.tmp, ignore_errors=True)

    def test_key_created_once(self):
        with open(self.key, "rb") as f:
            before = f.read()
        self.assertIn(b"PRIVATE KEY", before)
        crx.ensure_key(self.key)
        with open(self.key, "rb") as f:
            self.assertEqual(before, f.read())
        if os.name == "posix":
            self.assertEqual(os.stat(self.key).st_mode & 0o777, 0o600)

    def test_magic_and_version(self):
        self.assertEqual(self.data[:4], b"Cr24")
        self.assertEqual(struct.unpack("<I", self.data[4:8])[0], 3)
        self.assertEqual(self.version, MANIFEST_VERSION)

    def test_header_and_id(self):
        self.assertEqual(len(self.header[2]), 1)
        proof = parse_pb(self.header[2][0])
        der = proof[1][0]
        self.assertEqual(der, crx.public_key_der(self.key))
        signed = parse_pb(self.header[10000][0])
        crx_id = signed[1][0]
        self.assertEqual(crx_id, hashlib.sha256(der).digest()[:16])
        self.assertEqual(self.ext_id, crx.extension_id(self.key))
        self.assertRegex(self.ext_id, r"^[a-p]{32}$")
        self.assertEqual(self.ext_id, "".join(chr(97 + (b >> 4)) + chr(97 + (b & 15)) for b in crx_id))

    def test_signature_verifies(self):
        proof = parse_pb(self.header[2][0])
        der, sig = proof[1][0], proof[2][0]
        shd = self.header[10000][0]
        msg = b"CRX3 SignedData\x00" + struct.pack("<I", len(shd)) + shd + self.archive
        pub = os.path.join(self.tmp, "pub.der")
        sigf = os.path.join(self.tmp, "sig.bin")
        with open(pub, "wb") as f:
            f.write(der)
        with open(sigf, "wb") as f:
            f.write(sig)
        p = subprocess.run([OPENSSL, "dgst", "-sha256", "-verify", pub, "-keyform", "DER",
                            "-signature", sigf], input=msg, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertIn(b"Verified OK", p.stdout)
        # a tampered archive must not verify
        p = subprocess.run([OPENSSL, "dgst", "-sha256", "-verify", pub, "-keyform", "DER",
                            "-signature", sigf], input=msg + b"x", stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.assertNotEqual(p.returncode, 0)

    def test_zip_contents(self):
        z = zipfile.ZipFile(io.BytesIO(self.archive))
        names = z.namelist()
        self.assertIn("manifest.json", names)
        self.assertIn("background.js", names)
        self.assertEqual(names, sorted(names))
        self.assertEqual(json.loads(z.read("manifest.json"))["version"], MANIFEST_VERSION)
        self.assertIsNone(z.testzip())

    def test_deterministic_archive(self):
        out2 = os.path.join(self.tmp, "again.crx")
        crx.pack(EXT, self.key, out2)
        with open(out2, "rb") as f:
            again = f.read()
        hlen = struct.unpack("<I", again[8:12])[0]
        self.assertEqual(again[12 + hlen:], self.archive)

    def test_update_manifest_for_pack(self):
        url = "http://127.0.0.1:47613/ext/shieldhero.crx"
        xml = crx.update_manifest(self.ext_id, self.version, url)
        self.assertIn(self.ext_id, xml)
        self.assertIn(self.version, xml)
        self.assertIn(url, xml)


if __name__ == "__main__":
    unittest.main()

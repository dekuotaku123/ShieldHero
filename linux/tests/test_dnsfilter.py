"""Tests for shieldhero/dnsfilter.py. Uses only 127.0.0.1 and a fake upstream, never the internet.
Run: cd linux && python -m unittest tests.test_dnsfilter -v"""
import os, random, socket, struct, sys, threading, time, unittest

sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "shieldhero"))
import dnsfilter as dfm  # noqa: E402


def build_query(name, qtype=1, qid=None):
    qid = random.randint(0, 0xFFFF) if qid is None else qid
    return struct.pack("!HHHHHH", qid, 0x0100, 1, 0, 0, 0) + dfm.encode_name(name) + struct.pack("!HH", qtype, 1)


def parse_reply(pkt):
    qid, flags, qd, an, ns, ar = struct.unpack("!HHHHHH", pkt[:12])
    off = 12
    for _ in range(qd):
        _, off = dfm.read_name(pkt, off)
        off += 4
    answers = []
    for _ in range(an):
        _, off = dfm.read_name(pkt, off)
        rtype, _c, ttl, rdlen = struct.unpack("!HHIH", pkt[off:off + 10])
        answers.append((rtype, ttl, pkt[off + 10:off + 10 + rdlen]))
        off += 10 + rdlen
    return {"id": qid, "rcode": flags & 0xF, "tc": bool(flags & 0x0200), "qr": bool(flags & 0x8000),
            "answers": answers}


def free_port():
    """A port free for both UDP and TCP on 127.0.0.1."""
    for _ in range(50):
        p = random.randint(20000, 60000)
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as u, socket.socket() as t:
                u.bind(("127.0.0.1", p))
                t.bind(("127.0.0.1", p))
            return p
        except OSError:
            continue
    raise RuntimeError("no free port")


class FakeUpstream:
    """Answers every A query with 1.2.3.4 (TTL 300). truncate=True: UDP replies carry only the TC
    bit, the full answer is given over TCP on the same port."""

    def __init__(self, truncate=False):
        self.truncate = truncate
        self.udp_calls = 0
        self.tcp_calls = 0
        self.port = free_port()
        self.udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.udp.bind(("127.0.0.1", self.port))
        self.udp.settimeout(0.2)
        self.tcp = socket.socket()
        self.tcp.bind(("127.0.0.1", self.port))
        self.tcp.listen(5)
        self.tcp.settimeout(0.2)
        self.stopping = False
        self.threads = [threading.Thread(target=self._udp_loop, daemon=True),
                        threading.Thread(target=self._tcp_loop, daemon=True)]
        for t in self.threads:
            t.start()

    def answer(self, raw, tc=False):
        q = dfm.Query(raw)
        flags = 0x8180 | (0x0200 if tc else 0)
        out = struct.pack("!HHHHHH", q.qid, flags, 1, 0 if tc else 1, 0, 0)
        out += raw[12:q.qend]
        if not tc:
            out += b"\xc0\x0c" + struct.pack("!HHIH", 1, 1, 300, 4) + bytes([1, 2, 3, 4])
        return out

    def _udp_loop(self):
        while not self.stopping:
            try:
                data, addr = self.udp.recvfrom(4096)
            except OSError:
                continue
            self.udp_calls += 1
            try:
                self.udp.sendto(self.answer(data, tc=self.truncate), addr)
            except OSError:
                pass

    def _tcp_loop(self):
        while not self.stopping:
            try:
                c, _ = self.tcp.accept()
            except OSError:
                continue
            with c:
                c.settimeout(2)
                n = struct.unpack("!H", dfm._recv_exact(c, 2))[0]
                data = dfm._recv_exact(c, n)
                self.tcp_calls += 1
                r = self.answer(data)
                c.sendall(struct.pack("!H", len(r)) + r)

    def close(self):
        self.stopping = True
        for t in self.threads:
            t.join(1)
        self.udp.close()
        self.tcp.close()


class DnsFilterTest(unittest.TestCase):
    def start_filter(self, upstreams):
        f = dfm.DnsFilter("127.0.0.1", free_port(), upstreams=upstreams, mark=0x5348,
                          log=lambda m: None, timeout=1.0)
        f.set_blocklist(["badsite.com", "Example-Porn.NET.", "# comment", ""])
        f.start()
        self.addCleanup(f.stop)
        return f

    def setUp(self):
        self.up = FakeUpstream()
        self.addCleanup(self.up.close)
        self.f = self.start_filter(["127.0.0.1:%d" % self.up.port])

    def ask(self, name, qtype=1, port=None, raw=None):
        raw = raw or build_query(name, qtype)
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.settimeout(3)
            s.sendto(raw, ("127.0.0.1", port or self.f.port))
            return parse_reply(s.recv(4096))

    # ---- matching
    def test_subdomain_and_case_matching(self):
        f = self.f
        self.assertTrue(f.is_blocked("badsite.com"))
        self.assertTrue(f.is_blocked("cdn.badsite.com"))
        self.assertTrue(f.is_blocked("a.b.c.BadSite.COM."))
        self.assertTrue(f.is_blocked("www.example-porn.net"))
        self.assertTrue(f.is_blocked("use-application-dns.net"))
        self.assertFalse(f.is_blocked("notbadsite.com"))
        self.assertFalse(f.is_blocked("com"))
        self.assertFalse(f.is_blocked("google.com"))
        f.set_blocklist(["other.org"])
        self.assertFalse(f.is_blocked("cdn.badsite.com"))
        self.assertTrue(f.is_blocked("x.other.org"))

    def test_blocked_answers(self):
        r = self.ask("cdn.BadSite.com.", 1)
        self.assertEqual(r["rcode"], 0)
        self.assertEqual(r["answers"], [(1, 60, b"\0" * 4)])
        r = self.ask("cdn.badsite.com", 28)
        self.assertEqual(r["answers"], [(28, 60, b"\0" * 16)])
        for qtype in (65, 64, 15):
            r = self.ask("cdn.badsite.com", qtype)
            self.assertEqual((r["rcode"], r["answers"]), (0, []))
        self.assertEqual(self.up.udp_calls, 0)
        self.assertGreaterEqual(self.f.stats["blocked"], 5)

    def test_canary_nxdomain(self):
        r = self.ask("use-application-dns.net", 1)
        self.assertEqual(r["rcode"], 3)
        self.assertEqual(r["answers"], [])
        self.assertEqual(self.up.udp_calls, 0)

    # ---- forwarding
    def test_forward_and_cache(self):
        r1 = self.ask("good.example", 1)
        self.assertEqual(r1["answers"], [(1, 300, bytes([1, 2, 3, 4]))])
        raw = build_query("GOOD.example", 1, qid=0x4242)
        r2 = self.ask(None, raw=raw)
        self.assertEqual(r2["id"], 0x4242)
        self.assertEqual(r2["answers"], [(1, 300, bytes([1, 2, 3, 4]))])
        self.assertEqual(self.up.udp_calls, 1)
        self.assertEqual(self.f.stats["forwarded"], 1)
        self.assertEqual(self.f.stats["cache_hits"], 1)

    def test_truncated_falls_back_to_tcp(self):
        up = FakeUpstream(truncate=True)
        self.addCleanup(up.close)
        f = self.start_filter([("127.0.0.1", up.port)])
        r = self.ask("big.example", 1, port=f.port)
        self.assertFalse(r["tc"])
        self.assertEqual(r["answers"], [(1, 300, bytes([1, 2, 3, 4]))])
        self.assertEqual((up.udp_calls, up.tcp_calls), (1, 1))

    def test_next_upstream_then_servfail(self):
        dead = free_port()
        f = self.start_filter(["127.0.0.1:%d" % dead, "127.0.0.1:%d" % self.up.port])
        r = self.ask("good.example", 1, port=f.port)
        self.assertEqual(r["answers"], [(1, 300, bytes([1, 2, 3, 4]))])
        f2 = self.start_filter(["127.0.0.1:%d" % dead, ("127.0.0.1", free_port())])
        r = self.ask("good.example", 1, port=f2.port)
        self.assertEqual(r["rcode"], 2)
        self.assertGreaterEqual(f2.stats["errors"], 1)

    # ---- robustness
    def test_malformed_ignored(self):
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.settimeout(0.5)
            for junk in (b"", b"\x00", os.urandom(11), b"\x12\x34\x01\x00\x00\x01\x00\x00\x00\x00\x00\x00\xc0\x0c",
                         b"\x12\x34\x01\x00\x00\x01\x00\x00\x00\x00\x00\x00\x3fabc", os.urandom(300)):
                s.sendto(junk, ("127.0.0.1", self.f.port))
        time.sleep(0.2)
        self.assertEqual(self.ask("cdn.badsite.com")["answers"], [(1, 60, b"\0" * 4)])
        self.assertTrue(self.f.healthy())

    def test_tcp_queries_with_length_prefix(self):
        with socket.create_connection(("127.0.0.1", self.f.port), timeout=3) as c:
            for name, want in (("x.badsite.com", b"\0" * 4), ("good.example", bytes([1, 2, 3, 4]))):
                raw = build_query(name, 1)
                c.sendall(struct.pack("!H", len(raw)) + raw)
                n = struct.unpack("!H", dfm._recv_exact(c, 2))[0]
                r = parse_reply(dfm._recv_exact(c, n))
                self.assertEqual(r["answers"][0][2], want)

    def test_healthy_and_stop(self):
        self.assertTrue(self.f.healthy())
        self.f.stop()
        self.assertFalse(self.f.healthy())

    def test_bind_conflict_raises(self):
        g = dfm.DnsFilter("127.0.0.1", self.f.port, upstreams=["127.0.0.1:1"], log=lambda m: None)
        with self.assertRaises(OSError):
            g.start()


if __name__ == "__main__":
    unittest.main()

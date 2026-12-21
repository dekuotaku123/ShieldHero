"""ShieldHero local filtering DNS forwarder (standard library only).

Listens on 127.0.0.1:5399 (UDP + TCP). Names on the blocklist, and every subdomain of
them, get 0.0.0.0 / :: (or an empty NOERROR for other types). Everything else goes to
Cloudflare Family (1.1.1.3 / 1.0.0.3). `use-application-dns.net` always gets NXDOMAIN,
which tells Firefox to switch its own DNS-over-HTTPS off.

No query names are ever logged or written to disk: only counters are kept.
"""
import collections
import os
import socket
import struct
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor

CANARY = "use-application-dns.net"

QTYPE_A, QTYPE_AAAA, QTYPE_SOA, QTYPE_SVCB, QTYPE_HTTPS = 1, 28, 6, 64, 65
RCODE_OK, RCODE_FORMERR, RCODE_SERVFAIL, RCODE_NXDOMAIN, RCODE_NOTIMP = 0, 1, 2, 3, 4
BLOCK_TTL = 60
CACHE_MAX = 5000
CACHE_MIN_TTL = 30
CACHE_MAX_TTL = 3600
SO_MARK = 36  # Linux <asm-generic/socket.h>
TCP_IDLE_TIMEOUT = 10.0
MAX_UDP_PENDING = 256      # queries queued or running at once; more are dropped
UDP_WORKERS = 32
TCP_WORKERS = 16           # concurrent TCP client connections


class DnsError(Exception):
    """Malformed DNS packet."""


# ---------------------------------------------------------------- wire format

def read_name(pkt, off):
    """Read a (possibly compressed) name at off. Returns (name_lower_without_dot, next_off)."""
    labels = []
    end = None
    jumps = 0
    total = 0
    n = len(pkt)
    while True:
        if off >= n:
            raise DnsError("name runs past end")
        ln = pkt[off]
        if ln & 0xC0 == 0xC0:
            if off + 1 >= n:
                raise DnsError("bad pointer")
            ptr = ((ln & 0x3F) << 8) | pkt[off + 1]
            if end is None:
                end = off + 2
            jumps += 1
            if jumps > 32 or ptr >= n:
                raise DnsError("pointer loop")
            off = ptr
            continue
        if ln & 0xC0:
            raise DnsError("bad label type")
        off += 1
        if ln == 0:
            break
        if off + ln > n:
            raise DnsError("label runs past end")
        total += ln + 1
        if total > 255:
            raise DnsError("name too long")
        labels.append(pkt[off:off + ln].decode("latin-1"))
        off += ln
    return ".".join(labels).lower(), (end if end is not None else off)


def encode_name(name):
    out = bytearray()
    for label in name.strip(".").split("."):
        if not label:
            continue
        b = label.encode("latin-1", "replace")
        if len(b) > 63:
            raise DnsError("label too long")
        out.append(len(b))
        out += b
    out.append(0)
    return bytes(out)


class Query:
    __slots__ = ("raw", "qid", "flags", "name", "qtype", "qclass", "qend")

    def __init__(self, raw):
        if len(raw) < 12:
            raise DnsError("short header")
        self.raw = raw
        self.qid, self.flags, qd, _an, _ns, _ar = struct.unpack("!HHHHHH", raw[:12])
        if qd < 1:
            raise DnsError("no question")
        self.name, off = read_name(raw, 12)
        if off + 4 > len(raw):
            raise DnsError("short question")
        self.qtype, self.qclass = struct.unpack("!HH", raw[off:off + 4])
        self.qend = off + 4

    @property
    def is_response(self):
        return bool(self.flags & 0x8000)

    @property
    def opcode(self):
        return (self.flags >> 11) & 0xF

    def key(self):
        return (self.name, self.qtype, self.qclass)


def make_reply(q, rcode=RCODE_OK, answers=()):
    """Build a reply to q. answers: list of (rtype, rdata)."""
    flags = 0x8000 | (q.flags & 0x7800) | (q.flags & 0x0100) | 0x0080 | (rcode & 0xF)
    out = bytearray(struct.pack("!HHHHHH", q.qid, flags, 1, len(answers), 0, 0))
    out += encode_name(q.name) + struct.pack("!HH", q.qtype, q.qclass)
    for rtype, rdata in answers:
        out += b"\xc0\x0c" + struct.pack("!HHIH", rtype, q.qclass, BLOCK_TTL, len(rdata)) + rdata
    return bytes(out)


def _skip_rr(pkt, off):
    _, off = read_name(pkt, off)
    if off + 10 > len(pkt):
        raise DnsError("short rr")
    rtype, _rclass, ttl, rdlen = struct.unpack("!HHIH", pkt[off:off + 10])
    rdata_off = off + 10
    if rdata_off + rdlen > len(pkt):
        raise DnsError("short rdata")
    return rtype, ttl, rdata_off, rdlen, rdata_off + rdlen


def reply_ttl(pkt):
    """Cache lifetime for an upstream reply (clamped), or None if it must not be cached."""
    if len(pkt) < 12:
        return None
    _id, flags, qd, an, ns, _ar = struct.unpack("!HHHHHH", pkt[:12])
    rcode = flags & 0xF
    if flags & 0x0200 or rcode not in (RCODE_OK, RCODE_NXDOMAIN):
        return None
    try:
        off = 12
        for _ in range(qd):
            _, off = read_name(pkt, off)
            off += 4
        ttl = None
        for _ in range(an):
            _t, rr_ttl, _ro, _rl, off = _skip_rr(pkt, off)
            ttl = rr_ttl if ttl is None else min(ttl, rr_ttl)
        if ttl is None:
            for _ in range(ns):
                rtype, rr_ttl, rdo, rdl, off = _skip_rr(pkt, off)
                if rtype == QTYPE_SOA and rdl >= 20:
                    minimum = struct.unpack("!I", pkt[rdo + rdl - 4:rdo + rdl])[0]
                    ttl = min(rr_ttl, minimum)
                    break
        if ttl is None:
            ttl = BLOCK_TTL
    except DnsError:
        return None
    return max(CACHE_MIN_TTL, min(CACHE_MAX_TTL, ttl))


def _parse_upstream(u):
    if isinstance(u, (tuple, list)):
        return (str(u[0]), int(u[1]))
    u = str(u).strip()
    if u.startswith("["):  # [v6]:port
        host, _, rest = u[1:].partition("]")
        return (host, int(rest[1:]) if rest.startswith(":") else 53)
    if u.count(":") == 1:
        host, port = u.split(":")
        return (host, int(port))
    return (u, 53)


def _recv_exact(sock, n):
    buf = bytearray()
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise ConnectionError("closed")
        buf += chunk
    return bytes(buf)


def _same_question(q, pkt):
    try:
        r = Query(pkt)
    except DnsError:
        return False
    return r.is_response and r.qid == q.qid and r.key() == q.key()


# ---------------------------------------------------------------- server

class DnsFilter:
    def __init__(self, listen_host="127.0.0.1", port=5399, upstreams=("1.1.1.3", "1.0.0.3"),
                 mark=0x5348, log=print, timeout=2.0):
        self.listen_host = listen_host
        self.port = port
        self.upstreams = [_parse_upstream(u) for u in upstreams]
        self.mark = mark
        self.log = log
        self.timeout = timeout
        self.stats = {"queries": 0, "blocked": 0, "forwarded": 0, "cache_hits": 0, "errors": 0}
        self._stats_lock = threading.Lock()
        self._blocked = frozenset()
        self._cache = collections.OrderedDict()
        self._cache_lock = threading.Lock()
        self._stop = threading.Event()
        self._udp = self._tcp = None
        self._threads = []
        self._udp_pool = self._tcp_pool = None
        self._udp_slots = threading.BoundedSemaphore(MAX_UDP_PENDING)
        self._tcp_slots = threading.BoundedSemaphore(TCP_WORKERS)
        self._mark_ok = sys.platform.startswith("linux") and bool(mark)

    # ---- blocklist
    @staticmethod
    def _norm(name):
        name = str(name).strip().lower()
        if name.startswith("*."):
            name = name[2:]
        return name.strip(".")

    def set_blocklist(self, domains):
        new = set()
        for d in domains:
            d = self._norm(d)
            if d and not d.startswith("#") and " " not in d:
                new.add(d)
        self._blocked = frozenset(new)  # atomic reference swap

    def is_blocked(self, name):
        name = self._norm(name)
        if not name:
            return False
        if name == CANARY or name.endswith("." + CANARY):
            return True
        blocked = self._blocked
        while True:
            if name in blocked:
                return True
            dot = name.find(".")
            if dot < 0:
                return False
            name = name[dot + 1:]

    # ---- counters
    def _count(self, key):
        with self._stats_lock:
            self.stats[key] = self.stats.get(key, 0) + 1

    # ---- query handling
    def handle(self, raw, via_tcp=False):
        """Answer one raw query. Returns reply bytes or None (drop)."""
        try:
            q = Query(raw)
        except DnsError:
            return None
        if q.is_response:
            return None
        self._count("queries")
        try:
            if q.opcode != 0:
                return make_reply(q, RCODE_NOTIMP)
            if q.name == CANARY or q.name.endswith("." + CANARY):
                self._count("blocked")
                return make_reply(q, RCODE_NXDOMAIN)
            if self.is_blocked(q.name):
                self._count("blocked")
                if q.qtype == QTYPE_A:
                    return make_reply(q, answers=[(QTYPE_A, b"\0" * 4)])
                if q.qtype == QTYPE_AAAA:
                    return make_reply(q, answers=[(QTYPE_AAAA, b"\0" * 16)])
                return make_reply(q)  # HTTPS / SVCB / anything else: empty NOERROR
            cached = self._cache_get(q)
            if cached is not None:
                self._count("cache_hits")
                return cached
            reply = self._forward(q, raw)
            if reply is None:
                self._count("errors")
                return make_reply(q, RCODE_SERVFAIL)
            self._count("forwarded")
            self._cache_put(q, reply)
            return reply
        except Exception as e:  # never let one query kill a worker
            self._count("errors")
            try:
                self.log("dnsfilter: query error: %s" % type(e).__name__)
                return make_reply(q, RCODE_SERVFAIL)
            except Exception:
                return None

    # ---- cache
    def _cache_get(self, q):
        key = q.key()
        now = time.monotonic()
        with self._cache_lock:
            item = self._cache.get(key)
            if item is None:
                return None
            expires, reply, qend = item
            if expires <= now:
                del self._cache[key]
                return None
            self._cache.move_to_end(key)
        # new transaction id + the client's own question bytes (keeps 0x20 case randomisation)
        if q.qend == qend:
            return struct.pack("!H", q.qid) + reply[2:12] + q.raw[12:q.qend] + reply[qend:]
        return struct.pack("!H", q.qid) + reply[2:]

    def _cache_put(self, q, reply):
        ttl = reply_ttl(reply)
        if ttl is None:
            return
        try:
            qend = Query(reply).qend
        except DnsError:
            return
        with self._cache_lock:
            self._cache[q.key()] = (time.monotonic() + ttl, reply, qend)
            self._cache.move_to_end(q.key())
            while len(self._cache) > CACHE_MAX:
                self._cache.popitem(last=False)

    # ---- upstream
    def _upstream_socket(self, addr, kind):
        family = socket.AF_INET6 if ":" in addr[0] else socket.AF_INET
        s = socket.socket(family, kind)
        if self._mark_ok:
            try:
                s.setsockopt(socket.SOL_SOCKET, SO_MARK, self.mark)
            except OSError:  # not root / no CAP_NET_ADMIN: skip silently
                self._mark_ok = False
        s.settimeout(self.timeout)
        return s

    def _udp_ask(self, addr, q, raw):
        with self._upstream_socket(addr, socket.SOCK_DGRAM) as s:
            s.connect(addr)
            s.send(raw)
            deadline = time.monotonic() + self.timeout
            while True:
                left = deadline - time.monotonic()
                if left <= 0:
                    raise socket.timeout()
                s.settimeout(left)
                pkt = s.recv(65535)
                if _same_question(q, pkt):
                    return pkt

    def _tcp_ask(self, addr, q, raw):
        with self._upstream_socket(addr, socket.SOCK_STREAM) as s:
            s.connect(addr)
            s.sendall(struct.pack("!H", len(raw)) + raw)
            n = struct.unpack("!H", _recv_exact(s, 2))[0]
            pkt = _recv_exact(s, n)
            if not _same_question(q, pkt):
                raise DnsError("mismatched tcp reply")
            return pkt

    def _forward(self, q, raw):
        for addr in self.upstreams:
            try:
                reply = self._udp_ask(addr, q, raw)
            except (OSError, DnsError):
                continue
            if struct.unpack("!H", reply[2:4])[0] & 0x0200:  # truncated: retry over TCP
                try:
                    return self._tcp_ask(addr, q, raw)
                except (OSError, DnsError):
                    continue
            return reply
        return None

    # ---- listeners
    def start(self):
        if self._threads:
            return
        self._stop.clear()
        family = socket.AF_INET6 if ":" in self.listen_host else socket.AF_INET
        udp = socket.socket(family, socket.SOCK_DGRAM)
        tcp = socket.socket(family, socket.SOCK_STREAM)
        try:
            if os.name != "nt":
                tcp.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            udp.bind((self.listen_host, self.port))
            self.port = udp.getsockname()[1]  # in case port 0 was asked for
            tcp.bind((self.listen_host, self.port))
            tcp.listen(64)
        except OSError:
            udp.close()
            tcp.close()
            raise
        udp.settimeout(0.5)
        tcp.settimeout(0.5)
        self._udp, self._tcp = udp, tcp
        self._udp_pool = ThreadPoolExecutor(UDP_WORKERS, thread_name_prefix="dnsfilter-udp")
        self._tcp_pool = ThreadPoolExecutor(TCP_WORKERS, thread_name_prefix="dnsfilter-tcp")
        self._threads = [threading.Thread(target=self._udp_loop, name="dnsfilter-udp-listen", daemon=True),
                         threading.Thread(target=self._tcp_loop, name="dnsfilter-tcp-listen", daemon=True)]
        for t in self._threads:
            t.start()
        self.log("dnsfilter: listening on %s:%d (udp+tcp), upstreams %s" % (
            self.listen_host, self.port, ", ".join("%s:%d" % a for a in self.upstreams)))

    def stop(self):
        if not self._threads:
            return
        self._stop.set()
        for s in (self._udp, self._tcp):
            try:
                s.close()
            except OSError:
                pass
        for t in self._threads:
            t.join(2)
        for p in (self._udp_pool, self._tcp_pool):
            p.shutdown(wait=False)
        self._threads = []
        self.log("dnsfilter: stopped")

    def _udp_loop(self):
        sock = self._udp
        while not self._stop.is_set():
            try:
                data, addr = sock.recvfrom(65535)
            except socket.timeout:
                continue
            except OSError:
                if self._stop.is_set():
                    return
                continue  # e.g. Windows ICMP port-unreachable reset; keep going
            if not self._udp_slots.acquire(blocking=False):
                self._count("errors")  # flood: drop
                continue
            try:
                self._udp_pool.submit(self._udp_work, sock, data, addr)
            except RuntimeError:
                self._udp_slots.release()
                return

    def _udp_work(self, sock, data, addr):
        try:
            reply = self.handle(data)
            if reply is not None:
                try:
                    sock.sendto(reply, addr)
                except OSError:
                    pass
        finally:
            self._udp_slots.release()

    def _tcp_loop(self):
        sock = self._tcp
        while not self._stop.is_set():
            try:
                conn, _addr = sock.accept()
            except socket.timeout:
                continue
            except OSError:
                if self._stop.is_set():
                    return
                time.sleep(0.05)
                continue
            if not self._tcp_slots.acquire(blocking=False):
                conn.close()
                continue
            try:
                self._tcp_pool.submit(self._tcp_conn, conn)
            except RuntimeError:
                self._tcp_slots.release()
                conn.close()
                return

    def _tcp_conn(self, conn):
        try:
            conn.settimeout(TCP_IDLE_TIMEOUT)
            while not self._stop.is_set():
                try:
                    n = struct.unpack("!H", _recv_exact(conn, 2))[0]
                    data = _recv_exact(conn, n)
                except (OSError, ConnectionError):
                    return
                reply = self.handle(data, via_tcp=True)
                if reply is None:
                    return  # malformed: close the connection
                try:
                    conn.sendall(struct.pack("!H", len(reply)) + reply)
                except OSError:
                    return
        finally:
            try:
                conn.close()
            except OSError:
                pass
            self._tcp_slots.release()

    # ---- health
    def healthy(self):
        if not self._threads or not all(t.is_alive() for t in self._threads):
            return False
        host = self.listen_host
        if host in ("0.0.0.0", ""):
            host = "127.0.0.1"
        elif host == "::":
            host = "::1"
        qid = int.from_bytes(os.urandom(2), "big")
        pkt = struct.pack("!HHHHHH", qid, 0x0100, 1, 0, 0, 0) + encode_name(CANARY) + struct.pack("!HH", QTYPE_A, 1)
        family = socket.AF_INET6 if ":" in host else socket.AF_INET
        try:
            with socket.socket(family, socket.SOCK_DGRAM) as s:
                s.settimeout(1.0)
                s.connect((host, self.port))
                s.send(pkt)
                reply = s.recv(512)
            return len(reply) >= 12 and struct.unpack("!H", reply[:2])[0] == qid and \
                (struct.unpack("!H", reply[2:4])[0] & 0xF) == RCODE_NXDOMAIN
        except OSError:
            return False

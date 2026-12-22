"""Shared GitHub lists for ShieldHero Linux (the same lists PC and Android follow).

  * blocklist.txt: one domain per line (covers subdomains); applies as soon as it is fetched and is
    merged with your own sites everywhere they work (DNS filter, hosts file, browser policies, extension).
    Removing a line unblocks it at the next check.
  * whitelist.txt: one host/path per line (e.g. reddit.com/r/EarthPorn; covers www./old./new./np./m.
    and every path under it). "Name only": exempt from word/keyword rules on the address, title and
    page text, never from domain lists or DNS filtering. A new line counts only 24 h after it was first
    seen, timed by GitHub's HTTP Date header (never this computer's clock). The built-in copy
    (data/whitelist-builtin.txt) counts at once. Lines on or under a built-in adult domain are ignored.

Checked every 3 h with a conditional GET; on failure the last good lists are kept and it retries in
15 min. Files over 512 KB or 5,000 lines are ignored. Standard library only.
"""
import json
import os
import re
import threading
import time
import urllib.error
import urllib.request
from email.utils import parsedate_to_datetime

BASE_URL = "https://raw.githubusercontent.com/dekuotaku123/ShieldHero/main/lists/"
CHECK_EVERY_MS = 3 * 3600 * 1000
RETRY_MS = 15 * 60 * 1000
WAIT_MS = 24 * 3600 * 1000
CHECK_NOW_MIN_MS = 60 * 1000
MAX_BYTES = 512 * 1024
MAX_LINES = 5000
TIMEOUT_S = 15
REPO_PAGE = "github.com/dekuotaku123/ShieldHero/tree/main/lists"

HOST_RE = re.compile(r"^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$")
WHITE_SUBDOMAINS = ("www.", "old.", "new.", "np.", "m.")


def parse_lines(text):
    """Entry lines of a list file, or None when it is too big to be a list."""
    if text is None or len(text.encode("utf-8")) > MAX_BYTES:
        return None
    lines = [l.strip() for l in text.split("\n")]
    lines = [l for l in lines if l and not l.startswith("#")]
    return None if len(lines) > MAX_LINES else lines


def _strip_url(line):
    s = line.strip().lower()
    hash_at = s.find(" #")
    if hash_at >= 0:
        s = s[:hash_at].strip()
    s = re.sub(r"^[a-z]+://", "", s)
    s = re.split(r"[?#]", s, maxsplit=1)[0]
    return s.rstrip("/")


def normalize_domain(line):
    """example.com from "https://www.example.com/x", or None."""
    s = _strip_url(line).split("/", 1)[0]
    if s.startswith("www."):
        s = s[4:]
    return s if HOST_RE.match(s) else None


def normalize_white(line):
    """"reddit.com/r/earthporn" from "https://www.reddit.com/r/EarthPorn/", or None."""
    if line is None:
        return None
    s = _strip_url(line)
    host, slash, path = s.partition("/")
    path = slash + path
    for sub in WHITE_SUBDOMAINS:
        if host.startswith(sub):
            host = host[len(sub):]
            break
    if not HOST_RE.match(host) or ".." in path or "*" in path:
        return None
    return host + path


def server_time_ms(date_header):
    """GitHub's clock from an HTTP Date header, in Unix ms (0 when missing or unreadable)."""
    if not date_header:
        return 0
    try:
        return int(parsedate_to_datetime(date_header).timestamp() * 1000)
    except (TypeError, ValueError, IndexError):
        return 0


def download(file, etag):
    """Conditional GET. Returns (text or None if unchanged, etag, GitHub time ms). Raises on failure."""
    req = urllib.request.Request(BASE_URL + file, headers={"User-Agent": "ShieldHero-Linux"})
    if etag:
        req.add_header("If-None-Match", etag)
    try:
        with urllib.request.urlopen(req, timeout=TIMEOUT_S) as res:
            length = res.headers.get("Content-Length")
            if length and length.isdigit() and int(length) > MAX_BYTES:
                raise ValueError(file + " is too big")
            data = res.read(MAX_BYTES + 1)
            if len(data) > MAX_BYTES:
                raise ValueError(file + " is too big")
            return data.decode("utf-8", "replace"), res.headers.get("ETag"), server_time_ms(res.headers.get("Date"))
    except urllib.error.HTTPError as e:
        if e.code == 304:
            return None, etag, server_time_ms(e.headers.get("Date"))
        raise


class ListSync:
    def __init__(self, data_dir, built_in_white, adult_domains, log=print):
        self.path = os.path.join(data_dir, "shared-lists.json") if data_dir else None
        self.adult = {d.strip().lower() for d in adult_domains if d.strip()}
        self.built_in_white = {w for w in (normalize_white(x) for x in built_in_white) if w and not self.is_adult(w)}
        self.log = log
        self.fetcher = download          # tests replace this
        self.changed = None              # called after a check changed what is blocked or allowed
        self._lock = threading.RLock()
        self._running = threading.Lock()
        self.state = self._load()

    @staticmethod
    def _empty():
        return {"blockEtag": None, "whiteEtag": None, "block": [], "white": [], "firstSeen": {},
                "serverTime": 0, "lastCheck": 0, "lastSuccess": 0, "lastError": None}

    # ---- what the rest of ShieldHero uses -------------------------------------------------------------

    def blocked(self):
        with self._lock:
            return list(self.state["block"])

    def _matured(self, w):
        if w in self.built_in_white:
            return True
        seen = self.state["firstSeen"].get(w)
        return seen is not None and self.state["serverTime"] - seen >= WAIT_MS

    def allow_paths(self):
        """Whitelisted pages in effect: the built-in ones plus GitHub lines whose 24 h wait is over."""
        with self._lock:
            return sorted(self.built_in_white | {w for w in self.state["white"] if self._matured(w)})

    def status(self):
        with self._lock:
            st = self.state
            waiting = [w for w in st["white"] if not self._matured(w)]
            lefts = [st["firstSeen"][w] + WAIT_MS - st["serverTime"] for w in waiting if w in st["firstSeen"]]
            return {"blocked": len(st["block"]), "allowed": len(self.allow_paths()), "waiting": len(waiting),
                    "nextActiveInMs": min(lefts) if lefts else 0, "lastCheck": st["lastCheck"],
                    "lastSuccess": st["lastSuccess"], "error": st["lastError"], "repo": REPO_PAGE}

    def is_adult(self, entry):
        host = entry.split("/", 1)[0]
        while "." in host:
            if host in self.adult:
                return True
            host = host.split(".", 1)[1]
        return False

    # ---- checking ----------------------------------------------------------------------------------------

    def maybe_check(self, now_ms, force=False):
        """Starts a check in the background when one is due (or forced). Returns False if it was refused."""
        with self._lock:
            since = now_ms - self.state["lastCheck"]
            if force:
                if since < CHECK_NOW_MIN_MS:     # "Check now" at most once a minute
                    return False
            elif since < (RETRY_MS if self.state["lastError"] else CHECK_EVERY_MS):
                return True
        if not self._running.acquire(blocking=False):
            return True

        def work():
            try:
                if self.check_now(now_ms) and self.changed:
                    self.changed()
            except Exception as e:   # never let the checker take the service down
                self.log("Shared lists: %s" % e)
            finally:
                self._running.release()
        threading.Thread(target=work, name="lists", daemon=True).start()
        return True

    def check_now(self, now_ms):
        with self._lock:
            self.state["lastCheck"] = now_ms
            block_etag, white_etag = self.state["blockEtag"], self.state["whiteEtag"]
        try:
            b = self.fetcher("blocklist.txt", block_etag)
            w = self.fetcher("whitelist.txt", white_etag)
            changed = self.apply(b[0], b[1], w[0], w[1], max(b[2], w[2]))
            with self._lock:
                self.state["lastSuccess"], self.state["lastError"] = now_ms, None
            self._save()
            return changed
        except Exception as e:
            with self._lock:
                self.state["lastError"] = str(e) or e.__class__.__name__
            self._save()
            self.log("Shared lists: could not check GitHub (%s); keeping the last lists" % (str(e) or e.__class__.__name__))
            return False

    def apply(self, block_text, block_etag, white_text, white_etag, server_time):
        """Applies downloaded text (None = unchanged). server_time is GitHub's clock in ms (0 = unknown)."""
        with self._lock:
            st = self.state
            before = (tuple(st["block"]), tuple(self.allow_paths()))
            if block_text is not None:
                lines = parse_lines(block_text)
                if lines is not None:
                    st["block"] = list(dict.fromkeys(d for d in map(normalize_domain, lines) if d))
                    st["blockEtag"] = block_etag
            if white_text is not None:
                lines = parse_lines(white_text)
                if lines is not None:
                    st["white"] = list(dict.fromkeys(w for w in map(normalize_white, lines) if w and not self.is_adult(w)))
                    st["whiteEtag"] = white_etag
            if server_time > 0:
                st["serverTime"] = max(st["serverTime"], server_time)
                for w in st["white"]:
                    st["firstSeen"].setdefault(w, server_time)
            # A line taken off the list loses its place: adding it again waits another 24 hours.
            for gone in [k for k in st["firstSeen"] if k not in st["white"]]:
                del st["firstSeen"][gone]
            after = (tuple(st["block"]), tuple(self.allow_paths()))
            if before != after:
                self.log("Shared lists updated: %d blocked, %d whitelisted" % (len(st["block"]), len(after[1])))
            return before != after

    # ---- state on disk -------------------------------------------------------------------------------------

    def _load(self):
        st = self._empty()
        try:
            with open(self.path, encoding="utf-8") as f:
                data = json.load(f)
            if isinstance(data, dict):
                for k in st:
                    if k in data and data[k] is not None:
                        st[k] = data[k]
        except (OSError, ValueError, TypeError):
            pass
        return st

    def _save(self):
        if not self.path:
            return
        try:
            with self._lock:
                text = json.dumps(self.state)
            os.makedirs(os.path.dirname(self.path), exist_ok=True)
            tmp = self.path + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                f.write(text)
            os.replace(tmp, self.path)
        except OSError:
            pass

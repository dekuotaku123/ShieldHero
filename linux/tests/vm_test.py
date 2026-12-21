#!/usr/bin/env python3
"""End-to-end test for ShieldHero Linux. It INSTALLS ShieldHero, checks it, turns it off with the challenge
and uninstalls it. Run it only in a throwaway VM, as root:  sudo python3 tests/vm_test.py [results-file]"""
import json, os, random, shutil, socket, struct, subprocess, sys, time, urllib.request, urllib.error

SRC = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = sys.argv[1] if len(sys.argv) > 1 else None
results, lines = [], []


def say(msg):
    print(msg, flush=True)
    lines.append(msg)


def check(name, ok, detail=""):
    results.append(bool(ok))
    say("%s  %s%s" % ("PASS" if ok else "FAIL", name, ("  [%s]" % detail) if detail else ""))


def sh(cmd, timeout=120):
    p = subprocess.run(cmd, shell=True, capture_output=True, text=True, timeout=timeout)
    return p.returncode, (p.stdout + p.stderr).strip()


def dns_a(server, name, timeout=4):
    """Plain UDP DNS A query; returns the list of answer IPs (or raises)."""
    tid = random.randint(0, 65535)
    q = struct.pack(">HHHHHH", tid, 0x0100, 1, 0, 0, 0)
    q += b"".join(bytes([len(p)]) + p.encode() for p in name.split(".")) + b"\0" + struct.pack(">HH", 1, 1)
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.settimeout(timeout)
    try:
        s.sendto(q, (server, 53))
        data = s.recv(2048)
    finally:
        s.close()
    an = struct.unpack(">H", data[6:8])[0]
    i = 12
    while data[i]:
        i += data[i] + 1
    i += 5
    ips = []
    for _ in range(an):
        i += 2 if data[i] & 0xC0 == 0xC0 else (data.index(b"\0", i) + 1 - i)
        rtype, _, _, rdlen = struct.unpack(">HHIH", data[i:i + 10])
        i += 10
        if rtype == 1:
            ips.append(socket.inet_ntoa(data[i:i + 4]))
        i += rdlen
    return ips


def api(path, body=None, token=None, host="127.0.0.1:47613"):
    req = urllib.request.Request("http://127.0.0.1:47613" + path, method="POST" if body is not None else "GET",
                                 data=json.dumps(body).encode() if body is not None else None)
    req.add_header("Host", host)
    if token:
        req.add_header("X-Token", token)
    try:
        with urllib.request.urlopen(req, timeout=5) as r:
            return r.status, r.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()


def hosts_section():
    return "# >>> ShieldHero" in open("/etc/hosts").read()


def spawn_fake(path, extra_files=(), must_start=True):
    # A renamed copy of the Python binary (coreutils multi-call binaries refuse to run under another name).
    os.makedirs(os.path.dirname(path), exist_ok=True)
    shutil.copy(os.path.realpath(sys.executable), path)
    for f in extra_files:
        p = os.path.join(os.path.dirname(path), f)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        open(p, "w").close()
    p = subprocess.Popen([path, "-c", "import time; time.sleep(300)"])
    time.sleep(0.5)
    if must_start and p.poll() is not None:
        raise RuntimeError("fake program %s did not start" % path)
    return p


def main():
    if os.geteuid() != 0:
        sys.exit("Run as root, in a throwaway VM only.")
    say("== environment")
    for c in ("grep PRETTY_NAME /etc/os-release", "python3 --version", "nft --version", "systemctl --version | head -1",
              "resolvectl status 2>/dev/null | grep -m3 -i 'dns server'"):
        say("   " + sh(c)[1].replace("\n", " | "))
    original_hosts = open("/etc/hosts").read()

    say("== unit tests")
    code, out = sh("cd '%s' && python3 -m unittest discover -s tests 2>&1 | tail -4" % SRC)
    check("unit tests", "OK" in out, out.replace("\n", " | "))

    say("== before install")
    try:
        before = dns_a("8.8.8.8", "pornhub.com")
    except OSError as e:
        before = str(e)
    say("   pornhub.com via 8.8.8.8 before install: %s" % before)
    code, out = sh("python3 '%s/shieldhero/shieldhero.py' dry-run" % SRC)
    check("dry-run", code == 0 and "Hosts:" in out, out.splitlines()[0] if out else "")
    check("dry-run changed nothing", open("/etc/hosts").read() == original_hosts and
          sh("nft list table inet shieldhero")[0] != 0)

    say("== install")
    code, out = sh("sh '%s/install.sh'" % SRC, timeout=180)
    check("install.sh", code == 0, out.splitlines()[-1] if out else "")
    time.sleep(6)
    check("service active", sh("systemctl is-active shieldhero.service")[1] == "active")
    check("watchdog timer active", sh("systemctl is-active shieldhero-watchdog.timer")[1] == "active")
    code, out = sh("nft list table inet shieldhero")
    check("nft table loaded", code == 0 and "dnat" in out)

    say("== DNS lock")
    for server in ("8.8.8.8", "9.9.9.9", "10.0.2.3", "208.67.222.222"):
        try:
            ips = dns_a(server, "pornhub.com")
            check("adult site via %s is blocked" % server, ips and all(i == "0.0.0.0" for i in ips), ips)
        except OSError as e:
            check("adult site via %s is blocked" % server, False, e)
    try:
        ips = dns_a("8.8.8.8", "example.com")
        check("normal site still resolves", ips and "0.0.0.0" not in ips, ips)
    except OSError as e:
        check("normal site still resolves", False, e)
    code, out = sh("getent ahostsv4 pornhub.com | head -1")
    check("system resolver blocks adult site", out.startswith("0.0.0.0"), out)
    code, out = sh("getent ahostsv4 www.google.com | head -1")
    check("Google SafeSearch forced", out.startswith("216.239.38.120"), out)
    code, out = sh("getent ahostsv4 example.com | head -1")
    check("system resolver works for normal sites", out and not out.startswith("0.0.0.0"), out)
    s = socket.socket()
    s.settimeout(4)
    try:
        s.connect(("1.1.1.1", 853))
        check("DNS-over-TLS blocked", False, "connected")
    except OSError as e:
        check("DNS-over-TLS blocked", True, e)
    finally:
        s.close()

    say("== browser policies")
    for p in ("/etc/opt/chrome/policies/managed/shieldhero.json", "/etc/brave/policies/managed/shieldhero.json",
              "/etc/chromium/policies/managed/shieldhero.json", "/etc/firefox/policies/policies.json"):
        check("policy " + p, os.path.exists(p))

    say("== other browsers")
    t = "/var/tmp/shtest"
    shutil.rmtree(t, ignore_errors=True)
    electron = spawn_fake(t + "/app/myapp", ["chrome_100_percent.pak", "icudtl.dat", "resources/app.asar"])
    plain = spawn_fake(t + "/plain/tool")
    viv = spawn_fake(t + "/vivaldi/vivaldi-bin", must_start=False)
    fork = spawn_fake(t + "/fork/myfork", ["chrome_100_percent.pak", "icudtl.dat"], must_start=False)
    gecko = spawn_fake(t + "/tor/firefox.real2", ["libxul.so"], must_start=False)
    time.sleep(6)
    for name, p in (("vivaldi", viv), ("fork", fork), ("gecko", gecko)):
        say("   %s exit code: %s (-9 = closed by ShieldHero)" % (name, p.poll()))
    check("Vivaldi-like browser closed", viv.poll() == -9)
    check("unknown Chromium fork closed", fork.poll() == -9)
    check("Gecko fork (Tor-like) closed", gecko.poll() == -9)
    check("Electron app left running", electron.poll() is None)
    check("plain program left running", plain.poll() is None)
    for p in (viv, fork, gecko, electron, plain):
        if p.poll() is None:
            p.kill()
    shutil.rmtree(t, ignore_errors=True)

    say("== tamper protection")
    code, out = sh("systemctl stop shieldhero.service")
    check("systemctl stop refused", code != 0, out)
    check("still active", sh("systemctl is-active shieldhero.service")[1] == "active")
    code, out = sh("lsattr /opt/shieldhero/shieldhero/shieldhero.py")
    check("files immutable", out.split(" ")[0].find("i") >= 0, out)
    code, out = sh("rm -f /opt/shieldhero/shieldhero/shieldhero.py")
    check("cannot delete program", os.path.exists("/opt/shieldhero/shieldhero/shieldhero.py"))
    sh("systemctl kill -s KILL shieldhero.service")
    time.sleep(5)
    check("restarts after being killed", sh("systemctl is-active shieldhero.service")[1] == "active")
    with open("/etc/hosts") as f:
        h = f.read()
    with open("/etc/hosts", "w") as f:
        f.write(h.replace("0.0.0.0 pornhub.com\n", ""))
    sh("nft delete table inet shieldhero")
    time.sleep(18)
    check("hosts entry repaired", "0.0.0.0 pornhub.com\n" in open("/etc/hosts").read())
    check("nft table repaired", sh("nft list table inet shieldhero")[0] == 0)
    code, out = sh("sh /opt/shieldhero/uninstall.sh")
    check("uninstall refused while on", code != 0 and os.path.exists("/opt/shieldhero"), out.splitlines()[0] if out else "")

    say("== control page")
    token = open("/var/lib/shieldhero/ui-token").read().strip()
    check("no token -> 403", api("/api/status")[0] == 403)
    check("wrong Host -> 403", api("/api/status", token=token, host="evil.example:47613")[0] == 403)
    code, body = api("/api/status", token=token)
    st = json.loads(body) if code == 200 else {}
    check("status", code == 200 and st.get("active") and st.get("platform") == "linux", st.get("adapters"))
    check("page served", "ShieldHero" in api("/?t=" + token)[1])
    check("add site", api("/api/do/add", {"domain": "https://www.example-bad-site.com/x"}, token)[0] == 200)
    time.sleep(2)
    check("added site in hosts", "0.0.0.0 example-bad-site.com" in open("/etc/hosts").read())
    check("off without challenge refused", api("/api/do/off", {}, token)[0] == 400)
    ch = json.loads(api("/api/challenge", {}, token)[1])
    check("off with wrong text refused", api("/api/do/off", {"id": ch["id"], "answer": "nope"}, token)[0] == 400)
    check("off with typed text accepted", api("/api/do/off", {"id": ch["id"], "answer": ch["text"]}, token)[0] == 200)
    time.sleep(4)
    check("DNS lock removed", sh("nft list table inet shieldhero")[0] != 0)
    check("hosts section removed", not hosts_section())
    check("policies removed", not os.path.exists("/etc/brave/policies/managed/shieldhero.json"))
    check("files unlocked", "i" not in sh("lsattr /opt/shieldhero/shieldhero/shieldhero.py")[1].split(" ")[0])

    say("== uninstall")
    code, out = sh("sh /opt/shieldhero/uninstall.sh")
    check("uninstall.sh", code == 0, out.splitlines()[-1] if out else "")
    time.sleep(2)
    check("service gone", sh("systemctl is-active shieldhero.service")[1] != "active")
    check("files gone", not os.path.exists("/opt/shieldhero") and not os.path.exists("/var/lib/shieldhero")
          and not os.path.exists("/etc/systemd/system/shieldhero.service"))
    check("hosts file back to original", open("/etc/hosts").read() == original_hosts)
    try:
        ips = dns_a("8.8.8.8", "pornhub.com")
        check("DNS back to normal", "0.0.0.0" not in ips, ips)
    except OSError as e:
        check("DNS back to normal", False, e)

    say("== %d/%d passed" % (sum(results), len(results)))


if __name__ == "__main__":
    try:
        main()
    except Exception as e:
        import traceback
        say("CRASH " + traceback.format_exc())
    finally:
        if OUT:
            with open(OUT, "w") as f:
                f.write("\n".join(lines) + "\n")

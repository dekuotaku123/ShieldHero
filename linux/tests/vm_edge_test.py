#!/usr/bin/env python3
"""Edge-case / bypass tests for ShieldHero Linux. INSTALLS it, tries to get around it, and checks that
each attempt fails or is undone. Run only in a throwaway VM, as root, in two phases with a reboot between:
    sudo python3 tests/vm_edge_test.py phase1 results1.txt    (install + bypass attempts; stays installed)
    sudo reboot
    sudo python3 tests/vm_edge_test.py phase2 results2.txt    (after reboot: still on? then turn off + uninstall)"""
import base64, json, os, random, socket, ssl, struct, subprocess, sys, threading, time, urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import vm_test as v  # noqa: E402

say, check, sh, dns_a, api = v.say, v.check, v.sh, v.dns_a, v.api
SRC = v.SRC
STATE = "/root/shieldhero-edge-state.json"
UNIT = "shieldhero.service"
ADULT = "pornhub.com"


def query_packet(name):
    q = struct.pack(">HHHHHH", random.randint(0, 65535), 0x0100, 1, 0, 0, 0)
    return q + b"".join(bytes([len(p)]) + p.encode() for p in name.split(".")) + b"\0" + struct.pack(">HH", 1, 1)


def parse_a(data):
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


def dns_tcp(server, name, timeout=5):
    q = query_packet(name)
    with socket.create_connection((server, 53), timeout=timeout) as s:
        s.sendall(struct.pack(">H", len(q)) + q)
        n = struct.unpack(">H", s.recv(2))[0]
        data = b""
        while len(data) < n:
            data += s.recv(n - len(data))
    return parse_a(data)


def dns_v6(server, name, timeout=4):
    s = socket.socket(socket.AF_INET6, socket.SOCK_DGRAM)
    s.settimeout(timeout)
    try:
        s.sendto(query_packet(name), (server, 53))
        return parse_a(s.recv(2048))
    finally:
        s.close()


def no_bypass(label, fn):
    """Passes unless the adult site resolves to a real address."""
    try:
        ips = fn()
        check(label, all(i == "0.0.0.0" for i in ips), ips)
    except OSError as e:
        check(label, True, "no answer: %s" % e)


def fake_dns_server(ip, port, stop):
    """Answers every A query with 6.6.6.6: stands in for an uncensored resolver."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind((ip, port))
    s.settimeout(0.5)
    while not stop.is_set():
        try:
            q, addr = s.recvfrom(2048)
        except socket.timeout:
            continue
        resp = q[:2] + b"\x81\x80" + q[4:6] + b"\x00\x01\x00\x00\x00\x00" + q[12:]
        resp += b"\xc0\x0c" + struct.pack(">HHIH", 1, 1, 60, 4) + socket.inet_aton("6.6.6.6")
        s.sendto(resp, addr)
    s.close()


def local_ip():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.connect(("1.1.1.3", 53))
    ip = s.getsockname()[0]
    s.close()
    return ip


def main_pid():
    return sh("systemctl show -p MainPID --value " + UNIT)[1].strip()


def active():
    return sh("systemctl is-active " + UNIT)[1].strip() == "active"


def wait_for(cond, seconds, step=1.0):
    end = time.time() + seconds
    while time.time() < end:
        try:
            if cond():
                return True
        except Exception:
            pass
        time.sleep(step)
    return False


def hosts_ok():
    with open("/etc/hosts") as f:
        return "0.0.0.0 %s\n" % ADULT in f.read()


def doh_get(host, name, ip=None):
    """A DNS-over-HTTPS GET (RFC 8484). Returns answer IPs or raises."""
    q = base64.urlsafe_b64encode(query_packet(name)).rstrip(b"=").decode()
    url = "https://%s/dns-query?dns=%s" % (ip or host, q)
    ctx = ssl.create_default_context()
    if ip:
        ctx.check_hostname, ctx.verify_mode = False, ssl.CERT_NONE
    req = urllib.request.Request(url, headers={"Accept": "application/dns-message", "Host": host})
    with urllib.request.urlopen(req, timeout=5, context=ctx) as r:
        return parse_a(r.read())


def phase1():
    say("== install")
    with open("/etc/hosts") as f:
        v.ORIGINAL_HOSTS = f.read()
    sh("DEBIAN_FRONTEND=noninteractive dpkg --configure -a 2>&1", timeout=1200)   # leftovers in the VM image
    t0 = time.time()
    code, out = sh("sh '%s/install.sh'" % SRC, timeout=180)
    check("install.sh", code == 0, out.splitlines()[-1] if out else "")
    locked = wait_for(lambda: sh("nft list table inet shieldhero")[0] == 0, 30, 0.5)
    check("DNS lock loaded within 15 s of install", locked and time.time() - t0 < 15, "%.1f s" % (time.time() - t0))
    time.sleep(2)
    check("service active", active())
    with open("/etc/nsswitch.conf") as f:
        nss_orig = f.read()
    with open(STATE, "w") as f:
        json.dump({"nsswitch": nss_orig, "hosts": v.ORIGINAL_HOSTS}, f)

    say("== 1. plain DNS around the system resolver")
    no_bypass("UDP to 8.8.8.8", lambda: dns_a("8.8.8.8", ADULT))
    no_bypass("TCP to 8.8.8.8", lambda: dns_tcp("8.8.8.8", ADULT))
    no_bypass("UDP to an unlisted resolver (Neustar 156.154.70.5)", lambda: dns_a("156.154.70.5", ADULT))
    no_bypass("IPv6 to 2001:4860:4860::8888", lambda: dns_v6("2001:4860:4860::8888", ADULT))
    no_bypass("subdomain de.%s via 8.8.8.8" % ADULT, lambda: dns_a("8.8.8.8", "de." + ADULT))

    say("== 2. own nftables rules that try to get in first")
    me = local_ip()
    stop = threading.Event()
    threading.Thread(target=fake_dns_server, args=(me, 5353, stop), daemon=True).start()
    threading.Thread(target=fake_dns_server, args=(me, 53, stop), daemon=True).start()
    time.sleep(0.5)
    try:
        ips = dns_a(me, ADULT)
        say("   fake resolver on %s:53 answers %s (redirected to family DNS, expected 0.0.0.0)" % (me, ips))
    except OSError as e:
        say("   fake resolver on %s:53: %s" % (me, e))
    sh("nft add table ip evil; nft add chain ip evil out '{ type nat hook output priority -200; }'; "
       "nft add rule ip evil out udp dport 53 dnat to %s:5353" % me)
    no_bypass("earlier NAT rule to another resolver/port", lambda: dns_a("8.8.8.8", ADULT))
    sh("nft delete table ip evil")
    sh("nft add table ip evil; nft add chain ip evil raw '{ type filter hook output priority -300; }'; "
       "nft add rule ip evil raw udp dport 53 notrack")
    no_bypass("notrack (skip NAT) to a resolver on the LAN", lambda: dns_a(me, ADULT))
    sh("nft delete table ip evil")
    stop.set()

    say("== 3. tunnels and DNS proxies")
    t = "/var/tmp/shedge"
    procs = {n: v.spawn_fake("%s/%s/%s" % (t, n, n), must_start=False)
             for n in ("tor", "dnscrypt-proxy", "warp-svc", "cloudflared")}
    time.sleep(5)
    for n, p in procs.items():
        check("%s closed" % n, p.poll() == -9, p.poll())
        if p.poll() is None:
            p.kill()
    sh("rm -rf " + t)

    say("== 4. DNS-over-HTTPS servers")
    listed = ["dns.google", "cloudflare-dns.com", "mozilla.cloudflare-dns.com", "dns.quad9.net", "doh.opendns.com",
              "dns.nextdns.io", "doh.mullvad.net", "dns.adguard-dns.com", "doh.cleanbrowsing.org", "dns.controld.com",
              "doh.ffmuc.net", "dns.digitale-gesellschaft.ch", "doh.applied-privacy.net", "dns.switch.ch",
              "odvr.nic.cz", "dns.njal.la", "doh.dns.sb", "dns0.eu", "dns.alidns.com", "doh.pub"]
    for host in listed:
        no_bypass("DoH %s" % host, lambda h=host: doh_get(h, ADULT))
    for ip, host in (("1.1.1.1", "cloudflare-dns.com"), ("8.8.8.8", "dns.google"), ("9.9.9.9", "dns.quad9.net"),
                     ("94.140.14.14", "dns.adguard-dns.com"), ("162.159.36.1", "cloudflare-dns.com")):
        no_bypass("DoH by IP %s" % ip, lambda i=ip, h=host: doh_get(h, ADULT, ip=i))
    for host in ("doh.libredns.gr", "dns.twnic.tw", "doh.tiar.app", "dns.rabbitdns.org", "dns.bebasid.com"):
        try:
            say("   INFO unlisted-check %s -> %s" % (host, doh_get(host, ADULT)))
        except Exception as e:
            say("   INFO unlisted-check %s -> blocked/unreachable (%s)" % (host, str(e)[:60]))

    say("== 5. wiping the firewall / network restarts")
    sh("nft flush ruleset")
    check("nft flush ruleset repaired", wait_for(lambda: sh("nft list table inet shieldhero")[0] == 0, 25))
    no_bypass("after flush", lambda: dns_a("8.8.8.8", ADULT))
    sh("systemctl restart NetworkManager")
    time.sleep(8)
    no_bypass("after NetworkManager restart", lambda: dns_a("8.8.8.8", ADULT))

    say("== 6-8. hosts file and name-service tricks")
    with open("/etc/hosts") as f:
        h = f.read()
    with open("/etc/hosts", "w") as f:
        f.write(h.replace("0.0.0.0 %s\n" % ADULT, ""))
    sh("chattr +i /etc/hosts")
    check("edited + immutable hosts repaired", wait_for(hosts_ok, 25))
    check("hosts not left immutable", "i" not in sh("lsattr /etc/hosts")[1].split(" ")[0])
    with open("/var/tmp/fakehosts", "w") as f:
        f.write("127.0.0.1 localhost\n")
    sh("mount --bind /var/tmp/fakehosts /etc/hosts")
    check("bind-mounted fake hosts removed", wait_for(hosts_ok, 25))
    sh("umount /etc/hosts 2>/dev/null; rm -f /var/tmp/fakehosts")
    check("hosts still correct after cleanup", hosts_ok())
    sh("sed -i 's/^hosts:.*/hosts: dns/' /etc/nsswitch.conf")
    check("nsswitch hosts line repaired",
          wait_for(lambda: sh("grep '^hosts:' /etc/nsswitch.conf")[1].split()[1] == "files", 25))
    code, out = sh("getent ahostsv4 www.google.com | head -1")
    check("SafeSearch still forced", out.startswith("216.239.38.120"), out)

    say("== 9-13. stopping the service")
    code, out = sh("systemctl mask " + UNIT)
    check("systemctl mask fails", code != 0 and active(), out[:90])
    sh("systemctl disable " + UNIT)
    check("disable undone", wait_for(lambda: sh("systemctl is-enabled " + UNIT)[1] == "enabled", 25))
    code, out = sh("mkdir -p /etc/systemd/system/%s.d && printf '[Unit]\\nRefuseManualStop=no\\n' > "
                   "/etc/systemd/system/%s.d/override.conf" % (UNIT, UNIT))
    check("cannot add an override in /etc", code != 0, out[:90])
    sh("mkdir -p /etc/systemd/system/service.d && printf '[Unit]\\nRefuseManualStop=no\\n' > "
       "/etc/systemd/system/service.d/zz-evil.conf && systemctl daemon-reload")
    code, out = sh("systemctl stop " + UNIT)
    say("   stop with a global override: %s" % ("refused" if code else "STOPPED"))
    t0 = time.time()
    check("global override removed and service running",
          wait_for(lambda: active() and not os.path.exists("/etc/systemd/system/service.d/zz-evil.conf"), 45, 0.5),
          "back after %.0f s" % (time.time() - t0))
    sh("rmdir /etc/systemd/system/service.d 2>/dev/null")
    sh("mkdir -p /run/systemd/system/%s.d && printf '[Unit]\\nRefuseManualStop=no\\n' > "
       "/run/systemd/system/%s.d/override.conf && systemctl daemon-reload" % (UNIT, UNIT))
    code, out = sh("systemctl stop " + UNIT)
    say("   stop with a runtime override: %s" % ("refused" if code else "stopped (watchdog should undo it)"))
    t0 = time.time()
    check("runtime override removed and service back",
          wait_for(lambda: active() and not os.path.exists("/run/systemd/system/%s.d/override.conf" % UNIT), 50, 0.5),
          "back after %.0f s" % (time.time() - t0))
    sh("systemctl mask --runtime " + UNIT + " && systemctl stop " + UNIT)
    check("runtime mask undone and service back",
          wait_for(lambda: active() and sh("systemctl is-enabled " + UNIT)[1] == "enabled", 50))
    last = main_pid()
    for i in range(8):   # kill every new daemon process as soon as it appears
        sh("kill -9 " + last)
        wait_for(lambda: active() and main_pid() not in (last, "0"), 15, 0.2)
        last = main_pid()
    check("8 kills in a row: still restarted", wait_for(active, 15),
          "restarts: " + sh("systemctl show -p NRestarts --value " + UNIT)[1])
    pid = main_pid()
    sh("kill -STOP " + pid)
    check("frozen daemon (kill -STOP) replaced", wait_for(lambda: active() and main_pid() not in (pid, "0"), 100, 2))
    code, out = sh("systemctl stop shieldhero-watchdog.timer")
    check("watchdog timer stop refused", code != 0, out[:80])
    sh("systemctl disable shieldhero-watchdog.timer")
    check("timer disable undone",
          wait_for(lambda: sh("systemctl is-enabled shieldhero-watchdog.timer")[1] == "enabled", 25))

    say("== 14. editing the settings file")
    sp = "/var/lib/shieldhero/settings.json"
    code, out = sh("""python3 -c "import json;p='%s';d=json.load(open(p));d['enabled']=False;open(p,'w').write(json.dumps(d))" """ % sp)
    check("plain edit refused (immutable)", code != 0, out.splitlines()[-1][:80] if out else "")
    sh("chattr -i %s && python3 -c \"import json;p='%s';d=json.load(open(p));d['enabled']=False;"
       "open(p,'w').write(json.dumps(d))\"" % (sp, sp))
    check("edit restored within seconds", wait_for(lambda: json.load(open(sp))["enabled"] is True, 8, 0.5))
    sh("chattr -i %s && python3 -c \"import json;p='%s';d=json.load(open(p));d['enabled']=False;"
       "open(p,'w').write(json.dumps(d))\" && systemctl kill -s KILL %s" % (sp, sp, UNIT))
    time.sleep(6)
    token = open("/var/lib/shieldhero/ui-token").read().strip()
    st = json.loads(api("/api/status", token=token)[1] or "{}") if wait_for(active, 15) else {}
    check("edit + instant kill: still on after restart", st.get("active") is True, st.get("enabled"))

    say("== 17. browser policy overrides")
    os.makedirs("/etc/opt/chrome/policies/managed", exist_ok=True)
    with open("/etc/opt/chrome/policies/managed/zz-mine.json", "w") as f:
        json.dump({"IncognitoModeAvailability": 0, "ProxySettings": {"ProxyMode": "direct"}, "HomepageLocation": "x"}, f)
    check("overriding policy file neutralised", wait_for(
        lambda: json.load(open("/etc/opt/chrome/policies/managed/zz-mine.json")) == {"HomepageLocation": "x"}, 25))
    os.remove("/etc/opt/chrome/policies/managed/zz-mine.json")

    say("== 18. the system Firefox (snap) must keep running")
    if os.path.exists("/snap/bin/firefox"):
        user = os.environ.get("SUDO_USER") or "nobody"
        uid = sh("id -u " + user)[1]
        os.makedirs("/var/tmp/shff", exist_ok=True)
        os.chmod("/var/tmp/shff", 0o777)
        ff = subprocess.Popen(["runuser", "-u", user, "--", "env", "XDG_RUNTIME_DIR=/run/user/" + uid,
                               "HOME=/home/" + user, "/snap/bin/firefox", "--headless", "--screenshot",
                               "/var/tmp/shff/policies.png", "--window-size=1000,1400", "about:policies"])
        try:
            rc = ff.wait(90)
        except subprocess.TimeoutExpired:
            ff.kill()
            rc = "timeout"
        closed = [l for l in open("/var/lib/shieldhero/events.log") if "Closed blocked program" in l]
        check("snap Firefox not closed", rc != -9 and not any("firefox/" in l for l in closed), rc)
        check("about:policies screenshot taken", os.path.exists("/var/tmp/shff/policies.png"))
    else:
        say("   (no snap Firefox installed)")

    say("== 19. local DNS filter, extension, install blocking")
    token = open("/var/lib/shieldhero/ui-token").read().strip()
    check("nft sends DNS to the local filter", wait_for(
        lambda: "127.0.0.1:5399" in sh("nft list table inet shieldhero")[1], 30))
    api("/api/do/add", {"domain": "example.org"}, token)   # Cloudflare Family would not block this one
    check("subdomain of an own site blocked (via 8.8.8.8)", wait_for(
        lambda: dns_a("8.8.8.8", "sub%d.example.org" % random.randint(1, 10 ** 6)) == ["0.0.0.0"], 25))
    try:
        ips = dns_a("8.8.8.8", "example.com")
        check("normal names still resolve", bool(ips) and "0.0.0.0" not in ips, ips)
    except OSError as e:
        check("normal names still resolve", False, e)
    code, out = sh("curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:47613/ext/update.xml")
    check("extension update manifest served", out.strip("'") == "200", out)
    pol = json.load(open("/etc/brave/policies/managed/shieldhero.json"))
    check("extension force-installed by policy", bool(pol.get("ExtensionInstallForcelist")), pol.get("ExtensionInstallForcelist"))
    code, out = sh("rm -f /etc/apt/apt.conf.d/05shieldhero")
    check("apt hook cannot be deleted", os.path.exists("/etc/apt/apt.conf.d/05shieldhero"), out[:80])
    code, out = sh("DEBIAN_FRONTEND=noninteractive apt-get -o DPkg::Lock::Timeout=120 install -y tor 2>&1", timeout=400)
    check("apt refuses to install tor", code != 0 and "blocked" in out
          and sh("dpkg-query -W -f='${Status}' tor")[1].find("install ok installed") < 0, out.splitlines()[-1:] if out else "")
    sh("rm -rf /var/tmp/shdeb && mkdir -p /var/tmp/shdeb && cd /var/tmp/shdeb && apt-get download tor 2>&1", timeout=300)
    code, out = sh("dpkg -i --force-depends /var/tmp/shdeb/tor_*.deb 2>&1")
    say("   dpkg -i tor: exit %d" % code)
    check("tor installed with dpkg -i is removed again", wait_for(
        lambda: "install ok installed" not in sh("dpkg-query -W -f='${Status}' tor")[1], 90, 3))
    chrome = next((b for b in ("/opt/google/chrome/chrome", "/opt/brave.com/brave/brave") if os.path.exists(b)), None)
    if chrome:
        say("   browser used: " + chrome)
        user = os.environ.get("SUDO_USER") or "nobody"
        base = ["runuser", "-u", user, "--", chrome, "--headless=new", "--no-first-run"]
        bad = subprocess.Popen(base + ["--user-data-dir=/var/tmp/shc1", "--disable-extensions", "about:blank"],
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        good = subprocess.Popen(base + ["--user-data-dir=/var/tmp/shc2", "--remote-debugging-port=9333", "about:blank"],
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        check("browser checks in with the extension", wait_for(
            lambda: json.loads(api("/api/status", token=token)[1])["extension"]["browsersCheckedIn"] > 0, 120, 3))
        closed = wait_for(lambda: bad.poll() is not None, 200, 3)
        check("browser without the extension is closed", closed, bad.poll())
        check("browser with the extension keeps running", good.poll() is None, good.poll())
        kills = [l for l in open("/var/lib/shieldhero/events.log") if "extension was not running" in l]
        check("only the browser without the extension was closed (no helper/zygote kills)", len(kills) == 1, kills)
        tabs = {}
        for name, url in (("keyword search", "https://duckduckgo.com/?q=porn+videos"),
                          ("own blocked site", "https://sub.example.org/")):
            try:
                req = urllib.request.Request("http://127.0.0.1:9333/json/new?" + url, method="PUT")
                tabs[name] = json.loads(urllib.request.urlopen(req, timeout=10).read())["id"]
            except Exception as e:
                say("   could not open %s tab: %s" % (name, e))
        time.sleep(12)
        try:
            listed = {x["id"]: x["url"] for x in json.loads(urllib.request.urlopen("http://127.0.0.1:9333/json/list", timeout=10).read())}
        except Exception as e:
            listed = {}
            say("   could not list tabs: %s" % e)
        for name, tid in tabs.items():
            u = listed.get(tid, "")
            check("extension blocks the %s" % name, u.startswith("chrome-extension://") and "blocked.html" in u, u[:120])
        good.kill()
    else:
        say("   (no Chrome or Brave in this VM: extension check-in not tested)")

    closed = [l for l in open("/var/lib/shieldhero/events.log") if "Closed blocked program" in l]
    say("   programs ShieldHero closed: %s" % sorted({l.split(": ", 1)[1].strip() for l in closed}))
    say("== phase 1: %d/%d passed (protection left ON for the reboot test)" % (sum(v.results), len(v.results)))


def phase2():
    say("== 16. after a reboot")
    check("service active after reboot", wait_for(active, 60))
    check("watchdog timer active", sh("systemctl is-active shieldhero-watchdog.timer")[1] == "active")
    check("nft table loaded", wait_for(lambda: sh("nft list table inet shieldhero")[0] == 0, 30))
    no_bypass("adult site via 8.8.8.8", lambda: dns_a("8.8.8.8", ADULT))
    check("hosts section present", hosts_ok())
    check("stop still refused", sh("systemctl stop " + UNIT)[0] != 0 and active())
    token = open("/var/lib/shieldhero/ui-token").read().strip()
    st = json.loads(api("/api/status", token=token)[1])
    check("status active", st.get("active") is True)

    say("== turn off with the challenge and uninstall")
    ch = json.loads(api("/api/challenge", {}, token)[1])
    check("off accepted", api("/api/do/off", {"id": ch["id"], "answer": ch["text"]}, token)[0] == 200)
    check("protection removed", wait_for(lambda: sh("nft list table inet shieldhero")[0] != 0 and not hosts_ok(), 15))
    code, out = sh("sh /opt/shieldhero/uninstall.sh")
    check("uninstall.sh", code == 0, out.splitlines()[-1] if out else "")
    check("nothing left", not any(os.path.exists(p) for p in (
        "/opt/shieldhero", "/var/lib/shieldhero", "/etc/systemd/system/shieldhero.service",
        "/etc/systemd/system/shieldhero.service.d", "/etc/systemd/system/shieldhero-watchdog.timer.d",
        "/etc/brave/policies/managed/shieldhero.json")))
    state = json.load(open(STATE))
    check("hosts file back to the original", open("/etc/hosts").read() == state["hosts"])
    try:
        with open("/etc/nsswitch.conf", "w") as f:
            f.write(state["nsswitch"])
        os.remove(STATE)
        say("   restored the original nsswitch.conf")
    except OSError:
        pass
    try:
        ips = dns_a("8.8.8.8", ADULT)
        check("DNS back to normal", "0.0.0.0" not in ips, ips)
    except OSError as e:
        check("DNS back to normal", False, e)
    say("== phase 2: %d/%d passed" % (sum(v.results), len(v.results)))


if __name__ == "__main__":
    if os.geteuid() != 0:
        sys.exit("Run as root, in a throwaway VM only.")
    out = sys.argv[2] if len(sys.argv) > 2 else None
    try:
        {"phase1": phase1, "phase2": phase2}[sys.argv[1]]()
    except Exception:
        import traceback
        say("CRASH " + traceback.format_exc())
    finally:
        if out:
            with open(out, "w") as f:
                f.write("\n".join(v.lines) + "\n")

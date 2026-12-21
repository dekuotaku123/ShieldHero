using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Threading;
using Microsoft.Win32;

namespace ShieldHeroPC
{
    /// <summary>
    /// Real read/write tests against scratch targets: a copy of a hosts file, a throwaway HKCU registry
    /// key instead of HKLM policies, and fake browser programs that really get started and closed.
    /// Refuses to run unless every target points to a scratch location.
    /// </summary>
    public static class IntegrationTest
    {
        static int failed, passed;
        static void Check(bool ok, string name) { if (ok) { passed++; Console.WriteLine("ok    " + name); } else { failed++; Console.WriteLine("FAIL  " + name); } }

        public static int Run()
        {
            var hostsVar = Environment.GetEnvironmentVariable("SHIELDHERO_HOSTS");
            var root = Environment.GetEnvironmentVariable("SHIELDHERO_POLICY_ROOT");
            var testDir = Environment.GetEnvironmentVariable("SHIELDHERO_TEST_DIR");
            if (hostsVar == null || root == null || testDir == null || Environment.GetEnvironmentVariable("SHIELDHERO_DATA") == null ||
                hostsVar.ToLowerInvariant().Contains(@"\windows\") || !root.StartsWith(@"Software\ShieldHeroPCTest", StringComparison.OrdinalIgnoreCase))
            {
                Console.WriteLine("Refusing: set SHIELDHERO_HOSTS, SHIELDHERO_POLICY_ROOT=Software\\ShieldHeroPCTest, SHIELDHERO_TEST_DIR and SHIELDHERO_DATA to scratch locations.");
                return 3;
            }
            Log.ToConsole = false;
            Hosts();
            Policies(root);
            Browsers(testDir);
            Pause();
            Server();
            LockFolders(testDir);
            Console.WriteLine(passed + " passed, " + failed + " failed");
            return failed == 0 ? 0 : 1;
        }

        static void Hosts()
        {
            var original = "# Copyright (c) 1993-2009 Microsoft Corp.\r\n#\r\n127.0.0.1 devbox.local\r\n";
            File.WriteAllText(HostsGuard.HostsPath, original);
            var guard = new HostsGuard(HostsGuard.LoadDomains(Path.Combine(Paths.InstallDir, "adult-domains.txt")));
            var s = new Settings();
            s.CustomBlocked.Add("my-test-site.com");
            s.SafeIps["forcesafesearch.google.com"] = new List<string> { "216.239.38.120" };
            guard.Enforce(true, s, false, null);
            var text = File.ReadAllText(HostsGuard.HostsPath);
            Check(text.StartsWith(original.TrimEnd()), "hosts: user lines kept on top");
            Check(text.Contains("0.0.0.0 pornhub.com") && text.Contains("0.0.0.0 aagmaal.pro") && text.Contains("0.0.0.0 www.my-test-site.com"), "hosts: built-in and custom sites blocked");
            Check(text.Contains("216.239.38.120 www.google.co.in"), "hosts: Google SafeSearch mapping");
            var stamp = File.GetLastWriteTimeUtc(HostsGuard.HostsPath);
            Thread.Sleep(50);
            guard.Enforce(true, s, false, null);
            Check(File.GetLastWriteTimeUtc(HostsGuard.HostsPath) == stamp, "hosts: no rewrite when already correct");
            File.WriteAllText(HostsGuard.HostsPath, text.Replace("0.0.0.0 pornhub.com\r\n", ""));
            guard.Enforce(true, s, false, null);
            Check(File.ReadAllText(HostsGuard.HostsPath).Contains("0.0.0.0 pornhub.com"), "hosts: tampering is repaired");
            File.SetAttributes(HostsGuard.HostsPath, FileAttributes.ReadOnly);
            File.WriteAllText(HostsGuard.HostsPath + ".probe", "");   // keep dir writable
            File.SetAttributes(HostsGuard.HostsPath, FileAttributes.Normal);
            File.SetAttributes(HostsGuard.HostsPath, FileAttributes.ReadOnly);
            guard.Enforce(false, s, false, null);
            Check(File.ReadAllText(HostsGuard.HostsPath).TrimEnd() == original.TrimEnd(), "hosts: removal restores the original (even when read-only)");
        }

        static void Policies(string root)
        {
            var hkcu = Registry.CurrentUser;
            hkcu.DeleteSubKeyTree(root, false);
            using (var k = hkcu.CreateSubKey(root + @"\SOFTWARE\Policies\Google\Chrome")) k.SetValue("HomepageLocation", "https://example.org");
            var guard = new PolicyGuard();
            guard.Enforce(true, new List<string> { "my-test-site.com" }, "abcdefghijklmnopabcdefghijklmnop", null, false, null);
            Func<string, string, object> get = (key, name) => { using (var k = hkcu.OpenSubKey(root + @"\SOFTWARE\Policies\" + key)) return k == null ? null : k.GetValue(name); };
            Check(Equals(get(@"Google\Chrome", "IncognitoModeAvailability"), 1) && Equals(get(@"Google\Chrome", "ForceGoogleSafeSearch"), 1), "policies: Chrome incognito off + SafeSearch");
            Check(Equals(get(@"Google\Chrome", "DnsOverHttpsMode"), "off") && Equals(get(@"BraveSoftware\Brave", "DnsOverHttpsMode"), "off"), "policies: browser secure DNS locked off");
            Check(Equals(get(@"BraveSoftware\Brave", "TorDisabled"), 1), "policies: Brave Tor windows off");
            Check(Equals(get(@"Microsoft\Edge", "InPrivateModeAvailability"), 1) && Equals(get(@"Microsoft\Edge", "ForceBingSafeSearch"), 2), "policies: Edge InPrivate off + strict Bing");
            Check(Equals(get(@"Mozilla\Firefox", "DisablePrivateBrowsing"), 1) && Equals(get(@"Mozilla\Firefox\DNSOverHTTPS", "Locked"), 1) && Equals(get(@"Mozilla\Firefox\DNSOverHTTPS", "Enabled"), 0), "policies: Firefox private browsing + DoH locked off");
            Check(Equals(get(@"Google\Chrome\URLBlocklist", "1"), "my-test-site.com"), "policies: Chrome URL block list");
            Check(Equals(get(@"Mozilla\Firefox\WebsiteFilter\Block", "2"), "*://*.my-test-site.com/*"), "policies: Firefox website filter");
            Check(Equals(get(@"Google\Chrome\ExtensionInstallForcelist", "1"), PolicyGuard.StoreBlockers["Chrome"]) && Convert.ToString(get(@"Google\Chrome\ExtensionInstallForcelist", "2")).StartsWith("abcdefghijklmnopabcdefghijklmnop;http://127.0.0.1:"), "policies: store blocker and extension force-installed");

            var report = new List<string>();
            guard.Enforce(true, new List<string> { "my-test-site.com" }, "abcdefghijklmnopabcdefghijklmnop", null, false, report);
            Check(report.All(r => r.EndsWith(": ok")), "policies: second pass changes nothing");
            using (var k = hkcu.OpenSubKey(root + @"\SOFTWARE\Policies\Google\Chrome", true)) k.SetValue("IncognitoModeAvailability", 0, RegistryValueKind.DWord);
            guard.Enforce(true, new List<string> { "my-test-site.com" }, "abcdefghijklmnopabcdefghijklmnop", null, false, null);
            Check(Equals(get(@"Google\Chrome", "IncognitoModeAvailability"), 1), "policies: tampering is repaired");

            guard.Enforce(false, new List<string>(), null, null, false, null);
            Check(get(@"Google\Chrome", "IncognitoModeAvailability") == null && get(@"Google\Chrome\URLBlocklist", "1") == null, "policies: removal deletes our values");
            Check(Equals(get(@"Google\Chrome", "HomepageLocation"), "https://example.org"), "policies: other policies are left alone");
            Check(get(@"Mozilla\Firefox\DNSOverHTTPS", "Locked") == null, "policies: Firefox sub-keys removed");
            Check(get(@"Google\Chrome\ExtensionInstallForcelist", "1") == null && get(@"Google\Chrome", "ExtensionSettings") == null, "policies: extension policies removed");
            hkcu.DeleteSubKeyTree(root, false);
        }

        static void Browsers(string testDir)
        {
            var dir = Path.Combine(testDir, "fake-browsers");
            if (Directory.Exists(dir)) Directory.Delete(dir, true);
            var self = Process.GetCurrentProcess().MainModule.FileName;
            Func<string, string[], Process> launch = (rel, dlls) =>
            {
                var exe = Path.Combine(dir, rel);
                Directory.CreateDirectory(Path.GetDirectoryName(exe));
                File.Copy(self, exe, true);
                foreach (var d in dlls) { var p = Path.Combine(Path.GetDirectoryName(exe), d); Directory.CreateDirectory(Path.GetDirectoryName(p)); File.WriteAllText(p, ""); }
                return Process.Start(new ProcessStartInfo(exe, "--sleep 60") { UseShellExecute = false, CreateNoWindow = true });
            };
            var opera = launch(@"Opera\opera.exe", new string[0]);
            var fork = launch(@"Surf\surf.exe", new[] { @"120.0.1.0\surf_elf.dll" });
            var tor = launch(@"Tor Browser\Browser\firefox.exe", new[] { "xul.dll" });
            var chrome = launch(@"Google\Chrome\Application\chrome.exe", new[] { @"131.0.1.0\chrome_elf.dll" });
            var cefApp = launch(@"GameLauncher\launcher.exe", new[] { "chrome_elf.dll", "libcef.dll" });
            var plain = launch(@"Tools\notes.exe", new string[0]);
            Thread.Sleep(800);
            using (var guard = new BrowserGuard())
            {
                guard.Active = true;
                guard.Sweep(false, null);
            }
            Thread.Sleep(800);
            Check(opera.HasExited, "browsers: Opera closed");
            Check(fork.HasExited, "browsers: unknown Chromium fork closed");
            Check(tor.HasExited, "browsers: Tor Browser closed");
            Check(chrome.HasExited, "browsers: unsigned chrome.exe in the Chrome folder closed");
            Check(!cefApp.HasExited, "browsers: app with embedded browser keeps running");
            Check(!plain.HasExited, "browsers: normal program keeps running");
            foreach (var p in new[] { opera, fork, tor, chrome, cefApp, plain }) { try { if (!p.HasExited) p.Kill(); p.WaitForExit(3000); } catch { } }
            Thread.Sleep(300);
            CheckIn(dir, self);
            try { Directory.Delete(dir, true); } catch { }
        }

        /// <summary>
        /// The extension check-in rule end to end: two fake Chrome instances (signature check off), each with a child
        /// process holding a TCP connection. Only the first "checks in"; the second must be closed with its child.
        /// </summary>
        static void CheckIn(string dir, string self)
        {
            var exe = Path.Combine(dir, @"Google\Chrome\Application\chrome.exe");
            Directory.CreateDirectory(Path.GetDirectoryName(exe));
            File.Copy(self, exe, true);
            var listener = new TcpListener(IPAddress.Loopback, 0);
            listener.Start();
            int port = ((IPEndPoint)listener.LocalEndpoint).Port;
            Func<Process> start = () => Process.Start(new ProcessStartInfo(exe, "--fake-browser " + port) { UseShellExecute = false, CreateNoWindow = true });
            var good = start();
            var goodConn = listener.AcceptTcpClient();
            var bad = start();
            var badConn = listener.AcceptTcpClient();
            BrowserGuard.VerifySignatures = false;
            try
            {
                using (var guard = new BrowserGuard())
                {
                    guard.Active = true;
                    guard.GraceMs = 0;
                    guard.SetRequire(new[] { "Chrome" });
                    int owner = WinProc.TcpOwnerPid(((IPEndPoint)goodConn.Client.RemoteEndPoint).Port, port);
                    Check(owner > 0 && owner != good.Id, "check-in: connection owned by the child process");
                    Check(BrowserGuard.MainProcess(owner, WinProc.ParentMap()) == good.Id, "check-in: child maps to its browser main process");
                    Check(guard.NoteHello(owner) != null, "check-in: hello accepted");
                    var badChild = WinProc.TcpOwnerPid(((IPEndPoint)badConn.Client.RemoteEndPoint).Port, port);
                    var report = new List<string>();
                    guard.CheckExtension(true, report);
                    Check(report.Any(r => r.Contains("pid " + good.Id + "): ShieldHero extension running")) && report.Any(r => r.Contains("pid " + bad.Id + "): WOULD close")), "check-in: dry run reports both");
                    Check(!bad.HasExited, "check-in: dry run closes nothing");
                    guard.CheckExtension(false, null);
                    Thread.Sleep(800);
                    Check(bad.HasExited && !ProcessAlive(badChild), "check-in: browser without the extension closed with its child");
                    Check(!good.HasExited, "check-in: browser with the extension keeps running");
                    Check(guard.CheckedIn().ContainsKey("Chrome"), "check-in: status counts the checked-in browser");
                    guard.StaleMs = 0;
                    guard.CheckExtension(false, null);
                    Thread.Sleep(800);
                    Check(good.HasExited, "check-in: browser closed once its check-ins stop");
                }
            }
            finally
            {
                BrowserGuard.VerifySignatures = true;
                foreach (var p in new[] { good, bad }) { try { if (!p.HasExited) p.Kill(); p.WaitForExit(3000); } catch { } }
                goodConn.Close(); badConn.Close(); listener.Stop();
                foreach (var p in Process.GetProcessesByName("chrome"))
                    try { if (string.Equals(p.MainModule.FileName, exe, StringComparison.OrdinalIgnoreCase)) p.Kill(); } catch { }
                Thread.Sleep(300);
            }
        }

        static bool ProcessAlive(int pid)
        {
            try { using (var p = Process.GetProcessById(pid)) return !p.HasExited; } catch { return false; }
        }

        /// <summary>The extension's HTTP routes on a real listener (guards simulated; extension packed into SHIELDHERO_DATA).</summary>
        static void Server()
        {
            var shield = new Shield { Simulate = true };
            Check(shield.Ext.Prepare() && shield.Ext.Id.Length == 32, "server: extension packed");
            ControlServer server;
            try { server = new ControlServer(shield); server.Start(); }
            catch (Exception e) { Check(false, "server: listener started (" + e.Message + ")"); return; }
            var id = shield.Ext.Id;
            Func<string, string, string, Tuple<int, byte[]>> call = (method, path, origin) =>
            {
                var req = (HttpWebRequest)WebRequest.Create("http://127.0.0.1:" + ControlServer.Port + path);
                req.Method = method;
                req.Proxy = null;
                if (origin != null) req.Headers["Origin"] = origin;
                if (method == "POST") { req.ContentType = "application/json"; var b = System.Text.Encoding.UTF8.GetBytes("{}"); req.ContentLength = b.Length; using (var st = req.GetRequestStream()) st.Write(b, 0, b.Length); }
                try
                {
                    using (var res = (HttpWebResponse)req.GetResponse())
                    using (var ms = new MemoryStream()) { res.GetResponseStream().CopyTo(ms); return Tuple.Create((int)res.StatusCode, ms.ToArray()); }
                }
                catch (WebException e) { var r = e.Response as HttpWebResponse; return Tuple.Create(r == null ? 0 : (int)r.StatusCode, new byte[0]); }
            };
            try
            {
                var xml = call("GET", "/ext/update.xml", null);
                Check(xml.Item1 == 200 && System.Text.Encoding.UTF8.GetString(xml.Item2).Contains("appid=\"" + id + "\""), "server: update manifest names the extension");
                var crx = call("GET", "/ext/shieldhero.crx", null);
                Check(crx.Item1 == 200 && crx.Item2.Length > 1000 && System.Text.Encoding.ASCII.GetString(crx.Item2, 0, 4) == "Cr24", "server: serves the signed extension");
                var hello = call("POST", "/ext/hello", "chrome-extension://" + id);
                var body = System.Text.Encoding.UTF8.GetString(hello.Item2);
                Check(hello.Item1 == 200 && body.Contains("\"keywords\"") && body.Contains("\"active\":true"), "server: hello from our extension gets the config");
                Check(call("POST", "/ext/hello", "chrome-extension://aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa").Item1 == 403, "server: hello from another extension refused");
                Check(call("POST", "/ext/hello", "https://evil.example").Item1 == 403, "server: hello from a web page refused");
                Check(call("POST", "/ext/hello", null).Item1 == 403, "server: hello without Origin refused");
                Check(call("GET", "/api/status", null).Item1 == 403, "server: control API still needs the token");
            }
            finally { server.Dispose(); shield.Dispose(); }
        }

        public static int RunLockTest()
        {
            var testDir = Environment.GetEnvironmentVariable("SHIELDHERO_TEST_DIR");
            if (testDir == null) { Console.WriteLine("Set SHIELDHERO_TEST_DIR to a scratch folder."); return 3; }
            LockFolders(testDir);
            Console.WriteLine(passed + " passed, " + failed + " failed");
            return failed == 0 ? 0 : 1;
        }

        /// <summary>Locking a folder must leave its files readable (they inherit the folder's permissions).</summary>
        static void LockFolders(string testDir)
        {
            var dir = Path.Combine(testDir, "locked-folder");
            if (Directory.Exists(dir)) { DnsGuard.Run("icacls.exe", "\"" + dir + "\" /reset /T /C /Q"); Directory.Delete(dir, true); }
            Directory.CreateDirectory(Path.Combine(dir, "sub"));
            File.WriteAllText(Path.Combine(dir, "a.txt"), "hello");
            File.WriteAllText(Path.Combine(dir, "sub", "b.txt"), "world");
            Lockdown.LockFolder(dir, true);
            string a = null, b = null;
            try { a = File.ReadAllText(Path.Combine(dir, "a.txt")); b = File.ReadAllText(Path.Combine(dir, "sub", "b.txt")); } catch { }
            Check(a == "hello" && b == "world", "lockdown: files in a locked folder stay readable");
            bool writable = true;
            try { File.WriteAllText(Path.Combine(dir, "c.txt"), "x"); } catch { writable = false; }
            Check(!writable, "lockdown: a normal user cannot add files to a locked folder");
            DnsGuard.Run("icacls.exe", "\"" + dir + "\" /reset /T /C /Q");
            try { Directory.Delete(dir, true); } catch { }
        }

        static void Pause()
        {
            var s = new Settings();
            Check(s.Active(1000), "state: on by default");
            s.PausedUntil = 5000;
            Check(!s.Active(4999) && s.Active(5000), "state: pause ends on time");
            s.Enabled = false;
            Check(!s.Active(99999), "state: off stays off");
        }
    }
}

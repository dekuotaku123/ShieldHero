using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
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
            guard.Enforce(true, new List<string> { "my-test-site.com" }, false, null);
            Func<string, string, object> get = (key, name) => { using (var k = hkcu.OpenSubKey(root + @"\SOFTWARE\Policies\" + key)) return k == null ? null : k.GetValue(name); };
            Check(Equals(get(@"Google\Chrome", "IncognitoModeAvailability"), 1) && Equals(get(@"Google\Chrome", "ForceGoogleSafeSearch"), 1), "policies: Chrome incognito off + SafeSearch");
            Check(Equals(get(@"Google\Chrome", "DnsOverHttpsMode"), "off") && Equals(get(@"BraveSoftware\Brave", "DnsOverHttpsMode"), "off"), "policies: browser secure DNS locked off");
            Check(Equals(get(@"BraveSoftware\Brave", "TorDisabled"), 1), "policies: Brave Tor windows off");
            Check(Equals(get(@"Microsoft\Edge", "InPrivateModeAvailability"), 1) && Equals(get(@"Microsoft\Edge", "ForceBingSafeSearch"), 2), "policies: Edge InPrivate off + strict Bing");
            Check(Equals(get(@"Mozilla\Firefox", "DisablePrivateBrowsing"), 1) && Equals(get(@"Mozilla\Firefox\DNSOverHTTPS", "Locked"), 1) && Equals(get(@"Mozilla\Firefox\DNSOverHTTPS", "Enabled"), 0), "policies: Firefox private browsing + DoH locked off");
            Check(Equals(get(@"Google\Chrome\URLBlocklist", "1"), "my-test-site.com"), "policies: Chrome URL block list");
            Check(Equals(get(@"Mozilla\Firefox\WebsiteFilter\Block", "2"), "*://*.my-test-site.com/*"), "policies: Firefox website filter");

            var report = new List<string>();
            guard.Enforce(true, new List<string> { "my-test-site.com" }, false, report);
            Check(report.All(r => r.EndsWith(": ok")), "policies: second pass changes nothing");
            using (var k = hkcu.OpenSubKey(root + @"\SOFTWARE\Policies\Google\Chrome", true)) k.SetValue("IncognitoModeAvailability", 0, RegistryValueKind.DWord);
            guard.Enforce(true, new List<string> { "my-test-site.com" }, false, null);
            Check(Equals(get(@"Google\Chrome", "IncognitoModeAvailability"), 1), "policies: tampering is repaired");

            guard.Enforce(false, new List<string>(), false, null);
            Check(get(@"Google\Chrome", "IncognitoModeAvailability") == null && get(@"Google\Chrome\URLBlocklist", "1") == null, "policies: removal deletes our values");
            Check(Equals(get(@"Google\Chrome", "HomepageLocation"), "https://example.org"), "policies: other policies are left alone");
            Check(get(@"Mozilla\Firefox\DNSOverHTTPS", "Locked") == null, "policies: Firefox sub-keys removed");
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
            Check(!chrome.HasExited, "browsers: Chrome (policy-managed) keeps running");
            Check(!cefApp.HasExited, "browsers: app with embedded browser keeps running");
            Check(!plain.HasExited, "browsers: normal program keeps running");
            foreach (var p in new[] { opera, fork, tor, chrome, cefApp, plain }) { try { if (!p.HasExited) p.Kill(); p.WaitForExit(3000); } catch { } }
            Thread.Sleep(300);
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

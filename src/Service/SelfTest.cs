using System;
using System.Collections.Generic;
using System.IO;

namespace ShieldHeroPC
{
    /// <summary>Built-in tests (run with --self-test). Touch only a scratch folder.</summary>
    public static class SelfTest
    {
        static int failed, passed;

        static void Check(bool ok, string name)
        {
            if (ok) passed++; else { failed++; Console.WriteLine("FAIL  " + name); }
        }

        public static int Run()
        {
            Log.ToConsole = false;
            // Challenge
            var c = Challenge.Create(5, 1000);
            Check(c.Text.Split('\n').Length == 5, "challenge has 5 lines");
            Check(c.Accepts(c.Id, "  " + c.Text.ToUpperInvariant().Replace("\n", "   \r\n ") + " ", 2000), "challenge ignores case and spacing");
            Check(!c.Accepts(c.Id, c.Text.Substring(1), 2000), "challenge rejects wrong text");
            Check(!c.Accepts(c.Id, c.Text, c.ExpiresAt + 1), "challenge expires");
            Check(!c.Accepts("other", c.Text, 2000), "challenge needs the right id");
            Check(Challenge.Create(3, 0).Text.Split('\n').Length == 5, "challenge minimum is 5 lines");

            // Domains
            Check(Shield.CleanDomain("https://www.Example.com/path?q=1") == "example.com", "clean url");
            Check(Shield.CleanDomain("sub.site.co.in:8080") == "sub.site.co.in", "clean port");
            Check(Shield.CleanDomain("not a domain") == null, "reject junk");
            Check(Shield.CleanDomain("localhost") == null, "reject single label");

            // Hosts merge
            var original = "# Copyright (c) Microsoft\r\n127.0.0.1 myapp.local\r\n";
            var guard = new HostsGuard(new List<string> { "pornhub.com", "www.xvideos.com" });
            var safe = new Dictionary<string, List<string>> { { "forcesafesearch.google.com", new List<string> { "216.239.38.120", "2001:4860:4802:32::78" } } };
            var section = guard.BuildSection(new[] { "custom.test" }, safe);
            Check(section.Contains("0.0.0.0 pornhub.com") && section.Contains("0.0.0.0 www.pornhub.com"), "hosts blocks domain + www");
            Check(section.Contains(":: custom.test"), "hosts blocks custom on ipv6");
            Check(!section.Contains("www.www."), "no double www");
            Check(section.Contains("216.239.38.120 www.google.com") && section.Contains("2001:4860:4802:32::78 google.co.in"), "safesearch mapping");
            var merged = HostsGuard.Merge(original, section);
            Check(merged.StartsWith(original.TrimEnd()) && merged.Contains(HostsGuard.Begin), "merge keeps user lines");
            var again = HostsGuard.Merge(merged, section);
            Check(again == merged, "merge is idempotent");
            Check(HostsGuard.Merge(merged, null).TrimEnd() == original.TrimEnd(), "remove restores original");

            // Browser detection on fake installs
            var root = Path.Combine(Environment.GetEnvironmentVariable("SHIELDHERO_TEST_DIR") ?? Path.GetTempPath(), "shpc-browsers");
            if (Directory.Exists(root)) Directory.Delete(root, true);
            Func<string, string[], string> make = (exe, dlls) =>
            {
                var path = Path.Combine(root, exe);
                Directory.CreateDirectory(Path.GetDirectoryName(path));
                File.WriteAllText(path, "");
                foreach (var d in dlls)
                {
                    var dp = Path.Combine(Path.GetDirectoryName(path), d);
                    Directory.CreateDirectory(Path.GetDirectoryName(dp));
                    File.WriteAllText(dp, "");
                }
                return path;
            };
            Check(BrowserGuard.Classify(make(@"Google\Chrome\Application\chrome.exe", new[] { @"131.0.1.2\chrome_elf.dll" })) == BrowserKind.Managed, "chrome managed");
            Check(BrowserGuard.Classify(make(@"BraveSoftware\Brave-Browser\Application\brave.exe", new[] { @"131.1.73.1\chrome_elf.dll" })) == BrowserKind.Managed, "brave managed");
            Check(BrowserGuard.Classify(make(@"Microsoft\Edge\Application\msedge.exe", new[] { @"131.0.2.1\msedge_elf.dll" })) == BrowserKind.Managed, "edge managed");
            Check(BrowserGuard.Classify(make(@"Mozilla Firefox\firefox.exe", new[] { "xul.dll" })) == BrowserKind.Managed, "firefox managed");
            Check(BrowserGuard.Classify(make(@"Opera\opera.exe", new string[0])) == BrowserKind.Unmanaged, "opera blocked");
            Check(BrowserGuard.Classify(make(@"PortableApps\Chromium\chrome.exe", new[] { @"120.0.6099.1\chrome_elf.dll" })) == BrowserKind.Unmanaged, "portable chromium blocked");
            Check(BrowserGuard.Classify(make(@"Weird\Unknown\surf.exe", new[] { "surf_elf.dll" })) == BrowserKind.Unmanaged, "unknown chromium fork blocked");
            Check(BrowserGuard.Classify(make(@"Tor Browser\Browser\firefox.exe", new[] { "xul.dll" })) == BrowserKind.Unmanaged, "tor browser blocked");
            Check(BrowserGuard.Classify(make(@"Thunderbird\thunderbird.exe", new[] { "xul.dll" })) == BrowserKind.NotBrowser, "thunderbird allowed");
            Check(BrowserGuard.Classify(make(@"SomeGame\launcher.exe", new[] { "chrome_elf.dll", "libcef.dll" })) == BrowserKind.NotBrowser, "CEF app allowed");
            Check(BrowserGuard.Classify(make(@"Code\Code.exe", new[] { "ffmpeg.dll", "libEGL.dll" })) == BrowserKind.NotBrowser, "electron app allowed");
            Check(BrowserGuard.Classify(make(@"Microsoft\EdgeWebView\Application\131.0\msedgewebview2.exe", new[] { "msedge_elf.dll" })) == BrowserKind.NotBrowser, "webview allowed");
            Check(BrowserGuard.Classify(null) == BrowserKind.NotBrowser, "null path");
            Directory.Delete(root, true);

            // Firewall ranges must exclude exactly the family resolvers
            Check(FirewallGuard.NotFamily.Contains("-1.1.1.2,1.1.1.4-") && FirewallGuard.NotFamily.Contains("-1.0.0.2,1.0.0.4-"), "range skips the v4 family resolvers");
            Check(FirewallGuard.NotFamily.Contains("-2606:4700:4700::1112,2606:4700:4700::1114-") && FirewallGuard.NotFamily.Contains("-2606:4700:4700::1002,2606:4700:4700::1004-"), "range skips the v6 family resolvers");
            Check(DnsGuard.IsVirtualSwitch("Hyper-V Virtual Ethernet Adapter") && !DnsGuard.IsVirtualSwitch("Intel(R) Wi-Fi 6 AX201"), "virtual switch detection");

            Console.WriteLine(passed + " passed, " + failed + " failed");
            return failed == 0 ? 0 : 1;
        }
    }
}

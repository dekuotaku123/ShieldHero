using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using Microsoft.Win32;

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
            long typed = 1000 + c.MinMs;   // the earliest moment a typed answer is accepted
            Check(c.Text.Split('\n').Length == 5, "challenge has 5 lines");
            Check(c.Accepts(c.Id, "  " + c.Text.ToUpperInvariant().Replace("\n", "   \r\n ") + " ", typed), "challenge ignores case and spacing");
            Check(!c.Accepts(c.Id, c.Text.Substring(1), typed), "challenge rejects wrong text");
            Check(!c.Accepts(c.Id, c.Text, c.ExpiresAt + 1), "challenge expires");
            Check(!c.Accepts("other", c.Text, typed), "challenge needs the right id");
            Check(c.Check(c.Id, c.Text, typed - 1000).StartsWith("That was faster than typing"), "challenge rejects an answer faster than typing");
            var words = Challenge.CreateWords(250, 0);
            Check(words.WordCount == 250 && words.Text.Split('\n').Length == 25, "long challenge: 250 words, 10 per line");
            Check(words.MinMs == 250 * Challenge.MsPerWord && words.ExpiresAt == 40 * 60000L, "long challenge: minimum typing time and 40 minutes to finish");
            var w = Challenge.Normalize(words.Text).Split(' ');
            var wrong = (string[])w.Clone(); wrong[36] = wrong[36] + "x";
            Check(words.Check(words.Id, string.Join(" ", wrong), words.MinMs) == "Word 37 does not match. Fix it and try again.", "long challenge names the first wrong word, not the text");
            Check(words.Check(words.Id, string.Join(" ", w.Take(100)), words.MinMs).StartsWith("Only 100 of 250"), "long challenge counts words typed");
            Check(words.Check(words.Id, words.Text, words.MinMs) == null, "long challenge accepted when typed in time");
            Check(Challenge.CreateWords(250, 0).Text != words.Text, "long challenge differs every time");
            var png = words.RenderPng();
            Check(png.Length > 1000 && png[1] == (byte)'P' && png[2] == (byte)'N' && png[3] == (byte)'G', "challenge rendered as a picture");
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
            BrowserGuard.VerifySignatures = false;   // fake files below are not signed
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
            Check(BrowserGuard.Classify(make(@"Internet Explorer\iexplore.exe", new string[0])) == BrowserKind.Unmanaged, "internet explorer closed");
            Check(BrowserGuard.Classify(make(@"Tools\TinyBrowser.exe", new string[0])) == BrowserKind.Unmanaged, "program named like a browser closed");
            Check(!BrowserGuard.CallsItselfBrowser(@"C:\Program Files\BraveSoftware\Update\BraveBrowserUpdate.exe", @"c:\program files\bravesoftware\update\bravebrowserupdate.exe"), "allowed browsers' own helpers left alone");
            Check(!BrowserGuard.CallsItselfBrowser(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows), "notepad.exe"), "c:\\windows\\notepad.exe"), "ordinary program not a browser");
            var oddBrowser = make(@"NewBrowser\nb.exe", new string[0]);
            Check(BrowserGuard.Classify(oddBrowser) == BrowserKind.NotBrowser, "unregistered plain program allowed");
            BrowserGuard.Registered = new HashSet<string>(StringComparer.OrdinalIgnoreCase) { oddBrowser.ToUpperInvariant() };
            Check(BrowserGuard.Classify(oddBrowser) == BrowserKind.Unmanaged, "browser registered with Windows is closed");
            BrowserGuard.Registered = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            var pkg = Path.Combine(root, "StorePkg");
            Directory.CreateDirectory(pkg);
            File.WriteAllText(Path.Combine(pkg, "AppxManifest.xml"), "<Package xmlns=\"http://schemas.microsoft.com/appx/manifest/foundation/windows10\" xmlns:uap=\"http://schemas.microsoft.com/appx/manifest/uap/windows10\"><Applications>" +
                "<Application Id=\"App\" Executable=\"Fast Browser.exe\"><Extensions><uap:Extension Category=\"windows.protocol\"><uap:Protocol Name=\"https\"/></uap:Extension></Extensions></Application>" +
                "<Application Id=\"Notes\" Executable=\"notes.exe\"><Extensions><uap:Extension Category=\"windows.protocol\"><uap:Protocol Name=\"notes\"/></uap:Extension></Extensions></Application>" +
                "</Applications></Package>");
            var handlers = BrowserGuard.ManifestLinkHandlers(pkg);
            Check(handlers.Count == 1 && handlers[0] == Path.Combine(pkg, "Fast Browser.exe"), "store app that opens https links is a browser; other protocols are not");
            BrowserGuard.VerifySignatures = true;
            Check(BrowserGuard.Classify(make(@"Google\Chrome\Application\chrome.exe", new[] { @"131.0.1.2\chrome_elf.dll" })) == BrowserKind.Unmanaged, "unsigned chrome.exe in the Chrome folder is closed");
            Check(BrowserGuard.BrowserName(@"C:\Program Files\Google\Chrome\Application\chrome.exe") == "Chrome" && BrowserGuard.BrowserName(@"C:\x\opera.exe") == null, "browser names");
            Directory.Delete(root, true);

            // Chromium child processes vs the main browser process
            Check(BrowserGuard.IsChildProcess("\"C:\\Chrome\\chrome.exe\" --type=renderer --lang=en"), "renderer is a child");
            Check(!BrowserGuard.IsChildProcess("\"C:\\Chrome\\chrome.exe\" --profile-directory=Default"), "main has no --type");
            Check(!BrowserGuard.IsChildProcess("chrome.exe \"http://x.test/?a=--type=renderer\""), "--type inside a URL does not count");
            Check(!BrowserGuard.IsChildProcess("chrome.exe -- --type=renderer"), "--type after -- does not count");
            Check(BrowserGuard.SplitArgs("a \"b c\" d").Length == 3, "argument split");
            Check(BrowserGuard.IsChildProcess("\"C:\\Mozilla Firefox\\firefox.exe\" -contentproc --channel=1 -isForBrowser"), "firefox content process is a child");
            Check(BrowserGuard.ExeFromCommand("\"C:\\Program Files\\Opera\\launcher.exe\" --flag") == @"C:\Program Files\Opera\launcher.exe", "command line exe (quoted)");
            Check(BrowserGuard.ExeFromCommand(@"C:\Apps\Surf\surf.exe %1") == @"C:\Apps\Surf\surf.exe", "command line exe (unquoted)");

            // Browser policies: extension force-install, enrollment, developer mode
            var withExt = PolicyGuard.Browsers(new[] { "bad.test" }, "abcdefghijklmnopabcdefghijklmnop", "tok-123");
            var chrome = withExt.First(b => b.Name == "Chrome");
            Check(chrome.Lists["ExtensionInstallForcelist"][0] == PolicyGuard.StoreBlockers["Chrome"] && chrome.Lists["ExtensionInstallForcelist"][1] == "abcdefghijklmnopabcdefghijklmnop;" + ExtGuard.UpdateUrl, "chrome force-installs the store blocker and our extension");
            Check(withExt.First(b => b.Name == "Edge").Lists["ExtensionInstallForcelist"][0].StartsWith("imccbmfplknoadpaoopicfdpnnimgdab;https://edge.microsoft.com/"), "edge gets the blocker from Edge Add-ons");
            Check(PolicyGuard.Browsers(new string[0], null, null, false).First(b => b.Name == "Brave").Lists["ExtensionInstallForcelist"].Count == 0, "store blocker can be switched off");
            Check(PolicyGuard.StoreBlockerId("Brave") == "fiecjgpoilkhmoieaboolkfmgbnhlhop" && PolicyGuard.StoreBlockerId("Firefox") == null, "store blocker ids");
            Check(!chrome.Values.ContainsKey("ExtensionSettings") && chrome.Optional.Contains("ExtensionSettings"), "old ExtensionSettings policy is cleaned up");
            Check(Convert.ToString(chrome.Values["CloudManagementEnrollmentToken"]) == "tok-123", "chrome enrollment token");
            Check(!withExt.First(b => b.Name == "Brave").Values.ContainsKey("CloudManagementEnrollmentToken"), "enrollment is chrome only");
            Check(withExt.Where(b => !b.Firefox).All(b => !b.Values.ContainsKey("ExtensionDeveloperModeSettings")), "developer mode allowed (unpacked extension)");
            Check(withExt.Where(b => !b.Firefox).All(b => Convert.ToString(b.Values["ProxySettings"]).Contains("\"system\"")), "proxy locked to system settings");
            Check(Equals(withExt.First(b => b.Firefox).SubKeys["Proxy"]["Locked"], 1), "firefox proxy locked");
            Check(withExt.First(b => b.Name == "Edge").Values.ContainsKey("InPrivateModeAvailability") && !withExt.First(b => b.Name == "Edge").Values.ContainsKey("IncognitoModeAvailability"), "edge InPrivate policy");
            Check(withExt.First(b => b.Firefox).Lists[@"WebsiteFilter\Block"].Contains("*://*.bad.test/*"), "firefox block patterns");
            var noExt = PolicyGuard.Browsers(new string[0], null, null).First(b => b.Name == "Chrome");
            Check(noExt.Lists["ExtensionInstallForcelist"].SequenceEqual(new[] { PolicyGuard.StoreBlockers["Chrome"] }) && !noExt.Values.ContainsKey("CloudManagementEnrollmentToken"), "no own extension: only the store blocker");

            // Policies written, rewritten without the extension, and removed (scratch key under HKCU)
            const string testKey = @"Software\ShieldHeroPCSelfTest";
            using (var hkcu = RegistryKey.OpenBaseKey(RegistryHive.CurrentUser, RegistryView.Default))
            {
                hkcu.DeleteSubKeyTree(testKey, false);
                chrome.Key = testKey; noExt.Key = testKey;
                Check(PolicyGuard.Apply(hkcu, chrome, false) > 0 && PolicyGuard.Apply(hkcu, chrome, true) == 0, "policies applied once");
                using (var k = hkcu.OpenSubKey(testKey + @"\ExtensionInstallForcelist"))
                    Check(k != null && Convert.ToString(k.GetValue("1")) == PolicyGuard.StoreBlockers["Chrome"] && Convert.ToString(k.GetValue("2")).StartsWith("abcdefghijklmnop"), "forcelist written");
                Check(PolicyGuard.Apply(hkcu, noExt, false) > 0, "dropping the extension changes policies");
                using (var k = hkcu.OpenSubKey(testKey))
                    using (var fl = k.OpenSubKey("ExtensionInstallForcelist"))
                        Check(fl != null && fl.ValueCount == 1 && k.GetValue("CloudManagementEnrollmentToken") == null, "stale extension policies removed, store blocker kept");
                // Another blocker's force-installed extension is kept when we add, re-apply and remove ours.
                const string other = "ipdgekalafnmgejbgapendbhdidjgdeg;https://clients2.google.com/service/update2/crx";   // another program's (Sieve)
                using (var k = hkcu.OpenSubKey(testKey, true)) k.DeleteSubKeyTree("ExtensionInstallForcelist", false);
                using (var k = hkcu.CreateSubKey(testKey + @"\ExtensionInstallForcelist")) k.SetValue("1", other);
                PolicyGuard.Apply(hkcu, chrome, false);
                using (var k = hkcu.OpenSubKey(testKey + @"\ExtensionInstallForcelist"))
                    Check(Convert.ToString(k.GetValue("1")) == other && Convert.ToString(k.GetValue("2")) == PolicyGuard.StoreBlockers["Chrome"] && Convert.ToString(k.GetValue("3")).StartsWith("abcdefghijklmnop"), "shared forcelist keeps the other entry and adds ours");
                Check(PolicyGuard.Apply(hkcu, chrome, true) == 0, "shared forcelist is stable");
                PolicyGuard.Remove(hkcu, chrome, false);
                using (var k = hkcu.OpenSubKey(testKey + @"\ExtensionInstallForcelist"))
                    Check(k != null && k.ValueCount == 1 && Convert.ToString(k.GetValue("1")) == other, "remove takes out only our entry");
                hkcu.DeleteSubKeyTree(testKey + @"\ExtensionInstallForcelist", false);
                using (var k = hkcu.OpenSubKey(testKey))
                    Check(k.ValueCount == 0 && k.SubKeyCount == 0, "remove clears everything");
                hkcu.DeleteSubKeyTree(testKey, false);
            }

            // Extension packing and the Windows process / signature helpers
            Crx.SelfTest(Check);
            WinProc.SelfTest(Check);
            ProfileCheck.SelfTest(Check);

            // Firewall ranges must exclude exactly the family resolvers
            Check(FirewallGuard.NotFamily.Contains("-1.1.1.2,1.1.1.4-") && FirewallGuard.NotFamily.Contains("-1.0.0.2,1.0.0.4-"), "range skips the v4 family resolvers");
            Check(FirewallGuard.NotFamily.Contains("-2606:4700:4700::1112,2606:4700:4700::1114-") && FirewallGuard.NotFamily.Contains("-2606:4700:4700::1002,2606:4700:4700::1004-"), "range skips the v6 family resolvers");
            Check(DnsGuard.IsVirtualSwitch("Hyper-V Virtual Ethernet Adapter") && !DnsGuard.IsVirtualSwitch("Intel(R) Wi-Fi 6 AX201"), "virtual switch detection");

            Console.WriteLine(passed + " passed, " + failed + " failed");
            return failed == 0 ? 0 : 1;
        }
    }
}

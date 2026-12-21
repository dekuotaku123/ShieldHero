using System;
using System.Collections.Generic;
using System.Linq;
using Microsoft.Win32;

namespace ShieldHeroPC
{
    /// <summary>
    /// Machine-wide browser policies (HKLM\SOFTWARE\Policies). They apply to every profile of
    /// Chrome, Brave, Edge, Chromium and Firefox, including browsers installed later.
    /// </summary>
    public class PolicyGuard
    {
        class Browser
        {
            public string Name, Key;
            public Dictionary<string, object> Values = new Dictionary<string, object>();
            public string ListKey;          // URLBlocklist / WebsiteFilter\Block
            public bool FirefoxPatterns;
            public Dictionary<string, Dictionary<string, object>> SubKeys = new Dictionary<string, Dictionary<string, object>>();
        }

        static List<Browser> Browsers()
        {
            var list = new List<Browser>();
            foreach (var pair in new[] {
                new[] { "Chrome", @"SOFTWARE\Policies\Google\Chrome" },
                new[] { "Brave", @"SOFTWARE\Policies\BraveSoftware\Brave" },
                new[] { "Chromium", @"SOFTWARE\Policies\Chromium" } })
            {
                var b = new Browser { Name = pair[0], Key = pair[1], ListKey = "URLBlocklist" };
                b.Values["ForceGoogleSafeSearch"] = 1;
                b.Values["ForceYouTubeRestrict"] = 1;          // moderate restricted mode
                b.Values["IncognitoModeAvailability"] = 1;     // incognito disabled
                b.Values["BrowserGuestModeEnabled"] = 0;
                b.Values["DnsOverHttpsMode"] = "off";          // must use the (filtered) system DNS
                b.Values["BuiltInDnsClientEnabled"] = 0;       // use the Windows resolver (honours hosts)
                if (pair[0] == "Brave") b.Values["TorDisabled"] = 1;
                list.Add(b);
            }
            var edge = new Browser { Name = "Edge", Key = @"SOFTWARE\Policies\Microsoft\Edge", ListKey = "URLBlocklist" };
            edge.Values["ForceGoogleSafeSearch"] = 1;
            edge.Values["ForceBingSafeSearch"] = 2;           // strict
            edge.Values["ForceYouTubeRestrict"] = 1;
            edge.Values["InPrivateModeAvailability"] = 1;     // InPrivate disabled
            edge.Values["BrowserGuestModeEnabled"] = 0;
            edge.Values["DnsOverHttpsMode"] = "off";
            edge.Values["BuiltInDnsClientEnabled"] = 0;
            list.Add(edge);

            var ff = new Browser { Name = "Firefox", Key = @"SOFTWARE\Policies\Mozilla\Firefox", ListKey = @"WebsiteFilter\Block", FirefoxPatterns = true };
            ff.Values["DisablePrivateBrowsing"] = 1;
            ff.Values["BlockAboutConfig"] = 1;
            ff.SubKeys["DNSOverHTTPS"] = new Dictionary<string, object> { { "Enabled", 0 }, { "Locked", 1 } };
            list.Add(ff);
            return list;
        }

        /// <summary>SHIELDHERO_POLICY_ROOT (e.g. Software\ShieldHeroPCTest) makes tests write under HKCU instead of HKLM.</summary>
        static readonly string TestRoot = Environment.GetEnvironmentVariable("SHIELDHERO_POLICY_ROOT");

        public void Enforce(bool on, IList<string> blocked, bool dryRun, List<string> report)
        {
            using (var hklm = RegistryKey.OpenBaseKey(TestRoot != null ? RegistryHive.CurrentUser : RegistryHive.LocalMachine, RegistryView.Registry64))
            {
                foreach (var b in Browsers())
                {
                    if (TestRoot != null) b.Key = TestRoot + "\\" + b.Key;
                    try
                    {
                        int changes = on ? Apply(hklm, b, blocked, dryRun) : Remove(hklm, b, dryRun);
                        if (report != null) report.Add("Policies " + b.Name + ": " + (changes == 0 ? "ok" : (dryRun ? "WOULD change " : "changed ") + changes));
                        if (changes > 0 && !dryRun) Log.Write((on ? "Applied" : "Removed") + " " + b.Name + " policies (" + changes + " changes)");
                    }
                    catch (Exception e)
                    {
                        if (report != null) report.Add("Policies " + b.Name + ": " + e.Message);
                    }
                }
            }
        }

        static int Apply(RegistryKey hklm, Browser b, IList<string> blocked, bool dryRun)
        {
            int changes = 0;
            RegistryKey key = dryRun ? hklm.OpenSubKey(b.Key) : hklm.CreateSubKey(b.Key);
            try
            {
                foreach (var kv in b.Values)
                    if (!Equal(key == null ? null : key.GetValue(kv.Key), kv.Value)) { changes++; if (!dryRun) Set(key, kv.Key, kv.Value); }
                foreach (var sub in b.SubKeys)
                {
                    var sk = key == null ? null : (dryRun ? key.OpenSubKey(sub.Key) : key.CreateSubKey(sub.Key));
                    try
                    {
                        foreach (var kv in sub.Value)
                            if (!Equal(sk == null ? null : sk.GetValue(kv.Key), kv.Value)) { changes++; if (!dryRun) Set(sk, kv.Key, kv.Value); }
                    }
                    finally { if (sk != null) sk.Close(); }
                }
                // Block list: numbered string values "1".."n".
                var wanted = new List<string>();
                foreach (var d in blocked)
                {
                    if (b.FirefoxPatterns) { wanted.Add("*://" + d + "/*"); wanted.Add("*://*." + d + "/*"); }
                    else wanted.Add(d);   // Chromium URLBlocklist: a host also blocks its subdomains
                }
                var lk = key == null ? null : key.OpenSubKey(b.ListKey);
                var current = new List<string>();
                if (lk != null)
                {
                    foreach (var n in lk.GetValueNames()) current.Add(Convert.ToString(lk.GetValue(n)));
                    lk.Close();
                }
                if (!current.OrderBy(x => x).SequenceEqual(wanted.OrderBy(x => x)))
                {
                    changes++;
                    if (!dryRun)
                    {
                        key.DeleteSubKeyTree(b.ListKey, false);
                        if (wanted.Count > 0)
                            using (var nk = key.CreateSubKey(b.ListKey))
                                for (int i = 0; i < wanted.Count; i++) nk.SetValue((i + 1).ToString(), wanted[i], RegistryValueKind.String);
                    }
                }
            }
            finally { if (key != null) key.Close(); }
            return changes;
        }

        static int Remove(RegistryKey hklm, Browser b, bool dryRun)
        {
            int changes = 0;
            using (var key = hklm.OpenSubKey(b.Key, !dryRun))
            {
                if (key == null) return 0;
                foreach (var name in b.Values.Keys)
                    if (key.GetValue(name) != null) { changes++; if (!dryRun) key.DeleteValue(name, false); }
                foreach (var sub in b.SubKeys.Keys.Concat(new[] { b.ListKey }))
                {
                    var probe = key.OpenSubKey(sub);
                    if (probe != null) { probe.Close(); changes++; if (!dryRun) key.DeleteSubKeyTree(sub, false); }
                }
                if (b.FirefoxPatterns && !dryRun)
                {
                    // Remove the now-empty WebsiteFilter parent.
                    var wf = key.OpenSubKey("WebsiteFilter");
                    if (wf != null) { bool empty = wf.SubKeyCount == 0 && wf.ValueCount == 0; wf.Close(); if (empty) key.DeleteSubKey("WebsiteFilter", false); }
                }
            }
            return changes;
        }

        static void Set(RegistryKey key, string name, object value)
        {
            if (value is int) key.SetValue(name, value, RegistryValueKind.DWord);
            else key.SetValue(name, Convert.ToString(value), RegistryValueKind.String);
        }

        static bool Equal(object current, object wanted)
        {
            if (current == null) return false;
            if (wanted is int) return current is int && (int)current == (int)wanted;
            return string.Equals(Convert.ToString(current), Convert.ToString(wanted), StringComparison.Ordinal);
        }
    }
}

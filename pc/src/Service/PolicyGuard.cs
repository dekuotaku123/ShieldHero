using System;
using System.Collections.Generic;
using System.Linq;
using System.Web.Script.Serialization;
using Microsoft.Win32;

namespace ShieldHeroPC
{
    /// <summary>
    /// Machine-wide browser policies (HKLM\SOFTWARE\Policies). They apply to every profile of
    /// Chrome, Brave, Edge, Chromium and Firefox, including browsers installed later.
    /// </summary>
    public class PolicyGuard
    {
        public class Browser
        {
            public string Name, Key;
            public Dictionary<string, object> Values = new Dictionary<string, object>();
            /// <summary>List policies (subkey -> numbered string values "1".."n").</summary>
            public Dictionary<string, List<string>> Lists = new Dictionary<string, List<string>>();
            public Dictionary<string, Dictionary<string, object>> SubKeys = new Dictionary<string, Dictionary<string, object>>();
            /// <summary>Lists shared with other programs (e.g. another blocker's force-installed extensions): we only add and remove our own entries.</summary>
            public HashSet<string> Shared = new HashSet<string>();
            /// <summary>Entries of shared lists that we manage besides our own extension (store blockers).</summary>
            public HashSet<string> Owned = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            /// <summary>Values and lists we may set; removed when no longer wanted.</summary>
            public HashSet<string> Optional = new HashSet<string>();
            public bool Firefox;
        }

        /// <summary>BlockNSFW, a free adult-content blocker, per browser store (Chrome Web Store serves Chrome and Brave).</summary>
        public static readonly Dictionary<string, string> StoreBlockers = new Dictionary<string, string>
        {
            { "Chrome", "fiecjgpoilkhmoieaboolkfmgbnhlhop;https://clients2.google.com/service/update2/crx" },
            { "Brave", "fiecjgpoilkhmoieaboolkfmgbnhlhop;https://clients2.google.com/service/update2/crx" },
            { "Chromium", "fiecjgpoilkhmoieaboolkfmgbnhlhop;https://clients2.google.com/service/update2/crx" },
            { "Edge", "imccbmfplknoadpaoopicfdpnnimgdab;https://edge.microsoft.com/extensionwebstorebase/v1/crx" },
        };

        /// <summary>Extension id of the store blocker for a browser, or null.</summary>
        public static string StoreBlockerId(string browser)
        {
            string entry;
            return StoreBlockers.TryGetValue(browser ?? "", out entry) ? entry.Split(';')[0] : null;
        }

        /// <summary>What every browser should have. extId: our packed extension (null = none); enrollToken: Chrome Enterprise Core.</summary>
        public static List<Browser> Browsers(IList<string> blocked, string extId, string enrollToken, bool storeBlocker = true)
        {
            var list = new List<Browser>();
            var json = new JavaScriptSerializer();
            foreach (var pair in new[] {
                new[] { "Chrome", @"SOFTWARE\Policies\Google\Chrome" },
                new[] { "Brave", @"SOFTWARE\Policies\BraveSoftware\Brave" },
                new[] { "Chromium", @"SOFTWARE\Policies\Chromium" },
                new[] { "Edge", @"SOFTWARE\Policies\Microsoft\Edge" } })
            {
                var b = new Browser { Name = pair[0], Key = pair[1] };
                b.Values["ForceGoogleSafeSearch"] = 1;
                b.Values["ForceYouTubeRestrict"] = 1;          // moderate restricted mode
                b.Values["BrowserGuestModeEnabled"] = 0;
                b.Values["DnsOverHttpsMode"] = "off";          // must use the (filtered) system DNS
                b.Values["BuiltInDnsClientEnabled"] = 0;       // use the Windows resolver (honours hosts)
                // Proxy extensions and settings cannot send traffic around the filtered DNS: policy beats extensions.
                b.Values["ProxySettings"] = json.Serialize(new Dictionary<string, object> { { "ProxyMode", "system" } });
                if (b.Name == "Edge")
                {
                    b.Values["ForceBingSafeSearch"] = 2;           // strict
                    b.Values["InPrivateModeAvailability"] = 1;     // InPrivate disabled
                    b.Values["StartupBoostEnabled"] = 0;           // no hidden Edge running at sign-in
                }
                else b.Values["IncognitoModeAvailability"] = 1;    // incognito disabled
                if (b.Name == "Brave") b.Values["TorDisabled"] = 1;
                b.Lists["URLBlocklist"] = blocked.ToList();   // a host also blocks its subdomains

                // Developer mode stays allowed: on a home PC, Brave and Edge only run our extension when it is loaded
                // unpacked. The check-in rule closes a browser whose extension is removed or turned off.
                // (Older versions set these; they are removed.)
                b.Optional.UnionWith(new[] { "ExtensionSettings", "DeveloperToolsAvailability", "ExtensionDeveloperModeSettings" });
                // Force-installed where the browser accepts it (enrolled Chrome): no Remove or Disable button.
                // Shared list: entries of other programs (e.g. Extension Guard) are kept.
                b.Shared.Add("ExtensionInstallForcelist");
                b.Lists["ExtensionInstallForcelist"] = extId != null ? new List<string> { extId + ";" + ExtGuard.UpdateUrl } : new List<string>();
                // A store extension installs in every browser without any manual step (Brave refuses self-hosted ones).
                b.Owned.Add(StoreBlockers[b.Name]);
                if (storeBlocker) b.Lists["ExtensionInstallForcelist"].Insert(0, StoreBlockers[b.Name]);
                if (b.Name == "Chrome")
                {
                    b.Optional.Add("CloudManagementEnrollmentToken");
                    if (!string.IsNullOrEmpty(enrollToken)) b.Values["CloudManagementEnrollmentToken"] = enrollToken;
                }
                list.Add(b);
            }

            var ff = new Browser { Name = "Firefox", Key = @"SOFTWARE\Policies\Mozilla\Firefox", Firefox = true };
            ff.Values["DisablePrivateBrowsing"] = 1;
            ff.Values["BlockAboutConfig"] = 1;
            ff.SubKeys["DNSOverHTTPS"] = new Dictionary<string, object> { { "Enabled", 0 }, { "Locked", 1 } };
            ff.SubKeys["Proxy"] = new Dictionary<string, object> { { "Mode", "system" }, { "Locked", 1 } };
            ff.Lists[@"WebsiteFilter\Block"] = blocked.SelectMany(d => new[] { "*://" + d + "/*", "*://*." + d + "/*" }).ToList();
            list.Add(ff);
            return list;
        }

        /// <summary>SHIELDHERO_POLICY_ROOT (e.g. Software\ShieldHeroPCTest) makes tests write under HKCU instead of HKLM.</summary>
        static readonly string TestRoot = Environment.GetEnvironmentVariable("SHIELDHERO_POLICY_ROOT");

        public void Enforce(bool on, IList<string> blocked, string extId, string enrollToken, bool dryRun, List<string> report, bool storeBlocker = true)
        {
            using (var hklm = RegistryKey.OpenBaseKey(TestRoot != null ? RegistryHive.CurrentUser : RegistryHive.LocalMachine, RegistryView.Registry64))
            {
                foreach (var b in Browsers(blocked, extId, enrollToken, storeBlocker))
                {
                    if (TestRoot != null) b.Key = TestRoot + "\\" + b.Key;
                    try
                    {
                        int changes = on ? Apply(hklm, b, dryRun) : Remove(hklm, b, dryRun);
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

        public static int Apply(RegistryKey root, Browser b, bool dryRun)
        {
            int changes = 0;
            RegistryKey key = dryRun ? root.OpenSubKey(b.Key) : root.CreateSubKey(b.Key);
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
                foreach (var l in b.Lists)
                {
                    var current = ReadList(key, l.Key);
                    var wanted = b.Shared.Contains(l.Key) ? Foreign(current, b.Owned).Concat(l.Value).ToList() : l.Value;
                    if (current.SequenceEqual(wanted)) continue;
                    changes++;
                    if (!dryRun)
                    {
                        WriteList(key, l.Key, wanted);
                    }
                }
                // Optional values and lists we set earlier but no longer want.
                if (key != null)
                    foreach (var name in b.Optional)
                    {
                        if (b.Values.ContainsKey(name) || b.Lists.ContainsKey(name)) continue;
                        if (key.GetValue(name) != null) { changes++; if (!dryRun) key.DeleteValue(name, false); }
                        if (HasSubKey(key, name)) { changes++; if (!dryRun) key.DeleteSubKeyTree(name, false); }
                    }
            }
            finally { if (key != null) key.Close(); }
            return changes;
        }

        public static int Remove(RegistryKey root, Browser b, bool dryRun)
        {
            int changes = 0;
            using (var key = root.OpenSubKey(b.Key, !dryRun))
            {
                if (key == null) return 0;
                foreach (var name in b.Values.Keys.Concat(b.Optional))
                    if (key.GetValue(name) != null) { changes++; if (!dryRun) key.DeleteValue(name, false); }
                foreach (var sub in b.SubKeys.Keys.Concat(b.Lists.Keys).Concat(b.Optional).Distinct())
                {
                    if (!HasSubKey(key, sub)) continue;
                    if (b.Shared.Contains(sub))
                    {
                        // Only take our own entries out of a shared list.
                        var current = ReadList(key, sub);
                        var keep = Foreign(current, b.Owned);
                        if (keep.Count == current.Count) continue;
                        changes++;
                        if (!dryRun) WriteList(key, sub, keep);
                        continue;
                    }
                    changes++;
                    if (!dryRun) key.DeleteSubKeyTree(sub, false);
                }
                if (b.Firefox && !dryRun)
                {
                    // Remove the now-empty WebsiteFilter parent.
                    var wf = key.OpenSubKey("WebsiteFilter");
                    if (wf != null) { bool empty = wf.SubKeyCount == 0 && wf.ValueCount == 0; wf.Close(); if (empty) key.DeleteSubKey("WebsiteFilter", false); }
                }
            }
            return changes;
        }

        /// <summary>Entries of a shared list that are not ours (ours point at our local update URL or are in <paramref name="owned"/>).</summary>
        static List<string> Foreign(List<string> current, ICollection<string> owned)
        {
            return current.Where(e => e != null && !e.EndsWith(";" + ExtGuard.UpdateUrl, StringComparison.OrdinalIgnoreCase) && !owned.Contains(e)).ToList();
        }

        static void WriteList(RegistryKey key, string name, List<string> items)
        {
            key.DeleteSubKeyTree(name, false);
            if (items.Count == 0) return;
            using (var nk = key.CreateSubKey(name))
                for (int i = 0; i < items.Count; i++) nk.SetValue((i + 1).ToString(), items[i], RegistryValueKind.String);
        }

        static List<string> ReadList(RegistryKey key, string name)
        {
            var current = new List<string>();
            var lk = key == null ? null : key.OpenSubKey(name);
            if (lk == null) return current;
            using (lk)
            {
                // Values are "1".."n"; anything else (extra or out of order) counts as a difference.
                var names = lk.GetValueNames();
                for (int i = 1; i <= names.Length; i++)
                {
                    var v = lk.GetValue(i.ToString());
                    current.Add(v == null ? null : Convert.ToString(v));
                }
            }
            return current;
        }

        static bool HasSubKey(RegistryKey key, string name)
        {
            var probe = key.OpenSubKey(name);
            if (probe == null) return false;
            probe.Close();
            return true;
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

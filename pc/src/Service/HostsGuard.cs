using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Text;

namespace ShieldHeroPC
{
    /// <summary>
    /// Maintains a managed section in the Windows hosts file: the built-in adult list plus the user's
    /// own sites point nowhere, and search/YouTube hosts point at their SafeSearch addresses.
    /// Works in every app and browser that uses the Windows resolver.
    /// </summary>
    public class HostsGuard
    {
        public const string Begin = "# >>> ShieldHero PC (managed automatically, do not edit)";
        public const string End = "# <<< ShieldHero PC";

        // SHIELDHERO_HOSTS lets tests use a scratch copy instead of the real hosts file.
        public static string HostsPath = Environment.GetEnvironmentVariable("SHIELDHERO_HOSTS") ??
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.System), @"drivers\etc\hosts");

        /// <summary>SafeSearch target -> hosts that should resolve to it.</summary>
        public static readonly Dictionary<string, string[]> SafeMap = new Dictionary<string, string[]>
        {
            { "forcesafesearch.google.com", new[] { "www.google.com", "google.com", "www.google.co.in", "google.co.in", "www.google.co.uk", "google.co.uk" } },
            { "strict.bing.com", new[] { "www.bing.com", "bing.com" } },
            { "safe.duckduckgo.com", new[] { "duckduckgo.com", "www.duckduckgo.com" } },
            { "restrictmoderate.youtube.com", new[] { "www.youtube.com", "m.youtube.com", "youtubei.googleapis.com", "youtube.googleapis.com", "www.youtube-nocookie.com" } },
        };

        readonly List<string> builtIn;

        public HostsGuard(List<string> builtInDomains) { builtIn = builtInDomains; }

        public static List<string> LoadDomains(string file)
        {
            var list = new List<string>();
            if (!File.Exists(file)) return list;
            foreach (var raw in File.ReadAllLines(file))
            {
                var d = raw.Trim().ToLowerInvariant();
                if (d.Length > 0 && !d.StartsWith("#")) list.Add(d);
            }
            return list;
        }

        /// <summary>Resolves SafeSearch addresses (cached in settings; refreshed every 6 h).</summary>
        public static bool RefreshSafeIps(Settings s, long now)
        {
            if (now - s.SafeIpsAt < 6 * 3600 * 1000L && s.SafeIps.Count == SafeMap.Count) return false;
            bool changed = false;
            foreach (var target in SafeMap.Keys)
            {
                try
                {
                    var ips = Dns.GetHostAddresses(target)
                        .Where(a => a.AddressFamily == AddressFamily.InterNetwork || a.AddressFamily == AddressFamily.InterNetworkV6)
                        .Select(a => a.ToString()).Distinct().ToList();
                    if (ips.Count > 0) { s.SafeIps[target] = ips; changed = true; }
                }
                catch { /* offline: keep the cached addresses */ }
            }
            s.SafeIpsAt = now;
            return changed;
        }

        public string BuildSection(IEnumerable<string> custom, Dictionary<string, List<string>> safeIps)
        {
            var sb = new StringBuilder();
            sb.AppendLine(Begin);
            foreach (var kv in SafeMap)
            {
                List<string> ips;
                if (!safeIps.TryGetValue(kv.Key, out ips)) continue;
                // One v4 and one v6 address per host is enough.
                var v4 = ips.FirstOrDefault(i => i.Contains("."));
                var v6 = ips.FirstOrDefault(i => i.Contains(":"));
                foreach (var host in kv.Value)
                {
                    if (v4 != null) sb.Append(v4).Append(' ').AppendLine(host);
                    if (v6 != null) sb.Append(v6).Append(' ').AppendLine(host);
                }
            }
            var all = new SortedSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach (var d in builtIn.Concat(custom))
            {
                var h = d.Trim().ToLowerInvariant();
                if (h.Length == 0 || h.StartsWith(".")) continue;
                all.Add(h);
                if (!h.StartsWith("www.")) all.Add("www." + h);
            }
            foreach (var h in all) sb.Append("0.0.0.0 ").AppendLine(h);
            foreach (var h in all) sb.Append(":: ").AppendLine(h);
            sb.Append(End);
            return sb.ToString();
        }

        /// <summary>Returns the hosts text with our section replaced (or removed when section is null).</summary>
        public static string Merge(string existing, string section)
        {
            var text = existing ?? "";
            int b = text.IndexOf(Begin, StringComparison.Ordinal);
            int e = text.IndexOf(End, StringComparison.Ordinal);
            string outside;
            if (b >= 0 && e > b) outside = text.Substring(0, b).TrimEnd('\r', '\n') + text.Substring(e + End.Length).TrimEnd('\r', '\n');
            else outside = text.TrimEnd('\r', '\n');
            if (section == null) return outside.Length == 0 ? "" : outside + "\r\n";
            return (outside.Length == 0 ? "" : outside + "\r\n\r\n") + section.Replace("\r\n", "\n").Replace("\n", "\r\n") + "\r\n";
        }

        public void Enforce(bool on, Settings s, bool dryRun, List<string> report, IEnumerable<string> extra = null)
        {
            try
            {
                var current = File.Exists(HostsPath) ? File.ReadAllText(HostsPath) : "";
                var wanted = Merge(current, on ? BuildSection(extra == null ? s.CustomBlocked : s.CustomBlocked.Concat(extra).Distinct().ToList(), s.SafeIps) : null);
                bool same = string.Equals(current.Replace("\r\n", "\n").TrimEnd(), wanted.Replace("\r\n", "\n").TrimEnd(), StringComparison.Ordinal);
                if (report != null) report.Add("Hosts: " + (same ? "ok" : (dryRun ? "WOULD update" : "updated")) + " (" + wanted.Split('\n').Length + " lines)");
                if (same || dryRun) return;
                var attrs = File.Exists(HostsPath) ? File.GetAttributes(HostsPath) : FileAttributes.Normal;
                if ((attrs & FileAttributes.ReadOnly) != 0) File.SetAttributes(HostsPath, attrs & ~FileAttributes.ReadOnly);
                File.WriteAllText(HostsPath, wanted, new UTF8Encoding(false));
                if (Environment.GetEnvironmentVariable("SHIELDHERO_HOSTS") == null) DnsGuard.Run("ipconfig.exe", "/flushdns");
                Log.Write(on ? "Hosts file blocklist applied" : "Hosts file blocklist removed");
            }
            catch (Exception e)
            {
                if (report != null) report.Add("Hosts: " + e.Message);
            }
        }
    }
}

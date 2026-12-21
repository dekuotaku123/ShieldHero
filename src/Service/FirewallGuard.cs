using System;
using System.Collections.Generic;
using System.Reflection;

namespace ShieldHeroPC
{
    /// <summary>
    /// Windows Firewall rules that stop apps and browsers from going around the family DNS:
    /// plain DNS (port 53) only to the family resolver, no DNS-over-TLS (853), and no traffic to the
    /// well-known public resolvers (which also serve DNS-over-HTTPS).
    /// </summary>
    public class FirewallGuard
    {
        const string Prefix = "ShieldHero PC - ";
        const int Out = 2, Block = 0, Tcp = 6, Udp = 17, Any = 256;

        public static readonly string[] PublicResolvers =
        {
            "8.8.8.8", "8.8.4.4", "2001:4860:4860::8888", "2001:4860:4860::8844",              // Google
            "1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001",              // Cloudflare (unfiltered)
            "1.1.1.2", "1.0.0.2", "2606:4700:4700::1112", "2606:4700:4700::1002",              // Cloudflare (malware only)
            "9.9.9.9", "149.112.112.112", "9.9.9.10", "149.112.112.10", "2620:fe::fe", "2620:fe::9",  // Quad9
            "208.67.222.222", "208.67.220.220", "208.67.222.2", "208.67.220.2",                  // OpenDNS
            "94.140.14.14", "94.140.15.15", "94.140.14.140", "94.140.14.141",                    // AdGuard
            "76.76.2.0", "76.76.10.0", "76.76.2.2", "76.76.10.2",                                // Control D
            "185.228.168.9", "185.228.169.9", "45.90.28.0", "45.90.30.0",                        // CleanBrowsing, NextDNS
            "8.26.56.26", "8.20.247.20", "64.6.64.6", "64.6.65.6", "4.2.2.1", "4.2.2.2",
            "77.88.8.8", "77.88.8.1", "223.5.5.5", "223.6.6.6", "119.29.29.29", "180.76.76.76",
            "156.154.70.1", "156.154.71.1", "84.200.69.80", "84.200.70.40", "195.46.39.39", "195.46.39.40",
        };

        /// <summary>Every address except the family resolvers (firewall block rules beat allow rules).</summary>
        public const string NotFamily =
            "0.0.0.0-1.0.0.2,1.0.0.4-1.1.1.2,1.1.1.4-255.255.255.255," +
            "::-2606:4700:4700::1002,2606:4700:4700::1004-2606:4700:4700::1112,2606:4700:4700::1114-ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff";

        class RuleSpec { public string Name; public int Protocol; public string Ports; public string Addresses; }

        static List<RuleSpec> Rules()
        {
            return new List<RuleSpec>
            {
                new RuleSpec { Name = Prefix + "block public DNS resolvers", Protocol = Any, Addresses = string.Join(",", PublicResolvers) },
                new RuleSpec { Name = Prefix + "block DNS over TLS", Protocol = Tcp, Ports = "853" },
                new RuleSpec { Name = Prefix + "DNS only via family filter (UDP)", Protocol = Udp, Ports = "53", Addresses = NotFamily },
                new RuleSpec { Name = Prefix + "DNS only via family filter (TCP)", Protocol = Tcp, Ports = "53", Addresses = NotFamily },
            };
        }

        public void Enforce(bool on, bool dryRun, List<string> report)
        {
            object policy;
            try { policy = Activator.CreateInstance(Type.GetTypeFromProgID("HNetCfg.FwPolicy2")); }
            catch (Exception e) { if (report != null) report.Add("Firewall: unavailable (" + e.Message + ")"); return; }
            var rules = Get(policy, "Rules");
            int changes = 0;
            if (on)
            {
                // Keep the firewall itself switched on for all profiles (domain, private, public).
                foreach (var profile in new[] { 1, 2, 4 })
                {
                    try
                    {
                        if (!(bool)policy.GetType().InvokeMember("FirewallEnabled", BindingFlags.GetProperty, null, policy, new object[] { profile }))
                        {
                            changes++;
                            if (!dryRun) policy.GetType().InvokeMember("FirewallEnabled", BindingFlags.SetProperty, null, policy, new object[] { profile, true });
                        }
                    }
                    catch { }
                }
                foreach (var spec in Rules())
                {
                    var existing = Find(rules, spec.Name);
                    if (existing != null && Matches(existing, spec)) continue;
                    changes++;
                    if (dryRun) continue;
                    if (existing != null) Call(rules, "Remove", spec.Name);
                    var r = Activator.CreateInstance(Type.GetTypeFromProgID("HNetCfg.FWRule"));
                    Set(r, "Name", spec.Name);
                    Set(r, "Description", "Added by ShieldHero PC. Turn ShieldHero off in its app to remove.");
                    Set(r, "Grouping", "ShieldHero PC");
                    Set(r, "Protocol", spec.Protocol);
                    if (spec.Ports != null) Set(r, "RemotePorts", spec.Ports);
                    if (spec.Addresses != null) Set(r, "RemoteAddresses", spec.Addresses);
                    Set(r, "Direction", Out);
                    Set(r, "Action", Block);
                    Set(r, "Profiles", 0x7FFFFFFF);
                    Set(r, "Enabled", true);
                    Call(rules, "Add", r);
                }
            }
            else
            {
                foreach (var spec in Rules())
                    if (Find(rules, spec.Name) != null) { changes++; if (!dryRun) Call(rules, "Remove", spec.Name); }
            }
            if (report != null) report.Add("Firewall: " + (changes == 0 ? "ok" : (dryRun ? "WOULD change " : "changed ") + changes));
            if (changes > 0 && !dryRun) Log.Write((on ? "Firewall rules applied" : "Firewall rules removed") + " (" + changes + ")");
        }

        static bool Matches(object rule, RuleSpec spec)
        {
            try
            {
                return (bool)Get(rule, "Enabled")
                    && Convert.ToInt32(Get(rule, "Action")) == Block
                    && Convert.ToInt32(Get(rule, "Direction")) == Out
                    && Convert.ToInt32(Get(rule, "Protocol")) == spec.Protocol;
            }
            catch { return false; }
        }

        static object Find(object rules, string name)
        {
            try { return Call(rules, "Item", name); } catch { return null; }
        }

        static object Get(object o, string prop) { return o.GetType().InvokeMember(prop, BindingFlags.GetProperty, null, o, null); }
        static void Set(object o, string prop, object v) { o.GetType().InvokeMember(prop, BindingFlags.SetProperty, null, o, new[] { v }); }
        static object Call(object o, string method, params object[] args) { return o.GetType().InvokeMember(method, BindingFlags.InvokeMethod, null, o, args); }
    }
}

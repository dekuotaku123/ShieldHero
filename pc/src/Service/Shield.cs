using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net.NetworkInformation;
using System.Text.RegularExpressions;
using System.Threading;

namespace ShieldHeroPC
{
    /// <summary>The protection engine: applies every guard on a timer and when the network changes.</summary>
    public class Shield : IDisposable
    {
        public const int TickMs = 15000;
        readonly DnsGuard dns = new DnsGuard();
        readonly PolicyGuard policies = new PolicyGuard();
        readonly FirewallGuard firewall = new FirewallGuard();
        readonly HostsGuard hosts;
        public readonly BrowserGuard Browsers = new BrowserGuard();
        public readonly ExtGuard Ext = new ExtGuard();
        public readonly List<string> BuiltIn;
        readonly object gate = new object();
        Timer timer;
        Settings settings;
        Challenge challenge;
        bool? lastActive;
        /// <summary>Demo mode: the control page works, but every guard only reports (nothing on the PC changes).</summary>
        public bool Simulate;
        int tickCount;

        public Shield()
        {
            BuiltIn = HostsGuard.LoadDomains(Path.Combine(Paths.InstallDir, "adult-domains.txt"));
            hosts = new HostsGuard(BuiltIn);
            settings = Store.Load();
        }

        public static long Now { get { return DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(); } }

        public void Start()
        {
            Log.Write("ShieldHero PC started (" + BuiltIn.Count + " built-in sites)");
            if (!Simulate) Browsers.Start();
            NetworkChange.NetworkAddressChanged += (s, e) => Kick(2000);
            NetworkChange.NetworkAvailabilityChanged += (s, e) => Kick(2000);
            timer = new Timer(_ => Tick(false, null), null, 0, TickMs);
        }

        void Kick(int delayMs) { if (timer != null) timer.Change(delayMs, TickMs); }

        /// <summary>One enforcement pass. With dryRun nothing is changed; the report says what would be.</summary>
        public void Tick(bool dryRun, List<string> report)
        {
            if (Simulate) dryRun = true;
            if (!Monitor.TryEnter(gate, dryRun ? 30000 : 0)) return;
            try
            {
                var now = Now;
                var s = settings;
                bool active = s.Active(now);
                bool changed = lastActive != active;
                if (changed && !dryRun)
                {
                    Log.Write(active ? "Protection is ON" : (s.Enabled ? "Protection paused until " + DateTimeOffset.FromUnixTimeMilliseconds(s.PausedUntil).ToLocalTime().ToString("HH:mm") : "Protection is OFF"));
                    Lockdown.Apply(s.Enabled);
                }
                if (active && HostsGuard.RefreshSafeIps(s, now) && !dryRun) Store.Save(s);

                dns.Enforce(active && s.LockDns, dryRun, report);
                bool extReady = dryRun ? Ext.Id != null : Ext.Prepare();   // a dry run writes nothing, not even the key
                if (report != null) report.Add("Browser extension: " + (extReady ? "ready, id " + Ext.Id : (Ext.Error != null ? "not available (" + Ext.Error + ")" : "not packed yet (the service packs it when it runs)")));
                policies.Enforce(active, Blocked(s), extReady ? Ext.Id : null, s.ChromeEnrollToken, dryRun, report);
                hosts.Enforce(active, s, dryRun, report);
                // Firewall checks spawn COM calls; every 2 minutes is plenty unless the state changed.
                if (changed || dryRun || tickCount % 8 == 0) firewall.Enforce(active && s.LockDns, dryRun, report);

                Browsers.Active = active && s.BlockOtherBrowsers;
                Browsers.SetRequire(extReady ? s.RequireExtension : new List<string>());
                if (changed && active && !dryRun) Browsers.ResetGrace();   // the extension is being reinstalled
                if (dryRun || (changed && Browsers.Active)) Browsers.Sweep(dryRun, report);
                if (dryRun) Browsers.CheckExtension(true, report);
                if (!dryRun) { lastActive = active; tickCount++; }
            }
            catch (Exception e) { Log.Write("Enforcement error: " + e.Message); }
            finally { Monitor.Exit(gate); }
        }

        /// <summary>Sites for the browser block lists (the user's own list; built-ins are in hosts).</summary>
        static List<string> Blocked(Settings s) { return s.CustomBlocked.ToList(); }

        // ---- API used by the control page --------------------------------------------------------

        public Dictionary<string, object> Status()
        {
            var s = settings;
            var now = Now;
            var adapters = new List<object>();
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up || ni.NetworkInterfaceType == NetworkInterfaceType.Loopback || ni.NetworkInterfaceType == NetworkInterfaceType.Tunnel) continue;
                var v4 = ni.GetIPProperties().DnsAddresses.Where(a => a.AddressFamily == System.Net.Sockets.AddressFamily.InterNetwork).Select(a => a.ToString()).ToList();
                adapters.Add(new Dictionary<string, object> { { "name", ni.Name }, { "dns", string.Join(", ", v4) }, { "locked", v4.Count > 0 && v4[0] == DnsGuard.V4[0] } });
            }
            return new Dictionary<string, object>
            {
                { "enabled", s.Enabled }, { "pausedUntil", s.PausedUntil }, { "now", now }, { "active", s.Active(now) },
                { "lockDns", s.LockDns }, { "blockOtherBrowsers", s.BlockOtherBrowsers },
                { "custom", s.CustomBlocked }, { "builtInCount", BuiltIn.Count }, { "adapters", adapters },
                { "events", Log.Recent(40) }, { "challengeLines", s.ChallengeLines },
                { "extId", Ext.Id }, { "extError", Ext.Error }, { "extFolder", ExtGuard.UnpackedDir }, { "requireExtension", s.RequireExtension },
                { "chromeEnrolled", !string.IsNullOrEmpty(s.ChromeEnrollToken) }, { "checkedIn", Browsers.CheckedIn() }, { "browsers", Browsers.Inventory() },
            };
        }

        /// <summary>What the browser extension needs. Nothing secret: the built-in keywords and your own sites.</summary>
        public Dictionary<string, object> ExtConfig()
        {
            var s = settings;
            bool active = s.Active(Now);
            return new Dictionary<string, object>
            {
                { "active", active }, { "custom", active ? s.CustomBlocked : new List<string>() },
                { "keywords", active ? Ext.Keywords : new List<string>() }, { "scanPages", active },
            };
        }

        public Dictionary<string, object> NewChallenge()
        {
            lock (gate) challenge = Challenge.Create(settings.ChallengeLines, Now);
            return new Dictionary<string, object> { { "id", challenge.Id }, { "text", challenge.Text } };
        }

        bool Passed(string id, string answer)
        {
            lock (gate)
            {
                var c = challenge;
                if (c == null || !c.Accepts(id, answer, Now)) return false;
                challenge = null;   // single use
                return true;
            }
        }

        /// <summary>Browsers that can be made to require our extension (Firefox would need a Mozilla-signed build).</summary>
        public static readonly HashSet<string> RequirableBrowsers = new HashSet<string> { "Chrome", "Brave", "Edge", "Firefox" };

        public static string CleanDomain(string input)
        {
            var d = (input ?? "").Trim().ToLowerInvariant();
            d = Regex.Replace(d, @"^[a-z]+://", "");
            d = d.Split('/', '?', '#')[0].Split(':')[0];
            if (d.StartsWith("www.")) d = d.Substring(4);
            return Regex.IsMatch(d, @"^([a-z0-9-]+\.)+[a-z0-9-]{2,}$") ? d : null;
        }

        /// <summary>Returns null on success or an error message.</summary>
        public string Apply(string action, Dictionary<string, object> body)
        {
            Func<string, string> str = k => body != null && body.ContainsKey(k) && body[k] != null ? Convert.ToString(body[k]) : null;
            bool weakening = action == "pause" || action == "off" || action == "remove" ||
                             (action == "setting" && str("value") == "False") || (action == "enroll" && string.IsNullOrWhiteSpace(str("token"))) || (action == "lines" && Convert.ToInt32(str("value") ?? "5") < settings.ChallengeLines);
            if (weakening && !Passed(str("id"), str("answer"))) return "The typed text does not match. Try again.";
            var s = Store.Load();
            switch (action)
            {
                case "add":
                {
                    var d = CleanDomain(str("domain"));
                    if (d == null) return "That does not look like a website address.";
                    if (!s.CustomBlocked.Contains(d)) s.CustomBlocked.Add(d);
                    Log.Write("Added to blocklist: " + d);
                    break;
                }
                case "remove":
                {
                    var d = CleanDomain(str("domain"));
                    s.CustomBlocked.Remove(d);
                    Log.Write("Removed from blocklist: " + d);
                    break;
                }
                case "pause":
                {
                    int minutes = Math.Max(5, Math.Min(120, Convert.ToInt32(str("minutes") ?? "15")));
                    s.PausedUntil = Now + minutes * 60000L;
                    Log.Write("Paused for " + minutes + " minutes (challenge passed)");
                    break;
                }
                case "resume":
                    s.PausedUntil = 0; s.Enabled = true;
                    break;
                case "off":
                    s.Enabled = false;
                    Log.Write("Turned off with the challenge; ShieldHero PC can now be uninstalled");
                    break;
                case "on":
                    s.Enabled = true; s.PausedUntil = 0;
                    break;
                case "setting":
                {
                    bool v = str("value") == "True";
                    if (str("key") == "lockDns") s.LockDns = v;
                    else if (str("key") == "blockOtherBrowsers") s.BlockOtherBrowsers = v;
                    else if (RequirableBrowsers.Contains(str("key") ?? ""))
                    {
                        s.RequireExtension.Remove(str("key"));
                        if (v) s.RequireExtension.Add(str("key"));
                    }
                    else return "Unknown setting";
                    Log.Write("Setting " + str("key") + " = " + v);
                    break;
                }
                case "enroll":
                {
                    var t = (str("token") ?? "").Trim();
                    if (t.Length > 0 && !Regex.IsMatch(t, @"^[A-Za-z0-9_\-]{8,200}$")) return "That does not look like an enrollment token.";
                    s.ChromeEnrollToken = t.Length > 0 ? t : null;
                    Log.Write(t.Length > 0 ? "Chrome Enterprise Core enrollment token set" : "Chrome enrollment token removed (challenge passed)");
                    break;
                }
                case "lines":
                    s.ChallengeLines = Math.Max(5, Math.Min(10, Convert.ToInt32(str("value") ?? "5")));
                    break;
                default:
                    return "Unknown action";
            }
            Store.Save(s);
            settings = s;
            Kick(0);
            return null;
        }

        public void Dispose()
        {
            if (timer != null) timer.Dispose();
            Browsers.Dispose();
        }
    }
}

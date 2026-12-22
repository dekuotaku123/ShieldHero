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
        /// <summary>Shared blocklist and whitelist from GitHub (also used by ShieldHero Android and Linux).</summary>
        public readonly ListSync Lists;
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
            Lists = new ListSync(Paths.DataDir, HostsGuard.LoadDomains(Path.Combine(Paths.InstallDir, "whitelist-builtin.txt")), BuiltIn);
            Lists.Changed = () => Kick(0);
        }

        public static long Now { get { return DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(); } }

        public void Start()
        {
            Log.Write("ShieldHero PC started (" + BuiltIn.Count + " built-in sites)");
            if (settings.InstalledAt == 0 && !Simulate)
            {
                // First run: the trial day starts now (turning off needs only the short challenge until it ends).
                var s = Store.Load();
                s.InstalledAt = Now;
                try { Store.Save(s); settings = s; } catch { }
            }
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
                if (!dryRun) Lists.MaybeCheck(now, false);   // GitHub lists: every 3 h, in the background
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
                hosts.Enforce(active, s, dryRun, report, Lists.Blocked());
                // Firewall checks spawn COM calls; every 2 minutes is plenty unless the state changed.
                if (changed || dryRun || tickCount % 8 == 0) firewall.Enforce(active && s.LockDns, dryRun, report);

                Browsers.Active = active && s.BlockOtherBrowsers;
                // Which extension counts in a browser's profiles: ShieldHero's own.
                var profileIds = new Dictionary<string, string[]>();
                foreach (var b in new[] { "Chrome", "Brave", "Edge" })
                {
                    var ids = new List<string>();
                    if (extReady) ids.Add(Ext.Id);
                    profileIds[b] = ids.ToArray();
                }
                Browsers.ProfileIds = profileIds;
                Browsers.SetRequire(s.RequireExtension);
                if (changed && active && !dryRun) Browsers.ResetGrace();   // the extension is being reinstalled
                if (dryRun || (changed && Browsers.Active)) Browsers.Sweep(dryRun, report);
                if (dryRun) Browsers.CheckExtension(true, report);
                if (!dryRun) { lastActive = active; tickCount++; }
            }
            catch (Exception e) { Log.Write("Enforcement error: " + e.Message); }
            finally { Monitor.Exit(gate); }
        }

        /// <summary>Sites for the browser block lists: the user's own list plus the shared GitHub list (built-ins are in hosts).</summary>
        List<string> Blocked(Settings s) { return s.CustomBlocked.Concat(Lists.Blocked()).Distinct().ToList(); }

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
                { "custom", s.CustomBlocked }, { "builtInCount", BuiltIn.Count }, { "lists", Lists.StatusInfo() }, { "adapters", adapters },
                { "events", Log.Recent(40) }, { "challengeLines", s.ChallengeLines },
                { "trialUntil", s.InstalledAt > 0 ? s.InstalledAt + TrialMs : 0 }, { "offWords", OffWords },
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
                { "active", active }, { "custom", active ? Blocked(s) : new List<string>() },
                { "allowPaths", active ? Lists.AllowPaths() : new List<string>() },
                { "build", Ext.Id != null ? Ext.Build : "" },
                { "keywords", active ? Ext.Keywords : new List<string>() }, { "scanPages", active },
            };
        }

        /// <summary>Words to type to turn protection off (after the first day).</summary>
        public const int OffWords = 250;
        public const long TrialMs = 24 * 3600 * 1000L;

        /// <summary>During the first day after install, turning off needs only the short challenge (a way back if something breaks).</summary>
        public bool InTrial(long now) { var s = settings; return s.InstalledAt > 0 && now < s.InstalledAt + TrialMs; }

        string challengeAction;

        /// <summary>A challenge for one action: 250 words to turn off (after the trial day), the short one otherwise.</summary>
        public Dictionary<string, object> NewChallenge(string action)
        {
            var now = Now;
            Challenge c = action == "off" && !InTrial(now) ? Challenge.CreateWords(OffWords, now) : Challenge.Create(settings.ChallengeLines, now);
            lock (gate) { challenge = c; challengeAction = action; }
            return new Dictionary<string, object>
            {
                { "id", c.Id }, { "image", Convert.ToBase64String(c.RenderPng()) }, { "words", c.WordCount },
                { "minSeconds", c.MinMs / 1000 }, { "expiresAt", c.ExpiresAt },
            };
        }

        /// <summary>Null when the typed answer is accepted for this action (single use), otherwise why not.</summary>
        string Passed(string id, string answer, string action)
        {
            lock (gate)
            {
                var c = challenge;
                if (c == null || challengeAction != action) return "Start the challenge again.";
                var err = c.Check(id, answer, Now);
                if (err != null) return err;
                challenge = null;   // single use
                return null;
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
            if (weakening) { var why = Passed(str("id"), str("answer"), action); if (why != null) return why; }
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
                case "listsCheck":
                    Lists.MaybeCheck(Now, true);
                    return null;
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

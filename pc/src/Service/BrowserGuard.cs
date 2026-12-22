using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Management;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using Microsoft.Win32;

namespace ShieldHeroPC
{
    public enum BrowserKind { NotBrowser, Managed, Unmanaged }

    /// <summary>
    /// Watches process starts (event driven). Brave, Chrome, Edge and Firefox are covered by policies, but
    /// only genuine, vendor-signed copies count; any other browser (Opera, Vivaldi, Tor Browser, portable
    /// Chromium/Firefox builds, ...) is closed as soon as it starts, because it could ignore the policies.
    /// For browsers in <see cref="Require"/> a second rule applies: the browser stays open only while our
    /// extension checks in from inside it (see <see cref="NoteHello"/>).
    /// </summary>
    public class BrowserGuard : IDisposable
    {
        // Browsers covered by HKLM policies: exe name, install folder, name, code-signing publisher.
        static readonly string[][] Managed =
        {
            new[] { "chrome.exe", @"\google\chrome", "Chrome", "Google LLC" },
            new[] { "brave.exe", @"\bravesoftware\", "Brave", "Brave Software, Inc." },
            new[] { "msedge.exe", @"\microsoft\edge", "Edge", "Microsoft Corporation" },
            new[] { "firefox.exe", @"\mozilla firefox\", "Firefox", "Mozilla Corporation" },
        };

        /// <summary>Tests on fake browser files turn the signature check off.</summary>
        public static bool VerifySignatures = true;

        // Not browsers even though they embed a browser engine.
        static readonly HashSet<string> Ignore = new HashSet<string>(StringComparer.OrdinalIgnoreCase)
        {
            "msedgewebview2.exe", "thunderbird.exe", "betterbird.exe", "steamwebhelper.exe", "spotify.exe",
            "chrome_proxy.exe", "chrome_pwa_launcher.exe", "brave_vpn_helper.exe", "elevation_service.exe",
            "notification_helper.exe", "setup.exe", "updater.exe", "crashpad_handler.exe", "pingsender.exe",
            "plugin-container.exe", "default-browser-agent.exe", "maintenanceservice.exe", "identity_helper.exe",
            "cookie_exporter.exe", "msedge_proxy.exe", "pwahelper.exe",
        };

        static readonly HashSet<string> KnownOther = new HashSet<string>(StringComparer.OrdinalIgnoreCase)
        {
            "opera.exe", "opera_gx.exe", "vivaldi.exe", "waterfox.exe", "librewolf.exe", "floorp.exe", "zen.exe",
            "palemoon.exe", "basilisk.exe", "seamonkey.exe", "thorium.exe", "chromium.exe", "iridium.exe",
            "ucbrowser.exe", "maxthon.exe", "avastbrowser.exe", "avgbrowser.exe", "ccleanerbrowser.exe",
            "epic.exe", "slimjet.exe", "dragon.exe", "torch.exe", "whale.exe", "qqbrowser.exe", "360chrome.exe",
            "360se.exe", "sogouexplorer.exe", "duckduckgo.exe", "mullvadbrowser.exe", "k-meleon.exe", "midori.exe",
            "falkon.exe", "qutebrowser.exe", "sidekick.exe", "wavebox.exe", "mercury.exe", "supermium.exe",
            "catsxp.exe", "arc.exe", "yandex.exe", "ghostery.exe", "comet.exe", "aloha.exe", "tor.exe",
            // Internet Explorer and browsers built as desktop apps (Electron), which the engine-file check lets through.
            "iexplore.exe", "min.exe", "beaker browser.exe", "wexond.exe", "colibri.exe", "browservice.exe",
        };

        /// <summary>
        /// Browsers registered with Windows (the list used to pick a default browser), by exe path. Any registered browser
        /// that is not one of the policy browsers is closed, whatever it is called. Refreshed by <see cref="RefreshRegistered"/>.
        /// </summary>
        public static volatile HashSet<string> Registered = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        /// <summary>Reads the registered browsers (machine and every loaded user profile). Returns true when the list changed.</summary>
        public static bool RefreshRegistered()
        {
            var found = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            Action<RegistryKey, string> scan = (root, path) =>
            {
                try
                {
                    using (var k = root.OpenSubKey(path))
                    {
                        if (k == null) return;
                        foreach (var name in k.GetSubKeyNames())
                            using (var cmd = k.OpenSubKey(name + @"\shell\open\command"))
                            {
                                var exe = ExeFromCommand(cmd == null ? null : Convert.ToString(cmd.GetValue("")));
                                if (exe != null) found.Add(exe);
                            }
                    }
                }
                catch { }
            };
            using (var hklm = RegistryKey.OpenBaseKey(RegistryHive.LocalMachine, RegistryView.Registry64))
            {
                scan(hklm, @"SOFTWARE\Clients\StartMenuInternet");
                scan(hklm, @"SOFTWARE\WOW6432Node\Clients\StartMenuInternet");
            }
            try
            {
                foreach (var sid in Registry.Users.GetSubKeyNames())
                    if (!sid.EndsWith("_Classes")) scan(Registry.Users, sid + @"\SOFTWARE\Clients\StartMenuInternet");
            }
            catch { }
            // Apps that register to open http/https links are browsers too, even without the browser list entry.
            foreach (var exe in LinkHandlers()) found.Add(exe);
            foreach (var exe in StoreLinkHandlers()) found.Add(exe);
            if (found.SetEquals(Registered)) return false;
            Registered = found;
            return true;
        }

        /// <summary>Desktop apps that declare http/https URL associations (SOFTWARE\RegisteredApplications capabilities).</summary>
        static List<string> LinkHandlers()
        {
            var result = new List<string>();
            var roots = new List<KeyValuePair<RegistryKey, string>>();   // (root, prefix) pairs: machine and each user
            var hklm = RegistryKey.OpenBaseKey(RegistryHive.LocalMachine, RegistryView.Registry64);
            roots.Add(new KeyValuePair<RegistryKey, string>(hklm, ""));
            try { foreach (var sid in Registry.Users.GetSubKeyNames()) if (!sid.EndsWith("_Classes")) roots.Add(new KeyValuePair<RegistryKey, string>(Registry.Users, sid + "\\")); } catch { }
            foreach (var r in roots)
            {
                try
                {
                    using (var apps = r.Key.OpenSubKey(r.Value + @"SOFTWARE\RegisteredApplications"))
                    {
                        if (apps == null) continue;
                        foreach (var name in apps.GetValueNames())
                        {
                            var capPath = Convert.ToString(apps.GetValue(name));
                            if (string.IsNullOrEmpty(capPath)) continue;
                            using (var urls = r.Key.OpenSubKey(r.Value + capPath.TrimStart('\\') + @"\URLAssociations"))
                            {
                                if (urls == null) continue;
                                var progId = Convert.ToString(urls.GetValue("https") ?? urls.GetValue("http"));
                                if (string.IsNullOrEmpty(progId)) continue;
                                var exe = ProgIdExe(r.Key, r.Value, progId);
                                if (exe != null) result.Add(exe);
                            }
                        }
                    }
                }
                catch { }
            }
            hklm.Dispose();
            return result;
        }

        static string ProgIdExe(RegistryKey root, string prefix, string progId)
        {
            foreach (var classes in new[] { prefix + @"SOFTWARE\Classes\", prefix.Length > 0 ? prefix.TrimEnd('\\') + "_Classes\\" : null })
            {
                if (classes == null) continue;
                try
                {
                    var key = classes.EndsWith("_Classes\\") ? Registry.Users.OpenSubKey(classes + progId + @"\shell\open\command") : root.OpenSubKey(classes + progId + @"\shell\open\command");
                    if (key == null) continue;
                    using (key) { var exe = ExeFromCommand(Convert.ToString(key.GetValue(""))); if (exe != null) return exe; }
                }
                catch { }
            }
            return null;
        }

        static readonly Dictionary<string, List<string>> storeCache = new Dictionary<string, List<string>>(StringComparer.OrdinalIgnoreCase);

        /// <summary>Microsoft Store apps whose manifest declares the http or https protocol (cached per package folder).</summary>
        static List<string> StoreLinkHandlers()
        {
            var folders = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            var appsRoot = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "WindowsApps");
            try { foreach (var d in Directory.GetDirectories(appsRoot)) folders.Add(d); } catch { }   // works as SYSTEM
            string[] sids;
            try { sids = Registry.Users.GetSubKeyNames(); } catch { sids = new string[0]; }
            foreach (var sid in sids)
            {
                if (sid.EndsWith("_Classes")) continue;
                try
                {
                    // Per-user package list (readable without admin rights). One unreadable profile must not stop the rest.
                    using (var pk = Registry.Users.OpenSubKey(sid + @"\Software\Classes\Local Settings\Software\Microsoft\Windows\CurrentVersion\AppModel\Repository\Packages"))
                        if (pk != null)
                            foreach (var name in pk.GetSubKeyNames())
                                using (var one = pk.OpenSubKey(name))
                                {
                                    var root = one == null ? null : Convert.ToString(one.GetValue("PackageRootFolder"));
                                    if (!string.IsNullOrEmpty(root)) folders.Add(root.TrimEnd('\\'));
                                }
                }
                catch { }
            }
            var result = new List<string>();
            lock (storeCache)
            {
                foreach (var folder in folders)
                {
                    List<string> exes;
                    if (!storeCache.TryGetValue(folder, out exes)) { exes = ManifestLinkHandlers(folder); storeCache[folder] = exes; }
                    result.AddRange(exes);
                }
            }
            return result;
        }

        /// <summary>Executables of a package's applications that handle http/https links, from its AppxManifest.xml.</summary>
        public static List<string> ManifestLinkHandlers(string folder)
        {
            var result = new List<string>();
            try
            {
                var file = Path.Combine(folder, "AppxManifest.xml");
                if (!File.Exists(file)) return result;
                var doc = new System.Xml.XmlDocument();
                doc.Load(file);
                foreach (System.Xml.XmlNode app in doc.GetElementsByTagName("Application"))
                {
                    var exe = app.Attributes == null || app.Attributes["Executable"] == null ? null : app.Attributes["Executable"].Value;
                    if (string.IsNullOrEmpty(exe)) continue;
                    bool web = false;
                    foreach (System.Xml.XmlNode n in ((System.Xml.XmlElement)app).GetElementsByTagName("*"))
                        if (n.LocalName == "Protocol" && n.Attributes != null && n.Attributes["Name"] != null)
                        {
                            var proto = n.Attributes["Name"].Value.ToLowerInvariant();
                            if (proto == "http" || proto == "https") web = true;
                        }
                    if (web) result.Add(Path.Combine(folder, exe.Replace('/', '\\')));
                }
            }
            catch { }
            return result;
        }

        /// <summary>The exe path from a registry command line such as "C:\x\b.exe" --flag or C:\x\b.exe %1.</summary>
        public static string ExeFromCommand(string command)
        {
            if (string.IsNullOrWhiteSpace(command)) return null;
            command = Environment.ExpandEnvironmentVariables(command.Trim());
            string exe;
            if (command.StartsWith("\"")) { int end = command.IndexOf('"', 1); exe = end > 1 ? command.Substring(1, end - 1) : null; }
            else { int at = command.IndexOf(".exe", StringComparison.OrdinalIgnoreCase); exe = at > 0 ? command.Substring(0, at + 4) : null; }
            return exe != null && exe.EndsWith(".exe", StringComparison.OrdinalIgnoreCase) ? exe : null;
        }

        readonly Dictionary<string, BrowserKind> cache = new Dictionary<string, BrowserKind>(StringComparer.OrdinalIgnoreCase);
        ManagementEventWatcher watcher;
        public volatile bool Active;
        /// <summary>Test mode with --enforce: the check-in rule closes browsers even though the other guards only simulate.</summary>
        public volatile bool EnforceCheckIn;

        // ---- extension check-in rule ----
        public long GraceMs = 90000;    // a starting browser gets this long to load our extension
        public long StaleMs = 150000;   // the extension checks in every 30 s; silence this long means it is gone
        public const int CheckMs = 5000;
        /// <summary>Extension ids that count in a browser's profiles (the store blocker; our own extension), per browser.</summary>
        public volatile Dictionary<string, string[]> ProfileIds = new Dictionary<string, string[]>();
        /// <summary>Browsers ("Chrome", "Brave", "Edge") whose main process must check in. Empty: rule off.</summary>
        public volatile HashSet<string> Require = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        readonly Dictionary<int, long[]> hellos = new Dictionary<int, long[]>();   // main pid -> { start time, last check-in }
        long since = Shield.Now;               // grace also counts from when the rule (or protection) came on
        Thread checker;
        volatile bool stopping;

        public static BrowserKind Classify(string path)
        {
            if (string.IsNullOrEmpty(path)) return BrowserKind.NotBrowser;
            var lower = path.ToLowerInvariant();
            var name = Path.GetFileName(lower);
            var dir = Path.GetDirectoryName(lower) ?? "";
            if (Ignore.Contains(name)) return BrowserKind.NotBrowser;
            if (lower.StartsWith(Environment.GetFolderPath(Environment.SpecialFolder.Windows).ToLowerInvariant() + "\\")) return BrowserKind.NotBrowser;
            foreach (var m in Managed)
                if (name == m[0] && lower.Contains(m[1]))
                {
                    if (!VerifySignatures || Signer.Publisher(path) == m[3]) return BrowserKind.Managed;
                    return BrowserKind.Unmanaged;   // a renamed or modified copy in the right folder
                }
            if (KnownOther.Contains(name)) return BrowserKind.Unmanaged;
            if (name == "browser.exe" && lower.Contains("yandex")) return BrowserKind.Unmanaged;
            if (Registered.Contains(path)) return BrowserKind.Unmanaged;   // a browser Windows knows about, not one of ours
            if (CallsItselfBrowser(path, lower)) return BrowserKind.Unmanaged;
            // Generic engine detection: Chromium browsers ship *_elf.dll (CEF apps also ship libcef.dll),
            // Gecko browsers ship xul.dll.
            try
            {
                if (File.Exists(Path.Combine(dir, "xul.dll"))) return BrowserKind.Unmanaged;
                if (!File.Exists(Path.Combine(dir, "libcef.dll")) && HasElf(dir)) return BrowserKind.Unmanaged;
            }
            catch { }
            return BrowserKind.NotBrowser;
        }

        /// <summary>"Chrome", "Brave", "Edge" or "Firefox" for a policy browser's path, otherwise null.</summary>
        public static string BrowserName(string path)
        {
            if (string.IsNullOrEmpty(path)) return null;
            var lower = path.ToLowerInvariant();
            var name = Path.GetFileName(lower);
            foreach (var m in Managed)
                if (name == m[0] && lower.Contains(m[1])) return m[2];
            return null;
        }

        // Vendor folders of the allowed browsers: their updaters and helpers may mention "browser" in their details.
        static readonly string[] VendorDirs = { @"\google\", @"\bravesoftware\", @"\microsoft\edge", @"\mozilla", @"\microsoft\edgeupdate" };

        /// <summary>
        /// A program whose file name or file details (description, product name) say "browser", e.g. a small browser
        /// that draws pages with Windows' WebView2 and never registers as a browser. The allowed browsers' own
        /// folders are exempt.
        /// </summary>
        public static bool CallsItselfBrowser(string path, string lower)
        {
            foreach (var v in VendorDirs) if (lower.Contains(v)) return false;
            if (Path.GetFileName(lower).Contains("browser")) return true;
            try
            {
                var info = FileVersionInfo.GetVersionInfo(path);
                foreach (var text in new[] { info.FileDescription, info.ProductName })
                    if (text != null && text.IndexOf("browser", StringComparison.OrdinalIgnoreCase) >= 0) return true;
            }
            catch { }
            return false;
        }

        /// <summary>Every browser found on this PC (registered with Windows or running) and what ShieldHero does with it.</summary>
        public List<Dictionary<string, object>> Inventory()
        {
            var paths = new HashSet<string>(Registered, StringComparer.OrdinalIgnoreCase);
            foreach (var p in Process.GetProcesses())
            {
                try { var path = ImagePath(p.Id); if (path != null && ClassifyCached(path) != BrowserKind.NotBrowser) paths.Add(path); }
                catch { }
                finally { p.Dispose(); }
            }
            var checkedIn = CheckedIn();
            var require = Require;
            var list = new List<Dictionary<string, object>>();
            foreach (var path in paths.OrderBy(x => Path.GetFileName(x)))
            {
                var kind = ClassifyCached(path);
                if (kind == BrowserKind.NotBrowser) continue;
                var name = BrowserName(path);
                string state;
                if (kind == BrowserKind.Unmanaged) state = "closed";
                else if (name != null && require.Contains(name)) state = checkedIn.ContainsKey(name) ? "extension" : "needs-extension";
                else state = "allowed";
                string label = name;
                if (label == null) { try { label = FileVersionInfo.GetVersionInfo(path).ProductName; } catch { } }
                if (string.IsNullOrWhiteSpace(label)) label = Path.GetFileNameWithoutExtension(path);
                list.Add(new Dictionary<string, object> { { "name", label.Trim() }, { "path", path }, { "state", state } });
            }
            return list;
        }

        static bool HasElf(string dir)
        {
            if (Directory.GetFiles(dir, "*_elf.dll").Length > 0) return true;
            // Chromium keeps its DLLs in a version folder next to the exe (e.g. 131.0.1.2\chrome_elf.dll).
            foreach (var sub in Directory.GetDirectories(dir))
            {
                var leaf = Path.GetFileName(sub);
                if (leaf.Length > 0 && char.IsDigit(leaf[0]) && leaf.Contains('.') && Directory.GetFiles(sub, "*_elf.dll").Length > 0) return true;
            }
            return false;
        }

        BrowserKind ClassifyCached(string path)
        {
            lock (cache)
            {
                BrowserKind k;
                if (cache.TryGetValue(path, out k)) return k;
                k = Classify(path);
                if (cache.Count > 4000) cache.Clear();
                cache[path] = k;
                return k;
            }
        }

        /// <summary>Runs only the check-in rule (test mode with --enforce), without the process-start watcher.</summary>
        public void StartCheckInOnly()
        {
            checker = new Thread(CheckLoop) { IsBackground = true, Name = "extension check-in" };
            checker.Start();
        }

        public void Start()
        {
            checker = new Thread(CheckLoop) { IsBackground = true, Name = "extension check-in" };
            checker.Start();
            try
            {
                watcher = new ManagementEventWatcher(new WqlEventQuery("SELECT * FROM Win32_ProcessStartTrace"));
                watcher.EventArrived += (s, e) =>
                {
                    if (!Active) return;
                    try { Check(Convert.ToInt32(e.NewEvent.Properties["ProcessID"].Value)); } catch { }
                };
                watcher.Start();
            }
            catch (Exception e)
            {
                Log.Write("Process watcher unavailable (checking new programs every second instead): " + e.Message);
                new Thread(PollNewProcesses) { IsBackground = true, Name = "new process poll" }.Start();
            }
        }

        /// <summary>Checks all running processes (at start-up and when protection turns on).</summary>
        public void Sweep(bool dryRun, List<string> report)
        {
            if (RefreshRegistered()) lock (cache) cache.Clear();
            if (report != null)
                foreach (var exe in Registered.OrderBy(x => x))
                {
                    var kind = Classify(exe);
                    report.Add("Registered browser " + (kind == BrowserKind.Managed ? "allowed: " : kind == BrowserKind.Unmanaged ? "closed when it starts: " : "left alone (part of Windows): ") + exe);
                }
            foreach (var p in Process.GetProcesses())
            {
                try
                {
                    var path = ImagePath(p.Id);
                    var kind = ClassifyCached(path);
                    if (kind == BrowserKind.NotBrowser) continue;
                    if (report != null) report.Add("Browser " + (kind == BrowserKind.Managed ? "protected: " : (dryRun ? "WOULD close: " : "closing: ")) + path);
                    if (kind == BrowserKind.Unmanaged && !dryRun && Active) Kill(p.Id, path);
                }
                catch { }
                finally { p.Dispose(); }
            }
        }

        void Check(int pid)
        {
            var path = ImagePath(pid);
            if (ClassifyCached(path) == BrowserKind.Unmanaged) Kill(pid, path);
        }

        void Kill(int pid, string path)
        {
            try
            {
                using (var p = Process.GetProcessById(pid)) p.Kill();
                Log.Write("Closed unsupported browser: " + Path.GetFileName(path) + " (" + path + ")");
            }
            catch { }
        }

        /// <summary>Sets which browsers need the extension; newly required browsers get the grace period first.</summary>
        public void SetRequire(IEnumerable<string> names)
        {
            var next = new HashSet<string>(names, StringComparer.OrdinalIgnoreCase);
            if (next.SetEquals(Require)) return;
            if (next.Except(Require).Any()) ResetGrace();
            Require = next;
        }

        /// <summary>Restarts the grace period, e.g. when protection comes back on and the extension is being reinstalled.</summary>
        public void ResetGrace() { Interlocked.Exchange(ref since, Shield.Now); }

        /// <summary>
        /// Our extension checked in over a TCP connection owned by <paramref name="pid"/>. Credits that browser's main
        /// process. Returns its exe path, or null when the connection does not come from a browser process.
        /// </summary>
        public string NoteHello(int pid)
        {
            int main = MainProcess(pid, WinProc.ParentMap());
            if (main <= 0) return null;
            long start = WinProc.StartTime(main);
            if (start == 0) return null;
            lock (hellos) hellos[main] = new[] { start, Shield.Now };
            return ImagePath(main);
        }

        /// <summary>
        /// The browser main process for one of its processes: itself or the nearest ancestor with the same exe that
        /// has no --type= switch (Chromium child processes always have one). A second browser instance started with
        /// a faked parent is its own main process, so it cannot check in for the first one.
        /// </summary>
        public static int MainProcess(int pid, Dictionary<int, int> parents)
        {
            var exe = ImagePath(pid);
            if (exe == null) return -1;
            long childStart = long.MaxValue;
            for (int i = 0; i < 16; i++)
            {
                if (!string.Equals(ImagePath(pid), exe, StringComparison.OrdinalIgnoreCase)) return -1;
                long start = WinProc.StartTime(pid);
                if (start == 0 || start > childStart) return -1;   // parent pid reused by a newer process
                var cmd = WinProc.CommandLine(pid);
                if (cmd == null) return -1;
                if (!IsChildProcess(cmd)) return pid;
                int parent;
                if (!parents.TryGetValue(pid, out parent) || parent <= 0) return -1;
                childStart = start;
                pid = parent;
            }
            return -1;
        }

        /// <summary>True for Chromium helper processes (renderer, GPU, network...): a separate "--type=..." argument.</summary>
        public static bool IsChildProcess(string commandLine)
        {
            var args = SplitArgs(commandLine);
            for (int i = 1; i < args.Length; i++)
            {
                if (args[i] == "--") break;   // everything after "--" is a URL or file, not a switch
                if (args[i].StartsWith("--type=", StringComparison.Ordinal)) return true;
                if (args[i] == "-contentproc") return true;   // Firefox helper processes
            }
            return false;
        }

        [DllImport("shell32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
        static extern IntPtr CommandLineToArgvW(string cmdLine, out int count);
        [DllImport("kernel32.dll")]
        static extern IntPtr LocalFree(IntPtr mem);

        public static string[] SplitArgs(string commandLine)
        {
            int n;
            var argv = CommandLineToArgvW(commandLine ?? "", out n);
            if (argv == IntPtr.Zero) return new string[0];
            try
            {
                var result = new string[n];
                for (int i = 0; i < n; i++) result[i] = Marshal.PtrToStringUni(Marshal.ReadIntPtr(argv, i * IntPtr.Size));
                return result;
            }
            finally { LocalFree(argv); }
        }

        /// <summary>Fallback when process-start events are unavailable: checks each new process id once, every second.</summary>
        void PollNewProcesses()
        {
            var seen = new HashSet<int>();
            while (!stopping)
            {
                try
                {
                    var now = new HashSet<int>();
                    foreach (var p in Process.GetProcesses())
                    {
                        now.Add(p.Id);
                        p.Dispose();
                    }
                    if (Active)
                        foreach (var pid in now)
                            if (!seen.Contains(pid)) Check(pid);
                    seen = now;
                }
                catch { }
                Thread.Sleep(1000);
            }
        }

        void CheckLoop()
        {
            int ticks = 0;
            while (!stopping)
            {
                Thread.Sleep(CheckMs);
                if (ticks++ % 12 == 0 && RefreshRegistered())
                {
                    // A browser was just installed: forget old verdicts and close it if it is already running.
                    lock (cache) cache.Clear();
                    if (Active) try { Sweep(false, null); } catch { }
                }

                if (!(Active || EnforceCheckIn) || Require.Count == 0) continue;
                try { CheckExtension(false, null); }
                catch (Exception e) { Log.Write("Extension check error: " + e.Message); }
            }
        }

        /// <summary>Closes required browsers whose extension has not checked in (after the grace period).</summary>
        public void CheckExtension(bool dryRun, List<string> report)
        {
            var require = Require;
            if (require.Count == 0) return;
            long now = Shield.Now, startedRule = Interlocked.Read(ref since);
            var parents = WinProc.ParentMap();
            var alive = new HashSet<int>();
            foreach (var pid in parents.Keys)
            {
                var path = ImagePath(pid);
                var name = BrowserName(path);
                if (name == null || !require.Contains(name) || ClassifyCached(path) != BrowserKind.Managed) continue;
                var cmd = WinProc.CommandLine(pid);
                if (cmd == null || IsChildProcess(cmd)) continue;
                long start = WinProc.StartTime(pid);
                if (start == 0) continue;
                alive.Add(pid);
                long[] h;
                lock (hellos) hellos.TryGetValue(pid, out h);
                string state, why = "the blocker extension was not running in it";
                var flag = ProfileCheck.ExtensionsOffFlag(cmd);
                if (flag != null) { state = null; why = "it was started with " + flag; }   // no grace for this
                else if (h != null && h[0] == start && now - h[1] < StaleMs) state = "ShieldHero extension running";
                else if (StoreBlockerOk(name, pid, cmd, out why)) state = "ShieldHero extension installed and on";
                else if (Math.Min(now - FileTimeToUnixMs(start), now - startedRule) < GraceMs) state = "starting, waiting for the extension";
                else state = null;
                if (report != null) report.Add(name + " (pid " + pid + "): " + (state ?? ((dryRun ? "WOULD close: " : "closing: ") + why)));
                if (state != null || dryRun) continue;
                KillTree(pid, path, parents);
                Log.Write("Closed " + name + ": " + why);
            }
            lock (hellos)
                foreach (var k in hellos.Keys.Where(k => !alive.Contains(k)).ToList()) hellos.Remove(k);
        }

        /// <summary>
        /// True when every profile this browser has open has one of <see cref="ProfileIds"/> installed and switched on.
        /// A profile is "open" when the browser holds its History database (it always does while the profile is loaded).
        /// </summary>
        bool StoreBlockerOk(string name, int pid, string cmd, out string why)
        {
            why = "the blocker extension was not running in it";
            string[] ids;
            if (!ProfileIds.TryGetValue(name, out ids) || ids.Length == 0) return false;
            var dir = ProfileCheck.UserDataDir(name, cmd, ProfileCheck.OwnerLocalAppData(pid));
            if (dir == null || !Directory.Exists(dir)) return false;
            var open = ProfileCheck.Check(dir, ids, DateTime.MinValue).Where(p => ProfileOpen(Path.Combine(dir, p.Profile))).ToList();
            if (open.Count == 0) return false;   // nothing loaded yet: the grace period decides
            var bad = open.FirstOrDefault(p => !p.Present || !p.Enabled);
            if (bad == null) return true;
            why = "the blocker extension is " + (bad.Present ? "switched off" : "missing") + " in profile \"" + bad.Profile + "\"";
            return false;
        }

        /// <summary>Whether a browser has this profile loaded: its History database cannot be opened exclusively.</summary>
        public static bool ProfileOpen(string profileDir)
        {
            var db = Path.Combine(profileDir, "History");
            if (!File.Exists(db)) return false;
            try { using (new FileStream(db, FileMode.Open, FileAccess.Read, FileShare.None)) return false; }
            catch (IOException) { return true; }        // sharing violation: in use
            catch (UnauthorizedAccessException) { return false; }
        }

        /// <summary>Number of running browser instances (main processes) with a recent check-in, per browser name.</summary>
        public Dictionary<string, int> CheckedIn()
        {
            var result = new Dictionary<string, int>();
            long now = Shield.Now;
            lock (hellos)
                foreach (var kv in hellos)
                {
                    if (now - kv.Value[1] >= StaleMs) continue;
                    var name = BrowserName(ImagePath(kv.Key));
                    if (name == null) continue;
                    int n;
                    result.TryGetValue(name, out n);
                    result[name] = n + 1;
                }
            return result;
        }

        static long FileTimeToUnixMs(long fileTime) { return (fileTime - 116444736000000000L) / 10000; }

        /// <summary>Kills a browser's main process and its processes with the same exe.</summary>
        static void KillTree(int main, string exe, Dictionary<int, int> parents)
        {
            var queue = new Queue<int>();
            queue.Enqueue(main);
            var seen = new HashSet<int>();
            while (queue.Count > 0)
            {
                int pid = queue.Dequeue();
                if (!seen.Add(pid)) continue;
                if (pid != main && !string.Equals(ImagePath(pid), exe, StringComparison.OrdinalIgnoreCase)) continue;
                WinProc.Kill(pid);
                foreach (var kv in parents) if (kv.Value == pid) queue.Enqueue(kv.Key);
            }
        }

        [DllImport("kernel32.dll", SetLastError = true)]
        static extern IntPtr OpenProcess(int access, bool inherit, int pid);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool CloseHandle(IntPtr h);
        [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
        static extern bool QueryFullProcessImageName(IntPtr h, int flags, StringBuilder name, ref int size);

        public static string ImagePath(int pid)
        {
            var h = OpenProcess(0x1000 /* PROCESS_QUERY_LIMITED_INFORMATION */, false, pid);
            if (h == IntPtr.Zero) return null;
            try
            {
                var sb = new StringBuilder(1024);
                int size = sb.Capacity;
                return QueryFullProcessImageName(h, 0, sb, ref size) ? sb.ToString(0, size) : null;
            }
            finally { CloseHandle(h); }
        }

        public void Dispose()
        {
            stopping = true;
            if (watcher != null) { try { watcher.Stop(); watcher.Dispose(); } catch { } }
        }
    }
}

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Management;
using System.Runtime.InteropServices;
using System.Text;

namespace ShieldHeroPC
{
    public enum BrowserKind { NotBrowser, Managed, Unmanaged }

    /// <summary>
    /// Watches process starts (event driven, no polling). Brave, Chrome, Edge and Firefox are covered by
    /// policies; any other browser (Opera, Vivaldi, Tor Browser, portable Chromium/Firefox builds, ...)
    /// is closed as soon as it starts, because it could ignore the policies and use its own DNS.
    /// </summary>
    public class BrowserGuard : IDisposable
    {
        // Browsers covered by HKLM policies, recognised by exe name + install folder.
        static readonly string[][] Managed =
        {
            new[] { "chrome.exe", @"\google\chrome" },
            new[] { "brave.exe", @"\bravesoftware\" },
            new[] { "msedge.exe", @"\microsoft\edge" },
            new[] { "firefox.exe", @"\mozilla firefox\" },
        };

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
        };

        readonly Dictionary<string, BrowserKind> cache = new Dictionary<string, BrowserKind>(StringComparer.OrdinalIgnoreCase);
        ManagementEventWatcher watcher;
        public volatile bool Active;

        public static BrowserKind Classify(string path)
        {
            if (string.IsNullOrEmpty(path)) return BrowserKind.NotBrowser;
            var lower = path.ToLowerInvariant();
            var name = Path.GetFileName(lower);
            var dir = Path.GetDirectoryName(lower) ?? "";
            if (Ignore.Contains(name)) return BrowserKind.NotBrowser;
            if (lower.StartsWith(Environment.GetFolderPath(Environment.SpecialFolder.Windows).ToLowerInvariant() + "\\")) return BrowserKind.NotBrowser;
            foreach (var m in Managed)
                if (name == m[0] && lower.Contains(m[1])) return BrowserKind.Managed;
            if (KnownOther.Contains(name)) return BrowserKind.Unmanaged;
            if (name == "browser.exe" && lower.Contains("yandex")) return BrowserKind.Unmanaged;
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

        public void Start()
        {
            try
            {
                watcher = new ManagementEventWatcher(new WqlEventQuery("SELECT ProcessID FROM Win32_ProcessStartTrace"));
                watcher.EventArrived += (s, e) =>
                {
                    if (!Active) return;
                    try { Check(Convert.ToInt32(e.NewEvent.Properties["ProcessID"].Value)); } catch { }
                };
                watcher.Start();
            }
            catch (Exception e) { Log.Write("Process watcher unavailable: " + e.Message); }
        }

        /// <summary>Checks all running processes (at start-up and when protection turns on).</summary>
        public void Sweep(bool dryRun, List<string> report)
        {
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
            if (watcher != null) { try { watcher.Stop(); watcher.Dispose(); } catch { } }
        }
    }
}

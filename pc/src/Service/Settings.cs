using System;
using System.Collections.Generic;
using System.IO;
using System.Text;
using System.Web.Script.Serialization;

namespace ShieldHeroPC
{
    /// <summary>Persistent settings, stored as JSON in C:\ProgramData\ShieldHeroPC (writable by SYSTEM only).</summary>
    public class Settings
    {
        public bool Enabled { get; set; }
        /// <summary>Unix milliseconds; protection is paused until then.</summary>
        public long PausedUntil { get; set; }
        public bool LockDns { get; set; }
        public bool BlockOtherBrowsers { get; set; }
        public int ChallengeLines { get; set; }
        public List<string> CustomBlocked { get; set; }
        /// <summary>Cached SafeSearch addresses (host -> addresses), refreshed every few hours.</summary>
        public Dictionary<string, List<string>> SafeIps { get; set; }
        public long SafeIpsAt { get; set; }
        /// <summary>Chrome Enterprise Core enrollment token. Enrolled Chrome accepts our self-hosted extension.</summary>
        public string ChromeEnrollToken { get; set; }
        /// <summary>Browsers ("Chrome", "Brave", "Edge") that are closed unless our extension checks in.</summary>
        public List<string> RequireExtension { get; set; }
        /// <summary>Unix ms of the first start. For a day after it, turning off needs only the short challenge.</summary>
        public long InstalledAt { get; set; }
        /// <summary>Force-install a free adult-content blocker from the browsers' own stores (works without our extension).</summary>
        public bool StoreBlocker { get; set; }

        public Settings()
        {
            Enabled = true;
            LockDns = true;
            BlockOtherBrowsers = true;
            ChallengeLines = 5;
            CustomBlocked = new List<string>();
            SafeIps = new Dictionary<string, List<string>>();
            RequireExtension = new List<string>();
            StoreBlocker = true;
        }

        public bool Active(long now) { return Enabled && now >= PausedUntil; }
    }

    public static class Paths
    {
        // SHIELDHERO_DATA lets tests use a scratch folder instead of C:\ProgramData.
        public static string DataDir = Environment.GetEnvironmentVariable("SHIELDHERO_DATA") ??
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "ShieldHeroPC");
        public static string SettingsFile { get { return Path.Combine(DataDir, "settings.json"); } }
        public static string LogFile { get { return Path.Combine(DataDir, "events.log"); } }
        public static string TokenFile { get { return Path.Combine(DataDir, "ui-token.txt"); } }
        public static string InstallDir { get { return AppDomain.CurrentDomain.BaseDirectory; } }
    }

    public static class Store
    {
        static readonly object Gate = new object();

        public static Settings Load()
        {
            lock (Gate)
            {
                try
                {
                    if (File.Exists(Paths.SettingsFile))
                    {
                        var s = new JavaScriptSerializer().Deserialize<Settings>(File.ReadAllText(Paths.SettingsFile, Encoding.UTF8));
                        if (s != null)
                        {
                            if (s.CustomBlocked == null) s.CustomBlocked = new List<string>();
                            if (s.SafeIps == null) s.SafeIps = new Dictionary<string, List<string>>();
                            if (s.RequireExtension == null) s.RequireExtension = new List<string>();
                            if (s.ChallengeLines < 5) s.ChallengeLines = 5;
                            return s;
                        }
                    }
                }
                catch (Exception e) { Log.Write("Settings unreadable, using defaults: " + e.Message); }
                return new Settings();
            }
        }

        public static void Save(Settings s)
        {
            lock (Gate)
            {
                Directory.CreateDirectory(Paths.DataDir);
                var tmp = Paths.SettingsFile + ".tmp";
                File.WriteAllText(tmp, new JavaScriptSerializer().Serialize(s), Encoding.UTF8);
                if (File.Exists(Paths.SettingsFile)) File.Replace(tmp, Paths.SettingsFile, null);
                else File.Move(tmp, Paths.SettingsFile);
            }
        }
    }

    /// <summary>Small event log (last ~400 lines) shown in the control page.</summary>
    public static class Log
    {
        static readonly object Gate = new object();
        public static bool ToConsole;

        public static void Write(string msg)
        {
            var line = DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + "  " + msg;
            if (ToConsole) Console.WriteLine(line);
            lock (Gate)
            {
                try
                {
                    Directory.CreateDirectory(Paths.DataDir);
                    File.AppendAllText(Paths.LogFile, line + Environment.NewLine, Encoding.UTF8);
                    var info = new FileInfo(Paths.LogFile);
                    if (info.Length > 96 * 1024)
                    {
                        var lines = File.ReadAllLines(Paths.LogFile, Encoding.UTF8);
                        var keep = new List<string>();
                        for (int i = Math.Max(0, lines.Length - 400); i < lines.Length; i++) keep.Add(lines[i]);
                        File.WriteAllLines(Paths.LogFile, keep.ToArray(), Encoding.UTF8);
                    }
                }
                catch { }
            }
        }

        public static List<string> Recent(int n)
        {
            lock (Gate)
            {
                var result = new List<string>();
                try
                {
                    if (!File.Exists(Paths.LogFile)) return result;
                    var lines = File.ReadAllLines(Paths.LogFile, Encoding.UTF8);
                    for (int i = lines.Length - 1; i >= 0 && result.Count < n; i--) result.Add(lines[i]);
                }
                catch { }
                return result;
            }
        }
    }
}

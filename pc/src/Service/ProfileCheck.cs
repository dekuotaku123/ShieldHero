using System;
using System.Collections;
using System.Collections.Generic;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Web.Script.Serialization;
using Microsoft.Win32;

namespace ShieldHeroPC
{
    /// <summary>
    /// Reads a Chromium-family browser's profile files (as SYSTEM) to confirm that a required extension is
    /// present and enabled in the profiles the running browser has loaded, and spots command-line flags
    /// that switch extensions off or load others in their place.
    /// </summary>
    public static class ProfileCheck
    {
        const int PROCESS_QUERY_LIMITED_INFORMATION = 0x1000;
        const int TOKEN_QUERY = 0x0008;
        const int TokenUser = 1;
        const long MaxPrefsBytes = 64L * 1024 * 1024;
        const int MaxCacheEntries = 256;

        [DllImport("kernel32.dll", SetLastError = true)]
        static extern IntPtr OpenProcess(int access, bool inherit, int pid);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool CloseHandle(IntPtr h);
        [DllImport("kernel32.dll")]
        static extern IntPtr LocalFree(IntPtr mem);
        [DllImport("advapi32.dll", SetLastError = true)]
        static extern bool OpenProcessToken(IntPtr process, int access, out IntPtr token);
        [DllImport("advapi32.dll", SetLastError = true)]
        static extern bool GetTokenInformation(IntPtr token, int infoClass, IntPtr info, int length, out int returnLength);
        [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
        static extern bool ConvertSidToStringSidW(IntPtr sid, out IntPtr stringSid);

        /// <summary>Result for one profile folder.</summary>
        public class ProfileStatus
        {
            public string Profile;
            public bool Present;
            public bool Enabled;
            public string Reason;

            public override string ToString()
            {
                return Profile + ": present=" + Present + " enabled=" + Enabled + (Reason == null ? "" : " (" + Reason + ")");
            }
        }

        // ---------------------------------------------------------------- command line

        /// <summary>
        /// Splits an argument into a lower-cased Chromium switch name and its value (null when no "=").
        /// Chromium on Windows accepts "--", "-" and "/" as switch prefixes and ignores switch-name case.
        /// Returns false for non-switch arguments.
        /// </summary>
        static bool ParseSwitch(string arg, out string name, out string value)
        {
            name = null;
            value = null;
            if (string.IsNullOrEmpty(arg)) return false;
            string rest;
            if (arg.StartsWith("--", StringComparison.Ordinal)) rest = arg.Substring(2);
            else if (arg[0] == '-' || arg[0] == '/') rest = arg.Substring(1);
            else return false;
            if (rest.Length == 0) return false;
            int eq = rest.IndexOf('=');
            if (eq >= 0)
            {
                name = rest.Substring(0, eq).ToLowerInvariant();
                value = rest.Substring(eq + 1);
            }
            else name = rest.ToLowerInvariant();
            return name.Length > 0;
        }

        /// <summary>Switch arguments (program name excluded) up to a standalone "--".</summary>
        static List<string> SwitchArgs(string commandLine)
        {
            var result = new List<string>();
            string[] args;
            try { args = BrowserGuard.SplitArgs(commandLine ?? ""); }
            catch { return result; }
            for (int i = 1; i < args.Length; i++)
            {
                if (args[i] == "--") break;   // everything after "--" is a URL or file, not a switch
                result.Add(args[i]);
            }
            return result;
        }

        /// <summary>
        /// The profile root ("User Data") a browser process uses: its --user-data-dir argument if present
        /// (the last one wins, as in Chromium; only absolute paths are accepted, a relative one gives null),
        /// else the browser's default under localAppData. Null when unknown.
        /// </summary>
        public static string UserDataDir(string browserName, string commandLine, string localAppData)
        {
            try
            {
                string given = null;
                foreach (var a in SwitchArgs(commandLine))
                {
                    string name, value;
                    if (ParseSwitch(a, out name, out value) && name == "user-data-dir" && value != null) given = value;
                }
                if (given != null)
                {
                    given = given.Trim().Trim('"').Trim();
                    if (!IsAbsolute(given)) return null;
                    return Path.GetFullPath(given).TrimEnd('\\', '/');
                }
                if (string.IsNullOrEmpty(localAppData)) return null;
                string sub;
                switch (browserName)
                {
                    case "Chrome": sub = @"Google\Chrome\User Data"; break;
                    case "Brave": sub = @"BraveSoftware\Brave-Browser\User Data"; break;
                    case "Edge": sub = @"Microsoft\Edge\User Data"; break;
                    default: return null;
                }
                return Path.Combine(localAppData.TrimEnd('\\', '/'), sub);
            }
            catch { return null; }
        }

        /// <summary>True for "X:\..." or a UNC path "\\server\share..."; false for relative or drive-relative paths.</summary>
        static bool IsAbsolute(string p)
        {
            if (string.IsNullOrEmpty(p)) return false;
            if (p.Length >= 3 && char.IsLetter(p[0]) && p[1] == ':' && (p[2] == '\\' || p[2] == '/')) return true;
            if (p.Length >= 3 && (p[0] == '\\' || p[0] == '/') && (p[1] == '\\' || p[1] == '/') && p[2] != '\\' && p[2] != '/') return true;
            return false;
        }

        /// <summary>
        /// The first browser flag that switches extensions off or swaps them (--disable-extensions*,
        /// --load-extension=...), or null. --disable-extensions-file-access-check is harmless and ignored;
        /// arguments after a standalone "--" are URLs and not looked at.
        /// </summary>
        public static string ExtensionsOffFlag(string commandLine)
        {
            try
            {
                foreach (var a in SwitchArgs(commandLine))
                {
                    string name, value;
                    if (!ParseSwitch(a, out name, out value)) continue;
                    if (name == "disable-extensions-file-access-check") continue;
                    if (name.StartsWith("disable-extensions", StringComparison.Ordinal)) return a;
                    if (name == "load-extension" && !string.IsNullOrEmpty(value)) return a;
                }
            }
            catch { }
            return null;
        }

        // ---------------------------------------------------------------- process owner

        /// <summary>
        /// LocalAppData folder of the user who owns process pid (via the token's SID and the registry),
        /// or null on any failure. Honors a relocated "Local AppData" when the user's hive is loaded.
        /// </summary>
        public static string OwnerLocalAppData(int pid)
        {
            try
            {
                var sid = OwnerSid(pid);
                if (sid == null) return null;
                string profile;
                var view = Environment.Is64BitOperatingSystem ? RegistryView.Registry64 : RegistryView.Default;
                using (var hklm = RegistryKey.OpenBaseKey(RegistryHive.LocalMachine, view))
                using (var key = hklm.OpenSubKey(@"SOFTWARE\Microsoft\Windows NT\CurrentVersion\ProfileList\" + sid))
                {
                    if (key == null) return null;
                    profile = key.GetValue("ProfileImagePath") as string;   // REG_EXPAND_SZ, expanded by GetValue
                }
                if (string.IsNullOrEmpty(profile)) return null;
                profile = profile.TrimEnd('\\');

                var relocated = ShellFolderLocalAppData(sid, profile, view);
                if (relocated != null) return relocated;
                return Path.Combine(profile, @"AppData\Local");
            }
            catch { return null; }
        }

        /// <summary>"Local AppData" from the user's loaded hive (User Shell Folders), with %USERPROFILE% resolved
        /// to profile. Null when the hive is not loaded or the value can't be resolved without the user's environment.</summary>
        static string ShellFolderLocalAppData(string sid, string profile, RegistryView view)
        {
            try
            {
                using (var hku = RegistryKey.OpenBaseKey(RegistryHive.Users, view))
                using (var key = hku.OpenSubKey(sid + @"\Software\Microsoft\Windows\CurrentVersion\Explorer\User Shell Folders"))
                {
                    if (key == null) return null;
                    var raw = key.GetValue("Local AppData", null, RegistryValueOptions.DoNotExpandEnvironmentNames) as string;
                    if (string.IsNullOrEmpty(raw)) return null;
                    int at = raw.IndexOf("%USERPROFILE%", StringComparison.OrdinalIgnoreCase);
                    if (at >= 0) raw = raw.Substring(0, at) + profile + raw.Substring(at + "%USERPROFILE%".Length);
                    if (raw.IndexOf('%') >= 0 || !IsAbsolute(raw)) return null;
                    return raw.TrimEnd('\\');
                }
            }
            catch { return null; }
        }

        /// <summary>String SID ("S-1-5-21-...") of the user owning process pid, or null.</summary>
        static string OwnerSid(int pid)
        {
            IntPtr proc = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid);
            if (proc == IntPtr.Zero) return null;
            IntPtr token = IntPtr.Zero;
            IntPtr buf = IntPtr.Zero;
            try
            {
                if (!OpenProcessToken(proc, TOKEN_QUERY, out token)) return null;
                int len;
                GetTokenInformation(token, TokenUser, IntPtr.Zero, 0, out len);
                if (len <= 0 || len > 64 * 1024) return null;
                buf = Marshal.AllocHGlobal(len);
                if (!GetTokenInformation(token, TokenUser, buf, len, out len)) return null;
                // TOKEN_USER { SID_AND_ATTRIBUTES User { PSID Sid; DWORD Attributes; } }: Sid is the first pointer.
                IntPtr sidPtr = Marshal.ReadIntPtr(buf);
                IntPtr str;
                if (!ConvertSidToStringSidW(sidPtr, out str)) return null;
                try { return Marshal.PtrToStringUni(str); }
                finally { LocalFree(str); }
            }
            catch { return null; }
            finally
            {
                if (buf != IntPtr.Zero) Marshal.FreeHGlobal(buf);
                if (token != IntPtr.Zero) CloseHandle(token);
                CloseHandle(proc);
            }
        }

        // ---------------------------------------------------------------- profile files

        /// <summary>One extension's entry in a preferences file.</summary>
        class ExtEntry
        {
            public bool Enabled;
            public string Why;   // why not enabled
        }

        /// <summary>Extension entries of one preferences file (Error set when it could not be read or parsed).</summary>
        class FileInfoCache
        {
            public DateTime Written;
            public long Length;
            public Dictionary<string, ExtEntry> Extensions;
            public string Error;
        }

        static readonly Dictionary<string, FileInfoCache> cache = new Dictionary<string, FileInfoCache>(StringComparer.OrdinalIgnoreCase);
        static readonly object cacheLock = new object();

        /// <summary>
        /// For every profile folder in userDataDir (a direct subfolder with a "Preferences" file, except
        /// "System Profile" and "Guest Profile") whose Preferences or Secure Preferences was written at or after
        /// sinceUtc, reports whether any of ids is present and enabled. An id counts as enabled only when every
        /// entry found for it (Secure Preferences and Preferences) has no disable reasons. Never throws.
        /// </summary>
        public static List<ProfileStatus> Check(string userDataDir, ICollection<string> ids, DateTime sinceUtc)
        {
            var result = new List<ProfileStatus>();
            try
            {
                if (string.IsNullOrEmpty(userDataDir) || ids == null || !Directory.Exists(userDataDir)) return result;
                if (sinceUtc.Kind == DateTimeKind.Local) sinceUtc = sinceUtc.ToUniversalTime();
                string[] dirs;
                try { dirs = Directory.GetDirectories(userDataDir); }
                catch { return result; }
                Array.Sort(dirs, StringComparer.OrdinalIgnoreCase);
                foreach (var dir in dirs)
                {
                    try
                    {
                        var name = Path.GetFileName(dir);
                        if (string.Equals(name, "System Profile", StringComparison.OrdinalIgnoreCase)
                            || string.Equals(name, "Guest Profile", StringComparison.OrdinalIgnoreCase)) continue;
                        var prefs = new FileInfo(Path.Combine(dir, "Preferences"));
                        if (!prefs.Exists) continue;
                        var secure = new FileInfo(Path.Combine(dir, "Secure Preferences"));
                        var written = prefs.LastWriteTimeUtc;
                        if (secure.Exists && secure.LastWriteTimeUtc > written) written = secure.LastWriteTimeUtc;
                        if (written < sinceUtc) continue;   // not loaded by the running browser
                        result.Add(CheckProfile(name, secure, prefs, ids));
                    }
                    catch (Exception e)
                    {
                        result.Add(new ProfileStatus { Profile = Path.GetFileName(dir), Reason = "error: " + e.Message });
                    }
                }
            }
            catch { }
            return result;
        }

        static ProfileStatus CheckProfile(string name, FileInfo secure, FileInfo prefs, ICollection<string> ids)
        {
            var st = new ProfileStatus { Profile = name };
            var files = new List<FileInfoCache>();
            var errors = new List<string>();
            int parsed = 0;
            foreach (var f in new[] { secure, prefs })
            {
                if (!f.Exists) continue;
                var c = Load(f);
                if (c.Error != null) errors.Add(f.Name + ": " + c.Error);
                else { parsed++; files.Add(c); }
            }
            if (parsed == 0)
            {
                st.Reason = errors.Count > 0 ? "unreadable: " + string.Join("; ", errors.ToArray()) : "no preferences";
                return st;
            }

            string disabledWhy = null;
            foreach (var id in ids)
            {
                if (string.IsNullOrEmpty(id)) continue;
                bool found = false, allEnabled = true;
                string why = null;
                foreach (var c in files)
                {
                    ExtEntry e;
                    if (!c.Extensions.TryGetValue(id, out e)) continue;
                    found = true;
                    if (!e.Enabled) { allEnabled = false; if (why == null) why = e.Why; }
                }
                if (!found) continue;
                st.Present = true;
                if (allEnabled) { st.Enabled = true; st.Reason = null; return st; }
                if (disabledWhy == null) disabledWhy = id + " " + why;
            }
            if (st.Present) st.Reason = "disabled: " + disabledWhy;
            else st.Reason = "extension not installed in this profile";
            if (errors.Count > 0) st.Reason += "; " + string.Join("; ", errors.ToArray());
            return st;
        }

        /// <summary>Parsed extension entries of a preferences file, cached by (path, write time, length).</summary>
        static FileInfoCache Load(FileInfo f)
        {
            var path = f.FullName;
            DateTime written;
            long length;
            try
            {
                f.Refresh();
                written = f.LastWriteTimeUtc;
                length = f.Length;
            }
            catch (Exception e) { return new FileInfoCache { Error = e.Message }; }

            lock (cacheLock)
            {
                FileInfoCache hit;
                if (cache.TryGetValue(path, out hit) && hit.Written == written && hit.Length == length) return hit;
            }

            var entry = new FileInfoCache { Written = written, Length = length };
            try
            {
                if (length > MaxPrefsBytes) entry.Error = "file too large";
                else entry.Extensions = ParseExtensions(ReadShared(path));
            }
            catch (Exception e) { entry.Error = e.GetType().Name + ": " + e.Message; entry.Extensions = null; }

            lock (cacheLock)
            {
                if (cache.Count >= MaxCacheEntries) cache.Clear();
                cache[path] = entry;
            }
            return entry;
        }

        /// <summary>Reads a file the browser may be writing at the same time.</summary>
        static string ReadShared(string path)
        {
            using (var fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete))
            using (var sr = new StreamReader(fs, new UTF8Encoding(false), true))
                return sr.ReadToEnd();
        }

        /// <summary>extensions -> settings -> id entries of a preferences JSON document. Throws on bad JSON.</summary>
        static Dictionary<string, ExtEntry> ParseExtensions(string json)
        {
            var ser = new JavaScriptSerializer();
            ser.MaxJsonLength = int.MaxValue;
            ser.RecursionLimit = 1000;
            var root = ser.DeserializeObject(json) as Dictionary<string, object>;
            if (root == null) throw new FormatException("not a JSON object");
            var result = new Dictionary<string, ExtEntry>(StringComparer.Ordinal);
            var exts = Child(root, "extensions");
            var settings = exts == null ? null : Child(exts, "settings");
            if (settings == null) return result;
            foreach (var kv in settings)
            {
                var ext = kv.Value as Dictionary<string, object>;
                if (ext == null) continue;
                // Only installed extensions have a location / path / manifest; Brave and Chrome also keep empty or
                // pref-only stub entries for ids that are not installed, which must not count as present.
                if (!ext.ContainsKey("location") && !ext.ContainsKey("path") && !ext.ContainsKey("manifest")) continue;
                result[kv.Key] = Evaluate(ext);
            }
            return result;
        }

        static Dictionary<string, object> Child(Dictionary<string, object> d, string key)
        {
            object v;
            return d.TryGetValue(key, out v) ? v as Dictionary<string, object> : null;
        }

        /// <summary>
        /// Enabled = "disable_reasons" absent, 0 or an empty list (older Chromium: int bitmask, newer: list
        /// of ints) and, in the old format, "state" (when present) equal to 1 (0 = disabled, 2/3 = external uninstalled).
        /// </summary>
        static ExtEntry Evaluate(Dictionary<string, object> ext)
        {
            object v;
            if (ext.TryGetValue("disable_reasons", out v) && v != null)
            {
                if (IsNumber(v))
                {
                    if (Convert.ToDecimal(v) != 0) return new ExtEntry { Why = "disable_reasons=" + Convert.ToDecimal(v) };
                }
                else if (v is IEnumerable && !(v is string) && !(v is IDictionary))
                {
                    var list = new List<string>();
                    foreach (var x in (IEnumerable)v) list.Add(x == null ? "null" : Convert.ToString(x, System.Globalization.CultureInfo.InvariantCulture));
                    if (list.Count > 0) return new ExtEntry { Why = "disable_reasons=[" + string.Join(",", list.ToArray()) + "]" };
                }
                else return new ExtEntry { Why = "disable_reasons in unknown format" };
            }
            if (ext.TryGetValue("state", out v) && v != null && (!IsNumber(v) || Convert.ToDecimal(v) != 1))
                return new ExtEntry { Why = "state=" + Convert.ToString(v, System.Globalization.CultureInfo.InvariantCulture) };
            return new ExtEntry { Enabled = true };
        }

        static bool IsNumber(object v)
        {
            return v is int || v is long || v is decimal || v is double || v is float || v is short || v is byte || v is uint || v is ulong;
        }

        // ---------------------------------------------------------------- self test

        /// <summary>Fast self test: files only under SHIELDHERO_TEST_DIR or %TEMP%, cleaned up afterwards.</summary>
        public static void SelfTest(Action<bool, string> check)
        {
            var baseDir = Environment.GetEnvironmentVariable("SHIELDHERO_TEST_DIR");
            if (string.IsNullOrEmpty(baseDir)) baseDir = Path.GetTempPath();
            var dir = Path.Combine(baseDir, "profilecheck-test-" + Guid.NewGuid().ToString("N"));
            const string ID = "fiecjgpoilkhmoieaboolkfmgbnhlhop";
            const string OTHER = "aaaabbbbccccddddeeeeffffgggghhhh";
            try
            {
                var ud = Path.Combine(dir, "User Data");
                var since = DateTime.UtcNow.AddMinutes(-5);
                Func<string, string, string> prefs = (id, body) =>
                    "{\"browser\":{\"x\":1},\"extensions\":{\"settings\":{\"" + id + "\":{" + body + ",\"location\":5}}}}";
                Action<string, string, string> profile = (name, p, sp) =>
                {
                    var pd = Path.Combine(ud, name);
                    Directory.CreateDirectory(pd);
                    if (p != null) File.WriteAllText(Path.Combine(pd, "Preferences"), p);
                    if (sp != null) File.WriteAllText(Path.Combine(pd, "Secure Preferences"), sp);
                };
                profile("Default", prefs(ID, "\"disable_reasons\":[]"), "{\"protection\":{}}");
                profile("Profile 1", prefs(ID, "\"disable_reasons\":[1]"), null);
                profile("Profile 2", prefs(ID, "\"disable_reasons\":0,\"state\":1"), null);
                profile("Profile 3", "{\"extensions\":{\"settings\":{}}}", prefs(ID, "\"active_permissions\":{}"));
                profile("Profile 4", prefs(ID, "\"disable_reasons\":[]"), null);
                File.SetLastWriteTimeUtc(Path.Combine(ud, "Profile 4", "Preferences"), since.AddHours(-1));
                profile("Profile 5", prefs(OTHER, "\"disable_reasons\":[]"), null);
                profile("Profile 6", "{ this is not json", null);
                profile("Profile 7", prefs(ID, "\"state\":0"), null);
                profile("Profile 8", prefs(ID, "\"disable_reasons\":[]"), prefs(ID, "\"disable_reasons\":[1]"));
                profile("Profile 9", "{\"extensions\":{\"settings\":{\"" + ID + "\":{}}}}", "{\"extensions\":{\"settings\":{\"" + ID + "\":{\"preferences\":{}}}}}");
                profile("System Profile", prefs(ID, "\"disable_reasons\":[]"), null);
                profile("Guest Profile", prefs(ID, "\"disable_reasons\":[]"), null);
                profile("Crashpad", null, null);
                File.WriteAllText(Path.Combine(ud, "Local State"), "{}");

                var ids = new[] { ID };
                var res = Check(ud, ids, since);
                var by = new Dictionary<string, ProfileStatus>();
                foreach (var r in res) by[r.Profile] = r;
                Func<string, ProfileStatus> get = n => { ProfileStatus s; return by.TryGetValue(n, out s) ? s : null; };

                var d = get("Default");
                check(d != null && d.Present && d.Enabled, "profile: Default with disable_reasons [] is enabled");
                var p1 = get("Profile 1");
                check(p1 != null && p1.Present && !p1.Enabled && p1.Reason != null && p1.Reason.Contains("[1]"), "profile: disable_reasons [1] is not enabled");
                var p2 = get("Profile 2");
                check(p2 != null && p2.Present && p2.Enabled, "profile: legacy disable_reasons 0 is enabled");
                var p3 = get("Profile 3");
                check(p3 != null && p3.Present && p3.Enabled, "profile: entry only in Secure Preferences counts");
                check(get("Profile 4") == null, "profile: Preferences older than sinceUtc is skipped");
                var p5 = get("Profile 5");
                check(p5 != null && !p5.Present && !p5.Enabled && p5.Reason != null, "profile: missing id -> not present");
                var p6 = get("Profile 6");
                check(p6 != null && !p6.Present && !p6.Enabled && p6.Reason != null && p6.Reason.Contains("unreadable"), "profile: garbage JSON -> not present with reason");
                var p7 = get("Profile 7");
                check(p7 != null && p7.Present && !p7.Enabled, "profile: old state 0 is disabled");
                var p8 = get("Profile 8");
                check(p8 != null && p8.Present && !p8.Enabled, "profile: disabled in one file and enabled in the other is not enabled");
                var p9 = get("Profile 9");
                check(p9 != null && !p9.Present && !p9.Enabled, "profile: stub entry without location/path/manifest is not present");
                check(get("System Profile") == null && get("Guest Profile") == null, "profile: System/Guest Profile skipped");
                check(get("Crashpad") == null, "profile: folder without Preferences skipped");
                check(res.Count == 9, "profile: 9 profiles reported (got " + res.Count + ")");

                var any = Check(ud, new[] { OTHER, ID }, since);
                bool p5ok = false;
                foreach (var r in any) if (r.Profile == "Profile 5") p5ok = r.Present && r.Enabled;
                check(p5ok, "profile: any of several ids counts");

                // Cache: a changed file is re-read; an unchanged one is served from cache.
                var p1Prefs = Path.Combine(ud, "Profile 1", "Preferences");
                File.WriteAllText(p1Prefs, prefs(ID, "\"disable_reasons\":[ ]"));
                File.SetLastWriteTimeUtc(p1Prefs, DateTime.UtcNow.AddSeconds(1));
                bool reread = false;
                foreach (var r in Check(ud, ids, since)) if (r.Profile == "Profile 1") reread = r.Present && r.Enabled;
                check(reread, "profile: changed Preferences is re-read");

                check(Check(Path.Combine(dir, "missing"), ids, since).Count == 0, "profile: missing User Data -> empty list");
                check(Check(null, ids, since).Count == 0 && Check(ud, null, since).Count == 0, "profile: null arguments -> empty list");

                // UserDataDir
                var lad = @"C:\Users\x\AppData\Local";
                check(UserDataDir("Chrome", "\"C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe\"", lad) == lad + @"\Google\Chrome\User Data", "udd: Chrome default");
                check(UserDataDir("Brave", "\"" + lad + "\\BraveSoftware\\Brave-Browser\\Application\\brave.exe\" --flag", lad) == lad + @"\BraveSoftware\Brave-Browser\User Data", "udd: Brave default");
                check(UserDataDir("Edge", "msedge.exe", lad) == lad + @"\Microsoft\Edge\User Data", "udd: Edge default");
                check(UserDataDir("Chrome", "chrome.exe", null) == null, "udd: no LocalAppData -> null");
                check(UserDataDir("Firefox", "firefox.exe", lad) == null, "udd: unknown browser -> null");
                foreach (var b in new[] { "Chrome", "Brave", "Edge" })
                {
                    check(UserDataDir(b, "x.exe \"--user-data-dir=D:\\My Profiles\\" + b + "\" --no-first-run", lad) == @"D:\My Profiles\" + b, "udd: " + b + " quoted --user-data-dir with spaces");
                    check(UserDataDir(b, "x.exe --user-data-dir=\"D:\\My Profiles\\" + b + "\\\"", null) == @"D:\My Profiles\" + b, "udd: " + b + " --user-data-dir=\"...\" without LocalAppData");
                }
                check(UserDataDir("Chrome", "chrome.exe --user-data-dir=rel\\dir", lad) == null, "udd: relative --user-data-dir -> null");
                check(UserDataDir("Chrome", "chrome.exe --user-data-dir=\\rooted", lad) == null, "udd: drive-relative --user-data-dir -> null");
                check(UserDataDir("Chrome", "chrome.exe --user-data-dir=C:\\a --User-Data-Dir=C:\\b", lad) == @"C:\b", "udd: last --user-data-dir wins, case-insensitive");
                check(UserDataDir("Chrome", "chrome.exe -- --user-data-dir=C:\\a", lad) == lad + @"\Google\Chrome\User Data", "udd: after -- ignored");
                check(UserDataDir("Chrome", "chrome.exe /user-data-dir=\\\\srv\\share\\ud", lad) == @"\\srv\share\ud", "udd: / prefix and UNC path");

                // ExtensionsOffFlag
                check(ExtensionsOffFlag("chrome.exe --disable-extensions") == "--disable-extensions", "flag: --disable-extensions");
                check(ExtensionsOffFlag("chrome.exe --a \"--disable-extensions-except=C:\\x\"") == "--disable-extensions-except=C:\\x", "flag: --disable-extensions-except");
                check(ExtensionsOffFlag("chrome.exe --load-extension=C:\\y") == "--load-extension=C:\\y", "flag: --load-extension");
                check(ExtensionsOffFlag("chrome.exe --no-first-run -- https://e.com/?q=--disable-extensions --disable-extensions") == null, "flag: after -- not counted");
                check(ExtensionsOffFlag("chrome.exe --disable-extensions-file-access-check") == null, "flag: --disable-extensions-file-access-check ignored");
                check(ExtensionsOffFlag("chrome.exe -Disable-Extensions") == "-Disable-Extensions", "flag: single dash, any case");
                check(ExtensionsOffFlag("chrome.exe --restore-last-session") == null && ExtensionsOffFlag(null) == null, "flag: normal command line -> null");

                // OwnerLocalAppData
                var own = OwnerLocalAppData(System.Diagnostics.Process.GetCurrentProcess().Id);
                check(own != null && own.EndsWith(@"AppData\Local", StringComparison.OrdinalIgnoreCase) && Directory.Exists(own), "owner: current process LocalAppData (" + own + ")");
                var mine = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
                check(own != null && string.Equals(own.TrimEnd('\\'), mine.TrimEnd('\\'), StringComparison.OrdinalIgnoreCase), "owner: matches this user's LocalApplicationData");
                check(OwnerLocalAppData(-1) == null, "owner: bad pid -> null");
            }
            catch (Exception e) { check(false, "profilecheck self test crashed: " + e); }
            finally
            {
                try { if (Directory.Exists(dir)) Directory.Delete(dir, true); } catch { }
            }
        }
    }
}

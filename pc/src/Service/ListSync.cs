using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Net;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Web.Script.Serialization;

namespace ShieldHeroPC
{
    /// <summary>
    /// Shared lists from the lists/ folder of the public GitHub repo dekuotaku123/ShieldHero (the same lists the Android and Linux
    /// apps use). blocklist.txt: extra sites, blocked as soon as they are fetched. whitelist.txt: pages such as
    /// reddit.com/r/EarthPorn whose name must not trigger the word rules ("name only"). A new whitelist line only
    /// counts 24 hours after it was first seen, timed by GitHub's own clock (the HTTP Date header), so changing this
    /// PC's clock can't skip the wait. Sites on the built-in adult list can never be whitelisted.
    /// </summary>
    public class ListSync
    {
        public const string BaseUrl = "https://raw.githubusercontent.com/dekuotaku123/ShieldHero/main/lists/";
        public const long CheckEveryMs = 3 * 3600 * 1000L;
        public const long RetryMs = 15 * 60 * 1000L;
        public const long WaitMs = 24 * 3600 * 1000L;
        public const int MaxBytes = 512 * 1024;
        public const int MaxLines = 5000;

        public class State
        {
            public string BlockEtag { get; set; }
            public string WhiteEtag { get; set; }
            public List<string> Block { get; set; }
            public List<string> White { get; set; }
            /// <summary>Whitelist line → GitHub time (Unix ms) when it was first seen.</summary>
            public Dictionary<string, long> FirstSeen { get; set; }
            /// <summary>GitHub time of the latest check.</summary>
            public long ServerTime { get; set; }
            /// <summary>This PC's time of the latest check attempt (only paces the checks).</summary>
            public long LastCheck { get; set; }
            public long LastSuccess { get; set; }
            public string LastError { get; set; }
            public State() { Block = new List<string>(); White = new List<string>(); FirstSeen = new Dictionary<string, long>(); }
        }

        readonly string statePath;
        readonly HashSet<string> builtInWhite;
        readonly HashSet<string> adult;
        readonly object sync = new object();
        State state;
        int running;
        /// <summary>Called after a check changed what is blocked or allowed.</summary>
        public Action Changed;
        /// <summary>Tests replace the download: (file name, etag) → (text or null when unchanged, new etag, GitHub time).</summary>
        public Func<string, string, Tuple<string, string, long>> Fetcher;

        public ListSync(string dataDir, IEnumerable<string> builtInWhitelist, IEnumerable<string> adultDomains)
        {
            statePath = dataDir == null ? null : Path.Combine(dataDir, "shared-lists.json");
            adult = new HashSet<string>(adultDomains ?? new string[0], StringComparer.OrdinalIgnoreCase);
            builtInWhite = new HashSet<string>((builtInWhitelist ?? new string[0]).Select(NormalizeWhite).Where(w => w != null && !IsAdult(w)));
            state = Load();
            Fetcher = Download;
        }

        // ---- what the rest of the service uses ----------------------------------------------------------

        /// <summary>Extra sites to block from GitHub.</summary>
        public List<string> Blocked() { lock (sync) return state.Block.ToList(); }

        /// <summary>Whitelisted pages in effect: the built-in ones plus GitHub lines whose 24 h wait is over.</summary>
        public List<string> AllowPaths()
        {
            lock (sync)
            {
                var list = new HashSet<string>(builtInWhite);
                foreach (var w in state.White) if (Matured(w)) list.Add(w);
                return list.OrderBy(x => x, StringComparer.Ordinal).ToList();
            }
        }

        bool Matured(string w)
        {
            if (builtInWhite.Contains(w)) return true;
            long seen;
            return state.FirstSeen.TryGetValue(w, out seen) && state.ServerTime - seen >= WaitMs;
        }

        public Dictionary<string, object> StatusInfo()
        {
            lock (sync)
            {
                var waiting = state.White.Where(w => !Matured(w)).ToList();
                long nextMs = 0;
                foreach (var w in waiting) { long seen; if (state.FirstSeen.TryGetValue(w, out seen)) { var left = seen + WaitMs - state.ServerTime; if (nextMs == 0 || left < nextMs) nextMs = left; } }
                return new Dictionary<string, object>
                {
                    { "blocked", state.Block.Count }, { "allowed", AllowPathsCount() }, { "waiting", waiting.Count },
                    { "nextActiveInMs", nextMs }, { "lastCheck", state.LastCheck }, { "lastSuccess", state.LastSuccess },
                    { "error", state.LastError }, { "repo", "github.com/dekuotaku123/ShieldHero/tree/main/lists" },
                };
            }
        }

        int AllowPathsCount() { var set = new HashSet<string>(builtInWhite); foreach (var w in state.White) if (Matured(w)) set.Add(w); return set.Count; }

        /// <summary>Starts a check in the background when one is due (or forced). Never blocks the caller.</summary>
        public void MaybeCheck(long now, bool force)
        {
            lock (sync)
            {
                if (!force && now - state.LastCheck < (state.LastError != null ? RetryMs : CheckEveryMs)) return;
                if (force && now - state.LastCheck < 60000) return;   // "Check now" at most once a minute
            }
            if (Interlocked.Exchange(ref running, 1) == 1) return;
            ThreadPool.QueueUserWorkItem(_ =>
            {
                try { if (CheckNow(now) && Changed != null) Changed(); }
                catch (Exception e) { Log.Write("Shared lists: " + e.Message); }
                finally { Interlocked.Exchange(ref running, 0); }
            });
        }

        /// <summary>Downloads both lists (conditional GET) and applies them. Returns true when something changed.</summary>
        public bool CheckNow(long now)
        {
            string blockEtag, whiteEtag;
            lock (sync) { state.LastCheck = now; blockEtag = state.BlockEtag; whiteEtag = state.WhiteEtag; }
            try
            {
                var b = Fetcher("blocklist.txt", blockEtag);
                var w = Fetcher("whitelist.txt", whiteEtag);
                bool changed = Apply(b.Item1, b.Item2, w.Item1, w.Item2, Math.Max(b.Item3, w.Item3));
                lock (sync) { state.LastSuccess = now; state.LastError = null; }
                Save();
                return changed;
            }
            catch (Exception e)
            {
                lock (sync) state.LastError = e.Message;
                Save();
                Log.Write("Shared lists: could not check GitHub (" + e.Message + "); keeping the last lists");
                return false;
            }
        }

        /// <summary>Applies downloaded text (null = unchanged since the last etag). serverTime is GitHub's clock (0 = unknown).</summary>
        public bool Apply(string blockText, string blockEtag, string whiteText, string whiteEtag, long serverTime)
        {
            lock (sync)
            {
                var before = string.Join(",", state.Block) + "|" + string.Join(",", AllowPaths());
                if (blockText != null)
                {
                    var lines = ParseLines(blockText);
                    if (lines != null) { state.Block = lines.Select(NormalizeDomain).Where(d => d != null).Distinct().ToList(); state.BlockEtag = blockEtag; }
                }
                if (whiteText != null)
                {
                    var lines = ParseLines(whiteText);
                    if (lines != null)
                    {
                        state.White = lines.Select(NormalizeWhite).Where(x => x != null && !IsAdult(x)).Distinct().ToList();
                        state.WhiteEtag = whiteEtag;
                    }
                }
                if (serverTime > 0)
                {
                    if (serverTime > state.ServerTime) state.ServerTime = serverTime;
                    foreach (var w in state.White) if (!state.FirstSeen.ContainsKey(w)) state.FirstSeen[w] = serverTime;
                }
                // A line taken off the list loses its place: adding it again waits another 24 hours.
                foreach (var gone in state.FirstSeen.Keys.Where(k => !state.White.Contains(k)).ToList()) state.FirstSeen.Remove(gone);
                var after = string.Join(",", state.Block) + "|" + string.Join(",", AllowPaths());
                if (before != after) Log.Write("Shared lists updated: " + state.Block.Count + " blocked, " + AllowPathsCount() + " whitelisted");
                return before != after;
            }
        }

        // ---- parsing ---------------------------------------------------------------------------------------

        /// <summary>Entry lines of a list file, or null when the file is too big to be a list.</summary>
        public static List<string> ParseLines(string text)
        {
            if (text == null || Encoding.UTF8.GetByteCount(text) > MaxBytes) return null;
            var lines = text.Split('\n').Select(l => l.Trim()).Where(l => l.Length > 0 && !l.StartsWith("#")).ToList();
            return lines.Count > MaxLines ? null : lines;
        }

        static readonly Regex HostRe = new Regex(@"^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$");

        static string StripUrl(string line)
        {
            var s = line.Trim().ToLowerInvariant();
            int hash = s.IndexOf(" #", StringComparison.Ordinal); if (hash >= 0) s = s.Substring(0, hash).Trim();
            s = Regex.Replace(s, @"^[a-z]+://", "");
            int q = s.IndexOfAny(new[] { '?', '#' }); if (q >= 0) s = s.Substring(0, q);
            return s.TrimEnd('/');
        }

        /// <summary>example.com from "https://www.example.com/x", or null.</summary>
        public static string NormalizeDomain(string line)
        {
            var s = StripUrl(line);
            int slash = s.IndexOf('/'); if (slash >= 0) s = s.Substring(0, slash);
            if (s.StartsWith("www.")) s = s.Substring(4);
            return HostRe.IsMatch(s) ? s : null;
        }

        /// <summary>"reddit.com/r/earthporn" from "https://www.reddit.com/r/EarthPorn/", or null.</summary>
        public static string NormalizeWhite(string line)
        {
            if (line == null) return null;
            var s = StripUrl(line);
            int slash = s.IndexOf('/');
            var host = slash >= 0 ? s.Substring(0, slash) : s;
            var path = slash >= 0 ? s.Substring(slash) : "";
            foreach (var sub in new[] { "www.", "old.", "new.", "np.", "m." }) if (host.StartsWith(sub)) { host = host.Substring(sub.Length); break; }
            if (!HostRe.IsMatch(host) || path.Contains("..") || path.Contains("*")) return null;
            return host + path;
        }

        bool IsAdult(string entry)
        {
            var host = entry.Split('/')[0];
            for (var h = host; h.Contains('.'); h = h.Substring(h.IndexOf('.') + 1))
                if (adult.Contains(h)) return true;
            return false;
        }

        // ---- download and state ---------------------------------------------------------------------------

        static Tuple<string, string, long> Download(string file, string etag)
        {
            ServicePointManager.SecurityProtocol |= SecurityProtocolType.Tls12;
            var req = (HttpWebRequest)WebRequest.Create(BaseUrl + file);
            req.Timeout = 15000; req.ReadWriteTimeout = 15000;
            req.UserAgent = "ShieldHero-PC/" + AppInfo.Version;
            req.AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate;
            if (!string.IsNullOrEmpty(etag)) req.Headers["If-None-Match"] = etag;
            HttpWebResponse res;
            try { res = (HttpWebResponse)req.GetResponse(); }
            catch (WebException e)
            {
                var r = e.Response as HttpWebResponse;
                if (r != null && r.StatusCode == HttpStatusCode.NotModified) { using (r) return Tuple.Create((string)null, etag, ServerTime(r)); }
                throw;
            }
            using (res)
            {
                if (res.ContentLength > MaxBytes) throw new Exception(file + " is too big");
                using (var reader = new StreamReader(res.GetResponseStream(), Encoding.UTF8))
                {
                    var buf = new char[MaxBytes + 1];
                    int n = 0, got;
                    while (n < buf.Length && (got = reader.Read(buf, n, buf.Length - n)) > 0) n += got;
                    if (n > MaxBytes) throw new Exception(file + " is too big");
                    return Tuple.Create(new string(buf, 0, n), res.Headers["ETag"], ServerTime(res));
                }
            }
        }

        static long ServerTime(HttpWebResponse r)
        {
            DateTime d;
            var v = r.Headers["Date"];
            if (v != null && DateTime.TryParse(v, CultureInfo.InvariantCulture, DateTimeStyles.AdjustToUniversal | DateTimeStyles.AssumeUniversal, out d))
                return (long)(d - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalMilliseconds;
            return 0;
        }

        State Load()
        {
            try
            {
                if (statePath != null && File.Exists(statePath))
                {
                    var s = new JavaScriptSerializer().Deserialize<State>(File.ReadAllText(statePath));
                    if (s != null)
                    {
                        if (s.Block == null) s.Block = new List<string>();
                        if (s.White == null) s.White = new List<string>();
                        if (s.FirstSeen == null) s.FirstSeen = new Dictionary<string, long>();
                        return s;
                    }
                }
            }
            catch { }
            return new State();
        }

        void Save()
        {
            if (statePath == null) return;
            try
            {
                string text;
                lock (sync) text = new JavaScriptSerializer().Serialize(state);
                var tmp = statePath + ".tmp";
                File.WriteAllText(tmp, text);
                if (File.Exists(statePath)) File.Replace(tmp, statePath, null); else File.Move(tmp, statePath);
            }
            catch (Exception e) { Log.Write("Shared lists: could not save (" + e.Message + ")"); }
        }
    }
}

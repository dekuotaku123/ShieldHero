using System;
using System.Collections.Generic;
using System.IO;
using System.Web.Script.Serialization;

namespace ShieldHeroPC
{
    /// <summary>
    /// Packs the ShieldHero browser extension (signed with a key made on this PC) and serves it to the
    /// browsers from http://127.0.0.1:47613/ext/. Chrome only installs it from there once it is enrolled
    /// in Chrome Enterprise Core; other Chromium browsers may refuse it on an unmanaged PC.
    /// </summary>
    public class ExtGuard
    {
        public static string UpdateUrl { get { return "http://127.0.0.1:" + ControlServer.Port + "/ext/update.xml"; } }
        public static string CrxUrl { get { return "http://127.0.0.1:" + ControlServer.Port + "/ext/shieldhero.crx"; } }

        public volatile string Id;
        public string Version;
        public string Error;
        public readonly List<string> Keywords;
        readonly string src;
        string lastHash;

        public ExtGuard()
        {
            src = Path.Combine(Paths.InstallDir, "extension");
            Keywords = HostsGuard.LoadDomains(Path.Combine(Paths.InstallDir, "adult-keywords.txt"));
        }

        static string Folder { get { return Path.Combine(Paths.DataDir, "ext"); } }
        /// <summary>Copy to load with "Load unpacked" (readable by everyone, writable only by the service).</summary>
        public static string UnpackedDir { get { return Path.Combine(Paths.InstallDir, "browser-extension"); } }
        public static string CrxPath { get { return Path.Combine(Folder, "shieldhero.crx"); } }

        /// <summary>Repacks the extension when its source changed. Returns true when an extension is ready.</summary>
        public bool Prepare()
        {
            if (!File.Exists(Path.Combine(src, "manifest.json"))) { Error = "extension source missing"; return false; }
            try
            {
                var want = Crx.SourceHash(src);
                if (want == lastHash && Id != null) return true;
                var statePath = Path.Combine(Folder, "state.json");
                var js = new JavaScriptSerializer();
                Dictionary<string, object> state = null;
                try { if (File.Exists(statePath)) state = js.Deserialize<Dictionary<string, object>>(File.ReadAllText(statePath)); } catch { }
                if (state != null && Convert.ToString(state["hash"]) == want && File.Exists(CrxPath))
                {
                    Id = Convert.ToString(state["id"]);
                    Version = Convert.ToString(state["version"]);
                }
                else
                {
                    Directory.CreateDirectory(Folder);
                    var key = Path.Combine(Folder, "key.xml");
                    Crx.EnsureKey(key);
                    string version;
                    Id = Crx.Pack(src, key, CrxPath, out version);
                    Version = version;
                    File.WriteAllText(statePath, js.Serialize(new Dictionary<string, object> { { "hash", want }, { "id", Id }, { "version", Version } }));
                    Log.Write("Browser extension " + Version + " packed (id " + Id + ")");
                }
                lastHash = want;
                Error = null;
                try { if (!File.Exists(Path.Combine(UnpackedDir, "manifest.json")) || !UnpackedMatches()) WriteUnpacked(UnpackedDir); }
                catch (Exception e) { Log.Write("Could not write the loadable extension copy: " + e.Message); }
                return true;
            }
            catch (Exception e)
            {
                if (Error != e.Message) Log.Write("Could not pack the browser extension: " + e.Message);
                Error = e.Message;
                return Id != null;
            }
        }

        /// <summary>
        /// Test mode: copies the extension to <paramref name="dir"/> with our public key in manifest.json, so a browser
        /// that loads it unpacked gives it the same id as the packed one (and the service accepts its check-ins).
        /// </summary>
        public void WriteUnpacked(string dir)
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, true);
            foreach (var file in Directory.GetFiles(src, "*", SearchOption.AllDirectories))
            {
                var target = Path.Combine(dir, file.Substring(src.Length).TrimStart('\\'));
                Directory.CreateDirectory(Path.GetDirectoryName(target));
                File.Copy(file, target);
            }
            var js = new JavaScriptSerializer();
            var manifestPath = Path.Combine(dir, "manifest.json");
            var manifest = js.Deserialize<Dictionary<string, object>>(File.ReadAllText(manifestPath));
            manifest["key"] = Convert.ToBase64String(Crx.PublicKeyDer(Path.Combine(Folder, "key.xml")));
            File.WriteAllText(manifestPath, js.Serialize(manifest));
            if (dir == UnpackedDir) File.WriteAllText(Path.Combine(Folder, "unpacked.hash"), Crx.SourceHash(src) + "|" + Id);
        }

        bool UnpackedMatches()
        {
            var a = Crx.SourceHash(src);
            var copy = Path.Combine(Folder, "unpacked.hash");
            return File.Exists(copy) && File.ReadAllText(copy) == a + "|" + Id;
        }

        public string UpdateXml() { return Crx.UpdateManifest(Id, Version, CrxUrl); }
    }
}

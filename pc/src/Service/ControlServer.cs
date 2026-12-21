using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;

namespace ShieldHeroPC
{
    /// <summary>
    /// Serves the control page on http://127.0.0.1:47613 only. Every request must carry the secret token
    /// from C:\ProgramData\ShieldHeroPC\ui-token.txt, so websites cannot talk to it.
    /// </summary>
    public class ControlServer : IDisposable
    {
        public const int Port = 47613;
        readonly Shield shield;
        readonly HttpListener listener = new HttpListener();
        readonly string token;
        readonly JavaScriptSerializer json = new JavaScriptSerializer();
        Thread thread;

        public ControlServer(Shield shield)
        {
            this.shield = shield;
            token = EnsureToken();
            listener.Prefixes.Add("http://127.0.0.1:" + Port + "/");
        }

        public static string EnsureToken()
        {
            Directory.CreateDirectory(Paths.DataDir);
            if (File.Exists(Paths.TokenFile))
            {
                var t = File.ReadAllText(Paths.TokenFile).Trim();
                if (t.Length >= 32) return t;
            }
            var bytes = new byte[24];
            using (var rng = RandomNumberGenerator.Create()) rng.GetBytes(bytes);
            var token = BitConverter.ToString(bytes).Replace("-", "").ToLowerInvariant();
            File.WriteAllText(Paths.TokenFile, token);
            return token;
        }

        public void Start()
        {
            listener.Start();
            thread = new Thread(Loop) { IsBackground = true, Name = "control" };
            thread.Start();
        }

        void Loop()
        {
            while (listener.IsListening)
            {
                HttpListenerContext ctx;
                try { ctx = listener.GetContext(); } catch { return; }
                ThreadPool.QueueUserWorkItem(_ => Handle(ctx));
            }
        }

        void Handle(HttpListenerContext ctx)
        {
            var req = ctx.Request;
            var res = ctx.Response;
            try
            {
                var host = req.Headers["Host"] ?? "";
                var path = req.Url.AbsolutePath;
                // Browser extension routes: no token (browsers cannot send one), but only for 127.0.0.1.
                if (path.StartsWith("/ext/") && host == "127.0.0.1:" + Port) { HandleExtension(req, res, path); return; }
                // DNS-rebinding guard + token check.
                var t = req.Headers["X-Token"] ?? req.QueryString["t"];
                if (host != "127.0.0.1:" + Port || t != token) { Send(res, 403, "text/plain", "Forbidden"); return; }
                res.AddHeader("Cache-Control", "no-store");
                res.AddHeader("X-Frame-Options", "DENY");
                if (req.HttpMethod == "GET" && (path == "/" || path == "/index.html"))
                {
                    Send(res, 200, "text/html; charset=utf-8", File.ReadAllText(Path.Combine(Paths.InstallDir, "ui", "index.html"), Encoding.UTF8));
                }
                else if (req.HttpMethod == "GET" && path == "/api/status")
                {
                    Send(res, 200, "application/json", json.Serialize(shield.Status()));
                }
                else if (req.HttpMethod == "POST" && path == "/api/challenge")
                {
                    string body;
                    using (var r = new StreamReader(req.InputStream, Encoding.UTF8)) body = r.ReadToEnd();
                    var data = string.IsNullOrWhiteSpace(body) ? new Dictionary<string, object>() : json.Deserialize<Dictionary<string, object>>(body);
                    var action = data.ContainsKey("action") ? Convert.ToString(data["action"]) : "";
                    Send(res, 200, "application/json", json.Serialize(shield.NewChallenge(action)));
                }
                else if (req.HttpMethod == "POST" && path.StartsWith("/api/do/"))
                {
                    string body;
                    using (var r = new StreamReader(req.InputStream, Encoding.UTF8)) body = r.ReadToEnd();
                    var data = string.IsNullOrWhiteSpace(body) ? new Dictionary<string, object>() : json.Deserialize<Dictionary<string, object>>(body);
                    var err = shield.Apply(path.Substring("/api/do/".Length), data);
                    Send(res, err == null ? 200 : 400, "application/json", json.Serialize(new Dictionary<string, object> { { "ok", err == null }, { "error", err } }));
                }
                else Send(res, 404, "text/plain", "Not found");
            }
            catch (Exception e)
            {
                try { Send(res, 500, "text/plain", e.Message); } catch { }
            }
        }

        void HandleExtension(HttpListenerRequest req, HttpListenerResponse res, string path)
        {
            res.AddHeader("Cache-Control", "no-store");
            var ext = shield.Ext;
            var id = ext.Id;
            if (id == null) { Send(res, 404, "text/plain", "Not ready"); return; }
            if (req.HttpMethod == "GET" && path == "/ext/update.xml") { Send(res, 200, "text/xml", ext.UpdateXml()); return; }
            if (req.HttpMethod == "GET" && path == "/ext/shieldhero.crx")
            {
                byte[] data;
                try { data = File.ReadAllBytes(ExtGuard.CrxPath); } catch { Send(res, 404, "text/plain", "Not ready"); return; }
                Send(res, 200, "application/x-chrome-extension", data);
                return;
            }
            if (req.HttpMethod == "POST" && path == "/ext/hello")
            {
                // Only our extension can send this Origin (web pages cannot fake it). Which browser it runs in is read
                // from the connection itself, so another program cannot check in on a browser's behalf.
                if (req.Headers["Origin"] != "chrome-extension://" + id) { Send(res, 403, "text/plain", "Forbidden"); return; }
                int pid = WinProc.TcpOwnerPid(req.RemoteEndPoint.Port, Port);
                if (pid > 0) shield.Browsers.NoteHello(pid);
                Send(res, 200, "application/json", json.Serialize(shield.ExtConfig()));
                return;
            }
            Send(res, 404, "text/plain", "Not found");
        }

        static void Send(HttpListenerResponse res, int code, string type, string body)
        {
            Send(res, code, type, Encoding.UTF8.GetBytes(body));
        }

        static void Send(HttpListenerResponse res, int code, string type, byte[] bytes)
        {
            res.StatusCode = code;
            res.ContentType = type;
            res.ContentLength64 = bytes.Length;
            res.OutputStream.Write(bytes, 0, bytes.Length);
            res.OutputStream.Close();
        }

        public void Dispose()
        {
            try { listener.Stop(); listener.Close(); } catch { }
        }
    }
}

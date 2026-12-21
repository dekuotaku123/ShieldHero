using System;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Windows.Forms;

namespace ShieldHeroPC
{
    /// <summary>Start-menu shortcut: opens the control page with the local access token.</summary>
    public static class Launcher
    {
        [STAThread]
        public static void Main()
        {
            var dataDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "ShieldHeroPC");
            var tokenFile = Path.Combine(dataDir, "ui-token.txt");
            string token = null;
            try { token = File.ReadAllText(tokenFile).Trim(); } catch { }
            var url = "http://127.0.0.1:47613/?t=" + token;
            bool up = false;
            try
            {
                var req = (HttpWebRequest)WebRequest.Create("http://127.0.0.1:47613/api/status");
                req.Headers["X-Token"] = token ?? "";
                req.Timeout = 3000;
                using (req.GetResponse()) up = true;
            }
            catch { }
            if (!up)
            {
                MessageBox.Show("The ShieldHero PC service is not running yet. It starts automatically within a minute; try again shortly.",
                    "ShieldHero PC", MessageBoxButtons.OK, MessageBoxIcon.Information);
                return;
            }
            Process.Start(new ProcessStartInfo(url) { UseShellExecute = true });
        }
    }
}

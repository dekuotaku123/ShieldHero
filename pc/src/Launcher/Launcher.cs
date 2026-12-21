using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

[assembly: AssemblyTitle("ShieldHero PC")]
[assembly: AssemblyProduct("ShieldHero PC")]
[assembly: AssemblyDescription("ShieldHero PC dashboard")]

namespace ShieldHeroPC
{
    /// <summary>
    /// Start-menu shortcut: opens the dashboard in its own window (drawn by Windows' built-in WebView2),
    /// not as a tab in a browser. Falls back to a browser window only if WebView2 can't start.
    /// </summary>
    public static class Launcher
    {
        public const string Title = "ShieldHero PC";
        public const string Origin = "http://127.0.0.1:47613/";

        [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr hWnd);
        [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr hWnd, int cmd);
        [DllImport("user32.dll")] static extern bool IsIconic(IntPtr hWnd);

        [STAThread]
        public static void Main()
        {
            bool first;
            using (var mutex = new Mutex(true, "Local\\ShieldHeroPC-Dashboard", out first))
            {
                if (!first) { BringExistingToFront(); return; }

                var dataDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "ShieldHeroPC");
                string token = null;
                try { token = File.ReadAllText(Path.Combine(dataDir, "ui-token.txt")).Trim(); } catch { }
                var url = Origin + "?t=" + token;
                if (!ServiceUp(token))
                {
                    MessageBox.Show("The ShieldHero PC service is not running yet. It starts automatically within a minute; try again shortly.",
                        Title, MessageBoxButtons.OK, MessageBoxIcon.Information);
                    return;
                }
                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);
                try { Run(url); }
                catch (FileNotFoundException) { Launcher.OpenFallback(url); }   // WebView2 DLLs missing next to the exe
                catch (FileLoadException) { Launcher.OpenFallback(url); }
                GC.KeepAlive(mutex);
            }
        }

        // Kept separate so a missing WebView2 DLL fails when this method is compiled, inside Main's try.
        [System.Runtime.CompilerServices.MethodImpl(System.Runtime.CompilerServices.MethodImplOptions.NoInlining)]
        static void Run(string url) { Application.Run(new DashboardForm(url)); }

        static bool ServiceUp(string token)
        {
            try
            {
                var req = (HttpWebRequest)WebRequest.Create(Origin + "api/status");
                req.Headers["X-Token"] = token ?? "";
                req.Timeout = 3000;
                using (req.GetResponse()) return true;
            }
            catch { return false; }
        }

        static void BringExistingToFront()
        {
            var me = Process.GetCurrentProcess();
            foreach (var p in Process.GetProcessesByName(me.ProcessName))
            {
                try
                {
                    if (p.Id == me.Id || p.MainWindowHandle == IntPtr.Zero) continue;
                    if (IsIconic(p.MainWindowHandle)) ShowWindow(p.MainWindowHandle, 9);   // SW_RESTORE
                    SetForegroundWindow(p.MainWindowHandle);
                    return;
                }
                catch { }
                finally { p.Dispose(); }
            }
        }

        /// <summary>Opens a link in the user's normal browser.</summary>
        public static void OpenExternal(string url)
        {
            try { Process.Start(new ProcessStartInfo(url) { UseShellExecute = true }); } catch { }
        }

        /// <summary>
        /// Used only when WebView2 can't start: an app-style browser window (no tabs or address bar) in Brave,
        /// Chrome or Edge, otherwise a normal tab in the default browser.
        /// </summary>
        public static void OpenFallback(string url)
        {
            var local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            var pf = Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles);
            var pf86 = Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86);
            var candidates = new[]
            {
                Path.Combine(pf, @"BraveSoftware\Brave-Browser\Application\brave.exe"),
                Path.Combine(local, @"BraveSoftware\Brave-Browser\Application\brave.exe"),
                Path.Combine(pf, @"Google\Chrome\Application\chrome.exe"),
                Path.Combine(pf86, @"Google\Chrome\Application\chrome.exe"),
                Path.Combine(local, @"Google\Chrome\Application\chrome.exe"),
                Path.Combine(pf86, @"Microsoft\Edge\Application\msedge.exe"),
            };
            foreach (var exe in candidates)
            {
                if (!File.Exists(exe)) continue;
                try { Process.Start(new ProcessStartInfo(exe, "--app=\"" + url + "\"") { UseShellExecute = false }); return; }
                catch { }
            }
            OpenExternal(url);
        }
    }

    public class DashboardForm : Form
    {
        readonly string url;
        readonly WebView2 web;
        static readonly Color Cream = Color.FromArgb(0xFD, 0xF3, 0xE3);

        public DashboardForm(string url)
        {
            this.url = url;
            Text = Launcher.Title;
            BackColor = Cream;
            StartPosition = FormStartPosition.CenterScreen;
            var area = Screen.PrimaryScreen.WorkingArea;
            Size = new Size(Math.Min(1200, area.Width - 40), Math.Min(860, area.Height - 40));
            MinimumSize = new Size(640, 480);
            try { Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }

            web = new WebView2 { Dock = DockStyle.Fill, DefaultBackgroundColor = Cream };
            Controls.Add(web);
            Load += async (s, e) => await StartAsync();
        }

        async Task StartAsync()
        {
            string error = null;
            try
            {
                // The install folder is read-only for users, so WebView2 keeps its cache in the user's own AppData.
                var udf = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), @"ShieldHeroPC\WebView2");
                Directory.CreateDirectory(udf);
                var env = await CoreWebView2Environment.CreateAsync(null, udf, null);
                await web.EnsureCoreWebView2Async(env);
                var core = web.CoreWebView2;
                core.Settings.AreDevToolsEnabled = false;
                core.Settings.IsStatusBarEnabled = false;
                core.Settings.IsGeneralAutofillEnabled = false;
                core.Settings.IsPasswordAutosaveEnabled = false;
                // Only the dashboard opens inside this window; any other link goes to the normal browser.
                core.NavigationStarting += (s, e) =>
                {
                    if (e.Uri.StartsWith(Launcher.Origin, StringComparison.OrdinalIgnoreCase)) return;
                    e.Cancel = true;
                    Launcher.OpenExternal(e.Uri);
                };
                core.NewWindowRequested += (s, e) =>
                {
                    e.Handled = true;
                    Launcher.OpenExternal(e.Uri);
                };
                core.Navigate(url);
            }
            catch (Exception ex) { error = ex.Message; }
            if (error != null)
            {
                Launcher.OpenFallback(url);
                Close();
            }
        }
    }
}

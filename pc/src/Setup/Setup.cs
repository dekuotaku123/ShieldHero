using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.ServiceProcess;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Win32;

// "Setup ShieldHero PC.exe": installs or updates ShieldHero PC from the files embedded in it
// (manifest resources named "payload/<relative path>").
//   (no arguments)      show the setup window
//   --quiet  or  /S     install with no window; exit 0 = installed, 2 = protection is on (locked), 1 = other error
//   --extract-to <dir>  only extract the payload into <dir> (testing; no admin actions)

namespace ShieldHeroPC
{
    public static class SetupProgram
    {
        [STAThread]
        public static int Main(string[] args)
        {
            bool quiet = false;
            string extractTo = null;
            for (int i = 0; i < args.Length; i++)
            {
                string a = args[i];
                if (a.Equals("--quiet", StringComparison.OrdinalIgnoreCase) || a.Equals("/S", StringComparison.OrdinalIgnoreCase)
                    || a.Equals("/quiet", StringComparison.OrdinalIgnoreCase))
                    quiet = true;
                else if (a.Equals("--extract-to", StringComparison.OrdinalIgnoreCase) && i + 1 < args.Length)
                    extractTo = args[++i];
            }

            if (extractTo != null)
            {
                try
                {
                    long bytes;
                    Installer.ExtractPayload(Path.GetFullPath(extractTo), null, out bytes);
                    return Installer.ExitOk;
                }
                catch { return Installer.ExitError; }
            }

            if (quiet)
            {
                try
                {
                    bool desktop = !Installer.IsInstalled() || File.Exists(AppInfo.DesktopLink);
                    string err = Installer.Run(desktop, null);
                    if (err == null) return Installer.ExitOk;
                    return err == Installer.LockedMessage ? Installer.ExitLocked : Installer.ExitError;
                }
                catch { return Installer.ExitError; }
            }

            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.Run(new SetupForm());
            return Installer.ExitOk;
        }
    }

    /// <summary>The install work, separate from the window. Needs administrator rights (except ExtractPayload).</summary>
    public static class Installer
    {
        public const int ExitOk = 0;
        public const int ExitError = 1;
        public const int ExitLocked = 2;
        public const string LockedMessage =
            "Protection is on, so ShieldHero PC is locked. Open ShieldHero PC, turn protection off (typed challenge), then run Setup again.";
        const string PayloadPrefix = "payload/";

        public static string ServiceExePath { get { return Path.Combine(AppInfo.InstallDir, AppInfo.ServiceExe); } }
        public static string LauncherPath { get { return Path.Combine(AppInfo.InstallDir, AppInfo.LauncherExe); } }
        public static string UninstallerPath { get { return Path.Combine(AppInfo.InstallDir, AppInfo.UninstallExe); } }

        public static bool ServiceExists()
        {
            try
            {
                foreach (ServiceController s in ServiceController.GetServices())
                {
                    bool match = string.Equals(s.ServiceName, AppInfo.ServiceName, StringComparison.OrdinalIgnoreCase);
                    s.Dispose();
                    if (match) return true;
                }
            }
            catch { }
            return false;
        }

        /// <summary>True when a copy is already installed (service registered or its exe in the install folder).</summary>
        public static bool IsInstalled()
        {
            return ServiceExists() || File.Exists(ServiceExePath);
        }

        /// <summary>DisplayVersion of the existing Settings > Apps entry, or null.</summary>
        public static string InstalledVersion()
        {
            try
            {
                using (RegistryKey hklm = RegistryKey.OpenBaseKey(RegistryHive.LocalMachine, RegistryView.Registry64))
                using (RegistryKey k = hklm.OpenSubKey(AppInfo.UninstallKey))
                {
                    if (k == null) return null;
                    object v = k.GetValue("DisplayVersion");
                    string s = v == null ? null : v.ToString().Trim();
                    return string.IsNullOrEmpty(s) ? null : s;
                }
            }
            catch { return null; }
        }

        /// <summary>Starts the dashboard as the signed-in user (not elevated), via Explorer.</summary>
        public static void OpenApp()
        {
            Process.Start("explorer.exe", "\"" + LauncherPath + "\"");
        }

        /// <summary>Installs or updates. Returns null on success, LockedMessage when protection is on, otherwise an error message naming the failed step.</summary>
        public static string Run(bool desktopShortcut, Action<int, string> progress)
        {
            if (progress == null) progress = delegate { };
            bool hadService = ServiceExists();
            bool serviceStopped = false;
            string step = "";
            try
            {
                // 1. Stop the running service (the watchdog first, so it cannot restart it mid-copy).
                step = "Stopping ShieldHero PC";
                progress(3, step + "...");
                if (hadService)
                {
                    RunTool("schtasks.exe", "/Change /TN \"" + AppInfo.TaskName + "\" /DISABLE");
                    if (!StopService())
                    {
                        RunTool("schtasks.exe", "/Change /TN \"" + AppInfo.TaskName + "\" /ENABLE");
                        return LockedMessage;
                    }
                    serviceStopped = true;
                }

                // 2. Close open dashboard windows; they keep their files in use.
                step = "Closing the ShieldHero PC window";
                progress(8, step + "...");
                KillProcesses(Path.GetFileNameWithoutExtension(AppInfo.LauncherExe));

                // 3. Copy the files.
                step = "Copying files";
                progress(10, step + "...");
                string dir = AppInfo.InstallDir;
                Directory.CreateDirectory(dir);
                string ext = Path.Combine(dir, "extension");
                if (Directory.Exists(ext)) Retry(delegate { Directory.Delete(ext, true); });
                string legacy = Path.Combine(dir, "uninstall.ps1");
                if (File.Exists(legacy)) Retry(delegate { File.Delete(legacy); });
                long bytes;
                ExtractPayload(dir, delegate (int done, int total, string name)
                {
                    progress(10 + (total == 0 ? 0 : 55 * done / total), "Copying " + name);
                }, out bytes);
                if (!File.Exists(ServiceExePath)) throw new Exception(AppInfo.ServiceExe + " is missing from this Setup.");

                // 4. Register the Windows service.
                step = "Registering the service";
                progress(70, step + "...");
                if (!ServiceExists())
                    Sc("create " + AppInfo.ServiceName + " binPath= \"\\\"" + ServiceExePath + "\\\"\" start= auto DisplayName= \"" + AppInfo.ServiceDisplayName + "\"");
                Sc("description " + AppInfo.ServiceName + " \"" + AppInfo.ServiceDescription + "\"");
                Sc("failure " + AppInfo.ServiceName + " reset= 86400 actions= restart/2000/restart/2000/restart/5000");
                Sc("failureflag " + AppInfo.ServiceName + " 1");

                // 5. Watchdog: starts the service again within a minute if it is ever stopped.
                step = "Creating the watchdog task";
                progress(76, step + "...");
                int code;
                string output = RunTool("schtasks.exe", "/Create /TN \"" + AppInfo.TaskName + "\" /SC MINUTE /MO 1 /RU SYSTEM /RL HIGHEST /TR \"sc.exe start " + AppInfo.ServiceName + "\" /F", out code);
                if (code != 0) throw new Exception("schtasks.exe exit code " + code + ". " + output);

                // 6. Shortcuts.
                step = "Creating shortcuts";
                progress(82, step + "...");
                CreateShortcut(AppInfo.StartMenuLink);
                if (desktopShortcut) CreateShortcut(AppInfo.DesktopLink);
                else if (File.Exists(AppInfo.DesktopLink)) File.Delete(AppInfo.DesktopLink);

                // 7. Settings > Apps entry.
                step = "Adding ShieldHero PC to Settings > Apps";
                progress(88, step + "...");
                WriteUninstallEntry(DirectorySize(dir));

                // 8. Start protection.
                step = "Starting ShieldHero PC";
                progress(92, step + "...");
                StartService();
                serviceStopped = false;
                string token = Path.Combine(AppInfo.DataDir, "ui-token.txt");
                for (int i = 0; i < 30 && !File.Exists(token); i++) Thread.Sleep(500);

                progress(100, "ShieldHero PC is installed.");
                return null;
            }
            catch (Exception ex)
            {
                string msg = step + " failed: " + ex.Message;
                if (serviceStopped)
                {
                    // Do not leave the PC unprotected: bring the old copy back up.
                    RunTool("schtasks.exe", "/Change /TN \"" + AppInfo.TaskName + "\" /ENABLE");
                    try { StartService(); msg += " ShieldHero PC was started again."; }
                    catch { msg += " ShieldHero PC could not be started again."; }
                }
                return msg + " Run Setup again to finish.";
            }
        }

        /// <summary>Writes every "payload/..." resource under dir (overwriting). progress gets (done, total, relative path).</summary>
        public static void ExtractPayload(string dir, Action<int, int, string> progress, out long totalBytes)
        {
            Assembly asm = Assembly.GetExecutingAssembly();
            List<string> names = new List<string>();
            foreach (string n in asm.GetManifestResourceNames())
                if (n.StartsWith(PayloadPrefix, StringComparison.Ordinal)) names.Add(n);
            if (names.Count == 0) throw new Exception("This Setup contains no files.");

            string root = Path.GetFullPath(dir).TrimEnd('\\') + "\\";
            totalBytes = 0;
            for (int i = 0; i < names.Count; i++)
            {
                string rel = names[i].Substring(PayloadPrefix.Length).Replace('/', '\\');
                if (rel.Length == 0 || rel.Contains("..") || rel.Contains(":") || rel.StartsWith("\\"))
                    throw new Exception("Refusing the unsafe file name " + names[i]);
                string target = Path.GetFullPath(Path.Combine(root, rel));
                if (!target.StartsWith(root, StringComparison.OrdinalIgnoreCase))
                    throw new Exception("Refusing the unsafe file name " + names[i]);
                if (progress != null) progress(i, names.Count, rel);

                Directory.CreateDirectory(Path.GetDirectoryName(target));
                string name = names[i];
                long written = 0;
                Retry(delegate
                {
                    using (Stream src = asm.GetManifestResourceStream(name))
                    using (FileStream dst = new FileStream(target, FileMode.Create, FileAccess.Write, FileShare.None))
                    {
                        src.CopyTo(dst);
                        written = dst.Length;
                    }
                });
                totalBytes += written;
            }
            if (progress != null) progress(names.Count, names.Count, "");
        }

        // ---- steps ----

        /// <summary>Stops the service. False when it refuses (protection on) or does not stop within 15 s.</summary>
        static bool StopService()
        {
            try
            {
                using (ServiceController sc = new ServiceController(AppInfo.ServiceName))
                {
                    sc.Refresh();
                    if (sc.Status == ServiceControllerStatus.Stopped) return true;
                    if (sc.Status != ServiceControllerStatus.StopPending) sc.Stop();
                    sc.WaitForStatus(ServiceControllerStatus.Stopped, TimeSpan.FromSeconds(15));
                    sc.Refresh();
                    if (sc.Status != ServiceControllerStatus.Stopped) return false;
                }
            }
            catch { return false; }
            // Give the process a moment to exit and release its files.
            string name = Path.GetFileNameWithoutExtension(AppInfo.ServiceExe);
            for (int i = 0; i < 20 && Process.GetProcessesByName(name).Length > 0; i++) Thread.Sleep(250);
            return true;
        }

        static void StartService()
        {
            using (ServiceController sc = new ServiceController(AppInfo.ServiceName))
            {
                sc.Refresh();
                if (sc.Status != ServiceControllerStatus.Running && sc.Status != ServiceControllerStatus.StartPending)
                {
                    try { sc.Start(); }
                    catch (InvalidOperationException)
                    {
                        // Already running (started by the watchdog meanwhile) is fine.
                        sc.Refresh();
                        if (sc.Status != ServiceControllerStatus.Running && sc.Status != ServiceControllerStatus.StartPending) throw;
                    }
                }
                try { sc.WaitForStatus(ServiceControllerStatus.Running, TimeSpan.FromSeconds(15)); }
                catch (System.ServiceProcess.TimeoutException) { throw new Exception("The service did not start within 15 seconds."); }
            }
        }

        static void KillProcesses(string name)
        {
            foreach (Process p in Process.GetProcessesByName(name))
            {
                try { p.Kill(); p.WaitForExit(5000); } catch { }
                p.Dispose();
            }
        }

        static void CreateShortcut(string path)
        {
            Directory.CreateDirectory(Path.GetDirectoryName(path));
            Type t = Type.GetTypeFromProgID("WScript.Shell");
            if (t == null) throw new Exception("WScript.Shell is not available.");
            object sh = null, lnk = null;
            try
            {
                sh = Activator.CreateInstance(t);
                lnk = t.InvokeMember("CreateShortcut", BindingFlags.InvokeMethod, null, sh, new object[] { path });
                Type lt = lnk.GetType();
                lt.InvokeMember("TargetPath", BindingFlags.SetProperty, null, lnk, new object[] { LauncherPath });
                lt.InvokeMember("WorkingDirectory", BindingFlags.SetProperty, null, lnk, new object[] { AppInfo.InstallDir });
                lt.InvokeMember("Description", BindingFlags.SetProperty, null, lnk, new object[] { "ShieldHero PC" });
                lt.InvokeMember("IconLocation", BindingFlags.SetProperty, null, lnk, new object[] { LauncherPath + ",0" });
                lt.InvokeMember("Save", BindingFlags.InvokeMethod, null, lnk, null);
            }
            finally
            {
                if (lnk != null && Marshal.IsComObject(lnk)) Marshal.FinalReleaseComObject(lnk);
                if (sh != null && Marshal.IsComObject(sh)) Marshal.FinalReleaseComObject(sh);
            }
        }

        static void WriteUninstallEntry(long installedBytes)
        {
            using (RegistryKey hklm = RegistryKey.OpenBaseKey(RegistryHive.LocalMachine, RegistryView.Registry64))
            using (RegistryKey k = hklm.CreateSubKey(AppInfo.UninstallKey))
            {
                string uninst = "\"" + UninstallerPath + "\"";
                k.SetValue("DisplayName", AppInfo.Name, RegistryValueKind.String);
                k.SetValue("DisplayVersion", AppInfo.Version, RegistryValueKind.String);
                k.SetValue("Publisher", AppInfo.Publisher, RegistryValueKind.String);
                k.SetValue("DisplayIcon", LauncherPath + ",0", RegistryValueKind.String);
                k.SetValue("InstallLocation", AppInfo.InstallDir, RegistryValueKind.String);
                k.SetValue("UninstallString", uninst, RegistryValueKind.String);
                k.SetValue("QuietUninstallString", uninst + " --quiet", RegistryValueKind.String);
                k.SetValue("NoModify", 1, RegistryValueKind.DWord);
                k.SetValue("NoRepair", 1, RegistryValueKind.DWord);
                k.SetValue("EstimatedSize", (int)Math.Min(int.MaxValue, installedBytes / 1024), RegistryValueKind.DWord);
                k.SetValue("InstallDate", DateTime.Now.ToString("yyyyMMdd"), RegistryValueKind.String);
            }
        }

        // ---- helpers ----

        static long DirectorySize(string dir)
        {
            long total = 0;
            foreach (string f in Directory.GetFiles(dir, "*", SearchOption.AllDirectories))
            {
                try { total += new FileInfo(f).Length; } catch { }
            }
            return total;
        }

        /// <summary>Runs an action, retrying a few times when a file is in use.</summary>
        static void Retry(Action action)
        {
            for (int attempt = 1; ; attempt++)
            {
                try { action(); return; }
                catch (IOException) { if (attempt >= 8) throw; }
                catch (UnauthorizedAccessException) { if (attempt >= 8) throw; }
                Thread.Sleep(500);
            }
        }

        static void Sc(string args)
        {
            int code;
            string output = RunTool("sc.exe", args, out code);
            if (code != 0) throw new Exception("sc.exe " + args.Split(' ')[0] + " exit code " + code + ". " + output.Trim());
        }

        static void RunTool(string exe, string args)
        {
            int code;
            RunTool(exe, args, out code);
        }

        /// <summary>Runs a System32 tool hidden, returns its output; exitCode is -1 if it could not run.</summary>
        static string RunTool(string exe, string args, out int exitCode)
        {
            exitCode = -1;
            try
            {
                ProcessStartInfo psi = new ProcessStartInfo(Path.Combine(Environment.SystemDirectory, exe), args);
                psi.UseShellExecute = false;
                psi.CreateNoWindow = true;
                psi.RedirectStandardOutput = true;
                psi.RedirectStandardError = true;
                using (Process p = Process.Start(psi))
                {
                    Task<string> err = p.StandardError.ReadToEndAsync();
                    string output = p.StandardOutput.ReadToEnd();
                    if (!p.WaitForExit(60000)) { try { p.Kill(); } catch { } return "timed out"; }
                    exitCode = p.ExitCode;
                    return (output + " " + err.Result).Trim();
                }
            }
            catch (Exception ex) { return ex.Message; }
        }
    }

    /// <summary>The setup window.</summary>
    public class SetupForm : Form
    {
        static readonly Color Paper = ColorTranslator.FromHtml("#FDF3E3");
        static readonly Color Ink = ColorTranslator.FromHtml("#121212");
        static readonly Color Muted = ColorTranslator.FromHtml("#4a4a55");
        static readonly Color Yellow = ColorTranslator.FromHtml("#FFD93D");
        static readonly Color Red = ColorTranslator.FromHtml("#FF6B6B");

        readonly Label title, version, description, folderCaption, status;
        readonly TextBox folder;
        readonly CheckBox desktop;
        readonly BrutalProgress bar;
        readonly Button primary, secondary;
        bool busy, done;

        public SetupForm()
        {
            SuspendLayout();
            AutoScaleDimensions = new SizeF(96F, 96F);
            AutoScaleMode = AutoScaleMode.Dpi;
            Text = "ShieldHero PC Setup";
            Font = new Font("Segoe UI", 9.75F);
            BackColor = Paper;
            ForeColor = Ink;
            FormBorderStyle = FormBorderStyle.FixedDialog;
            MaximizeBox = false;
            MinimizeBox = true;
            StartPosition = FormStartPosition.CenterScreen;
            ClientSize = new Size(560, 420);
            try { Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }

            PictureBox logo = new PictureBox();
            logo.Bounds = new Rectangle(28, 26, 72, 72);
            logo.SizeMode = PictureBoxSizeMode.Zoom;
            logo.BackColor = Color.Transparent;
            try
            {
                Stream s = Assembly.GetExecutingAssembly().GetManifestResourceStream("logo.png");
                if (s != null) logo.Image = Image.FromStream(s);
            }
            catch { }
            Controls.Add(logo);

            title = MakeLabel("ShieldHero PC", new Font("Segoe UI", 20F, FontStyle.Bold), Ink, new Rectangle(114, 28, 420, 42));
            version = MakeLabel("Version " + AppInfo.Version, new Font("Segoe UI", 10F, FontStyle.Bold), Muted, new Rectangle(117, 72, 420, 22));
            description = MakeLabel("Blocks adult sites on this PC for every browser and app. It starts with Windows, and turning it off or removing it needs a typed challenge.",
                Font, Muted, new Rectangle(28, 116, 504, 46));
            folderCaption = MakeLabel("Install folder", new Font("Segoe UI", 9F, FontStyle.Bold), Ink, new Rectangle(28, 172, 504, 20));

            folder = new TextBox();
            folder.Bounds = new Rectangle(28, 194, 504, 26);
            folder.ReadOnly = true;
            folder.BackColor = Color.White;
            folder.ForeColor = Ink;
            folder.BorderStyle = BorderStyle.FixedSingle;
            folder.Text = AppInfo.InstallDir;
            folder.TabStop = false;
            Controls.Add(folder);

            desktop = new CheckBox();
            desktop.Text = "Create a desktop shortcut";
            desktop.Checked = true;
            desktop.Bounds = new Rectangle(28, 232, 504, 26);
            desktop.ForeColor = Ink;
            desktop.BackColor = Color.Transparent;
            Controls.Add(desktop);

            status = MakeLabel("", Font, Ink, new Rectangle(28, 266, 504, 60));
            status.Padding = new Padding(0);

            bar = new BrutalProgress();
            bar.Bounds = new Rectangle(28, 334, 504, 16);
            bar.Visible = false;
            Controls.Add(bar);

            primary = MakeButton("Install", Yellow, new Rectangle(298, 362, 128, 40));
            secondary = MakeButton("Cancel", Color.White, new Rectangle(436, 362, 96, 40));
            primary.Click += OnPrimary;
            secondary.Click += delegate { Close(); };
            AcceptButton = primary;
            CancelButton = secondary;

            ResumeLayout(false);

            if (Installer.IsInstalled())
            {
                string v = Installer.InstalledVersion();
                primary.Text = "Update";
                status.ForeColor = Muted;
                status.Text = v != null
                    ? "Version " + v + " is installed. Setup will update it to version " + AppInfo.Version + "."
                    : "ShieldHero PC is already installed. Setup will update it to version " + AppInfo.Version + ".";
            }
        }

        Label MakeLabel(string text, Font font, Color color, Rectangle bounds)
        {
            Label l = new Label();
            l.Text = text;
            l.Font = font;
            l.ForeColor = color;
            l.BackColor = Color.Transparent;
            l.Bounds = bounds;
            l.AutoSize = false;
            l.UseMnemonic = false;
            Controls.Add(l);
            return l;
        }

        Button MakeButton(string text, Color back, Rectangle bounds)
        {
            Button b = new Button();
            b.Text = text;
            b.Bounds = bounds;
            b.FlatStyle = FlatStyle.Flat;
            b.FlatAppearance.BorderColor = Ink;
            b.FlatAppearance.BorderSize = 2;
            b.FlatAppearance.MouseOverBackColor = ControlPaint.Dark(back, 0.05F);
            b.FlatAppearance.MouseDownBackColor = ControlPaint.Dark(back, 0.15F);
            b.BackColor = back;
            b.ForeColor = Ink;
            b.Font = new Font("Segoe UI", 10.5F, FontStyle.Bold);
            b.Cursor = Cursors.Hand;
            b.UseVisualStyleBackColor = false;
            Controls.Add(b);
            return b;
        }

        async void OnPrimary(object sender, EventArgs e)
        {
            if (done)
            {
                try { Installer.OpenApp(); } catch (Exception ex) { ShowError("Could not open ShieldHero PC: " + ex.Message); return; }
                Close();
                return;
            }
            if (busy) return;
            busy = true;
            primary.Enabled = false;
            secondary.Enabled = false;
            desktop.Enabled = false;
            ResetStatusStyle();
            status.Text = "Starting...";
            bar.Value = 0;
            bar.Visible = true;

            bool wantDesktop = desktop.Checked;
            string err;
            try
            {
                err = await Task.Run(() => Installer.Run(wantDesktop, Report));
            }
            catch (Exception ex) { err = "Setup failed: " + ex.Message; }
            busy = false;

            if (err == null)
            {
                done = true;
                bar.Value = 100;
                title.Text = "ShieldHero PC is installed";
                title.Font = new Font("Segoe UI", 17F, FontStyle.Bold);
                status.ForeColor = Ink;
                status.Text = "ShieldHero PC is installed and protecting this PC. It starts with Windows.";
                primary.Text = "Open ShieldHero PC";
                primary.Bounds = new Rectangle(ScaleX(228), primary.Top, ScaleX(198), primary.Height);
                primary.Enabled = true;
                secondary.Text = "Close";
                secondary.Enabled = true;
                primary.Focus();
            }
            else
            {
                bar.Visible = false;
                ShowError(err);
                primary.Visible = false;
                secondary.Text = "Close";
                secondary.Enabled = true;
                secondary.Focus();
            }
        }

        int ScaleX(int logical)
        {
            return (int)Math.Round(logical * CurrentAutoScaleDimensions.Width / 96F);
        }

        void Report(int percent, string text)
        {
            if (IsDisposed) return;
            try
            {
                BeginInvoke((MethodInvoker)delegate
                {
                    bar.Value = percent;
                    status.Text = text;
                });
            }
            catch (InvalidOperationException) { }
        }

        void ResetStatusStyle()
        {
            status.BackColor = Color.Transparent;
            status.BorderStyle = BorderStyle.None;
            status.Padding = new Padding(0);
            status.ForeColor = Ink;
        }

        void ShowError(string message)
        {
            status.BackColor = Red;
            status.ForeColor = Ink;
            status.BorderStyle = BorderStyle.FixedSingle;
            status.Padding = new Padding(6);
            status.Height = Math.Max(status.Height, bar.Bottom - status.Top);
            status.Text = message;
        }

        protected override void OnFormClosing(FormClosingEventArgs e)
        {
            if (busy) { e.Cancel = true; return; }
            base.OnFormClosing(e);
        }
    }

    /// <summary>Flat progress bar: white track, yellow fill, black border.</summary>
    public class BrutalProgress : Control
    {
        int value;

        public BrutalProgress()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint | ControlStyles.ResizeRedraw, true);
        }

        public int Value
        {
            get { return value; }
            set { this.value = Math.Max(0, Math.Min(100, value)); Invalidate(); }
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            Graphics g = e.Graphics;
            Rectangle r = ClientRectangle;
            g.Clear(Color.White);
            int w = (int)((r.Width - 4) * (value / 100.0));
            using (SolidBrush b = new SolidBrush(ColorTranslator.FromHtml("#FFD93D")))
                g.FillRectangle(b, 2, 2, w, r.Height - 4);
            using (Pen p = new Pen(ColorTranslator.FromHtml("#121212"), 2))
                g.DrawRectangle(p, 1, 1, r.Width - 2, r.Height - 2);
        }
    }
}

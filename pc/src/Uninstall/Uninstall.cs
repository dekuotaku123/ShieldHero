using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.ServiceProcess;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

// "Uninstall ShieldHero PC.exe": started by Settings > Apps > ShieldHero PC > Uninstall.
// It removes nothing while protection is on: "ShieldHeroPC.exe --cleanup" exiting with 2 is the gate.
// Switches: --quiet (no window; exit 0 removed, 2 protection is on, 1 error)
// Internal:  --relocated --parent-pid <pid> --result-file <path>  (the copy that runs from %TEMP%)
// Testing:   --test-install-dir <dir> --test-data-dir <dir>  (only runs <dir>\ShieldHeroPC.exe --cleanup and deletes the two dirs)
namespace ShieldHeroPC
{
    public enum RemoveStatus { Removed, Locked, CleanupFailed, Failed }

    public sealed class RemoveResult
    {
        public RemoveStatus Status = RemoveStatus.Removed;
        /// <summary>Details for the user when Status is not Removed.</summary>
        public string Message;
        /// <summary>CleanupFailed only: the service is not running, so the user may choose "Remove anyway".</summary>
        public bool CanRemoveAnyway;
        /// <summary>Folders that could not be fully deleted; what is left goes away at the next restart.</summary>
        public List<string> LeftUntilRestart = new List<string>();

        /// <summary>0 removed, 2 protection is on (nothing removed), 1 anything else.</summary>
        public int ExitCode
        {
            get
            {
                if (Status == RemoveStatus.Removed) return 0;
                if (Status == RemoveStatus.Locked) return 2;
                return 1;
            }
        }
    }

    /// <summary>The uninstall steps, without any UI.</summary>
    public static class Remover
    {
        public static string InstallDir = AppInfo.InstallDir;
        public static string DataDir = AppInfo.DataDir;
        /// <summary>Set by --test-install-dir / --test-data-dir: skip service, task, registry, shortcuts and DNS flush.</summary>
        public static bool TestMode;
        /// <summary>The original uninstaller process (running from InstallDir); waited for before InstallDir is deleted.</summary>
        public static int ParentPid;
        /// <summary>Called right before InstallDir is deleted, with the exit code the run has earned so far.</summary>
        public static Action<int> BeforeInstallDirDelete;

        const int ExitProtectionOn = 2;
        const int MOVEFILE_DELAY_UNTIL_REBOOT = 0x4;

        [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
        static extern bool MoveFileEx(string existing, string newName, int flags);

        /// <summary>Deletes the file or (empty) folder at the next restart. Needs admin; false otherwise.</summary>
        public static bool DeleteAtReboot(string path)
        {
            try { return MoveFileEx(path, null, MOVEFILE_DELAY_UNTIL_REBOOT); } catch { return false; }
        }

        /// <summary>
        /// Runs the uninstall. Nothing is removed unless "ShieldHeroPC.exe --cleanup" succeeds; exit code 2 from it
        /// (protection is on) always stops here. removeAnyway only matters when cleanup failed for another reason and
        /// the service is not running (a broken install).
        /// </summary>
        public static RemoveResult Run(Action<int, string> progress, bool removeAnyway)
        {
            if (progress == null) progress = delegate { };
            var r = new RemoveResult();
            var errors = new List<string>();

            // a. The gate: put DNS, policies, hosts and firewall back. Refused (exit 2) while protection is on.
            progress(5, "Putting your DNS, browser settings, hosts file and firewall back...");
            string svcExe = string.IsNullOrEmpty(InstallDir) ? null : Path.Combine(InstallDir, AppInfo.ServiceExe);
            string cleanupError = null;
            if (svcExe != null && File.Exists(svcExe))
            {
                string output;
                int code = RunTool(svcExe, "--cleanup", 60000, out output);
                if (code == ExitProtectionOn)
                {
                    r.Status = RemoveStatus.Locked;
                    r.Message = output;
                    return r;
                }
                if (code != 0)
                    cleanupError = "ShieldHero PC could not put your settings back (" +
                        (code == -1 ? "it did not finish in time" : "error " + code) + ")." + Tail(output);
            }
            else if (!TestMode)
            {
                cleanupError = "The ShieldHero PC program file is missing, so your DNS and browser settings can't be put back automatically.";
            }
            if (cleanupError != null)
            {
                if (!TestMode && IsServiceRunning())
                {
                    r.Status = RemoveStatus.Failed;
                    r.Message = cleanupError + " The ShieldHero PC service is still running, so nothing was removed.";
                    return r;
                }
                if (!removeAnyway)
                {
                    r.Status = RemoveStatus.CleanupFailed;
                    r.CanRemoveAnyway = true;
                    r.Message = cleanupError;
                    return r;
                }
            }

            if (!TestMode)
            {
                // b. Close dashboard windows.
                progress(20, "Closing ShieldHero PC...");
                KillByName(Path.GetFileNameWithoutExtension(AppInfo.LauncherExe));

                // c. The watchdog task would start the service again.
                progress(30, "Removing the watchdog task...");
                string ignored;
                RunTool("schtasks.exe", "/Delete /TN \"" + AppInfo.TaskName + "\" /F", 30000, out ignored);

                // d. Stop and delete the service.
                progress(40, "Stopping the ShieldHero PC service...");
                StopService();
                KillByName(Path.GetFileNameWithoutExtension(AppInfo.ServiceExe));
                string scOut;
                int sc = RunTool("sc.exe", "delete " + AppInfo.ServiceName, 30000, out scOut);
                // 1060: not installed. 1072: already marked for deletion.
                if (sc != 0 && sc != 1060 && sc != 1072)
                    errors.Add("The ShieldHero PC service could not be deleted (error " + sc + ")." + Tail(scOut));

                // e. Shortcuts.
                progress(55, "Removing shortcuts...");
                foreach (var link in new[] { AppInfo.StartMenuLink, AppInfo.DesktopLink })
                {
                    try { if (File.Exists(link)) File.Delete(link); }
                    catch (Exception ex) { errors.Add("Could not delete " + link + ": " + ex.Message); }
                }

                // f. The entry in Settings > Apps.
                progress(60, "Removing the entry in Settings > Apps...");
                try
                {
                    using (var hklm = RegistryKey.OpenBaseKey(RegistryHive.LocalMachine, RegistryView.Registry64))
                        hklm.DeleteSubKeyTree(AppInfo.UninstallKey, false);
                }
                catch (Exception ex) { errors.Add("Could not remove the Settings > Apps entry: " + ex.Message); }
            }

            // g. Folders. The install folder goes last: the original uninstaller may still be running from it.
            progress(70, "Deleting ShieldHero PC's data...");
            DeleteDir(DataDir, r.LeftUntilRestart);
            if (!TestMode)
            {
                try { if (Directory.Exists(AppInfo.UserCacheDir)) Directory.Delete(AppInfo.UserCacheDir, true); }
                catch { }

                // h.
                progress(80, "Clearing the DNS cache...");
                string ignored;
                RunTool("ipconfig.exe", "/flushdns", 30000, out ignored);
            }

            if (errors.Count > 0)
            {
                r.Status = RemoveStatus.Failed;
                r.Message = string.Join(" ", errors.ToArray());
            }
            if (BeforeInstallDirDelete != null)
            {
                try { BeforeInstallDirDelete(r.ExitCode); } catch { }
            }

            progress(90, "Deleting ShieldHero PC's files...");
            WaitForParent();
            DeleteDir(InstallDir, r.LeftUntilRestart);

            progress(100, "Done.");
            return r;
        }

        static string Tail(string output)
        {
            if (string.IsNullOrEmpty(output)) return "";
            output = output.Trim();
            if (output.Length > 300) output = "..." + output.Substring(output.Length - 300);
            return output.Length == 0 ? "" : " " + output;
        }

        /// <summary>Runs a program hidden and returns its exit code, or -1 if it could not start or timed out.</summary>
        public static int RunTool(string exe, string args, int timeoutMs, out string output)
        {
            output = "";
            try
            {
                var psi = new ProcessStartInfo(exe, args);
                psi.UseShellExecute = false;
                psi.CreateNoWindow = true;
                psi.RedirectStandardOutput = true;
                psi.RedirectStandardError = true;
                psi.WorkingDirectory = Path.GetTempPath();
                using (var p = Process.Start(psi))
                {
                    var outTask = p.StandardOutput.ReadToEndAsync();
                    var errTask = p.StandardError.ReadToEndAsync();
                    if (!p.WaitForExit(timeoutMs))
                    {
                        try { p.Kill(); } catch { }
                        return -1;
                    }
                    p.WaitForExit();
                    try { output = (outTask.Result + "\n" + errTask.Result).Trim(); } catch { }
                    return p.ExitCode;
                }
            }
            catch (Exception ex)
            {
                output = ex.Message;
                return -1;
            }
        }

        static bool IsServiceRunning()
        {
            try
            {
                using (var sc = new ServiceController(AppInfo.ServiceName))
                    return sc.Status != ServiceControllerStatus.Stopped;
            }
            catch { return false; } // not installed
        }

        static void StopService()
        {
            try
            {
                using (var sc = new ServiceController(AppInfo.ServiceName))
                {
                    if (sc.Status != ServiceControllerStatus.Stopped && sc.Status != ServiceControllerStatus.StopPending) sc.Stop();
                    sc.WaitForStatus(ServiceControllerStatus.Stopped, TimeSpan.FromSeconds(15));
                }
            }
            catch { }
        }

        static void KillByName(string name)
        {
            foreach (var p in Process.GetProcessesByName(name))
            {
                try { p.Kill(); p.WaitForExit(5000); } catch { }
                finally { p.Dispose(); }
            }
        }

        static void WaitForParent()
        {
            if (ParentPid <= 0) return;
            try
            {
                using (var p = Process.GetProcessById(ParentPid)) p.WaitForExit(30000);
            }
            catch { } // already gone
        }

        /// <summary>Deletes a folder, retrying while files are released. What can't go now is deleted at the next restart.</summary>
        static void DeleteDir(string dir, List<string> leftovers)
        {
            if (string.IsNullOrEmpty(dir)) return;
            dir = dir.TrimEnd('\\');
            if (!Directory.Exists(dir)) return;

            // Protection locks the folders to read+run for Administrators; give them full control back.
            string ignored;
            RunTool("icacls.exe", "\"" + dir + "\" /grant:r *S-1-5-32-544:(OI)(CI)F /C /Q", 60000, out ignored);
            RunTool("icacls.exe", "\"" + dir + "\\*\" /reset /T /C /Q", 120000, out ignored);
            ClearAttributes(dir);

            for (int attempt = 0; attempt < 5; attempt++)
            {
                try { Directory.Delete(dir, true); }
                catch { }
                if (!Directory.Exists(dir)) return;
                Thread.Sleep(1000);
                ClearAttributes(dir);
            }

            // Still there: delete what we can, schedule the rest (files first, then folders deepest first).
            try
            {
                foreach (var f in Directory.GetFiles(dir, "*", SearchOption.AllDirectories))
                {
                    try { File.Delete(f); } catch { DeleteAtReboot(f); }
                }
                var dirs = new List<string>(Directory.GetDirectories(dir, "*", SearchOption.AllDirectories));
                dirs.Sort(delegate(string a, string b) { return b.Length.CompareTo(a.Length); });
                dirs.Add(dir);
                foreach (var d in dirs)
                {
                    try { Directory.Delete(d, false); } catch { DeleteAtReboot(d); }
                }
            }
            catch { DeleteAtReboot(dir); }
            if (Directory.Exists(dir)) leftovers.Add(dir);
        }

        static void ClearAttributes(string dir)
        {
            try
            {
                foreach (var f in Directory.GetFiles(dir, "*", SearchOption.AllDirectories))
                {
                    try { File.SetAttributes(f, FileAttributes.Normal); } catch { }
                }
                foreach (var d in Directory.GetDirectories(dir, "*", SearchOption.AllDirectories))
                {
                    try { File.SetAttributes(d, FileAttributes.Directory); } catch { }
                }
                File.SetAttributes(dir, FileAttributes.Directory);
            }
            catch { }
        }
    }

    public static class UninstallProgram
    {
        [STAThread]
        static int Main(string[] args)
        {
            bool quiet = false, relocated = false;
            string testInstall = null, testData = null, resultFile = null;
            int parentPid = 0;
            var passOn = new List<string>();
            for (int i = 0; i < args.Length; i++)
            {
                string a = args[i];
                string next = i + 1 < args.Length ? args[i + 1] : null;
                switch (a.ToLowerInvariant())
                {
                    case "--quiet": case "/quiet": case "/s": quiet = true; passOn.Add(a); break;
                    case "--relocated": relocated = true; break;
                    case "--parent-pid": if (next != null) { int.TryParse(next, out parentPid); i++; } break;
                    case "--result-file": if (next != null) { resultFile = next; i++; } break;
                    case "--test-install-dir": if (next != null) { testInstall = next; passOn.Add(a); passOn.Add(next); i++; } break;
                    case "--test-data-dir": if (next != null) { testData = next; passOn.Add(a); passOn.Add(next); i++; } break;
                    default: passOn.Add(a); break;
                }
            }
            if (testInstall != null || testData != null)
            {
                Remover.TestMode = true;
                Remover.InstallDir = testInstall != null ? Path.GetFullPath(testInstall) : null;
                Remover.DataDir = testData != null ? Path.GetFullPath(testData) : null;
            }
            try { Environment.CurrentDirectory = Path.GetTempPath(); } catch { }

            string self = Application.ExecutablePath;

            // An exe can't delete the folder it runs from: run a copy from %TEMP% instead.
            if (!relocated && IsInside(self, Remover.InstallDir))
            {
                int code;
                if (TryRelocate(self, passOn, quiet, out code)) return code;
                // Copying failed: carry on from here; what's left of the folder goes at the next restart.
            }

            if (relocated)
            {
                Remover.ParentPid = parentPid;
                if (resultFile != null)
                    Remover.BeforeInstallDirDelete = delegate(int code) { WriteResult(resultFile, code); };
            }

            int exit;
            if (quiet)
            {
                exit = Remover.Run(null, false).ExitCode;
            }
            else
            {
                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);
                var form = new UninstallForm();
                Application.Run(form);
                exit = form.ExitCode;
            }

            if (resultFile != null) WriteResult(resultFile, exit); // no-op if already written before deleting InstallDir
            if (relocated) Remover.DeleteAtReboot(self);
            return exit;
        }

        static bool IsInside(string path, string dir)
        {
            if (string.IsNullOrEmpty(dir)) return false;
            try
            {
                string d = Path.GetFullPath(dir).TrimEnd('\\') + "\\";
                return Path.GetFullPath(path).StartsWith(d, StringComparison.OrdinalIgnoreCase);
            }
            catch { return false; }
        }

        static bool TryRelocate(string self, List<string> passOn, bool quiet, out int code)
        {
            code = 1;
            string copy = null;
            try
            {
                copy = Path.Combine(Path.GetTempPath(), "ShieldHeroPC-Uninstall-" + Guid.NewGuid().ToString("N").Substring(0, 12) + ".exe");
                File.Copy(self, copy, true);
                string resultFile = quiet ? copy + ".result" : null;

                var childArgs = new List<string>(passOn);
                childArgs.Add("--relocated");
                childArgs.Add("--parent-pid");
                childArgs.Add(Process.GetCurrentProcess().Id.ToString());
                if (resultFile != null) { childArgs.Add("--result-file"); childArgs.Add(resultFile); }

                var psi = new ProcessStartInfo(copy, JoinArgs(childArgs));
                psi.UseShellExecute = false;
                psi.WorkingDirectory = Path.GetTempPath();
                using (var child = Process.Start(psi))
                {
                    if (!quiet) { code = 0; return true; }

                    // Wait for the result, not for the child to exit: the child deletes this exe's folder after we're gone.
                    while (true)
                    {
                        int fromFile;
                        if (ReadResult(resultFile, out fromFile)) { code = fromFile; break; }
                        if (child.WaitForExit(200))
                        {
                            code = ReadResult(resultFile, out fromFile) ? fromFile : child.ExitCode;
                            break;
                        }
                    }
                    try { File.Delete(resultFile); } catch { }
                    return true;
                }
            }
            catch
            {
                if (copy != null) { try { File.Delete(copy); } catch { } }
                return false;
            }
        }

        static bool resultWritten;

        /// <summary>Hands the exit code to the waiting original process. Only the first call counts.</summary>
        static void WriteResult(string path, int code)
        {
            if (resultWritten) return;
            resultWritten = true;
            try
            {
                string tmp = path + ".tmp";
                File.WriteAllText(tmp, code.ToString());
                File.Move(tmp, path);
            }
            catch { }
        }

        static bool ReadResult(string path, out int code)
        {
            code = 0;
            try { return File.Exists(path) && int.TryParse(File.ReadAllText(path).Trim(), out code); }
            catch { return false; }
        }

        /// <summary>Builds a command line that CommandLineToArgvW splits back into the same arguments.</summary>
        static string JoinArgs(List<string> args)
        {
            var sb = new StringBuilder();
            foreach (var a in args)
            {
                if (sb.Length > 0) sb.Append(' ');
                if (a.Length > 0 && a.IndexOfAny(new[] { ' ', '\t', '"' }) < 0) { sb.Append(a); continue; }
                sb.Append('"');
                int slashes = 0;
                foreach (char c in a)
                {
                    if (c == '\\') { slashes++; continue; }
                    if (c == '"') sb.Append('\\', slashes * 2 + 1);
                    else sb.Append('\\', slashes);
                    slashes = 0;
                    sb.Append(c);
                }
                sb.Append('\\', slashes * 2);
                sb.Append('"');
            }
            return sb.ToString();
        }
    }

    public class UninstallForm : Form
    {
        static readonly Color Cream = Color.FromArgb(0xFD, 0xF3, 0xE3);
        static readonly Color Ink = Color.FromArgb(0x12, 0x12, 0x12);
        static readonly Color Muted = Color.FromArgb(0x4A, 0x4A, 0x55);
        static readonly Color Red = Color.FromArgb(0xFF, 0x6B, 0x6B);
        static readonly Color Yellow = Color.FromArgb(0xFF, 0xD9, 0x3D);

        readonly Label title, body, status;
        readonly ProgressBar bar;
        readonly Button primary, secondary;
        Action primaryAction, secondaryAction;
        bool busy;

        /// <summary>0 removed, 2 protection is on, 1 otherwise (including cancel).</summary>
        public int ExitCode = 1;

        public UninstallForm()
        {
            SuspendLayout();
            AutoScaleDimensions = new SizeF(96F, 96F);
            AutoScaleMode = AutoScaleMode.Dpi;
            Text = "Uninstall " + AppInfo.Name;
            BackColor = Cream;
            ForeColor = Ink;
            Font = new Font("Segoe UI", 10f);
            FormBorderStyle = FormBorderStyle.FixedDialog;
            MaximizeBox = false;
            MinimizeBox = false;
            StartPosition = FormStartPosition.CenterScreen;
            ClientSize = new Size(540, 360);
            try { Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }

            var logo = new PictureBox();
            logo.Location = new Point(28, 28);
            logo.Size = new Size(72, 72);
            logo.SizeMode = PictureBoxSizeMode.Zoom;
            logo.BackColor = Color.Transparent;
            try
            {
                var s = Assembly.GetExecutingAssembly().GetManifestResourceStream("logo.png");
                if (s != null) logo.Image = Image.FromStream(s);
            }
            catch { }

            title = new Label();
            title.Location = new Point(116, 28);
            title.Size = new Size(396, 72);
            title.TextAlign = ContentAlignment.MiddleLeft;
            title.Font = new Font("Segoe UI", 20f, FontStyle.Bold);
            title.ForeColor = Ink;

            body = new Label();
            body.Location = new Point(28, 120);
            body.Size = new Size(484, 100);
            body.Font = new Font("Segoe UI", 11f);
            body.ForeColor = Muted;

            status = new Label();
            status.Location = new Point(28, 226);
            status.Size = new Size(484, 22);
            status.ForeColor = Ink;
            status.AutoEllipsis = true;

            bar = new ProgressBar();
            bar.Location = new Point(28, 252);
            bar.Size = new Size(484, 16);
            bar.Minimum = 0;
            bar.Maximum = 100;

            primary = MakeButton();
            secondary = MakeButton();
            primary.Click += delegate { if (primaryAction != null) primaryAction(); };
            secondary.Click += delegate { if (secondaryAction != null) secondaryAction(); };

            Controls.AddRange(new Control[] { logo, title, body, status, bar, primary, secondary });
            ResumeLayout(false);
            PerformLayout();

            FormClosing += delegate(object sender, FormClosingEventArgs e) { if (busy) e.Cancel = true; };
            ShowStart();
        }

        Button MakeButton()
        {
            var b = new Button();
            b.FlatStyle = FlatStyle.Flat;
            b.FlatAppearance.BorderColor = Ink;
            b.FlatAppearance.BorderSize = 2;
            b.Font = new Font("Segoe UI", 10.5f, FontStyle.Bold);
            b.ForeColor = Ink;
            b.Cursor = Cursors.Hand;
            b.UseVisualStyleBackColor = false;
            return b;
        }

        /// <summary>Lays out up to two buttons, right-aligned at the bottom (sizes in 96-DPI units).</summary>
        void SetButtons(string primaryText, Color primaryColor, int primaryWidth, Action onPrimary, string secondaryText, Action onSecondary)
        {
            // Measured from the progress bar, so it is right whether or not DPI scaling has been applied yet.
            float k = bar.Width / 484f;
            int right = bar.Right, top = bar.Top + (int)(44 * k), h = (int)(40 * k), gap = (int)(12 * k);
            secondary.Visible = secondaryText != null;
            if (secondaryText != null)
            {
                secondary.Text = secondaryText;
                secondary.BackColor = Color.White;
                secondary.Bounds = new Rectangle(right - (int)(120 * k), top, (int)(120 * k), h);
                right -= (int)(120 * k) + gap;
            }
            secondaryAction = onSecondary;
            primary.Text = primaryText;
            primary.BackColor = primaryColor;
            primary.Bounds = new Rectangle(right - (int)(primaryWidth * k), top, (int)(primaryWidth * k), h);
            primaryAction = onPrimary;
            primary.Enabled = secondary.Enabled = true;
            AcceptButton = null;
            CancelButton = null;
        }

        void ShowScreen(string titleText, string bodyText)
        {
            title.Text = titleText;
            body.Text = bodyText;
            status.Visible = bar.Visible = false;
        }

        void ShowStart()
        {
            ShowScreen("Uninstall " + AppInfo.Name,
                "This removes ShieldHero PC and puts your DNS, browser settings, hosts file and firewall back the way they were.");
            SetButtons("Uninstall", Red, 150, delegate { Start(false); }, "Cancel", Close);
            CancelButton = secondary;
        }

        void Start(bool removeAnyway)
        {
            busy = true;
            primary.Enabled = secondary.Enabled = false;
            status.Text = "Starting...";
            bar.Value = 0;
            status.Visible = bar.Visible = true;
            Action<int, string> progress = delegate(int pct, string text)
            {
                BeginInvoke((MethodInvoker)delegate
                {
                    bar.Value = Math.Max(0, Math.Min(100, pct));
                    status.Text = text;
                });
            };
            var t = new Thread(delegate()
            {
                RemoveResult r;
                try { r = Remover.Run(progress, removeAnyway); }
                catch (Exception ex) { r = new RemoveResult(); r.Status = RemoveStatus.Failed; r.Message = ex.Message; }
                BeginInvoke((MethodInvoker)delegate { Finish(r); });
            });
            t.IsBackground = true;
            t.Start();
        }

        void Finish(RemoveResult r)
        {
            busy = false;
            ExitCode = r.ExitCode;
            switch (r.Status)
            {
                case RemoveStatus.Locked:
                    ShowScreen("Protection is on",
                        "ShieldHero PC can only be removed after protection is turned off. Open ShieldHero PC, press Turn off and type the text shown, then uninstall again.");
                    SetButtons("Open ShieldHero PC", Yellow, 200, OpenApp, "Close", Close);
                    CancelButton = secondary;
                    break;
                case RemoveStatus.CleanupFailed:
                    ShowScreen("Settings couldn't be put back",
                        r.Message + "\nRemove anyway? You may need to fix your DNS or browser settings by hand.");
                    SetButtons("Remove anyway", Red, 160, delegate { Start(true); }, "Cancel", Close);
                    CancelButton = secondary;
                    break;
                case RemoveStatus.Failed:
                    ShowScreen("Uninstall didn't finish", r.Message);
                    SetButtons("Close", Color.White, 120, Close, null, null);
                    CancelButton = primary;
                    break;
                default:
                    string text = "Your DNS, browser settings, hosts file and firewall are back the way they were.";
                    if (r.LeftUntilRestart.Count > 0)
                        text += "\nSome files in " + string.Join(" and ", r.LeftUntilRestart.ToArray()) +
                            " are still in use. They will be gone after you restart the PC.";
                    ShowScreen("ShieldHero PC has been removed", text);
                    SetButtons("Close", Color.White, 120, Close, null, null);
                    CancelButton = primary;
                    break;
            }
        }

        void OpenApp()
        {
            string launcher = Path.Combine(Remover.InstallDir ?? AppInfo.InstallDir, AppInfo.LauncherExe);
            try
            {
                if (!File.Exists(launcher)) throw new FileNotFoundException(launcher);
                // Through Explorer so the dashboard runs as the normal (not elevated) user.
                Process.Start("explorer.exe", "\"" + launcher + "\"");
            }
            catch (Exception ex)
            {
                MessageBox.Show(this, "Couldn't open ShieldHero PC: " + ex.Message, Text, MessageBoxButtons.OK, MessageBoxIcon.Warning);
            }
        }
    }
}

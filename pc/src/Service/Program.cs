using System;
using System.Collections.Generic;
using System.IO;
using System.ServiceProcess;

namespace ShieldHeroPC
{
    public class ShieldService : ServiceBase
    {
        Shield shield;
        ControlServer server;

        public ShieldService()
        {
            ServiceName = Lockdown.ServiceName;
            CanStop = true;          // the service ACL decides who may actually stop it
            CanShutdown = true;
        }

        protected override void OnStart(string[] args)
        {
            shield = new Shield();
            shield.Start();
            try { server = new ControlServer(shield); server.Start(); }
            catch (Exception e) { Log.Write("Control page unavailable: " + e.Message); }
        }

        protected override void OnStop()
        {
            Log.Write("ShieldHero PC service stopping");
            if (server != null) server.Dispose();
            if (shield != null) shield.Dispose();
        }
    }

    public static class Program
    {
        public static int Main(string[] args)
        {
            if (args.Length == 0 && !Environment.UserInteractive)
            {
                ServiceBase.Run(new ShieldService());
                return 0;
            }
            var mode = args.Length > 0 ? args[0] : "--help";
            Log.ToConsole = true;
            switch (mode)
            {
                case "--dry-run":
                {
                    // Shows what the service would change on this PC, without changing anything.
                    var shield = new Shield();
                    var report = new List<string>();
                    shield.Tick(true, report);
                    foreach (var line in report) Console.WriteLine(line);
                    return 0;
                }
                case "--cleanup":
                {
                    // Used by the uninstaller: removes every change, but only after protection was turned off.
                    if (Store.Load().Enabled) { Console.WriteLine("Protection is still on. Turn it off in the ShieldHero PC app first (needs the typed challenge)."); return 2; }
                    var report = new List<string>();
                    new DnsGuard().Enforce(false, false, report);
                    new PolicyGuard().Enforce(false, new List<string>(), null, null, false, report);
                    new HostsGuard(new List<string>()).Enforce(false, Store.Load(), false, report);
                    new FirewallGuard().Enforce(false, false, report);
                    foreach (var line in report) Console.WriteLine(line);
                    return 0;
                }
                case "--demo":
                {
                    // Control page on a scratch data folder; guards only simulate. For testing the UI and API.
                    var shield = new Shield { Simulate = true };
                    shield.Start();
                    var server = new ControlServer(shield);
                    server.Start();
                    Console.WriteLine("DEMO http://127.0.0.1:" + ControlServer.Port + "/?t=" + ControlServer.EnsureToken());
                    System.Threading.Thread.Sleep(args.Length > 1 ? int.Parse(args[1]) * 1000 : System.Threading.Timeout.Infinite);
                    server.Dispose();
                    shield.Dispose();
                    return 0;
                }
                case "--test-extension":
                {
                    // Try the extension in your own browser without installing anything: guards only simulate,
                    // the extension is loaded unpacked, and the check-in rule only reports what it WOULD close.
                    if (Environment.GetEnvironmentVariable("SHIELDHERO_DATA") == null) { Console.WriteLine("Set SHIELDHERO_DATA to a scratch folder first."); return 3; }
                    var testSettings = Store.Load();
                    testSettings.RequireExtension = new List<string> { "Chrome", "Brave", "Edge" };
                    Store.Save(testSettings);
                    var shield = new Shield { Simulate = true };
                    if (!shield.Ext.Prepare()) { Console.WriteLine("Could not pack the extension: " + shield.Ext.Error); return 1; }
                    var unpacked = Path.Combine(Paths.DataDir, "unpacked-extension");   // test mode: not in the install folder
                    shield.Ext.WriteUnpacked(unpacked);
                    shield.Start();
                    bool enforce = Array.IndexOf(args, "--enforce") > 0;
                    if (enforce) { shield.Browsers.EnforceCheckIn = true; shield.Browsers.Start(); }   // closes unauthorized browsers too
                    var server = new ControlServer(shield);
                    server.Start();
                    Console.WriteLine(enforce ? "ENFORCING: unauthorized browsers and browsers without the extension ARE closed." : "Report only: nothing is closed.");
                    Console.WriteLine("Extension id: " + shield.Ext.Id);
                    Console.WriteLine("Load unpacked from: " + unpacked);
                    Console.WriteLine("Control page: http://127.0.0.1:" + ControlServer.Port + "/?t=" + ControlServer.EnsureToken());
                    Console.WriteLine("Check-in report every 10 s. Ctrl+C to stop.");
                    string last = null;
                    while (true)
                    {
                        System.Threading.Thread.Sleep(10000);
                        var report = new List<string>();
                        shield.Browsers.CheckExtension(true, report);
                        var text = string.Join("; ", report);
                        if (text != last) { Log.Write("Check-in: " + (text.Length > 0 ? text : "no browsers open")); last = text; }
                    }
                }
                case "--sleep":
                    // Helper for the integration test's fake browser programs.
                    System.Threading.Thread.Sleep(int.Parse(args[1]) * 1000);
                    return 0;
                case "--fake-browser":
                {
                    // Integration test helper: a "browser main process" whose child ("--type=utility") holds a
                    // TCP connection to the test's listener, like a browser's network process does.
                    var child = System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(
                        System.Diagnostics.Process.GetCurrentProcess().MainModule.FileName, "--fake-child " + args[1] + " --type=utility")
                        { UseShellExecute = false, CreateNoWindow = true });
                    System.Threading.Thread.Sleep(60000);
                    try { child.Kill(); } catch { }
                    return 0;
                }
                case "--fake-child":
                {
                    using (var c = new System.Net.Sockets.TcpClient("127.0.0.1", int.Parse(args[1]))) System.Threading.Thread.Sleep(60000);
                    return 0;
                }
                case "--lock-test":
                    // Only the folder-locking check (safe while the real service runs).
                    return IntegrationTest.RunLockTest();
                case "--integration":
                    return IntegrationTest.Run();
                case "--self-test":
                    return SelfTest.Run();
                case "--console":
                {
                    var shield = new Shield();
                    shield.Start();
                    var server = new ControlServer(shield);
                    server.Start();
                    Console.WriteLine("Running. Control page: http://127.0.0.1:" + ControlServer.Port + "/?t=" + ControlServer.EnsureToken());
                    Console.WriteLine("Press Enter to stop.");
                    Console.ReadLine();
                    server.Dispose();
                    shield.Dispose();
                    return 0;
                }
                default:
                    Console.WriteLine("ShieldHero PC service.\n  --dry-run    show what would be changed\n  --self-test  run built-in tests\n  --console    run in this window (administrator)");
                    return 0;
            }
        }
    }
}

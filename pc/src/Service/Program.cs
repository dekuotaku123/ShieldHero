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
                    new PolicyGuard().Enforce(false, new List<string>(), false, report);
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
                case "--sleep":
                    // Helper for the integration test's fake browser programs.
                    System.Threading.Thread.Sleep(int.Parse(args[1]) * 1000);
                    return 0;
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

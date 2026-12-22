using System;
using System.IO;
using System.Reflection;

// Shared by the service, the dashboard app, the installer and the uninstaller.
[assembly: AssemblyVersion("1.2.0.0")]
[assembly: AssemblyFileVersion("1.2.0.0")]
[assembly: AssemblyCompany("ShieldHero")]
[assembly: AssemblyCopyright("ShieldHero")]

namespace ShieldHeroPC
{
    /// <summary>Names and places that the installer, the uninstaller and the app must agree on.</summary>
    public static class AppInfo
    {
        public const string Version = "1.2.0";
        public const string Name = "ShieldHero PC";
        public const string Publisher = "ShieldHero";
        public const string ServiceName = "ShieldHeroPC";
        public const string ServiceDisplayName = "ShieldHero PC";
        public const string ServiceDescription = "Keeps family DNS filtering, SafeSearch and browser rules on for every browser and app.";
        public const string TaskName = "ShieldHero PC Watchdog";
        public const string ServiceExe = "ShieldHeroPC.exe";
        public const string LauncherExe = "ShieldHeroPC-Launcher.exe";
        public const string UninstallExe = "Uninstall ShieldHero PC.exe";
        /// <summary>Under HKLM, 64-bit view: the entry in Settings > Apps > Installed apps.</summary>
        public const string UninstallKey = @"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\ShieldHeroPC";

        public static string InstallDir { get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "ShieldHero PC"); } }
        public static string DataDir { get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "ShieldHeroPC"); } }
        public static string StartMenuLink { get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonPrograms), "ShieldHero PC.lnk"); } }
        public static string DesktopLink { get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonDesktopDirectory), "ShieldHero PC.lnk"); } }
        /// <summary>The dashboard window's WebView2 cache, per user.</summary>
        public static string UserCacheDir { get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "ShieldHeroPC"); } }
    }
}

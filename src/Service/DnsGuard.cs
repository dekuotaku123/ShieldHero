using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace ShieldHeroPC
{
    /// <summary>
    /// Keeps every active network adapter on Cloudflare's family resolver (malware + adult content blocked).
    /// If someone changes the DNS, the next check (or the network-change event) puts it back.
    /// </summary>
    public class DnsGuard
    {
        public static readonly string[] V4 = { "1.1.1.3", "1.0.0.3" };
        public static readonly string[] V6 = { "2606:4700:4700::1113", "2606:4700:4700::1003" };

        public void Enforce(bool on, bool dryRun, List<string> report)
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback || ni.NetworkInterfaceType == NetworkInterfaceType.Tunnel) continue;
                if (IsVirtualSwitch(ni.Description)) continue;
                IPInterfaceProperties props;
                try { props = ni.GetIPProperties(); } catch { continue; }
                var v4 = props.DnsAddresses.Where(a => a.AddressFamily == AddressFamily.InterNetwork).Select(a => a.ToString()).ToList();
                var v6 = props.DnsAddresses.Where(a => a.AddressFamily == AddressFamily.InterNetworkV6 && !a.IsIPv6SiteLocal && !a.IsIPv6LinkLocal).Select(a => a.ToString()).ToList();
                int idx4 = -1, idx6 = -1;
                try { var p = props.GetIPv4Properties(); if (p != null) idx4 = p.Index; } catch { }
                try { var p = props.GetIPv6Properties(); if (p != null) idx6 = p.Index; } catch { }

                bool ok4 = Same(v4, V4), ok6 = Same(v6, V6);
                if (report != null) report.Add("DNS  " + ni.Name + ": " + (v4.Count == 0 ? "-" : string.Join(", ", v4)) + (ok4 ? "  [locked]" : ""));

                if (on)
                {
                    if (idx4 >= 0 && !ok4) Set("ipv4", idx4, V4, ni.Name, dryRun, report);
                    if (idx6 >= 0 && !ok6) Set("ipv6", idx6, V6, ni.Name, dryRun, report);
                }
                else
                {
                    // Hand the adapter back to automatic (DHCP) DNS if it is still on our servers.
                    if (idx4 >= 0 && v4.Intersect(V4).Any()) Dhcp("ipv4", idx4, ni.Name, dryRun, report);
                    if (idx6 >= 0 && v6.Intersect(V6).Any()) Dhcp("ipv6", idx6, ni.Name, dryRun, report);
                }
            }
        }

        /// <summary>Host-side adapters of local virtual machines (WSL, Hyper-V, VirtualBox, VMware) carry no browsing traffic.</summary>
        public static bool IsVirtualSwitch(string description)
        {
            var d = (description ?? "").ToLowerInvariant();
            return d.Contains("hyper-v virtual ethernet") || d.Contains("virtualbox host-only") || d.Contains("vmware virtual ethernet");
        }

        static bool Same(List<string> current, string[] wanted)
        {
            if (current.Count < wanted.Length) return false;
            for (int i = 0; i < wanted.Length; i++)
                if (!string.Equals(current[i], wanted[i], StringComparison.OrdinalIgnoreCase)) return false;
            return current.Count == wanted.Length;
        }

        static void Set(string family, int index, string[] servers, string name, bool dryRun, List<string> report)
        {
            var msg = "Locking DNS on \"" + name + "\" (" + family + ") to " + string.Join(", ", servers);
            if (report != null) report.Add((dryRun ? "WOULD " : "") + msg);
            if (dryRun) return;
            Netsh("interface " + family + " set dnsservers name=" + index + " source=static address=" + servers[0] + " register=primary validate=no");
            for (int i = 1; i < servers.Length; i++)
                Netsh("interface " + family + " add dnsservers name=" + index + " address=" + servers[i] + " index=" + (i + 1) + " validate=no");
            Log.Write(msg);
        }

        static void Dhcp(string family, int index, string name, bool dryRun, List<string> report)
        {
            var msg = "Restoring automatic DNS on \"" + name + "\" (" + family + ")";
            if (report != null) report.Add((dryRun ? "WOULD " : "") + msg);
            if (dryRun) return;
            Netsh("interface " + family + " set dnsservers name=" + index + " source=dhcp");
            Log.Write(msg);
        }

        public static string Netsh(string args) { return Run("netsh.exe", args); }

        public static string Run(string exe, string args)
        {
            try
            {
                var psi = new ProcessStartInfo(exe, args)
                {
                    UseShellExecute = false, CreateNoWindow = true,
                    RedirectStandardOutput = true, RedirectStandardError = true,
                };
                using (var p = Process.Start(psi))
                {
                    var o = p.StandardOutput.ReadToEnd() + p.StandardError.ReadToEnd();
                    p.WaitForExit(15000);
                    return o;
                }
            }
            catch (Exception e) { return e.Message; }
        }
    }
}

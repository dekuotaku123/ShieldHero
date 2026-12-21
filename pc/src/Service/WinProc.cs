using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Security.Cryptography.X509Certificates;

namespace ShieldHeroPC
{
    /// <summary>
    /// Low level process helpers used to tie an extension check-in to the browser process that made it:
    /// TCP connection owner, parent map, start time (PID reuse), command line and kill.
    /// </summary>
    public static class WinProc
    {
        const int PROCESS_TERMINATE = 0x0001;
        const int PROCESS_QUERY_LIMITED_INFORMATION = 0x1000;
        const int AF_INET = 2;
        const int TCP_TABLE_OWNER_PID_ALL = 5;
        const int ERROR_INSUFFICIENT_BUFFER = 122;
        const uint TH32CS_SNAPPROCESS = 0x00000002;
        const int ProcessCommandLineInformation = 60;
        const uint STATUS_INFO_LENGTH_MISMATCH = 0xC0000004;
        const uint STATUS_BUFFER_OVERFLOW = 0x80000005;
        const uint STATUS_BUFFER_TOO_SMALL = 0xC0000023;
        const uint LOOPBACK = 0x0100007F; // 127.0.0.1 as stored (network byte order) read as a little-endian DWORD

        [DllImport("iphlpapi.dll", SetLastError = true)]
        static extern int GetExtendedTcpTable(IntPtr table, ref int size, bool order, int af, int tableClass, int reserved);

        [DllImport("kernel32.dll", SetLastError = true)]
        static extern IntPtr OpenProcess(int access, bool inherit, int pid);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool CloseHandle(IntPtr h);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool GetProcessTimes(IntPtr h, out long creation, out long exit, out long kernel, out long user);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool TerminateProcess(IntPtr h, uint exitCode);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern IntPtr CreateToolhelp32Snapshot(uint flags, int pid);
        [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
        static extern bool Process32FirstW(IntPtr snap, ref PROCESSENTRY32W entry);
        [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
        static extern bool Process32NextW(IntPtr snap, ref PROCESSENTRY32W entry);
        [DllImport("ntdll.dll")]
        static extern uint NtQueryInformationProcess(IntPtr h, int infoClass, IntPtr info, int length, out int returnLength);

        // MIB_TCPROW_OWNER_PID: six DWORDs, 24 bytes on x86 and x64 (no pointers, no padding).
        const int TcpRowSize = 24;

        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        struct PROCESSENTRY32W
        {
            public int dwSize;
            public int cntUsage;
            public int th32ProcessID;
            public IntPtr th32DefaultHeapID; // ULONG_PTR: 4 bytes on x86, 8 (aligned) on x64
            public int th32ModuleID;
            public int cntThreads;
            public int th32ParentProcessID;
            public int pcPriClassBase;
            public int dwFlags;
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 260)]
            public string szExeFile;
        }

        static readonly IntPtr InvalidHandle = new IntPtr(-1);

        static int Swap16(int v) { return ((v & 0xFF) << 8) | ((v >> 8) & 0xFF); }

        /// <summary>Owning PID of the IPv4 TCP connection 127.0.0.1:localPort -> 127.0.0.1:remotePort, -1 if not found.</summary>
        public static int TcpOwnerPid(int localPort, int remotePort)
        {
            IntPtr buf = IntPtr.Zero;
            try
            {
                int size = 0;
                int rc = ERROR_INSUFFICIENT_BUFFER;
                for (int attempt = 0; attempt < 5 && rc == ERROR_INSUFFICIENT_BUFFER; attempt++)
                {
                    if (buf != IntPtr.Zero) { Marshal.FreeHGlobal(buf); buf = IntPtr.Zero; }
                    if (size > 0) { size += 16 * TcpRowSize; buf = Marshal.AllocHGlobal(size); }
                    rc = GetExtendedTcpTable(buf, ref size, false, AF_INET, TCP_TABLE_OWNER_PID_ALL, 0);
                }
                if (rc != 0 || buf == IntPtr.Zero) return -1;
                int count = Marshal.ReadInt32(buf);
                for (int i = 0; i < count; i++)
                {
                    long off = 4 + (long)i * TcpRowSize;
                    if (off + TcpRowSize > size) break;
                    IntPtr row = new IntPtr(buf.ToInt64() + off);
                    uint localAddr = (uint)Marshal.ReadInt32(row, 4);
                    int lport = Swap16(Marshal.ReadInt32(row, 8) & 0xFFFF);
                    uint remoteAddr = (uint)Marshal.ReadInt32(row, 12);
                    int rport = Swap16(Marshal.ReadInt32(row, 16) & 0xFFFF);
                    int pid = Marshal.ReadInt32(row, 20);
                    if (lport == localPort && rport == remotePort && localAddr == LOOPBACK && remoteAddr == LOOPBACK && pid > 0)
                        return pid;
                }
                return -1;
            }
            catch { return -1; }
            finally { if (buf != IntPtr.Zero) Marshal.FreeHGlobal(buf); }
        }

        /// <summary>pid -> parent pid for all processes, from one snapshot. Empty on failure.</summary>
        public static Dictionary<int, int> ParentMap()
        {
            var map = new Dictionary<int, int>();
            IntPtr snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
            if (snap == InvalidHandle || snap == IntPtr.Zero) return map;
            try
            {
                var e = new PROCESSENTRY32W();
                e.dwSize = Marshal.SizeOf(typeof(PROCESSENTRY32W));
                if (!Process32FirstW(snap, ref e)) return map;
                do { map[e.th32ProcessID] = e.th32ParentProcessID; }
                while (Process32NextW(snap, ref e));
            }
            catch { }
            finally { CloseHandle(snap); }
            return map;
        }

        /// <summary>Process creation time as FILETIME ticks, 0 if unavailable.</summary>
        public static long StartTime(int pid)
        {
            if (pid <= 0) return 0;
            IntPtr h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid);
            if (h == IntPtr.Zero) return 0;
            try
            {
                long c, x, k, u;
                return GetProcessTimes(h, out c, out x, out k, out u) ? c : 0;
            }
            catch { return 0; }
            finally { CloseHandle(h); }
        }

        /// <summary>Full command line of a process (Windows 8.1+), null on failure.</summary>
        public static string CommandLine(int pid)
        {
            if (pid <= 0) return null;
            IntPtr h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid);
            if (h == IntPtr.Zero) return null;
            IntPtr buf = IntPtr.Zero;
            try
            {
                int len = 1024;
                for (int attempt = 0; attempt < 6; attempt++)
                {
                    buf = Marshal.AllocHGlobal(len);
                    int needed;
                    uint st = NtQueryInformationProcess(h, ProcessCommandLineInformation, buf, len, out needed);
                    if (st == 0)
                    {
                        // UNICODE_STRING { USHORT Length; USHORT MaximumLength; [pad on x64] PWSTR Buffer; }
                        int byteLen = (ushort)Marshal.ReadInt16(buf, 0);
                        IntPtr str = Marshal.ReadIntPtr(buf, IntPtr.Size);
                        if (str == IntPtr.Zero || byteLen == 0) return "";
                        return Marshal.PtrToStringUni(str, byteLen / 2);
                    }
                    Marshal.FreeHGlobal(buf);
                    buf = IntPtr.Zero;
                    if (st != STATUS_INFO_LENGTH_MISMATCH && st != STATUS_BUFFER_OVERFLOW && st != STATUS_BUFFER_TOO_SMALL) return null;
                    len = Math.Max(needed, len * 2);
                    if (len > 1 << 20) return null;
                }
                return null;
            }
            catch { return null; }
            finally
            {
                if (buf != IntPtr.Zero) Marshal.FreeHGlobal(buf);
                CloseHandle(h);
            }
        }

        /// <summary>Terminates a process, true on success.</summary>
        public static bool Kill(int pid)
        {
            if (pid <= 0) return false;
            IntPtr h = OpenProcess(PROCESS_TERMINATE, false, pid);
            if (h == IntPtr.Zero) return false;
            try { return TerminateProcess(h, 1); }
            catch { return false; }
            finally { CloseHandle(h); }
        }

        /// <summary>Fast self test: no network, temp files only under SHIELDHERO_TEST_DIR or %TEMP%, cleaned up.</summary>
        public static void SelfTest(Action<bool, string> check)
        {
            int me = Process.GetCurrentProcess().Id;

            // TCP owner
            var listener = new TcpListener(IPAddress.Loopback, 0);
            listener.Start();
            try
            {
                int lp = ((IPEndPoint)listener.LocalEndpoint).Port;
                using (var client = new TcpClient())
                {
                    client.Connect(IPAddress.Loopback, lp);
                    using (var server = listener.AcceptTcpClient())
                    {
                        int cp = ((IPEndPoint)client.Client.LocalEndPoint).Port;
                        int owner = TcpOwnerPid(cp, lp);
                        check(owner == me, "TcpOwnerPid(client " + cp + " -> " + lp + ") = " + owner + ", expected " + me);
                        int serverSide = TcpOwnerPid(lp, cp);
                        check(serverSide == me, "TcpOwnerPid(server side) = " + serverSide);
                        check(TcpOwnerPid(cp, cp) == -1, "TcpOwnerPid of a nonexistent pair returns -1");
                    }
                }
            }
            finally { listener.Stop(); }

            // Parent map
            var pm = ParentMap();
            int parent;
            bool has = pm.TryGetValue(me, out parent);
            check(has && parent > 0, "ParentMap has current pid with parent > 0 (parent " + parent + ", " + pm.Count + " entries)");
            check(has && pm.ContainsKey(parent), "ParentMap: parent " + parent + " is running");

            // Start time
            long t1 = StartTime(me), t2 = StartTime(me);
            check(t1 != 0 && t1 == t2, "StartTime(current) nonzero and stable: " + t1);
            int dead = 0x7FFFFFF0;
            check(StartTime(dead) == 0, "StartTime(nonexistent) == 0");
            check(CommandLine(dead) == null, "CommandLine(nonexistent) == null");
            check(!Kill(dead), "Kill(nonexistent) == false");

            // Command line
            string exeName = Path.GetFileName(Process.GetCurrentProcess().MainModule.FileName);
            string own = CommandLine(me);
            check(own != null && own.IndexOf(exeName, StringComparison.OrdinalIgnoreCase) >= 0, "CommandLine(current) contains " + exeName + ": " + own);

            var psi = new ProcessStartInfo(Path.Combine(Environment.SystemDirectory, "ping.exe"), "-n 37 -w 1000 127.0.0.1");
            psi.UseShellExecute = false;
            psi.CreateNoWindow = true;
            psi.RedirectStandardOutput = true;
            using (var child = Process.Start(psi))
            {
                child.OutputDataReceived += delegate { };
                child.BeginOutputReadLine();
                string cl = CommandLine(child.Id);
                check(cl != null && cl.Contains("-n 37 -w 1000 127.0.0.1"), "CommandLine(child) contains arguments: " + cl);
                var pm2 = ParentMap();
                int cpar;
                check(pm2.TryGetValue(child.Id, out cpar) && cpar == me, "ParentMap(child) == current pid");
                long cst = StartTime(child.Id);
                check(cst != 0 && cst >= t1, "StartTime(child) >= StartTime(current)");
                bool killed = Kill(child.Id);
                bool exited = child.WaitForExit(5000);
                check(killed && exited, "Kill(child) == true and it exited (killed " + killed + ", exited " + exited + ")");
                if (!exited) { try { child.Kill(); } catch { } }
            }

            // Signer
            string dir = Environment.GetEnvironmentVariable("SHIELDHERO_TEST_DIR");
            if (string.IsNullOrEmpty(dir)) dir = Path.GetTempPath();
            dir = Path.Combine(dir, "winproc-selftest-" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(dir);
            try
            {
                // notepad.exe is catalog-signed only (no embedded signature): Publisher must ignore catalogs.
                string notepad = Path.Combine(Environment.SystemDirectory, "notepad.exe");
                if (File.Exists(notepad)) check(Signer.Publisher(notepad) == null, "Publisher(catalog-only notepad.exe) == null");

                string signed = null, pub = null;
                foreach (var c in SignedCandidates())
                {
                    var p = Signer.Publisher(c);
                    if (p != null) { signed = c; pub = p; break; }
                }
                check(signed != null, "found an embedded-signed Microsoft file: " + signed + " -> " + pub);
                if (signed != null)
                {
                    bool defender = signed.IndexOf("Windows Defender", StringComparison.OrdinalIgnoreCase) >= 0;
                    check(defender ? pub.StartsWith("Microsoft ", StringComparison.Ordinal) : pub == "Microsoft Corporation",
                        "Publisher(" + Path.GetFileName(signed) + ") = \"" + pub + "\"");
                    check(Signer.Publisher(signed) == pub, "Publisher cached result stable");

                    string copy = Path.Combine(dir, "copy-" + Path.GetFileName(signed));
                    File.Copy(signed, copy);
                    check(Signer.Publisher(copy) == pub, "Publisher(untouched copy) == " + pub);
                    byte[] bytes = File.ReadAllBytes(copy);
                    bytes[bytes.Length / 2] ^= 0xFF;
                    File.WriteAllBytes(copy, bytes);
                    File.SetLastWriteTimeUtc(copy, DateTime.UtcNow.AddMinutes(1)); // new cache key even within timer resolution
                    check(Signer.Publisher(copy) == null, "Publisher(tampered copy) == null");
                }

                string txt = Path.Combine(dir, "unsigned.txt");
                File.WriteAllText(txt, "not signed");
                check(Signer.Publisher(txt) == null, "Publisher(unsigned text file) == null");
                check(Signer.Publisher(Path.Combine(dir, "missing.exe")) == null, "Publisher(missing file) == null");
                check(Signer.Publisher(null) == null && Signer.Publisher("") == null, "Publisher(null/empty) == null");
            }
            finally
            {
                try { Directory.Delete(dir, true); } catch { }
            }
        }

        static IEnumerable<string> SignedCandidates()
        {
            var roots = new List<string>();
            // csc.exe of .NET Framework 4.x carries an embedded "Microsoft Corporation" signature (it is also
            // in a catalog, which is what Get-AuthenticodeSignature shows).
            string win = Environment.GetFolderPath(Environment.SpecialFolder.Windows);
            roots.Add(Path.Combine(win, @"Microsoft.NET\Framework64\v4.0.30319\csc.exe"));
            roots.Add(Path.Combine(win, @"Microsoft.NET\Framework\v4.0.30319\csc.exe"));
            string pf86 = Environment.GetEnvironmentVariable("ProgramFiles(x86)");
            string pf = Environment.GetEnvironmentVariable("ProgramW6432");
            if (string.IsNullOrEmpty(pf)) pf = Environment.GetEnvironmentVariable("ProgramFiles");
            foreach (var r in new[] { pf86, pf })
                if (!string.IsNullOrEmpty(r))
                {
                    roots.Add(Path.Combine(r, @"Microsoft\Edge\Application\msedge.exe"));
                    string upd = Path.Combine(r, @"Microsoft\EdgeUpdate\MicrosoftEdgeUpdate.exe");
                    roots.Add(upd);
                }
            // Defender platform binaries are embedded-signed ("Microsoft Windows Publisher").
            try
            {
                string platform = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), @"Microsoft\Windows Defender\Platform");
                if (Directory.Exists(platform))
                    foreach (var d in Directory.GetDirectories(platform))
                        roots.Add(Path.Combine(d, "MpCmdRun.exe"));
            }
            catch { }
            foreach (var r in roots) if (File.Exists(r)) yield return r;
        }
    }

    /// <summary>Embedded Authenticode signer lookup (no network, catalog signatures ignored).</summary>
    public static class Signer
    {
        static readonly Guid GenericVerifyV2 = new Guid("00AAC56B-CD44-11d0-8CC2-00C04FC295EE");
        const int WTD_UI_NONE = 2;
        const int WTD_REVOKE_NONE = 0;
        const int WTD_CHOICE_FILE = 1;
        const int WTD_STATEACTION_VERIFY = 1;
        const int WTD_STATEACTION_CLOSE = 2;
        const int WTD_REVOCATION_CHECK_NONE = 0x10;
        const int WTD_CACHE_ONLY_URL_RETRIEVAL = 0x1000;

        [StructLayout(LayoutKind.Sequential)]
        struct WINTRUST_FILE_INFO
        {
            public int cbStruct;
            public IntPtr pcwszFilePath;
            public IntPtr hFile;
            public IntPtr pgKnownSubject;
        }

        [StructLayout(LayoutKind.Sequential)]
        struct WINTRUST_DATA
        {
            public int cbStruct;
            public IntPtr pPolicyCallbackData;
            public IntPtr pSIPClientData;
            public int dwUIChoice;
            public int fdwRevocationChecks;
            public int dwUnionChoice;
            public IntPtr pFile;
            public int dwStateAction;
            public IntPtr hWVTStateData;
            public IntPtr pwszURLReference;
            public int dwProvFlags;
            public int dwUIContext;
            public IntPtr pSignatureSettings;
        }

        [DllImport("wintrust.dll", SetLastError = false)]
        static extern int WinVerifyTrust(IntPtr hwnd, [In] ref Guid action, ref WINTRUST_DATA data);

        static readonly Dictionary<string, string> cache = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);

        /// <summary>Signer CN of a valid embedded Authenticode signature (e.g. "Google LLC"), else null. Never throws.</summary>
        public static string Publisher(string path)
        {
            try
            {
                if (string.IsNullOrEmpty(path)) return null;
                var fi = new FileInfo(path);
                if (!fi.Exists) return null;
                string key = fi.FullName + "|" + fi.LastWriteTimeUtc.Ticks + "|" + fi.Length;
                lock (cache)
                {
                    string hit;
                    if (cache.TryGetValue(key, out hit)) return hit;
                }
                string result = Verify(fi.FullName);
                lock (cache)
                {
                    if (cache.Count > 2000) cache.Clear();
                    cache[key] = result;
                }
                return result;
            }
            catch { return null; }
        }

        static string Verify(string path)
        {
            if (!Trusted(path)) return null;
            try
            {
                var cert = new X509Certificate2(X509Certificate.CreateFromSignedFile(path));
                string cn = cert.GetNameInfo(X509NameType.SimpleName, false);
                return string.IsNullOrEmpty(cn) ? null : cn;
            }
            catch { return null; }
        }

        static bool Trusted(string path)
        {
            IntPtr pathPtr = IntPtr.Zero, filePtr = IntPtr.Zero;
            try
            {
                pathPtr = Marshal.StringToHGlobalUni(path);
                var file = new WINTRUST_FILE_INFO();
                file.cbStruct = Marshal.SizeOf(typeof(WINTRUST_FILE_INFO));
                file.pcwszFilePath = pathPtr;
                filePtr = Marshal.AllocHGlobal(file.cbStruct);
                Marshal.StructureToPtr(file, filePtr, false);

                var data = new WINTRUST_DATA();
                data.cbStruct = Marshal.SizeOf(typeof(WINTRUST_DATA));
                data.dwUIChoice = WTD_UI_NONE;
                data.fdwRevocationChecks = WTD_REVOKE_NONE;
                data.dwUnionChoice = WTD_CHOICE_FILE;
                data.pFile = filePtr;
                data.dwStateAction = WTD_STATEACTION_VERIFY;
                data.dwProvFlags = WTD_CACHE_ONLY_URL_RETRIEVAL | WTD_REVOCATION_CHECK_NONE;

                Guid action = GenericVerifyV2;
                int rc = WinVerifyTrust(IntPtr.Zero, ref action, ref data);
                data.dwStateAction = WTD_STATEACTION_CLOSE;
                WinVerifyTrust(IntPtr.Zero, ref action, ref data);
                return rc == 0;
            }
            catch { return false; }
            finally
            {
                if (filePtr != IntPtr.Zero) Marshal.FreeHGlobal(filePtr);
                if (pathPtr != IntPtr.Zero) Marshal.FreeHGlobal(pathPtr);
            }
        }
    }
}

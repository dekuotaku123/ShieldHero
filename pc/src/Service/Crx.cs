using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Web.Script.Serialization;

namespace ShieldHeroPC
{
    /// <summary>
    /// Packs the ShieldHero browser extension into a signed CRX3 file and builds the gupdate XML that
    /// Chromium fetches from an ExtensionInstallForcelist update URL. Port of linux/shieldhero/crx.py;
    /// uses .NET crypto (RSACng) instead of openssl. Needs /r:System.IO.Compression.dll.
    /// </summary>
    public static class Crx
    {
        static readonly byte[] Magic = Encoding.ASCII.GetBytes("Cr24");
        const int CrxVersion = 3;
        static readonly byte[] SignatureContext = Encoding.ASCII.GetBytes("CRX3 SignedData\0");
        static readonly DateTimeOffset ZipDate = new DateTimeOffset(1980, 1, 1, 0, 0, 0, TimeSpan.Zero);

        // ---- key and ID ------------------------------------------------------------------------

        /// <summary>Create a 2048-bit RSA private key (RSA XML) at keyPath if it is missing or empty.</summary>
        public static void EnsureKey(string keyPath)
        {
            if (File.Exists(keyPath) && new FileInfo(keyPath).Length > 0) return;
            string xml;
            using (var rsa = new RSACng(2048)) xml = rsa.ToXmlString(true);
            WriteAtomic(keyPath, Encoding.UTF8.GetBytes(xml), false);
        }

        static RSA LoadKey(string keyPath)
        {
            if (!File.Exists(keyPath)) throw new IOException("extension key not found: " + keyPath);
            var rsa = new RSACng();
            rsa.FromXmlString(File.ReadAllText(keyPath, Encoding.UTF8));
            return rsa;
        }

        /// <summary>SubjectPublicKeyInfo DER of the key's public half.</summary>
        public static byte[] PublicKeyDer(string keyPath)
        {
            RSAParameters p;
            using (var rsa = LoadKey(keyPath)) p = rsa.ExportParameters(false);
            return SpkiDer(p.Modulus, p.Exponent);
        }

        static byte[] SpkiDer(byte[] modulus, byte[] exponent)
        {
            var rsaPublicKey = Der(0x30, Concat(DerInteger(modulus), DerInteger(exponent)));
            var algId = Der(0x30, Concat(Der(0x06, new byte[] { 0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x01 }),
                                         new byte[] { 0x05, 0x00 }));
            var bitString = Der(0x03, Concat(new byte[] { 0 }, rsaPublicKey));
            return Der(0x30, Concat(algId, bitString));
        }

        static byte[] DerInteger(byte[] unsignedBigEndian)
        {
            int i = 0;
            while (i < unsignedBigEndian.Length - 1 && unsignedBigEndian[i] == 0) i++;
            var v = unsignedBigEndian.Skip(i).ToArray();
            if (v.Length == 0) v = new byte[] { 0 };
            if ((v[0] & 0x80) != 0) v = Concat(new byte[] { 0 }, v);
            return Der(0x02, v);
        }

        static byte[] Der(byte tag, byte[] content)
        {
            var len = new List<byte>();
            int n = content.Length;
            if (n < 0x80) len.Add((byte)n);
            else
            {
                var b = new List<byte>();
                while (n > 0) { b.Insert(0, (byte)(n & 0xFF)); n >>= 8; }
                len.Add((byte)(0x80 | b.Count));
                len.AddRange(b);
            }
            return Concat(new[] { tag }, len.ToArray(), content);
        }

        /// <summary>Chromium extension ID: first 16 bytes of sha256(SPKI), each nibble mapped to 'a'..'p'.</summary>
        public static string ExtensionId(byte[] spkiDer)
        {
            byte[] h;
            using (var sha = SHA256.Create()) h = sha.ComputeHash(spkiDer);
            var sb = new StringBuilder(32);
            for (int i = 0; i < 16; i++) { sb.Append((char)('a' + (h[i] >> 4))); sb.Append((char)('a' + (h[i] & 0xF))); }
            return sb.ToString();
        }

        // ---- zip and hash ----------------------------------------------------------------------

        /// <summary>Sorted relative paths (forward slashes); names starting with '.' and __pycache__ skipped.</summary>
        static List<string> Files(string extDir)
        {
            var root = Path.GetFullPath(extDir).TrimEnd('\\', '/');
            var outList = new List<string>();
            Walk(root, root, outList);
            outList.Sort(string.CompareOrdinal);
            return outList;
        }

        static void Walk(string root, string dir, List<string> outList)
        {
            foreach (var f in Directory.GetFiles(dir))
            {
                if (Path.GetFileName(f).StartsWith(".")) continue;
                outList.Add(f.Substring(root.Length + 1).Replace('\\', '/'));
            }
            foreach (var d in Directory.GetDirectories(dir))
            {
                var name = Path.GetFileName(d);
                if (name.StartsWith(".") || name == "__pycache__") continue;
                Walk(root, d, outList);
            }
        }

        /// <summary>sha256 hex of the extension source (same algorithm as crx.py source_hash).</summary>
        public static string SourceHash(string extDir)
        {
            using (var sha = SHA256.Create())
            {
                foreach (var rel in Files(extDir))
                {
                    var data = File.ReadAllBytes(Path.Combine(extDir, rel));
                    var name = Encoding.UTF8.GetBytes(rel);
                    var head = Concat(BitConverter.GetBytes((uint)name.Length), name, BitConverter.GetBytes((ulong)data.LongLength));
                    sha.TransformBlock(head, 0, head.Length, null, 0);
                    sha.TransformBlock(data, 0, data.Length, null, 0);
                }
                sha.TransformFinalBlock(new byte[0], 0, 0);
                return string.Concat(sha.Hash.Select(b => b.ToString("x2")));
            }
        }

        static byte[] Zip(string extDir)
        {
            using (var ms = new MemoryStream())
            {
                using (var z = new ZipArchive(ms, ZipArchiveMode.Create, true))
                {
                    foreach (var rel in Files(extDir))
                    {
                        var e = z.CreateEntry(rel, CompressionLevel.Optimal);
                        e.LastWriteTime = ZipDate;
                        var data = File.ReadAllBytes(Path.Combine(extDir, rel));
                        using (var s = e.Open()) s.Write(data, 0, data.Length);
                    }
                }
                return ms.ToArray();
            }
        }

        static string ManifestVersion(string extDir)
        {
            var m = new JavaScriptSerializer().DeserializeObject(
                File.ReadAllText(Path.Combine(extDir, "manifest.json"), Encoding.UTF8)) as Dictionary<string, object>;
            object v;
            if (m == null || !m.TryGetValue("version", out v) || !(v is string) || ((string)v).Length == 0)
                throw new InvalidDataException("manifest.json has no version");
            return (string)v;
        }

        // ---- protobuf (just enough for CrxFileHeader) ------------------------------------------

        static byte[] Varint(ulong n)
        {
            var o = new List<byte>();
            while (true)
            {
                byte b = (byte)(n & 0x7F);
                n >>= 7;
                if (n != 0) o.Add((byte)(b | 0x80)); else { o.Add(b); return o.ToArray(); }
            }
        }

        static byte[] Field(int field, byte[] data)
        {
            return Concat(Varint(((ulong)field << 3) | 2), Varint((ulong)data.Length), data);
        }

        /// <summary>Reads length-delimited fields (field number, bytes); other wire types are skipped.</summary>
        static List<KeyValuePair<int, byte[]>> ParseFields(byte[] buf)
        {
            var o = new List<KeyValuePair<int, byte[]>>();
            int i = 0;
            while (i < buf.Length)
            {
                ulong key = ReadVarint(buf, ref i);
                int wire = (int)(key & 7), field = (int)(key >> 3);
                if (wire == 0) { ReadVarint(buf, ref i); continue; }
                if (wire == 1) { i += 8; continue; }
                if (wire == 5) { i += 4; continue; }
                if (wire != 2) throw new InvalidDataException("bad protobuf wire type");
                int len = (int)ReadVarint(buf, ref i);
                if (len < 0 || i + len > buf.Length) throw new InvalidDataException("bad protobuf length");
                var d = new byte[len];
                Buffer.BlockCopy(buf, i, d, 0, len);
                i += len;
                o.Add(new KeyValuePair<int, byte[]>(field, d));
            }
            return o;
        }

        static ulong ReadVarint(byte[] buf, ref int i)
        {
            ulong n = 0;
            for (int shift = 0; shift < 64; shift += 7)
            {
                if (i >= buf.Length) throw new InvalidDataException("truncated varint");
                byte b = buf[i++];
                n |= (ulong)(b & 0x7F) << shift;
                if ((b & 0x80) == 0) return n;
            }
            throw new InvalidDataException("varint too long");
        }

        // ---- CRX3 ------------------------------------------------------------------------------

        /// <summary>Zip extDir, sign it as CRX3 and write outCrx atomically. Returns the extension ID.</summary>
        public static string Pack(string extDir, string keyPath, string outCrx, out string version)
        {
            if (!File.Exists(Path.Combine(extDir, "manifest.json"))) throw new FileNotFoundException("no manifest.json in " + extDir);
            version = ManifestVersion(extDir);
            var der = PublicKeyDer(keyPath);
            byte[] crxId;
            using (var sha = SHA256.Create()) crxId = sha.ComputeHash(der).Take(16).ToArray();
            var signedHeaderData = Field(1, crxId);                        // SignedData { bytes crx_id = 1; }
            var archive = Zip(extDir);
            var toSign = Concat(SignatureContext, BitConverter.GetBytes((uint)signedHeaderData.Length), signedHeaderData, archive);
            byte[] signature;
            using (var rsa = LoadKey(keyPath)) signature = rsa.SignData(toSign, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
            var proof = Concat(Field(1, der), Field(2, signature));        // AsymmetricKeyProof
            var header = Concat(Field(2, proof), Field(10000, signedHeaderData)); // CrxFileHeader
            var data = Concat(Magic, BitConverter.GetBytes((uint)CrxVersion), BitConverter.GetBytes((uint)header.Length), header, archive);
            WriteAtomic(outCrx, data, true);
            return ExtensionId(der);
        }

        /// <summary>Omaha 'gupdate' XML that Chromium fetches from a force-install update URL.</summary>
        public static string UpdateManifest(string id, string version, string crxUrl)
        {
            return "<?xml version='1.0' encoding='UTF-8'?>\n" +
                   "<gupdate xmlns='http://www.google.com/update2/response' protocol='2.0'>\n" +
                   "  <app appid=" + Attr(id) + ">\n" +
                   "    <updatecheck codebase=" + Attr(crxUrl) + " version=" + Attr(version) + " />\n" +
                   "  </app>\n" +
                   "</gupdate>\n";
        }

        static string Attr(string v)
        {
            return "\"" + (v ?? "").Replace("&", "&amp;").Replace("<", "&lt;").Replace(">", "&gt;").Replace("\"", "&quot;")
                .Replace("\n", "&#10;").Replace("\r", "&#13;").Replace("\t", "&#9;") + "\"";
        }

        // ---- helpers ---------------------------------------------------------------------------

        static byte[] Concat(params byte[][] parts)
        {
            var o = new byte[parts.Sum(p => p.Length)];
            int at = 0;
            foreach (var p in parts) { Buffer.BlockCopy(p, 0, o, at, p.Length); at += p.Length; }
            return o;
        }

        static void WriteAtomic(string path, byte[] data, bool overwrite)
        {
            var full = Path.GetFullPath(path);
            Directory.CreateDirectory(Path.GetDirectoryName(full));
            var tmp = full + ".tmp-" + Guid.NewGuid().ToString("N");
            try
            {
                using (var f = new FileStream(tmp, FileMode.CreateNew, FileAccess.Write, FileShare.None, 4096, FileOptions.WriteThrough))
                {
                    f.Write(data, 0, data.Length);
                    f.Flush(true);
                }
                if (File.Exists(full))
                {
                    if (!overwrite) return;                 // someone else created it first: keep theirs
                    File.Replace(tmp, full, null, true);
                }
                else File.Move(tmp, full);
            }
            finally
            {
                if (File.Exists(tmp)) try { File.Delete(tmp); } catch { }
            }
        }

        // ---- self test -------------------------------------------------------------------------

        /// <summary>Fast built-in tests; uses a scratch folder under SHIELDHERO_TEST_DIR (or %TEMP%).</summary>
        public static void SelfTest(Action<bool, string> check)
        {
            var baseDir = Environment.GetEnvironmentVariable("SHIELDHERO_TEST_DIR");
            if (string.IsNullOrEmpty(baseDir)) baseDir = Path.GetTempPath();
            var dir = Path.Combine(baseDir, "crx-test-" + Guid.NewGuid().ToString("N"));
            try
            {
                var ext = Path.Combine(dir, "ext");
                Directory.CreateDirectory(Path.Combine(ext, "js"));
                Directory.CreateDirectory(Path.Combine(ext, ".git"));
                File.WriteAllText(Path.Combine(ext, "manifest.json"), "{\"manifest_version\":3,\"name\":\"t\",\"version\":\"1.2.3\"}");
                File.WriteAllText(Path.Combine(ext, "js", "bg.js"), "console.log(1);");
                File.WriteAllText(Path.Combine(ext, ".hidden"), "x");
                File.WriteAllText(Path.Combine(ext, ".git", "HEAD"), "x");
                var key = Path.Combine(dir, "key", "ext.key");

                EnsureKey(key);
                var id1 = ExtensionId(PublicKeyDer(key));
                var keyText = File.ReadAllText(key);
                EnsureKey(key);
                var id2 = ExtensionId(PublicKeyDer(key));
                check(id1 == id2 && File.ReadAllText(key) == keyText, "crx: key created once and reused");
                check(id1.Length == 32 && id1.All(c => c >= 'a' && c <= 'p'), "crx: id is 32 chars a-p");

                var crxPath = Path.Combine(dir, "out", "ext.crx");
                string version;
                var id = Pack(ext, key, crxPath, out version);
                check(id == id1 && version == "1.2.3", "crx: pack returns id and manifest version");
                var crx = File.ReadAllBytes(crxPath);
                check(crx.Length > 12 && Encoding.ASCII.GetString(crx, 0, 4) == "Cr24" && BitConverter.ToUInt32(crx, 4) == 3,
                    "crx: starts with Cr24, version 3");

                int hlen = (int)BitConverter.ToUInt32(crx, 8);
                var header = crx.Skip(12).Take(hlen).ToArray();
                var zip = crx.Skip(12 + hlen).ToArray();
                var fields = ParseFields(header);
                var proofs = fields.Where(f => f.Key == 2).Select(f => ParseFields(f.Value)).ToList();
                var shd = fields.Where(f => f.Key == 10000).Select(f => f.Value).FirstOrDefault();
                var der = PublicKeyDer(key);
                bool keyOk = proofs.Count == 1 && proofs[0].Any(f => f.Key == 1 && f.Value.SequenceEqual(der));
                check(keyOk, "crx: header carries the public key");
                bool sigOk = false;
                if (keyOk && shd != null)
                {
                    var sig = proofs[0].First(f => f.Key == 2).Value;
                    var signedBytes = Concat(SignatureContext, BitConverter.GetBytes((uint)shd.Length), shd, zip);
                    using (var rsa = LoadKey(key))
                    {
                        var pub = new RSACng();
                        pub.ImportParameters(rsa.ExportParameters(false));
                        sigOk = pub.VerifyData(signedBytes, sig, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
                        signedBytes[signedBytes.Length - 1] ^= 1;
                        sigOk = sigOk && !pub.VerifyData(signedBytes, sig, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
                        pub.Dispose();
                    }
                }
                check(sigOk, "crx: signature verifies (and fails on tampered data)");
                byte[] want;
                using (var sha = SHA256.Create()) want = sha.ComputeHash(der).Take(16).ToArray();
                var shdFields = shd == null ? new List<KeyValuePair<int, byte[]>>() : ParseFields(shd);
                check(shdFields.Count == 1 && shdFields[0].Key == 1 && shdFields[0].Value.SequenceEqual(want),
                    "crx: signed crx_id is sha256(spki)[:16]");

                List<string> names;
                using (var z = new ZipArchive(new MemoryStream(zip), ZipArchiveMode.Read))
                    names = z.Entries.Select(e => e.FullName).ToList();
                check(names.SequenceEqual(new[] { "js/bg.js", "manifest.json" }), "crx: zip has sorted files, hidden ones skipped");

                var h1 = SourceHash(ext);
                File.WriteAllText(Path.Combine(ext, ".hidden"), "changed");
                var h2 = SourceHash(ext);
                File.WriteAllText(Path.Combine(ext, "js", "bg.js"), "console.log(2);");
                var h3 = SourceHash(ext);
                check(h1 == h2 && h1 != h3 && h1.Length == 64, "crx: source hash changes only with the source");

                var xml = UpdateManifest(id, "1.0", "http://127.0.0.1:1/a.crx?x=1&y=\"2\"");
                check(xml.Contains("codebase=\"http://127.0.0.1:1/a.crx?x=1&amp;y=&quot;2&quot;\"") &&
                      xml.Contains("appid=\"" + id + "\""), "crx: update manifest escapes attributes");
                var doc = new System.Xml.XmlDocument();
                doc.LoadXml(xml);
                check(doc.DocumentElement.Name == "gupdate", "crx: update manifest is valid XML");
            }
            catch (Exception e) { check(false, "crx: self test threw " + e.GetType().Name + ": " + e.Message); }
            finally
            {
                try { if (Directory.Exists(dir)) Directory.Delete(dir, true); } catch { }
            }
        }
    }
}

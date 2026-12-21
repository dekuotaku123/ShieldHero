using System;
using System.Collections.Generic;
using System.Linq;
using System.Text.RegularExpressions;

namespace ShieldHeroPC
{
    /// <summary>
    /// Typing challenge required before anything that weakens protection. The text is only ever sent as a picture,
    /// and the service rejects an answer that arrives faster than a person can type it, so pasting (or a script
    /// that reads the picture) gains nothing over typing.
    /// </summary>
    public class Challenge
    {
        static readonly string[] Bank =
        {
            "I installed ShieldHero because I care about who I am becoming.",
            "This urge is temporary and it will pass if I give it a few minutes.",
            "I am choosing to turn off protection and I take responsibility for it.",
            "Every time I hold the line it gets a little easier the next time.",
            "My future self will thank me for the discipline I show right now.",
            "I can go for a walk, drink some water and come back with a clear head.",
            "Real connection matters more than a few minutes of cheap distraction.",
            "I am stronger than a habit that only wants me to feel worse later.",
            "If I am bored, lonely or stressed, I can name it and deal with it honestly.",
            "Turning this off will not fix the feeling I am trying to escape.",
            "I respect my time, my focus and the people who depend on me.",
            "One good decision now protects a streak I worked hard to build.",
        };

        /// <summary>Common words for the long challenge: random order each time, so no saved text can be reused.</summary>
        static readonly string[] Words = (
            "time year people way day man thing woman life child world school state family student group country problem hand part " +
            "place case week company system program question work government number night point home water room mother area money " +
            "story fact month lot right study book eye job word business issue side kind head house service friend father power hour " +
            "game line end member law car city community name president team minute idea kid body information back parent face others " +
            "level office door health person art war history party result change morning reason research girl guy moment air teacher " +
            "force education foot boy age policy music market sense nation plan college interest death experience effect use class " +
            "control care field development role effort rate heart drug show leader light voice wife police mind price report decision " +
            "son view relationship town road arm difference value building action model season society tax director position player " +
            "record paper space ground form event official matter center couple site project activity star table need court oil " +
            "situation cost industry figure street image phone data picture practice piece land product doctor wall patient worker " +
            "news test movie north love support technology step baby computer type attention film tree source organization hair window " +
            "evidence population quiet patient calm steady honest simple careful gentle strong brave clear bright slow early").Split(' ');

        /// <summary>One shared generator, securely seeded: two "new Random()" made in the same instant repeat each other.</summary>
        static readonly Random Rng = NewRng();
        static Random NewRng()
        {
            var seed = new byte[4];
            using (var r = System.Security.Cryptography.RandomNumberGenerator.Create()) r.GetBytes(seed);
            return new Random(BitConverter.ToInt32(seed, 0));
        }
        static int Next(int max) { lock (Rng) return Rng.Next(max); }

        /// <summary>Minimum time per word, about 80 words a minute: faster than this is not typing.</summary>
        public const long MsPerWord = 750;

        public string Id { get; private set; }
        public string Text { get; private set; }
        public int WordCount { get; private set; }
        public long IssuedAt { get; private set; }
        public long MinMs { get; private set; }
        public long ExpiresAt { get; private set; }

        /// <summary>The short challenge: 5-10 sentences.</summary>
        public static Challenge Create(int lines, long now)
        {
            var picked = Bank.OrderBy(x => Next(int.MaxValue)).Take(Math.Max(5, Math.Min(lines, Bank.Length))).ToArray();
            return Make(string.Join("\n", picked), now, 15);
        }

        /// <summary>The long challenge: <paramref name="count"/> random words, 10 to a line.</summary>
        public static Challenge CreateWords(int count, long now)
        {
            var lines = new List<string>();
            var line = new List<string>();
            for (int i = 0; i < count; i++)
            {
                line.Add(Words[Next(Words.Length)]);
                if (line.Count == 10 || i == count - 1) { lines.Add(string.Join(" ", line)); line.Clear(); }
            }
            return Make(string.Join("\n", lines), now, 40);
        }

        static Challenge Make(string text, long now, int minutes)
        {
            int words = Normalize(text).Split(' ').Length;
            return new Challenge
            {
                Id = Guid.NewGuid().ToString("N"), Text = text, WordCount = words, IssuedAt = now,
                MinMs = words * MsPerWord, ExpiresAt = now + minutes * 60 * 1000L,
            };
        }

        public static string Normalize(string s)
        {
            return Regex.Replace((s ?? "").Trim().ToLowerInvariant(), @"\s+", " ");
        }

        /// <summary>Null when the answer is accepted, otherwise what is wrong (never the text itself).</summary>
        public string Check(string id, string answer, long now)
        {
            if (id != Id) return "This challenge is no longer valid. Start again.";
            if (now > ExpiresAt) return "Time ran out. Start again.";
            var want = Normalize(Text).Split(' ');
            var got = Normalize(answer).Split(new[] { ' ' }, StringSplitOptions.RemoveEmptyEntries);
            for (int i = 0; i < want.Length; i++)
                if (i >= got.Length || got[i] != want[i])
                    return i >= got.Length ? "Only " + got.Length + " of " + want.Length + " words typed so far." : "Word " + (i + 1) + " does not match. Fix it and try again.";
            if (got.Length > want.Length) return "There are extra words after word " + want.Length + ".";
            long wait = IssuedAt + MinMs - now;
            if (wait > 0) return "That was faster than typing. Wait " + (wait / 1000 + 1) + " s and confirm again.";
            return null;
        }

        public bool Accepts(string id, string answer, long now) { return Check(id, answer, now) == null; }

        /// <summary>The text as a PNG picture (nothing to select or copy).</summary>
        public byte[] RenderPng()
        {
            var lines = Text.Split('\n');
            using (var font = new System.Drawing.Font("Segoe UI", 15f, System.Drawing.FontStyle.Regular, System.Drawing.GraphicsUnit.Pixel))
            {
                int lineH = 26, width = 760, pad = 14;
                using (var bmp = new System.Drawing.Bitmap(width, pad * 2 + lineH * lines.Length))
                using (var g = System.Drawing.Graphics.FromImage(bmp))
                {
                    g.TextRenderingHint = System.Drawing.Text.TextRenderingHint.AntiAliasGridFit;
                    g.Clear(System.Drawing.Color.FromArgb(255, 217, 61));
                    using (var ink = new System.Drawing.SolidBrush(System.Drawing.Color.FromArgb(18, 18, 18)))
                        for (int i = 0; i < lines.Length; i++) g.DrawString(lines[i], font, ink, pad, pad + i * lineH);
                    using (var ms = new System.IO.MemoryStream())
                    {
                        bmp.Save(ms, System.Drawing.Imaging.ImageFormat.Png);
                        return ms.ToArray();
                    }
                }
            }
        }
    }

    /// <summary>Makes the service and its files hard to stop or edit while protection is on.</summary>
    public static class Lockdown
    {
        public const string ServiceName = "ShieldHeroPC";
        // Administrators may query and start the service, but not stop, reconfigure or delete it.
        const string LockedSddl = "D:(A;;CCLCSWRPLORC;;;BA)(A;;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;SY)(A;;CCLCSWRPLOCRRC;;;IU)(A;;CCLCSWLOCRRC;;;SU)";
        const string OpenSddl = "D:(A;;CCLCSWRPWPDTLOCRRC;;;SY)(A;;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;BA)(A;;CCLCSWLOCRRC;;;IU)(A;;CCLCSWLOCRRC;;;SU)";

        public static void Apply(bool locked)
        {
            DnsGuard.Run("sc.exe", "sdset " + ServiceName + " " + (locked ? LockedSddl : OpenSddl));
            foreach (var dir in new[] { Paths.InstallDir.TrimEnd('\\'), Paths.DataDir }) LockFolder(dir, locked);
        }

        /// <summary>
        /// Sets the folder's own permissions (SYSTEM full, Administrators read+run or full, Users read+run), then makes
        /// everything inside inherit them. Granting on each file with /T instead strips files of every permission.
        /// </summary>
        public static void LockFolder(string dir, bool locked)
        {
            var admins = locked ? "(OI)(CI)RX" : "(OI)(CI)F";
            DnsGuard.Run("icacls.exe", "\"" + dir + "\" /inheritance:r /grant:r *S-1-5-18:(OI)(CI)F /grant:r *S-1-5-32-544:" + admins + " /grant:r *S-1-5-32-545:(OI)(CI)RX /C /Q");
            DnsGuard.Run("icacls.exe", "\"" + dir + "\\*\" /reset /T /C /Q");
        }
    }
}

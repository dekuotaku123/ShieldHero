using System;
using System.Collections.Generic;
using System.Linq;
using System.Text.RegularExpressions;

namespace ShieldHeroPC
{
    /// <summary>Typing challenge required before anything that weakens protection (same idea as the Android app).</summary>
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

        public string Id { get; private set; }
        public string Text { get; private set; }
        public long ExpiresAt { get; private set; }

        public static Challenge Create(int lines, long now)
        {
            var rnd = new Random();
            var picked = Bank.OrderBy(x => rnd.Next()).Take(Math.Max(5, Math.Min(lines, Bank.Length))).ToArray();
            return new Challenge
            {
                Id = Guid.NewGuid().ToString("N"),
                Text = string.Join("\n", picked),
                ExpiresAt = now + 15 * 60 * 1000L,
            };
        }

        public static string Normalize(string s)
        {
            return Regex.Replace((s ?? "").Trim().ToLowerInvariant(), @"\s+", " ");
        }

        public bool Accepts(string id, string answer, long now)
        {
            return id == Id && now <= ExpiresAt && Normalize(answer) == Normalize(Text);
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
            var admins = locked ? "(OI)(CI)RX" : "(OI)(CI)F";
            foreach (var dir in new[] { Paths.InstallDir.TrimEnd('\\'), Paths.DataDir })
                DnsGuard.Run("icacls.exe", "\"" + dir + "\" /inheritance:r /grant:r *S-1-5-18:(OI)(CI)F /grant:r *S-1-5-32-544:" + admins + " /grant:r *S-1-5-32-545:(OI)(CI)RX /T /C /Q");
        }
    }
}

# Shared lists

The blocklist and whitelist that ShieldHero on PC, Android and Linux all follow, and the trusted sites for Android. Edit them here on GitHub
(in the browser or the GitHub app); every device checks every few hours and only downloads a file when it changed.

| File | What it does | When a change applies |
|---|---|---|
| `blocklist.txt` | Extra sites to block, one per line (`example.com`, covers subdomains) | At the next check |
| `whitelist.txt` | Pages whose name must not trigger the word rules, one per line (`reddit.com/r/EarthPorn`) | 24 hours after a device first sees a new line (timed by GitHub's clock); removals at the next check |
| `trusted-sites.txt` | Android 1.5.9 and newer: sites that skip the page-text check, one per line (`example.com`, covers subdomains) | 24 hours after a device first sees a new line; removals at the next check |

Rules the apps enforce, whatever these files say:

- Sites on the built-in adult lists can never be whitelisted or trusted.
- A trusted site is only exempt from the page-text check and the blocks that check added: word rules, sites people block themselves, the shared blocklist and the DNS filter still apply.
- A whitelisted page is only exempt from word rules ("name only"): NSFW-tagged posts and the nude-image check still apply.
- Files over 512 KB or 5,000 lines are ignored.

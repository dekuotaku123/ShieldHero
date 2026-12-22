# NOTICE

ShieldHero extension is based on BlockNSFW 2.0.15 (MIT, Copyright (c) 2026 BlockNSFW contributors).
The BlockNSFW MIT licence is kept in `LICENSE` and applies to the code taken from it.

## Main changes from BlockNSFW 2.0.15

- **Name and packaging.** Renamed ShieldHero, version 2.0.0. The store `key` and `update_url` are removed; the
  ShieldHero PC service adds its own key when it packs the extension.
- **Managed by the ShieldHero service.** The extension says hello to `http://127.0.0.1:47613/ext/hello` every 30 s
  and on browsing activity (`shared/shieldhero.js`). The answer turns protection on or off, adds the service's
  blocked sites and keywords, and turns its page scan on. While it is on, every protection is forced on and the
  extension's own pages cannot weaken it. The user can still add blocked sites and words.
- **No network except local.** Removed: the remote blocklist, allow-list and search-engine list downloads, the
  update check, "lists you follow", DNS-over-HTTPS filtering, the Pact's server clock, the uninstall page, the
  downloaded image models (ViT-384, N017), cloud sync, community stories and Supporter. Only the bundled lists
  and the bundled NSFW.js model are used.
- **Removed features.** The Pact, Storm Mode and Risk Hours, Goodnight, achievements and milestones, the long
  record, onboarding/release/changelog pages and every tab opened on install or update, BlockNSFW's own
  "turn protection off" flows, the allow-list and the temporary off (while ShieldHero is on).
- **Kept engine.** Domain blocklist and static ruleset, host/keyword/URL scanning, proxied-URL unwrapping
  (Google Translate, Wayback Machine), SafeSearch and unsafe search engines, page-text scan, the AI text
  classifier, the AI image blocker (NSFW.js, "balanced"), gateways, focus, Reels hiding, blocked search
  results and the extensions-page lock.
- **New.** ShieldHero's managed sites and keywords are also enforced with declarativeNetRequest rules, and its
  page scan scores the title, meta tags and text the same way the ShieldHero PC and Linux extensions do.

## Third-party components

- TensorFlow.js (`vendor/tfjs`), Apache License 2.0.
- NSFW.js runtime and model (`vendor/nsfwjs`, `nsfwjs/`), MIT.
- Public Suffix List (`data/public-suffixes.txt`), Mozilla Public License 2.0.
- Fonts: BlockNSFW bundled fonts under the SIL Open Font License, with their licence files in `fonts/`.
  ShieldHero's pages use system fonts, and the `fonts/` folder has been removed.

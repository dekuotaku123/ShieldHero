package com.shieldhero.app.domain

/** Curated, offline starter lists. Users can toggle each category on/off. */
data class ContentCategory(
    val id: String,
    val title: String,
    val description: String,
    val domains: List<String>,
    val keywords: List<String> = emptyList(),
)

object BuiltInLists {
    /**
     * Adult performer names (list supplied by the user). Added to the adult category as
     * whole-word keywords, plus run-together forms ("lanarhoades") for handles and domains.
     */
    val performerNames: List<String> = listOf(
        "bonnie blue",
        "lana rhoades",
        "abella danger",
        "angela white",
        "violet myers",
        "lily phillips",
        "lexi luna",
        "alina angel",
        "yasmina khan",
        "martina smeraldi",
        "eva elfie",
        "natasha nice",
        "mia malkova",
        "brandi love",
        "sisi rose",
        "coco lovelock",
        "lexi lore",
        "mariana martix",
        "elly clutch",
        "sara diamante",
        "rae lil black",
        "sharinami",
        "jade venus",
        "bella joie",
        "aylla gattina",
        "mia khalifa",
        "riley reid",
        "dani daniels",
        "alexis texas",
        "adriana chechik",
        "nicole aniston",
        "lena paul",
        "autumn falls",
        "lauren phillips",
        "hazel moore",
        "sweetie fox",
        "lisa ann",
        "asa akira",
        "alina lopez",
        "leana lovings",
        "kylie rocket",
        "vina sky",
        "scarlett alexis",
        "angie faith",
        "luna star",
        "gianna dior",
        "kendra lust",
        "alyx star",
        "ava addams",
        "kayley gunner",
        "cherie deville",
        "cj miles",
        "lulu chu",
        "molly little",
        "emma hix",
        "eliza ibarra",
        "valentina nappi",
        "sara jay",
        "kira noir",
        "kendra sunderland",
        "alexis fawx",
        "abigail mac",
        "joanna angel",
        "sophie dee",
        "lasirena69",
        "elsa jean",
        "nicolette shea",
        "jenna jameson",
        "comatozze",
        "mia melano",
        "anna ralphs",
        "blake blossom",
        "liya silver",
        "little caprice",
        "sybil a",
        "sonya blaze",
        "connie carter",
        "krystal boyd",
        "leah gotti",
        "agatha vega",
        "stacy cruz",
        "eva lovia",
        "gabbie carter",
        "elena koshka",
        "emily willis",
        "sasha grey",
        "august ames",
        "gianna michaels",
        "sky bri",
        "jia lissa",
        "jennifer white",
        "vanna bardot",
        "octavia red",
        "anna claire clouds",
        "jewelz blu",
        "chloe amour",
        "sophia locke",
        "sunny leone",
        "skylar vox",
        "gia derza",
    )

    /** "lana rhoades" -> "lana rhoades" and "lanarhoades" (multi-word names only). */
    val performerKeywords: List<String> =
        performerNames.flatMap { n -> if (' ' in n) listOf(n, n.replace(" ", "")) else listOf(n) }.distinct()

    val categories = listOf(
        ContentCategory(
            id = "adult",
            title = "Adult content",
            description = "Major adult sites plus explicit search keywords.",
            domains = listOf(
                "pornhub.com", "xvideos.com", "xnxx.com", "xhamster.com", "redtube.com", "youporn.com",
                "tube8.com", "spankbang.com", "eporner.com", "txxx.com", "hqporner.com", "beeg.com",
                "porn.com", "youjizz.com", "tnaflix.com", "motherless.com", "chaturbate.com",
                "stripchat.com", "bongacams.com", "livejasmin.com", "cam4.com", "onlyfans.com",
                "fansly.com", "brazzers.com", "realitykings.com", "nhentai.net", "hentaihaven.xxx",
                "rule34.xxx", "e-hentai.org", "literotica.com", ".xxx", ".porn", ".sex", ".adult",
                // Hentai streaming / manga sites (names rarely contain an English explicit word).
                "oppai.stream", "hanime.tv", "hentaihaven.xxx", "hentaihaven.com", "hentaihaven.org", "nhentai.net",
                "nhentai.to", "hitomi.la", "hentai2read.com", "tsumino.com", "simply-hentai.com", "hentaifox.com",
                "imhentai.xxx", "9hentai.to", "hentai.tv", "hentaimama.io", "hentaistream.com", "muchohentai.com",
                "ohentai.org", "hentaicity.com", "hentaiworld.tv", "exhentai.org", "pururin.to", "hentaiera.com",
                "hentaiporn.com", "animeidhentai.com", "hentaiplay.net", "hentaigasm.com", "watchhentai.net",
                "hentai.name", "fakku.net", "luscious.net", "multporn.net", "8muses.com", "allporncomic.com",
            ),
            keywords = listOf(
                "porn", "xxx", "nsfw", "nude", "nudes", "hentai", "onlyfans", "camgirl", "sex video", "erotic",
                // Japanese adult slang used in hentai URLs and titles.
                "oppai", "ecchi", "ahegao", "futanari", "netorare", "paizuri", "nakadashi", "eroge", "doujinshi",
                "hanime", "rule34",
            ) + performerKeywords,
        ),
        ContentCategory(
            id = "social",
            title = "Social media",
            description = "Feeds that are designed to keep you scrolling.",
            domains = listOf(
                "facebook.com", "instagram.com", "tiktok.com", "x.com", "twitter.com", "reddit.com",
                "snapchat.com", "threads.net", "pinterest.com", "tumblr.com", "9gag.com", "bsky.app",
            ),
        ),
        ContentCategory(
            id = "video",
            title = "Video & streaming",
            description = "Endless video platforms.",
            domains = listOf("youtube.com", "youtu.be", "twitch.tv", "netflix.com", "primevideo.com", "hotstar.com", "kick.com", "dailymotion.com"),
        ),
        ContentCategory(
            id = "gambling",
            title = "Gambling & betting",
            description = "Casinos, sportsbooks and betting apps.",
            domains = listOf(
                "bet365.com", "stake.com", "betway.com", "draftkings.com", "fanduel.com", "pokerstars.com",
                "888casino.com", "williamhill.com", "paddypower.com", "dream11.com", "1xbet.com", "parimatch.com",
            ),
            keywords = listOf("casino", "betting odds", "online slots"),
        ),
        ContentCategory(
            id = "dating",
            title = "Dating",
            description = "Dating and hookup sites.",
            domains = listOf("tinder.com", "bumble.com", "hinge.co", "okcupid.com", "grindr.com", "badoo.com", "match.com"),
        ),
        ContentCategory(
            id = "gaming",
            title = "Games",
            description = "Browser games and game stores.",
            domains = listOf("roblox.com", "poki.com", "crazygames.com", "miniclip.com", "store.steampowered.com", "epicgames.com"),
        ),
    )

    fun category(id: String) = categories.firstOrNull { it.id == id }

    /** URL-bar view ids for supported browsers. */
    val browserUrlBarIds: Map<String, List<String>> = mapOf(
        "com.android.chrome" to listOf("com.android.chrome:id/url_bar"),
        "com.chrome.beta" to listOf("com.chrome.beta:id/url_bar"),
        "com.chrome.dev" to listOf("com.chrome.dev:id/url_bar"),
        "com.brave.browser" to listOf("com.brave.browser:id/url_bar"),
        "com.brave.browser_beta" to listOf("com.brave.browser_beta:id/url_bar"),
        "com.brave.browser_nightly" to listOf("com.brave.browser_nightly:id/url_bar"),
        "com.microsoft.emmx" to listOf("com.microsoft.emmx:id/url_bar"),
        "com.kiwibrowser.browser" to listOf("com.kiwibrowser.browser:id/url_bar"),
        "com.vivaldi.browser" to listOf("com.vivaldi.browser:id/url_bar"),
        "org.mozilla.firefox" to listOf("org.mozilla.firefox:id/mozac_browser_toolbar_url_view", "org.mozilla.firefox:id/url_bar_title"),
        "org.mozilla.firefox_beta" to listOf("org.mozilla.firefox_beta:id/mozac_browser_toolbar_url_view"),
        "org.mozilla.focus" to listOf("org.mozilla.focus:id/mozac_browser_toolbar_url_view", "org.mozilla.focus:id/display_url"),
        "com.sec.android.app.sbrowser" to listOf("com.sec.android.app.sbrowser:id/location_bar_edit_text", "com.sec.android.app.sbrowser:id/custom_tab_toolbar_url_bar_text"),
        "com.opera.browser" to listOf("com.opera.browser:id/url_field"),
        "com.opera.mini.native" to listOf("com.opera.mini.native:id/url_field"),
        "com.duckduckgo.mobile.android" to listOf("com.duckduckgo.mobile.android:id/omnibarTextInput"),
        "com.mi.globalbrowser" to listOf("com.mi.globalbrowser:id/url"),
        "com.android.browser" to listOf("com.android.browser:id/url", "com.android.browser:id/title_bar_url"), // Mi Browser on older MIUI
    ) + if (com.shieldhero.app.BuildConfig.DEBUG) {
        // Test hook: a "supported" browser whose URL-bar id is wrong, to exercise the unreadable-bar path.
        mapOf("com.example.testbrowser" to listOf("com.example.testbrowser:id/no_such_bar"))
    } else emptyMap()

    /**
     * Apps that answer generic web links but are not browsers a person browses with
     * (system resolvers, the Google search app). Never treated as "unsupported browsers".
     */
    val browserExemptPackages = setOf(
        "android", "com.android.intentresolver", "com.google.android.gms",
        "com.google.android.googlequicksearchbox", "com.android.htmlviewer",
    )

    fun isSupportedBrowser(pkg: String): Boolean = pkg in browserUrlBarIds

    /** View-id fragments used by address bars across browsers. */
    val ADDRESS_BAR_ID_HINTS = listOf("url", "address", "omnibox", "location", "search_box", "searchbox", "addressbar", "toolbar_title")

    private val URL_LIKE = Regex(
        "^(https?://)?(([a-z0-9-]+\\.)+[a-z]{2,}|\\d{1,3}(\\.\\d{1,3}){3})(:\\d{1,5})?([/?#]\\S*)?$",
        RegexOption.IGNORE_CASE,
    )

    /** "example.com/path", "https://x.y", "10.0.2.2:8765/a" -> true; "search words" -> false. */
    fun looksLikeUrl(text: String): Boolean = ' ' !in text.trim() && URL_LIKE.matches(text.trim())

    /** Reddit's Android app. */
    val redditPackages = setOf("com.reddit.frontpage")

    /**
     * Big general-purpose sites. Page-text detection blocks the *page* on these but never
     * auto-adds the whole domain to the blocklist (one bad search result must not block Google).
     */
    val generalPurposeDomains = setOf(
        "google.com", "google.co.in", "bing.com", "duckduckgo.com", "yahoo.com", "yandex.com", "baidu.com",
        "brave.com", "ecosia.org", "startpage.com", "youtube.com", "reddit.com", "x.com", "twitter.com",
        "facebook.com", "instagram.com", "tumblr.com", "wikipedia.org", "wikimedia.org", "github.com",
        "medium.com", "quora.com", "pinterest.com", "imgur.com", "discord.com", "telegram.org", "t.me",
        "blogspot.com", "wordpress.com", "archive.org", "amazon.com", "amazon.in",
    )

    fun isGeneralPurpose(rootDomain: String): Boolean =
        rootDomain in generalPurposeDomains || rootDomain.startsWith("google.") || rootDomain.startsWith("bing.")

    /** Packages whose screens the Settings Tamper Guard watches. */
    val settingsPackages = setOf(
        "com.android.settings", "com.samsung.android.settings", "com.miui.securitycenter",
        "com.google.android.packageinstaller", "com.android.packageinstaller",
        "com.google.android.permissioncontroller", "com.android.permissioncontroller",
        "com.coloros.safecenter", "com.oplus.safecenter",
        "com.miui.packageinstaller", "com.miui.powerkeeper", "com.miui.permcenter",
    )

    val tamperKeywords = listOf(
        "force stop", "uninstall", "clear storage", "clear data", "deactivate", "device admin",
        "turn off", "use service", "stop service", "disable",
    )

    /** Confirmation dialogs that end protection outright (AOSP and MIUI wording). */
    val tamperDialogCues = listOf(
        "force stop?", "may misbehave", "stop app?", "uninstall this app", "want to uninstall", "uninstall app?",
        "clear app data", "delete app data", "clear all data", "data will be permanently deleted", "app's data will be deleted",
        "deactivate this device admin", "deactivate & uninstall", "deactivate and uninstall",
    )

    val dateTimeKeywords = listOf("automatic date", "set date", "set time", "date & time", "date and time")
}

/** A short-video feed that can be blocked inside an otherwise allowed app. */
data class FeedRule(
    val id: String,
    val title: String,
    val packageName: String,
    /** View ids whose presence means the feed is on screen. */
    val viewIds: List<String>,
    /** Fallback: selected tab / content description text that identifies the feed. */
    val selectedTextCues: List<String> = emptyList(),
)

object BuiltInFeeds {
    val all = listOf(
        FeedRule(
            "yt_shorts", "YouTube Shorts", "com.google.android.youtube",
            listOf(
                "com.google.android.youtube:id/reel_recycler",
                "com.google.android.youtube:id/reel_player_page_container",
                "com.google.android.youtube:id/reel_watch_player",
            ),
            listOf("Shorts"),
        ),
        FeedRule(
            "ig_reels", "Instagram Reels", "com.instagram.android",
            listOf(
                "com.instagram.android:id/clips_viewer_view_pager",
                "com.instagram.android:id/clips_viewer_container",
                "com.instagram.android:id/clips_video_container",
            ),
            listOf("Reels"),
        ),
        FeedRule("fb_reels", "Facebook Reels", "com.facebook.katana", emptyList(), listOf("Reels", "Watch")),
        FeedRule(
            "snap_spotlight", "Snapchat Spotlight", "com.snapchat.android",
            listOf("com.snapchat.android:id/spotlight_container"), listOf("Spotlight"),
        ),
        FeedRule(
            "x_video", "X video feed", "com.twitter.android",
            listOf("com.twitter.android:id/immersive_video_player", "com.twitter.android:id/video_player_view"),
        ),
        FeedRule("tiktok", "TikTok (whole feed)", "com.zhiliaoapp.musically", listOf("*")),
        FeedRule("tiktok_lite", "TikTok Lite", "com.zhiliaoapp.musically.go", listOf("*")),
    )

    fun byId(id: String) = all.firstOrNull { it.id == id }

    /** Custom feed rules are stored as `package|viewId`. */
    fun parseCustom(value: String): FeedRule? {
        val pkg = value.substringBefore('|').trim()
        val id = value.substringAfter('|', "").trim()
        if (pkg.isEmpty() || id.isEmpty()) return null
        val fullId = if (id.contains(":id/")) id else "$pkg:id/$id"
        return FeedRule("custom:$value", "Custom: $pkg", pkg, listOf(fullId))
    }
}

/** SafeSearch enforcement for search engines, implemented as a URL rewrite. */
/**
 * SafeSearch is always enforced (it can't be switched off in ShieldHero):
 *  - [enforcedUrl] rewrites search URLs seen in a browser's URL bar, replacing any
 *    attempt to turn it off (e.g. `safe=off`) with the strict value;
 *  - [dnsOverride] maps search hosts to the engines' own forced-SafeSearch servers
 *    when the DNS filter is running, which also covers browsers that hide the URL.
 */
object SafeSearch {
    /** Google's forcesafesearch.google.com and Bing's strict.bing.com, as documented by each engine. */
    const val GOOGLE_SAFE_IP = "216.239.38.120"
    const val BING_STRICT_IP = "204.79.197.220"

    private val GOOGLE_HOST = Regex("^(www\\.)?google\\.[a-z]{2,3}(\\.[a-z]{2})?$")

    fun enforcedUrl(url: String): String? {
        val host = DomainNormalizer.host(url) ?: return null
        val lower = url.lowercase()
        val (key, value) = when {
            GOOGLE_HOST.matches(host) && lower.contains("/search") -> "safe" to "active"
            (host == "bing.com" || host.endsWith(".bing.com")) && lower.contains("/search") -> "adlt" to "strict"
            (host == "duckduckgo.com" || host.endsWith(".duckduckgo.com")) && lower.contains("q=") -> "kp" to "1"
            host.endsWith("search.yahoo.com") -> "vm" to "r"
            host == "search.brave.com" && (lower.contains("/search") || lower.contains("/images") || lower.contains("/videos")) -> "safesearch" to "strict"
            else -> return null
        }
        val full = if (lower.startsWith("http")) url else "https://$url"
        val param = Regex("([?&])" + Regex.escape(key) + "=([^&#]*)", RegexOption.IGNORE_CASE)
        val found = param.findAll(full).toList()
        if (found.size == 1 && found[0].groupValues[2].equals(value, ignoreCase = true)) return null
        // Drop every existing value of the parameter (e.g. safe=off), then add the strict one.
        val stripped = param.replace(full) { if (it.groupValues[1] == "?") "?" else "" }
            .replace("?&", "?").trimEnd('?', '&')
        val sep = if (stripped.contains('?')) "&" else "?"
        return "$stripped$sep$key=$value"
    }

    /** IPv4 address to answer with for [host], or null to resolve normally. */
    fun dnsOverride(host: String): String? = when {
        GOOGLE_HOST.matches(host) -> GOOGLE_SAFE_IP
        host == "bing.com" || host == "www.bing.com" -> BING_STRICT_IP
        else -> null
    }
}

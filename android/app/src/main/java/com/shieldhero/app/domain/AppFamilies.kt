package com.shieldhero.app.domain

import com.shieldhero.app.domain.model.Rule

/**
 * Apps that are really "the same app": the official app, its lite version, third-party clients and
 * the website. A rule on any of them (blocklist or Scroll limit) covers all of them, and a scroll
 * limit is one shared daily allowance across all of them. Without this, a limited Instagram would
 * still be open as instagram.com in the browser, or as Instagram Lite.
 */
data class AppFamily(
    val id: String,
    val title: String,
    /** Known package names (official app, lite version, well-known third-party clients). */
    val packages: Set<String>,
    /** Lower-case words in an app's name that mark it as a version of this app (catches unknown mods). */
    val labelCues: List<String> = emptyList(),
    /** Apps whose name matches a cue but are something else (e.g. YouTube Music). */
    val excludedPackages: Set<String> = emptySet(),
    /** Websites, subdomains included. */
    val domains: List<String> = emptyList(),
    /** Subdomains that are a different service (music.youtube.com). */
    val excludedHosts: List<String> = emptyList(),
    /** URL paths of the website's messages, e.g. "/direct/" (for "messages don't count"). */
    val messagePaths: List<String> = emptyList(),
    /** The app's chats can be told apart from its feed on screen, so "messages don't count" is offered. */
    val messagesCanBeFree: Boolean = false,
)

object AppFamilies {
    const val INSTAGRAM = "com.instagram.android"

    val all = listOf(
        AppFamily(
            "instagram", "Instagram",
            packages = setOf(INSTAGRAM, "com.instagram.lite", "me.austinhuang.instagrabber"),
            labelCues = listOf("instagram", "instander", "aeroinsta", "honista", "barinsta"),
            domains = listOf("instagram.com", "instagr.am", "ig.me"),
            messagePaths = listOf("/direct/"),
            messagesCanBeFree = true,
        ),
        AppFamily(
            "youtube", "YouTube",
            packages = setOf(
                "com.google.android.youtube", "com.vanced.android.youtube", "app.revanced.android.youtube",
                "org.schabi.newpipe", "com.github.libretube", "com.google.android.apps.youtube.mango",
            ),
            labelCues = listOf("youtube", "newpipe", "libretube", "vanced"),
            excludedPackages = setOf(
                "com.google.android.apps.youtube.music", "com.google.android.apps.youtube.creator",
                "com.google.android.apps.youtube.kids", "app.revanced.android.apps.youtube.music",
            ),
            domains = listOf("youtube.com", "youtu.be"),
            excludedHosts = listOf("music.youtube.com", "studio.youtube.com"),
        ),
        AppFamily(
            "facebook", "Facebook",
            packages = setOf("com.facebook.katana", "com.facebook.lite"),
            labelCues = listOf("facebook"),
            domains = listOf("facebook.com", "fb.com", "fb.watch"),
        ),
        AppFamily(
            "tiktok", "TikTok",
            packages = setOf("com.zhiliaoapp.musically", "com.zhiliaoapp.musically.go", "com.ss.android.ugc.trill", "com.ss.android.ugc.aweme"),
            labelCues = listOf("tiktok"),
            domains = listOf("tiktok.com"),
        ),
        AppFamily(
            "snapchat", "Snapchat",
            packages = setOf("com.snapchat.android"),
            labelCues = listOf("snapchat"),
            domains = listOf("snapchat.com"),
        ),
        AppFamily(
            "x", "X (Twitter)",
            packages = setOf("com.twitter.android"),
            domains = listOf("x.com", "twitter.com"),
        ),
        AppFamily(
            "reddit", "Reddit",
            packages = setOf(
                "com.reddit.frontpage", "ml.docilealligator.infinityforreddit", "com.laurencedawson.reddit_sync",
                "me.ccrama.redditslide", "com.rubenmayayo.reddit", "com.andrewshu.android.reddit",
            ),
            labelCues = listOf("reddit"),
            domains = listOf("reddit.com", "redd.it"),
        ),
    )

    /** The family [pkg] belongs to, by package name or (for unknown clients) by its app name. */
    fun forPackage(pkg: String, label: String = ""): AppFamily? {
        all.firstOrNull { pkg in it.packages }?.let { return it }
        val l = label.lowercase()
        if (l.isBlank()) return null
        return all.firstOrNull { f -> pkg !in f.excludedPackages && f.labelCues.any { l.contains(it) } }
    }

    /** True when [pkg] is only recognised by its app name (its usage is then timed by ShieldHero itself). */
    fun isLabelOnlyMember(pkg: String, family: AppFamily): Boolean = pkg !in family.packages

    /** The family whose website [host] is (subdomains included). */
    fun forHost(host: String): AppFamily? {
        val h = host.lowercase().trimEnd('.').removePrefix("www.")
        return all.firstOrNull { f ->
            f.domains.any { d -> h == d || h.endsWith(".$d") } && f.excludedHosts.none { x -> h == x || h.endsWith(".$x") }
        }
    }

    /** Host of a URL as read from a browser's address bar (scheme optional). */
    fun hostOf(url: String): String? {
        val rest = url.trim().substringAfter("://", url.trim())
        val host = rest.substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@').substringBefore(':')
        return host.lowercase().takeIf { it.contains('.') }
    }

    /** Path of a URL ("/direct/inbox/"), or "/" when it has none. */
    fun pathOf(url: String): String {
        val rest = url.trim().substringAfter("://", url.trim())
        val slash = rest.indexOf('/')
        return if (slash < 0) "/" else rest.substring(slash).substringBefore('?').substringBefore('#')
    }

    fun isMessagesUrl(family: AppFamily, url: String): Boolean {
        val path = pathOf(url).lowercase()
        return family.messagePaths.any { path.startsWith(it) }
    }

    /**
     * The rule that applies to [family], taken from the rules of all its known packages:
     * an always-blocked one wins, otherwise the smallest limit. [ruleOf] looks up the active rule of a package.
     */
    fun ruleFor(family: AppFamily, ruleOf: (String) -> Rule?): Rule? =
        family.packages.mapNotNull(ruleOf).minWithOrNull(compareBy({ it.quotaMinutes != 0 }, { it.quotaMinutes }))
}

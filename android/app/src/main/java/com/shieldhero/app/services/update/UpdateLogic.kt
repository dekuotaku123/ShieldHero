package com.shieldhero.app.services.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A newer ShieldHero for Android that can be downloaded from GitHub Releases. */
@Serializable
data class AvailableUpdate(
    val version: String,
    val title: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
    val pageUrl: String,
)

/** Pure logic (no Android): reading the GitHub releases list and comparing versions. Unit-tested. */
object UpdateLogic {
    const val REPO = "dekuotaku123/ShieldHero"
    const val RELEASES_URL = "https://api.github.com/repos/$REPO/releases?per_page=30"

    /** Android releases are tagged v1.2.3; other tags in the repo (pc-v1.0.0 for Windows) are ignored. */
    private val ANDROID_TAG = Regex("""^v(\d+(?:\.\d+){0,3})$""")

    @Serializable
    private data class Release(
        @SerialName("tag_name") val tag: String = "",
        val name: String? = null,
        val body: String? = null,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        @SerialName("html_url") val htmlUrl: String = "",
        val assets: List<Asset> = emptyList(),
    )

    @Serializable
    private data class Asset(
        val name: String = "",
        val size: Long = 0,
        @SerialName("browser_download_url") val url: String = "",
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** "1.4.3" -> [1, 4, 3]; null if it is not a plain version number. */
    fun parseVersion(v: String): List<Int>? {
        val m = Regex("""^v?(\d+(?:\.\d+){0,3})""").find(v.trim()) ?: return null
        return m.groupValues[1].split('.').map { it.toIntOrNull() ?: return null }
    }

    /** Positive if [a] is newer than [b]. Missing parts count as 0 (1.4 == 1.4.0). */
    fun compare(a: String, b: String): Int {
        val x = parseVersion(a) ?: return -1
        val y = parseVersion(b) ?: return 1
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
    }

    /**
     * The newest published Android release with an APK attached, if it is newer than [current].
     * Drafts and pre-releases are skipped. Throws on malformed JSON.
     */
    fun newestUpdate(releasesJson: String, current: String): AvailableUpdate? {
        val releases = json.decodeFromString<List<Release>>(releasesJson)
        val best = releases
            .filter { !it.draft && !it.prerelease && ANDROID_TAG.matches(it.tag) }
            .mapNotNull { r ->
                val apk = r.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) && it.url.startsWith("https://") }
                    ?: return@mapNotNull null
                r to apk
            }
            .maxWithOrNull { a, b -> compare(a.first.tag, b.first.tag) }
            ?: return null
        val (release, apk) = best
        if (compare(release.tag, current) <= 0) return null
        return AvailableUpdate(
            version = release.tag.removePrefix("v"),
            title = release.name?.takeIf { it.isNotBlank() } ?: "ShieldHero ${release.tag.removePrefix("v")}",
            notes = (release.body ?: "").trim().take(2000),
            apkUrl = apk.url,
            apkSize = apk.size,
            pageUrl = release.htmlUrl,
        )
    }

    /** What the background worker does with a downloaded update. */
    enum class Step { INSTALL, WAIT, ASK }

    /**
     * Android 12 (API 31) and newer let an app update itself silently once it may install apps;
     * otherwise the user has to confirm. Installing restarts ShieldHero, so never while it is on screen.
     */
    fun nextStep(sdk: Int, installAllowed: Boolean, refusedBefore: Boolean, appOnScreen: Boolean): Step = when {
        sdk < 31 || !installAllowed || refusedBefore -> Step.ASK
        appOnScreen -> Step.WAIT
        else -> Step.INSTALL
    }

    /** Only GitHub hosts are ever contacted for the download (it redirects to its asset storage). */
    fun isTrustedDownloadHost(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return h == "github.com" || h == "objects.githubusercontent.com" || h == "release-assets.githubusercontent.com" ||
            h.endsWith(".githubusercontent.com")
    }

    fun encode(u: AvailableUpdate): String = json.encodeToString(AvailableUpdate.serializer(), u)
    fun decode(s: String): AvailableUpdate? = runCatching { json.decodeFromString(AvailableUpdate.serializer(), s) }.getOrNull()
}

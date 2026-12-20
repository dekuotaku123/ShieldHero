package com.shieldhero.app.services

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.shieldhero.app.container
import com.shieldhero.app.data.db.RuleEntity
import com.shieldhero.app.domain.ActivePolicy
import com.shieldhero.app.domain.AdultContentClassifier
import com.shieldhero.app.domain.model.ContentSensitivity
import com.shieldhero.app.domain.model.RuleType
import kotlinx.coroutines.launch
import com.shieldhero.app.domain.BuiltInLists
import com.shieldhero.app.domain.FeedRule
import com.shieldhero.app.domain.SafeSearch
import com.shieldhero.app.domain.model.BlockHit
import com.shieldhero.app.domain.model.BlockKind
import com.shieldhero.app.ui.overlay.BlockOverlayActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors

/**
 * Core on-device enforcement:
 *  - foreground app blocking (with optional daily quotas),
 *  - browser URL-bar scanning for domains / keywords (+ SafeSearch rewrite),
 *  - short-video feed detection via view ids,
 *  - Settings tamper guard while Strict Mode is active,
 *  - page-text classification in browsers, for explicit sites that no list knows about.
 * Content checks are debounced so scrolling does not burn battery.
 */
class ShieldAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var pendingCheck: Runnable? = null
    private var lastBlockKey = ""
    private var lastBlockAt = 0L
    private val lastUrl = HashMap<String, String>()
    private var lastSafeSearchUrl = ""

    // Page-text scanning state (main thread only).
    private var scanUrl = ""
    private var scanCount = 0
    private var lastScanAt = 0L
    @Volatile private var scanInFlight = false

    // Web escape state (main thread only): how many "back two pages" rounds ran for this browser.
    private var escapePkg = ""
    private var escapeRound = 0
    private var lastEscapeAt = 0L
    private var escapeBusyUntil = 0L
    private var redditBusyUntil = 0L
    private val urlSeenAt = HashMap<String, Long>()
    private val noUrlSince = HashMap<String, Long>()
    private val tamperCover by lazy { TamperCover(this) }
    private var tamperRound = 0
    private var tamperRoundAt = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        _running.value = true
        worker.execute { runCatching { applicationContext.container.installedApps.browserPackages() } } // warm the cache
    }

    override fun onUnbind(intent: Intent?): Boolean {
        // Switched off in Settings (or killed): alert as soon as the setting has settled.
        PermissionWatchdog.checkAsync(applicationContext, delayMs = 1_500)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        runCatching { tamperCover.hide() }
        PermissionWatchdog.checkAsync(applicationContext, delayMs = 1_500)
        _running.value = false
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return
        if (isSafeApp(pkg)) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                onForegroundApp(pkg)
                scheduleContentCheck(pkg, 120)
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SELECTED,
            -> scheduleContentCheck(pkg, CONTENT_DEBOUNCE_MS)
        }
    }

    private var safeRaw: Set<String>? = null
    private var safeParsed: List<com.shieldhero.app.domain.SafeApps.Entry> = emptyList()

    /** Active safe apps are exempt from every on-screen filter. */
    private fun isSafeApp(pkg: String): Boolean {
        val raw = applicationContext.container.engine.settings()?.safeApps ?: return false
        if (raw.isEmpty()) return false
        if (raw !== safeRaw) { safeRaw = raw; safeParsed = com.shieldhero.app.domain.SafeApps.parse(raw) }
        val now = System.currentTimeMillis()
        return safeParsed.any { it.packageName == pkg && it.isActive(now) }
    }

    // ---- App blocking ------------------------------------------------------------------------

    private fun onForegroundApp(pkg: String) {
        val c = applicationContext.container
        val now = System.currentTimeMillis()
        if (!c.engine.protectionActive(now)) return
        val policy = c.engine.policy(now) ?: return
        val rule = policy.appRule(pkg)
        if (rule != null) {
            val label = c.installedApps.label(pkg)
            if (rule.quotaMinutes > 0) {
                // Usage queries hit disk; run them off the main thread.
                worker.execute {
                    val hit = policy.checkApp(pkg, label) { c.usage.minutesToday(pkg) }
                    if (hit != null) handler.post { block(hit, GLOBAL_ACTION_HOME) }
                }
            } else {
                policy.checkApp(pkg, label) { 0 }?.let { block(it, GLOBAL_ACTION_HOME) }
            }
            return
        }
        // Browsers we can't read would silently bypass all website filtering.
        val settings = c.engine.settings()
        if (settings?.blockUnsupportedBrowsers == true && !BuiltInLists.isSupportedBrowser(pkg) && pkg in c.installedApps.browserPackages(now)) {
            block(
                BlockHit(BlockKind.APP, c.installedApps.label(pkg), "This browser can't be filtered. Use a supported browser such as Brave, Chrome or Firefox."),
                GLOBAL_ACTION_HOME,
            )
            return
        }
        // "Whole app" feed rules (e.g. TikTok) behave like app blocks.
        policy.feeds.firstOrNull { it.packageName == pkg && it.viewIds == listOf("*") }?.let {
            block(BlockHit(BlockKind.REEL, it.title, "Short-video feed blocked"), GLOBAL_ACTION_HOME)
        }
    }

    // ---- Content checks (debounced) ----------------------------------------------------------

    private fun scheduleContentCheck(pkg: String, delayMs: Long) {
        pendingCheck?.let { handler.removeCallbacks(it) }
        val r = Runnable { runCatching { contentCheck(pkg) } }
        pendingCheck = r
        handler.postDelayed(r, delayMs)
    }

    private fun contentCheck(pkg: String) {
        val c = applicationContext.container
        val engine = c.engine
        val settings = engine.settings() ?: return
        val now = System.currentTimeMillis()
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != pkg) return

        if (pkg in BuiltInLists.settingsPackages && settings.tamperGuard && now >= settings.unlockedUntil && now >= settingsGraceUntil &&
            // Guard while Strict Mode is on, or while protection and uninstall protection are both on.
            (engine.isStrictActive(now) || (settings.protectionActive(now) && Permissions.isAdminActive(this)))
        ) {
            checkTamper(root, settings.guardDateTime)
            return
        }

        if (!settings.protectionActive(now)) return
        val policy = engine.policy(now) ?: return

        val knownIds = BuiltInLists.browserUrlBarIds[pkg]
        if (knownIds != null || pkg in c.installedApps.browserPackages(now)) {
            // Known URL-bar ids first, then a generic address-bar search: browser updates rename views.
            val fresh = knownIds?.let { readUrl(root, it) } ?: findAddressBarUrl(root)
            if (fresh != null) { urlSeenAt[pkg] = now; noUrlSince.remove(pkg) }
            // Brave/Chrome hide the URL bar while scrolling: fall back to a URL read recently in this browser.
            val url = fresh ?: lastUrl[pkg]?.takeIf { now - (urlSeenAt[pkg] ?: 0L) < STALE_URL_MS }
            if (url != null) {
                val previous = lastUrl.put(pkg, url)
                val hit = policy.checkUrl(url)
                if (hit != null) {
                    escapeWeb(pkg, hit.copy(target = policy.rootDomain(url) ?: hit.target))
                } else {
                    if (policy.safeSearch && url != previous) enforceSafeSearch(pkg, url)
                    // Only scan when the URL was read just now, so page text is never attributed to a stale URL.
                    if (fresh != null) policy.contentScan?.let { maybeScanPage(pkg, root, url, policy, it, now) }
                }
            } else if (hasWebContent(root)) {
                // Web page on screen but its address can't be read: still scan the text...
                policy.contentScan?.let { maybeScanPage(pkg, root, "nourl:$pkg", policy, it, now) }
                // ...and treat the browser as unfilterable if that lasts more than a moment.
                if (settings.blockUnsupportedBrowsers) {
                    val since = noUrlSince.getOrPut(pkg) { now }
                    if (now - since >= NO_URL_GRACE_MS) {
                        // Restart the timer and look again: if the browser is somehow still on screen, block again.
                        noUrlSince[pkg] = now
                        scheduleContentCheck(pkg, NO_URL_GRACE_MS)
                        block(
                            BlockHit(BlockKind.APP, c.installedApps.label(pkg), "ShieldHero can't read this browser's address bar, so it can't be filtered. Use Brave, Chrome or Firefox."),
                            GLOBAL_ACTION_HOME,
                        )
                    } else {
                        scheduleContentCheck(pkg, NO_URL_GRACE_MS - (now - since) + 50)
                    }
                }
            }
            return
        }

        if (pkg in BuiltInLists.redditPackages && settings.redditNsfwGuard && checkRedditNsfw(root, now)) return

        policy.feeds.filter { it.packageName == pkg && it.viewIds != listOf("*") }.firstOrNull { isFeedVisible(root, it) }?.let { feed ->
            val key = "reel:${feed.id}"
            if (debounced(key, now)) return
            engine.record(BlockHit(BlockKind.REEL, feed.title, "Scrolled into ${feed.title}"), now)
            performGlobalAction(GLOBAL_ACTION_BACK)
            Toast.makeText(this, "${feed.title} is blocked", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Pages render progressively, so a URL is re-scanned a few times as content changes,
     * but at most every [SCAN_INTERVAL_MS] and [MAX_SCANS_PER_URL] times in total.
     */
    private fun maybeScanPage(pkg: String, root: AccessibilityNodeInfo, url: String, policy: ActivePolicy, sensitivity: ContentSensitivity, now: Long) {
        if (policy.isAllowlisted(url)) return
        val host = policy.rootDomain(url) ?: return
        if (url != scanUrl) { scanUrl = url; scanCount = 0; lastScanAt = 0L }
        if (scanInFlight || scanCount >= MAX_SCANS_PER_URL || now - lastScanAt < SCAN_INTERVAL_MS) return
        scanCount++
        lastScanAt = now
        scanInFlight = true
        worker.execute {
            try {
                val text = collectText(root, maxNodes = 3_000, maxChars = 60_000)
                val verdict = AdultContentClassifier.classify(text, sensitivity, policy.allowedKeywords)
                if (verdict.explicit) handler.post { onExplicitPage(pkg, url, host, verdict) }
            } catch (_: Exception) {
                // Nodes can go stale while the page changes; the next event retries.
            } finally {
                scanInFlight = false
            }
        }
    }

    private fun onExplicitPage(pkg: String, url: String, host: String, verdict: AdultContentClassifier.Verdict) {
        if (url != scanUrl) return // user already navigated away
        if (rootInActiveWindow?.packageName?.toString() != pkg) return // browser no longer in front; re-checked on return
        scanCount = MAX_SCANS_PER_URL
        val c = applicationContext.container
        val general = BuiltInLists.isGeneralPurpose(host)
        if (!general) {
            // Remember the site so it is blocked instantly next time (and by the DNS filter too).
            c.scope.launch {
                c.db.ruleDao().insert(RuleEntity(type = RuleType.DOMAIN, value = host, label = AUTO_LABEL))
            }
        }
        val terms = verdict.strongTerms.size
        escapeWeb(pkg, BlockHit(BlockKind.CONTENT, host, if (general) "This page's text looks explicit" else "Explicit text detected on this site ($terms explicit terms)"))
    }

    /**
     * Leaves a blocked page without dumping the user on the home screen:
     * go back two pages; if the page we land on is blocked too, the next content check calls
     * this again and we go back two more. After [MAX_ESCAPE_ROUNDS] rounds, or if the tab ran
     * out of history and the browser closed, open a safe page in the same browser.
     */
    private fun escapeWeb(pkg: String, hit: BlockHit) {
        val now = System.currentTimeMillis()
        if (now < escapeBusyUntil) return // our own back presses are still settling
        val c = applicationContext.container
        if (!debounced("${hit.kind}:${hit.target}", now)) c.engine.record(hit, now)

        escapeRound = if (pkg == escapePkg && now - lastEscapeAt < ESCAPE_WINDOW_MS) escapeRound + 1 else 1
        escapePkg = pkg
        lastEscapeAt = now
        lastUrl.remove(pkg)
        scanUrl = ""

        if (escapeRound > MAX_ESCAPE_ROUNDS) {
            openSafePage(pkg)
            escapeRound = 0
            escapeBusyUntil = now + ESCAPE_SETTLE_MS
            handler.postDelayed({ showWebBlock(hit) }, ESCAPE_SETTLE_MS)
            return
        }
        escapeBusyUntil = now + ESCAPE_SETTLE_MS
        performGlobalAction(GLOBAL_ACTION_BACK)
        handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_BACK) }, BACK_GAP_MS)
        handler.postDelayed({
            val front = rootInActiveWindow?.packageName?.toString()
            if (front != pkg) {
                // Tab had no more history and the browser closed: don't strand the user on home.
                openSafePage(pkg)
                escapeRound = 0
                handler.postDelayed({ showWebBlock(hit) }, 900)
                return@postDelayed
            }
            val policy = c.engine.policy()
            val url = rootInActiveWindow?.let { r -> BuiltInLists.browserUrlBarIds[pkg]?.let { readUrl(r, it) } ?: findAddressBarUrl(r) }
            if (policy != null && url != null && policy.checkUrl(url) != null) {
                escapeWeb(pkg, policy.checkUrl(url)!!.copy(target = policy.rootDomain(url) ?: url)) // still blocked: two more
            } else {
                showWebBlock(hit)
                // Page text of where we landed is scanned by the normal content check.
            }
        }, ESCAPE_SETTLE_MS)
    }

    private fun openSafePage(pkg: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SAFE_URL)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SAFE_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    private fun showWebBlock(hit: BlockHit) {
        startActivity(BlockOverlayActivity.intent(this, hit, web = true))
    }

    /**
     * Reddit marks NSFW posts with a short "NSFW" tag and gates 18+ communities behind a
     * "mature content" screen. In a scrolling feed we scroll past the post; on a post,
     * video player or gate (nothing to scroll) we go back. Returns true if it acted.
     */
    private fun checkRedditNsfw(root: AccessibilityNodeInfo, now: Long): Boolean {
        if (now < redditBusyUntil) return false
        val tagged = REDDIT_NSFW_CUES.flatMap { cue -> root.findAccessibilityNodeInfosByText(cue) }
            .firstOrNull { n -> n.isVisibleToUser && !n.isEditable && isNsfwMarker(n) } ?: return false
        redditBusyUntil = now + 700
        val c = applicationContext.container
        if (!debounced("reddit:nsfw", now)) {
            c.engine.record(BlockHit(BlockKind.CONTENT, "Reddit", "NSFW post skipped"), now)
            Toast.makeText(this, "NSFW post hidden", Toast.LENGTH_SHORT).show()
        }
        var p: AccessibilityNodeInfo? = tagged.parent
        while (p != null && !p.isScrollable) p = p.parent
        val scrolled = p?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true
        if (!scrolled) performGlobalAction(GLOBAL_ACTION_BACK)
        return true
    }

    private fun isNsfwMarker(n: AccessibilityNodeInfo): Boolean {
        val text = n.text?.toString()?.trim().orEmpty()
        val desc = n.contentDescription?.toString()?.trim().orEmpty()
        fun tag(s: String) = s.equals("nsfw", true) || (s.length <= 40 && Regex("(?i)\\bnsfw\\b").containsMatchIn(s))
        fun gate(s: String) = s.length <= 200 && Regex("(?i)(18\\+|over 18|mature content|adult content)").containsMatchIn(s) &&
            Regex("(?i)(communit|view|content|post)").containsMatchIn(s)
        return tag(text) || tag(desc) || gate(text) || gate(desc) || Regex("(?i)\\bnsfw\\b").containsMatchIn(desc)
    }

    /** True when a web page (WebView / Chromium / Gecko content) is on screen. */
    private fun hasWebContent(root: AccessibilityNodeInfo): Boolean {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 400) {
            val n = stack.removeLast()
            visited++
            if (n.className?.toString() == "android.webkit.WebView" && n.isVisibleToUser) return true
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.addLast(it) }
        }
        return false
    }

    /**
     * Generic address bar: a text field outside the page whose view id looks like a URL bar,
     * or an edit field whose text is a web address. Doesn't descend into web content.
     */
    private fun findAddressBarUrl(root: AccessibilityNodeInfo): String? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        var visited = 0
        var fallback: String? = null
        while (queue.isNotEmpty() && visited < 400) {
            val n = queue.removeFirst()
            visited++
            val cls = n.className?.toString().orEmpty()
            if (cls == "android.webkit.WebView") continue
            val text = n.text?.toString()?.trim()
            if (!text.isNullOrEmpty() && text.length < 2048 && BuiltInLists.looksLikeUrl(text)) {
                val id = n.viewIdResourceName?.substringAfter(":id/")?.lowercase().orEmpty()
                if (BuiltInLists.ADDRESS_BAR_ID_HINTS.any { it in id }) return text
                if (fallback == null && (n.isEditable || cls.endsWith("EditText"))) fallback = text
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.addLast(it) }
        }
        return fallback
    }

    private fun readUrl(root: AccessibilityNodeInfo, ids: List<String>): String? {
        for (id in ids) {
            val node = root.findAccessibilityNodeInfosByViewId(id).firstOrNull() ?: continue
            val text = node.text?.toString()?.trim()
            if (!text.isNullOrEmpty()) return text
        }
        return null
    }

    private fun isFeedVisible(root: AccessibilityNodeInfo, feed: FeedRule): Boolean {
        if (feed.viewIds.any { id -> root.findAccessibilityNodeInfosByViewId(id).any { it.isVisibleToUser } }) return true
        return feed.selectedTextCues.any { cue ->
            root.findAccessibilityNodeInfosByText(cue).any { n ->
                n.isSelected && n.isVisibleToUser &&
                    (n.text?.toString().equals(cue, true) || n.contentDescription?.toString().equals(cue, true))
            }
        }
    }

    private fun enforceSafeSearch(pkg: String, url: String) {
        val enforced = SafeSearch.enforcedUrl(url) ?: return
        if (enforced == lastSafeSearchUrl) return
        lastSafeSearchUrl = enforced
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(enforced)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun checkTamper(root: AccessibilityNodeInfo, guardDateTime: Boolean) {
        if (isTamperScreen(root, guardDateTime)) onTamper()
    }

    /** A Settings screen that could switch ShieldHero off: its App info, accessibility toggle, admin page... */
    private fun isTamperScreen(root: AccessibilityNodeInfo, guardDateTime: Boolean): Boolean {
        val text = collectText(root).lowercase()
        val appName = getString(com.shieldhero.app.R.string.app_name).lowercase()
        val ownToggle = listOf("use $appName", "$appName shortcut") // accessibility page on Android 12+ / MIUI 13+
        return (text.contains(appName) && (BuiltInLists.tamperKeywords.any { text.contains(it) } || ownToggle.any { text.contains(it) })) ||
            (guardDateTime && BuiltInLists.dateTimeKeywords.any { text.contains(it) })
    }

    /**
     * Covers the screen at once so nothing can be tapped, then backs out to the previous screen.
     * If the protected screen is still there, backs out again; after that, goes home.
     * No activity launch is needed, so MIUI's background-start restrictions don't get in the way.
     */
    private fun onTamper() {
        val now = System.currentTimeMillis()
        val hit = BlockHit(BlockKind.SETTINGS_TAMPER, "Settings", "ShieldHero protects this screen")
        if (!debounced("${hit.kind}:${hit.target}", now)) applicationContext.container.engine.record(hit, now)
        val covered = tamperCover.show("This setting would switch off your protection, so it is locked.\nTo change it, unlock in the ShieldHero app first.")
        if (!covered) {
            // No overlay possible: fall back to the block screen.
            block(hit, GLOBAL_ACTION_BACK, alsoHome = true)
            return
        }
        tamperRound = if (now - tamperRoundAt < TAMPER_ROUND_WINDOW_MS) tamperRound + 1 else 0
        tamperRoundAt = now
        performGlobalAction(if (tamperRound >= MAX_TAMPER_BACKS) GLOBAL_ACTION_HOME else GLOBAL_ACTION_BACK)
        // Re-check once the previous screen has settled; the cover stays up meanwhile.
        handler.postDelayed({ runCatching { recheckTamper() } }, TAMPER_RECHECK_MS)
    }

    private fun recheckTamper() {
        val settings = applicationContext.container.engine.settings() ?: return
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString() ?: return
        if (pkg !in BuiltInLists.settingsPackages) { tamperCover.hide(); return }
        if (isTamperScreen(root, settings.guardDateTime)) onTamper() else tamperCover.hide()
    }

    private fun collectText(root: AccessibilityNodeInfo, maxNodes: Int = 600, maxChars: Int = 20_000): String {
        val sb = StringBuilder()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < maxNodes && sb.length < maxChars) {
            val n = stack.removeLast()
            visited++
            n.text?.let { sb.append(it).append('\n') }
            n.contentDescription?.let { sb.append(it).append('\n') }
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.addLast(it) }
        }
        return sb.toString()
    }

    // ---- Blocking ------------------------------------------------------------------------------

    private fun debounced(key: String, now: Long): Boolean {
        if (key == lastBlockKey && now - lastBlockAt < 2_000) return true
        lastBlockKey = key
        lastBlockAt = now
        return false
    }

    private fun block(hit: BlockHit, globalAction: Int, alsoHome: Boolean = false) {
        val now = System.currentTimeMillis()
        if (debounced("${hit.kind}:${hit.target}", now)) return
        applicationContext.container.engine.record(hit, now)
        performGlobalAction(globalAction)
        if (alsoHome) handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_HOME) }, 150)
        startActivity(BlockOverlayActivity.intent(this, hit))
    }

    companion object {
        private const val CONTENT_DEBOUNCE_MS = 350L
        private const val SCAN_INTERVAL_MS = 2_000L
        private const val MAX_SCANS_PER_URL = 6
        private const val MAX_ESCAPE_ROUNDS = 2
        private const val ESCAPE_WINDOW_MS = 12_000L
        private const val ESCAPE_SETTLE_MS = 1_500L
        private const val BACK_GAP_MS = 350L
        private const val SAFE_URL = "https://www.google.com/"
        private const val STALE_URL_MS = 10 * 60_000L
        private const val NO_URL_GRACE_MS = 3_000L
        private const val TAMPER_RECHECK_MS = 700L
        private const val TAMPER_ROUND_WINDOW_MS = 4_000L
        private const val MAX_TAMPER_BACKS = 2
        private val REDDIT_NSFW_CUES = listOf("NSFW", "18+", "Mature content", "over 18")
        const val AUTO_LABEL = "Auto-detected: explicit page text"
        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running

        /** Set when ShieldHero itself opens a system screen (e.g. Xiaomi Autostart) so the tamper guard lets it through briefly. */
        @Volatile var settingsGraceUntil = 0L
    }
}

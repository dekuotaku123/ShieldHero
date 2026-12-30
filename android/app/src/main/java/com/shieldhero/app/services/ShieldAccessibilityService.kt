package com.shieldhero.app.services

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import com.shieldhero.app.container
import com.shieldhero.app.data.db.RuleEntity
import com.shieldhero.app.domain.ActivePolicy
import com.shieldhero.app.domain.AppFamilies
import com.shieldhero.app.data.prefs.AppSettings
import com.shieldhero.app.domain.model.Rule
import com.shieldhero.app.domain.AdultContentClassifier
import com.shieldhero.app.domain.model.ContentSensitivity
import com.shieldhero.app.domain.model.RuleType
import kotlinx.coroutines.launch
import com.shieldhero.app.domain.BuiltInLists
import com.shieldhero.app.domain.FeedRule
import com.shieldhero.app.domain.DomainNormalizer
import com.shieldhero.app.domain.RedditGuard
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
    // Settings screens are read here, never on the main thread: Settings can take hundreds of ms
    // to answer while it opens a page, and the main thread must stay free to draw the cover.
    private val guardWorker = Executors.newSingleThreadExecutor()
    @Volatile private var settingsCheckQueued = false
    @Volatile private var frontPkg: String? = null
    private var preCoverUntil = 0L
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
    // Reddit NSFW guard (main thread only): recent scroll-skips, and a tap on an NSFW-tagged item.
    private var redditSkipAt = 0L
    private var redditSkipCount = 0
    private var redditSkipSig = ""
    private var redditTapAt = 0L
    // Where Reddit's search box was seen showing its "Search ..." placeholder.
    private var redditSearchBox: Rect? = null
    // Reddit's own Safe search / mature-content switches: when each was last put back, and how often lately.
    private val redditSwitchAt = HashMap<String, Long>()
    private var redditSwitchFlips = 0
    private var redditSwitchFlipsSince = 0L
    // Search's Safe Search menu: when it was opened by us, and how often lately.
    private var redditSafeMenuAt = 0L
    private var redditSafeTries = 0
    private var redditSafeTriesSince = 0L
    private val urlSeenAt = HashMap<String, Long>()
    private val noUrlSince = HashMap<String, Long>()
    private val tamperCover by lazy { TamperCover(this) }
    private val tileShield by lazy { TileShield(this) { ultraSaverGuarded(System.currentTimeMillis()) } }
    private var tamperRound = 0
    private var tamperRoundAt = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        _running.value = true
        worker.execute { runCatching { applicationContext.container.installedApps.browserPackages() } } // warm the cache
        applicationContext.container.clones.startWatching()
        // Back on after a payment: the app opened meanwhile sent its events before this service ran.
        handler.postDelayed({
            val pkg = rootInActiveWindow?.packageName?.toString() ?: return@postDelayed
            if (pkg == packageName || isSafeApp(pkg) || pkg in PaymentPause.packages(this)) return@postDelayed
            if (pkg != SYSTEM_UI) frontPkg = pkg
            onForegroundApp(pkg)
            scheduleContentCheck(pkg, 0)
            if (pkg in BuiltInLists.settingsPackages) startSettingsWatch()
        }, 300)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        // Switched off in Settings (or killed): alert as soon as the setting has settled.
        PermissionWatchdog.checkAsync(applicationContext, delayMs = 1_500)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        runCatching { tamperCover.hide() }
        runCatching { tileShield.hideAll() }
        handler.removeCallbacksAndMessages(null)
        PermissionWatchdog.checkAsync(applicationContext, delayMs = 1_500)
        _running.value = false
        worker.shutdownNow()
        guardWorker.shutdownNow()
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pauseForPayment(pkg)) return
        if (isSafeApp(pkg)) return
        if (pkg == SYSTEM_UI && event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            isUserSwitcher(event) && guardActive(System.currentTimeMillis())
        ) { onTamper(); return }
        // Quick settings / Control Center: keep the extreme battery saver tile covered while it is on screen.
        if (pkg in TileShield.SHADE_PACKAGES && event.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED &&
            applicationContext.container.engine.settings()?.blockUltraSaver == true
        ) tileShield.requestScan()
        // A tap that still got through, or a SystemUI dialog for the extreme battery saver: back out.
        if (pkg in TileShield.SHADE_PACKAGES && (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED || event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) &&
            isUltraSaverEvent(event) && ultraSaverGuarded(System.currentTimeMillis())
        ) { onTamper(); return }
        // Settings screens are checked at once (a protected toggle must be covered before it can be tapped).
        val settingsApp = pkg in BuiltInLists.settingsPackages
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (!settingsApp && pkg != SYSTEM_UI) restoreLostPermissions()
                // Remember which Settings screen is open, from the event alone (no extra queries).
                if (settingsApp) settingsScreenInfo = ((event.className ?: "").toString() + " " + event.text.joinToString(" ")).lowercase()
                if (pkg != SYSTEM_UI) frontPkg = pkg
                onForegroundApp(pkg)
                scheduleContentCheck(pkg, if (settingsApp) 0 else 120)
                if (settingsApp) startSettingsWatch()
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> if (settingsApp) {
                // Tapping the extreme battery saver row or switch: back out before it can be confirmed.
                if (isUltraSaverEvent(event) && ultraSaverGuarded(System.currentTimeMillis())) onTamper()
                else runCatching { onSettingsClick(event) }
            } else if (pkg in BuiltInLists.redditPackages) {
                runCatching { onRedditClick(pkg, event) }
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SELECTED,
            -> {
                scheduleContentCheck(pkg, if (settingsApp) SETTINGS_DEBOUNCE_MS else CONTENT_DEBOUNCE_MS)
                if (settingsApp) startSettingsWatch()
            }
        }
    }

    /** A payment app opened: switch this service off until it is left. Not for one the user blocked or limited. */
    private fun pauseForPayment(pkg: String): Boolean {
        if (!PaymentPause.canPause(this) || pkg !in PaymentPause.packages(this)) return false
        val c = applicationContext.container
        val now = System.currentTimeMillis()
        if (c.engine.protectionActive(now) && c.engine.policy(now)?.appRuleFor(pkg, c.installedApps.label(pkg)) != null) return false
        return PaymentPause.begin(this, pkg)
    }

    private var safeRaw: Set<String>? = null
    private var safeParsed: List<com.shieldhero.app.domain.SafeApps.Entry> = emptyList()

    /** Active safe apps are exempt from every on-screen filter, except a block or limit on the app itself. */
    private fun isSafeApp(pkg: String): Boolean = isSafeListed(pkg) {
        val c = applicationContext.container
        c.engine.policy()?.appRuleFor(pkg, c.installedApps.label(pkg)) != null
    }

    private fun isSafeListed(pkg: String, hasAppRule: () -> Boolean = { false }): Boolean {
        val raw = applicationContext.container.engine.settings()?.safeApps ?: return false
        if (raw.isEmpty()) return false
        if (raw !== safeRaw) { safeRaw = raw; safeParsed = com.shieldhero.app.domain.SafeApps.parse(raw) }
        return com.shieldhero.app.domain.SafeApps.isExempt(safeParsed, pkg, System.currentTimeMillis(), hasAppRule)
    }

    // ---- App blocking ------------------------------------------------------------------------

    private fun onForegroundApp(pkg: String) {
        val c = applicationContext.container
        val now = System.currentTimeMillis()
        if (!c.engine.protectionActive(now)) return
        val policy = c.engine.policy(now) ?: return
        // A browser with a copy in another profile (Dual apps, work profile, ...): that copy skips the DNS
        // filter, so the browser is blocked in every copy until the copy is removed. (A browser on the Safe apps
        // list never reaches this point; Safe apps also skip the DNS filter by design.)
        val browserLike = pkg in c.installedApps.browserPackages(now) || pkg in com.shieldhero.app.domain.CloneRules.knownBrowsers || BuiltInLists.isSupportedBrowser(pkg)
        c.clones.clonedBrowser(pkg, browserLike, now)?.let { clone ->
            val label = c.installedApps.label(pkg).takeIf { it != pkg } ?: clone.label
            block(BlockHit(BlockKind.APP, label, com.shieldhero.app.domain.CloneRules.blockMessage(label)), GLOBAL_ACTION_HOME)
            return
        }
        val settingsNow = c.engine.settings() ?: return
        appTarget(pkg, policy, settingsNow)?.let { t ->
            if (t.messagesFree) {
                // The window may not show yet whether a chat or the feed opened: decide on the next look.
                if (limitUsedUp(t, now)) scheduleContentCheck(pkg, CHAT_DECIDE_MS) else startLimitWatch(t)
            } else {
                enforceTarget(t, now) { false }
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

    /**
     * What a blocklist or Scroll limit rule applies to on screen: an app (or another version of it,
     * like Instagram Lite), or its website in a browser ([browserPkg] set).
     *  - [selfTimed]: ShieldHero times it itself, because the system's per-app count can't (website,
     *    or a client only recognised by name).
     *  - [messagesFree]: the limit only counts feed time; chats stay open when it runs out. Chat time in the
     *    app is timed by ShieldHero and taken off the system's count.
     */
    private data class LimitTarget(
        val rule: Rule,
        val label: String,
        val messagesFree: Boolean,
        val selfTimed: Boolean,
        val browserPkg: String? = null,
        val onChatsUrl: Boolean = false,
    ) {
        val web: Boolean get() = browserPkg != null
        val key: String get() = rule.value
    }

    private fun appTarget(pkg: String, policy: ActivePolicy, settings: AppSettings): LimitTarget? {
        val label = applicationContext.container.installedApps.label(pkg)
        val rule = policy.appRuleFor(pkg, label) ?: return null
        val family = AppFamilies.forPackage(pkg, label)
        val messagesFree = rule.quotaMinutes > 0 && family?.messagesCanBeFree == true && rule.value in settings.messagesFreeLimits
        val viaName = rule.value != pkg && family != null && AppFamilies.isLabelOnlyMember(pkg, family)
        val name = if (rule.value == pkg) label else family?.title ?: label
        return LimitTarget(rule, name, messagesFree, selfTimed = viaName)
    }

    private fun webTarget(browserPkg: String, url: String, policy: ActivePolicy, settings: AppSettings): LimitTarget? {
        val host = AppFamilies.hostOf(url) ?: return null
        val (family, rule) = policy.ruleForHost(host) ?: return null
        val messagesFree = rule.quotaMinutes > 0 && family.messagesCanBeFree && rule.value in settings.messagesFreeLimits
        return LimitTarget(
            rule, family.title, messagesFree, selfTimed = true, browserPkg = browserPkg,
            onChatsUrl = messagesFree && AppFamilies.isMessagesUrl(family, url),
        )
    }

    /**
     * Blocks [t] right away when it is on the blocklist, or when its scroll limit is used up today
     * (chats excepted for a "messages don't count" limit). Called on every app switch *and* every
     * content check (scrolling, typing...), so a blocked app that slipped open, e.g. by tapping its
     * icon again and again, is closed within a moment. With time left, it starts the limit watch.
     * Returns true when it blocked.
     */
    private fun enforceTarget(t: LimitTarget, now: Long, onChats: () -> Boolean): Boolean {
        if (t.rule.quotaMinutes > 0) {
            if (!limitUsedUp(t, now)) { startLimitWatch(t); return false }
            if (t.messagesFree && (t.onChatsUrl || onChats())) { startLimitWatch(t); return false }
            if (t.messagesFree && now < chatsGraceUntil) {
                // "Open chats" was just tapped on the block screen: give the app a moment to get there.
                scheduleContentCheck(frontPkg.orEmpty(), chatsGraceUntil - now + 50)
                return false
            }
        }
        blockTarget(t)
        return true
    }

    private fun blockTarget(t: LimitTarget) {
        val limited = t.rule.quotaMinutes > 0
        val detail = when {
            limited && t.messagesFree -> "Daily limit of ${t.rule.quotaMinutes} min reached · chats still open"
            limited -> "Daily limit of ${t.rule.quotaMinutes} min reached"
            t.web -> "${t.label} is on your blocklist, so its website is blocked too"
            else -> t.label
        }
        val hit = BlockHit(BlockKind.APP, t.label, detail)
        val browser = t.browserPkg
        if (browser != null) escapeWeb(browser, hit)
        else block(hit, GLOBAL_ACTION_HOME, chatsPkg = if (t.messagesFree) AppFamilies.INSTAGRAM else null)
    }

    /**
     * True when Instagram shows a chat or the chat list (and no feed or reels). Unsure means false,
     * so a screen that can't be recognised counts as feed time.
     */
    private fun isOnChats(pkg: String, root: AccessibilityNodeInfo?): Boolean {
        if (pkg != AppFamilies.INSTAGRAM || root == null) return false
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        var chat = false
        while (stack.isNotEmpty()) {
            if (visited >= CHAT_MAX_NODES) return false // not fully read: a feed may be further on
            val n = stack.removeLast()
            visited++
            if (n.isVisibleToUser) {
                val id = n.viewIdResourceName?.substringAfter(":id/")?.lowercase().orEmpty()
                if (id.isNotEmpty()) {
                    if (BuiltInLists.instagramFeedIdHints.any { id.contains(it) }) return false
                    if (BuiltInLists.instagramChatIdHints.any { id.contains(it) }) chat = true
                }
                if (n.isEditable) {
                    val hint = (n.hintText ?: n.text)?.toString()?.trim()?.lowercase().orEmpty()
                    if (hint.startsWith("message")) chat = true
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.addLast(it) }
        }
        return chat
    }

    // Limits used up today, by rule: the limit, whether chats were free, and the next local midnight.
    private data class UsedUp(val quotaMinutes: Int, val messagesFree: Boolean, val until: Long)
    private val usedUp = java.util.concurrent.ConcurrentHashMap<String, UsedUp>()

    private fun limitUsedUp(t: LimitTarget, now: Long): Boolean {
        val u = usedUp[t.key] ?: return false
        // A changed limit (raised behind the unlock, or lowered) is looked up again.
        return u.quotaMinutes == t.rule.quotaMinutes && u.messagesFree == t.messagesFree && now < u.until
    }

    private fun markLimitUsedUp(t: LimitTarget, now: Long) {
        val zone = java.time.ZoneId.systemDefault()
        val midnight = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        usedUp[t.key] = UsedUp(t.rule.quotaMinutes, t.messagesFree, midnight)
    }

    private val timeLeftShownAt = HashMap<String, Long>()
    private val lowTimeWarnedAt = HashMap<String, Long>()

    /** On opening something with a scroll limit: "23 min left today" (at most once a minute per limit). */
    private fun announceTimeLeft(t: LimitTarget, minutesLeft: Int) {
        val now = System.currentTimeMillis()
        if (now - (timeLeftShownAt[t.key] ?: 0L) < 60_000L) return
        timeLeftShownAt[t.key] = now
        val time = if (minutesLeft <= 1) "less than a minute" else "$minutesLeft min"
        val text = if (t.messagesFree) "${t.label}: $time of feed left today. Chats don't count." else "${t.label}: $time left today"
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private fun warnLowTime(t: LimitTarget, minutesLeft: Int, now: Long) {
        if (minutesLeft > LOW_TIME_MIN || now - (lowTimeWarnedAt[t.key] ?: 0L) < 30 * 60_000L) return
        lowTimeWarnedAt[t.key] = now
        Toast.makeText(this, "${t.label}: $minutesLeft min left today", Toast.LENGTH_LONG).show()
    }

    // ---- Permissions that were switched off ------------------------------------------------------

    private var permCheckAt = 0L
    private var permReopenAt = 0L

    /**
     * Android doesn't let an app switch a permission back on itself. So when one ShieldHero had
     * (display over other apps, usage access, notifications, ...) is off, its switch is opened again
     * every time Settings is left, until it is back on.
     */
    private fun restoreLostPermissions() {
        val now = SystemClock.uptimeMillis()
        if (now - permCheckAt < PERM_CHECK_MS) return
        permCheckAt = now
        val ctx = applicationContext
        if (ctx.container.engine.settings()?.protectionEnabled != true) return
        worker.execute {
            val lost = runCatching { PermissionWatchdog.missing(ctx) }.getOrDefault(emptyList())
                .firstOrNull { it != SetupItem.ACCESSIBILITY && it != SetupItem.AUTOSTART } ?: return@execute
            val intent = runCatching { Permissions.settingsIntent(ctx, lost) }.getOrNull() ?: return@execute
            handler.post {
                if (SystemClock.uptimeMillis() - permReopenAt < PERM_REOPEN_MS) return@post
                if (frontPkg in BuiltInLists.settingsPackages) return@post // already in Settings, maybe fixing it
                permReopenAt = SystemClock.uptimeMillis()
                runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                Toast.makeText(this, "ShieldHero needs \"${lost.title}\" back on", Toast.LENGTH_LONG).show()
            }
        }
    }

    // ---- Daily time limits -------------------------------------------------------------------

    private var watchKey: String? = null
    private var lastTickAt = 0L

    /**
     * While something with a scroll limit is on screen, look again every [LIMIT_TICK_MS]: time
     * ShieldHero measures itself (website, chats, unknown clients) is added up, and
     * the thing is blocked the moment the shared allowance runs out, not only when it is next opened.
     * Stops when it leaves the screen or the screen turns off; the next event starts it again.
     */
    private val limitWatch = object : Runnable {
        override fun run() {
            val key = watchKey ?: return
            val nowEl = SystemClock.elapsedRealtime()
            val elapsed = (nowEl - lastTickAt).coerceIn(0L, 2 * LIMIT_TICK_MS)
            lastTickAt = nowEl
            val now = System.currentTimeMillis()
            val interactive = (getSystemService(POWER_SERVICE) as android.os.PowerManager).isInteractive
            val front = if (interactive) frontTarget(now) else null
            if (front == null) { watchKey = null; return }
            val (t, counting) = front
            if (t.key != key) { watchKey = null; startLimitWatch(t); return }
            val kind = when {
                t.selfTimed -> if (counting) UsageTracker.Timed.EXTRA else null
                t.messagesFree -> if (counting) UsageTracker.Timed.FEED else UsageTracker.Timed.CHAT
                else -> UsageTracker.Timed.APP // counts only if the system's own count is lower or missing
            }
            if (kind != null) {
                val usage = applicationContext.container.usage
                worker.execute { runCatching { usage.addTimedMs(kind, key, elapsed, now) } }
            }
            checkLimit(t, now, announce = false)
            handler.postDelayed(this, LIMIT_TICK_MS)
        }
    }

    private fun startLimitWatch(t: LimitTarget) {
        if (t.rule.quotaMinutes <= 0 || watchKey == t.key) return
        handler.removeCallbacks(limitWatch)
        watchKey = t.key
        lastTickAt = SystemClock.elapsedRealtime()
        checkLimit(t, System.currentTimeMillis(), announce = true)
        handler.postDelayed(limitWatch, LIMIT_TICK_MS)
    }

    /** Looks up today's use of [t]'s allowance (off the main thread); when it is used up, blocks what is on screen. */
    private fun checkLimit(t: LimitTarget, now: Long, announce: Boolean) {
        val usage = applicationContext.container.usage
        worker.execute {
            val used = runCatching { usage.limitMinutesToday(t.key, t.messagesFree, now, maxAgeMs = if (announce) 0L else 12_000L) }.getOrNull() ?: return@execute
            val left = t.rule.quotaMinutes - used
            if (left <= 0) {
                markLimitUsedUp(t, now)
                handler.post { scheduleContentCheck(frontPkg.orEmpty(), 0) } // the content check blocks it
            } else {
                handler.post { if (announce) announceTimeLeft(t, left) else warnLowTime(t, left, now) }
            }
        }
    }

    /** The limited (or blocked) app or website in the focused window, and whether its time counts now (not a chat). */
    private fun frontTarget(now: Long): Pair<LimitTarget, Boolean>? {
        val c = applicationContext.container
        val settings = c.engine.settings() ?: return null
        if (!settings.protectionActive(now)) return null
        val policy = c.engine.policy(now) ?: return null
        val root = rootInActiveWindow ?: return null
        val pkg = root.packageName?.toString() ?: return null
        if (pkg == packageName || isSafeApp(pkg)) return null
        val knownIds = BuiltInLists.browserUrlBarIds[pkg]
        if (knownIds != null || pkg in c.installedApps.browserPackages(now)) {
            val url = (knownIds?.let { readUrl(root, it) } ?: findAddressBarUrl(root))
                ?: lastUrl[pkg]?.takeIf { now - (urlSeenAt[pkg] ?: 0L) < STALE_URL_MS } ?: return null
            val t = webTarget(pkg, url, policy, settings) ?: return null
            return t to !t.onChatsUrl
        }
        val t = appTarget(pkg, policy, settings) ?: return null
        return t to !(t.messagesFree && isOnChats(pkg, root))
    }

    // ---- Content checks (debounced) ----------------------------------------------------------

    /**
     * Schedules a check of whatever window is in front when it runs. Throttled, not debounced:
     * a stream of events (status bar, keyboard, animations) can never push a pending check back,
     * it only ever moves it earlier.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun scheduleContentCheck(pkg: String, delayMs: Long) {
        val at = SystemClock.uptimeMillis() + delayMs
        if (pendingCheck != null && pendingAt <= at) return
        pendingCheck?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            pendingCheck = null
            runCatching { checkActiveWindow() }
        }
        pendingCheck = r
        pendingAt = at
        handler.postAtTime(r, at)
    }

    private var pendingAt = 0L

    private fun checkActiveWindow() {
        if (frontPkg in BuiltInLists.settingsPackages) { requestSettingsCheck(); return }
        val p = rootInActiveWindow?.packageName?.toString()
        if (p != null && p != packageName && !isSafeApp(p)) contentCheck(p)
        checkOtherWindows(p)
    }

    private var otherWindowsCheckedAt = 0L

    /**
     * Split screen and pop-up (freeform) windows, common on tablets, show apps beside the focused
     * one. A blocked app or a Settings page sitting in the other pane is caught here.
     */
    private fun checkOtherWindows(activePkg: String?) {
        val now = SystemClock.uptimeMillis()
        if (now - otherWindowsCheckedAt < OTHER_WINDOWS_MS) return
        otherWindowsCheckedAt = now
        val others = otherAppRoots().mapNotNull { it.packageName?.toString() }.distinct()
        for (pkg in others) {
            if (pkg == activePkg || pkg == packageName || pkg == SYSTEM_UI || isSafeApp(pkg)) continue
            if (pkg in BuiltInLists.settingsPackages) requestSettingsCheck() else onForegroundApp(pkg)
        }
    }

    /** Roots of the app windows on screen other than the focused one (empty on a phone in full screen). */
    private fun otherAppRoots(): List<AccessibilityNodeInfo> = runCatching {
        windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && !it.isActive }.mapNotNull { it.root }
    }.getOrDefault(emptyList())

    /** SystemUI's user switcher (quick settings / lock screen): a guest or second user has none of these rules. */
    private fun isUserSwitcher(event: AccessibilityEvent): Boolean {
        val cls = event.className?.toString().orEmpty()
        if (cls.contains("UserSwitch", ignoreCase = true)) return true
        // Only the switcher's own entries: the shade's user button ("switch user") must not count.
        val text = event.text.joinToString(" ").lowercase()
        return text.contains("add guest") || text.contains("add user")
    }

    private fun isUltraSaverEvent(event: AccessibilityEvent): Boolean {
        val text = (event.text.joinToString(" ") + " " + (event.contentDescription ?: "")).lowercase()
        return BuiltInLists.ultraSaverCues.any { text.contains(it) }
    }

    private fun ultraSaverGuarded(now: Long): Boolean =
        applicationContext.container.engine.settings()?.blockUltraSaver == true && guardActive(now)

    // While a Settings app is in front, look again every SETTINGS_WATCH_MS even without events,
    // so a protected screen can never be missed. Stops by itself as soon as Settings is left.
    private var watchingSettings = false
    private val settingsWatch = object : Runnable {
        override fun run() {
            if (frontPkg !in BuiltInLists.settingsPackages) { watchingSettings = false; return }
            requestSettingsCheck()
            handler.postDelayed(this, SETTINGS_WATCH_MS)
        }
    }

    private fun startSettingsWatch() {
        if (watchingSettings) return
        if (applicationContext.container.engine.settings()?.tamperGuard != true) return
        watchingSettings = true
        handler.postDelayed(settingsWatch, SETTINGS_WATCH_MS)
    }

    private fun contentCheck(pkg: String) {
        val c = applicationContext.container
        val engine = c.engine
        val settings = engine.settings() ?: return
        val now = System.currentTimeMillis()
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != pkg) return

        if (pkg in BuiltInLists.settingsPackages) {
            // Before the guard looks: once "No restrictions" is noted, the same read locks the page.
            if (XiaomiAutostart.isXiaomi()) noteMiuiBatteryChoice()
            if (guardActive(now)) requestSettingsCheck()
            return
        }

        if (!settings.protectionActive(now)) return
        val policy = engine.policy(now) ?: return
        // A blocked app (or one whose scroll limit is used up) that is still on screen: close it now.
        appTarget(pkg, policy, settings)?.let { t -> if (enforceTarget(t, now) { isOnChats(pkg, root) }) return }
        if (isSafeListed(pkg)) return // a safe app with time left on its limit: nothing else is filtered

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
                // The website of a blocked or scroll-limited app (instagram.com for Instagram).
                val webLimit = if (hit == null) webTarget(pkg, url, policy, settings) else null
                if (hit != null) {
                    escapeWeb(pkg, hit.copy(target = policy.rootDomain(url) ?: hit.target))
                } else if (webLimit != null && enforceTarget(webLimit, now) { false }) {
                    // blocked: escapeWeb has taken over
                } else {
                    if (policy.safeSearch && url != previous) enforceSafeSearch(pkg, url)
                    // reddit.com: Reddit's NSFW tag or 18+ gate on the page (Safe Search is in the URL rewrite).
                    if (fresh != null && settings.redditNsfwGuard && checkRedditWeb(pkg, root, url)) return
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

        if (pkg in BuiltInLists.redditPackages && settings.redditNsfwGuard) {
            val screen = readRedditScreen(root)
            if (enforceRedditSafeSearch(pkg, screen, now)) return
            if (enforceRedditSwitches(pkg, screen, now)) return
            if (checkRedditSearch(root, policy, screen.resultsPage, now)) return
            if (checkRedditNsfw(root, screen, now)) return
        }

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
        if (policy.isAllowlisted(url) || BuiltInLists.isShieldHeroSite(url)) return
        val host = policy.rootDomain(url) ?: return
        if (url != scanUrl) { scanUrl = url; scanCount = 0; lastScanAt = 0L }
        if (scanInFlight || scanCount >= MAX_SCANS_PER_URL || now - lastScanAt < SCAN_INTERVAL_MS) return
        scanCount++
        lastScanAt = now
        scanInFlight = true
        worker.execute {
            try {
                // Shared whitelist ("name only"): the page's whitelisted name (e.g. "EarthPorn") doesn't
                // count as an explicit word; every other word on the page still does.
                val text = policy.textForWordChecks(url, collectText(root, maxNodes = 3_000, maxChars = 60_000))
                val verdict = AdultContentClassifier.classify(text, sensitivity, policy.allowedKeywords)
                if (verdict.explicit) handler.post { onExplicitPage(pkg, url, host, verdict, wholeSite = policy.blocksWholeSite(url)) }
            } catch (_: Exception) {
                // Nodes can go stale while the page changes; the next event retries.
            } finally {
                scanInFlight = false
            }
        }
    }

    /** Closes an explicit page. [wholeSite]: also block the site from now on (not for general-purpose or trusted sites). */
    private fun onExplicitPage(pkg: String, url: String, host: String, verdict: AdultContentClassifier.Verdict, wholeSite: Boolean) {
        if (url != scanUrl) return // user already navigated away
        if (rootInActiveWindow?.packageName?.toString() != pkg) return // browser no longer in front; re-checked on return
        scanCount = MAX_SCANS_PER_URL
        val c = applicationContext.container
        if (wholeSite) {
            // Remember the site so it is blocked instantly next time (and by the DNS filter too).
            c.scope.launch {
                c.db.ruleDao().insert(RuleEntity(type = RuleType.DOMAIN, value = host, label = Rule.AUTO_LABEL))
            }
        }
        val terms = verdict.strongTerms.size
        escapeWeb(pkg, BlockHit(BlockKind.CONTENT, host, if (wholeSite) "Explicit text detected on this site ($terms explicit terms)" else "This page's text looks explicit"))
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
     * What a Reddit screen shows, from one walk over its node tree. Reddit is built with Compose,
     * whose screens don't answer findAccessibilityNodeInfosByText, so every Reddit check reads this.
     */
    private class RedditScreen {
        /** First visible node with Reddit's NSFW tag or 18+ gate. */
        var marker: AccessibilityNodeInfo? = null
        /** An opened post or the full-screen media viewer ("Add a comment", "See the conversation"). */
        var postPage = false
        /** The search results page (its tabs, or its Safe Search control). */
        var resultsPage = false
        /** Search's Safe Search control while it shows "Off". */
        var safeSearchOff: AccessibilityNodeInfo? = null
        /** The "On" choice of the menu that control opens. */
        var safeSearchOnOption: AccessibilityNodeInfo? = null
        /** Reddit's own switches in the wrong state, with the label that names each. */
        val wrongSwitches = ArrayList<Pair<AccessibilityNodeInfo, String>>(2)
        var tabs = 0
    }

    private fun readRedditScreen(root: AccessibilityNodeInfo, maxNodes: Int = REDDIT_MAX_NODES): RedditScreen {
        val s = RedditScreen()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < maxNodes) {
            val n = stack.removeLast()
            visited++
            for (i in n.childCount - 1 downTo 0) n.getChild(i)?.let { stack.addLast(it) }
            val text = n.text?.toString().orEmpty()
            val desc = n.contentDescription?.toString().orEmpty()
            if (text.isEmpty() && desc.isEmpty()) continue
            // Off-screen tabs of the results row still count; nothing else does.
            val tab = text.trim().ifEmpty { desc.trim() }
            if (tab.length <= 12) when (tab.lowercase()) {
                "communities" -> s.tabs = s.tabs or 1
                "people" -> s.tabs = s.tabs or 2
                "posts" -> s.tabs = s.tabs or 4
                "ask" -> s.tabs = s.tabs or 8
            }
            if (!n.isVisibleToUser) continue
            if (n.isEditable) continue
            if (s.marker == null && RedditGuard.isMarker(text, desc)) s.marker = n
            if (!s.postPage && (isPostPageCue(text) || isPostPageCue(desc))) s.postPage = true
            val shown = RedditGuard.safeSearchShown(text) ?: RedditGuard.safeSearchShown(desc)
            if (shown == false && s.safeSearchOff == null) s.safeSearchOff = n
            if (shown != null) s.resultsPage = true
            if (s.safeSearchOnOption == null && shown == null &&
                (RedditGuard.isSafeSearchOnOption(text) || (text.isEmpty() && RedditGuard.isSafeSearchOnOption(desc)))
            ) s.safeSearchOnOption = n
            if (shown == null && s.wrongSwitches.size < 2) {
                val label = listOf(text, desc).filter { it.isNotBlank() }.joinToString(" ")
                // A lone text beside a switch is a short title; a checkable row carries its subtitle too.
                val want = RedditGuard.requiredSwitchState(label, if (n.isCheckable) 200 else REDDIT_SWITCH_TITLE_MAX)
                if (want != null) switchFor(n)?.let { sw -> if (sw.isChecked != want) s.wrongSwitches.add(sw to label) }
            }
        }
        val t = s.tabs
        if (t and 1 != 0 && (t and 2 != 0 || (t and 4 != 0 && t and 8 != 0))) s.resultsPage = true
        return s
    }

    private fun isPostPageCue(s: String): Boolean {
        val t = s.trim()
        if (t.isEmpty() || t.length > 60) return false
        return t.equals("Reply", true) || REDDIT_POST_PAGE_CUES.any { t.startsWith(it, true) }
    }

    /**
     * Reddit marks NSFW posts with a short "NSFW" tag and gates 18+ communities behind a
     * "mature content" screen. In a scrolling feed we scroll past the post. We go back instead on an
     * opened post (post and comments are one list there, so scrolling would only hide the post until
     * the user scrolls up again), the media viewer or a gate (nothing to scroll), right after an NSFW
     * item was tapped, on search results, when scrolling didn't move the tag, and when the tags keep
     * coming (an NSFW community). Returns true if it acted.
     */
    private fun checkRedditNsfw(root: AccessibilityNodeInfo, screen: RedditScreen, now: Long): Boolean {
        if (now < redditBusyUntil) return false
        val pkg = root.packageName?.toString().orEmpty()
        val tagged = screen.marker ?: return false
        val sinceTap = now - redditTapAt
        if (sinceTap < REDDIT_TAP_SETTLE_MS) {
            // An NSFW item was just tapped: let its post open, then back out of the post (not the feed).
            scheduleContentCheck(pkg, REDDIT_TAP_SETTLE_MS - sinceTap + 50)
            return true
        }
        val b = Rect().also { tagged.getBoundsInScreen(it) }
        val sig = "${tagged.text}|${tagged.contentDescription}|${b.left},${b.top}"
        val recent = now - redditSkipAt < REDDIT_RESKIP_MS
        if (!recent) redditSkipCount = 0
        val leave = sinceTap < REDDIT_TAP_MS || screen.postPage || screen.resultsPage ||
            (recent && (sig == redditSkipSig || redditSkipCount >= REDDIT_MAX_SKIPS))
        redditBusyUntil = now + REDDIT_BUSY_MS
        val what = when {
            screen.resultsPage -> "NSFW search results closed"
            leave -> "NSFW post closed"
            else -> "NSFW post hidden"
        }
        if (!debounced("reddit:nsfw", now)) {
            applicationContext.container.engine.record(BlockHit(BlockKind.CONTENT, "Reddit", what), now)
            Toast.makeText(this, what, Toast.LENGTH_SHORT).show()
        }
        var scrolled = false
        if (!leave) {
            var p: AccessibilityNodeInfo? = tagged.parent
            while (p != null && !p.isScrollable) p = p.parent
            scrolled = p?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true
        }
        if (scrolled) {
            redditSkipCount++
            redditSkipAt = now
            redditSkipSig = sig
        } else {
            performGlobalAction(GLOBAL_ACTION_BACK)
            redditSkipCount = 0
            redditSkipAt = 0L
            redditSkipSig = ""
            redditTapAt = 0L
        }
        // Look again once things settled: a tag still there after a scroll means scrolling can't get rid of it.
        scheduleContentCheck(pkg, REDDIT_RECHECK_MS)
        return true
    }

    /**
     * Search's Safe Search control ("Safe Search Off ⌃⌄") is a menu, not a switch: tap it, then
     * tap "On" in the menu it opens (which may be a window of its own). If it won't stay on, leave
     * the results. Returns true if it acted.
     */
    private fun enforceRedditSafeSearch(pkg: String, screen: RedditScreen, now: Long): Boolean {
        val sinceMenu = now - redditSafeMenuAt
        if (sinceMenu < REDDIT_SAFE_MENU_MS) {
            val option = screen.safeSearchOnOption ?: redditOtherWindows(pkg).firstNotNullOfOrNull { readRedditScreen(it, 300).safeSearchOnOption }
            if (option != null) {
                redditSafeMenuAt = 0L
                tapNode(option)
                scheduleContentCheck(pkg, REDDIT_RECHECK_MS)
                return true
            }
        }
        val off = screen.safeSearchOff ?: return false
        if (sinceMenu < REDDIT_SWITCH_SETTLE_MS) return true // the menu is opening
        if (now - redditSafeTriesSince > REDDIT_SWITCH_WINDOW_MS) { redditSafeTries = 0; redditSafeTriesSince = now }
        redditSafeTries++
        if (!debounced("reddit:safesearch", now)) {
            applicationContext.container.engine.record(BlockHit(BlockKind.CONTENT, "Reddit", "Safe Search turned back on"), now)
            Toast.makeText(this, "Reddit Safe Search stays on", Toast.LENGTH_SHORT).show()
        }
        if (redditSafeTries > REDDIT_SAFE_MAX_TRIES || !tapNode(off)) {
            // The menu can't be worked: leave the results instead of showing them unfiltered.
            redditSafeTries = 0
            redditBusyUntil = now + REDDIT_BUSY_MS
            performGlobalAction(GLOBAL_ACTION_BACK)
            scheduleContentCheck(pkg, REDDIT_RECHECK_MS)
            return true
        }
        redditSafeMenuAt = now
        scheduleContentCheck(pkg, REDDIT_SAFE_OPEN_MS)
        return true
    }

    /** Roots of Reddit's other windows (a menu or sheet that isn't the active window). */
    private fun redditOtherWindows(pkg: String): List<AccessibilityNodeInfo> = runCatching {
        windows.mapNotNull { it.root }.filter { it.packageName?.toString() == pkg }
    }.getOrDefault(emptyList())

    /**
     * Keeps Reddit's own filters on: "Safe search" switches and "Blur mature images" stay on,
     * "Show mature / NSFW content (I'm over 18)" stays off. A switch in the wrong state is tapped
     * back; if it keeps being flipped back we leave the screen. Returns true if it acted.
     */
    private fun enforceRedditSwitches(pkg: String, screen: RedditScreen, now: Long): Boolean {
        val (switch, label) = screen.wrongSwitches.firstOrNull() ?: return false
        val key = label.trim().lowercase().take(40)
        if (now - (redditSwitchAt[key] ?: 0L) < REDDIT_SWITCH_SETTLE_MS) return true // our tap is settling
        redditSwitchAt[key] = now
        if (now - redditSwitchFlipsSince > REDDIT_SWITCH_WINDOW_MS) { redditSwitchFlips = 0; redditSwitchFlipsSince = now }
        redditSwitchFlips++
        val want = !switch.isChecked
        val what = if (want) "Safe search kept on" else "Mature content kept off"
        if (!debounced("reddit:switch", now)) {
            applicationContext.container.engine.record(BlockHit(BlockKind.CONTENT, "Reddit", what), now)
            Toast.makeText(this, what, Toast.LENGTH_SHORT).show()
        }
        if (redditSwitchFlips > REDDIT_SWITCH_MAX_FLIPS || !tapNode(switch)) {
            // Keeps coming back (or can't be tapped): close the screen instead.
            redditSwitchFlips = 0
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
        scheduleContentCheck(pkg, REDDIT_SWITCH_SETTLE_MS + 100)
        return true
    }

    /**
     * The switch that belongs to label node [n]: [n] itself when it is checkable (Compose merges a
     * row's text into its toggle), else the only checkable node in the row around it.
     */
    private fun switchFor(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (n.isCheckable) return n
        var row: AccessibilityNodeInfo? = n.parent
        repeat(3) {
            val r = row ?: return null
            val found = ArrayList<AccessibilityNodeInfo>(2)
            val stack = ArrayDeque<AccessibilityNodeInfo>()
            stack.addLast(r)
            var visited = 0
            while (stack.isNotEmpty() && visited < 60 && found.size < 2) {
                val c = stack.removeLast()
                visited++
                if (c.isCheckable && c.isVisibleToUser) found.add(c)
                for (i in 0 until c.childCount) c.getChild(i)?.let { stack.addLast(it) }
            }
            if (found.size == 1) return found[0]
            if (found.size > 1) return null // a list of several switches: can't tell which is this one's
            row = r.parent
        }
        return null
    }

    /** Taps [n], or the nearest clickable node above it. */
    private fun tapNode(n: AccessibilityNodeInfo): Boolean {
        var t: AccessibilityNodeInfo? = n
        repeat(4) {
            val c = t ?: return false
            if (c.isClickable && c.isEnabled) return c.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            t = c.parent
        }
        return false
    }

    /** True when [src] (a tapped item) or anything inside it carries the NSFW tag. */
    private fun hasRedditMarker(src: AccessibilityNodeInfo): Boolean = readRedditScreen(src, 120).marker != null

    /** A tap on a Reddit item that carries the NSFW tag: back out of the post it opens. */
    private fun onRedditClick(pkg: String, event: AccessibilityEvent) {
        if (applicationContext.container.engine.settings()?.redditNsfwGuard != true) return
        val text = event.text.joinToString(" ")
        val desc = event.contentDescription?.toString().orEmpty()
        val tagged = RedditGuard.isMarker(text, desc) || RedditGuard.isDescTag(text) ||
            event.source?.let { src -> hasRedditMarker(src) } == true
        if (!tagged) return
        redditTapAt = System.currentTimeMillis()
        scheduleContentCheck(pkg, REDDIT_TAP_SETTLE_MS + 50)
    }

    /**
     * reddit.com in a browser: a page showing Reddit's NSFW tag or 18+ gate is left like any
     * explicit page. Returns true if it acted.
     */
    private fun checkRedditWeb(pkg: String, root: AccessibilityNodeInfo, url: String): Boolean {
        val host = DomainNormalizer.host(url) ?: return false
        if (host != "reddit.com" && !host.endsWith(".reddit.com")) return false
        if (readRedditScreen(root).marker == null) return false
        escapeWeb(pkg, BlockHit(BlockKind.CONTENT, host, "NSFW content on Reddit"))
        return true
    }

    /**
     * Reddit search: a query with a blocked keyword or an explicit word is not searched. While it is
     * in the search box the box is cleared; on the results page we go back. Returns true if it acted.
     */
    private fun checkRedditSearch(root: AccessibilityNodeInfo, policy: ActivePolicy, resultsPage: Boolean, now: Long): Boolean {
        if (now < redditBusyUntil) return false
        val screen = Rect().also { root.getBoundsInScreen(it) }
        val topBand = screen.top + screen.height() / 4
        // Cheap unless there is something to look at: the box being typed in, or the results page.
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
        if (focused == null && !resultsPage) return false
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(if (resultsPage) root else focused!!)
        var visited = 0
        val b = Rect()
        while (stack.isNotEmpty() && visited < REDDIT_SEARCH_MAX_NODES) {
            val n = stack.removeLast()
            visited++
            if (resultsPage) for (i in 0 until n.childCount) n.getChild(i)?.let { stack.addLast(it) }
            if (!n.isVisibleToUser) continue
            val text = n.text?.toString() ?: continue
            if (text.isBlank() || text.length > 200) continue
            n.getBoundsInScreen(b)
            val isQuery = if (n.isEditable) {
                if (n.isShowingHintText || REDDIT_SEARCH_PLACEHOLDER.matches(text.trim())) {
                    redditSearchBox = Rect(b) // remember where the search box is
                    continue
                }
                isRedditSearchBox(n, b, topBand)
            } else {
                text.length <= 100 && b.bottom <= topBand && (resultsPage || isSearchId(n))
            }
            if (!isQuery) continue
            val rule = policy.keywordIn(text)
            val term = if (rule == null) RedditGuard.explicitSearchTerm(text, policy.allowedKeywords, typing = n.isEditable && n.isFocused) else null
            if (rule == null && term == null) continue
            redditBusyUntil = now + REDDIT_BUSY_MS
            if (!debounced("reddit:search", now)) {
                val hit = if (rule != null) BlockHit(BlockKind.KEYWORD, rule.pattern, "Reddit search")
                else BlockHit(BlockKind.CONTENT, "Reddit", "Explicit search blocked ($term)")
                applicationContext.container.engine.record(hit, now)
                Toast.makeText(this, "Search blocked", Toast.LENGTH_SHORT).show()
            }
            val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "") }
            val cleared = n.isEditable && n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (!cleared) performGlobalAction(GLOBAL_ACTION_BACK)
            // The screen we land on (the search box with the query still in it) is checked again.
            scheduleContentCheck(root.packageName?.toString().orEmpty(), REDDIT_RECHECK_MS)
            return true
        }
        return false
    }

    private fun isSearchId(n: AccessibilityNodeInfo): Boolean {
        val id = n.viewIdResourceName?.lowercase() ?: return false
        return "search" in id || "query" in id
    }

    /** An editable field that is Reddit's search box (and not, say, the comment box at the bottom). */
    private fun isRedditSearchBox(n: AccessibilityNodeInfo, b: Rect, topBand: Int): Boolean {
        if (isSearchId(n)) return true
        if (n.hintText?.toString()?.contains("search", true) == true) return true
        if (n.className?.toString()?.contains("Search", true) == true) return true
        if (n.contentDescription?.toString()?.contains("search", true) == true) return true
        redditSearchBox?.let { s -> if (kotlin.math.abs(s.top - b.top) <= 16 && kotlin.math.abs(s.left - b.left) <= 48) return true }
        // Compose fields often have no id or hint: a one-line field in the top bar is the search box.
        return b.bottom <= topBand && !n.isMultiLine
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

    /**
     * Guard whenever protection is on (and always under Strict Mode). Turning protection off takes
     * its own 1-day request, so uninstalling must not be an easier way out; a request used for some
     * other change does not lift the guard.
     */
    private fun guardActive(now: Long): Boolean {
        val engine = applicationContext.container.engine
        val s = engine.settings() ?: return false
        if (now < settingsGraceUntil) return false
        if (engine.isStrictActive(now)) return true
        return s.tamperGuard && s.protectionEnabled
    }

    /**
     * Tapping ShieldHero's row in a Settings list: cover at once, before the next page has even
     * drawn. If that page turns out to be harmless the cover simply times out.
     * Skipped while something still needs granting (except in the accessibility list), so
     * permission pages stay usable.
     */
    private fun onSettingsClick(event: AccessibilityEvent) {
        val now = System.currentTimeMillis()
        val appName = getString(com.shieldhero.app.R.string.app_name).lowercase()
        val clicked = (event.text.joinToString(" ") + " " + (event.contentDescription ?: "")).lowercase()
        if (!clicked.contains(appName) || !guardActive(now)) return
        // The accessibility switch itself (only reachable while this service runs): act at once.
        if (clicked.contains("use $appName") || clicked.contains("use service")) { onTamper(); return }
        // No window queries here: Settings is busy opening the next page and would stall them.
        val inAccessibilityList = settingsScreenInfo.contains("accessibility")
        if (!inAccessibilityList && somethingNotGranted(now)) return
        tamperCover.show("This setting is locked by ShieldHero.", PRE_COVER_MS)
        preCoverUntil = SystemClock.uptimeMillis() + PRE_COVER_MS
        requestSettingsCheck()
        startSettingsWatch()
    }

    private enum class Verdict { TAMPER, SAFE, LEFT_SETTINGS }

    /** [settingsFocused] is false when the Settings page sits in an unfocused split-screen pane or pop-up window. */
    private class SettingsRead(val verdict: Verdict, val activePkg: String?, val settingsFocused: Boolean = true)

    /** Reads the front Settings screen on [guardWorker]; at most one read is queued at a time. */
    private fun requestSettingsCheck() {
        if (settingsCheckQueued) return
        settingsCheckQueued = true
        runCatching {
            guardWorker.execute {
                settingsCheckQueued = false
                val r = runCatching { evaluateSettingsScreen() }.getOrNull() ?: return@execute
                handler.post { applyVerdict(r) }
            }
        }.onFailure { settingsCheckQueued = false }
    }

    private fun evaluateSettingsScreen(): SettingsRead? {
        val now = System.currentTimeMillis()
        val active = rootInActiveWindow
        val activePkg = active?.packageName?.toString()
        if (!guardActive(now)) return SettingsRead(Verdict.SAFE, activePkg)
        // Split screen / pop-up windows: Settings may be on screen without being the focused window.
        val focused = activePkg in BuiltInLists.settingsPackages
        val root = (if (focused) active else otherAppRoots().firstOrNull { it.packageName?.toString() in BuiltInLists.settingsPackages })
            ?: return if (activePkg == null) null else SettingsRead(Verdict.LEFT_SETTINGS, activePkg)
        // Date & time is always guarded: moving the clock ahead would cut the 1-day wait or Strict Mode short.
        val dt = true
        return SettingsRead(if (isTamperScreen(root, dt)) Verdict.TAMPER else Verdict.SAFE, activePkg, focused)
    }

    private fun applyVerdict(r: SettingsRead) {
        when (r.verdict) {
            // BACK would go to the focused app, not to Settings in the other pane: go home instead.
            Verdict.TAMPER -> onTamper(goHome = !r.settingsFocused)
            // A cover put up at the tap stays until the next page has had time to open.
            Verdict.SAFE -> if (SystemClock.uptimeMillis() >= preCoverUntil) tamperCover.hide()
            Verdict.LEFT_SETTINGS -> tamperCover.hide()
        }
        // Settings left open in one pane while another app is used: watch that app again as usual.
        val a = r.activePkg
        if (a != null && a !in BuiltInLists.settingsPackages && a != SYSTEM_UI && a != packageName && frontPkg in BuiltInLists.settingsPackages) {
            frontPkg = a
            scheduleContentCheck(a, 0)
        }
    }

    /**
     * A Settings screen that would switch ShieldHero off. Granting a permission must never be
     * blocked, so while anything is still not granted only the screens that kill protection are
     * covered (force stop / uninstall / clear data / deactivate admin dialogs, and the accessibility
     * toggle, which can only be switched off while this service runs).
     */
    private fun isTamperScreen(root: AccessibilityNodeInfo, guardDateTime: Boolean): Boolean {
        val now = System.currentTimeMillis()
        val text = collectText(root).lowercase()
        if (guardDateTime && BuiltInLists.dateTimeKeywords.any { text.contains(it) }) return true
        // Ultra / extreme battery saver kills ShieldHero and (on MIUI) revokes its permissions: the
        // whole screen that offers it is covered, as its switch can turn on with a single tap.
        if (applicationContext.container.engine.settings()?.blockUltraSaver == true &&
            BuiltInLists.ultraSaverCues.any { text.contains(it) }
        ) return true
        // Private DNS would send lookups around the DNS filter.
        if (applicationContext.container.engine.settings()?.vpnEnabled == true && BuiltInLists.privateDnsCues.any { text.contains(it) }) return true
        // Adding or switching to another user (common on tablets) would leave every rule behind.
        if (BuiltInLists.userSwitchKeywords.any { text.contains(it) }) return true
        // ShieldHero's own update, right after tapping Update: the installer and the "install
        // unknown apps" switch may be used. Anything that would remove or stop ShieldHero still counts.
        if (now < installGraceUntil && BuiltInLists.selfUpdateCues.any { text.contains(it) } &&
            BuiltInLists.tamperDialogCues.none { text.contains(it) } && !text.contains("uninstall") &&
            !text.contains("force stop") && !text.contains("clear data") && !text.contains("clear storage")
        ) return false
        val appName = getString(com.shieldhero.app.R.string.app_name).lowercase()
        val mentionsUs = text.contains(appName)
        val killDialog = BuiltInLists.tamperDialogCues.any { text.contains(it) } || text.contains("stop $appName") || text.contains("turn off $appName")
        // ShieldHero's battery page once it is on "No restrictions": every other choice lets the phone
        // kill protection in the background, so it is locked even while other permissions are missing.
        // Some phones don't repeat the app name there, so having just come from ShieldHero's App info counts.
        // The option ticked on screen decides; Android's own flag only when no option can be read
        // (MIUI may report the app as optimised while "No restrictions" is chosen, and the reverse).
        if (BuiltInLists.isBatteryChoicePage(text) && (mentionsUs || now - ownPageSeenAt < OWN_PAGE_MEMORY_MS)) {
            val choice = checkedChoiceText(root)
            if (choice != null && XiaomiAutostart.isXiaomi()) MiuiBattery.record(this, BuiltInLists.isUnrestrictedChoice(choice))
            val unrestricted = if (choice != null) BuiltInLists.isUnrestrictedChoice(choice)
            else runCatching { Permissions.isGranted(this, SetupItem.BATTERY) }.getOrDefault(false)
            if (unrestricted) return true
        }
        if (!mentionsUs) {
            // Confirmation dialogs often don't repeat the app name: they count only if our page was the one just open.
            if (killDialog && now - ownPageSeenAt < OWN_PAGE_MEMORY_MS) return true
            if (!killDialog) ownPageSeenAt = 0L // moved on to another page
            return false
        }
        ownPageSeenAt = now
        if (killDialog) return true
        // A permission page for ShieldHero whose switch is on: once granted, a permission stays granted
        // (checked even during setup, since granting never means switching something off).
        if (isGrantedPermissionPage(text) && hasCheckedSwitch(root)) return true
        // ShieldHero's accessibility page: the service is running, so this page can only switch it off.
        // Matched by the service description, which every Android/MIUI version shows there.
        if (text.contains(a11yDescriptionCue) || text.contains("use $appName") || text.contains("$appName shortcut") || text.contains("use service")) return true
        // Something still needs granting: leave Settings usable so it can be turned on.
        if (somethingNotGranted(now)) return false
        // Everything is granted, so a ShieldHero page with a switch that is on can only turn something off.
        return BuiltInLists.tamperKeywords.any { text.contains(it) } || hasCheckedSwitch(root)
    }

    /** The page of a permission ShieldHero currently has (so the page can only take it away). */
    private fun isGrantedPermissionPage(text: String): Boolean {
        fun granted(item: SetupItem) = runCatching { Permissions.isGranted(this, item) }.getOrDefault(false)
        return (BuiltInLists.overlayPageCues.any { text.contains(it) } && granted(SetupItem.OVERLAY)) ||
            (BuiltInLists.usagePageCues.any { text.contains(it) } && granted(SetupItem.USAGE)) ||
            (BuiltInLists.notificationPageCues.any { text.contains(it) } && granted(SetupItem.NOTIFICATIONS))
    }

    /**
     * Xiaomi: on ShieldHero's battery page, note whether "No restrictions" is the chosen option, as
     * MIUI keeps that apart from Android's battery-optimisation state (see [MiuiBattery]).
     * Runs on [guardWorker], ahead of any settings check queued after it.
     */
    private fun noteMiuiBatteryChoice() {
        val now = SystemClock.uptimeMillis()
        if (now - batteryNoteAt < BATTERY_NOTE_MS) return
        batteryNoteAt = now
        runCatching {
            guardWorker.execute {
                runCatching {
                    val root = rootInActiveWindow ?: return@execute
                    if (root.packageName?.toString() !in BuiltInLists.settingsPackages) return@execute
                    val text = collectText(root).lowercase()
                    if (!BuiltInLists.isBatteryChoicePage(text)) return@execute
                    val appName = getString(com.shieldhero.app.R.string.app_name).lowercase()
                    if (!text.contains(appName) && System.currentTimeMillis() - ownPageSeenAt >= OWN_PAGE_MEMORY_MS) return@execute
                    val choice = checkedChoiceText(root) ?: return@execute
                    MiuiBattery.record(this, BuiltInLists.isUnrestrictedChoice(choice))
                    PermissionWatchdog.checkAsync(this)
                }
            }
        }
    }

    /** Label of the selected radio option on screen (the option row's text when the button itself has none). */
    private fun checkedChoiceText(root: AccessibilityNodeInfo): String? {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 300) {
            val n = stack.removeLast()
            visited++
            if (n.isCheckable && n.isChecked && n.isVisibleToUser) {
                val own = listOfNotNull(n.text, n.contentDescription).joinToString(" ").trim()
                val label = own.ifEmpty { n.parent?.let { collectText(it, maxNodes = 20) }.orEmpty().trim() }
                return label.lowercase().ifEmpty { null }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.addLast(it) }
        }
        return null
    }

    @Volatile private var batteryNoteAt = 0L

    private fun hasCheckedSwitch(root: AccessibilityNodeInfo): Boolean {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 300) {
            val n = stack.removeLast()
            visited++
            if (n.isCheckable && n.isChecked && n.isVisibleToUser) return true
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.addLast(it) }
        }
        return false
    }

    private val a11yDescriptionCue by lazy { getString(com.shieldhero.app.R.string.accessibility_description).lowercase().take(45) }
    @Volatile private var ownPageSeenAt = 0L
    @Volatile private var settingsScreenInfo = ""
    @Volatile private var grantCheckAt = 0L
    @Volatile private var grantMissing = false

    /** Any applicable permission not granted right now (VPN only counts while the DNS filter is wanted). Cached briefly. */
    private fun somethingNotGranted(now: Long): Boolean {
        if (now - grantCheckAt < 1_500) return grantMissing
        val vpnWanted = applicationContext.container.engine.settings()?.vpnEnabled == true
        grantMissing = Permissions.applicableItems().any { item ->
            (item != SetupItem.VPN || vpnWanted) && !runCatching { Permissions.isGranted(this, item) }.getOrDefault(true)
        }
        grantCheckAt = now
        return grantMissing
    }

    /**
     * Covers the screen at once so nothing can be tapped, then backs out to the previous screen.
     * If the protected screen is still there, backs out again; after that, goes home.
     * No activity launch is needed, so MIUI's background-start restrictions don't get in the way.
     */
    private fun onTamper(goHome: Boolean = false) {
        val now = System.currentTimeMillis()
        // The watch loop, events and the re-check can all fire together: act once per moment.
        if (now - tamperRoundAt < TAMPER_MIN_GAP_MS) { tamperCover.show("This setting is locked by ShieldHero."); return }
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
        performGlobalAction(if (goHome || tamperRound >= MAX_TAMPER_BACKS) GLOBAL_ACTION_HOME else GLOBAL_ACTION_BACK)
        // Re-check once the previous screen has settled; the cover stays up meanwhile.
        handler.postDelayed({ requestSettingsCheck() }, TAMPER_RECHECK_MS)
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

    private var lastActKey = ""
    private var lastActAt = 0L

    /**
     * Closes what is on screen and shows the block screen. Only the *log entry* is debounced: the
     * block itself runs every time, because an app opened again a second later (tapping its icon
     * repeatedly) must be closed again too. Events of one burst are merged ([ACT_GAP_MS]), and a
     * look at the front window is scheduled for after it, so nothing slips through the gap.
     */
    private fun block(hit: BlockHit, globalAction: Int, alsoHome: Boolean = false, chatsPkg: String? = null) {
        val now = System.currentTimeMillis()
        val key = "${hit.kind}:${hit.target}"
        if (!debounced(key, now)) applicationContext.container.engine.record(hit, now)
        if (key == lastActKey && now - lastActAt < ACT_GAP_MS) {
            scheduleContentCheck(frontPkg.orEmpty(), ACT_GAP_MS - (now - lastActAt) + 50)
            return
        }
        lastActKey = key
        lastActAt = now
        performGlobalAction(globalAction)
        if (alsoHome) handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_HOME) }, 150)
        startActivity(BlockOverlayActivity.intent(this, hit, chatsPkg = chatsPkg))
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
        private const val OWN_PAGE_MEMORY_MS = 60_000L
        private const val BATTERY_NOTE_MS = 300L
        private const val SETTINGS_DEBOUNCE_MS = 40L
        private const val SETTINGS_WATCH_MS = 800L
        private const val TAMPER_MIN_GAP_MS = 450L
        private const val PRE_COVER_MS = 1_200L
        private const val SYSTEM_UI = "com.android.systemui"
        private const val OTHER_WINDOWS_MS = 1_000L
        private const val LIMIT_TICK_MS = 5_000L
        private const val CHAT_DECIDE_MS = 300L
        private const val CHAT_MAX_NODES = 1_500
        private const val LOW_TIME_MIN = 5
        private const val ACT_GAP_MS = 400L
        private const val PERM_CHECK_MS = 5_000L
        private const val PERM_REOPEN_MS = 20_000L
        private const val TAMPER_ROUND_WINDOW_MS = 4_000L
        private const val MAX_TAMPER_BACKS = 2
        // Opened post, or the full-screen media viewer ("See the conversation"); "Reply" is matched whole.
        private val REDDIT_POST_PAGE_CUES = listOf("Add a comment", "Join the conversation", "See the conversation", "View conversation")
        private val REDDIT_SEARCH_PLACEHOLDER = Regex("(?i)search( reddit| r/\\S+| in r/\\S+| comments| this community)?\\s*…?")
        private const val REDDIT_BUSY_MS = 700L
        private const val REDDIT_RECHECK_MS = 750L
        /** Scroll-skips this close together count as one run; a run of [REDDIT_MAX_SKIPS] then goes back. */
        private const val REDDIT_RESKIP_MS = 8_000L
        private const val REDDIT_MAX_SKIPS = 2
        private const val REDDIT_TAP_SETTLE_MS = 600L
        private const val REDDIT_TAP_MS = 4_000L
        private const val REDDIT_SEARCH_MAX_NODES = 500
        private const val REDDIT_SWITCH_SETTLE_MS = 1_200L
        private const val REDDIT_SWITCH_WINDOW_MS = 15_000L
        private const val REDDIT_SWITCH_MAX_FLIPS = 4
        private const val REDDIT_SWITCH_TITLE_MAX = 60
        private const val REDDIT_MAX_NODES = 1_500
        private const val REDDIT_SAFE_MENU_MS = 4_000L
        private const val REDDIT_SAFE_OPEN_MS = 500L
        private const val REDDIT_SAFE_MAX_TRIES = 3
        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running

        /** Set when ShieldHero itself opens a system screen (e.g. Xiaomi Autostart) so the tamper guard lets it through briefly. */
        @Volatile var settingsGraceUntil = 0L

        /**
         * Set when ShieldHero's own updater opens the package installer or the "install unknown apps"
         * switch. Only install/update screens pass; uninstall, force-stop and clear-data stay blocked.
         */
        @Volatile var installGraceUntil = 0L

        /** Set by the block screen's "Open chats": the app may show its feed for a moment on the way to the chats. */
        @Volatile var chatsGraceUntil = 0L
    }
}

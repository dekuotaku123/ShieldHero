package com.shieldhero.app.domain

import com.shieldhero.app.domain.model.BlockHit
import com.shieldhero.app.domain.model.BlockKind
import com.shieldhero.app.domain.model.GLOBAL_PROFILE_ID
import com.shieldhero.app.domain.model.Profile
import com.shieldhero.app.domain.model.Rule
import com.shieldhero.app.domain.model.RuleType
import com.shieldhero.app.domain.model.WeeklySchedule
import java.time.LocalDateTime

/** Inputs needed to work out which rules are currently enforced. */
data class PolicyInputs(
    val rules: List<Rule>,
    val profiles: List<Profile>,
    val schedules: List<WeeklySchedule>,
    val enabledCategories: Set<String>,
    val enabledFeeds: Set<String>,
    val focusProfileId: Long?,
    val focusActive: Boolean,
    val safeSearch: Boolean,
    /** Page-text scanning level, or null when disabled. */
    val contentScan: com.shieldhero.app.domain.model.ContentSensitivity? = null,
    /** Sites from the shared GitHub blocklist: blocked everywhere, like the "Always on" custom blocklist. */
    val sharedBlocked: List<String> = emptyList(),
    /** Built-in + matured GitHub whitelist entries ("name only" exemption from word rules). */
    val whitelist: List<WhitelistEntry> = emptyList(),
    /** Shared trusted sites: the page-text check closes explicit pages there but never blocks the whole site. */
    val trusted: List<String> = emptyList(),
)

/** The compiled, ready-to-query policy for one moment in time. */
class ActivePolicy(
    val activeProfileIds: Set<Long>,
    val activeProfiles: List<Profile>,
    private val appRules: Map<String, Rule>,
    private val domainMatcher: DomainMatcher,
    private val keywordMatcher: KeywordMatcher,
    val feeds: List<FeedRule>,
    val safeSearch: Boolean,
    private val profileNames: Map<Long, String>,
    /** Non-null when browser page text should be classified (adult category on + scanning enabled). */
    val contentScan: com.shieldhero.app.domain.model.ContentSensitivity? = null,
    /** Allowlisted words (lower case); also ignored by the page-text scanner. */
    val allowedKeywords: Set<String> = emptySet(),
    /**
     * Shared whitelist ("name only"): a covered URL is exempt from keyword rules on its name and
     * address only. Domain lists, the DNS filter, the Reddit NSFW guard and image checks still apply.
     */
    private val whitelist: WhitelistMatcher = WhitelistMatcher(emptyList()),
    private val trustedMatcher: DomainMatcher? = null,
) {
    /**
     * Whether an explicit page at [url] gets its whole site blocked. On general-purpose sites
     * (Reddit, Google, ...) and shared trusted sites only the page itself is closed.
     */
    fun blocksWholeSite(url: String): Boolean =
        !isTrusted(url) && rootDomain(url)?.let { BuiltInLists.isGeneralPurpose(it) } != true

    /** True for a shared trusted site (see [blocksWholeSite]). Every other rule still applies there. */
    fun isTrusted(url: String): Boolean = trustedMatcher?.isBlocked(url) == true // "blocked" = on the list

    /** True when the user explicitly allow-listed this URL's domain; such pages are never content-scanned. */
    fun isAllowlisted(url: String): Boolean = domainMatcher.match(url) is DomainVerdict.Allowed

    val blockedPackages: Set<String> get() = appRules.keys

    fun appRule(packageName: String): Rule? = appRules[packageName]

    fun checkApp(packageName: String, label: String, usedMinutesToday: () -> Int): BlockHit? {
        val rule = appRules[packageName] ?: return null
        return checkRule(rule, label, usedMinutesToday)
    }

    /**
     * The rule for [packageName]: its own, otherwise the one of its [AppFamily] (Instagram Lite or an
     * Instagram mod follows Instagram's rule). [label] lets unknown clients be recognised by name.
     */
    fun appRuleFor(packageName: String, label: String = ""): Rule? =
        appRules[packageName] ?: AppFamilies.forPackage(packageName, label)?.let { f -> AppFamilies.ruleFor(f) { appRules[it] } }

    /** The app rule that covers website [host] (instagram.com follows Instagram's rule), with its family. */
    fun ruleForHost(host: String): Pair<AppFamily, Rule>? {
        val f = AppFamilies.forHost(host) ?: return null
        return AppFamilies.ruleFor(f) { appRules[it] }?.let { f to it }
    }

    /** Block for [rule] (shown as [label]) given today's use; null while a limit still has time left. */
    fun checkRule(rule: Rule, label: String, usedMinutesToday: () -> Int): BlockHit? {
        if (rule.quotaMinutes > 0 && usedMinutesToday() < rule.quotaMinutes) return null
        val detail = if (rule.quotaMinutes > 0) "Daily limit of ${rule.quotaMinutes} min reached" else label
        return BlockHit(BlockKind.APP, label, detail, profileNames[rule.profileId])
    }

    fun checkUrl(url: String): BlockHit? {
        when (val v = domainMatcher.match(url)) {
            is DomainVerdict.Allowed -> return null
            is DomainVerdict.Blocked -> return BlockHit(BlockKind.DOMAIN, v.rule, url)
            DomainVerdict.NoMatch -> Unit
        }
        val kw = keywordMatcher.firstMatch(whitelist.keywordText(url) ?: url) ?: return null
        return BlockHit(BlockKind.KEYWORD, kw.pattern, url)
    }

    /** The blocked keyword rule (the user's own or a category's) found in plain [text], e.g. an in-app search query. */
    fun keywordIn(text: String): KeywordRule? = keywordMatcher.firstMatch(text)

    /** DNS-level check: domains only, keywords are matched against the host name. */
    fun checkHost(host: String): BlockHit? {
        when (val v = domainMatcher.match(host)) {
            is DomainVerdict.Allowed -> return null
            is DomainVerdict.Blocked -> return BlockHit(BlockKind.DNS, v.rule, host)
            DomainVerdict.NoMatch -> Unit
        }
        return null
    }

    fun rootDomain(url: String): String? = domainMatcher.rootDomain(url)

    /** The whitelist entry covering [url], if any. */
    fun whitelistEntry(url: String): WhitelistEntry? = whitelist.match(url)

    /** Page/screen text for word checks: the name of a whitelisted [url] (e.g. "EarthPorn") is removed. */
    fun textForWordChecks(url: String, text: String): String = whitelist.stripName(url, text)

    val isEmpty: Boolean get() = appRules.isEmpty() && feeds.isEmpty() && keywordMatcher.size == 0
}

object PolicyCompiler {
    fun activeProfileIds(inputs: PolicyInputs, now: LocalDateTime): Set<Long> {
        val ids = HashSet<Long>()
        ids += GLOBAL_PROFILE_ID
        inputs.profiles.filter { it.manualActive }.forEach { ids += it.id }
        ids += ScheduleEvaluator.activeProfileIds(inputs.schedules, now)
        if (inputs.focusActive) inputs.focusProfileId?.let { ids += it }
        return ids
    }

    fun compile(inputs: PolicyInputs, now: LocalDateTime, psl: PublicSuffixList): ActivePolicy {
        val active = activeProfileIds(inputs, now)
        val rules = inputs.rules.filter { it.enabled && it.profileId in active }
        val names = inputs.profiles.associate { it.id to it.name } + (GLOBAL_PROFILE_ID to "Always on")

        val appRules = HashMap<String, Rule>()
        rules.filter { it.type == RuleType.APP }.forEach { rule ->
            val existing = appRules[rule.value]
            // A hard block (quota 0) beats a quota, otherwise keep the strictest quota.
            if (existing == null || rule.quotaMinutes == 0 ||
                (existing.quotaMinutes != 0 && rule.quotaMinutes < existing.quotaMinutes)
            ) appRules[rule.value] = rule
        }

        val categories = inputs.enabledCategories.mapNotNull { BuiltInLists.category(it) }
        val trusted = inputs.trusted.filter { SharedLists.canTrust(it, psl) }
        val trustedMatcher = trusted.takeIf { it.isNotEmpty() }?.let { DomainMatcher(psl, it, emptyList()) }
        val blockedDomains = rules.filter { it.type == RuleType.DOMAIN && !(it.isAutoBlock && trustedMatcher?.isBlocked(it.value) == true) }.map { it.value } +
            categories.flatMap { it.domains } +
            inputs.sharedBlocked.filter { DomainNormalizer.isIpLiteral(it) || !psl.isPublicSuffix(it) }
        val allowedDomains = rules.filter { it.type == RuleType.ALLOW_DOMAIN }.map { it.value }

        val allowedKeywords = rules.filter { it.type == RuleType.ALLOW_KEYWORD }.map { it.value.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val keywordRules = rules.filter { it.type == RuleType.KEYWORD }
            .map { KeywordRule(it.id, it.value, it.keywordMode) } +
            categories.flatMap { c -> c.keywords.map { KeywordRule(-1, it, com.shieldhero.app.domain.model.KeywordMode.WORD) } }

        val feeds = inputs.enabledFeeds.mapNotNull { BuiltInFeeds.byId(it) } +
            rules.filter { it.type == RuleType.FEED_CUSTOM }.mapNotNull { BuiltInFeeds.parseCustom(it.value) }

        return ActivePolicy(
            activeProfileIds = active,
            activeProfiles = inputs.profiles.filter { it.id in active },
            appRules = appRules,
            domainMatcher = DomainMatcher(psl, blockedDomains, allowedDomains),
            keywordMatcher = KeywordMatcher(keywordRules, allowedKeywords),
            feeds = feeds,
            safeSearch = inputs.safeSearch,
            profileNames = names,
            contentScan = inputs.contentScan?.takeIf { "adult" in inputs.enabledCategories },
            allowedKeywords = allowedKeywords,
            whitelist = WhitelistMatcher(SharedLists.usable(inputs.whitelist, psl)),
            trustedMatcher = trustedMatcher,
        )
    }
}

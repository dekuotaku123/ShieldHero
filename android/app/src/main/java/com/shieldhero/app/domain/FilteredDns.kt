package com.shieldhero.app.domain

/**
 * The DNS filter only forwards to resolvers that block adult content themselves. There is no
 * free-text field: any other address (e.g. a plain resolver) would undo the filtering.
 */
object FilteredDns {
    data class Option(val ip: String, val name: String, val detail: String)

    val options = listOf(
        Option("94.140.14.15", "AdGuard Family", "Blocks ads, trackers and adult content; forces SafeSearch"),
        Option("1.1.1.3", "Cloudflare for Families", "Blocks malware and adult content, and many streaming sites"),
        Option("185.228.168.168", "CleanBrowsing Family", "Blocks adult content, proxies and VPN sites; forces SafeSearch"),
        Option("208.67.222.123", "OpenDNS FamilyShield", "Blocks adult content"),
    )

    /** AdGuard: Cloudflare for Families also refuses many ordinary streaming and subtitle sites (default until 1.5.8). */
    val DEFAULT = options.first().ip

    /** Anything that isn't one of [options] (older versions allowed any address) becomes [DEFAULT]. */
    fun sanitize(ip: String?): String = options.firstOrNull { it.ip == ip?.trim() }?.ip ?: DEFAULT
}

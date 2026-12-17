package com.yue.browser.data.adblock.service

import android.content.Context
import com.yue.browser.data.adblock.engine.HostBlocker
import com.yue.browser.data.adblock.engine.WhitelistChecker
import com.yue.browser.data.adblock.engine.KeywordDetector
import com.yue.browser.domain.model.BrowserSettings
import java.util.Locale

/**
 * Service: Core blocking checks — host, judol, custom filters.
 * Extracted from AdBlockEngine for separation of concerns.
 */
class BlockingService(
    private val hostBlocker: HostBlocker,
    private val whitelistChecker: WhitelistChecker,
    private val keywordDetector: KeywordDetector,
) {
    private val adKeywords = hashSetOf(
        "adsystem", "popads", "popcash", "clickase", "onclickads",
        "exoclick", "adsterra", "propellerads", "mgid", "adtrue",
        "juicyads", "masonerthor", "ibo88"
    )

    private val judolBrandKeywords = hashSetOf(
        "ibo88", "dewaslot", "rajaslot", "judol88", "bosslot", "bossjudi",
        "gacortoto", "slotonline888", "agenjudi88", "bandar88", "mpo88",
        "togel123", "togel4d", "joker123", "joker388", "spadegaming"
    )

    fun isHostBlocked(context: Context, host: String, settings: BrowserSettings?): Boolean {
        val lowercaseHost = host.lowercase(Locale.US)
        
        // User whitelist check
        if (settings != null) {
            val cleanHost = lowercaseHost.removePrefix("www.").removePrefix("m.")
            val isWhitelisted = settings.adblockWhitelistedDomains.any {
                cleanHost == it || cleanHost.endsWith(".$it")
            }
            if (isWhitelisted) return false
        }

        // Whitelist check
        if (isWhitelistedHost(lowercaseHost)) return false

        // Blocked host check
        if (isBlockedHost(lowercaseHost)) return true

        // Custom user filters
        if (settings != null && settings.isAdBlockEnabled) {
            if (settings.customAdBlockFilters.isNotEmpty()) {
                // Exact + dot-suffix saja — TANPA contains(): host pendek hasil pick
                // (mis. "x.com") bisa cocok substring di host tak berkaitan
                // ("netflix.com") dan memblokir skrip/API yang dibutuhkan situs.
                val isCustomAd = settings.customAdBlockFilters.any {
                    lowercaseHost == it || lowercaseHost.endsWith(".$it")
                }
                if (isCustomAd) return true
            }
        }

        // Keyword fallback
        if (adKeywords.any { lowercaseHost.contains(it) }) {
            return true
        }

        return false
    }

    // Cache daftar keyword dari asset. Sebelumnya readAssetLines() dipanggil 2x
    // untuk SETIAP request WebView (I/O disk + parsing ratusan baris per resource),
    // yang membuat navigasi situs berat (mis. voratoon) terasa sangat lambat.
    private var strictJudolKeywords: List<String>? = null
    private var moderateJudolKeywords: List<String>? = null

    // Cache hasil per host — host yang sama di-request berkali-kali dalam satu page load.
    private val judolResultCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    private var verifiedJudolHosts: Set<String>? = null

    /** Called after remote rules sync — drops cached keyword lists so next check re-reads rulesDir. */
    fun reloadJudolKeywords() {
        strictJudolKeywords = null
        moderateJudolKeywords = null
        verifiedJudolHosts = null
        judolResultCache.clear()
    }

    /**
     * True only for hosts in the server-verified judol list
     * (host_domains.txt). Deliberately narrower than isJudolHost (which
     * includes every ad/tracker host): navigation guards use this so a
     * legitimate site that merely appears in a generic ad list
     * (e.g. shopee.co.id via a $popup rule) is never blocked outright.
     */
    fun isVerifiedJudolHost(context: Context, host: String): Boolean {
        val lowerHost = host.lowercase(Locale.US)
        val hosts = verifiedJudolHosts ?: com.yue.browser.data.adblock.RuleFiles
            .lines(context, "host_domains.txt", "filters/host_domains.txt")
            .map { it.trim().lowercase(Locale.US).trimEnd('.') }
            .filter { it.isNotEmpty() }
            .toSet()
            .also { verifiedJudolHosts = it }
        return hosts.any { lowerHost == it || lowerHost.endsWith(".$it") }
    }

    fun isJudolHost(context: Context, host: String): Boolean {
        val lowerHost = host.lowercase(Locale.US)
        judolResultCache[lowerHost]?.let { return it }
        val result = computeJudolHost(context, lowerHost)
        if (judolResultCache.size > 4096) judolResultCache.clear()
        judolResultCache[lowerHost] = result
        return result
    }

    private fun computeJudolHost(context: Context, lowerHost: String): Boolean {
        // Check against blocked hosts
        if (isBlockedHost(lowerHost)) return true

        // Brand-name keyword fallback
        if (judolBrandKeywords.any { lowerHost.contains(it) }) return true

        // Keyword-based detection — synced rulesDir copy preferred, assets fallback
        val strictKeywords = strictJudolKeywords
            ?: com.yue.browser.data.adblock.RuleFiles.lines(context, "gambling_strict.txt", "filters/gambling_strict.txt")
                .also { strictJudolKeywords = it }
        for (keyword in strictKeywords) {
            if (lowerHost.contains(keyword)) {
                return true
            }
        }

        // Moderate keywords — require at least 2 matches
        val moderateKeywords = moderateJudolKeywords
            ?: com.yue.browser.data.adblock.RuleFiles.lines(context, "gambling_moderate.txt", "filters/gambling_moderate.txt")
                .also { moderateJudolKeywords = it }
        var moderateMatches = 0
        for (keyword in moderateKeywords) {
            if (lowerHost.contains(keyword)) {
                moderateMatches++
            }
        }

        return moderateMatches >= 2
    }

    fun isCustomFilterBlocked(host: String, settings: BrowserSettings?): Boolean {
        if (settings == null || !settings.isAdBlockEnabled) return false
        val lowercaseHost = host.lowercase(Locale.US)
        return settings.customAdBlockFilters.any {
            lowercaseHost == it || lowercaseHost.endsWith(".$it")
        }
    }

    fun isAdblockActive(settings: BrowserSettings?): Boolean {
        return settings != null && (settings.isAdBlockEnabled || settings.enabledAddons.contains("ublock"))
    }

    private fun isWhitelistedHost(lowercaseHost: String): Boolean {
        if (whitelistChecker.contains(lowercaseHost)) return true
        var tempHost = lowercaseHost
        while (tempHost.contains(".")) {
            tempHost = tempHost.substringAfter(".")
            if (whitelistChecker.contains(tempHost)) {
                return true
            }
        }
        return false
    }

    private fun isBlockedHost(lowercaseHost: String): Boolean {
        if (hostBlocker.contains(lowercaseHost)) return true
        var tempHost = lowercaseHost
        while (tempHost.contains(".")) {
            tempHost = tempHost.substringAfter(".")
            if (hostBlocker.contains(tempHost)) {
                return true
            }
        }
        return false
    }
}
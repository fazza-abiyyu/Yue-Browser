package com.yue.browser.data.adblock

import android.content.Context
import android.util.Log
import android.webkit.WebView
import com.yue.browser.data.adblock.config.AdBlockPolicy
import com.yue.browser.data.adblock.config.CookieBannerPolicy
import com.yue.browser.data.adblock.config.Decision
import com.yue.browser.data.adblock.config.DecisionAction
import com.yue.browser.data.adblock.config.DocumentContext
import com.yue.browser.data.adblock.config.NetworkPolicy
import com.yue.browser.data.adblock.config.NavigationPolicy
import com.yue.browser.data.adblock.config.RequestContext
import com.yue.browser.data.adblock.config.ResourceType
import com.yue.browser.data.adblock.config.RiskScoringPolicy
import com.yue.browser.data.adblock.config.WebSocketPolicy
import com.yue.browser.data.adblock.config.StrategyStore
import com.yue.browser.data.adblock.engine.AntiAdblockBypass
import com.yue.browser.data.adblock.engine.CookieBannerRemover
import com.yue.browser.data.adblock.engine.CosmeticFilterEngine
import com.yue.browser.data.adblock.engine.HostBlocker
import com.yue.browser.data.adblock.engine.KeywordDetector
import com.yue.browser.data.adblock.engine.PopupDetector
import com.yue.browser.data.adblock.engine.RedirectDetector
import com.yue.browser.data.adblock.engine.WebSocketBlocker
import com.yue.browser.data.adblock.engine.WhitelistChecker
import com.yue.browser.data.adblock.pipeline.StrategyPipeline
import com.yue.browser.data.adblock.remote.StrategyApi
import com.yue.browser.data.adblock.service.AdBlockStats
import com.yue.browser.data.adblock.service.BlockingService
import com.yue.browser.data.adblock.service.CosmeticService
import com.yue.browser.data.adblock.service.RedirectService
import com.yue.browser.data.adblock.service.YouTubeService
import com.yue.browser.data.adblock.sync.FilterSyncEngine
import com.yue.browser.BuildConfig
import com.yue.browser.domain.model.BrowserSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * AdBlockEngine — Facade entry point for the Yue AdBlock Engine.
 *
 * Architecture:
 *   Strategy decides, rules describe, context explains, engine executes.
 *
 * Layers:
 *   L0: AdBlockEngine (Facade)
 *   L1: Services (BlockingService, RedirectService, CosmeticService, YouTubeService)
 *   L2: Pipeline + DecisionEngine
 *   L3: Engine Primitives (HostBlocker, WebSocketBlocker, CookieBannerRemover, ...)
 */
object AdBlockEngine {
    private const val TAG = "AdBlockEngine"
    private const val PREFS_NAME = "adblock_sync_prefs"
    private const val KEY_LAST_SYNC = "last_sync_timestamp"

    // Engine primitives
    private val hostBlocker = HostBlocker()
    private val whitelistChecker = WhitelistChecker()
    private val keywordDetector = KeywordDetector()
    private val redirectDetector = RedirectDetector()
    private val popupDetector = PopupDetector()
    private val cosmeticEngine = CosmeticFilterEngine()
    private val webSocketBlocker = WebSocketBlocker()
    private val antiAdblockBypass = AntiAdblockBypass()
    private val cookieBannerRemover = CookieBannerRemover()

    // Pipeline
    private val pipeline = StrategyPipeline(
        hostBlocker = hostBlocker,
        whitelistChecker = whitelistChecker,
        keywordDetector = keywordDetector,
        redirectDetector = redirectDetector,
        popupDetector = popupDetector,
        webSocketBlocker = webSocketBlocker,
        antiAdblockBypass = antiAdblockBypass,
    )

    // Services
    private val blockingService = BlockingService(hostBlocker, whitelistChecker, keywordDetector)
    private val redirectService = RedirectService(blockingService)
    private val cosmeticService = CosmeticService(
        cosmeticEngine,
        com.yue.browser.data.repository.SettingsRepositoryImpl.instance,
    )
    private val youTubeService = YouTubeService()

    // Stats & analytics
    private val stats = AdBlockStats()

    // Sync & config
    private lateinit var store: StrategyStore
    private lateinit var api: StrategyApi
    private lateinit var syncEngine: FilterSyncEngine
    private lateinit var remoteLoader: com.yue.browser.data.adblock.remote.RemoteFilterLoader

    // Active policy
    private var activePolicy: AdBlockPolicy? = null
    private val scope = CoroutineScope(Dispatchers.IO)
    @Volatile private var initialized = false

    // Hardcoded fallback ad domains — re-added after every hostBlocker.clearHosts()
    // so remote-rule reloads don't wipe the base layers (assets + GitHub loader).
    private val fallbackAdHosts = listOf(
        "adsco.re", "adsco.re:2087",
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "google-analytics.com", "googletagmanager.com", "adsensecustomsearchads.com",
        "pagead2.googlesyndication.com", "pagead.googlesyndication.com",
        "adservice.google.com", "adservice.google.co.id",
        "amazon-adsystem.com", "ad.doubleclick.net", "pubads.g.doubleclick.net",
        "securepubads.g.doubleclick.net", "s0.2mdn.net", "ib.adnxs.com",
        "criteo.com", "criteo.net", "partner.criteo.com",
        "popads.net", "popcash.net", "propellerads.com", "mgid.com",
        "onclickads.net", "exoclick.com", "adsterra.com", "adsterra.net",
        "adsterra.org", "popmyads.com", "osarcotypes.com", "kykay.com",
        "sopidandro.com", "popcash.net", "propellerads.com", "popunder.net",
        "juicyads.com",
        "masonerthor.com", "ibo88.com", "ibo88.fun", "ibo88.net", "ibo88.org",
        "adsystem.com", "connect.facebook.net", "admob.com", "app-measurement.com",
        "googletagservices.com", "googlesynergy.com", "smartadserver.com",
        "openx.net", "rubiconproject.com", "adnxs.com", "advertising.com",
        "taboola.com", "outbrain.com", "content.ad", "zedo.com",
        "scorecardresearch.com", "quantserve.com", "chartbeat.com",
        "hotjar.com", "mouseflow.com", "luckyorange.com",
        "statcounter.com", "histats.com",
        "teads.tv", "teads.com", "aniview.com", "connatix.com",
        "primis.tech", "primis.tv", "vidoomy.com",
        "spotxchange.com", "tremorvideo.com", "brid.tv",
        "revcontent.com", "adblade.com", "innity.com",
        "gumgum.com", "undertone.com", "sovrn.com", "lijit.com",
        "infolinks.com", "buysellads.com", "media.net",
        "adcolony.com", "applovin.com", "ironsrc.com", "vungle.com",
        "chartboost.com", "adform.net",
        // Adsterra video-ad / social-bar delivery domains (rotate; suffix-matched)
        // incl. video "Skip Ad" overlays on Indonesian novel/reading sites
        "al5sm.com", "nudnicklasts.com", "tergantbegnaw.com",
        "fretumlimpsey.com", "papyraldanai.com",
        "highperformancecpm.com", "adsterranetwork.com",
        "jovirecutoff.com", "vigorewisely.com", "trapcavein.com",
    )

    // Sync cooldown — only sync when app opens and last sync was >6h ago.
    // Local-debug builds (base URL on an emulator/host loopback) shorten this
    // to 10s so report upload + rule refresh can be exercised end-to-end
    // without waiting; production stays at 6 hours.
    private fun isLocalDebugBaseUrl(): Boolean {
        val base = BuildConfig.ADBLOCK_BASE_URL
        return base.contains("10.0.2.2") || base.contains("localhost") || base.contains("127.0.0.1")
    }

    private val syncCooldownMs: Long
        get() = if (isLocalDebugBaseUrl()) 10_000L else 6 * 60 * 60 * 1000L
    private val prefs by lazy {
        getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private var appContext: Context? = null

    private fun getApplicationContext(): Context {
        return appContext ?: throw IllegalStateException("AdBlockEngine not initialized")
    }

    private fun shouldSyncOnOpen(): Boolean {
        val lastSync = prefs.getLong(KEY_LAST_SYNC, 0L)
        val now = System.currentTimeMillis()
        return lastSync == 0L || (now - lastSync) >= syncCooldownMs
    }

    private fun markSyncedNow() {
        prefs.edit().putLong(KEY_LAST_SYNC, System.currentTimeMillis()).apply()
    }

    // ========================================================================
    // Whitelist / allowed domains
    // ========================================================================
    val whitelistHosts: Set<String>
        get() = whitelistChecker.getWhitelistedHosts()

    // ========================================================================
    // Stats access
    // ========================================================================
    fun getStats(): AdBlockStats = stats

    // ========================================================================
    // Initialization
    // ========================================================================

    fun initialize(context: Context) {
        // PERF: guard against re-initialization — this used to run on the MAIN thread every
        // time a WebView session was created, re-parsing 50k+ filter lines each time (multi-second
        // startup jank / "heavy app" feel). Heavy parsing now runs once, on a background thread.
        if (initialized) return
        initialized = true

        Log.d(TAG, "Initializing AdBlockEngine v2...")

        appContext = context.applicationContext
        store = StrategyStore(context)
        api = StrategyApi(context)
        syncEngine = FilterSyncEngine(
            context = context,
            api = api,
            store = store,
            judolReportQueue = JudolReportQueue(context.applicationContext),
            isJudolReportSharingEnabled = { browserSettings?.judolReportSharingEnabled ?: true },
            judolBlockedHosts = {
                browserSettings?.customAdBlockFilters
                    ?.map { it.trim().lowercase(Locale.US).removePrefix("www.").removePrefix("m.") }
                    ?.toSet()
                    .orEmpty()
            },
        )
        remoteLoader = com.yue.browser.data.adblock.remote.RemoteFilterLoader(context, hostBlocker)

        activePolicy = store.loadActivePolicy() ?: loadDefaultPolicy()

        scope.launch {
            loadAssetRules(context)

            loadCookieBannerSelectors(context)

            loadGeneralAdSelectors()

            // LAZY REMOTE: download filter list dari GitHub, async, tidak block startup.
            // Cache 24h — kalau masih fresh, tinggal load dari disk (0 network).
            remoteLoader.loadIfNeeded()

            if (shouldSyncOnOpen()) {
                Log.d(TAG, "Last sync >6h ago, triggering sync on app open")
                val result = syncEngine.sync()
                when (result) {
                    is FilterSyncEngine.SyncResult.Success -> {
                        activePolicy = result.policy
                        loadLocalRules(context)
                        markSyncedNow()
                        Log.d(TAG, "Sync completed on open: policy v${result.policy.policyVersion}")
                    }
                    is FilterSyncEngine.SyncResult.Failure -> {
                        Log.w(TAG, "Sync failed on open: ${result.message}")
                    }
                    is FilterSyncEngine.SyncResult.Skipped -> {
                        Log.d(TAG, "Sync skipped on open: ${result.reason}")
                    }
                }
            }

            Log.d(TAG, "AdBlockEngine initialized: hosts=${hostBlocker.size()}")
        }

        // Local-debug only: keep syncing every 10s while the process lives so
        // queued judol reports flush and refreshed rules land immediately.
        if (isLocalDebugBaseUrl()) {
            scope.launch {
                while (true) {
                    delay(syncCooldownMs)
                    if (shouldSyncOnOpen()) {
                        val result = syncEngine.sync()
                        if (result is FilterSyncEngine.SyncResult.Success) {
                            activePolicy = result.policy
                            loadLocalRules(context)
                            markSyncedNow()
                            Log.d(TAG, "Local-debug periodic sync completed")
                        }
                    }
                }
            }
        }
    }

    // ========================================================================
    // Core blocking API
    // ========================================================================

    fun shouldBlock(context: RequestContext): Decision {
        val policy = activePolicy ?: return Decision(
            action = DecisionAction.ALLOW,
            totalScore = 0,
            reasons = emptyList(),
        )

        val startTime = System.currentTimeMillis()
        val decision = pipeline.execute(context, policy)
        val latency = System.currentTimeMillis() - startTime

        // Record stats
        when (decision.action) {
            DecisionAction.BLOCK -> {
                stats.recordBlocked(
                    host = context.host,
                    signalType = decision.reasons.firstOrNull()?.signalType?.name,
                    latencyMs = latency,
                )
            }
            DecisionAction.WARN -> stats.recordWarning()
            DecisionAction.ALLOW -> stats.recordAllowed()
        }

        return decision
    }

    fun getCosmeticCSS(url: String): String {
        return cosmeticService.getCosmeticCSS(url, activePolicy)
    }

    // ========================================================================
    // Utility blocking checks
    // ========================================================================

    fun isAdblockActive(settings: BrowserSettings?): Boolean {
        return blockingService.isAdblockActive(settings)
    }

    fun isHostBlocked(context: Context, host: String, settings: BrowserSettings?): Boolean {
        val result = blockingService.isHostBlocked(context, host, settings)
        if (result) {
            stats.recordBlocked(host, "HOST_BLOCK", 0)
        }
        return result
    }

    fun isJudolHost(context: Context, host: String): Boolean {
        return blockingService.isJudolHost(context, host)
    }

    fun isVerifiedJudolHost(context: Context, host: String): Boolean {
        return blockingService.isVerifiedJudolHost(context, host)
    }

    fun isCustomFilterBlocked(host: String, settings: BrowserSettings?): Boolean {
        return blockingService.isCustomFilterBlocked(host, settings)
    }

    fun isUrlRedirectingToBlocked(context: Context, url: String, settings: BrowserSettings?): Boolean {
        return redirectService.isUrlRedirectingToBlocked(context, url, settings)
    }

    fun isSearchEngineWithJudolQuery(context: Context, url: String): Boolean {
        return redirectService.isSearchEngineWithJudolQuery(context, url)
    }

    fun isDownloadFileUrl(url: String): Boolean {
        return redirectService.isDownloadFileUrl(url)
    }

    fun isOAuthOrLoginUrl(url: String, host: String): Boolean {
        return redirectService.isOAuthOrLoginUrl(url, host)
    }

    fun isUrlPathBlocked(url: String): Boolean {
        return redirectService.isUrlPathBlocked(url)
    }

    fun isThirdPartyRedirectBlocked(
        currentUrl: String?,
        targetUrl: String,
        targetHost: String,
        openerHost: String?,
        settings: BrowserSettings?,
        isAppNav: Boolean,
        hasGesture: Boolean,
        hitTestResult: WebView.HitTestResult?,
    ): Boolean {
        return redirectService.isThirdPartyRedirectBlocked(
            currentUrl, targetUrl, targetHost, openerHost,
            settings, isAppNav, hasGesture, hitTestResult,
        )
    }

    fun shouldBlockScriptPopupNavigation(
        openerHost: String?,
        targetHost: String,
        isScriptPopup: Boolean,
    ): Boolean {
        return redirectService.shouldBlockScriptPopupNavigation(openerHost, targetHost, isScriptPopup)
    }

    fun shouldBlockPopup(
        currentHost: String,
        isUserGesture: Boolean,
    ): Boolean {
        return redirectService.shouldBlockPopup(currentHost, isUserGesture)
    }

    // ========================================================================
    // Injection methods
    // ========================================================================

    fun injectCosmeticFilters(
        context: Context,
        view: WebView?,
        url: String?,
        settings: BrowserSettings? = null,
    ) {
        cosmeticService.injectCosmeticFilters(
            context = context,
            view = view,
            url = url,
            settings = settings,
            policy = activePolicy,
        )
    }

    fun injectYouTubeAdBlock(view: WebView?, url: String?) {
        youTubeService.injectAdBlock(view, url)
    }

    fun isYouTubeUrl(url: String?): Boolean {
        return youTubeService.isYouTubeUrl(url)
    }

    // ========================================================================
    // Cookie banner management
    // ========================================================================

    fun addCookieBannerSelector(selector: String) {
        cookieBannerRemover.addBannerSelector(selector)
    }

    fun addCookieBannerSelectors(selectors: Collection<String>) {
        cookieBannerRemover.addBannerSelectors(selectors)
    }

    fun addCookieBannerProviderDomain(domain: String, selector: String) {
        cookieBannerRemover.addProviderDomain(domain, selector)
    }

    fun getCookieBannerCSS(url: String): String {
        val host = try {
            android.net.Uri.parse(url).host?.lowercase(Locale.US) ?: return ""
        } catch (e: Exception) {
            return ""
        }
        val docContext = DocumentContext(url = url, host = host)
        return cookieBannerRemover.generateBannerCss(docContext, activePolicy?.cookieBanner?.maxRules ?: 200)
    }

    // ========================================================================
    // WebSocket blocking management
    // ========================================================================

    fun addBlockedWsHost(host: String) {
        webSocketBlocker.addBlockedWsHost(host)
    }

    fun addBlockedWsHosts(hosts: Collection<String>) {
        webSocketBlocker.addBlockedWsHosts(hosts)
    }

    fun addWsPattern(pattern: String) {
        webSocketBlocker.addWsPattern(pattern)
    }

    // ========================================================================
    // State management
    // ========================================================================

    fun getPolicyVersion(): Int {
        return activePolicy?.policyVersion ?: 0
    }

    fun getActivePolicy(): AdBlockPolicy? = activePolicy

    fun syncNow(onComplete: (() -> Unit)? = null) {
        scope.launch {
            val result = syncEngine.sync()
            when (result) {
                is FilterSyncEngine.SyncResult.Success -> {
                    activePolicy = result.policy
                    loadLocalRules(getApplicationContext())
                    markSyncedNow()
                }
                else -> {}
            }
            onComplete?.invoke()
        }
    }

    fun updateUserWhitelist(domains: Set<String>) {
        pipeline.setUserWhitelist(domains)
    }

    fun resetStats() {
        stats.reset()
    }

    // ========================================================================
    // Private helpers
    // ========================================================================

    private val browserSettings: BrowserSettings?
        get() {
            return try {
                com.yue.browser.data.repository.SettingsRepositoryImpl.instance.settingsFlow.value
            } catch (e: Exception) {
                null
            }
        }

    private fun loadDefaultPolicy(): AdBlockPolicy {
        return AdBlockPolicy(
            policyVersion = 0,
            engineVersion = 1,
            profile = "balanced",
            network = NetworkPolicy(
                mode = com.yue.browser.data.adblock.config.BlockMode.BALANCED,
                thirdParty = com.yue.browser.data.adblock.config.ThirdPartyPolicy(
                    blockTrackers = true, blockAds = true, blockMalvertising = true,
                ),
                firstParty = com.yue.browser.data.adblock.config.FirstPartyPolicy(enabled = false),
                unknown = com.yue.browser.data.adblock.config.UnknownPolicy(
                    action = com.yue.browser.data.adblock.config.Action.ALLOW,
                ),
            ),
            navigation = NavigationPolicy(
                popup = com.yue.browser.data.adblock.config.PopupNavigationPolicy(
                    policy = com.yue.browser.data.adblock.config.PopupPolicy.SMART,
                ),
                redirect = com.yue.browser.data.adblock.config.RedirectPolicy(
                    maxChain = 3, thirdParty = com.yue.browser.data.adblock.config.Action.BLOCK,
                    sameSite = com.yue.browser.data.adblock.config.Action.ALLOW,
                    userGestureRequired = true, allowOAuth = true,
                ),
            ),
            cosmetic = com.yue.browser.data.adblock.config.CosmeticPolicy(
                enabled = true, strategy = "domain_aware",
                generic = com.yue.browser.data.adblock.config.GenericCosmeticConfig(maxRules = 500),
                iframe = com.yue.browser.data.adblock.config.IframeConfig(enabled = true),
            ),
            cookieBanner = CookieBannerPolicy(enabled = true, maxRules = 200),
            webSocket = WebSocketPolicy(blockTracking = true, blockAnalytics = true),
            scriptlet = com.yue.browser.data.adblock.config.ScriptletPolicy(enabled = true),
            youtube = com.yue.browser.data.adblock.config.YoutubePolicy(
                enabled = true, strategy = "adaptive",
                skipHosts = listOf("music.youtube.com"),
            ),
            antiAdblock = com.yue.browser.data.adblock.config.AntiAdblockPolicy(enabled = true),
            riskScoring = RiskScoringPolicy(
                blockThreshold = 80, warnThreshold = 50,
                signalScores = mapOf(
                    "BLOCKED_AD_DOMAIN" to 100,
                    "SUSPICIOUS_REDIRECT" to 40,
                    "RISKY_KEYWORD" to 30,
                    "SUSPICIOUS_POPUP" to 20,
                    "TRACKER_FOUND" to 30,
                    "MALVERTISING_DOMAIN" to 80,
                    "WEBSOCKET_TRACKER" to 40,
                    "ANTI_ADBLOCK_DETECTED" to 50,
                ),
            ),
        )
    }

    private fun loadAssetRules(context: Context) {
        try {
            // Load ad domains from curated list
            val adDomains = readAssetLines(context, "filters/ad_domains.txt")
            hostBlocker.addBlockedHosts(adDomains)

            // Server-verified judol domains (synced copy preferred, asset fallback)
            hostBlocker.addBlockedHosts(
                com.yue.browser.data.adblock.RuleFiles.lines(
                    context, "host_domains.txt", "filters/host_domains.txt",
                ),
            )

            // Parse easylist.txt for domain-blocking patterns (||domain.com^)
            val easylistDomains = parseHostPatternsFromList(context, "adblock/easylist.txt")
            hostBlocker.addBlockedHosts(easylistDomains)

            // Parse abpindo.txt for domain-blocking patterns
            val abpindoDomains = parseHostPatternsFromList(context, "adblock/abpindo.txt")
            hostBlocker.addBlockedHosts(abpindoDomains)

            // Add hardcoded fallback domains
            hostBlocker.addBlockedHosts(fallbackAdHosts)

            // Whitelist — Google Funding Choices & consent-related domains
            // Must allow so consent modal iframes can load (Spotify, publishers, etc.)
            whitelistChecker.addWhitelistHosts(listOf(
                "html-load.com", "html-load.cc", "css-load.com",
                "content-loader.com", "img-load.com",
                // Google Funding Choices — consent popup iframe provider
                "fundingchoices.google.com",
                "www-fundingchoices.google.com",
                // Google consent/preferences endpoints
                "adssettings.google.com",
                "consent.google.com",
                "consent.google.com",
            ))

            // WebSocket tracking domains
            webSocketBlocker.addBlockedWsHosts(listOf(
                "analytics.google.com", "tracking.google.com",
                "analytics.facebook.com", "analytics.twitter.com",
                "hotjar.com", "mouseflow.com", "luckyorange.com",
                "mixpanel.com", "segment.io", "amplitude.com",
                "fullstory.com", "logrocket.com", "sentry.io",
            ))

            // Anti-adblock domains
            antiAdblockBypass.addAntiAdblockDomains(listOf(
                "blockadblock.com", "blockads.net", "fuckadblock.com",
                "adblockdetector.com", "detectadblock.com",
            ))

            // Load cosmetic selectors
            cosmeticEngine.addGenericSelectors(readAssetLines(context, "filters/default_generic_selectors.txt"))

            // Load keywords
            keywordDetector.addStrictKeywords(readAssetLines(context, "filters/gambling_strict.txt"))
            keywordDetector.addModerateKeywords(readAssetLines(context, "filters/gambling_moderate.txt"))

            Log.d(TAG, "Loaded asset rules: hosts=${hostBlocker.size()}")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load asset rules", e)
        }
    }

    private fun loadCookieBannerSelectors(context: Context) {
        try {
            val selectors = readAssetLines(context, "filters/cookie_banner_selectors.txt")
            cookieBannerRemover.addBannerSelectors(selectors)

            val cookieSelectors = listOf(
                "[data-cookiebanner]", "[data-cookie-banner]", "[data-gdpr]", "[data-consent]",
                "[class*='cookie-banner']", "[class*='cookie_banner']", "[class*='CookieBanner']",
                "[class*='gdpr-banner']", "[class*='consent-banner']", "[class*='cookie-notice']",
                "[class*='CookieNotice']",
                "#onetrust-banner-sdk", "#onetrust-consent-sdk", "#cookie-banner", "#cookieBanner",
                "#cookie_notice", "#cookieNotice",
                ".cookie-banner", ".CookieBanner", ".cookie-banner-wrapper", ".CookieBannerWrapper",
                ".gdpr-banner", ".consent-banner", ".cookie-notice", ".CookieNotice",
                ".banner-cookie", ".cookie-banner-v2", ".cookie-alert", ".cookie-popup", ".cookie-popup2",
                "[aria-label*='cookie' i]", "[aria-label*='consent' i]", "[aria-label*='GDPR' i]",
                "[aria-label*='privacy' i]",
                "[data-testid*='cookie' i]", "[data-testid*='consent' i]", "[data-testid*='gdpr' i]",
                "[role='dialog'][aria-label*='cookie' i]", "[role='dialog'][aria-label*='consent' i]",
                ".trustarc", ".truste", ".cookiebot", ".CookieBot",
                ".optanon-alert-box-wrapper", ".optanon-popup-wrapper",
                ".osano-cm-window", ".klaro-popup", ".klaro-notice",
                ".cookie-law-info-bar", "#cookie-law-info-extra-info",
                ".cc-window", ".cc-message", ".compliance-container", ".compliance-banner",
                "[class*='cookie-consent' i]", "[class*='cookieconsent' i]",
                "[id*='cookie-consent' i]", "[id*='cookieconsent' i]",
                ".cookie-consent-banner",
            )
            cookieBannerRemover.addBannerSelectors(cookieSelectors)

            Log.d(TAG, "Loaded cookie banner selectors: ${cookieBannerRemover.size()}")
        } catch (e: Exception) {
            Log.w(TAG, "Cookie banner selectors not found in assets", e)
        }
    }

    private fun loadGeneralAdSelectors() {
        val adSelectors = listOf(
            // === SELECTORS PALING SPESIFIK IKLAN SAJA ===
            // Hindari substring generik seperti [class*='ad-'] yang match adapter/address/admin.

            // Exact ad container patterns (spesifik iklan)
            "[class*='advertisement']", "[class*='advertise']",
            // Overlay/popup ad (spesifik iklan — bukan dialog/modal normal)
            "[class*='popup-ad']", "[class*='popupAd']", "[class*='popunder']",
            "[class*='popup-advert']", "[class*='overlay-ad']", "[class*='overlayAd']",
            "[class*='floating-ad']", "[class*='floatingAd']", "[class*='floating_ad']",
            "[class*='sticky-ad']", "[class*='stickyAd']", "[class*='sticky_ad']",
            "[class*='banner-ad']", "[class*='bannerAd']", "[class*='banner_ad']",
            "[class*='top-ad']", "[class*='topAd']", "[class*='bottom-ad']", "[class*='bottomAd']",
            "[class*='side-ad']", "[class*='sideAd']", "[class*='sidebar-ad']", "[class*='sidebarAd']",
            "[class*='interstitial']", "[class*='Interstitial']",
            "[class*='lightbox-ad']", "[class*='lightboxAd']",
            "[class*='modal-ad']", "[class*='modalAd']",
            "[class*='popin']", "[class*='pop-out']", "[class*='popout']",
            "[class*='exit-intent']", "[class*='exitIntent']",
            "[class*='entry-ad']", "[class*='entryAd']",
            // Ad platform/network containers (brand names iklan)
            "[class*='ad-frame']", "[class*='adFrame']", "[class*='ad_frame']",
            "[class*='ads-frame']", "[class*='adsFrame']",
            "[id*='ad-frame']", "[id*='adFrame']", "[id*='ad_frame']",
            "[class*='google-ad']", "[class*='googleAd']",
            "[class*='doubleclick']", "[class*='DoubleClick']",
            "[class*='adsense']", "[class*='AdSense']", "[class*='Adsense']",
            "[class*='adserver']", "[class*='AdServer']",
            "[class*='adtech']", "[class*='AdTech']",
            "[class*='taboola']", "[class*='outbrain']", "[class*='mgid']",
            "[class*='contentad']", "[class*='revcontent']",
            "[class*='zemanta']", "[class*='zemantahub']",
            // Exact ad CSS class names (bukan substring)
            ".ad-slot", ".adSlot", ".ad_slot", ".ads-slot", ".adsSlot",
            ".ad-container", ".adContainer", ".ad_container",
            ".advertisement", ".advertisement-wrapper",
            ".ad-wrapper", ".adWrapper", ".ad_wrapper",
            ".ads-wrapper", ".adsWrapper", ".ads_wrapper",
            ".sponsored-content", ".sponsoredContent",
            // Data attribute selectors (spesifik iklan via atribut data-ad*)
            "[data-ad]", "[data-ad-slot]", "[data-ad-sizes]", "[data-ad-client]",
            "[data-ad-format]", "[data-ad-layout]",
            "[data-google-query-id]", "[data-google-ad-client]",
            "[data-gpt-slot]", "[data-gpt-ad-unit-path]", "[data-gpt-size]",
            "[data-ad-platform]", "[data-ad-platform-client]",
            "[data-ad-server]", "[data-ad-type]",
            "[data-ad-refresh]", "[data-ad-position]",
            "[data-ad-zone]", "[data-ad-name]",
            "[data-sponsored=\"true\"]", "[data-ad=\"true\"]",
            "[data-type=\"ad\"]", "[data-type=\"advertisement\"]",
            // ARIA patterns (accessible advertisement markers)
            "[role='region'][aria-label*='ad' i]",
            "[aria-label*='advertisement' i]",
            "[aria-label*='sponsored' i]",
            "[aria-label*='ad unit' i]",
            "[aria-label*='ad slot' i]",
            // Video ad specific
            "[class*='video-ad']", "[class*='videoAd']",
            "[class*='pre-roll-ad']", "[class*='preroll-ad']",
            // Google Publisher Tags (spesifik)
            "[id*='div-gpt-ad']", "[class*='div-gpt-ad']",
            "[class*='adsbygoogle']",
            "[class*='mgid-']", "[class*='mgid_']",
            "[class*='revcontent-']", "[class*='revcontent_']",
            "[class*='outbrain-']", "[class*='outbrain_']",
            "[class*='taboola-']", "[class*='taboola_']",
        )
        cookieBannerRemover.addGeneralAdSelectors(adSelectors)

        Log.d(TAG, "Loaded general ad selectors: ${cookieBannerRemover.size()}")
    }

    private fun loadLocalRules(context: Context) {
        val rulesDir = File(context.filesDir, "adblock/rules")
        if (!rulesDir.exists()) return

        try {
            hostBlocker.clearHosts()

            // clearHosts() wipes ALL layers — rebuild the base layers first:
            // bundled ad_domains + hardcoded fallbacks + GitHub remote loader cache.
            hostBlocker.addBlockedHosts(readAssetLines(context, "filters/ad_domains.txt"))
            hostBlocker.addBlockedHosts(fallbackAdHosts)
            remoteLoader.addCachedHosts()

            val adDomainsFile = File(rulesDir, "ad_domains.txt")
            if (adDomainsFile.exists()) {
                val domains = adDomainsFile.readLines()
                    .map { it.trim().lowercase(Locale.US) }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
                hostBlocker.addBlockedHosts(domains)
            }

            val judolDomainsFile = File(rulesDir, "host_domains.txt")
            if (judolDomainsFile.exists()) {
                val domains = judolDomainsFile.readLines()
                    .map { it.trim().lowercase(Locale.US) }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
                hostBlocker.addBlockedHosts(domains)
            }

            val easylistDomains = parseHostPatternsFromFile(File(rulesDir, "easylist.txt"))
            hostBlocker.addBlockedHosts(easylistDomains)

            val abpindoDomains = parseHostPatternsFromFile(File(rulesDir, "abpindo.txt"))
            hostBlocker.addBlockedHosts(abpindoDomains)

            val whitelistFile = File(rulesDir, "whitelist.txt")
            if (whitelistFile.exists()) {
                hostBlocker.clearWhitelist()
                val hosts = whitelistFile.readLines()
                    .map { it.trim().lowercase(Locale.US) }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
                whitelistChecker.addWhitelistHosts(hosts)
            }

            val cosmeticFile = File(rulesDir, "cosmetic_selectors.txt")
            if (cosmeticFile.exists()) {
                cosmeticEngine.addGenericSelectors(
                    cosmeticFile.readLines()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.startsWith("#") }
                )
            }

            val cookieBannerFile = File(rulesDir, "cookie_banner_selectors.txt")
            if (cookieBannerFile.exists()) {
                cookieBannerRemover.addBannerSelectors(
                    cookieBannerFile.readLines()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.startsWith("#") }
                )
            }

            // Reload judol keywords — prefer synced rulesDir copies, fallback assets
            keywordDetector.clear()
            keywordDetector.addStrictKeywords(
                com.yue.browser.data.adblock.RuleFiles.lines(context, "gambling_strict.txt", "filters/gambling_strict.txt")
            )
            keywordDetector.addModerateKeywords(
                com.yue.browser.data.adblock.RuleFiles.lines(context, "gambling_moderate.txt", "filters/gambling_moderate.txt")
            )
            blockingService.reloadJudolKeywords()

            Log.d(TAG, "Loaded local rules: hosts=${hostBlocker.size()}")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load local rules", e)
        }
    }

    private fun parseHostPatternsFromFile(file: File): List<String> {
        if (!file.exists()) return emptyList()
        return try {
            val hostSet = mutableSetOf<String>()
            file.useLines { lines ->
                lines.forEach { line ->
                    val domain = extractDomainFromAdBlockPattern(line)
                    if (domain != null) hostSet.add(domain)
                }
            }
            hostSet.toList()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse host patterns from ${file.name}: ${e.message}")
            emptyList()
        }
    }

    private fun readAssetLines(context: Context, path: String): List<String> {
        return try {
            context.assets.open(path)
                .bufferedReader()
                .readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Parse domain-blocking patterns from adblock filter lists.
     *
     * Hanya menerima pattern yang jelas domainnya:
     *   - ||domain.com^       → exact host match (paling umum)
     *   - |https://domain.com/ → anchored URL
     *   - |http://domain.com/  → anchored URL
     *   - domain.com^          → end-anchored host
     *   - domain.com           → plain domain (hanya jika valid FQDN)
     *
     * MENOLAK pattern yang ambigu:
     *   - @@domain.com^        → exception (bukan block)
     *   - domain.com##.ad      → cosmetic selector (bukan host block)
     *   - wildcard URL pattern (bukan host)
     *   - path-only pattern
     *   - domain.com$script    → resource-type modifier (tidak di-parse jadi host)
     *
     * Menghasilkan hostname lowercase (tanpa port, tanpa path).
     */
    private fun extractDomainFromAdBlockPattern(line: String): String? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("!") || trimmed.startsWith("#")) return null

        // Exception rule — bukan block
        if (trimmed.startsWith("@@")) return null

        // Cosmetic selector — bukan host block
        if (trimmed.contains("##") || trimmed.contains("###")) return null

        val raw = trimmed.substringBefore('$')
        if (raw.isEmpty()) return null

        val domain = when {
            // Pattern: ||domain.com^ (host-anchored, exact match)
            raw.startsWith("||") && raw.endsWith("^") -> {
                val d = raw.removePrefix("||").removeSuffix("^")
                if (d.contains("/") || d.contains("*") || d.contains("?")) return null
                d
            }
            // Pattern: |https://domain.com/ atau |http://domain.com/
            raw.startsWith("|https://") || raw.startsWith("|http://") -> {
                val url = raw.removePrefix("|")
                val host = try { android.net.Uri.parse(url).host } catch (_: Exception) { null }
                host ?: return null
            }
            // Pattern: |domain.com^ (anchored host)
            raw.startsWith("|") && raw.endsWith("^") -> {
                val d = raw.removePrefix("|").removeSuffix("^")
                if (d.contains("/") || d.contains("*")) return null
                d
            }
            // Pattern: domain.com^ (end-anchored host)
            raw.endsWith("^") && !raw.startsWith("|") && !raw.startsWith("||") -> {
                val d = raw.removeSuffix("^")
                if (d.contains("/") || d.contains("*") || d.contains("?")) return null
                d
            }
            // Pattern: domain.com (plain domain, tanpa prefix/suffix pattern apa pun)
            // Hanya terima jika murni FQDN — tidak ada path, wildcard, scheme
            !raw.startsWith("|") && !raw.startsWith("||") &&
                !raw.startsWith("*") && !raw.contains("/") &&
                raw.contains(".") && !raw.contains("*") && !raw.contains("?") &&
                !raw.contains(":") && !raw.contains("^") -> {
                raw
            }
            else -> return null
        }

        // Final validation: harus berupa hostname yang valid
        val lower = domain.lowercase(Locale.US)
        if (!isValidHostname(lower)) return null
        return lower
    }

    /**
     * Validasi hostname sederhana: harus punya minimal satu dot, tidak ada
     * karakter berbahaya, dan TLD-nya terlihat valid (bukan angka saja).
     */
    private fun isValidHostname(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        if (!host.contains(".")) return false
        if (host.startsWith(".") || host.endsWith(".")) return false
        if (host.contains("..")) return false
        // Hanya izinkan alphanumeric, dot, hyphen
        if (!host.all { it.isLetterOrDigit() || it == '.' || it == '-' }) return false
        // Tiap label tidak boleh kosong atau lebih dari 63 chars
        val labels = host.split('.')
        for (label in labels) {
            if (label.isEmpty() || label.length > 63) return false
            if (label.startsWith('-') || label.endsWith('-')) return false
        }
        // TLD harus punya minimal 2 huruf dan bukan angka semua
        val tld = labels.lastOrNull() ?: return false
        if (tld.length < 2) return false
        if (tld.all { it.isDigit() }) return false
        return true
    }

    private fun parseHostPatternsFromList(context: Context, path: String): List<String> {
        return try {
            val hostSet = mutableSetOf<String>()
            context.assets.open(path).bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    val domain = extractDomainFromAdBlockPattern(line)
                    if (domain != null) hostSet.add(domain)
                }
            }
            Log.d(TAG, "Parsed ${hostSet.size} host patterns from $path")
            hostSet.toList()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse host patterns from $path: ${e.message}")
            emptyList()
        }
    }
}

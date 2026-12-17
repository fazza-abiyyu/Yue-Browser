package com.yue.browser.data.engine

import android.webkit.WebViewClient
import android.webkit.WebView
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.graphics.Bitmap
import com.yue.browser.BuildConfig
import com.yue.browser.R
import com.yue.browser.data.adblock.AdBlockEngine
import com.yue.browser.data.adblock.JudolContentScanner
import com.yue.browser.data.adblock.JudolReportQueue
import com.yue.browser.data.adblock.JudolVerdict
import java.io.ByteArrayInputStream
import java.util.Locale

/**
 * One pending external-app prompt, emitted by the WebView client and rendered
 * as a themed Compose modal by the UI layer. The deep-link URL (which may
 * carry a login token/code) is deliberately NOT part of this request: the UI
 * only ever sees the resolved app label/package, and the URL is used only by
 * [onConfirm] in this layer.
 */
data class ExternalAppPromptRequest(
    val tabId: String,
    val appLabel: String?,
    val packageName: String?,
    val onConfirm: () -> Unit,
    val onCancel: () -> Unit,
)

class SystemWebViewClient(
    private val context: android.content.Context,
    private val session: SystemWebViewSession,
    private val settingsRepository: com.yue.browser.domain.repository.SettingsRepository,
    private val isPrivate: Boolean
) : WebViewClient() {

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    // Judol prompt rendering is owned by the Compose UI layer (themed modal);
    // this client only emits JudolPromptRequest via session.judolPromptCallback.

    private val wechatHosts = listOf(
        "weixin.qq.com", "open.weixin.qq.com", "login.weixin.qq.com",
        "pay.weixin.qq.com", "mp.weixin.qq.com", "wx.qq.com",
        "accounts.weixin.qq.com", "api.weixin.qq.com",
        "wechat.com", "open.wechat.com"
    )

    // External-scheme (deep link) handling: callback login seperti
    // `myapp://auth?token=...` / `intent://...` HARUS bisa balik ke app saat
    // user sendiri yang menekan tombolnya ("kembali ke aplikasi"), tapi
    // redirect otomatis dari iklan/script (tanpa gesture) harus diblokir
    // saat "Block External App Redirects" aktif. Karena itu kebijakannya
    // berbasis gesture, bukan blokir total.
    private var lastGestureNavigationAt = 0L
    private var lastTrustedGestureNavigationAt = 0L
    private var lastExternalSchemeToastAt = 0L
    private var externalPromptDialog: android.app.AlertDialog? = null
    private var externalPromptOpened = false
    private var externalPromptPending = false
    private var lastDeclinedExternalUrl: String? = null
    private var lastDeclinedExternalAt = 0L

    private fun showExternalSchemeToast(resId: Int) {
        val now = System.currentTimeMillis()
        if (now - lastExternalSchemeToastAt < 3000) return
        lastExternalSchemeToastAt = now
        mainHandler.post {
            android.widget.Toast.makeText(context, resId, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun findActivity(ctx: android.content.Context?): android.app.Activity? {
        var c = ctx
        while (c != null) {
            if (c is android.app.Activity) return c
            c = (c as? android.content.ContextWrapper)?.baseContext
        }
        return null
    }

    // Nama + package app tujuan untuk modal konfirmasi. URL aslinya (yang
    // bisa membawa token/code) tidak pernah diteruskan ke UI — hanya hasil
    // resolusi ini yang boleh tampil. (label, package) sama-sama null bila
    // tidak ada app terpasang yang bisa di-resolve.
    private fun resolveExternalAppInfo(url: String): Pair<String?, String?> {
        try {
            val intent = if (url.startsWith("intent:")) {
                android.content.Intent.parseUri(url, android.content.Intent.URI_INTENT_SCHEME)
            } else {
                android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
            }
            @Suppress("DEPRECATION")
            val resolved = context.packageManager.resolveActivity(intent, 0)
            if (resolved != null) {
                val label = resolved.loadLabel(context.packageManager)?.toString()
                val pkg = resolved.activityInfo?.packageName
                if (!label.isNullOrBlank() || !pkg.isNullOrBlank()) {
                    return (label?.takeIf { it.isNotBlank() } to pkg?.takeIf { it.isNotBlank() })
                }
            }
            val pkg = intent.`package`
            if (!pkg.isNullOrBlank()) {
                val info = context.packageManager.getApplicationInfo(pkg, 0)
                val pkgLabel = info.loadLabel(context.packageManager).toString()
                return (pkgLabel.takeIf { it.isNotBlank() } ?: pkg) to pkg
            }
        } catch (_: Exception) {
            // tidak ter-resolve: UI menampilkan label generik dari string resource
        }
        return null to null
    }

    // Tap yang ambigu — bukan keran anchor asli (fake button iklan: div/overlay
    // `onclick`, tombol berscript, atau redirect JS yang menumpang tap) — tidak
    // diloloskan diam-diam dan tidak diblokir mentah-mentah: user yang memutuskan
    // dengan melihat nama app tujuannya. URL asli (termasuk token) baru dipakai
    // kalau user menekan "Buka"; batal = navigasi tetap consumed, token tidak bocor.
    private fun promptExternalScheme(url: String, view: WebView?): Boolean {
        if (externalPromptDialog?.isShowing == true) return true
        // URL yang baru saja ditolak user tidak ditanya ulang selama 30 detik —
        // halaman fake-button yang mengulang redirect-nya tidak bisa spam dialog.
        if (url == lastDeclinedExternalUrl &&
            System.currentTimeMillis() - lastDeclinedExternalAt < 30_000
        ) {
            showExternalSchemeToast(com.yue.browser.R.string.external_app_redirect_blocked)
            return true
        }
        // Jalur utama: modal Compose bertema (light/dark + i18n) lewat session
        // callback — pola yang sama dengan judol prompt. Request-nya tidak
        // membawa URL/token sama sekali, hanya nama + package app tujuan.
        val composeCallback = session.externalAppPromptCallback
        if (composeCallback != null) {
            if (externalPromptPending) return true
            externalPromptPending = true
            val (appLabel, packageName) = resolveExternalAppInfo(url)
            composeCallback(
                ExternalAppPromptRequest(
                    tabId = session.id,
                    appLabel = appLabel,
                    packageName = packageName,
                    onConfirm = {
                        externalPromptPending = false
                        launchExternalScheme(url, view)
                    },
                    onCancel = {
                        externalPromptPending = false
                        lastDeclinedExternalUrl = url
                        lastDeclinedExternalAt = System.currentTimeMillis()
                    }
                )
            )
            return true
        }

        // Fallback native dialog bila callback UI tidak terpasang (session di
        // luar jalur repository). Pesannya hanya nama app — tidak ada URL.
        val activity = findActivity(view?.context ?: context)
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            // Tidak ada Activity untuk dialog — lebih aman diblokir + diberi tahu
            // daripada diloloskan diam-diam.
            android.util.Log.d("SystemWebViewClient", "No activity for external prompt, blocked: $url")
            showExternalSchemeToast(com.yue.browser.R.string.external_app_redirect_blocked)
            return true
        }
        externalPromptOpened = false
        val dialog = android.app.AlertDialog.Builder(activity)
            .setTitle(com.yue.browser.R.string.external_app_prompt_title)
            .setMessage(activity.getString(com.yue.browser.R.string.external_app_prompt_message, resolveExternalAppInfo(url).first ?: activity.getString(com.yue.browser.R.string.external_app_prompt_unknown)))
            .setPositiveButton(com.yue.browser.R.string.external_app_prompt_open) { _, _ ->
                externalPromptOpened = true
                launchExternalScheme(url, view)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        externalPromptDialog = dialog
        dialog.setOnDismissListener {
            if (externalPromptDialog === dialog) externalPromptDialog = null
            if (!externalPromptOpened) {
                lastDeclinedExternalUrl = url
                lastDeclinedExternalAt = System.currentTimeMillis()
            }
        }
        dialog.show()
        return true
    }

    // Callback login punya bentuk khas: segmen path auth/callback/login/oauth,
    // host auth/login, atau param code/token di halaman login. Deep link biasa
    // (Shopee/Lazada/Play Store/dll.) tidak punya ciri ini — makanya mereka
    // tidak boleh lolos silent hanya karena ditap, itu yang bikin tap tidak
    // sengaja langsung membuka app tujuan.
    private fun isAuthCallbackDestination(url: String, currentPageLogin: Boolean): Boolean {
        try {
            val uri = android.net.Uri.parse(url)
            var scheme = uri.scheme?.lowercase(Locale.US) ?: ""
            var host = uri.host?.lowercase(Locale.US) ?: ""
            var path = (uri.path ?: "").lowercase(Locale.US)
            var paramNames = uri.queryParameterNames.map { it.lowercase(Locale.US) }.toSet()
            if (scheme == "intent") {
                val data = android.content.Intent.parseUri(url, android.content.Intent.URI_INTENT_SCHEME).data
                if (data != null) {
                    scheme = data.scheme?.lowercase(Locale.US) ?: scheme
                    host = data.host?.lowercase(Locale.US) ?: host
                    path = (data.path ?: "").lowercase(Locale.US)
                    paramNames = paramNames + data.queryParameterNames.map { it.lowercase(Locale.US) }
                }
            }
            val segments = path.split('/').filter { it.isNotEmpty() }
            val coreAuthSegments = setOf(
                "auth", "authenticate", "authentication", "callback", "login", "log-in",
                "signin", "sign-in", "oauth", "oauth2", "sso", "authorize"
            )
            if (segments.any { it in coreAuthSegments }) return true
            if (host.contains("auth") || host.contains("login") || host.contains("callback") ||
                host.contains("sso") || scheme.contains("auth") || scheme.contains("login")
            ) return true
            val authParams = setOf(
                "code", "access_token", "auth_token", "authtoken", "id_token", "ticket",
                "token", "sso_token", "login_token", "session_token", "auth"
            )
            val hasAuthParam = paramNames.any { it in authParams }
            if (hasAuthParam && segments.any { it == "redirect" || it == "return" || it == "verify" || it == "done" || it == "complete" }) return true
            if (hasAuthParam && currentPageLogin) return true
            // Pasangan code+state adalah tanda tangan OAuth yang khas.
            if (paramNames.contains("code") && paramNames.contains("state")) return true
            return false
        } catch (_: Exception) {
            return false
        }
    }

    private fun launchExternalScheme(url: String, view: WebView?): Boolean {
        val baseIntent = try {
            if (url.startsWith("intent:")) {
                android.content.Intent.parseUri(url, android.content.Intent.URI_INTENT_SCHEME)
            } else {
                android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
            }
        } catch (e: Exception) {
            android.util.Log.d("SystemWebViewClient", "Failed to parse external URI: $url", e)
            null
        }
        if (baseIntent == null) {
            showExternalSchemeToast(com.yue.browser.R.string.external_app_not_found)
            return true
        }
        // Konvensi Chrome untuk intent://: kalau app tujuan tidak terpasang,
        // muat S.browser_fallback_url di WebView alih-alih diam saja.
        val fallbackUrl = baseIntent.getStringExtra("browser_fallback_url")
        baseIntent.component = null
        if (baseIntent.action.isNullOrBlank()) {
            baseIntent.action = android.content.Intent.ACTION_VIEW
        }
        baseIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)

        fun attempt(withBrowsable: Boolean): Boolean {
            val attemptIntent = android.content.Intent(baseIntent)
            if (withBrowsable) {
                attemptIntent.addCategory(android.content.Intent.CATEGORY_BROWSABLE)
            } else {
                // Deep link aplikasi tidak selalu mendeklarasikan BROWSABLE
                // (mis. activity callback auth internal) — intent berkategori
                // BROWSABLE akan gagal resolve untuk mereka, jadi coba lagi polos.
                attemptIntent.removeCategory(android.content.Intent.CATEGORY_BROWSABLE)
            }
            return try {
                context.startActivity(attemptIntent)
                true
            } catch (e: android.content.ActivityNotFoundException) {
                false
            } catch (e: Exception) {
                android.util.Log.d("SystemWebViewClient", "Failed to start external intent for: $url", e)
                false
            }
        }

        if (attempt(true) || attempt(false)) return true

        if (!fallbackUrl.isNullOrBlank() &&
            (fallbackUrl.startsWith("http://") || fallbackUrl.startsWith("https://"))
        ) {
            android.util.Log.d("SystemWebViewClient", "No app for external link, loading browser_fallback_url: $fallbackUrl")
            view?.post { view.loadUrl(fallbackUrl) }
        } else {
            android.util.Log.d("SystemWebViewClient", "No activity for external link: $url")
            showExternalSchemeToast(com.yue.browser.R.string.external_app_not_found)
        }
        return true
    }

    /**
     * Return true kalau navigasi ini ditangani/dikonsumsi di sini.
     * Scheme web (http/https/about/yue) dan blob:/data: dibiarkan ke WebView
     * (return false) — blob: ditangani DownloadListener, bukan intent.
     */
    private fun interceptExternalScheme(
        url: String,
        hasGesture: Boolean,
        isForMainFrame: Boolean,
        view: WebView?,
        hitTestResult: WebView.HitTestResult?
    ): Boolean {
        if (url.startsWith("http://") || url.startsWith("https://") ||
            url.startsWith("about:") || url.startsWith("yue://") ||
            url.startsWith("blob:") || url.startsWith("data:")
        ) {
            return false
        }
        // App hanya boleh dibuka dari frame utama. Iframe iklan adalah jalur
        // hijack klasik ("lanjutkan di aplikasi") — tidak pernah sah untuk
        // callback login, yang selalu top-level.
        if (!isForMainFrame) {
            android.util.Log.d("SystemWebViewClient", "Blocked external scheme from subframe: $url")
            return true
        }
        val settings = settingsRepository.settingsFlow.value
        if (!settings.isBlockExternalAppRedirectsEnabled) {
            return launchExternalScheme(url, view)
        }

        val now = System.currentTimeMillis()

        // Gesture saja TIDAK cukup: fake button iklan (overlay Play/Download
        // palsu, div `onclick`, click-anywhere hijack) juga ditap user sehingga
        // hasGesture-nya true. Yang benar-benar "user menekan link ini" hanya
        // tap pada anchor asli yang href-nya sama persis dengan URL tujuan —
        // sinyal yang sama dengan isRealLink di RedirectService.
        val isAnchorTap = hasGesture && hitTestResult != null &&
            (hitTestResult.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                hitTestResult.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) &&
            hitTestResult.extra == url

        // Anchor sekalipun tidak dipercaya kalau halamannya sendiri sudah
        // terverdict iklan/judol/shortener oleh adblock — di situlah fake
        // button "dual directed" tinggal (tampilannya aplikasi, href-nya iklan).
        val currentUrl = view?.url ?: session.url
        val currentPageBlocked = currentUrl.startsWith("http") &&
            AdBlockEngine.isUrlRedirectingToBlocked(context, currentUrl, settings)

        // Rantai redirect server (302) dari tap anchor terpercaya / halaman
        // login: hop terakhir kehilangan flag gesture-nya, jadi window
        // transient dari gesture terpercaya itulah yang diloloskan.
        val trustedChain = !hasGesture && now - lastTrustedGestureNavigationAt < 10_000

        // Lolos DIAM-DIAM hanya untuk callback login — satu-satunya deep link
        // yang memang harus balik ke app tanpa friksi. Anchor tap biasa ke
        // Shopee/Lazada/Play Store/facebook adalah penyebab "tidak sengaja
        // kebuka app-nya": bentuknya anchor asli, tapi bukan auth, jadi
        // mereka jatuh ke dialog konfirmasi di bawah. Skema utilitas sistem
        // (tel:, mailto:, geo:) tetap silent karena memang aksi sistem yang
        // dituju tap itu, bukan promosi app.
        val currentPageLogin = currentUrl.startsWith("http") &&
            AdBlockEngine.isOAuthOrLoginUrl(
                currentUrl,
                try { android.net.Uri.parse(currentUrl).host ?: "" } catch (_: Exception) { "" }
            )
        val isAuthCallback = isAuthCallbackDestination(url, currentPageLogin)
        val schemeOnly = try { android.net.Uri.parse(url).scheme?.lowercase(Locale.US) ?: "" } catch (_: Exception) { "" }
        val isUtilityScheme = schemeOnly in setOf("tel", "sms", "smsto", "mailto", "geo")

        // Callback auth yang berasal dari halaman login sendiri juga silent:
        // setelah login provider selesai (Google/Facebook/dll.), halaman
        // hasil login me-redirect via JS ke scheme aplikasi (mis.
        // `…://loginResult?token=…`) — bukan tap, bukan anchor, dan bisa
        // belasan detik setelah consent, jadi window gesture tidak menolong.
        // Kombinasi "destination berbentuk auth + halaman asal adalah halaman
        // login" adalah sinyal yang cukup; app-link biasa dari halaman login
        // tetap tidak lolos karena destination-nya bukan auth.
        if (!currentPageBlocked &&
            ((isUtilityScheme && isAnchorTap) ||
                (isAuthCallback && (isAnchorTap || trustedChain || currentPageLogin)))
        ) {
            return launchExternalScheme(url, view)
        }

        // Ada tap (langsung atau baru saja), tapi bukan callback login
        // terpercaya: fake button berscript, tombol JS, redirect JS yang
        // menumpang tap, anchor di halaman terblokir, atau deep link aplikasi
        // biasa (Shopee/Lazada/Play Store) yang diketuk tidak sengaja.
        // Minta konfirmasi user — nama app tujuan ditampilkan supaya
        // penyamaran dan tujuan sebenarnya terlihat sebelum app kebuka.
        val userTappedRecently = hasGesture || now - lastGestureNavigationAt < 10_000
        if (userTappedRecently) {
            android.util.Log.d("SystemWebViewClient", "Prompting for ambiguous external scheme tap: $url anchorTap=$isAnchorTap currentPageBlocked=$currentPageBlocked")
            return promptExternalScheme(url, view)
        }

        // Murni otomatis tanpa tap sama sekali: blokir.
        android.util.Log.d("SystemWebViewClient", "Blocked automatic external app redirect: $url")
        showExternalSchemeToast(com.yue.browser.R.string.external_app_redirect_blocked)
        return true
    }

    // Whitelist for static content CDNs used by legitimate streaming sites.
    // These host both site code (JS/CSS chunks) and ad code. Blocking the
    // entire host breaks site layout — instead we selectively block only
    // explicit ad resource paths inside shouldInterceptRequest logic below.
    // Matching Brave's approach: host-level blocking for pure ad networks only;
    // multi-purpose CDNs get path-level filtering.
    private val staticCdnHosts = setOf(
        "cdnsolutions.media", "static.cdnsolutions.media",
        // Asset chunks from any commonly-used multi-purpose CDNs are handled below
    )

    private val knownAdHosts = setOf(
        "doubleclick.net", "googlesyndication.com",
        "googleads.g.doubleclick.net", "pagead2.googlesyndication.com",
        // IMPORTANT: Remove global host-level blocks for domains that ALSO
        // serve non-ad functionality needed by the site. This is how Brave
        // avoids layout breakage — block explicit ad URL patterns instead.
        // - adservice.google.com: also used by Google Funding Choices
        //   (consent iframe). Global block → Funding Choices iframe fails,
        //   sites fall back to inline content (Spotify case).
        // - google-analytics.com / googletagmanager.com: these ARE pure
        //   tracking/ads so they remain blocked below if we had them.
        //   (currently not in list to keep existing behavior; add when needed.)
        "tpc.googlesyndication.com", "pagead2.doubleclick.net",
        "ad.doubleclick.net", "securepubads.g.doubleclick.net",
        "pubads.g.doubleclick.net", "pagead2.googlesyndication.com",
        // Video outstream ads and sponsored player networks
        "teads.tv", "teads.com", "a.teads.tv", "aniview.com", "cdn.aniview.com",
        "player.aniview.com", "connatix.com", "elements.connatix.com", "cnx.io",
        "api.cnx.io", "primis.tech", "primis.tv", "live.primis.tech", "ex.co",
        "player.ex.co", "vidoomy.com", "playwire.com", "config.playwire.com",
        "spotxchange.com", "spotx.tv", "springserve.com", "anyclip.com",
        "player.anyclip.com", "tremorvideo.com", "brid.tv", "services.brid.tv",
        "video-clump.com", "taboola.com", "taboolasyndication.com",
        "cdn.taboola.com", "trc.taboola.com", "api.taboola.com",
        "trc.taboolasyndication.com", "outbrain.com", "outbrainimg.com",
        "widgets.outbrain.com", "log.outbrain.com", "odb.outbrain.com",
        "mgid.com", "servicer.mgid.com", "jsc.mgid.com", "mgid.ru",
        "revcontent.com", "assets.revcontent.com", "trends.revcontent.com",
        "adblade.com", "web.adblade.com", "content.ad", "api.content.ad",
        "zedo.com", "zedo.net", "popads.net", "popcash.net", "propellerads.com",
        "adsterra.com", "exoclick.com", "juicyads.com", "innity.com", "innity.net",
        "yieldmo.com", "gumgum.com", "undertone.com", "sovrn.com", "lijit.com",
        "infolinks.com", "buysellads.com", "nativeads.com", "media.net",
        "adcolony.com", "unityads.unity3d.com", "applovin.com", "ironsrc.com",
        "vungle.com", "chartboost.com", "hevexiximyzywy.com",
        // Additional video ad networks
        "brightcove.net", "brightcove.com", "players.brightcove.net",
        "videobyte.tv", "videobyte.com",
        "monetizer.net", "monetizer.com",
        "yandex.video", "yandexads.com",
        "adform.net", "adform.com",
        "smartstream.tv", "smartstream.com",
        "videonative.com", "videonative.net",
        "onaps.tv", "onaps.com",
        "adsplayer.net", "adsplayer.com",
        "adtom.tv", "adtom.com",
        "videoplaza.tv", "videoplaza.com",
        "stickyad.tv", "stickyad.com",
        "videocenter.net", "videocenter.com",
        "go2net.com", "go2net.net",
        "advideo.com", "advideo.net",
        "a.adtune.net", "adtune.net",
        "admanmedia.com", "admanmedia.net",
        "cpmrevenue.com", "cpmrevenue.net",
        "dianomi.com", "dianomi.net",
        "eplanning.com", "eplanning.net",
        "eurosponsor.com", "eurosponsor.net",
        "facilitads.com", "facilitads.net",
        "glitchfuture.com", "glitchfuture.net",
        "gostream.com", "gostream.net",
        "honeyads.com", "honeyads.net",
        "hotmob.com", "hotmob.net",
        "idoadmob.com", "idoadmob.net",
        "juicyads.com", "juicyads.net",
        "kolsquare.com", "kolsquare.net",
        "leadhit.com", "leadhit.net",
        "lemonads.com", "lemonads.net",
        "mobads.com", "mobads.net",
        "mobfun.net", "mobfun.com",
        "mobizon.net", "mobizon.com",
        "moPub.com", "mopub.com",
        "pangleads.com", "pangleads.net",
        "pubmatic.com", "pubmatic.net",
        "pubpoint.com", "pubpoint.net",
        "ringierads.com", "ringierads.net",
        "rubiconproject.com", "rubiconproject.net",
        "smartyads.com", "smartyads.net",
        "sonicads.com", "sonicads.net",
        "streamingads.com", "streamingads.net",
        "trafficforge.com", "trafficforge.net",
        "trafficforce.com", "trafficforce.net",
        "trafficstars.com", "trafficstars.net",
        "vantage.com", "vantage.net",
        "wideskyads.com", "wideskyads.net",
        "yessads.com", "yessads.net",
        "zeropark.com", "zeropark.net",
        // Popup/popunder networks
        "shrinkearn.com", "shrinkme.io", "linkvertise.com",
        "work.ink", "onshort.net", "curiouscat.click",
        "cuty.io", "clk.sh", "tii.gg",
        "urlshortz.com", "safelinkreview.com",
        "clck.ru", "clicky.me", "clicky.gg",
        "adsco.re", "adsafelink.net",
        "freehck.com", "protectearn.com",
        "prize.win", "promo.xyz",
        "exo.click", "traffic.99hits.com",
        "clickadilla.com", "popsunder.com", "popsunder.net",
        "bonus888.com", "bonus138.com", "bonusbagar.com",
        "388hero.com", "dewa.com", "dewacuan.com",
        "gaza88.com", "rusia777.com", "maxwin.com",
        "slotgacor.com", "slotmaxwin.com", "pentaslot.com",
        "kaikoslot.com", "agenjudionline.com",
        "dollarshaveclub.com", "hellofresh.com",
        "audible.com", "gamefly.com",
        "crashforgeeks.com", "mmoexp.com",
        "raid-haven.com", "lootcakes.com",
        "admybrand.com", "admyrant.com",
        // Random ad domains
        "fegekejynewyhe.com",
        // Tracking / ad config endpoints observed in the wild
        "funmora.com",
    )

    // === NAVIGATOR OVERRIDE: buat WebView SEPERTI Chrome Mobile ASLI ===
    // Cloudflare & sistem anti-bot modern memeriksa properti navigator.*
    // (webdriver, languages, platform, vendor, hardwareConcurrency, plugins,
    // mimeTypes, maxTouchPoints, deviceMemory). Jika ada yang "aneh" → 403.
    // Kita inject script INI PALING AWAL di onPageStarted (sebelum halaman
    // sempat membaca navigator). Pakai Object.defineProperty agar bisa
    // override properti read-only seperti navigator.webdriver dan navigator.userAgent.
    private fun getNavigatorOverrideScript(userAgent: String, isDesktop: Boolean, acceptLangs: String): String {
        val platformStr = if (isDesktop) "Win32" else "Linux armv8l"
        val platformUAData = if (isDesktop) "Windows" else "Android"
        val maxTouchPts = if (isDesktop) "0" else "5"
        val langList = acceptLangs.split(",").map { it.split(";")[0].trim() }.distinct()
        val langArray = langList.joinToString(",") { "\"$it\"" }
        val primaryLang = langList.firstOrNull() ?: "en-US"
        // JavaScript yang akan di-eval di onPageStarted.
        // - Pakai IIFE dengan try/catch agar jika gagal tidak crash halaman.
        // - Object.defineProperty bisa override properti read-only.
        // - "delete Object.getPrototypeOf(navigator).webdriver" adalah trik
        //   untuk menghapus default get webdriver() yang mengembalikan true
        //   di banyak WebView.
        return """
(function() {
    try {
        var ua = '$userAgent';
        var lang = '$primaryLang';
        var langs = [$langArray];
        var platform = '$platformStr';
        var platformUA = '$platformUAData';
        var mtp = $maxTouchPts;
        var isDesk = ${if (isDesktop) "true" else "false"};

        try { delete Object.getPrototypeOf(navigator).webdriver; } catch(e) {}
        try { delete window.navigator.webdriver; } catch(e) {}
        Object.defineProperty(navigator, 'webdriver', {
            get: function() { return false; },
            configurable: true
        });
        Object.defineProperty(navigator, 'doNotTrack', {
            get: function() { return ${if (settingsRepository.settingsFlow.value.isDoNotTrackEnabled) "'1'" else "null"}; },
            configurable: true
        });
        Object.defineProperty(navigator, 'userAgent', {
            get: function() { return ua; },
            configurable: true
        });
        Object.defineProperty(navigator, 'appVersion', {
            get: function() { return ua.substring(ua.indexOf(' ') + 1); },
            configurable: true
        });
        Object.defineProperty(navigator, 'language', {
            get: function() { return lang; },
            configurable: true
        });
        Object.defineProperty(navigator, 'languages', {
            get: function() { return langs; },
            configurable: true
        });
        Object.defineProperty(navigator, 'platform', {
            get: function() { return platform; },
            configurable: true
        });
        Object.defineProperty(navigator, 'vendor', {
            get: function() { return 'Google Inc.'; },
            configurable: true
        });
        Object.defineProperty(navigator, 'vendorSub', {
            get: function() { return ''; },
            configurable: true
        });
        Object.defineProperty(navigator, 'product', {
            get: function() { return 'Gecko'; },
            configurable: true
        });
        Object.defineProperty(navigator, 'productSub', {
            get: function() { return '20030107'; },
            configurable: true
        });
        Object.defineProperty(navigator, 'hardwareConcurrency', {
            get: function() { return 8; },
            configurable: true
        });
        Object.defineProperty(navigator, 'maxTouchPoints', {
            get: function() { return mtp; },
            configurable: true
        });
        Object.defineProperty(navigator, 'onLine', {
            get: function() { return true; },
            configurable: true
        });
        try {
            Object.defineProperty(navigator, 'deviceMemory', {
                get: function() { return 4; },
                configurable: true
            });
        } catch(e) {}
        try {
            Object.defineProperty(navigator, 'appCodeName', {
                get: function() { return 'Mozilla'; },
                configurable: true
            });
        } catch(e) {}
        try {
            Object.defineProperty(navigator, 'appName', {
                get: function() { return 'Netscape'; },
                configurable: true
            });
        } catch(e) {}

        // === Fake window.chrome ===
        // Chrome punya window.chrome sebagai object kompleks.
        // Tanpa ini, situs dengan kuat mendeteksi WebView.
        try {
            var chromeObj = {
                runtime: {
                    onMessage: { addListener: function() {} },
                    sendMessage: function() {},
                    onConnect: { addListener: function() {} }
                },
                loadTimes: function() { return { commitLoadTime: Date.now()/1000, requestTime: Date.now()/1000, startLoadTime: Date.now()/1000, firstPaintTime: 0, firstPaintAfterLoadTime: 0, navigationType: 'Other', wasNpnNegotiated: true, npnNegotiatedProtocol: '', wasAlternateProtocolAvailable: false, connectionEstablishmentTime: 0 }; },
                csi: function() { return { startE: Date.now(), startTs: Date.now()/1000, onloadT: Date.now()/1000, pageT: 0.1, tran: 15, webfont_e: 0.2, webfont_l: 1 }; },
                app: {
                    isInstalled: false,
                    InstallState: { DISABLED: 'DISABLED', INSTALLED: 'INSTALLED', NOT_INSTALLED: 'NOT_INSTALLED' },
                    RunningState: { CANNOT_RUN: 'CANNOT_RUN', READY_TO_RUN: 'READY_TO_RUN', RUNNING: 'RUNNING' }
                },
                webstore: {
                    install: function(url, onSuccess, onFailure) {},
                    onInstallStageChanged: { addListener: function() {} },
                    onDownloadProgress: { addListener: function() {} }
                }
            };
            Object.defineProperty(window, 'chrome', {
                value: chromeObj,
                writable: true,
                configurable: true,
                enumerable: true
            });
        } catch(e) {}

        // === Fake window.InstallTrigger ===
        try {
            Object.defineProperty(window, 'InstallTrigger', {
                value: undefined,
                writable: true,
                configurable: true,
                enumerable: true
            });
        } catch(e) {}

        // === Permissions override (WebView sering berbeda) ===
        try {
            var originalQuery = navigator.permissions && navigator.permissions.query;
            if (originalQuery) {
                var _query = function(perm) {
                    return Promise.resolve({ state: 'prompt', onchange: null });
                };
                navigator.permissions.query = _query.bind(navigator.permissions);
            }
        } catch(e) {}

        // === Fake navigator.userAgentData (Paling penting untuk menyembunyikan identitas Android WebView di Desktop Mode) ===
        try {
            var brandsList = [
                { brand: 'Not/A)Brand', version: '99' },
                { brand: 'Chromium', version: '136' },
                { brand: 'Google Chrome', version: '136' }
            ];
            var fullBrandsList = [
                { brand: 'Not/A)Brand', version: '99.0.0.0' },
                { brand: 'Chromium', version: '136.0.7103.93' },
                { brand: 'Google Chrome', version: '136.0.7103.93' }
            ];
            var uaData = {
                brands: brandsList,
                mobile: !isDesk,
                platform: platformUA,
                getHighEntropyValues: function(hints) {
                    return Promise.resolve({
                        architecture: isDesk ? 'x86' : 'arm',
                        bitness: '64',
                        brands: brandsList,
                        fullVersionList: fullBrandsList,
                        mobile: !isDesk,
                        model: '',
                        platform: platformUA,
                        platformVersion: isDesk ? '10.0.0' : '14',
                        uaFullVersion: '136.0.7103.93'
                    });
                }
            };
            Object.defineProperty(navigator, 'userAgentData', {
                get: function() { return uaData; },
                configurable: true
            });
        } catch(e) {}

        // === Fake navigator.mediaSession ===
        try {
            if (!navigator.mediaSession) {
                var actionHandlers = {};
                var meta = null;
                var pbState = 'none';
                var mediaSessionObj = {
                    setActionHandler: function(action, handler) {
                        actionHandlers[action] = handler;
                    },
                    _actionHandlers: actionHandlers
                };
                Object.defineProperty(navigator, 'mediaSession', {
                    value: mediaSessionObj,
                    writable: true,
                    configurable: true,
                    enumerable: true
                });
                Object.defineProperty(navigator.mediaSession, 'metadata', {
                    get: function() { return meta; },
                    set: function(val) {
                        meta = val;
                        if (val) {
                            var title = val.title || '';
                            var artist = val.artist || '';
                            var album = val.album || '';
                            var artworkUrl = '';
                            if (val.artwork && val.artwork.length > 0) {
                                var src = val.artwork[0].src || '';
                                if (src) {
                                    var a = document.createElement('a');
                                    a.href = src;
                                    artworkUrl = a.href;
                                }
                            }
                            if (window.YueMediaSession) {
                                window.YueMediaSession.updateMetadata(title, artist, album, artworkUrl);
                            } else {
                                window._yue_pending_metadata = { title: title, artist: artist, album: album, artworkUrl: artworkUrl };
                            }
                        }
                    }
                });
                Object.defineProperty(navigator.mediaSession, 'playbackState', {
                    get: function() { return pbState; },
                    set: function(val) {
                        pbState = val;
                        if (window.YueMediaSession) {
                            window.YueMediaSession.updatePlaybackState(val === 'playing');
                        } else {
                            window._yue_pending_playback = (val === 'playing');
                        }
                    }
                });
            }
        } catch(e) {}

    } catch(e) {
        // ignore
    }
})();
        """.trimIndent()
    }

    private fun extractRedirectTarget(url: String): String? {
        return try {
            val uri = android.net.Uri.parse(url)
            val fragment = uri.fragment
            if (!fragment.isNullOrBlank() &&
                (fragment.startsWith("http://") || fragment.startsWith("https://"))) {
                return fragment
            }
            val paramNames = uri.queryParameterNames
            // Param konteks OAuth/login nilainya URL http tapi BUKAN target
            // redirect shortener. Menganggapnya target membuat popup login
            // (Google GIS/Facebook) loop: popup di-load ke origin-nya sendiri
            // berulang-ulang dan tidak pernah sampai ke halaman auth
            // (kasus nyata: origin=https://account.bliblitiket.com di URL
            // accounts.google.com/o/oauth2/…).
            val nonRedirectParams = setOf(
                "origin", "referer", "referrer", "redirect_uri", "redirect_url",
                "callback_uri", "callback_url", "return_url", "return_to"
            )
            for (param in paramNames) {
                if (param.lowercase(Locale.US) in nonRedirectParams) continue
                val value = uri.getQueryParameter(param) ?: continue
                if (value.startsWith("http://") || value.startsWith("https://")) {
                    return value
                }
                if (value.length > 20 && value.length % 4 == 0 && value.matches(Regex("^[A-Za-z0-9+/=]+$"))) {
                    try {
                        val decoded = android.util.Base64.decode(value, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP)
                        val decodedStr = String(decoded, Charsets.UTF_8)
                        if (decodedStr.startsWith("http")) {
                            return decodedStr
                        }
                    } catch (_: Exception) { /* not base64 or not a URL */ }
                }
            }
            null
        } catch (_: Exception) { null }
    }

    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        try {
            val newUrl = request?.url?.toString() ?: return false
            android.util.Log.d("SystemWebViewClient", "shouldOverrideUrlLoading url=$newUrl isForMainFrame=${request.isForMainFrame} openerHost=${session.openerHost}")
            if (request.isForMainFrame && request.hasGesture()) {
                val now = System.currentTimeMillis()
                lastGestureNavigationAt = now
                // Rantai terpercaya (buat hop redirect callback OAuth yang
                // kehilangan gesture) hanya disemai dari tap anchor asli ke
                // URL yang tidak terblokir, dari submit di halaman login/OAuth,
                // atau diperpanjang oleh navigasi gesture dalam window yang
                // masih berjalan. Tap fake button (bukan anchor / halaman
                // terblokir) hanya mengisi lastGestureNavigationAt — efeknya
                // deep link sesudahnya wajib konfirmasi dialog, bukan lolos.
                val settingsNow = settingsRepository.settingsFlow.value
                val hit = view?.hitTestResult
                val isAnchorTap = hit != null &&
                    (hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                        hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) &&
                    hit.extra == newUrl
                val currentUrlForTrust = view?.url ?: session.url
                val fromLoginPage = currentUrlForTrust.startsWith("http") &&
                    AdBlockEngine.isOAuthOrLoginUrl(
                        currentUrlForTrust,
                        try { android.net.Uri.parse(currentUrlForTrust).host ?: "" } catch (_: Exception) { "" }
                    )
                val targetBlocked = newUrl.startsWith("http") &&
                    AdBlockEngine.isUrlRedirectingToBlocked(context, newUrl, settingsNow)
                val inTrustedWindow = now - lastTrustedGestureNavigationAt < 10_000
                if (!targetBlocked && (isAnchorTap || fromLoginPage || inTrustedWindow)) {
                    lastTrustedGestureNavigationAt = now
                }
            }
            // Rantai login (provider auth -> halaman callback situs -> scheme
            // aplikasi) berjalan tanpa gesture di sebagian besar hop-nya,
            // dan klik ikon provider sering cuma window.open — tidak ada
            // navigasi main-frame ber-gesture di tab opener untuk men-seed
            // window di atas. Refresh timestamp terpercaya setiap navigasi
            // yang masih berada di dalam alur login/OAuth, ber-gesture atau
            // tidak, supaya hop scheme terakhirnya tetap terbaca sebagai
            // kelanjutan login yang sama (kasus: Blibli `loginResult`).
            if (request.isForMainFrame && newUrl.startsWith("http")) {
                val currentForLoginChain = view?.url ?: session.url
                val loginHostNow = try { android.net.Uri.parse(currentForLoginChain).host ?: "" } catch (_: Exception) { "" }
                val inLoginChain =
                    AdBlockEngine.isOAuthOrLoginUrl(newUrl, request.url.host ?: "") ||
                        (currentForLoginChain.startsWith("http") &&
                            AdBlockEngine.isOAuthOrLoginUrl(currentForLoginChain, loginHostNow))
                if (inLoginChain) {
                    lastTrustedGestureNavigationAt = System.currentTimeMillis()
                }
            }
            if (session.elementPickerCallback != null) {
                android.util.Log.d("SystemWebViewClient", "Blocked navigation because element picker is active: $newUrl")
                return true
            }

            // Blocked-page primary button: back to the previous web page.
            // Popup/banner tabs (openerHost set) close back to their opener
            // tab; same-tab navigations use history back.
            if (newUrl.startsWith("yue://blocked-back")) {
                session.isShowingJudolBlockedPage = false
                if (!session.openerHost.isNullOrEmpty()) {
                    session.requestCloseCallback?.invoke()
                } else if (view != null) {
                    // Same-tab flow (e.g. from a speed-dial tile): the entry
                    // right before this blocked page is the blocked URL
                    // itself, so a plain goBack would re-landing on it and
                    // re-block instantly. Jump straight to the first entry
                    // behind it that is neither a blocked judol host nor an
                    // ad-redirect entry (the previous real web page).
                    val bfl = view.copyBackForwardList()
                    var targetIndex = -1
                    val freshSettings = settingsRepository.settingsFlow.value
                    for (i in bfl.currentIndex - 1 downTo 0) {
                        val entryUrl = bfl.getItemAtIndex(i).url ?: continue
                        // Skip every blocked judol entry (same host or any other
                        // blocked host accumulated in this tab's history), not
                        // just the current one — otherwise Back lands on the
                        // previous blocked entry and re-blocks instantly.
                        if (blockedJudolCleanHost(entryUrl, freshSettings) != null) continue
                        if (session.shouldSkipOnBack(entryUrl)) continue
                        targetIndex = i
                        break
                    }
                    if (targetIndex >= 0 && targetIndex != bfl.currentIndex) {
                        view.goBackOrForward(targetIndex - bfl.currentIndex)
                    } else {
                        view.loadUrl("about:blank")
                    }
                }
                return true
            }

            val settings = settingsRepository.settingsFlow.value
            if (settings.isHttpsOnlyModeEnabled && newUrl.startsWith("http://")) {
                val upgradedUrl = "https://" + newUrl.substring(7)
                mainHandler.post {
                    view?.loadUrl(upgradedUrl)
                }
                return true
            }

            // IP address redirect handling: log it but allow navigation.
            // Cleartext HTTP is now allowed via usesCleartextTraffic=true in the
            // manifest, so IP-based redirects from ad networks load directly.
            // We DO NOT upgrade to HTTPS because that adds a polluting history
            // entry and breaks the back stack.
            if (newUrl.startsWith("http://")) {
                val hostPart = try { android.net.Uri.parse(newUrl).host ?: "" } catch (_: Exception) { "" }
                val isIpAddress = hostPart.isNotEmpty() && hostPart.matches(Regex("^\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}$"))
                if (isIpAddress) {
                    android.util.Log.d("SystemWebViewClient", "IP redirect detected (cleartext allowed): $newUrl")
                }
            }

            val isAdblockActive = settings.isAdBlockEnabled || settings.enabledAddons.contains("ublock")

            if (!isAdblockActive) {
                return interceptExternalScheme(newUrl, request.hasGesture(), request.isForMainFrame, view, view?.hitTestResult)
            }

            // Mencegah loop reload tak terbatas: jika request ini di-trigger oleh loadUrl()
            // kita sendiri yang baru saja dilakukan untuk URL yang sama, jangan di-intercept lagi.
            val timeSinceOverride = System.currentTimeMillis() - session.lastOverrideTime
            val isOurOverride = timeSinceOverride < 1000 && newUrl == session.lastOverrideUrl
            if (isOurOverride) {
                return false
            }

            // App-initiated navigation (speed dial, URL bar, bookmark) —
            // skip auto-redirect blocking, the user explicitly chose this URL.
            val isAppNav = session.isAppNavigation.also { session.isAppNavigation = false }

            val host = request.url.host ?: ""

            // Shortener / redirect chain: langsung ke tujuan aslinya, lewati halaman
            // "please wait"/countdown (shrinkearn, safelink, dll). Dulu ini hanya
            // berlaku untuk popup, jadi navigasi di tab yang sama tetap menampilkan
            // waiting page.
            val isPopup = !session.openerHost.isNullOrEmpty()
            // Navigasi auth (OAuth/login provider) tidak pernah diperlakukan
            // sebagai redirect chain shortener — URL-nya memang berisi
            // redirect_uri/origin sendiri dan popup-nya harus load apa adanya.
            val isAuthNavigation = AdBlockEngine.isOAuthOrLoginUrl(newUrl, host)
            val extractedTarget = if (isAuthNavigation) {
                null
            } else {
                extractRedirectTarget(newUrl)?.takeUnless { target ->
                    // Target yang cuma homepage polos milik opener adalah
                    // artefak param origin, bukan destinasi — memuatnya ke
                    // popup hanya mengulang loop yang sama.
                    try {
                        val targetUri = android.net.Uri.parse(target)
                        val targetHost = targetUri.host ?: ""
                        isPopup && targetHost.equals(session.openerHost, ignoreCase = true) &&
                            (targetUri.path.isNullOrBlank() || targetUri.path == "/") &&
                            targetUri.query.isNullOrBlank()
                    } catch (_: Exception) { false }
                }
            }
            if (extractedTarget != null && extractedTarget != newUrl &&
                (isPopup || AdBlockEngine.isUrlRedirectingToBlocked(context, newUrl, settings))) {
                session.isInRedirectChain = true
                session.markRedirectUrlForSkip(newUrl)
                android.util.Log.d("SystemWebViewClient", "Redirect chain detected, skipping wait page: $extractedTarget (from $newUrl)")
                view?.post {
                    view.loadUrl(extractedTarget)
                }
                return true
            }

            // NOTE: JANGAN pakai shouldSkipOnBack() untuk intercept navigasi saat ini.
            // shouldSkipOnBack itu HANYA untuk goBack() (skip entry di BackForwardList).
            // Intercept navigasi saat ini akan bikin page normal ke-redirect ke
            // domain lain → blank page / page tidak loading.

            if (AdBlockEngine.isUrlRedirectingToBlocked(context, newUrl, settings)) {
                // Check if this is a redirect chain (blocked target in query param) vs direct ad landing page.
                // Redirect chains are legitimate download navigation — allow them, block sub-resources later.
                val isRedirectChain = try {
                    val uri = android.net.Uri.parse(newUrl)
                    val paramNames = uri.queryParameterNames
                    paramNames.any { param ->
                        val value = uri.getQueryParameter(param) ?: ""
                        if (value.startsWith("http://") || value.startsWith("https://")) true
                        else if (value.length > 20 && value.length % 4 == 0 && value.matches(Regex("^[A-Za-z0-9+/=]+$"))) {
                            try {
                                val decoded = android.util.Base64.decode(value, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP)
                                String(decoded, Charsets.UTF_8).startsWith("http")
                            } catch (_: Exception) { false }
                        } else false
                    }
                } catch (_: Exception) { false }

                // Check if the redirect target looks like a file download
                val redirectTargetIsDownload = AdBlockEngine.isDownloadFileUrl(newUrl) ||
                    try {
                        val uri = android.net.Uri.parse(newUrl)
                        uri.queryParameterNames.any { param ->
                            val value = uri.getQueryParameter(param) ?: ""
                            AdBlockEngine.isDownloadFileUrl(value)
                        }
                    } catch (_: Exception) { false }

                // Skip blocking if already in a redirect chain chain, or if this URL is a redirect chain
                if (isPopup && !session.isInRedirectChain && !isRedirectChain && !redirectTargetIsDownload) {
                    // DIRECT popup to ad landing page (not a redirect chain) — block it
                    android.util.Log.d("SystemWebViewClient", "Blocked popup to direct ad landing page: $newUrl")
                    mainHandler.post {
                        session.requestCloseCallback?.invoke()
                    }
                    return true
                }
                // Mark this session as being in a redirect chain so subsequent redirects aren't blocked
                if (isRedirectChain || redirectTargetIsDownload) {
                    session.isInRedirectChain = true
                }
                // Redirect chain, download chain, or main frame: allow navigation.
                // Brave-style: block sub-resources in shouldInterceptRequest, not navigation.
                android.util.Log.d("SystemWebViewClient", "Allowing redirect/navigation (will block sub-resources): $newUrl isInRedirectChain=${session.isInRedirectChain}")
            }

            val isMainFrame = request.isForMainFrame
            if (isMainFrame) {
                // NEVER block main frame navigation based on redirect detection.
                // Brave-style: allow navigation to proceed, block ad sub-resources in shouldInterceptRequest.
                // Only block for script-injected popups (handled below).
            } else {
                if (AdBlockEngine.isCustomFilterBlocked(host, settings)) {
                    android.util.Log.d("SystemWebViewClient", "Custom filter blocked sub-resource: $host")
                    return true
                }
            }

            val baseDomain = host.removePrefix("m.").removePrefix("www.")
            val isDesktop = settings.desktopDomains.contains(baseDomain)
            if (isDesktop && host.startsWith("m.")) {
                val desktopUrl = newUrl.replace("://m.", "://www.") + (if (newUrl.contains("?")) "&" else "?") + "force_desktop=1"
                val desktopUA = UserAgentManager.getExpectedUserAgent(newUrl, true, settings)
                view?.settings?.userAgentString = desktopUA
                val extraHeaders = HashMap<String, String>()
                extraHeaders["User-Agent"] = desktopUA
                extraHeaders.putAll(UserAgentManager.getDefaultHeaders(isDesktop = true))
                view?.loadUrl(desktopUrl, extraHeaders)
                return true
            }

            if (newUrl.contains(".xpi") || newUrl.contains(".crx") || newUrl.contains("/downloads/file/")) {
                val actualAddonId = when {
                    newUrl.contains("ublock") || newUrl.contains("cjpalhdlnbpafiamejdnhcphjbkeiagm") -> "ublock"
                    newUrl.contains("darkreader") || newUrl.contains("eimadpcaloflhjddepbbgoikcjaggafg") -> "darkreader"
                    newUrl.contains("translator") || newUrl.contains("mchibihcapipjolgdaiegimacnlaaldg") -> "translator"
                    else -> null
                }
                if (actualAddonId != null) {
                    settingsRepository.setAddonEnabled(actualAddonId, true)
                    val name = when (actualAddonId) {
                        "ublock" -> "uBlock Origin Lite"
                        "darkreader" -> "Dark Reader"
                        "translator" -> "Page Translator"
                        else -> "Add-on"
                    }
                    android.widget.Toast.makeText(context, context.getString(com.yue.browser.R.string.addon_installed_success, name), android.widget.Toast.LENGTH_LONG).show()
                    return true
                }
            }

            val currentUrl = view?.url
            val isBlockedThirdParty = AdBlockEngine.isThirdPartyRedirectBlocked(
                currentUrl = currentUrl,
                targetUrl = newUrl,
                targetHost = host,
                openerHost = session.openerHost,
                settings = settings,
                isAppNav = isAppNav,
                hasGesture = request.hasGesture(),
                hitTestResult = view?.hitTestResult
            )

            if (!newUrl.startsWith("http://") && !newUrl.startsWith("https://") && !newUrl.startsWith("about:") && !newUrl.startsWith("yue://")) {
                // blob:/data: dikembalikan false oleh interceptExternalScheme
                // (bukan skema aplikasi — jangan coba parse sebagai Intent,
                // selalu "No activity for intent" lalu tab jadi kosong;
                // untuk blob: DownloadListener / BlobDownloadHelper yang
                // menangani unduhannya).
                return interceptExternalScheme(newUrl, request.hasGesture(), request.isForMainFrame, view, view?.hitTestResult)
            }

            if (isBlockedThirdParty) {
                android.util.Log.d("SystemWebViewClient", "isBlockedThirdParty=true isPopup=$isPopup isInRedirectChain=${session.isInRedirectChain} targetHost=$host openerHost=${session.openerHost} url=$newUrl")
                if (isPopup && !session.isInRedirectChain) {
                    mainHandler.post {
                        android.util.Log.d("SystemWebViewClient", "Closing popup tab due to third-party redirect block: $newUrl")
                        session.requestCloseCallback?.invoke()
                    }
                    return true
                }
                if (isPopup && session.isInRedirectChain) {
                    android.util.Log.d("SystemWebViewClient", "Allowing third-party redirect because we're in a redirect chain: $newUrl")
                }
                // In-page MAIN FRAME script redirect (no popup, no user gesture, app nav,
                // real link, download, or whitelist check all passed in isThirdPartyRedirectBlocked).
                // Example: JS sets window.location.href = '<random-judol-landing>/?ref=...'
                // to bring user out of current page without their consent.
                // Brave-style: block silent in-page script redirects to third-party ad/judol hosts.
                if (!isPopup && request.isForMainFrame && !session.isInRedirectChain) {
                    // Extra safety guard: do NOT block if target is itself a judol-host and
                    // the current page is ALSO judol-host (user is genuinely navigating within
                    // the same ring). isThirdPartyRedirectBlocked already returns false for
                    // same-site (parent domain match), but be defensive.
                    val currentHost = try { android.net.Uri.parse(currentUrl).host?.lowercase(Locale.US) ?: "" } catch (_: Exception) { "" }
                    val currentBase = currentHost.removePrefix("www.").removePrefix("m.")
                    val targetBase = (host.lowercase(Locale.US)).removePrefix("www.").removePrefix("m.")
                    val reallyDifferent = currentBase != targetBase &&
                        !targetBase.endsWith(".$currentBase") &&
                        !currentBase.endsWith(".$targetBase")
                    if (reallyDifferent) {
                        android.util.Log.d("SystemWebViewClient", "Blocked in-page main-frame script redirect to third-party: $newUrl (from $currentUrl)")
                        // Suppress the navigation without triggering a blank page.
                        return true
                    }
                }
            }

            // Untuk main frame GET: kirim ulang dengan extra headers agar
            // Cloudflare / situs yang memerlukan User-Agent & Referer tidak
            // memblokir (403). Kita catat waktu & URL ke lastOverride* supaya
            // onReceivedError tahu bahwa ERR_FAILED berikutnya adalah abort
            // yang kita sebabkan sendiri (bukan error server).
            //
            // PENTING: Hanya intercept jika User-Agent benar-benar perlu diupdate.
            // Jika UA sudah benar, biarkan navigasi berjalan secara alami — reload
            // redundant pada cold start bisa menyebabkan cookie Google/Microsoft
            // tidak terkirim (CookieManager masih loading dari disk) sehingga
            // session OAuth di-invalidate oleh server.
            if (isMainFrame) {
                val method = request.method ?: "GET"
                if (method.equals("GET", ignoreCase = true) && newUrl.startsWith("http")) {
                    // Jangan update UA di sini — setting userAgentString bisa trigger reload
                    // WebView yang membatalkan navigasi pending dan REPLACE history entry.
                    // UA sudah diupdate di:
                    //   1. SystemWebViewSession.loadUrl() → updateUserAgent() untuk load programmatic
                    //   2. onPageStarted → session.updateUserAgent() untuk semua navigasi
                    // Jangan set lastOverrideTime karena kita tidak melakukan abort — ini penting
                    // agar onReceivedError tidak salah mengira error server sebagai abort kita.
                }
            }

            val method = request.method ?: "GET"

            // Sanitize ALL main-frame link navigations. WebView automatically attaches
            // "X-Requested-With: <package>" which Cloudflare/bot-protection rejects with 403
            // (log evidence: "HTTP error 403" on first click, works after manual reload which
            // sends the sanitized header). Re-issue the navigation via loadUrl with clean
            // headers — same trick the reload path already uses.
            if (isMainFrame && method.equals("GET", ignoreCase = true) &&
                (newUrl.startsWith("http://") || newUrl.startsWith("https://"))
            ) {
                val timeSinceOverride3 = System.currentTimeMillis() - session.lastOverrideTime
                val isOurOverride3 = timeSinceOverride3 < 2000 && newUrl == session.lastOverrideUrl
                if (!isOurOverride3) {
                    session.lastOverrideTime = System.currentTimeMillis()
                    session.lastOverrideUrl = newUrl
                    // User-initiated navigation to a different URL ends any challenge wait.
                    session.isCloudflareChallengeActive = false
                    mainHandler.post {
                        val extraHeaders = session.buildMainFrameHeaders(targetUrl = newUrl).toMutableMap()
                        extraHeaders["X-Requested-With"] = ""
                        val referer = session.url
                        if (referer.startsWith("http://") || referer.startsWith("https://")) {
                            extraHeaders["Referer"] = referer
                        }
                        view?.loadUrl(newUrl, extraHeaders)
                    }
                    return true
                }
            }

            if (isMainFrame && settings.isBlockExternalAppRedirectsEnabled && method.equals("GET", ignoreCase = true) && newUrl.startsWith("http")) {
                val timeSinceOverride2 = System.currentTimeMillis() - session.lastOverrideTime
                val isOurOverride2 = timeSinceOverride2 < 1000 && newUrl == session.lastOverrideUrl
                if (!isOurOverride2) {
                    session.lastOverrideTime = System.currentTimeMillis()
                    session.lastOverrideUrl = newUrl
                    mainHandler.post {
                        val extraHeaders = session.buildMainFrameHeaders(targetUrl = newUrl)
                        view?.loadUrl(newUrl, extraHeaders)
                    }
                    return true
                }
            }

            return false
        } catch (e: Exception) {
            android.util.Log.e("SystemWebViewClient", "Error in shouldOverrideUrlLoading", e)
            return false
        }
    }

    private fun forwardRequest(urlStr: String, requestHeaders: Map<String, String>): WebResourceResponse? {
        return try {
            val conn = java.net.URL(urlStr).openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            for ((key, value) in requestHeaders) {
                if (!key.equals("X-Requested-With", ignoreCase = true) &&
                    !key.equals("User-Agent", ignoreCase = true) &&
                    !key.equals("Accept-Encoding", ignoreCase = true) &&
                    !key.equals("Referer", ignoreCase = true)) {
                    conn.setRequestProperty(key, value)
                }
            }
            conn.setRequestProperty("User-Agent", UserAgentManager.getDefaultMobileStandardUA())
            conn.setRequestProperty("Accept-Encoding", "identity")
            conn.connect()

            val responseCode = conn.responseCode
            val contentType = conn.contentType ?: "application/json"
            val encoding = conn.contentEncoding ?: "utf-8"
            val responseMessage = conn.responseMessage

            val inputStream = if (responseCode in 200..299) conn.inputStream else conn.errorStream
            val bytes = inputStream?.readBytes()
            val bodyStream = bytes?.let { java.io.ByteArrayInputStream(it) }

            val respHeaders = java.util.HashMap<String, String>()
            conn.headerFields?.forEach { (key, values) ->
                if (key != null && values.isNotEmpty()) {
                    respHeaders[key] = values.joinToString(", ")
                }
            }
            WebResourceResponse(contentType, encoding, responseCode, responseMessage, respHeaders, bodyStream)
        } catch (e: Exception) {
            android.util.Log.e("SystemWebViewClient", "forwardRequest failed for $urlStr", e)
            null
        }
    }

    private fun logBlock(reason: String, urlStr: String) {
        android.util.Log.d("YueAdBlock", "BLOCK reason=$reason url=$urlStr")
    }

    // 1x1 GIF transparan. Dipakai sebagai placeholder untuk request gambar yang
    // diblokir, supaya <img> memicu onload (bukan onerror) dan situs tidak
    // mengulang-ulang fetch banner yang sama → navigasi SPA jadi jauh lebih cepat.
    private val TRANSPARENT_GIF = byteArrayOf(
        0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00, 0x01, 0x00, 0x80.toByte(), 0x00,
        0x00, 0x00, 0x00, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
        0x21, 0xF9.toByte(), 0x04, 0x01, 0x00, 0x00, 0x00, 0x00,
        0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
        0x02, 0x02, 0x44, 0x01, 0x00, 0x3B
    )

    private fun createEmptyBlockedResponse(urlStr: String, request: WebResourceRequest?): WebResourceResponse {
        val acceptHeader = request?.requestHeaders?.get("Accept")?.lowercase(Locale.US) ?: ""
        val mimeType = when {
            urlStr.contains(".js") || urlStr.contains("javascript") || acceptHeader.contains("javascript") -> "application/javascript"
            urlStr.contains(".css") || acceptHeader.contains("css") -> "text/css"
            urlStr.contains(".png") || acceptHeader.contains("image/png") -> "image/png"
            urlStr.contains(".jpg") || urlStr.contains(".jpeg") || acceptHeader.contains("image/jpeg") -> "image/jpeg"
            urlStr.contains(".gif") || acceptHeader.contains("image/gif") -> "image/gif"
            urlStr.contains(".svg") || acceptHeader.contains("image/svg") -> "image/svg+xml"
            else -> "text/plain"
        }
        // GAMBAR: placeholder 1x1 transparan + status 200, BUKAN 403.
        // Situs seperti voratoon me-retry banner yang gagal (403) berkali-kali
        // setiap navigasi, dan itu yang membuat pindah halaman terasa sangat lambat.
        if (mimeType.startsWith("image/")) {
            return WebResourceResponse(
                "image/gif", null, 200, "OK",
                mapOf("Cache-Control" to "max-age=86400"),
                ByteArrayInputStream(TRANSPARENT_GIF)
            )
        }
        val response = WebResourceResponse(mimeType, "UTF-8", ByteArrayInputStream("".toByteArray()))
        // Diagnosa: stylesheet di-block → halaman tampil tanpa styling walau
        // HTML termuat. Tag ini yang dicari waktu debug "CSS hilang".
        if (mimeType == "text/css") {
            android.util.Log.w("YueAdBlock", "STYLESHEET BLOCKED (empty 403): $urlStr")
        }
        // INTENTIONAL: no Access-Control-Allow-* headers here.
        // Previously we returned Access-Control-Allow-Origin=* to make the response
        // "look valid", but for credential-mode XHRs (withCredentials=true — common
        // for ad config endpoints like fegekejynewyhe.com/do2/.../master) the browser
        // explicitly rejects ACAO=* for requests with credentials, causing a CORS
        // error that ad loaders sometimes recover from with a fallback.
        //
        // By returning 403 Forbidden WITHOUT any CORS headers, we cause:
        //   1. Preflight (OPTIONS) to fail — no Access-Control-Allow-Origin sent back
        //      → browser never sends the actual GET/POST.
        //   2. Simple (non-preflight) requests that do arrive return 403 instead of 200
        //      → response.ok / status checks in ad loaders explicitly fail, so even
        //      naive loaders don't fall back.
        val responseHeaders = mutableMapOf<String, String>()
        responseHeaders["Cache-Control"] = "no-store"
        response.responseHeaders = responseHeaders
        response.setStatusCodeAndReasonPhrase(403, "Forbidden")
        return response
    }

    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
        try {
            val url = request?.url ?: return null
            val scheme = url.scheme?.lowercase(Locale.US) ?: ""
            val host = url.host ?: return null
            val lowercaseHost = host.lowercase(Locale.US)
            val urlStr = url.toString()

            val settings = settingsRepository.settingsFlow.value
            val isAdblockActive = settings.isAdBlockEnabled || settings.enabledAddons.contains("ublock")
            if (!isAdblockActive) {
                return null
            }

            val requestHost = host.lowercase(Locale.US).removePrefix("www.").removePrefix("m.")
            
            val refererUrl = request.requestHeaders["Referer"] ?: request.requestHeaders["referer"]
            val refererHost = try {
                if (refererUrl != null) {
                    android.net.Uri.parse(refererUrl).host?.lowercase(Locale.US)?.removePrefix("www.")?.removePrefix("m.") ?: ""
                } else ""
            } catch (e: Exception) { "" }
            
            val topUrl = session.url
            val topHost = try {
                android.net.Uri.parse(topUrl).host?.lowercase(Locale.US)?.removePrefix("www.")?.removePrefix("m.") ?: ""
            } catch (e: Exception) { "" }

            val isPageWhitelisted = settings.adblockWhitelistedDomains.any { domain ->
                (requestHost.isNotEmpty() && (requestHost == domain || requestHost.endsWith(".$domain"))) ||
                (refererHost.isNotEmpty() && (refererHost == domain || refererHost.endsWith(".$domain"))) ||
                (topHost.isNotEmpty() && (topHost == domain || topHost.endsWith(".$domain")))
            }

            if (isPageWhitelisted) {
                return null
            }

            // === BYPASS: Whitelisted hosts should never be intercepted or blocked ===
            if (AdBlockEngine.whitelistHosts.contains(lowercaseHost)) {
                return null
            }
            var tempHost = lowercaseHost
            var isWhitelisted = false
            while (tempHost.contains(".")) {
                tempHost = tempHost.substringAfter(".")
                if (AdBlockEngine.whitelistHosts.contains(tempHost)) {
                    isWhitelisted = true
                    break
                }
            }
            if (isWhitelisted) {
                return null
            }

            // === BYPASS: Jangan pernah memblokir request utama YouTube player / video stream ===
            if (lowercaseHost.contains("googlevideo.com") || 
                urlStr.contains("youtubei/v1/player") || 
                urlStr.contains("youtubei/v1/next") || 
                urlStr.contains("youtubei/v1/browse") || 
                urlStr.contains("ytimg.com")
            ) {
                return null
            }

            // === BYPASS: infrastruktur analytics / consent (BUKAN iklan) ===
            // googletagmanager (GTM) sering dipakai situs sebagai jalur load script
            // penting dan consent; static.cloudflareinsights adalah beacon Cloudflare
            // yang kalau diblokir bisa memicu ulang bot-check. Memblokir keduanya
            // terbukti bikin situs normal gagal render / konten tidak termuat.
            if (lowercaseHost == "googletagmanager.com" ||
                lowercaseHost == "www.googletagmanager.com" ||
                lowercaseHost == "google-analytics.com" ||
                lowercaseHost == "www.google-analytics.com" ||
                lowercaseHost == "static.cloudflareinsights.com" ||
                lowercaseHost == "cloudflareinsights.com"
            ) {
                return null
            }

            // === MAIN FRAME: JANGAN PERNAH DI-BLOCK dari sini ===
            // Situs seperti sakuranovel.id dan bilibili memerlukan main frame
            // untuk melewati Cloudflare challenge. Hanya block SUB-RESOURCE
            // (gambar iklan, script iklan, tracker) yang jelas iklan.
            // Brave-style: allow main frame, block sub-resources only.
            val isMainFrame = request.isForMainFrame
            if (isMainFrame) {
                val mainFrameSettings = settingsRepository.settingsFlow.value
                val mainFrameAdblockActive = AdBlockEngine.isAdblockActive(mainFrameSettings)
                if (mainFrameAdblockActive) {
                    if (session.isScriptPopup && !session.openerHost.isNullOrEmpty()) {
                        val shouldBlock = AdBlockEngine.shouldBlockScriptPopupNavigation(
                            openerHost = session.openerHost,
                            targetHost = host,
                            isScriptPopup = session.isScriptPopup
                        )
                        if (shouldBlock && !AdBlockEngine.isDownloadFileUrl(urlStr)) {
                            android.util.Log.d("SystemWebViewClient", "Aggressive Block: script popup from ${session.openerHost} to external $host blocked")
                            mainHandler.post {
                                session.requestCloseCallback?.invoke()
                            }
                            return createEmptyBlockedResponse(urlStr, request)
                        }
                    }
                    // Blocked-domain main frames are the exception to the
                    // "never block main frame" rule below: user-blocked and
                    // known judol domains must not be enterable via reload,
                    // history, or a fresh navigation either.
                    val blockedHost = blockedJudolCleanHost(urlStr, mainFrameSettings)
                    if (blockedHost != null && !session.isShowingJudolBlockedPage) {
                        android.util.Log.d("SystemWebViewClient", "Blocking main-frame navigation to blocked judol domain: $blockedHost")
                        view?.let { v ->
                            mainHandler.post { showJudolBlockedPage(v, urlStr, blockedHost) }
                        }
                        return createEmptyBlockedResponse(urlStr, request)
                    }
                    // DO NOT block main frame based on redirect detection.
                    // Allow navigation to proceed, block sub-resources below.
                }
                return null
            }

            // android-webview-video-poster: internal marker → allow
            if (scheme == "android-webview-video-poster") {
                val emptyResponse = WebResourceResponse("image/png", "UTF-8", ByteArrayInputStream(ByteArray(0)))
                val responseHeaders = mutableMapOf<String, String>()
                responseHeaders["Access-Control-Allow-Origin"] = "*"
                responseHeaders["Access-Control-Allow-Methods"] = "GET, POST, OPTIONS"
                responseHeaders["Access-Control-Allow-Headers"] = "*"
                responseHeaders["Cache-Control"] = "no-store"
                emptyResponse.responseHeaders = responseHeaders
                emptyResponse.setStatusCodeAndReasonPhrase(200, "OK")
                return emptyResponse
            }

            // === BRAVE-STYLE: Static asset bypass (anti-layout-break safety net) ===
            // WebPack async chunks (chunkId.css / chunkId.js / font files) and static
            // content extensions must NEVER be blocked at host level. If any ad
            // keyword matches only the *hostname* but the actual path carries
            // standard static-asset extension, the host rule is almost certainly
            // a false positive — which is exactly how Brave handles CDNs.
            //
            // IMPORTANT SPLIT:
            // - Layout-safe assets  → include in bypass (site breaks if blocked)
            // - Media stream assets  → EXCLUDE from bypass (video ads use .m3u8/.ts/.mp4!)
            //   Media content will only bypass host-level blocks when loaded from
            //   the SAME ORIGIN (subdomain-matched) as the top-level page. If a
            //   known-ad-host is delivering a video stream, it MUST be blocked.
            val urlLower = urlStr.lowercase(Locale.US)
            val lastDot = urlLower.lastIndexOf('.')
            val urlExt = if (lastDot != -1 && lastDot > urlLower.lastIndexOf('/')) {
                val q = urlLower.indexOf('?', lastDot)
                val h = urlLower.indexOf('#', lastDot)
                val end = when {
                    q != -1 && h != -1 -> minOf(q, h)
                    q != -1 -> q
                    h != -1 -> h
                    else -> urlLower.length
                }
                urlLower.substring(lastDot, end)
            } else ""
            val layoutAssetExts = setOf(
                ".js", ".css", ".mjs", ".cjs",
                ".woff", ".woff2", ".ttf", ".otf", ".eot",
                ".map", ".svg", ".webp", ".avif",
                ".png", ".jpg", ".jpeg", ".gif", ".ico", ".bmp",
                ".wasm", ".glb", ".gltf", ".json", ".geojson",
                ".toml", ".yaml", ".yml",
                // Audio-only files that are often site UI feedback, not video ads
                ".mp3", ".wav", ".aac", ".ogg", ".flac", ".m4a"
            )
            // Media stream extensions — typical vector for ad/video creative delivery.
            // ONLY whitelist them against host-level blocking when same-origin to page.
            val mediaStreamExts = setOf(
                ".mp4", ".m3u8", ".ts", ".webm", ".mov", ".m4s", ".f4v", ".flv",
                ".m4v", ".3gp", ".mpd", ".ism", ".ismv", ".isma", ".mkv"
            )
            val isLayoutAsset = urlExt.isNotEmpty() && layoutAssetExts.contains(urlExt)
            val isMediaAsset = urlExt.isNotEmpty() && mediaStreamExts.contains(urlExt)
            // Final: asset gets host-level-block bypass ONLY if safe layout asset,
            // OR media stream (same-origin maupun CDN pihak ketiga). Video player
            // hampir selalu streaming dari domain CDN terpisah (contoh: cdn.*, *.media,
            // *.m3u8), jadi memblokir host media berarti player tidak bisa diputar.
            // Iklan video tetap ditangani lewat script/iframe + path keyword, bukan host.
            val isStaticAsset = isLayoutAsset || isMediaAsset

            // Request stylesheet (header Accept: text/css). Endpoint CSS banyak
            // yang TANPA ekstensi ".css" (mis. /resource/CssResource/get/?...),
            // sehingga lolos dari bypass static-asset di atas dan dianggap bukan
            // aset layout → kena host-block/keyword-block → HTML termuat tapi
            // halaman tampil tanpa styling.
            val reqAcceptHeader = request.requestHeaders?.get("Accept")
                ?: request.requestHeaders?.get("accept") ?: ""
            val isStylesheetRequest = reqAcceptHeader.contains("text/css", ignoreCase = true)

            // === BLOCK: Youtube ad sub-resources ===
            // (explicit path-based check — works for both static and non-static)
            if (!isStylesheetRequest && lowercaseHost.contains("youtube.com") && (
                    urlStr.contains("/pagead/") ||
                    urlStr.contains("/ptracking") ||
                    urlStr.contains("ad_break") ||
                    urlStr.contains("adunit") ||
                    urlStr.contains("adserve") ||
                    urlStr.contains("adservice") ||
                    urlStr.contains("doubleclick") ||
                    urlStr.contains("googlesyndication") ||
                    urlStr.contains("googlead") ||
                    urlStr.contains("/api/stats/ads") ||
                    urlStr.contains("/get_midroll_info") ||
                    urlStr.contains("&ad_type=") ||
                    urlStr.contains("&ad_preroll") ||
                    urlStr.contains("&admodule=") ||
                    urlStr.contains("?ad_") ||
                    urlStr.contains("yt.ads") ||
                    urlStr.contains("&adframe=") ||
                    urlStr.contains("&masthead=")
                )) {
                logBlock("youtube-keyword", urlStr)
                return createEmptyBlockedResponse(urlStr, request)
            }

            // === BLOCK: VAST / VPAID / Outstream Video Ads ===
            // Stylesheet (Accept: text/css) dikecualikan — query string CSS sering
            // kebetulan mengandung keyword di bawah (ad_tag, pixelid=, dst).
            if (!isStylesheetRequest && (
                urlStr.contains("vast.xml", ignoreCase = true) ||
                urlStr.contains("/vast/", ignoreCase = true) ||
                urlStr.contains("/vpaid/", ignoreCase = true) ||
                urlStr.contains("vpaid.js", ignoreCase = true) ||
                urlStr.contains("ad_type=vast", ignoreCase = true) ||
                urlStr.contains("ad_type=vpaid", ignoreCase = true) ||
                urlStr.contains("/videoads", ignoreCase = true) ||
                urlStr.contains("/videoad/", ignoreCase = true) ||
                urlStr.contains("/vads/", ignoreCase = true) ||
                urlStr.contains("outstream", ignoreCase = true) ||
                urlStr.contains("instream", ignoreCase = true) ||
                urlStr.contains("/midroll", ignoreCase = true) ||
                urlStr.contains("/preroll", ignoreCase = true) ||
                urlStr.contains("ad_delivery", ignoreCase = true) ||
                urlStr.contains("ad-delivery", ignoreCase = true) ||
                urlStr.contains("video-ad", ignoreCase = true) ||
                urlStr.contains("video_ad", ignoreCase = true) ||
                urlStr.contains("videoad", ignoreCase = true) ||
                urlStr.contains("ad_break", ignoreCase = true) ||
                urlStr.contains("adbreak", ignoreCase = true) ||
                urlStr.contains("video_ad_placement", ignoreCase = true) ||
                urlStr.contains("video-ads", ignoreCase = true) ||
                urlStr.contains("ads/video", ignoreCase = true) ||
                urlStr.contains("adserver/video", ignoreCase = true) ||
                urlStr.contains("admanager/video", ignoreCase = true) ||
                urlStr.contains("adplayer", ignoreCase = true) ||
                urlStr.contains("ad_tag", ignoreCase = true) ||
                urlStr.contains("addelivery", ignoreCase = true) ||
                urlStr.contains("media_ads", ignoreCase = true) ||
                urlStr.contains("video_ads", ignoreCase = true) ||
                // HLS playlist / ad manifest endpoints common on traffic/exo/fegekejynewyhe
                // networks. Path layout: /do2/<hash>/master[?...], /do2/<hash>/slave/...m3u8
                // Catatan: pola generik "/master?" dan "/slave/" DIHAPUS — keduanya
                // sering muncul di manifest video sah dan memblokir player normal.
                urlStr.contains("/do2/", ignoreCase = true) ||
                // Adblock detection beacons. Sites probe "is an adblocker active?" by
                // loading e.g. /pixel.gif?adblocked=0 — if it loads, the ad loader
                // concludes "no blocker running" and injects video creative.
                // Blocking these makes the probe fail → ad loader skips injection.
                urlStr.contains("adblocked=", ignoreCase = true) ||
                // VAST experiment / A/B landing params
                urlStr.contains("landingvast", ignoreCase = true) ||
                urlStr.contains("abtestvariant=vast", ignoreCase = true) ||
                // Pixel/config endpoints from ad networks
                urlStr.contains("/getpixelconfig", ignoreCase = true) ||
                urlStr.contains("/adintl/", ignoreCase = true) ||
                urlStr.contains("pixelid=", ignoreCase = true) ||
                // Generic tracking pixel (1x1 gif with ad/tracking params)
                (urlStr.contains("/abc.gif", ignoreCase = true) &&
                    (urlStr.contains("abtest=", ignoreCase = true) ||
                        urlStr.contains("vast", ignoreCase = true) ||
                        urlStr.contains("adblocked", ignoreCase = true)))
            )) {
                logBlock("vast-keyword", urlStr)
                return createEmptyBlockedResponse(urlStr, request)
            }

            // === BLOCK: Known ad hosts (hardcoded, pasti iklan) ===
            // BRAVE-STYLE SAFETY: Skip host-level blocking for static assets
            // (.js/.css/.woff/fonts/images). If a streaming-site's CDN host
            // accidentally ends up in an ad domain list (e.g. cdnsolutions.media
            // from a previous user configuration), layout chunks get blocked and
            // the entire site breaks. Static assets on knownAdHosts are still
            // blocked ONLY if the URL path itself contains explicit ad keywords
            // (handled by YouTube/VAST sections above and isUrlPathBlocked below).
            val isHostLevelBlockable = !isStaticAsset
            if (isHostLevelBlockable && knownAdHosts.any { lowercaseHost == it || lowercaseHost.endsWith(".$it") }) {
                logBlock("known-ad-host", urlStr)
                return createEmptyBlockedResponse(urlStr, request)
            }

            // === BLOCK: isJudolHost + AdBlockEngine.isHostBlocked ===
            // isHostBlocked saat ini TIDAK bergantung ke flag adblock aktif/tidak
            // (selalu cek ke adBlockHosts yang di-populate secara SYNC di init).
            // Jadi tidak ada race condition. Judol host = explicit block dari user.
            //
            // Stylesheet dikecualikan: daftar host (easylist/judol/custom/remote)
            // rawan false-positive terhadap CDN pihak pertama yang menyajikan CSS
            // tanpa ekstensi — memblokirnya bikin halaman polos.
            val isListBlockable = isHostLevelBlockable && !isStylesheetRequest
            if (isListBlockable && AdBlockEngine.isJudolHost(context, host)) {
                logBlock("judol-or-blocked-host", urlStr)
                return createEmptyBlockedResponse(urlStr, request)
            }

            if (isListBlockable && AdBlockEngine.isHostBlocked(context, host, settings)) {
                logBlock("host-blocklisted(${lowercaseHost})", urlStr)
                return createEmptyBlockedResponse(urlStr, request)
            }

            if (!request.isForMainFrame && !isStylesheetRequest && AdBlockEngine.isUrlPathBlocked(urlStr)) {
                return createEmptyBlockedResponse(urlStr, request)
            }

            // === BLOCK: Known ad/malware domains from host list ===
            // (no more TLD-level blocking — too many false positives)

            return null
        } catch (e: Exception) {
            android.util.Log.e("SystemWebViewClient", "Error in shouldInterceptRequest", e)
            return null
        }
    }

    // URL yang layak ditampilkan di URL bar. Error page dimuat via loadData, yang
    // membuat WebView.url menjadi "data:text/html,...". Kalau itu diteruskan ke
    // session.url, URL bar menampilkan data: dan refresh berikutnya memuat ulang
    // halaman error, bukan situs aslinya. Jadi data:/about: tidak pernah disimpan.
    private fun normalizeNavUrl(newUrl: String): String {
        return when {
            newUrl == "about:blank" -> "yue://newtab"
            newUrl.startsWith("data:") -> session.url.ifBlank { "yue://newtab" }
            else -> newUrl
        }
    }

    override fun doUpdateVisitedHistory(view: WebView?, u: String?, isReload: Boolean) {
        try {
            super.doUpdateVisitedHistory(view, u, isReload)
            val newUrl = u ?: ""
            if (view != null) session.updateNavigationState(view)
            val isHistoryNav = session.canGoBack || session.canGoForward
            if ((newUrl.isBlank() || newUrl == "about:blank") && !session.isDeliberateNewTab && !isHistoryNav) {
                return
            }
            val normalizedUrl = normalizeNavUrl(newUrl)
            session.url = normalizedUrl

            session.stateCallback?.invoke(
                normalizedUrl,
                session.title,
                session.progress,
                session.combinedCanGoBack,
                session.combinedCanGoForward
            )
        } catch (e: Exception) {
            android.util.Log.e("SystemWebViewClient", "Error in doUpdateVisitedHistory", e)
        }
    }

    override fun onPageStarted(view: WebView?, u: String?, favicon: Bitmap?) {
        try {
            // Reset SEMUA state error di onPageStarted — bukan cuma di onPageFinished.
            // Ini penting: kalau auto-retry / manual reload jalan, onPageStarted
            // akan memanggil kita tapi isShowingErrorPage masih TRUE dari load sebelumnya.
            // Kalau load baru ini juga gagal, guard isShowingErrorPage akan RETURN
            // dan blank page permanen (nggak ada error page, nggak ada retry lagi).
            //
            // Pengecualian: onPageStarted yang berasal dari halaman error ITU SENDIRI
            // (loadDataWithBaseURL). Flag harus tetap TRUE di situ supaya judul halaman
            // error tidak dianggap judul situs yang gagal dimuat (dan guard cycle di
            // onReceivedError tetap bekerja). Reset normal tetap jalan untuk navigasi
            // berikutnya.
            val isErrorPageStart = session.errorPageLoadPending
            session.errorPageLoadPending = false
            if (!isErrorPageStart) {
                session.hasReceivedErrorForCurrentLoad = false
                session.isShowingErrorPage = false
                session.isShowingJudolBlockedPage = false
                session.lastAutoRetryUrl = ""
                session.lastHttpErrorUrl = ""
            }
            // A real navigation started (challenge passed or user moved on) — challenge
            // handling is done either way. NOTE: keep the flag when the challenge page
            // reloads its own URL (Cloudflare re-check) — that path goes through here too.
            if (u != session.cloudflareChallengeUrl) {
                session.isCloudflareChallengeActive = false
            }
            super.onPageStarted(view, u, favicon)
            // Clean up element picker on any page navigation — the JS context is gone
            if (session.elementPickerCallback != null) {
                session.stopElementPickerHelper(notifyClosed = true)
            }
            session.judolPromptCallback?.invoke(null)
            session.externalAppPromptCallback?.invoke(null)
            externalPromptPending = false
            // Blocked-domain guard for reload/history/cache navigations: these
            // may restore the page without a fresh main-frame network block.
            // Skip for our own blocked/error page loads (data: with judol base URL).
            if (!isErrorPageStart && view != null && !session.isShowingJudolBlockedPage) {
                val blockedHost = blockedJudolCleanHost(u ?: "", settingsRepository.settingsFlow.value)
                if (blockedHost != null) {
                    android.util.Log.d("SystemWebViewClient", "Blocking navigation to blocked judol domain: $blockedHost (${u ?: ""})")
                    view.stopLoading()
                    showJudolBlockedPage(view, u ?: "", blockedHost)
                    return
                }
            }
            val newUrl = u ?: ""
            android.util.Log.d("SystemWebViewClient", "onPageStarted url=$newUrl openerHost=${session.openerHost} isScriptPopup=${session.isScriptPopup}")
            // Auto-close popup tab if the first URL is a clearly blocked DIRECT ad landing page.
            // shouldOverrideUrlLoading is NOT called for the initial load in a popup WebView,
            // so we must check here.
            // HOWEVER: Do NOT close for redirect chains or download chains (legitimate content access).
            if (newUrl.isNotEmpty() && newUrl.startsWith("http") && !session.openerHost.isNullOrEmpty()) {
                val currentSettings = settingsRepository.settingsFlow.value
                val isRedirectChain = try {
                    val uri = android.net.Uri.parse(newUrl)
                    uri.queryParameterNames.any { param ->
                        val value = uri.getQueryParameter(param) ?: ""
                        value.startsWith("http://") || value.startsWith("https://")
                    }
                } catch (_: Exception) { false }

                val redirectTargetIsDownload = AdBlockEngine.isDownloadFileUrl(newUrl) ||
                    try {
                        val uri = android.net.Uri.parse(newUrl)
                        uri.queryParameterNames.any { param ->
                            val value = uri.getQueryParameter(param) ?: ""
                            AdBlockEngine.isDownloadFileUrl(value)
                        }
                    } catch (_: Exception) { false }

                val isDirectAdLanding = !isRedirectChain && !redirectTargetIsDownload &&
                    (AdBlockEngine.isUrlRedirectingToBlocked(context, newUrl, currentSettings) ||
                     AdBlockEngine.isSearchEngineWithJudolQuery(context, newUrl))

                if (isDirectAdLanding && !session.isInRedirectChain) {
                    android.util.Log.d("SystemWebViewClient", "Closing popup tab with direct ad landing URL: $newUrl")
                    mainHandler.post {
                        session.requestCloseCallback?.invoke()
                    }
                    return
                }

                // Track redirect chain progress — if the URL is on an ad-network shortener, keep chain alive
                if (isRedirectChain || redirectTargetIsDownload) {
                    session.isInRedirectChain = true
                }
            }
            if (view != null) session.updateNavigationState(view)
            val isHistoryNav = session.canGoBack || session.canGoForward
            if ((newUrl.isBlank() || newUrl == "about:blank") && !session.isDeliberateNewTab && !isHistoryNav) {
                return
            }
            MediaSessionManager.releaseSession(context, session.id)

            val currentSettingsForBg = settingsRepository.settingsFlow.value
            val startedHost = try { android.net.Uri.parse(newUrl).host?.lowercase(Locale.US) ?: "" } catch (e: Exception) { "" }
            val cleanHost = startedHost.removePrefix("www.").removePrefix("m.")
            val isStreamingHost = cleanHost == "spotify.com" || cleanHost == "open.spotify.com" || cleanHost == "netflix.com"
            val isDarkmodeWhitelisted = isStreamingHost || (cleanHost.isNotEmpty() && currentSettingsForBg.darkmodeWhitelistedDomains.contains(cleanHost))
            val isDarkForBg = (currentSettingsForBg.isDarkModeSimulated || currentSettingsForBg.enabledAddons.contains("darkreader")) && !isDarkmodeWhitelisted
            
            // Set dynamic dark mode settings for WebView natively
            session.setForceDarkMode(isDarkForBg)

            val bgColorForPage = if (isDarkForBg) android.graphics.Color.parseColor("#000000") else android.graphics.Color.parseColor("#FFFFFF")
            view?.setBackgroundColor(bgColorForPage)

            val expectedUA = UserAgentManager.getExpectedUserAgent(newUrl, session.isDesktopMode, currentSettingsForBg)
            val isWechatStarted = startedHost.contains("weixin") || startedHost.contains("wechat") ||
                wechatHosts.any { startedHost.endsWith(it) }

            // === INJECT NAVIGATOR OVERRIDE: PALING AWAL, SEBELUM HALAMAN EXECUTE JS-nya ===
            // Ini adalah INJEKSI PALING PENTING untuk lewat Cloudflare.
            // Kita panggil evaluateJavascript DI ATAS (sebelum injectCosmeticFilters dll)
            // agar navigator.* sudah ter-override sebelum situs membacanya.
            val navigatorScript = if (isWechatStarted) {
                WebViewScripts.wechatOverrideScript
            } else {
                val isDesktopUA = expectedUA.contains("Windows") || expectedUA.contains("Macintosh") || expectedUA.contains("X11")
                val acceptLangs = UserAgentManager.getAcceptLanguage()
                getNavigatorOverrideScript(expectedUA, isDesktopUA, acceptLangs)
            }

            // Skip most JS injections for streaming services to avoid React hydration errors
            val isStreamingSite = newUrl.contains("open.spotify.com") || newUrl.contains("netflix.com")

            if (view != null && !session.isDestroyed) {
                try {
                    if (!isStreamingSite) {
                        // === INJECT 1: navigator.* override (PALING AWAL!) ===
                        view.evaluateJavascript(navigatorScript, null)

                        // === INJECT Event Listener Hook for Element Picker Sandbox ===
                        view.evaluateJavascript(WebViewScripts.eventListenerHookScript, null)

                        // === INJECT State Listener for SPA History Transitions ===
                        view.evaluateJavascript(WebViewScripts.stateListenerScript, null)
                    }

                    val currentSettings = settingsRepository.settingsFlow.value

                    // MediaSession hooks untuk SEMUA site (termasuk streaming)
                    // biar metadata/playbackState terhook sebelum page JS jalan.
                    view.evaluateJavascript(WebViewScripts.mediaSessionScript, null)

                    if (!isStreamingSite) {
                        val speedupText = context.getString(com.yue.browser.R.string.video_speedup_indicator)
                        val formattedRate = String.format(java.util.Locale.US, "%.2f", currentSettings.videoSpeedupRate).trimEnd('0').trimEnd('.')
                        view.evaluateJavascript("window.__yue_speedup_enabled__ = ${currentSettings.isVideoSpeedupEnabled}; window.__yue_speedup_rate__ = $formattedRate; window.__yue_speedup_text__ = '$speedupText';", null)

                        val isBgPlayEnabled = if (session.isPrivate) {
                            currentSettings.isBackgroundPlayEnabledPrivate
                        } else {
                            currentSettings.isBackgroundPlayEnabledNormal
                        }
                        if (isBgPlayEnabled) {
                            view.evaluateJavascript(WebViewScripts.visibilityOverrideScript, null)
                        }

                        // === INJECT 2: Dark background jika mode gelap ===
                        if (isDarkForBg && u != null && !u.startsWith("yue://")) {
                            view.evaluateJavascript(
                                """
                                (function() {
                                    try {
                                        if (!document.documentElement) return;
                                        var s = document.createElement('style');
                                        s.setAttribute('data-yue-dark-bg', '1');
                                        s.textContent = 'html, body { background-color: #000 !important; }';
                                        document.documentElement.appendChild(s);
                                    } catch(e) {}
                                })();
                                """.trimIndent(), null
                            )
                        }

                        // === INJECT 3: YouTube ad block ===
                        AdBlockEngine.injectYouTubeAdBlock(view, newUrl)

                        // === INJECT 4: Cosmetic filters (SELALU, tidak bergantung flag) ===
                        AdBlockEngine.injectCosmeticFilters(context, view, u, currentSettings)
                    }
                } catch (e: Exception) {
                    android.util.Log.e("SystemWebViewClient", "Error in onPageStarted evaluations", e)
                }
            }

            val normalizedUrl = normalizeNavUrl(newUrl)
            session.updateUserAgent(normalizedUrl)
            session.url = normalizedUrl
            session.progress = 0
            if (view != null) session.updateNavigationState(view)

            session.stateCallback?.invoke(
                normalizedUrl,
                session.title,
                session.progress,
                session.combinedCanGoBack,
                session.combinedCanGoForward
            )
        } catch (e: Exception) {
            android.util.Log.e("SystemWebViewClient", "Error in onPageStarted", e)
        }
    }

    override fun onPageFinished(view: WebView?, u: String?) {
        try {
            super.onPageFinished(view, u)
            val newUrl = u ?: ""
            if (view != null) session.updateNavigationState(view)

            // If suppressAutoSave was set (error page load), clear it here
            // after the state callback has had a chance to fire.
            if (session.suppressAutoSave) {
                session.suppressAutoSave = false
            }

            val isHistoryNav = session.canGoBack || session.canGoForward
            if ((newUrl.isBlank() || newUrl == "about:blank") && !session.isDeliberateNewTab && !isHistoryNav) {
                return
            }
            val normalizedUrl = normalizeNavUrl(newUrl)
            session.url = normalizedUrl
            // Back-forward-cache / state restores may not re-run onPageStarted
            // through the network; enforce the domain block here too.
            if (!session.isShowingErrorPage && !session.isShowingJudolBlockedPage &&
                !newUrl.startsWith("data:") && view != null
            ) {
                val blockedHost = blockedJudolCleanHost(
                    normalizedUrl,
                    settingsRepository.settingsFlow.value,
                )
                if (blockedHost != null) {
                    android.util.Log.d("SystemWebViewClient", "Blocking finished load of blocked judol domain: $blockedHost")
                    showJudolBlockedPage(view, normalizedUrl, blockedHost)
                    return
                }
            }
            session.progress = 100
            if (!session.hasReceivedErrorForCurrentLoad && normalizedUrl != "yue://newtab" && !normalizedUrl.startsWith("data:")) {
                session.isShowingErrorPage = false
                session.lastFailedUrl = null
            }
            // Reset retry tracking setelah halaman berhasil dimuat.
            if (normalizedUrl != "yue://newtab") {
                session.lastAutoRetryUrl = ""
                session.lastHttpErrorUrl = ""
            }

            session.stateCallback?.invoke(
                normalizedUrl,
                session.title,
                session.progress,
                session.combinedCanGoBack,
                session.combinedCanGoForward
            )

            // Reset SPA depth on full page navigation (new document loaded)
            session.resetSpaDepth()

            view?.post {
                try {
                    if (session.isDestroyed) return@post
                    scheduleJudolContentScan(view, newUrl)
                    val currentSettings = settingsRepository.settingsFlow.value
                    AdBlockEngine.injectYouTubeAdBlock(view, u)
                    
                    // Inject Event Listener Hook for Element Picker Sandbox
                    view.evaluateJavascript(WebViewScripts.eventListenerHookScript, null)

                    // Inject State Listener for SPA History Transitions
                    view.evaluateJavascript(WebViewScripts.stateListenerScript, null)

                    val speedupText = context.getString(com.yue.browser.R.string.video_speedup_indicator)
                    val formattedRate = String.format(java.util.Locale.US, "%.2f", currentSettings.videoSpeedupRate).trimEnd('0').trimEnd('.')
                    view.evaluateJavascript("window.__yue_speedup_enabled__ = ${currentSettings.isVideoSpeedupEnabled}; window.__yue_speedup_rate__ = $formattedRate; window.__yue_speedup_text__ = '$speedupText';", null)

                    // Inject Media Session hooks and listeners
                    view.evaluateJavascript(WebViewScripts.mediaSessionScript, null)

                    val isBgPlayEnabled = if (session.isPrivate) {
                        currentSettings.isBackgroundPlayEnabledPrivate
                    } else {
                        currentSettings.isBackgroundPlayEnabledNormal
                    }
                    if (isBgPlayEnabled) {
                        view.evaluateJavascript(WebViewScripts.visibilityOverrideScript, null)
                    }
                
                    val matchingScripts = com.yue.browser.data.repository.UserScriptRepositoryImpl.instance.getMatchingScripts(newUrl)
                    UserScriptEngine.injectScripts(view, matchingScripts, context)

                    if (newUrl.contains("chromewebstore.google.com") || newUrl.contains("addons.mozilla.org") || newUrl.contains("microsoftedge.microsoft.com")) {
                        val enabledAddonsJson = currentSettings.enabledAddons.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }
                        view.evaluateJavascript(WebViewScripts.getExtensionStoreInstallerScript(enabledAddonsJson), null)
                    }

                    // Inject password detection & autofill prompt
                    if (newUrl.startsWith("http")) {
                        view.evaluateJavascript(PasswordAutoFillScripts.detectionScript, null)
                        try {
                            com.yue.browser.data.repository.PasswordRepositoryImpl.instance.initialize(context)
                            val match = com.yue.browser.data.repository.PasswordRepositoryImpl.instance.getPasswordForUrl(newUrl)
                            if (match != null && (match.username.isNotBlank() || match.password.isNotBlank())) {
                                val host = try { android.net.Uri.parse(newUrl).host ?: "" } catch (e: Exception) { "" }
                                val siteName = match.name.ifBlank { host }
                                val autofillSettings = settingsRepository.settingsFlow.value
                                val pageHost = try { android.net.Uri.parse(newUrl).host?.lowercase(Locale.US) ?: "" } catch (e: Exception) { "" }
                                val cleanHostForAutofill = pageHost.removePrefix("www.").removePrefix("m.")
                                val isDarkmodeWhitelisted = cleanHostForAutofill.isNotEmpty() && autofillSettings.darkmodeWhitelistedDomains.contains(cleanHostForAutofill)
                                val isDarkForAutofill = (autofillSettings.isDarkModeSimulated || autofillSettings.enabledAddons.contains("darkreader")) && !isDarkmodeWhitelisted
                                val accentColor = if (isDarkForAutofill) "#f472b6" else "#EC4899"
                                val labelSaved = context.getString(com.yue.browser.R.string.autofill_saved_password)
                                val labelNotNow = context.getString(com.yue.browser.R.string.autofill_not_now)
                                val labelFill = context.getString(com.yue.browser.R.string.autofill_fill)
                                view.evaluateJavascript(
                                    PasswordAutoFillScripts.getAutofillPromptScript(
                                        match.username, match.password, siteName,
                                        isDarkForAutofill, accentColor,
                                        labelSaved, labelNotNow, labelFill
                                    ),
                                    null
                                )
                            }
                        } catch (e: Exception) {
                            android.util.Log.e("SystemWebViewClient", "Autofill prompt error", e)
                        }
                    }

                    // Retry stylesheet yang gagal dimuat. WebView tidak me-retry
                    // sub-resource: CSS putus sekali → halaman tampil tanpa styling
                    // padahal HTML termuat. Tunggu 2,5 dtk supaya load normal yang
                    // masih berjalan tidak ikut ke-restart.
                    if (newUrl.startsWith("http") && !session.isDestroyed) {
                        view?.postDelayed({
                            try {
                                if (session.isDestroyed) return@postDelayed
                                view?.evaluateJavascript(WebViewScripts.stylesheetRetryScript) { result ->
                                    val n = result?.trim('"') ?: "0"
                                    if (n != "0" && n != "skip" && n != "err") {
                                        android.util.Log.w("YueAdBlock", "stylesheet retry: $n link(s) re-fetched on $newUrl")
                                    }
                                }
                            } catch (e: Exception) {
                                android.util.Log.e("SystemWebViewClient", "stylesheet retry error", e)
                            }
                        }, 2500L)
                    }
                } catch (e: Exception) {
                    android.util.Log.e("SystemWebViewClient", "Error in onPageFinished post block", e)
                }
            }

            if (!isPrivate && normalizedUrl != "yue://newtab" && normalizedUrl.isNotBlank()) {
                val currentSettings = settingsRepository.settingsFlow.value
                if (!AdBlockEngine.isUrlRedirectingToBlocked(context, normalizedUrl, currentSettings)) {
                    // Dokumen halaman error dimuat via loadDataWithBaseURL — judulnya
                    // ("Webpage not available" / "Yue Browser — ...") bukan judul situs.
                    // Kirim judul kosong supaya repository mempertahankan judul lama, dan
                    // kalau belum pernah ada, jatuh ke URL.
                    val isErrorDocument = session.isShowingErrorPage ||
                        view?.originalUrl?.startsWith("data:") == true
                    val pageTitle = if (isErrorDocument) "" else (view?.title ?: "")
                    com.yue.browser.data.repository.HistoryRepositoryImpl.instance.addHistory(normalizedUrl, pageTitle)
                }
            }

            view?.evaluateJavascript(
                """
                (function() {
                    try {
                        var lang = document.documentElement.lang || '';
                        var bodyLang = document.body.lang || '';
                        return lang || bodyLang || 'unknown';
                    } catch(e) { return 'unknown'; }
                })()
                """.trimIndent(),
                { result ->
                    try {
                        val detectedLang = result?.replace("\"", "") ?: "unknown"
                        val cleanDetected = if (detectedLang.lowercase().startsWith("in") || detectedLang.lowercase().startsWith("id")) "in" else detectedLang.split("-")[0].lowercase()
                        val systemLang = java.util.Locale.getDefault().language.let { if (it == "id" || it == "in") "in" else it.split("-")[0].lowercase() }
                        if (cleanDetected != "unknown" && cleanDetected != systemLang) {
                            session.onLanguageDetected?.invoke(cleanDetected)
                        }
                    } catch (e: Exception) {
                    }
                }
            )
        } catch (e: Exception) {
            android.util.Log.e("SystemWebViewClient", "Error in onPageFinished", e)
        }
    }

    override fun onReceivedError(
        view: WebView?,
        request: android.webkit.WebResourceRequest?,
        error: android.webkit.WebResourceError?
    ) {
        try {
            super.onReceivedError(view, request, error)
            val isMainFrame = request?.isForMainFrame ?: true
            if (!isMainFrame) {
                // Sub-resource gagal (CSS/JS/gambar). WebView TIDAK me-retry
                // sub-resource — kalau request CSS putus sekali, halaman tetap
                // termuat tapi tanpa styling. Catat untuk diagnosa; aborted
                // (-3/-10) saat pindah halaman di-skip biar log gak berisik.
                val subCode = error?.errorCode ?: 0
                val subUrl = request?.url?.toString() ?: ""
                if (subUrl.isNotEmpty() && subCode != -3 && subCode != -10) {
                    android.util.Log.w("SystemWebViewClient", "subresource failed code=$subCode url=$subUrl")
                }
                return
            }

            val errorCode = error?.errorCode ?: 0
            val desc = error?.description?.toString() ?: ""
            val failingUrlRaw = request?.url?.toString() ?: view?.url ?: ""
            // Jika error terjadi saat yang tampil adalah error page (request.url
            // bisa jatuh ke view.url = "data:text/html,..."), substitusi ke URL
            // asli. Kalau tidak, error page berikutnya dimuat dengan base data:
            // → WebView.url & history entry jadi data: permanen.
            val failingUrl = if (failingUrlRaw.startsWith("data:") || failingUrlRaw.startsWith("about:")) {
                session.url.takeIf { it.startsWith("http") }
                    ?: session.lastFailedUrl?.takeIf { it.startsWith("http") }
                    ?: failingUrlRaw
            } else {
                failingUrlRaw
            }
            val isOffline = !WebViewErrorPage.isNetworkAvailable(context)

            // Ignore cancelled/aborted requests and unsupported schemes (e.g. external app links/intents)
            // to prevent the custom connection error screen from overriding the UI unexpectedly.
            val isAborted = errorCode == -3 ||
                            errorCode == -10 ||
                            desc.contains("aborted", ignoreCase = true)
            if (isAborted) {
                return
            }

            // A Cloudflare challenge is rendering — do NOT retry or show the error page,
            // both would abort the challenge JS before it can mint cf_clearance.
            // Valid while the challenge page is the current page and recent; challenge
            // re-checks reload the same URL, so a same-URL onPageStarted must not clear it.
            val challengeFresh = System.currentTimeMillis() - session.cloudflareChallengeTime < 90_000
            if (session.isCloudflareChallengeActive && errorCode == -1 &&
                failingUrl == session.cloudflareChallengeUrl && challengeFresh
            ) {
                android.util.Log.d("SystemWebViewClient", "Suppressing error handling while Cloudflare challenge runs: $failingUrl")
                return
            }

            // Guard penting: kalau kita SEDANG menampilkan error page (loadDataWithBaseURL),
            // jangan auto-retry atau load error page LAGI — ini mencegah infinite cycle
            // error page → error → load error page → error → ... yang bikin blank page.
            if (session.isShowingErrorPage) {
                android.util.Log.w("SystemWebViewClient", "onReceivedError while already showing error page, ignoring to prevent cycle: $failingUrl")
                return
            }
            if (session.isShowingJudolBlockedPage) {
                android.util.Log.d("SystemWebViewClient", "onReceivedError ignored while showing judol blocked page: $failingUrl")
                return
            }

            // Non-retryable errors: auto-retry won't help, so skip auto-retry entirely
            // and just show the error page once.
            // Note: ERR_CLEARTEXT_NOT_PERMITTED (-12) is no longer non-retryable
            // because usesCleartextTraffic=true allows cleartext connections now.
            val isNonRetryable = errorCode == -14 ||  // ERR_UNSUPPORTED_SCHEME
                                  errorCode == -11 ||  // ERR_TOO_MANY_REQUESTS
                                  errorCode == -5 ||   // ERR_UNREACHABLE_HOST
                                  errorCode == -6      // ERR_FILE_NOT_FOUND

            session.hasReceivedErrorForCurrentLoad = true
            session.isShowingErrorPage = true
            session.lastFailedUrl = failingUrl

            // Auto-retry on cache miss: the cached entry expired/was evicted, so just fetch fresh.
            // Without this, WebView may show its default error page instead of Yue's custom one.
            val isCacheMiss = desc.contains("cache_miss", ignoreCase = true) ||
                              desc.contains("cache miss", ignoreCase = true)
            if (isCacheMiss && !isOffline && !isNonRetryable && session.lastAutoRetryUrl != failingUrl) {
                session.lastAutoRetryUrl = failingUrl
                view?.postDelayed({
                    try {
                        if (view.url == failingUrl ||
                            view.url?.startsWith("data:") == true ||
                            view.url?.startsWith("about:") == true) {
                            session.lastOverrideTime = System.currentTimeMillis()
                            session.lastOverrideUrl = failingUrl
                            session.lastHttpErrorUrl = ""
                            view.loadUrl(failingUrl)
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("SystemWebViewClient", "Cache-miss auto-retry failed", e)
                    }
                }, 300)
                return
            }
            if (failingUrl.startsWith("yue://")) return
            // Suppress jika ini adalah abort dari loadUrl() kita sendiri
            // (bukan error dari server).
            val timeSinceOverride = System.currentTimeMillis() - session.lastOverrideTime
            val isOurAbort = !isOffline
                    && timeSinceOverride < 2000
                    && failingUrl == session.lastOverrideUrl
                    && session.lastHttpErrorUrl != failingUrl
            if (isOurAbort) return

            // Jika ada HTTP error (mis. 403 dari Cloudflare) yang menyebabkan
            // ERR_FAILED, coba auto-retry sekali sebelum tampilkan error page.
            // Cloudflare 403 biasanya transient: retry berhasil setelah delay singkat.
            val isHttpErrorCaused = session.lastHttpErrorUrl == failingUrl
            if (!isOffline && !isNonRetryable && isHttpErrorCaused && session.lastAutoRetryUrl != failingUrl) {
                session.lastAutoRetryUrl = failingUrl
                android.util.Log.d("SystemWebViewClient", "Auto-retrying after HTTP error for: $failingUrl")
                view?.postDelayed({
                    try {
                        if (view.url == failingUrl ||
                            view.url?.startsWith("data:") == true ||
                            view.url?.startsWith("about:") == true) {
                            val expectedUA = UserAgentManager.getExpectedUserAgent(
                                failingUrl, session.isDesktopMode,
                                settingsRepository.settingsFlow.value
                            )
                            val headers = hashMapOf<String, String>()
                            headers["User-Agent"] = expectedUA
                            headers["X-Requested-With"] = ""
                            session.lastOverrideTime = System.currentTimeMillis()
                            session.lastOverrideUrl = failingUrl
                            session.lastHttpErrorUrl = ""
                            view.loadUrl(failingUrl, headers)
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("SystemWebViewClient", "Auto-retry failed", e)
                    }
                }, 800)
                return
            }

            val currentSettings = settingsRepository.settingsFlow.value
            val host = try { android.net.Uri.parse(failingUrl).host?.lowercase(Locale.US) ?: "" } catch (e: Exception) { "" }
            val cleanHostError = host.removePrefix("www.").removePrefix("m.")
            val isWhitelisted = cleanHostError.isNotEmpty() && currentSettings.darkmodeWhitelistedDomains.contains(cleanHostError)
            val isDarkActive = (currentSettings.isDarkModeSimulated || currentSettings.enabledAddons.contains("darkreader")) && !isWhitelisted

            val errorHtml = WebViewErrorPage.getCustomErrorHtml(
                context = context,
                failedUrl = failingUrl,
                errorCode = errorCode,
                description = desc,
                isDarkActive = isDarkActive,
                isPrivate = isPrivate
            )
            // Suppress autoSave while loading error page to prevent saving
            // a corrupted WebView history to the JSON state.
            session.suppressAutoSave = true
            // Tandai bahwa onPageStarted berikutnya berasal dari halaman error ini,
            // supaya flag isShowingErrorPage tidak ikut di-reset.
            session.errorPageLoadPending = true
            try {
                view?.loadDataWithBaseURL(failingUrl, errorHtml, "text/html", "UTF-8", failingUrl)
            } catch (_: Exception) {
                try {
                    view?.loadDataWithBaseURL(null, errorHtml, "text/html", "UTF-8", null)
                } catch (_: Exception) {
                    android.util.Log.e("SystemWebViewClient", "Failed to load error page")
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("SystemWebViewClient", "Error in onReceivedError", e)
        }
    }

    override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
        android.util.Log.e("SystemWebViewClient", "onRenderProcessGone triggered. didCrash = ${detail?.didCrash()}")
        view?.post {
            try {
                view.reload()
            } catch (e: Exception) {
                android.util.Log.e("SystemWebViewClient", "Failed to reload webview after render process gone", e)
            }
        }
        return true
    }

    override fun onReceivedHttpError(
        view: WebView?,
        request: android.webkit.WebResourceRequest?,
        errorResponse: android.webkit.WebResourceResponse?
    ) {
        try {
            super.onReceivedHttpError(view, request, errorResponse)
            val isMainFrame = request?.isForMainFrame ?: false
            val failingUrl = request?.url?.toString() ?: view?.url ?: ""
            val statusCode = errorResponse?.statusCode ?: 0
            android.util.Log.w("SystemWebViewClient", "HTTP error $statusCode loading $failingUrl")
            // Our own blocked-domain response (403) must not feed the
            // auto-retry machinery in onReceivedError.
            if (session.isShowingJudolBlockedPage) return

            // Cloudflare managed challenge: the 403 response body IS the challenge page.
            // Its JS must run untouched to mint cf_clearance. Flag it so onReceivedError
            // doesn't auto-retry (which aborts the challenge) or show the error page.
            if (isMainFrame && statusCode >= 400) {
                val isCfChallenge = try {
                    errorResponse?.getResponseHeaders()?.any { (k, v) ->
                        k.equals("cf-mitigated", ignoreCase = true) && v.contains("challenge", ignoreCase = true)
                    } == true
                } catch (_: Exception) { false }
                if (isCfChallenge) {
                    session.isCloudflareChallengeActive = true
                    session.cloudflareChallengeUrl = failingUrl
                    session.cloudflareChallengeTime = System.currentTimeMillis()
                    android.util.Log.d("SystemWebViewClient", "Cloudflare challenge detected, letting it run: $failingUrl")
                    return
                }
                session.lastHttpErrorUrl = failingUrl
            }
        } catch (e: Exception) {
            android.util.Log.e("SystemWebViewClient", "Error in onReceivedHttpError", e)
        }
    }

    // ========================================================================
    // Judol content scan (second layer behind hostname detection)
    // ========================================================================

    private fun scheduleJudolContentScan(view: WebView, url: String) {
        try {
            val settings = settingsRepository.settingsFlow.value
            if (!settings.isJudolContentScanEnabled) return
            if (!AdBlockEngine.isAdblockActive(settings)) return
            if (isPrivate || session.isPrivate || session.isShowingErrorPage) return
            if (session.isCloudflareChallengeActive) return
            if (!url.startsWith("http://") && !url.startsWith("https://")) return

            val host = try {
                android.net.Uri.parse(url).host?.lowercase(Locale.US) ?: ""
            } catch (_: Exception) {
                ""
            }
            if (host.isBlank()) return
            val cleanHost = JudolContentScanner.normalizeHost(host)
            if (JudolContentScanner.isSafeHost(cleanHost)) return

            val now = System.currentTimeMillis()
            if ((settings.judolAllowedHosts[cleanHost] ?: 0L) > now) return
            val isWhitelisted = settings.adblockWhitelistedDomains.any {
                cleanHost == it || cleanHost.endsWith(".$it")
            } || AdBlockEngine.whitelistHosts.any {
                cleanHost == it || cleanHost.endsWith(".$it")
            }
            if (isWhitelisted) return
            // Already-known judol/blocked hosts are handled pre-load; no prompt needed.
            if (AdBlockEngine.isJudolHost(context, host) ||
                AdBlockEngine.isHostBlocked(context, host, settings)
            ) {
                return
            }

            if (session.judolScanInFlightUrl == url || session.judolPromptedUrl == url) return
            session.judolScanInFlightUrl = url

            fun isStillOnHost(): Boolean {
                val currentHost = try {
                    android.net.Uri.parse(view.url ?: "").host ?: ""
                } catch (_: Exception) {
                    ""
                }
                return JudolContentScanner.normalizeHost(currentHost) == cleanHost
            }

            fun evaluateOnce(attempt: Int) {
                view.evaluateJavascript(JudolContentScanner.EXTRACTION_SCRIPT) { result ->
                    if (session.judolScanInFlightUrl == url) session.judolScanInFlightUrl = ""
                    if (session.isDestroyed || !isStillOnHost() || session.isCloudflareChallengeActive) {
                        return@evaluateJavascript
                    }
                    try {
                        val features = JudolContentScanner.parseFeatures(result) ?: return@evaluateJavascript
                        val freshSettings = settingsRepository.settingsFlow.value
                        val verdict = JudolContentScanner.evaluate(context, freshSettings, cleanHost, features)
                        android.util.Log.d(
                            "JudolScan",
                            "attempt=$attempt host=$cleanHost textLen=${features.textLength} " +
                                "articleLen=${features.articleTextLength} hasPw=${features.hasPasswordInput} " +
                                "anchors=${features.anchorTexts.size} buttons=${features.buttonTexts.size} " +
                                "links=${features.linkHosts.size} hints=${features.inputHints.size} frames=${features.frameSrcs} " +
                                "prompt=${verdict.shouldPrompt} judol=${verdict.judolScore} editorial=${verdict.editorialScore} signals=${verdict.signals}",
                        )
                        if (!verdict.shouldPrompt) {
                            // SPA pages (e.g. direct register forms) render their
                            // real content well after onPageFinished. If this
                            // first scan saw an unsettled shell, retry once.
                            val looksUnsettled = features.textLength < 1500
                            if (attempt < 4 && looksUnsettled) {
                                session.judolScanInFlightUrl = url
                                view.postDelayed({ evaluateOnce(attempt + 1) }, 5000L)
                            }
                            return@evaluateJavascript
                        }
                        // Deliberately do NOT mark promptedUrl here: dismissal
                        // without a choice must prompt again on the next load.
                        // Only Allow/Block (inside the request actions) settles it.
                        presentJudolPrompt(view, url, cleanHost, verdict, freshSettings)
                    } catch (e: Exception) {
                        android.util.Log.e("SystemWebViewClient", "Judol content scan failed", e)
                    }
                }
            }

            view.postDelayed({
                try {
                    if (session.isDestroyed) {
                        if (session.judolScanInFlightUrl == url) session.judolScanInFlightUrl = ""
                        return@postDelayed
                    }
                    if (!isStillOnHost() || session.isCloudflareChallengeActive) {
                        if (session.judolScanInFlightUrl == url) session.judolScanInFlightUrl = ""
                        return@postDelayed
                    }
                    evaluateOnce(0)
                } catch (e: Exception) {
                    if (session.judolScanInFlightUrl == url) session.judolScanInFlightUrl = ""
                    android.util.Log.e("SystemWebViewClient", "Judol content scan scheduling failed", e)
                }
            }, 900L)
        } catch (e: Exception) {
            android.util.Log.e("SystemWebViewClient", "Judol content scan scheduling failed", e)
        }
    }

    /**
     * Returns the cleaned host if this navigation must be blocked outright:
     * either the user blocked the domain (custom filter list — this is also
     * where prompt/auto blocks land) or it is a known judol host. Main-frame
     * requests are deliberately not blocked in shouldInterceptRequest
     * (Cloudflare challenges need them), so reload/history/cache restores
     * must be stopped here at the navigation layer instead.
     */
    private fun blockedJudolCleanHost(
        url: String,
        settings: com.yue.browser.domain.model.BrowserSettings,
    ): String? {
        if (!AdBlockEngine.isAdblockActive(settings)) return null
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        val host = try {
            android.net.Uri.parse(url).host?.lowercase(Locale.US) ?: ""
        } catch (_: Exception) {
            ""
        }
        if (host.isBlank()) return null
        val cleanHost = JudolContentScanner.normalizeHost(host)
        val isWhitelisted = settings.adblockWhitelistedDomains.any {
            cleanHost == it || cleanHost.endsWith(".$it")
        } || AdBlockEngine.whitelistHosts.any {
            cleanHost == it || cleanHost.endsWith(".$it")
        }
        if (isWhitelisted) return null
        val customBlocked = settings.customAdBlockFilters.any {
            cleanHost == it || cleanHost.endsWith(".$it")
        }
        // Only user-blocked domains and the server-verified judol list block
        // navigation outright. isJudolHost includes every generic ad host
        // (easylist/abpindo extractions), which would false-positive real
        // sites like shopee.co.id (in abpindo only as a $popup target).
        return if (customBlocked || AdBlockEngine.isVerifiedJudolHost(context, host)) cleanHost else null
    }

    private fun presentJudolPrompt(
        view: WebView,
        url: String,
        cleanHost: String,
        verdict: JudolVerdict,
        settings: com.yue.browser.domain.model.BrowserSettings,
    ) {
        fun blockDomain() {
            session.judolPromptedUrl = url
            settingsRepository.addCustomAdBlockFilter(cleanHost)
            val sharingEnabled = settingsRepository.settingsFlow.value.judolReportSharingEnabled
            if (sharingEnabled && !isPrivate && !session.isPrivate) {
                try {
                    val path = try {
                        android.net.Uri.parse(url).encodedPath?.ifBlank { "/" } ?: "/"
                    } catch (_: Exception) {
                        "/"
                    }
                    JudolReportQueue(context.applicationContext).enqueue(
                        JudolReportQueue.newReport(
                            host = cleanHost,
                            path = path,
                            signals = verdict.signals,
                            judolScore = verdict.judolScore,
                            editorialScore = verdict.editorialScore,
                            appVersion = BuildConfig.VERSION_NAME,
                        ),
                    )
                } catch (e: Exception) {
                    android.util.Log.e("SystemWebViewClient", "Failed to queue judol report", e)
                }
            }
            showJudolBlockedPage(view, url, cleanHost)
        }

        // Auto-block mode: block immediately without prompting. The domain
        // lands in the same custom-filter list the user can unblock from
        // Settings → Adblock Filters.
        if (settingsRepository.settingsFlow.value.isJudolAutoBlockEnabled) {
            blockDomain()
            return
        }

        val callback = session.judolPromptCallback
        if (callback == null) {
            android.util.Log.w("SystemWebViewClient", "No judol prompt callback wired; skipping prompt for $cleanHost")
            return
        }

        setJudolBlur(view, enabled = true)
        val request = com.yue.browser.data.adblock.JudolPromptRequest(
            tabId = session.id,
            url = url,
            host = cleanHost,
            verdict = verdict,
            showReportNote = settings.judolReportSharingEnabled && !isPrivate && !session.isPrivate,
            onBlock = { blockDomain() },
            onAllow = {
                // Decision made: settle this URL + remember host for 30 days.
                session.judolPromptedUrl = url
                val expiresAt = System.currentTimeMillis() + JUDOL_ALLOW_DURATION_MS
                settingsRepository.recordJudolAllowedHost(cleanHost, expiresAt)
                setJudolBlur(view, enabled = false)
            },
            onDismiss = {
                // No decision: deliberately leave promptedUrl unset so the
                // next load of this page prompts again.
                setJudolBlur(view, enabled = false)
            },
        )
        try {
            callback(request)
        } catch (e: Exception) {
            setJudolBlur(view, enabled = false)
            android.util.Log.e("SystemWebViewClient", "Failed to present judol prompt", e)
        }
    }

    private fun setJudolBlur(view: WebView, enabled: Boolean) {
        try {
            val script = if (enabled) {
                "(function(){try{var s=document.getElementById('__yue_judol_blur__');if(!s){s=document.createElement('style');s.id='__yue_judol_blur__';s.textContent='html{filter:blur(5px)!important}';(document.head||document.documentElement).appendChild(s);}}catch(e){}})()"
            } else {
                "(function(){try{var s=document.getElementById('__yue_judol_blur__');if(s)s.remove();}catch(e){}})()"
            }
            view.evaluateJavascript(script, null)
        } catch (_: Exception) {
        }
    }

    private fun showJudolBlockedPage(view: WebView, url: String, cleanHost: String) {
        try {
            view.stopLoading()
            session.suppressAutoSave = true
            session.errorPageLoadPending = true
            // Mark as error/blocked page so the navigation guards in
            // onPageStarted/onPageFinished skip this loadData page (its base
            // URL is the blocked judol URL) instead of looping reloads.
            session.isShowingErrorPage = true
            session.isShowingJudolBlockedPage = true
            // Reuse the standard Yue error page design (moon illustration,
            // badge, advanced details) instead of a one-off blocked page.
            val currentSettings = settingsRepository.settingsFlow.value
            // Follow the *app* theme for this page (like the Yue error pages'
            // chrome), not the webpage dark-mode simulation: appThemeMode
            // dark/light/system decides.
            val isDarkActive = when (currentSettings.appThemeMode) {
                "dark" -> true
                "light" -> false
                else -> (context.resources.configuration.uiMode and
                    android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                    android.content.res.Configuration.UI_MODE_NIGHT_YES
            }
            val html = WebViewErrorPage.getBlockedDomainHtml(
                context = context,
                blockedUrl = url,
                blockedHost = cleanHost,
                isDarkActive = isDarkActive,
                isPrivate = isPrivate,
            )
            try {
                view.loadDataWithBaseURL(url, html, "text/html", "UTF-8", url)
            } catch (_: Exception) {
                view.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
            }
        } catch (e: Exception) {
            android.util.Log.e("SystemWebViewClient", "Failed to show judol blocked page", e)
        }
    }

    private companion object {
        const val JUDOL_ALLOW_DURATION_MS = 30L * 24 * 60 * 60 * 1000
    }
}

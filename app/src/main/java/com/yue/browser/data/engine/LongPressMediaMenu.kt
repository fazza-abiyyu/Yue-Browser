package com.yue.browser.data.engine

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.yue.browser.R
import com.yue.browser.data.repository.DownloadRepositoryImpl

/**
 * Brave-style long-press menu for images and links inside the WebView.
 *
 * Detected natively via [WebView.getHitTestResult]. `<video>` elements are
 * deliberately NOT handled here: holding on a video belongs to the
 * hold-to-speedup gesture ([WebViewScripts.mediaSessionScript]), and two
 * independent hold detectors on the same touch would fight over the gesture
 * (menu opening mid-hold, speedup stuck, player controls unresponsive).
 *
 * Other content returns false → WebView's built-in text selection untouched.
 */
object LongPressMediaMenu {

    // Last raw touch point per WebView — used to anchor the popup menu.
    // SystemWebViewRenderer owns the WebView's OnTouchListener, so it calls
    // [onTouch] to feed coordinates here (our own listener gets overwritten).
    private val lastTouch = java.util.WeakHashMap<WebView, IntArray>()

    // Only one media menu per tab at a time: a leftover popup anchored
    // mid-gesture makes the next tap look like it did nothing.
    private val openMenus = java.util.WeakHashMap<WebView, PopupWindow>()

    fun onTouch(view: View, event: MotionEvent) {
        val webView = view as? WebView ?: return
        if (event.actionMasked == MotionEvent.ACTION_DOWN ||
            event.actionMasked == MotionEvent.ACTION_MOVE
        ) {
            lastTouch[webView] = intArrayOf(event.rawX.toInt(), event.rawY.toInt())
        }
    }

    fun install(webView: WebView, session: SystemWebViewSession) {
        webView.setOnTouchListener { v, event ->
            onTouch(v, event)
            false
        }

        webView.setOnLongClickListener {
            val hit = webView.hitTestResult ?: return@setOnLongClickListener false
            val url = hit.extra?.takeIf { it.startsWith("http") } ?: return@setOnLongClickListener false
            when (hit.type) {
                WebView.HitTestResult.IMAGE_TYPE,
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    val p = lastTouch[webView] ?: centerOf(webView)
                    showMenu(webView, session, url, "image", p[0], p[1])
                    true
                }
                WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                    val p = lastTouch[webView] ?: centerOf(webView)
                    showMenu(webView, session, url, "link", p[0], p[1])
                    true
                }
                else -> false // video, text selection & other content — let WebView handle
            }
        }
    }

    private fun centerOf(webView: WebView): IntArray {
        val loc = IntArray(2)
        webView.getLocationOnScreen(loc)
        return intArrayOf(loc[0] + webView.width / 2, loc[1] + webView.height / 2)
    }

    private fun showMenu(
        webView: WebView,
        session: SystemWebViewSession,
        url: String,
        kind: String,
        rawX: Int,
        rawY: Int
    ) {
        val context = webView.context

        // Never stack popups: an old menu left open would swallow the next tap.
        openMenus.remove(webView)?.dismiss()

        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val night = (context.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val surface = if (night) 0xFF1A1A1C.toInt() else 0xFFFFFFFF.toInt()
        val textColor = if (night) 0xFFE3E3E3.toInt() else 0xFF191C1D.toInt()
        val strokeColor = if (night) 0xFF2C2C30.toInt() else 0xFFE6E7EA.toInt()
        val rippleColor = if (night) 0x33FFFFFF else 0x1F000000

        val radius = dp(16).toFloat()

        fun surfaceBackground() = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(surface)
            setStroke(dp(1), strokeColor)
        }

        val items = ArrayList<Pair<Int, String>>(4)
        items.add(1 to context.getString(R.string.lp_open_new_tab))
        items.add(2 to context.getString(R.string.lp_copy_link))
        items.add(4 to context.getString(R.string.lp_share))
        if (kind != "link") {
            items.add(3 to context.getString(R.string.lp_download))
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            background = surfaceBackground()
            clipToOutline = true
        }

        for ((itemId, label) in items) {
            val row = TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(textColor)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(20), dp(14), dp(20), dp(14))
                isClickable = true
                isFocusable = true
                background = RippleDrawable(
                    ColorStateList.valueOf(rippleColor), null, null
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener {
                    openMenus.remove(webView)?.dismiss()
                    when (itemId) {
                        1 -> session.newTabCallback?.invoke(url, session.isPrivate)
                        2 -> copyToClipboard(context, url)
                        3 -> downloadMedia(context, webView, url)
                        4 -> shareUrl(context, url)
                    }
                }
            }
            container.addView(row)
        }

        // Work out where the menu may be drawn. Insets and the root view give
        // us the window-space safe area; the raw touch point is in screen
        // space, so convert it by the window origin first.
        val root = webView.rootView
        val metrics = context.resources.displayMetrics
        val windowW = if (root.width > 0) root.width else metrics.widthPixels
        val windowH = if (root.height > 0) root.height else metrics.heightPixels

        val origin = IntArray(2)
        root.getLocationOnScreen(origin)

        val insets = ViewCompat.getRootWindowInsets(webView)
        val bars = insets?.getInsets(WindowInsetsCompat.Type.systemBars())
        val areaLeft = bars?.left ?: 0
        val areaTop = bars?.top ?: 0
        val areaRight = windowW - (bars?.right ?: 0)
        val areaBottom = windowH - (bars?.bottom ?: 0)

        val margin = dp(8)
        val maxWidth = (areaRight - areaLeft) - margin * 2
        val width = minOf(dp(224), maxWidth).coerceAtLeast(dp(140))

        val widthSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(
            (areaBottom - areaTop).coerceAtLeast(dp(120)),
            View.MeasureSpec.AT_MOST
        )
        container.measure(widthSpec, heightSpec)
        val height = container.measuredHeight

        // Place the menu's top-left near the finger, flipping/clamping so it
        // never runs off the usable area.
        val touchX = rawX - origin[0]
        val touchY = rawY - origin[1]

        var x = touchX + dp(4)
        var y = touchY + dp(4)
        if (x + width > areaRight - margin) x = touchX - width - dp(4)
        if (x < areaLeft + margin) x = areaLeft + margin
        if (y + height > areaBottom - margin) y = touchY - height - dp(4)
        if (y < areaTop + margin) y = areaTop + margin

        val popup = PopupWindow(container, width, height, true).apply {
            isOutsideTouchable = true
            isFocusable = true
            elevation = dp(8).toFloat()
            setBackgroundDrawable(surfaceBackground())
        }
        popup.setOnDismissListener {
            if (openMenus[webView] === popup) openMenus.remove(webView)
        }
        openMenus[webView] = popup
        try {
            popup.showAtLocation(webView, Gravity.TOP or Gravity.START, x, y)
        } catch (_: Exception) {
            if (openMenus[webView] === popup) openMenus.remove(webView)
        }
    }

    private fun shareUrl(context: Context, url: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
        }
        context.startActivity(Intent.createChooser(send, null))
    }

    private fun copyToClipboard(context: Context, url: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("url", url))
        Toast.makeText(context, R.string.lp_link_copied, Toast.LENGTH_SHORT).show()
    }

    private fun downloadMedia(context: Context, webView: WebView, url: String) {
        try {
            val fileName = guessDownloadFileName(url)
            val cookies = try {
                android.webkit.CookieManager.getInstance().getCookie(url)
            } catch (_: Exception) { null }
            val webViewUA = try {
                webView.settings.userAgentString
            } catch (_: Exception) { null }
            DownloadRepositoryImpl.instance.let { repo ->
                repo.initialize(context)
                val defConnections = com.yue.browser.data.repository.SettingsRepositoryImpl.instance
                    .settingsFlow.value.defaultConnectionCount
                repo.startDownload(url, fileName, context, defConnections, cookies, webViewUA)
            }
            Toast.makeText(context, context.getString(R.string.download_started, fileName), Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(context, context.getString(R.string.download_failed_with_reason, e.message ?: ""), Toast.LENGTH_SHORT).show()
        }
    }

    private fun guessDownloadFileName(url: String): String {
        // 1) Best-effort from URL path/query using platform logic.
        val fromUrlUtil = try {
            android.webkit.URLUtil.guessFileName(url, null, null)
        } catch (_: Exception) {
            null
        }

        val candidate = fromUrlUtil
            ?.takeIf { it.isNotBlank() && it != "downloadfile.bin" && it != "download.bin" }
            ?: url.substringAfterLast('/').substringBefore('?').substringBefore('#').ifBlank { "download" }

        // 2) If it already has a plausible extension, keep it.
        val ext = candidate.substringAfterLast('.', "")
        val hasExt = candidate.contains('.') && ext.length in 2..5 && ext.all { it.isLetterOrDigit() }
        if (hasExt) return candidate

        // 3) Try common query params used by image CDNs (e.g. Twitter: ?format=jpg&name=large)
        val queryExt = try {
            val uri = android.net.Uri.parse(url)
            listOf("format", "fm", "ext", "extension")
                .firstNotNullOfOrNull { key ->
                    uri.getQueryParameter(key)
                        ?.lowercase(java.util.Locale.US)
                        ?.trim()
                        ?.takeIf { v -> v.length in 2..5 && v.all { it.isLetterOrDigit() } }
                }
        } catch (_: Exception) {
            null
        }
        if (!queryExt.isNullOrEmpty()) {
            val base = candidate.ifBlank { "image" }.trimEnd('.')
            return "$base.$queryExt"
        }

        // 4) Try MimeTypeMap from URL (works when URL has a recognizable extension pattern)
        val mimeFromUrl = try {
            val extFromUrl = android.webkit.MimeTypeMap.getFileExtensionFromUrl(url)
            if (!extFromUrl.isNullOrBlank()) extFromUrl else null
        } catch (_: Exception) {
            null
        }
        if (!mimeFromUrl.isNullOrEmpty()) {
            val base = candidate.ifBlank { "download" }.trimEnd('.')
            return "$base.${mimeFromUrl.lowercase(java.util.Locale.US)}"
        }

        // 5) Fallback: return clean base name without fake extension.
        // DownloadRepositoryImpl will probe Content-Type/Content-Disposition and append extension.
        return candidate.ifBlank { "download" }.trimEnd('.')
    }
}

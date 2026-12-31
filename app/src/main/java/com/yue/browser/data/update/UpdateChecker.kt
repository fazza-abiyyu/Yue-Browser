package com.yue.browser.data.update

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

sealed class UpdateCheckResult {
    data class UpdateAvailable(val latestVersion: String) : UpdateCheckResult()
    data class UpToDate(val latestVersion: String) : UpdateCheckResult()
    data object Failed : UpdateCheckResult()
}

/**
 * Lightweight update check using GitHub's web redirect for the latest release
 * instead of the GitHub REST API. This avoids the unauthenticated API rate
 * limit (60 req/hour/IP) and is only called when the user taps "Check update".
 */
object UpdateChecker {
    private const val LATEST_RELEASE_URL =
        "https://github.com/fazza-abiyyu/Yue-Browser/releases/latest"
    private const val TAG_PATH = "/releases/tag/"
    private const val PREFS_NAME = "yue_update_prefs"
    private const val KEY_LAST_CHECK_AT = "last_check_at"
    private const val KEY_DISMISSED_VERSION = "dismissed_update_version"
    private const val KEY_AVAILABLE_VERSION = "available_update_version"
    private const val CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

    fun checkForUpdate(currentVersion: String): UpdateCheckResult {
        return try {
            val latestVersion = fetchLatestVersion() ?: return UpdateCheckResult.Failed
            if (isNewerVersion(latestVersion, currentVersion)) {
                UpdateCheckResult.UpdateAvailable(latestVersion)
            } else {
                UpdateCheckResult.UpToDate(latestVersion)
            }
        } catch (_: Exception) {
            UpdateCheckResult.Failed
        }
    }

    fun shouldAutoCheck(context: android.content.Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        val last = prefs.getLong(KEY_LAST_CHECK_AT, 0L)
        return System.currentTimeMillis() - last >= CHECK_INTERVAL_MS
    }

    fun getDismissedVersion(context: android.content.Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        return prefs.getString(KEY_DISMISSED_VERSION, "") ?: ""
    }

    fun dismissVersion(context: android.content.Context, version: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_DISMISSED_VERSION, version).apply()
    }

    fun markChecked(context: android.content.Context, availableVersion: String?) {
        val prefs = context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        prefs.edit()
            .putLong(KEY_LAST_CHECK_AT, System.currentTimeMillis())
            .putString(KEY_AVAILABLE_VERSION, availableVersion ?: "")
            .apply()
    }

    fun getCachedAvailableVersion(context: android.content.Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        return prefs.getString(KEY_AVAILABLE_VERSION, "") ?: ""
    }

    fun showUpdateNotification(context: android.content.Context, latestVersion: String, currentVersion: String) {
        try {
            val manager = context.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            val channelId = "yue_update"
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                val channel = android.app.NotificationChannel(
                    channelId,
                    "App updates",
                    android.app.NotificationManager.IMPORTANCE_LOW
                )
                manager.createNotificationChannel(channel)
            }

            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(LATEST_RELEASE_URL)).apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val pending = android.app.PendingIntent.getActivity(
                context,
                2001,
                intent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )

            val notification = androidx.core.app.NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Update available: v$latestVersion")
                .setContentText("Current version: v$currentVersion. Tap to open release page.")
                .setAutoCancel(true)
                .setContentIntent(pending)
                .setOnlyAlertOnce(true)
                .build()

            manager.notify(2001, notification)
        } catch (_: Exception) {
        }
    }

    private fun fetchLatestVersion(): String? {
        val connection = (URL(LATEST_RELEASE_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("User-Agent", "YueBrowser-UpdateCheck")
            setRequestProperty("Accept", "text/html")
        }
        return try {
            when (connection.responseCode) {
                in 300..399 -> parseTagVersion(connection.getHeaderField("Location"))
                200 -> parseTagVersion(connection.url.toString())
                else -> null
            }
        } finally {
            connection.disconnect()
        }
    }

    internal fun parseTagVersion(location: String?): String? {
        val raw = location
            ?.substringAfter(TAG_PATH, "")
            ?.substringBefore('?')
            ?.substringBefore('#')
            ?.trimEnd('/')
            ?.trim()
            .orEmpty()
        if (raw.isBlank()) return null
        val decoded = try {
            URLDecoder.decode(raw, "UTF-8")
        } catch (_: Exception) {
            raw
        }
        val version = decoded.removePrefix("v").removePrefix("V")
        return version.takeIf { it.matches(Regex("""\d+(?:\.\d+)*""")) }
    }

    internal fun isNewerVersion(latest: String, current: String): Boolean {
        val latestParts = versionParts(latest)
        val currentParts = versionParts(current)
        if (latestParts.isEmpty() || currentParts.isEmpty()) return false
        val size = maxOf(latestParts.size, currentParts.size)
        for (i in 0 until size) {
            val l = latestParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (l != c) return l > c
        }
        return false
    }

    private fun versionParts(version: String): List<Int> =
        version.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
            .split('.')
            .mapNotNull { it.toIntOrNull() }
}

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

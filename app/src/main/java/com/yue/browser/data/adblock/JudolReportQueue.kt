package com.yue.browser.data.adblock

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * A single user-confirmed judol report queued for upload to yue.v-va.cc.
 *
 * Payload is intentionally minimal: host + path only (no query string, no
 * page content, no cookies), signal codes, and client scores.
 */
data class JudolReport(
    val reportId: String,
    val host: String,
    val path: String,
    val signals: List<String>,
    val source: String = "CONTENT_SCAN",
    val judolScore: Int? = null,
    val editorialScore: Int? = null,
    val detectedAt: String? = null,
    val appVersion: String? = null,
    val ruleHash: String? = null,
)

/**
 * Persistent FIFO queue (JSON file in filesDir/adblock) drained by
 * FilterSyncEngine on its regular sync cycle. Entries are only removed
 * after the server acknowledges them (accepted or duplicate), so a failed
 * upload is retried on the next cycle. One pending report per host: a newer
 * report for the same host replaces the older queued one.
 */
class JudolReportQueue(context: Context) {
    private val file = File(File(context.applicationContext.filesDir, "adblock"), "judol-report-queue.json")

    @Synchronized
    fun enqueue(report: JudolReport) {
        val reports = loadLocked().toMutableList()
        reports.removeAll { it.host.equals(report.host, ignoreCase = true) }
        reports.add(report)
        while (reports.size > MAX_REPORTS) reports.removeAt(0)
        saveLocked(reports)
    }

    @Synchronized
    fun peekBatch(limit: Int = 20): List<JudolReport> = loadLocked().take(limit)

    @Synchronized
    fun removeIds(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val idSet = ids.toSet()
        saveLocked(loadLocked().filterNot { it.reportId in idSet })
    }

    @Synchronized
    fun removeByHost(host: String) {
        saveLocked(loadLocked().filterNot { it.host.equals(host, ignoreCase = true) })
    }

    @Synchronized
    fun clear() {
        saveLocked(emptyList())
    }

    private fun loadLocked(): List<JudolReport> {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                val signals = mutableListOf<String>()
                val sigArr = o.optJSONArray("signals") ?: JSONArray()
                for (j in 0 until sigArr.length()) signals.add(sigArr.optString(j))
                JudolReport(
                    reportId = o.optString("reportId"),
                    host = o.optString("host"),
                    path = o.optString("path", "/"),
                    signals = signals,
                    source = o.optString("source", "CONTENT_SCAN"),
                    judolScore = if (o.has("judolScore")) o.optInt("judolScore") else null,
                    editorialScore = if (o.has("editorialScore")) o.optInt("editorialScore") else null,
                    detectedAt = o.optString("detectedAt").ifBlank { null },
                    appVersion = o.optString("appVersion").ifBlank { null },
                    ruleHash = o.optString("ruleHash").ifBlank { null },
                )
            }.filter { it.reportId.isNotBlank() && it.host.isNotBlank() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveLocked(reports: List<JudolReport>) {
        try {
            file.parentFile?.mkdirs()
            val arr = JSONArray()
            for (r in reports) {
                val o = JSONObject()
                o.put("reportId", r.reportId)
                o.put("host", r.host)
                o.put("path", r.path)
                val sig = JSONArray()
                r.signals.forEach { sig.put(it) }
                o.put("signals", sig)
                o.put("source", r.source)
                r.judolScore?.let { o.put("judolScore", it) }
                r.editorialScore?.let { o.put("editorialScore", it) }
                r.detectedAt?.let { o.put("detectedAt", it) }
                r.appVersion?.let { o.put("appVersion", it) }
                r.ruleHash?.let { o.put("ruleHash", it) }
                arr.put(o)
            }
            val tmp = File(file.parentFile, "judol-report-queue.json.tmp")
            tmp.writeText(arr.toString())
            @Suppress("DEPRECATION")
            if (!tmp.renameTo(file)) {
                file.writeText(arr.toString())
                tmp.delete()
            }
        } catch (_: Exception) {
            // Queue persistence is best-effort; losing a report only means the
            // domain is not shared for verification. Blocking still worked.
        }
    }

    companion object {
        private const val MAX_REPORTS = 200

        fun newReport(
            host: String,
            path: String,
            signals: List<String>,
            judolScore: Int,
            editorialScore: Int,
            appVersion: String?,
        ): JudolReport = JudolReport(
            reportId = UUID.randomUUID().toString(),
            host = host,
            path = if (path.startsWith("/")) path else "/",
            signals = signals.distinct(),
            judolScore = judolScore.coerceIn(0, 100),
            editorialScore = editorialScore.coerceIn(0, 100),
            detectedAt = java.time.Instant.now().toString(),
            appVersion = appVersion,
        )
    }
}

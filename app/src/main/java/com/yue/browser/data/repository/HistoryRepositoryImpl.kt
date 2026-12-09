package com.yue.browser.data.repository

import com.yue.browser.domain.model.HistoryItem
import com.yue.browser.domain.repository.HistoryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class HistoryRepositoryImpl : HistoryRepository {
    companion object {
        val instance = HistoryRepositoryImpl()

        /** Batas jumlah entri riwayat yang disimpan (SharedPreferences, satu string JSON). */
        private const val MAX_ITEMS = 3000

        /**
         * Skema yang tidak pernah layak dicatat sebagai riwayat:
         * - `data:` / `about:`  → halaman error (loadData) atau blank, bukan situs asli
         * - `blob:` / `javascript:` / `chrome-error:` → sumber internal
         * - `yue://`            → halaman internal browser (new tab, dsb)
         */
        private val BLOCKED_SCHEMES = listOf("data:", "about:", "blob:", "javascript:", "chrome-error:", "yue://")

        /** URL yang boleh masuk riwayat / tampil di URL bar. */
        fun isRecordableUrl(url: String): Boolean {
            val trimmed = url.trim()
            if (trimmed.isBlank()) return false
            return BLOCKED_SCHEMES.none { trimmed.startsWith(it, ignoreCase = true) }
        }

        /**
         * Judul yang layak ditampilkan. WebView sering melaporkan judul terlalu awal
         * ("about:blank", URL mentah, atau skema data:) sebelum `<title>` benar-benar
         * tersedia — nilai seperti itu tidak boleh menimpa judul yang sudah benar.
         */
        fun isUsableTitle(title: String): Boolean {
            val trimmed = title.trim()
            if (trimmed.isBlank()) return false
            val lower = trimmed.lowercase()
            if (lower == "about:blank" || lower == "new tab") return false
            // Judul halaman error: template milik kita ("Yue Browser — No Internet")
            // dan halaman error bawaan WebView.
            if (lower.startsWith("yue browser")) return false
            if (lower == "webpage not available") return false
            return BLOCKED_SCHEMES.none { lower.startsWith(it) }
        }
    }

    private var sharedPreferences: android.content.SharedPreferences? = null
    private val _history = MutableStateFlow<List<HistoryItem>>(emptyList())
    override val historyFlow: StateFlow<List<HistoryItem>> = _history.asStateFlow()
    private val coroutineScope = CoroutineScope(Dispatchers.IO)

    fun initialize(context: android.content.Context) {
        if (sharedPreferences != null) return
        sharedPreferences = context.getSharedPreferences("yue_browser_history", android.content.Context.MODE_PRIVATE)
        loadHistory()
    }

    private fun loadHistory() {
        val prefs = sharedPreferences ?: return
        val json = prefs.getString("history_items", "[]") ?: "[]"
        try {
            val jsonArray = org.json.JSONArray(json)
            val list = mutableListOf<HistoryItem>()
            for (i in 0 until jsonArray.length()) {
                try {
                    val obj = jsonArray.getJSONObject(i)
                    val url = obj.optString("url", "")
                    // Bersihkan entri lama yang tersimpan dari data:/about: (dan skema lain
                    // yang tidak layak) supaya tidak muncul lagi di daftar riwayat.
                    if (isRecordableUrl(url)) {
                        val storedTitle = obj.optString("title", url)
                        list.add(
                            HistoryItem(
                                url = url,
                                title = if (isUsableTitle(storedTitle)) storedTitle else url,
                                timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                                visitCount = obj.optInt("visitCount", 1)
                            )
                        )
                    }
                } catch (e: Exception) {
                    android.util.Log.e("HistoryRepository", "Error parsing history item at index $i", e)
                }
            }
            _history.value = list.sortedByDescending { it.timestamp }.take(MAX_ITEMS)
        } catch (e: Exception) {
            _history.value = emptyList()
        }
    }

    private fun saveHistory() {
        val prefs = sharedPreferences ?: return
        try {
            val jsonArray = org.json.JSONArray()
            _history.value.forEach { item ->
                val obj = org.json.JSONObject()
                obj.put("url", item.url)
                obj.put("title", item.title)
                obj.put("timestamp", item.timestamp)
                obj.put("visitCount", item.visitCount)
                jsonArray.put(obj)
            }
            prefs.edit().putString("history_items", jsonArray.toString()).commit()
        } catch (e: Exception) {
            android.util.Log.e("HistoryRepository", "Error saving history", e)
        }
    }

    override fun addHistory(url: String, title: String) {
        val trimmedUrl = url.trim()
        if (!isRecordableUrl(trimmedUrl)) return

        val existingItem = _history.value.find { it.url == trimmedUrl }

        // Judul baru hanya dipakai kalau layak; kalau tidak, pertahankan judul lama
        // yang layak, terakhir kali fallback ke URL.
        val resolvedTitle = when {
            isUsableTitle(title) -> title.trim()
            existingItem != null && isUsableTitle(existingItem.title) -> existingItem.title
            else -> trimmedUrl
        }

        val newVisitCount = (existingItem?.visitCount ?: 0) + 1
        val currentList = _history.value.filter { it.url != trimmedUrl }.toMutableList()
        currentList.add(HistoryItem(trimmedUrl, resolvedTitle, System.currentTimeMillis(), newVisitCount))

        _history.value = currentList.sortedByDescending { it.timestamp }.take(MAX_ITEMS)
        coroutineScope.launch {
            saveHistory()
        }
    }

    override fun updateTitle(url: String, title: String) {
        val trimmedUrl = url.trim()
        if (!isRecordableUrl(trimmedUrl) || !isUsableTitle(title)) return
        val trimmedTitle = title.trim()

        val index = _history.value.indexOfFirst { it.url == trimmedUrl }
        if (index < 0) {
            // Belum pernah tercatat — rekam saja.
            addHistory(trimmedUrl, trimmedTitle)
            return
        }

        val existing = _history.value[index]
        if (existing.title == trimmedTitle) return

        // Perbarui judul saja: timestamp, urutan, dan visitCount tidak berubah,
        // supaya backfill judul (onReceivedTitle) tidak dihitung sebagai kunjungan baru.
        val updated = _history.value.toMutableList()
        updated[index] = existing.copy(title = trimmedTitle)
        _history.value = updated
        coroutineScope.launch {
            saveHistory()
        }
    }

    override fun removeHistory(url: String) {
        _history.value = _history.value.filter { it.url != url }
        coroutineScope.launch {
            saveHistory()
        }
    }

    override fun clearHistory() {
        _history.value = emptyList()
        coroutineScope.launch {
            saveHistory()
        }
    }
}

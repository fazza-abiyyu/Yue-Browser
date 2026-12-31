package com.yue.browser.data.repository

import com.yue.browser.data.notification.DownloadNotifier
import com.yue.browser.domain.model.ChunkStatus
import com.yue.browser.domain.model.DownloadChunk
import com.yue.browser.domain.model.DownloadItem
import com.yue.browser.domain.model.DownloadStatus
import com.yue.browser.domain.repository.DownloadRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class DownloadRepositoryImpl : DownloadRepository {
    companion object {
        val instance = DownloadRepositoryImpl()
        private const val CHUNK_SIZE = 1024 * 1024 * 2 // 2MB per chunk
        private const val SAVE_INTERVAL_MS = 2000L
        private const val PROGRESS_UPDATE_INTERVAL_MS = 300L
        private const val NOTIFICATION_UPDATE_INTERVAL_MS = 1500L

        // Fallback User-Agent seperti Chrome desktop (jika WebView UA tidak tersedia)
        private const val FALLBACK_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"
    }

    // In-memory storage: cookies + userAgent per downloadId (tidak disimpan ke disk)
    private val cookiesByDownload = ConcurrentHashMap<String, String>()
    private val userAgentByDownload = ConcurrentHashMap<String, String>()
    // Global user agent dari WebView (digunakan jika tidak ada per-download)
    @Volatile private var globalWebViewUserAgent: String? = null

    private var appContext: android.content.Context? = null
    private var sharedPreferences: android.content.SharedPreferences? = null
    private val _downloads = MutableStateFlow<List<DownloadItem>>(emptyList())
    override val downloadsFlow: StateFlow<List<DownloadItem>> = _downloads.asStateFlow()

    private val downloadJobs = ConcurrentHashMap<String, MutableList<Job>>()
    private val coroutineScope = CoroutineScope(Dispatchers.IO)
    private val stateMutex = Mutex()

    private val lastSaveTime = AtomicLong(0)
    private val lastNotificationTime = ConcurrentHashMap<String, Long>()
    private var saveJob: Job? = null

    // Menerapkan headers yang membuat request terlihat berasal dari browser sungguhan.
    // Sekarang JUGA mengirim cookies dari sesi WebView (penyebab utama 403).
    private fun applyBrowserLikeHeaders(conn: HttpURLConnection, url: String, withRange: Boolean, downloadId: String? = null) {
        // 1. User-Agent: prioritaskan UA per-download, lalu global WebView UA, lalu fallback
        val ua = downloadId?.let { userAgentByDownload[it] } ?: globalWebViewUserAgent ?: FALLBACK_USER_AGENT
        conn.setRequestProperty("User-Agent", ua)

        // 2. Headers standar browser
        conn.setRequestProperty("Accept", "*/*")
        conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9,id;q=0.8")
        conn.setRequestProperty("Accept-Encoding", "identity")
        conn.setRequestProperty("Connection", "keep-alive")
        try {
            val urlObj = URL(url)
            val referer = "${urlObj.protocol}://${urlObj.host}/"
            conn.setRequestProperty("Referer", referer)
            conn.setRequestProperty("Origin", referer.removeSuffix("/"))
        } catch (_: Exception) { }
        conn.setRequestProperty("Cache-Control", "no-cache")
        conn.setRequestProperty("Pragma", "no-cache")
        conn.setRequestProperty("Sec-Fetch-Site", "same-site")
        conn.setRequestProperty("Sec-Fetch-Mode", "navigate")
        conn.setRequestProperty("Sec-Fetch-User", "?1")
        conn.setRequestProperty("Sec-Fetch-Dest", "document")
        conn.setRequestProperty("Upgrade-Insecure-Requests", "1")
        conn.setRequestProperty("DNT", "1")

        // 3. Cookies: ambil dari in-memory map, atau dari CookieManager WebView
        val cookieHeader = downloadId?.let { cookiesByDownload[it] } ?: run {
            // Fallback: ambil cookies langsung dari CookieManager WebView untuk URL ini
            try {
                val cookieManager = android.webkit.CookieManager.getInstance()
                cookieManager.getCookie(url)
            } catch (_: Exception) { null }
        }
        if (!cookieHeader.isNullOrEmpty()) {
            conn.setRequestProperty("Cookie", cookieHeader)
        }

        conn.instanceFollowRedirects = true
        conn.useCaches = false

        if (!withRange) {
            conn.setRequestProperty("Range", null as String?)
        }
    }

    // Set global WebView user agent (dipanggil dari SystemWebViewSession)
    fun setGlobalWebViewUserAgent(ua: String) {
        globalWebViewUserAgent = ua
    }

    private fun showToast(text: String, duration: Int = android.widget.Toast.LENGTH_SHORT) {
        appContext?.let { ctx ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try {
                    android.widget.Toast.makeText(ctx, text, duration).show()
                } catch (_: Exception) {}
            }
        }
    }

    private fun showToast(resId: Int, vararg formatArgs: Any, duration: Int = android.widget.Toast.LENGTH_SHORT) {
        appContext?.let { ctx ->
            val text = try {
                ctx.getString(resId, *formatArgs)
            } catch (e: Exception) {
                ""
            }
            if (text.isNotEmpty()) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    try {
                        android.widget.Toast.makeText(ctx, text, duration).show()
                    } catch (_: Exception) {}
                }
            }
        }
    }

    fun initialize(context: android.content.Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (sharedPreferences != null) return
        sharedPreferences = appCtx.getSharedPreferences("yue_browser_downloads", android.content.Context.MODE_PRIVATE)
        DownloadNotifier.initialize(appCtx)
        loadDownloads()
    }

    private fun loadDownloads() {
        val prefs = sharedPreferences ?: return
        val json = prefs.getString("download_items", "[]") ?: "[]"
        try {
            val jsonArray = org.json.JSONArray(json)
            val list = mutableListOf<DownloadItem>()
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val chunksJson = obj.optJSONArray("chunks") ?: org.json.JSONArray()
                val chunks = mutableListOf<DownloadChunk>()
                for (j in 0 until chunksJson.length()) {
                    val chunkObj = chunksJson.getJSONObject(j)
                    chunks.add(
                        DownloadChunk(
                            id = chunkObj.getInt("id"),
                            startByte = chunkObj.getLong("startByte"),
                            endByte = chunkObj.getLong("endByte"),
                            downloadedByte = chunkObj.getLong("downloadedByte"),
                            status = ChunkStatus.valueOf(chunkObj.getString("status"))
                        )
                    )
                }
                list.add(
                    DownloadItem(
                        id = obj.getString("id"),
                        url = obj.getString("url"),
                        fileName = obj.getString("fileName"),
                        filePath = obj.getString("filePath"),
                        totalSize = obj.getLong("totalSize"),
                        downloadedSize = obj.getLong("downloadedSize"),
                        status = DownloadStatus.valueOf(obj.getString("status")),
                        progress = obj.getInt("progress"),
                        lastModified = obj.getLong("lastModified"),
                        chunks = chunks,
                        connectionCount = obj.optInt("connectionCount", 4)
                    )
                )
            }
            // Status DOWNLOADING/PENDING dari sesi sebelumnya sudah basi: aplikasi
            // pernah mati, tidak ada coroutine yang masih jalan. Kalau dibiarkan,
            // dedup di startDownload menganggap masih berjalan dan klik unduh
            // berikutnya diabaikan selamanya. Tandai PAUSED agar bisa dilanjutkan.
            val recovered = list.map { item ->
                val jobActive = downloadJobs[item.id]?.any { it.isActive } == true
                if (!jobActive && (item.status == DownloadStatus.DOWNLOADING || item.status == DownloadStatus.PENDING)) {
                    item.copy(status = DownloadStatus.PAUSED)
                } else {
                    item
                }
            }
            _downloads.value = recovered
        } catch (e: Exception) {
            _downloads.value = emptyList()
        }
    }

    private suspend fun saveDownloads(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSaveTime.get() < SAVE_INTERVAL_MS) {
            if (saveJob == null || saveJob?.isActive == false) {
                saveJob = coroutineScope.launch {
                    delay(SAVE_INTERVAL_MS)
                    saveDownloadsInternal()
                }
            }
            return
        }
        saveDownloadsInternal()
    }

    private suspend fun saveDownloadsInternal() {
        val prefs = sharedPreferences ?: return
        lastSaveTime.set(System.currentTimeMillis())
        val jsonArray = org.json.JSONArray()
        stateMutex.withLock {
            _downloads.value.forEach { item ->
                val obj = org.json.JSONObject()
                obj.put("id", item.id)
                obj.put("url", item.url)
                obj.put("fileName", item.fileName)
                obj.put("filePath", item.filePath)
                obj.put("totalSize", item.totalSize)
                obj.put("downloadedSize", item.downloadedSize)
                obj.put("status", item.status.name)
                obj.put("progress", item.progress)
                obj.put("lastModified", item.lastModified)
                obj.put("connectionCount", item.connectionCount)

                val chunksArray = org.json.JSONArray()
                item.chunks.forEach { chunk ->
                    val chunkObj = org.json.JSONObject()
                    chunkObj.put("id", chunk.id)
                    chunkObj.put("startByte", chunk.startByte)
                    chunkObj.put("endByte", chunk.endByte)
                    chunkObj.put("downloadedByte", chunk.downloadedByte)
                    chunkObj.put("status", chunk.status.name)
                    chunksArray.put(chunkObj)
                }
                obj.put("chunks", chunksArray)
                jsonArray.put(obj)
            }
        }
        prefs.edit().putString("download_items", jsonArray.toString()).apply()
    }

    private data class ProbeInfo(
        val finalUrl: String,
        val contentLength: Long,
        val supportsRange: Boolean,
        val contentDisposition: String?,
        val contentType: String?,
        val responseCode: Int
    )

    private fun resolveRedirectUrl(baseUrl: String, redirectUrl: String): String {
        return try {
            URL(URL(baseUrl), redirectUrl).toString()
        } catch (e: Exception) {
            redirectUrl
        }
    }

    private fun probeDownloadUrl(url: String, downloadId: String? = null): ProbeInfo {
        var currentUrl = url
        var redirectCount = 0
        val maxRedirects = 5
        var connection: HttpURLConnection? = null

        while (redirectCount < maxRedirects) {
            try {
                val urlObj = URL(currentUrl)
                connection = urlObj.openConnection() as HttpURLConnection
                connection.requestMethod = "HEAD"
                applyBrowserLikeHeaders(connection, currentUrl, withRange = false, downloadId = downloadId)
                connection.connectTimeout = 10000
                connection.readTimeout = 10000
                connection.instanceFollowRedirects = false
                connection.connect()

                val responseCode = connection.responseCode
                if (responseCode == HttpURLConnection.HTTP_MOVED_PERM ||
                    responseCode == HttpURLConnection.HTTP_MOVED_TEMP ||
                    responseCode == HttpURLConnection.HTTP_SEE_OTHER ||
                    responseCode == 307 || responseCode == 308
                ) {
                    val newUrl = connection.getHeaderField("Location")
                    if (!newUrl.isNullOrEmpty()) {
                        currentUrl = resolveRedirectUrl(currentUrl, newUrl)
                        redirectCount++
                        connection.disconnect()
                        continue
                    }
                }

                var finalResponseCode = responseCode
                var contentLength = connection.contentLengthLong
                var contentType = connection.contentType
                var contentDisposition = connection.getHeaderField("Content-Disposition")

                if (responseCode == HttpURLConnection.HTTP_FORBIDDEN || responseCode == 405 || responseCode >= 400) {
                    connection.disconnect()
                    
                    var getUrl = currentUrl
                    var getRedirectCount = 0
                    var getConn: HttpURLConnection? = null
                    
                    while (getRedirectCount < maxRedirects) {
                        getConn = URL(getUrl).openConnection() as HttpURLConnection
                        getConn.requestMethod = "GET"
                        applyBrowserLikeHeaders(getConn, getUrl, withRange = false, downloadId = downloadId)
                        getConn.connectTimeout = 10000
                        getConn.readTimeout = 10000
                        getConn.instanceFollowRedirects = false
                        getConn.connect()

                        val getCode = getConn.responseCode
                        if (getCode == HttpURLConnection.HTTP_MOVED_PERM ||
                            getCode == HttpURLConnection.HTTP_MOVED_TEMP ||
                            getCode == HttpURLConnection.HTTP_SEE_OTHER ||
                            getCode == 307 || getCode == 308
                        ) {
                            val newUrl = getConn.getHeaderField("Location")
                            if (!newUrl.isNullOrEmpty()) {
                                getUrl = resolveRedirectUrl(getUrl, newUrl)
                                getRedirectCount++
                                getConn.disconnect()
                                continue
                            }
                        }

                        finalResponseCode = getCode
                        contentLength = getConn.contentLengthLong
                        contentType = getConn.contentType
                        contentDisposition = getConn.getHeaderField("Content-Disposition")
                        connection = getConn
                        break
                    }
                }

                val acceptRanges = connection?.getHeaderField("Accept-Ranges")
                var supportsRange = acceptRanges != null && acceptRanges.contains("bytes", ignoreCase = true)

                if (!supportsRange && contentLength > 0) {
                    connection?.disconnect()
                    try {
                        val testConnection = URL(currentUrl).openConnection() as HttpURLConnection
                        testConnection.requestMethod = "GET"
                        applyBrowserLikeHeaders(testConnection, currentUrl, withRange = true, downloadId = downloadId)
                        testConnection.setRequestProperty("Range", "bytes=0-0")
                        testConnection.connectTimeout = 5000
                        testConnection.readTimeout = 5000
                        testConnection.connect()

                        val testCode = testConnection.responseCode
                        val contentRange = testConnection.getHeaderField("Content-Range")
                        supportsRange = (testCode == HttpURLConnection.HTTP_PARTIAL) || (contentRange != null && contentRange.contains("bytes", ignoreCase = true))
                        testConnection.disconnect()
                    } catch (_: Exception) {
                        supportsRange = false
                    }
                }

                return ProbeInfo(
                    finalUrl = currentUrl,
                    contentLength = contentLength,
                    supportsRange = supportsRange,
                    contentDisposition = contentDisposition,
                    contentType = contentType,
                    responseCode = finalResponseCode
                )

            } catch (e: Exception) {
                // HEAD gagal (banyak server menolak/menutup koneksi untuk HEAD).
                // Coba ambil header lewat GET Range: 0-0 supaya nama file dan tipe
                // konten tetap diketahui — tanpa ini tebakan nama jadi "….bin".
                val fallback = probeHeadersWithGet(currentUrl, downloadId)
                if (fallback != null) return fallback
                return ProbeInfo(
                    finalUrl = currentUrl,
                    contentLength = -1L,
                    supportsRange = false,
                    contentDisposition = null,
                    contentType = null,
                    responseCode = -1
                )
            } finally {
                connection?.disconnect()
            }
        }
        
        return ProbeInfo(
            finalUrl = currentUrl,
            contentLength = -1L,
            supportsRange = false,
            contentDisposition = null,
            contentType = null,
            responseCode = -1
        )
    }

    /**
     * Ambil header unduhan lewat GET dengan Range: bytes=0-0 — dipakai saat HEAD
     * ditolak/digagalkan server. Body tidak dibaca (langsung disconnect), hanya
     * header-nya: Content-Disposition, Content-Type, Content-Range.
     */
    private fun probeHeadersWithGet(url: String, downloadId: String?): ProbeInfo? {
        var currentUrl = url
        var redirectCount = 0
        val maxRedirects = 5
        while (redirectCount < maxRedirects) {
            var conn: HttpURLConnection? = null
            try {
                conn = URL(currentUrl).openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                applyBrowserLikeHeaders(conn, currentUrl, withRange = true, downloadId = downloadId)
                conn.setRequestProperty("Range", "bytes=0-0")
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.instanceFollowRedirects = false
                conn.connect()

                val code = conn.responseCode
                if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                    code == HttpURLConnection.HTTP_MOVED_TEMP ||
                    code == HttpURLConnection.HTTP_SEE_OTHER ||
                    code == 307 || code == 308
                ) {
                    val newUrl = conn.getHeaderField("Location")
                    if (!newUrl.isNullOrEmpty()) {
                        currentUrl = resolveRedirectUrl(currentUrl, newUrl)
                        redirectCount++
                        conn.disconnect()
                        continue
                    }
                }
                if (code < 200 || code >= 300) {
                    conn.disconnect()
                    return null
                }

                val acceptRanges = conn.getHeaderField("Accept-Ranges")
                val contentRange = conn.getHeaderField("Content-Range")
                val supportsRange = code == HttpURLConnection.HTTP_PARTIAL ||
                    (acceptRanges?.contains("bytes", ignoreCase = true) == true) ||
                    (contentRange?.contains("bytes", ignoreCase = true) == true)
                val totalFromRange = contentRange
                    ?.substringAfterLast('/', "")
                    ?.trim()
                    ?.toLongOrNull()
                val contentLength = when {
                    totalFromRange != null && totalFromRange > 0 -> totalFromRange
                    code == HttpURLConnection.HTTP_PARTIAL -> conn.contentLengthLong
                    else -> conn.contentLengthLong
                }

                return ProbeInfo(
                    finalUrl = currentUrl,
                    contentLength = contentLength,
                    supportsRange = supportsRange,
                    contentDisposition = conn.getHeaderField("Content-Disposition"),
                    contentType = conn.contentType,
                    responseCode = code
                )
            } catch (_: Exception) {
                return null
            } finally {
                conn?.disconnect()
            }
        }
        return null
    }

    private fun normalizeMimeType(mimeType: String?): String? {
        if (mimeType.isNullOrBlank()) return null
        // Strip parameters like "; charset=utf-8" and normalize case.
        val clean = mimeType.substringBefore(';').trim().lowercase(java.util.Locale.US)
        return clean.ifBlank { null }
    }

    private fun extensionFromMimeType(mimeType: String?): String? {
        val clean = normalizeMimeType(mimeType) ?: return null
        if (clean == "application/octet-stream" || clean == "binary/octet-stream") return null

        // Manual map for common types where MimeTypeMap is incomplete or inconsistent.
        val manual = when (clean) {
            "image/jpeg", "image/jpg", "image/pjpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/avif" -> "avif"
            "image/heic" -> "heic"
            "image/heif" -> "heif"
            "image/svg+xml" -> "svg"
            "image/bmp", "image/x-ms-bmp" -> "bmp"
            "image/x-icon", "image/vnd.microsoft.icon" -> "ico"
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/mp4", "audio/m4a" -> "m4a"
            "audio/ogg" -> "ogg"
            "audio/wav", "audio/x-wav" -> "wav"
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            "video/quicktime" -> "mov"
            "video/x-matroska" -> "mkv"
            "application/pdf" -> "pdf"
            "application/zip", "application/x-zip-compressed" -> "zip"
            "text/plain" -> "txt"
            "text/html" -> "html"
            "application/json" -> "json"
            else -> null
        }
        if (manual != null) return ".$manual"

        val mimeExt = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(clean)
        if (!mimeExt.isNullOrEmpty() && mimeExt != "bin") {
            return "." + mimeExt.lowercase(java.util.Locale.US)
        }
        return null
    }

    private fun extractExtension(contentDisposition: String?, url: String, mimeType: String?): String? {
        // Prioritas: nama file di Content-Disposition (paling akurat) → MIME → URL.
        // Urutan lama (MIME duluan) bikin file .apk jadi .zip karena server sering
        // kirim Content-Type generik, dan ekstensi tebakan URL kalah dari MIME.
        if (!contentDisposition.isNullOrBlank()) {
            val cdLower = contentDisposition.toLowerCase(java.util.Locale.US)
            val index = cdLower.indexOf("filename=")
            if (index != -1) {
                var filenamePart = contentDisposition.substring(index + 9).trim()
                if (filenamePart.startsWith("\"")) {
                    filenamePart = filenamePart.substring(1)
                    val endQuote = filenamePart.indexOf("\"")
                    if (endQuote != -1) {
                        filenamePart = filenamePart.substring(0, endQuote)
                    }
                } else {
                    val space = filenamePart.indexOf(" ")
                    if (space != -1) {
                        filenamePart = filenamePart.substring(0, space)
                    }
                    val semicolon = filenamePart.indexOf(";")
                    if (semicolon != -1) {
                        filenamePart = filenamePart.substring(0, semicolon)
                    }
                }
                val ext = filenamePart.substringAfterLast('.', "")
                if (ext.isNotEmpty() && ext.length in 2..5 && ext.all { it.isLetterOrDigit() }) {
                    return "." + ext.toLowerCase(java.util.Locale.US)
                }
            }
            
            val indexUtf8 = cdLower.indexOf("filename*=")
            if (indexUtf8 != -1) {
                val filenamePart = contentDisposition.substring(indexUtf8 + 10).trim()
                val lastDot = filenamePart.lastIndexOf('.')
                if (lastDot != -1) {
                    val ext = filenamePart.substring(lastDot + 1).take(5).filter { it.isLetterOrDigit() }
                    if (ext.length in 2..5) {
                        return "." + ext.toLowerCase(java.util.Locale.US)
                    }
                }
            }
        }

        val mimeExt = extensionFromMimeType(mimeType)
        if (mimeExt != null) return mimeExt

        try {
            val uri = android.net.Uri.parse(url)
            val path = uri.path
            if (!path.isNullOrBlank()) {
                val lastSegment = path.substringAfterLast('/')
                val ext = lastSegment.substringAfterLast('.', "")
                if (ext.isNotEmpty() && ext.length in 2..5 && ext.all { it.isLetterOrDigit() }) {
                    return "." + ext.toLowerCase(java.util.Locale.US)
                }
            }
        } catch (_: Exception) {}

        // Some image URLs carry format in query params (e.g. ?format=jpg&name=large, ?fm=webp)
        try {
            val uri = android.net.Uri.parse(url)
            val keys = listOf("format", "fm", "ext", "extension")
            for (key in keys) {
                val v = uri.getQueryParameter(key)?.lowercase(java.util.Locale.US)?.trim()
                if (!v.isNullOrEmpty() && v.length in 2..5 && v.all { it.isLetterOrDigit() }) {
                    return ".$v"
                }
            }
        } catch (_: Exception) {}

        return null
    }

    private fun guessFileNameFromProbe(url: String, contentDisposition: String?, mimeType: String?, defaultName: String): String {
        val cleanMime = normalizeMimeType(mimeType)
        var fileName = android.webkit.URLUtil.guessFileName(url, contentDisposition, cleanMime ?: mimeType)
        if (fileName.isNullOrBlank() || fileName == "downloadfile.bin" || fileName == "download.bin") {
            fileName = defaultName
        }

        val ext = fileName.substringAfterLast('.', "").lowercase(java.util.Locale.US)
        val hasDot = fileName.contains('.')
        val needCorrection = ext == "bin" || !hasDot || ext.isEmpty()

        if (needCorrection) {
            val detectedExt = extractExtension(contentDisposition, url, cleanMime ?: mimeType)
            if (detectedExt != null) {
                fileName = if (ext == "bin" && hasDot) {
                    fileName.substring(0, fileName.length - 4) + detectedExt
                } else {
                    // Avoid double-dot when name ends with '.'
                    fileName.trimEnd('.') + detectedExt
                }
            }
        }

        val isApk = cleanMime == "application/vnd.android.package-archive" || url.lowercase(java.util.Locale.US).contains(".apk")
        if (isApk && !fileName.endsWith(".apk", ignoreCase = true)) {
            val lastDot = fileName.lastIndexOf('.')
            fileName = if (lastDot != -1) {
                fileName.substring(0, lastDot) + ".apk"
            } else {
                "$fileName.apk"
            }
        }

        return fileName
    }

    private fun determineFilePath(
        context: android.content.Context,
        fileName: String,
        subDir: String,
        isSaf: Boolean,
        mimeType: String?
    ): String {
        val cleanMime = normalizeMimeType(mimeType)
        return if (isSaf) {
            val treeUri = android.net.Uri.parse(subDir)
            val documentTree = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, treeUri)
            val finalMime = cleanMime ?: run {
                val ext = fileName.substringAfterLast('.', "").lowercase()
                android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            }
            val newFile = documentTree?.createFile(finalMime, fileName)
            newFile?.uri?.toString() ?: run {
                val downloadDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                "${downloadDir.absolutePath}/$fileName"
            }
        } else {
            val downloadDir = if (subDir.isNotEmpty()) {
                val parent = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                File(parent, subDir).apply {
                    if (!exists()) {
                        mkdirs()
                    }
                }
            } else {
                android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
            }
            "${downloadDir.absolutePath}/$fileName"
        }
    }

    override fun startDownload(url: String, fileName: String, context: android.content.Context, connectionCount: Int, cookies: String?, webViewUserAgent: String?) {
        val tempId = java.util.UUID.randomUUID().toString()

        if (!cookies.isNullOrEmpty()) {
            cookiesByDownload[tempId] = cookies
        }
        if (!webViewUserAgent.isNullOrEmpty()) {
            userAgentByDownload[tempId] = webViewUserAgent
            if (globalWebViewUserAgent == null) {
                globalWebViewUserAgent = webViewUserAgent
            }
        }

        val existingDownload = _downloads.value.find { it.url == url }
        if (existingDownload != null) {
            val jobActive = downloadJobs[existingDownload.id]?.any { it.isActive } == true
            val inProgress = existingDownload.status == DownloadStatus.DOWNLOADING ||
                existingDownload.status == DownloadStatus.PENDING
            when {
                // Benar-benar sedang berjalan — jangan duplikasi
                inProgress && jobActive -> return
                // Status jalan tapi tidak ada coroutine-nya (aplikasi sempat mati /
                // job bocor) — lanjutkan dari partway yang ada, jangan diabaikan
                inProgress -> {
                    resumeDownload(existingDownload.id, context)
                    return
                }
                existingDownload.status == DownloadStatus.PAUSED -> {
                    resumeDownload(existingDownload.id, context)
                    return
                }
            }
        }

        coroutineScope.launch {
            val probe = probeDownloadUrl(url, tempId)

            if (probe.responseCode == 403 || probe.responseCode == 401) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    startAndroidDownloadManager(url, fileName, context, cookies, webViewUserAgent)
                }
                return@launch
            }

            val finalFileName = guessFileNameFromProbe(probe.finalUrl, probe.contentDisposition, probe.contentType, fileName)
            val settings = SettingsRepositoryImpl.instance.settingsFlow.value
            val subDir = settings.downloadDirectory.trim()
            val isSaf = subDir.startsWith("content://")
            val filePath = determineFilePath(context, finalFileName, subDir, isSaf, probe.contentType)

            val isMultiThread = settings.isDownloadMultiThread
            if (probe.contentLength <= 0 || !probe.supportsRange || !isMultiThread) {
                startSingleConnectionDownload(probe.finalUrl, finalFileName, filePath, context, tempId)
                return@launch
            }

            val chunks = createChunks(probe.contentLength, connectionCount)

            val downloadItem = DownloadItem(
                id = tempId,
                url = probe.finalUrl,
                fileName = finalFileName,
                filePath = filePath,
                totalSize = probe.contentLength,
                status = DownloadStatus.PENDING,
                chunks = chunks,
                connectionCount = connectionCount
            )

            stateMutex.withLock {
                _downloads.value = _downloads.value + downloadItem
            }
            saveDownloads(force = true)
            performMultiPartDownload(downloadItem.id, probe.finalUrl, filePath, context)
        }
    }

    /**
     * Download yang isinya dibaca dari halaman (blob:/data: URL) — URL-nya
     * bukan jaringan, jadi tidak bisa lewat HttpURLConnection. File ditulis
     * per potongan hasil pembacaan JS di halaman (lihat BlobDownloadHelper).
     *
     * @param readNextChunk mengembalikan potongan berikutnya; null = selesai.
     *   Dipanggil dengan callback onTotalSize(baru) begitu ukuran diketahui.
     *   Melempar exception → status FAILED.
     */
    fun startBlobDownload(
        url: String,
        fileName: String,
        mimeType: String?,
        context: android.content.Context,
        readNextChunk: suspend (onTotalSize: (Long) -> Unit) -> ByteArray?,
    ) {
        initialize(context)
        val downloadId = java.util.UUID.randomUUID().toString()
        coroutineScope.launch {
            val settings = SettingsRepositoryImpl.instance.settingsFlow.value
            val subDir = settings.downloadDirectory.trim()
            val isSaf = subDir.startsWith("content://")
            val filePath = determineFilePath(context, fileName, subDir, isSaf, mimeType)
            val downloadItem = DownloadItem(
                id = downloadId,
                url = url,
                fileName = fileName,
                filePath = filePath,
                status = DownloadStatus.PENDING,
                connectionCount = 1
            )
            stateMutex.withLock { _downloads.value = _downloads.value + downloadItem }
            saveDownloads(force = true)

            val finalPath = ensureFileExistsAndGetUri(downloadId, context)
            if (finalPath.isEmpty()) {
                updateDownloadStatus(downloadId, DownloadStatus.FAILED)
                return@launch
            }

            var writer: FileWriterWrapper? = null
            try {
                updateDownloadStatus(downloadId, DownloadStatus.DOWNLOADING)
                writer = createFileWriter(finalPath, context)
                // Tulis dari posisi 0 DAN potong sisa file lama (kalau nama file
                // pernah dipakai percobaan sebelumnya) — kalau tidak, file jadi
                // sampah menumpuk di belakang konten baru.
                writer.seek(0)
                writer.setLength(0)

                var written = 0L
                var totalKnown = 0L
                var lastProgress = 0L
                while (true) {
                    val chunk = readNextChunk { size ->
                        if (size > 0 && totalKnown != size) {
                            totalKnown = size
                            coroutineScope.launch { updateDownloadTotalSize(downloadId, size) }
                        }
                    } ?: break
                    writer.write(chunk, 0, chunk.size)
                    written += chunk.size
                    val now = System.currentTimeMillis()
                    if (now - lastProgress > PROGRESS_UPDATE_INTERVAL_MS) {
                        updateDownloadProgress(downloadId, written, totalKnown)
                        lastProgress = now
                    }
                }
                writer.close()
                writer = null

                updateDownloadTotalSize(downloadId, written)
                updateDownloadProgress(downloadId, written, written)
                updateDownloadStatus(downloadId, DownloadStatus.COMPLETED)
                saveDownloads(force = true)
                val done = stateMutex.withLock { _downloads.value.find { it.id == downloadId } }
                val ctx = appContext
                if (done != null && ctx != null) {
                    DownloadNotifier.showCompleted(ctx, done)
                }
                android.util.Log.d("DownloadRepository", "Blob download completed: $fileName ($written bytes)")
            } catch (e: Exception) {
                android.util.Log.e("DownloadRepository", "Blob download failed: $fileName", e)
                try { writer?.close() } catch (_: Exception) {}
                updateDownloadStatus(downloadId, DownloadStatus.FAILED)
                val failed = stateMutex.withLock { _downloads.value.find { it.id == downloadId } }
                val ctx = appContext
                if (failed != null && ctx != null) {
                    DownloadNotifier.showFailed(ctx, failed, e.message ?: "Gagal mengunduh")
                }
            }
        }
    }

    private fun getFileFromSafUri(uriString: String): File {
        try {
            val uri = android.net.Uri.parse(uriString)
            if (uri.scheme == "content") {
                val docId = android.provider.DocumentsContract.getTreeDocumentId(uri)
                val parts = docId.split(":")
                if (parts.size >= 2) {
                    val type = parts[0]
                    val relativePath = parts[1]
                    if ("primary".equals(type, ignoreCase = true)) {
                        val primaryStorage = android.os.Environment.getExternalStorageDirectory()
                        return File(primaryStorage, relativePath).apply {
                            if (!exists()) mkdirs()
                        }
                    } else {
                        val storageDir = File("/storage/$type")
                        if (storageDir.exists()) {
                            return File(storageDir, relativePath).apply {
                                if (!exists()) mkdirs()
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {}
        return android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
    }

    private fun deleteFile(filePath: String, context: android.content.Context) {
        try {
            if (filePath.startsWith("content://")) {
                val uri = android.net.Uri.parse(filePath)
                androidx.documentfile.provider.DocumentFile.fromSingleUri(context, uri)?.delete()
            } else {
                val file = File(filePath)
                if (file.exists()) {
                    file.delete()
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("DownloadRepository", "Error deleting file $filePath", e)
        }
    }

    private fun getFileLength(filePath: String, context: android.content.Context): Long {
        return try {
            if (filePath.startsWith("content://")) {
                val uri = android.net.Uri.parse(filePath)
                context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0L
            } else {
                val file = File(filePath)
                if (file.exists()) file.length() else 0L
            }
        } catch (e: Exception) {
            0L
        }
    }

    private suspend fun ensureFileExistsAndGetUri(downloadId: String, context: android.content.Context): String {
        val download = stateMutex.withLock { _downloads.value.find { it.id == downloadId } } ?: return ""
        val currentPath = download.filePath
        var exists = false
        try {
            if (currentPath.startsWith("content://")) {
                val uri = android.net.Uri.parse(currentPath)
                context.contentResolver.openFileDescriptor(uri, "r")?.use {
                    exists = it.statSize >= 0
                }
            } else {
                val file = File(currentPath)
                exists = file.exists()
            }
        } catch (e: Exception) {
            exists = false
        }

        if (exists) {
            return currentPath
        }

        val settings = SettingsRepositoryImpl.instance.settingsFlow.value
        val subDir = settings.downloadDirectory.trim()
        val isSaf = subDir.startsWith("content://")
        val fileName = download.fileName

        val newPath: String
        if (isSaf) {
            val treeUri = android.net.Uri.parse(subDir)
            val documentTree = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, treeUri)
            val ext = fileName.substringAfterLast('.', "").lowercase()
            val mimeType = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            val newFile = documentTree?.createFile(mimeType, fileName)
            newPath = newFile?.uri?.toString() ?: run {
                val downloadDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                "${downloadDir.absolutePath}/$fileName"
            }
        } else {
            val downloadDir = if (subDir.isNotEmpty()) {
                val parent = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                File(parent, subDir).apply {
                    if (!exists()) {
                        mkdirs()
                    }
                }
            } else {
                android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
            }
            newPath = "${downloadDir.absolutePath}/$fileName"
            try {
                val file = File(newPath)
                if (!file.exists()) {
                    file.createNewFile()
                }
            } catch (_: Exception) {}
        }

        stateMutex.withLock {
            _downloads.value = _downloads.value.map {
                if (it.id == downloadId) {
                    it.copy(
                        filePath = newPath,
                        downloadedSize = 0L,
                        progress = 0,
                        chunks = it.chunks.map { chunk ->
                            chunk.copy(downloadedByte = 0L, status = ChunkStatus.PENDING)
                        },
                        lastModified = System.currentTimeMillis()
                    )
                } else {
                    it
                }
            }
        }
        saveDownloads(force = true)
        return newPath
    }

    private interface FileWriterWrapper : java.io.Closeable {
        fun seek(position: Long)
        fun write(buffer: ByteArray, offset: Int, length: Int)
        fun setLength(length: Long)
    }

    private class LocalFileWriter(private val raf: RandomAccessFile) : FileWriterWrapper {
        override fun seek(position: Long) { raf.seek(position) }
        override fun write(buffer: ByteArray, offset: Int, length: Int) { raf.write(buffer, offset, length) }
        override fun setLength(length: Long) { raf.setLength(length) }
        override fun close() { raf.close() }
    }

    private class SafFileWriter(
        private val pfd: android.os.ParcelFileDescriptor,
        private val fos: java.io.FileOutputStream
    ) : FileWriterWrapper {
        private val channel = fos.channel
        override fun seek(position: Long) { channel.position(position) }
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            channel.write(java.nio.ByteBuffer.wrap(buffer, offset, length))
        }
        override fun setLength(length: Long) {
            try { channel.truncate(length) } catch (_: Exception) {}
        }
        override fun close() {
            try { fos.close() } catch (_: Exception) {}
            try { pfd.close() } catch (_: Exception) {}
        }
    }

    private fun createFileWriter(filePath: String, context: android.content.Context): FileWriterWrapper {
        return if (filePath.startsWith("content://")) {
            val uri = android.net.Uri.parse(filePath)
            val pfd = context.contentResolver.openFileDescriptor(uri, "rw")
                ?: throw java.io.FileNotFoundException("Could not open file descriptor for $filePath")
            val fos = java.io.FileOutputStream(pfd.fileDescriptor)
            SafFileWriter(pfd, fos)
        } else {
            val raf = RandomAccessFile(File(filePath), "rw")
            LocalFileWriter(raf)
        }
    }

    // FALLBACK: pakai Android DownloadManager sistem (paling kompatibel dengan server yang butuh auth/cookie)
    private fun startAndroidDownloadManager(url: String, fileName: String, context: android.content.Context, cookies: String?, webViewUserAgent: String?) {
        try {
            val request = android.app.DownloadManager.Request(android.net.Uri.parse(url))
            request.setTitle(fileName)
            request.setDescription(fileName)
            request.allowScanningByMediaScanner()
            request.setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            
            val settings = SettingsRepositoryImpl.instance.settingsFlow.value
            val subDir = settings.downloadDirectory.trim()
            val isSaf = subDir.startsWith("content://")
            
            if (isSaf) {
                // DownloadManager cannot write to arbitrary SAF content:// URIs directly.
                // Fallback to the standard public Downloads folder.
                request.setDestinationInExternalPublicDir(
                    android.os.Environment.DIRECTORY_DOWNLOADS,
                    fileName
                )
            } else {
                val downloadDir = if (subDir.isNotEmpty()) {
                    val parent = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                    File(parent, subDir).apply { if (!exists()) mkdirs() }
                } else {
                    android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                }
                val file = File(downloadDir, fileName)
                request.setDestinationUri(android.net.Uri.fromFile(file))
            }

            // Set headers — sama seperti browser, plus cookies
            request.addRequestHeader("Accept", "*/*")
            request.addRequestHeader("Accept-Language", "en-US,en;q=0.9,id;q=0.8")
            val ua = webViewUserAgent ?: globalWebViewUserAgent ?: FALLBACK_USER_AGENT
            request.addRequestHeader("User-Agent", ua)
            try {
                val urlObj = URL(url)
                val referer = "${urlObj.protocol}://${urlObj.host}/"
                request.addRequestHeader("Referer", referer)
                request.addRequestHeader("Origin", referer.removeSuffix("/"))
            } catch (_: Exception) { }

            // Cookies: gunakan yang disediakan, atau ambil dari CookieManager
            val finalCookies = cookies ?: try {
                android.webkit.CookieManager.getInstance().getCookie(url)
            } catch (_: Exception) { null }
            if (!finalCookies.isNullOrEmpty()) {
                request.addRequestHeader("Cookie", finalCookies)
            }

            val dm = context.getSystemService(android.content.Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
            dm.enqueue(request)
            showToast(com.yue.browser.R.string.download_via_system, fileName, duration = android.widget.Toast.LENGTH_LONG)
        } catch (e: Exception) {
            showToast(com.yue.browser.R.string.download_failed_general, e.message ?: "", duration = android.widget.Toast.LENGTH_LONG)
        }
    }

    private fun getFileSizeAndRangeSupport(url: String, downloadId: String? = null): Pair<Long, Boolean> {
        val probe = probeDownloadUrl(url, downloadId)
        return Pair(probe.contentLength, probe.supportsRange)
    }

    private fun createChunks(totalSize: Long, connectionCount: Int): List<DownloadChunk> {
        val chunks = mutableListOf<DownloadChunk>()
        val chunkCount = Math.min(connectionCount, Math.ceil(totalSize.toDouble() / CHUNK_SIZE).toInt()).coerceAtLeast(1)
        val actualChunkSize = totalSize / chunkCount

        for (i in 0 until chunkCount) {
            val startByte = i * actualChunkSize
            val endByte = if (i == chunkCount - 1) totalSize - 1 else startByte + actualChunkSize - 1
            chunks.add(
                DownloadChunk(
                    id = i,
                    startByte = startByte,
                    endByte = endByte
                )
            )
        }
        return chunks
    }

    private fun startSingleConnectionDownload(url: String, fileName: String, filePath: String, context: android.content.Context, downloadId: String, resumeFromExisting: Boolean = false) {
        val downloadItem = DownloadItem(
            id = downloadId,
            url = url,
            fileName = fileName,
            filePath = filePath,
            status = DownloadStatus.PENDING,
            connectionCount = 1
        )

        val job = coroutineScope.launch {
            stateMutex.withLock {
                if (!_downloads.value.any { it.id == downloadId }) {
                    _downloads.value = _downloads.value + downloadItem
                }
            }
            saveDownloads(force = true)

            val finalPath = ensureFileExistsAndGetUri(downloadId, context)
            if (finalPath.isEmpty()) {
                updateDownloadStatus(downloadId, DownloadStatus.FAILED)
                return@launch
            }

            var connection: HttpURLConnection? = null
            var outputStream: FileWriterWrapper? = null
            var inputStream: java.io.InputStream? = null

            try {
                // Unduhan baru selalu mulai dari 0 dan membuang sisa file lama;
                // hanya lanjutan (resume) yang boleh memakai panjang file yang ada.
                var downloadedBytes = if (resumeFromExisting) getFileLength(finalPath, context) else 0L

                updateDownloadStatus(downloadId, DownloadStatus.DOWNLOADING)

                val urlObj = URL(url)
                connection = urlObj.openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                val wantResume = downloadedBytes > 0
                applyBrowserLikeHeaders(connection, url, withRange = wantResume, downloadId = downloadId)
                if (wantResume) {
                    connection.setRequestProperty("Range", "bytes=$downloadedBytes-")
                }

                connection.connect()

                val responseCode = connection.responseCode
                if (responseCode == HttpURLConnection.HTTP_FORBIDDEN || responseCode == 401) {
                    // Masih 403 juga — fallback ke Android DownloadManager
                    updateDownloadStatus(downloadId, DownloadStatus.FAILED)
                    startAndroidDownloadManager(url, fileName, context, cookiesByDownload[downloadId], userAgentByDownload[downloadId])
                    return@launch
                }
                if (responseCode == HttpURLConnection.HTTP_OK || responseCode == HttpURLConnection.HTTP_PARTIAL) {
                    if (responseCode == HttpURLConnection.HTTP_OK && downloadedBytes > 0) {
                        // Server mengabaikan header Range. Kalau ditulis dari tengah
                        // file, isinya jadi campuran dua versi — mulai dari awal.
                        downloadedBytes = 0
                    }
                    val totalSize = if (downloadedBytes > 0 && responseCode == HttpURLConnection.HTTP_PARTIAL) {
                        connection.contentLengthLong + downloadedBytes
                    } else {
                        connection.contentLengthLong
                    }

                    updateDownloadTotalSize(downloadId, totalSize)
                    updateDownloadProgress(downloadId, downloadedBytes, totalSize)

                    outputStream = createFileWriter(finalPath, context)
                    if (downloadedBytes == 0L) {
                        outputStream.setLength(0)
                    }
                    outputStream.seek(downloadedBytes)

                    inputStream = connection.inputStream
                    val buffer = ByteArray(8192)
                    var bytesRead: Int
                    var totalRead = downloadedBytes
                    var lastProgressUpdate = 0L

                    while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                        if (isDownloadPaused(downloadItem.id)) {
                            updateDownloadStatus(downloadItem.id, DownloadStatus.PAUSED)
                            return@launch
                        }

                        outputStream.write(buffer, 0, bytesRead)
                        totalRead += bytesRead

                        val now = System.currentTimeMillis()
                        if (now - lastProgressUpdate > PROGRESS_UPDATE_INTERVAL_MS) {
                            updateDownloadProgress(downloadItem.id, totalRead, totalSize)
                            lastProgressUpdate = now
                        }
                    }

                    if (totalSize > 0 && totalRead < totalSize) {
                        // Server memutus koneksi lebih awal — jangan ditandai selesai.
                        // File setengah jadi (misal APK) rusak kalau dipasang.
                        android.util.Log.e("DownloadRepository", "Unduhan tidak lengkap: $totalRead/$totalSize byte untuk $fileName")
                        updateDownloadStatus(downloadItem.id, DownloadStatus.FAILED)
                        saveDownloads(force = true)
                        val partial = stateMutex.withLock { _downloads.value.find { it.id == downloadItem.id } }
                        if (partial != null) {
                            appContext?.let { DownloadNotifier.showFailed(it, partial, "File tidak lengkap ($totalRead/$totalSize byte)") }
                        }
                        return@launch
                    }

                    updateDownloadStatus(downloadItem.id, DownloadStatus.COMPLETED)
                    updateDownloadProgress(downloadItem.id, totalSize, totalSize)
                    saveDownloads(force = true)

                    val finalDownload = stateMutex.withLock { _downloads.value.find { it.id == downloadItem.id } }
                    if (finalDownload != null) {
                        appContext?.let { DownloadNotifier.showCompleted(it, finalDownload) }
                    }
                    showToast(com.yue.browser.R.string.download_completed_toast, fileName, duration = android.widget.Toast.LENGTH_SHORT)
                } else {
                    updateDownloadStatus(downloadItem.id, DownloadStatus.FAILED)
                    saveDownloads(force = true)

                    val failedDownload = stateMutex.withLock { _downloads.value.find { it.id == downloadItem.id } }
                    if (failedDownload != null) {
                        appContext?.let { DownloadNotifier.showFailed(it, failedDownload, "Kesalahan server: $responseCode") }
                    }
                }
            } catch (e: Exception) {
                updateDownloadStatus(downloadItem.id, DownloadStatus.FAILED)
                saveDownloads(force = true)

                val failedDownload = stateMutex.withLock { _downloads.value.find { it.id == downloadItem.id } }
                if (failedDownload != null) {
                    appContext?.let { DownloadNotifier.showFailed(it, failedDownload, e.message ?: "Gagal mengunduh") }
                }
            } finally {
                inputStream?.close()
                outputStream?.close()
                connection?.disconnect()
                downloadJobs.remove(downloadItem.id)
            }
        }
        // Daftarkan job-nya supaya dedup startDownload melihat unduhan ini
        // benar-benar berjalan, dan tombol batal benar-benar mematikannya.
        downloadJobs[downloadId] = mutableListOf(job)
    }

    override fun rebuildChunksAndResume(id: String, newConnectionCount: Int, context: android.content.Context) {
        downloadJobs[id]?.forEach { it.cancel() }
        downloadJobs.remove(id)

        coroutineScope.launch {
            val download = stateMutex.withLock { _downloads.value.find { it.id == id } } ?: return@launch
            if (download.totalSize <= 0) return@launch

            val existingBytes = getFileLength(download.filePath, context)
            val newChunks = createChunks(download.totalSize, newConnectionCount)

            stateMutex.withLock {
                _downloads.value = _downloads.value.map {
                    if (it.id == id) {
                        it.copy(
                            chunks = newChunks,
                            downloadedSize = 0L,
                            progress = 0,
                            status = DownloadStatus.PENDING,
                            connectionCount = newConnectionCount,
                            lastModified = System.currentTimeMillis()
                        )
                    } else {
                        it
                    }
                }
            }
            saveDownloads(force = true)

            if (existingBytes > 0 && existingBytes < download.totalSize) {
                deleteFile(download.filePath, context)
            }

            performMultiPartDownload(id, download.url, download.filePath, context)
        }
    }

    private suspend fun performMultiPartDownload(id: String, url: String, filePath: String, context: android.content.Context) {
        val finalPath = ensureFileExistsAndGetUri(id, context)
        if (finalPath.isEmpty()) {
            android.util.Log.e("DownloadRepository", "[$id] Gagal memvalidasi atau membuat file di: $filePath")
            updateDownloadStatus(id, DownloadStatus.FAILED)
            return
        }

        android.util.Log.d("DownloadRepository", "[$id] Mulai unduhan multi-part ke: $finalPath")
        updateDownloadStatus(id, DownloadStatus.DOWNLOADING)
        saveDownloads()

        val currentDownload = stateMutex.withLock {
            _downloads.value.find { it.id == id }
        } ?: return

        android.util.Log.d("DownloadRepository", "[$id] Konfigurasi koneksi paralel: ${currentDownload.connectionCount} thread. Total chunk: ${currentDownload.chunks.size}")

        val jobs = mutableListOf<Job>()
        val semaphore = kotlinx.coroutines.sync.Semaphore(currentDownload.connectionCount)

        currentDownload.chunks
            .filter { it.status == ChunkStatus.PENDING || it.status == ChunkStatus.FAILED }
            .forEach { chunk ->
                android.util.Log.d("DownloadRepository", "[$id] Menjadwalkan Chunk ${chunk.id}: range=${chunk.startByte + chunk.downloadedByte}-${chunk.endByte} (downloaded=${chunk.downloadedByte}/${chunk.endByte - chunk.startByte + 1} bytes)")
                val job = coroutineScope.launch {
                    semaphore.withPermit {
                        android.util.Log.d("DownloadRepository", "[$id] Chunk ${chunk.id} mendapatkan slot permit. Mulai mengunduh...")
                        downloadChunk(id, chunk, url, finalPath, context)
                    }
                }
                jobs.add(job)
            }

        downloadJobs[id] = jobs
    }

    private suspend fun downloadChunk(downloadId: String, chunk: DownloadChunk, url: String, filePath: String, context: android.content.Context) {
        var connection: HttpURLConnection? = null
        var outputStream: FileWriterWrapper? = null
        var inputStream: java.io.InputStream? = null

        val chunkInfo = "[$downloadId] Chunk ${chunk.id}"
        try {
            updateChunkStatus(downloadId, chunk.id, ChunkStatus.DOWNLOADING)

            val urlObj = URL(url)
            connection = urlObj.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            applyBrowserLikeHeaders(connection, url, withRange = true, downloadId = downloadId)
            val requestStartByte = chunk.startByte + chunk.downloadedByte
            connection.setRequestProperty("Range", "bytes=$requestStartByte-${chunk.endByte}")
            connection.connectTimeout = 30000
            connection.readTimeout = 30000

            android.util.Log.d("DownloadRepository", "$chunkInfo Menghubungkan ke server untuk Range: bytes=$requestStartByte-${chunk.endByte}")
            connection.connect()

            val responseCode = connection.responseCode
            android.util.Log.d("DownloadRepository", "$chunkInfo Mendapatkan respon kode HTTP: $responseCode")
            if (requestStartByte > 0 && responseCode == HttpURLConnection.HTTP_OK) {
                // Server mengabaikan header Range dan mengirim SELURUH file dari
                // awal. Menulisnya dari requestStartByte menimpa file pada posisi
                // salah → file korup. Gagalkan chunk ini, jangan hasilkan file rusak.
                android.util.Log.e("DownloadRepository", "$chunkInfo Server mengabaikan Range (HTTP 200 untuk bytes=$requestStartByte-)")
                updateChunkStatus(downloadId, chunk.id, ChunkStatus.FAILED)
                checkDownloadFailed(downloadId, "Server tidak mendukung pengunduhan bersamaan")
                return
            }
            if (responseCode == HttpURLConnection.HTTP_PARTIAL || responseCode == HttpURLConnection.HTTP_OK) {
                outputStream = createFileWriter(filePath, context)
                outputStream.seek(requestStartByte)

                inputStream = connection.inputStream
                val buffer = ByteArray(8192)
                var bytesRead: Int = 0
                var totalRead = chunk.downloadedByte
                var lastProgressUpdate = 0L
                val chunkSize = chunk.endByte - chunk.startByte + 1

                while (totalRead < chunkSize && inputStream.read(buffer).also { bytesRead = it } != -1) {
                    if (isDownloadPaused(downloadId)) {
                        android.util.Log.d("DownloadRepository", "$chunkInfo Jeda dideteksi. Menghentikan unduhan chunk.")
                        updateChunkStatus(downloadId, chunk.id, ChunkStatus.PENDING)
                        return
                    }

                    // Jangan melewati batas chunk — pada HTTP 200 server mengirim
                    // lebih banyak data daripada rentang yang diminta.
                    val remaining = chunkSize - totalRead
                    val writeLen = if (bytesRead.toLong() > remaining) remaining.toInt() else bytesRead
                    outputStream.write(buffer, 0, writeLen)
                    totalRead += writeLen

                    val now = System.currentTimeMillis()
                    if (now - lastProgressUpdate > PROGRESS_UPDATE_INTERVAL_MS) {
                        updateChunkProgress(downloadId, chunk.id, totalRead)
                        lastProgressUpdate = now
                    }
                }

                if (totalRead < chunkSize) {
                    // Koneksi terputus sebelum batas chunk — jangan ditandai selesai;
                    // file akhirnya tidak lengkap dan rusak (misal APK tidak bisa dipasang).
                    android.util.Log.e("DownloadRepository", "$chunkInfo Tidak lengkap: $totalRead/$chunkSize byte")
                    updateChunkStatus(downloadId, chunk.id, ChunkStatus.FAILED)
                    checkDownloadFailed(downloadId, "Koneksi terputus ($totalRead/$chunkSize byte)")
                    return
                }

                android.util.Log.d("DownloadRepository", "$chunkInfo Selesai mengunduh seluruh jangkauan byte.")
                updateChunkStatus(downloadId, chunk.id, ChunkStatus.COMPLETED)
                checkDownloadComplete(downloadId, context)
            } else {
                android.util.Log.e("DownloadRepository", "$chunkInfo Ditolak oleh server dengan kode HTTP: $responseCode")
                updateChunkStatus(downloadId, chunk.id, ChunkStatus.FAILED)
                checkDownloadFailed(downloadId, "Gagal mengunduh bagian file (HTTP $responseCode)")
            }
        } catch (e: Exception) {
            android.util.Log.e("DownloadRepository", "$chunkInfo Terjadi kesalahan/kegagalan koneksi: ${e.message}", e)
            updateChunkStatus(downloadId, chunk.id, ChunkStatus.FAILED)
            checkDownloadFailed(downloadId, e.message ?: "Gagal mengunduh")
        } finally {
            inputStream?.close()
            outputStream?.close()
            connection?.disconnect()
        }
    }

    private suspend fun checkDownloadFailed(id: String, errorMsg: String) {
        val download = stateMutex.withLock { _downloads.value.find { it.id == id } } ?: return
        val hasActiveChunks = download.chunks.any { it.status == ChunkStatus.DOWNLOADING || it.status == ChunkStatus.PENDING || it.status == ChunkStatus.COMPLETED }
        if (!hasActiveChunks && download.chunks.isNotEmpty()) {
            // Semua chunk gagal, atau hanya gagal dan tidak ada yang sedang/pending
            val allFailedOrEmpty = download.chunks.all { it.status == ChunkStatus.FAILED }
            if (allFailedOrEmpty) {
                updateDownloadStatus(id, DownloadStatus.FAILED)
                saveDownloads(force = true)
                appContext?.let {
                    DownloadNotifier.showFailed(it, download, errorMsg)
                }
            }
        }
    }

    private suspend fun checkDownloadComplete(id: String, context: android.content.Context) {
        val download = stateMutex.withLock {
            _downloads.value.find { it.id == id }
        } ?: return

        if (download.chunks.all { it.status == ChunkStatus.COMPLETED }) {
            updateDownloadStatus(id, DownloadStatus.COMPLETED)
            updateDownloadProgress(id, download.totalSize, download.totalSize)
            saveDownloads(force = true)

            // Post completed notification
            val finalDownload = stateMutex.withLock { _downloads.value.find { it.id == id } }
            if (finalDownload != null) {
                appContext?.let { DownloadNotifier.showCompleted(it, finalDownload) }
            }
            showToast(com.yue.browser.R.string.download_completed_toast, download.fileName, duration = android.widget.Toast.LENGTH_SHORT)
        }
    }

    private fun isDownloadPaused(id: String): Boolean {
        return _downloads.value.find { it.id == id }?.status == DownloadStatus.PAUSED
    }

    override fun pauseDownload(id: String) {
        downloadJobs[id]?.forEach { it.cancel() }
        downloadJobs.remove(id)
        coroutineScope.launch {
            updateDownloadStatus(id, DownloadStatus.PAUSED)

            stateMutex.withLock {
                _downloads.value = _downloads.value.map {
                    if (it.id == id) {
                        it.copy(chunks = it.chunks.map { chunk ->
                            if (chunk.status == ChunkStatus.DOWNLOADING) {
                                chunk.copy(status = ChunkStatus.PENDING)
                            } else {
                                chunk
                            }
                        }, lastModified = System.currentTimeMillis())
                    } else {
                        it
                    }
                }
            }
            saveDownloads(force = true)

            // Post paused notification
            stateMutex.withLock { _downloads.value.find { it.id == id } }?.let { download ->
                appContext?.let { DownloadNotifier.showPaused(it, download) }
            }
        }
    }

    override fun resumeDownload(id: String, context: android.content.Context) {
        val download = _downloads.value.find { it.id == id } ?: return
        if (download.status == DownloadStatus.COMPLETED) return

        coroutineScope.launch {
            updateDownloadStatus(id, DownloadStatus.PENDING)
            saveDownloads()

            if (download.chunks.isEmpty()) {
                // startSingleConnectionDownload mendaftarkan job-nya sendiri;
                // resumeFromExisting=true supaya sisa file boleh dipakai lanjut.
                startSingleConnectionDownload(download.url, download.fileName, download.filePath, context, id, resumeFromExisting = true)
            } else {
                performMultiPartDownload(id, download.url, download.filePath, context)
            }
        }
    }

    override fun cancelDownload(id: String) {
        downloadJobs[id]?.forEach { it.cancel() }
        downloadJobs.remove(id)
        val download = _downloads.value.find { it.id == id } ?: return

        val settings = SettingsRepositoryImpl.instance.settingsFlow.value
        if (settings.isDeletePhysicalFile) {
            appContext?.let { deleteFile(download.filePath, it) }
        }

        // Cancel notification
        appContext?.let { DownloadNotifier.cancel(it, id) }

        coroutineScope.launch {
            stateMutex.withLock {
                _downloads.value = _downloads.value.filter { it.id != id }
            }
            saveDownloads(force = true)
        }
    }

    override fun removeDownload(id: String) {
        downloadJobs[id]?.forEach { it.cancel() }
        downloadJobs.remove(id)
        val download = _downloads.value.find { it.id == id } ?: return

        val settings = SettingsRepositoryImpl.instance.settingsFlow.value
        if (settings.isDeletePhysicalFile) {
            appContext?.let { deleteFile(download.filePath, it) }
        }

        // Cancel notification
        appContext?.let { DownloadNotifier.cancel(it, id) }

        coroutineScope.launch {
            stateMutex.withLock {
                _downloads.value = _downloads.value.filter { it.id != id }
            }
            saveDownloads(force = true)
        }
    }

    override fun replaceUrlAndResume(id: String, newUrl: String, context: android.content.Context) {
        downloadJobs[id]?.forEach { it.cancel() }
        downloadJobs.remove(id)

        val oldDownload = _downloads.value.find { it.id == id } ?: return
        val sizeInfo = getFileSizeAndRangeSupport(newUrl, id)
        val fileSize = sizeInfo.first
        val supportsRange = sizeInfo.second

        val newChunks = if (fileSize > 0 && supportsRange) {
            createChunks(fileSize, oldDownload.connectionCount)
        } else {
            emptyList()
        }

        coroutineScope.launch {
            stateMutex.withLock {
                _downloads.value = _downloads.value.map {
                    if (it.id == id) {
                        it.copy(
                            url = newUrl,
                            totalSize = fileSize,
                            downloadedSize = 0,
                            progress = 0,
                            status = DownloadStatus.PENDING,
                            chunks = newChunks,
                            lastModified = System.currentTimeMillis()
                        )
                    } else {
                        it
                    }
                }
            }
            saveDownloads(force = true)

            val download = stateMutex.withLock { _downloads.value.find { it.id == id } } ?: return@launch
            if (download.chunks.isEmpty()) {
                startSingleConnectionDownload(newUrl, download.fileName, download.filePath, context, id)
            } else {
                performMultiPartDownload(id, newUrl, download.filePath, context)
            }
        }
    }

    override fun rewriteFile(id: String, context: android.content.Context) {
        downloadJobs[id]?.forEach { it.cancel() }
        downloadJobs.remove(id)

        val download = _downloads.value.find { it.id == id } ?: return

        deleteFile(download.filePath, context)

        val sizeInfo = getFileSizeAndRangeSupport(download.url, id)
        val fileSize = sizeInfo.first
        val supportsRange = sizeInfo.second

        val newChunks = if (fileSize > 0 && supportsRange) {
            createChunks(fileSize, download.connectionCount)
        } else {
            emptyList()
        }

        coroutineScope.launch {
            stateMutex.withLock {
                _downloads.value = _downloads.value.map {
                    if (it.id == id) {
                        it.copy(
                            totalSize = fileSize,
                            downloadedSize = 0,
                            progress = 0,
                            status = DownloadStatus.PENDING,
                            chunks = newChunks,
                            lastModified = System.currentTimeMillis()
                        )
                    } else {
                        it
                    }
                }
            }
            saveDownloads(force = true)

            if (newChunks.isEmpty()) {
                startSingleConnectionDownload(download.url, download.fileName, download.filePath, context, id)
            } else {
                performMultiPartDownload(id, download.url, download.filePath, context)
            }
        }
    }

    override fun setConnectionCount(id: String, count: Int) {
        coroutineScope.launch {
            stateMutex.withLock {
                _downloads.value = _downloads.value.map {
                    if (it.id == id) {
                        it.copy(connectionCount = count.coerceIn(1, 16), lastModified = System.currentTimeMillis())
                    } else {
                        it
                    }
                }
            }
            saveDownloads(force = true)
        }
    }

    private suspend fun updateDownloadStatus(id: String, status: DownloadStatus) {
        stateMutex.withLock {
            _downloads.value = _downloads.value.map {
                if (it.id == id) it.copy(status = status, lastModified = System.currentTimeMillis()) else it
            }
        }
        saveDownloads()
    }

    private suspend fun updateDownloadTotalSize(id: String, totalSize: Long) {
        stateMutex.withLock {
            _downloads.value = _downloads.value.map {
                if (it.id == id) it.copy(totalSize = totalSize, lastModified = System.currentTimeMillis()) else it
            }
        }
        saveDownloads()
    }

    private suspend fun updateDownloadProgress(id: String, downloaded: Long, total: Long) {
        val progress = if (total > 0) ((downloaded * 100) / total).toInt() else 0
        stateMutex.withLock {
            _downloads.value = _downloads.value.map {
                if (it.id == id) {
                    it.copy(downloadedSize = downloaded, progress = progress, lastModified = System.currentTimeMillis())
                } else {
                    it
                }
            }
        }
        saveDownloads()
        postProgressNotificationIfNeeded(id)
    }

    private suspend fun updateChunkStatus(id: String, chunkId: Int, status: ChunkStatus) {
        stateMutex.withLock {
            _downloads.value = _downloads.value.map { download ->
                if (download.id == id) {
                    download.copy(chunks = download.chunks.map { chunk ->
                        if (chunk.id == chunkId) chunk.copy(status = status) else chunk
                    }, lastModified = System.currentTimeMillis())
                } else {
                    download
                }
            }
        }
        saveDownloads()
        if (status == ChunkStatus.FAILED) {
            // Check if all chunks failed, but don't show failed notification per-chunk
            // We'll show failed only if the entire download is failed
        }
    }

    private suspend fun updateChunkProgress(id: String, chunkId: Int, downloadedByte: Long) {
        stateMutex.withLock {
            _downloads.value = _downloads.value.map { download ->
                if (download.id == id) {
                    val updatedChunks = download.chunks.map { chunk ->
                        if (chunk.id == chunkId) chunk.copy(downloadedByte = downloadedByte) else chunk
                    }
                    val totalDownloaded = updatedChunks.sumOf { it.downloadedByte }
                    val progress = if (download.totalSize > 0) ((totalDownloaded * 100) / download.totalSize).toInt() else 0
                    download.copy(
                        chunks = updatedChunks,
                        downloadedSize = totalDownloaded,
                        progress = progress,
                        lastModified = System.currentTimeMillis()
                    )
                } else {
                    download
                }
            }
        }
        saveDownloads()
        postProgressNotificationIfNeeded(id)
    }

    private suspend fun postProgressNotificationIfNeeded(id: String) {
        val ctx = appContext ?: return
        val now = System.currentTimeMillis()
        val last = lastNotificationTime.putIfAbsent(id, 0L) ?: 0L
        if (now - last < NOTIFICATION_UPDATE_INTERVAL_MS) return

        // Only the first coroutine within the interval posts the notification
        if (!lastNotificationTime.replace(id, last, now)) {
            // Lost CAS race, skip
            return
        }

        val download = stateMutex.withLock { _downloads.value.find { it.id == id } } ?: return
        if (download.status == DownloadStatus.DOWNLOADING || download.status == DownloadStatus.PAUSED) {
            DownloadNotifier.updateProgress(ctx, download)
        }
    }
}

package com.yue.browser.data.engine

import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import com.yue.browser.data.repository.DownloadRepositoryImpl
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.resume

/**
 * Download file yang dibuat DI DALAM halaman (blob:/data: URL).
 *
 * Situs konverter client-side (mis. tool PDF→dark mode) memproses file di
 * browser, lalu memicu download lewat `a[download]` dengan blob URL. URL itu
 * BUKAN jaringan — kalau dikirim ke HttpURLConnection pasti gagal (dulu: toast
 * gagal / entri unduhan rusak) — jadi isinya dibaca dari halaman lewat JS:
 *
 *   init: fetch(blobUrl) → Blob disimpan di window['yueBlobDl_<id>']
 *   poll: Blob.slice → FileReader.readAsDataURL → chunk Base64 → ditulis Kotlin
 *
 * Kenapa polling: evaluateJavascript hanya mengembalikan nilai SINKRON, sedangkan
 * FileReader async. Hasilnya diparkir di JS dulu, diambil poll berikutnya.
 */
internal object BlobDownloadHelper {

    private const val TAG = "BlobDownload"
    private const val CHUNK_BYTES = 512 * 1024       // 512KB biner → ~700KB base64 per poll
    private const val READY_TIMEOUT_MS = 20_000L     // fetch blob siap / error
    private const val IDLE_TIMEOUT_MS = 30_000L      // tidak ada progres sama sekali
    private const val POLL_INTERVAL_MS = 60L
    private const val EVAL_TIMEOUT_MS = 10_000L

    fun start(session: SystemWebViewSession, url: String, contentDisposition: String?, mimetype: String?) {
        val webView = session.webViewInstance
        val context = session.context
        val fileName = guessFileName(contentDisposition, mimetype)
        // Key unik per download supaya dua download blob bisa jalan bersamaan.
        val key = "yueBlobDl_" + java.util.UUID.randomUUID().toString().substring(0, 8)
        Log.d(TAG, "start url=$url mime=$mimetype disp=$contentDisposition → fileName=$fileName")

        val initScript = buildInitScript(key, url)
        val pollScript = buildPollScript(key)

        // evaluateJavascript harus dipanggil dari thread UI.
        Handler(Looper.getMainLooper()).post {
            try {
                webView.evaluateJavascript(initScript) { res ->
                    if (res != "\"ok\"") {
                        Log.w(TAG, "init gagal: $res")
                        toast(context, "Gagal mengunduh: halaman tidak siap")
                        return@evaluateJavascript
                    }
                    toast(context, context.getString(com.yue.browser.R.string.download_started, fileName))
                    DownloadRepositoryImpl.instance.startBlobDownload(
                        url = url,
                        fileName = fileName,
                        mimeType = mimetype,
                        context = context,
                        readNextChunk = { onTotalSize -> readNextChunk(webView, pollScript, onTotalSize) }
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "init error", e)
                toast(context, "Gagal mengunduh: ${e.message}")
            }
        }
    }

    /**
     * Ambil potongan berikutnya; null = selesai. Melempar IOException →
     * unduhan berstatus FAILED oleh repository.
     */
    private suspend fun readNextChunk(
        webView: android.webkit.WebView,
        pollScript: String,
        onTotalSize: (Long) -> Unit,
    ): ByteArray? {
        val startTime = System.currentTimeMillis()
        var lastProgress = startTime
        var sizeReported = false
        while (true) {
            val raw = withTimeoutOrNull(EVAL_TIMEOUT_MS) { evalJs(webView, pollScript) }
                ?: throw IOException("Halaman tempat file dibuat sudah ditutup")
            val obj = try {
                JSONObject(raw)
            } catch (e: Exception) {
                throw IOException("Respons halaman tidak valid")
            }
            when (obj.optString("state")) {
                "error" -> throw IOException(obj.optString("err").ifBlank { "Gagal membaca file di halaman" })
                "none" -> throw IOException("Halaman dimuat ulang, file yang dibuat hilang")
                "loading" -> {
                    if (System.currentTimeMillis() - startTime > READY_TIMEOUT_MS) {
                        throw IOException("Halaman terlalu lama menyiapkan file")
                    }
                    delay(150)
                }
                else -> {
                    val size = obj.optLong("size", 0L)
                    if (size > 0 && !sizeReported) {
                        sizeReported = true
                        onTotalSize(size)
                    }
                    val chunk = obj.optString("chunk", "")
                    if (chunk.isNotEmpty()) {
                        lastProgress = System.currentTimeMillis()
                        return Base64.decode(chunk, Base64.DEFAULT)
                    }
                    if (obj.optBoolean("done")) return null
                    if (System.currentTimeMillis() - lastProgress > IDLE_TIMEOUT_MS) {
                        throw IOException("Progres membaca file dari halaman berhenti")
                    }
                    delay(POLL_INTERVAL_MS)
                }
            }
        }
    }

    private suspend fun evalJs(webView: android.webkit.WebView, script: String): String? =
        suspendCancellableCoroutine { cont ->
            Handler(Looper.getMainLooper()).post {
                try {
                    webView.evaluateJavascript(script) { v -> if (cont.isActive) cont.resume(v) }
                } catch (e: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }

    private fun buildInitScript(key: String, url: String): String {
        val quotedUrl = JSONObject.quote(url)
        return """
        (function(){
          try {
            var s = {state:'loading', pos:0, queue:[], reading:false};
            window['$key'] = s;
            s.readNext = function(){
              var start = s.pos;
              var end = Math.min(start + $CHUNK_BYTES, s.blob.size);
              s.pos = end;
              var fr = new FileReader();
              fr.onload = function(){
                try { s.queue.push((fr.result || '').split(',')[1] || ''); }
                catch(e) { s.state = 'error'; s.err = String(e); }
                s.reading = false;
              };
              fr.onerror = function(){ s.state = 'error'; s.err = 'read failed'; s.reading = false; };
              fr.readAsDataURL(s.blob.slice(start, end));
            };
            fetch($quotedUrl).then(function(r){ return r.blob(); })
              .then(function(b){ s.blob = b; s.state = 'ready'; })
              .catch(function(e){ s.state = 'error'; s.err = String(e); });
            return 'ok';
          } catch(e) { return 'err:' + String(e); }
        })()
        """.trimIndent()
    }

    private fun buildPollScript(key: String): String {
        // Kembalikan objek, BUKAN JSON.stringify — evaluateJavascript sudah
        // meng-serialize nilai return jadi JSON. Kalau script mengembalikan
        // string, hasilnya jadi string ter-escape dan JSONObject(raw) gagal.
        return """
        (function(){
          try {
            var s = window['$key'];
            if (!s) return {state:'none'};
            if (s.state === 'loading' || !s.blob) return {state:'loading'};
            if (s.state === 'error') return {state:'error', err:s.err || 'unknown'};
            var size = s.blob.size;
            if (s.queue.length > 0) {
              var c = s.queue.shift();
              if (!s.reading && s.pos < size) { s.reading = true; s.readNext(); }
              return {state:'ready', size:size, chunk:c, done:false};
            }
            if (!s.reading && s.pos < size) { s.reading = true; s.readNext(); }
            if (s.reading || s.pos < size) return {state:'ready', size:size, done:false};
            return {state:'ready', size:size, done:true};
          } catch(e) { return {state:'error', err:String(e)}; }
        })()
        """.trimIndent()
    }

    /**
     * Nama file untuk hasil download in-page. WebView biasanya mengirim nama
     * dari atribut `download` lewat contentDisposition; kalau kosong, jatuh ke
     * ekstensi dari MIME, lalu "download" tanpa ekstensi.
     */
    private fun guessFileName(contentDisposition: String?, mimetype: String?): String {
        val mime = mimetype?.substringBefore(";")?.trim()?.lowercase().orEmpty()
        var name: String? = null
        if (!contentDisposition.isNullOrBlank()) {
            val star = Regex("filename\\*\\s*=\\s*(?:UTF-8'')?([^;]+)", RegexOption.IGNORE_CASE).find(contentDisposition)
            val plain = Regex("filename\\s*=\\s*\"?([^\";]+)", RegexOption.IGNORE_CASE).find(contentDisposition)
            name = (star ?: plain)?.groupValues?.get(1)?.trim()?.trim('"')
        }
        if (name.isNullOrBlank()) {
            val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
            name = if (!ext.isNullOrBlank()) "download.$ext" else "download"
        }
        name = name.replace(Regex("[/\\\\]"), "_").trim()
        if (!name.contains('.') && mime.isNotEmpty()) {
            val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
            if (!ext.isNullOrBlank()) name = "$name.$ext"
        }
        return name
    }

    private fun toast(context: android.content.Context, text: String) {
        Handler(Looper.getMainLooper()).post {
            try {
                android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
        }
    }
}

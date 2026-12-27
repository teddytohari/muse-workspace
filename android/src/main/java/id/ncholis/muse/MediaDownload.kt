package id.ncholis.muse

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.URLUtil
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.net.URI
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

private const val mediaLimit = 128 * 1024 * 1024
private const val museOrigin = "https://muse.ai"
private val mediaHosts = setOf("muse.ai", "meta.ai", "agent.meta.ai", "fbcdn.net", "fbsbx.com", "cdninstagram.com")

private fun localMedia(url: String) = url.startsWith("blob:$museOrigin/") || url.startsWith("data:")

internal fun mediaUrl(value: String): URI? {
    val uri = runCatching { URI(value) }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    return uri.takeIf {
        it.scheme.equals("https", true) && it.userInfo == null && it.port in listOf(-1, 443) &&
            mediaHosts.any { domain -> host == domain || host.endsWith(".$domain") }
    }
}

private fun mediaName(url: String, disposition: String?, mime: String): String =
    URLUtil.guessFileName(url, disposition, mime)
        .map { if (it.isISOControl() || it in "/\\:") '_' else it }.joinToString("")
        .take(180).trim(' ', '.').ifBlank { "Unduhan Muse" }

internal class PageMedia(private val session: Session) {
    private var pending: Pair<String, CompletableDeferred<JSONObject>>? = null
    private val page = session.page
    private val supported = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
        WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

    init {
        if (supported) {
            WebViewCompat.addWebMessageListener(page, "museDownloadResult", setOf(museOrigin)) { _, message, origin, main, _ ->
                val (token, result) = pending ?: return@addWebMessageListener
                if (!main || !allowed(origin.toString(), true) || !allowed(page.url, true)) return@addWebMessageListener
                val raw = runCatching { message.data }.getOrNull() ?: return@addWebMessageListener
                if (raw.length > 270000) return@addWebMessageListener
                val value = runCatching { JSONObject(raw) }.getOrNull() ?: return@addWebMessageListener
                if (value.optString("token") == token) result.complete(value)
            }
            val script = page.context.assets.open("media_download.js").bufferedReader().use { it.readText() }
            WebViewCompat.addDocumentStartJavaScript(page, script, setOf(museOrigin))
        }
    }

    suspend fun copy(
        url: String,
        output: OutputStream,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
    ): String {
        check(supported) { "Perbarui Android System WebView untuk menyimpan media dari halaman Muse." }
        val generation = session.generation
        suspend fun read(offset: Int): JSONObject {
            currentCoroutineContext().ensureActive()
            check(session.samePage(generation) && MuseVpn.allowed())
            val token = UUID.randomUUID().toString()
            val result = CompletableDeferred<JSONObject>()
            pending = token to result
            val source = JSONObject.quote(if (offset < 0) url else "")
            try {
                page.evaluateJavascript("if (location.origin === '$museOrigin') window.museReadDownload('$token', $source, $offset)", null)
                return withTimeoutOrNull(20000) { result.await() }?.also { check(!it.optBoolean("failed")) }
                    ?: error("Media tidak merespons. Coba unduh lagi.")
            } finally {
                pending = null
            }
        }
        try {
            val info = read(-1)
            val size = info.getInt("size")
            require(size in 0..mediaLimit) { "Ukuran media maksimal 128 MB." }
            onProgress(0L, size.toLong())
            var offset = 0
            while (offset < size) {
                currentCoroutineContext().ensureActive()
                val data = Base64.decode(read(offset).getString("data"), Base64.DEFAULT)
                check(data.isNotEmpty() && data.size <= size - offset)
                withContext(Dispatchers.IO) { output.write(data) }
                offset += data.size
                onProgress(offset.toLong(), size.toLong())
            }
            return info.optString("mime")
        } finally {
            if (session.samePage(generation)) page.evaluateJavascript("window.museClearDownload?.()", null)
        }
    }
}

private suspend fun copyMediaUrl(
    url: URI,
    userAgent: String?,
    cookies: CookieManager,
    output: OutputStream,
    onConnection: (HttpsURLConnection?) -> Unit = {},
    onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
): Pair<String?, String> {
    val network = MuseVpn.downloadNetwork()
    return withContext(Dispatchers.IO) {
        var source = url
        repeat(6) {
            ensureActive()
            check(MuseVpn.allowed())
            val address = source.toURL()
            val connection = (network?.openConnection(address) ?: address.openConnection()) as HttpsURLConnection
            onConnection(connection)
            try {
                connection.connectTimeout = 15000
                connection.readTimeout = 20000
                connection.instanceFollowRedirects = false
                if (!userAgent.isNullOrBlank()) connection.setRequestProperty("User-Agent", userAgent)
                connection.setRequestProperty("Referer", "$museOrigin/")
                // Cookie akun hanya dikirim ke origin Muse, termasuk setelah redirect.
                if (allowed(source.toString(), true)) {
                    val cookie = withContext(Dispatchers.Main) { cookies.getCookie(source.toString()) }
                    if (!cookie.isNullOrBlank()) connection.setRequestProperty("Cookie", cookie)
                }
                when (val status = connection.responseCode) {
                    301, 302, 303, 307, 308 -> {
                        val location = checkNotNull(connection.getHeaderField("Location"))
                        source = mediaUrl(source.resolve(location).toString()) ?: error("Tujuan unduhan tidak diizinkan.")
                    }
                    200 -> {
                        val expectedTotal = connection.contentLengthLong.takeIf { it in 0L..mediaLimit.toLong() } ?: -1L
                        var total = 0L
                        onProgress(0L, expectedTotal)
                        connection.inputStream.use { input ->
                            val buffer = ByteArray(32768)
                            while (true) {
                                ensureActive()
                                check(MuseVpn.allowed())
                                val n = input.read(buffer)
                                if (n < 0) break
                                total += n
                                require(total <= mediaLimit) { "Ukuran media maksimal 128 MB." }
                                output.write(buffer, 0, n)
                                onProgress(total, expectedTotal)
                            }
                        }
                        onProgress(total, total)
                        return@withContext connection.getHeaderField("Content-Disposition") to connection.contentType.orEmpty()
                    }
                    else -> error("Muse gagal menyediakan berkas (HTTP $status). Coba unduh lagi.")
                }
            } finally {
                onConnection(null)
                connection.disconnect()
            }
        }
        error("Terlalu banyak pengalihan saat mengunduh.")
    }
}

private data class PreparedDownload(val id: String, val file: File, val name: String, val mime: String, val size: Long)

@Composable
internal fun MediaDownloadPicker(session: Session): DownloadRecord? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val page = session.page
    val media = session.media
    LaunchedEffect(context) { AppDownloads.init(context) }
    val allDownloads by AppDownloads.registry.state.collectAsState()
    var activeId by remember(session) { mutableStateOf<String?>(null) }
    var prepared by remember(session) { mutableStateOf<PreparedDownload?>(null) }
    var copying by remember(session) { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val pending = prepared ?: return@rememberLauncherForActivityResult
        val destination = result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK && it.scheme == "content" }
        scope.launch {
            copying = true
            try {
                if (destination != null && !AppDownloads.registry.isCancelled(pending.id)) {
                    withContext(Dispatchers.IO) {
                        val buffer = ByteArray(32768)
                        var copied = 0L
                        checkNotNull(context.contentResolver.openOutputStream(destination, "w")).use { output ->
                            pending.file.inputStream().use { input ->
                                while (true) {
                                    ensureActive()
                                    if (AppDownloads.registry.isCancelled(pending.id)) throw CancellationException("Dibatalkan.")
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    output.write(buffer, 0, n)
                                    copied += n
                                }
                            }
                        }
                    }
                    val completed = AppDownloads.registry.markCompleted(
                        id = pending.id,
                        fileName = pending.name,
                        mime = pending.mime,
                        bytes = pending.size,
                        uri = destination.toString(),
                    )
                    if (completed) {
                        Toast.makeText(context, "Unduhan tersimpan.", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "Unduhan dibatalkan.", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    AppDownloads.registry.cancel(pending.id)
                }
            } catch (e: CancellationException) {
                AppDownloads.registry.cancel(pending.id)
                throw e
            } catch (e: Exception) {
                val msg = friendlyDownloadError(e)
                AppDownloads.registry.markFailed(pending.id, msg)
                session.error = msg
            } finally {
                copying = false
                AppDownloads.registry.releaseTempFile(pending.id)
                runCatching { pending.file.delete() }
                prepared = null
                if (activeId == pending.id) activeId = null
            }
        }
    }
    DisposableEffect(session) {
        val listener = DownloadListener { url, userAgent, disposition, mime, length ->
            if (!allowed(page.url, true)) return@DownloadListener
            val currentActive = activeId?.let { AppDownloads.registry.find(it) }
            if (currentActive != null && currentActive.status.isActive) return@DownloadListener
            val address = mediaUrl(url)
            val local = localMedia(url)
            val safeMime = mime.orEmpty().ifBlank { "application/octet-stream" }
            val initialName = mediaName(if (local) "" else url, disposition, safeMime)
            if (!MuseVpn.allowed() || (address == null && !local) || length > mediaLimit || url.length > 512 * 1024) {
                val msg = when {
                    !MuseVpn.allowed() -> "Sambungkan VPN untuk mengunduh."
                    length > mediaLimit -> "Ukuran media maksimal 128 MB."
                    url.length > 512 * 1024 -> "Tautan media terlalu panjang untuk disimpan."
                    else -> "Alamat unduhan media tidak diizinkan."
                }
                val rejected = AppDownloads.registry.enqueue(fileName = initialName, mime = safeMime, totalBytes = length)
                AppDownloads.registry.markFailed(rejected.id, msg)
                session.error = msg
                return@DownloadListener
            }
            val record = AppDownloads.registry.enqueue(fileName = initialName, mime = safeMime, totalBytes = length)
            val dlId = record.id
            activeId = dlId
            session.error = ""
            val job = scope.launch {
                var file: File? = null
                var handedOff = false
                val startMs = System.currentTimeMillis()
                var lastEmitMs = 0L
                fun emitProgress(downloaded: Long, total: Long) {
                    val now = System.currentTimeMillis()
                    if (now - lastEmitMs >= 200L || downloaded == 0L || (total >= 0L && downloaded >= total)) {
                        lastEmitMs = now
                        AppDownloads.registry.updateProgress(dlId, downloaded, total, now - startMs)
                    }
                }
                try {
                    val cached = withContext(Dispatchers.IO) { createOwnedTempFile(context.cacheDir, dlId) }
                    file = cached
                    AppDownloads.registry.claimTempFile(dlId, cached)
                    if (!AppDownloads.registry.markDownloading(dlId, length, initialName, safeMime)) {
                        return@launch
                    }
                    val (header, type) = cached.outputStream().use { output ->
                        if (address == null) {
                            disposition to media.copy(url, output, onProgress = ::emitProgress)
                        } else {
                            val cookies = if (profilesAvailable()) WebViewCompat.getProfile(page).cookieManager
                                else CookieManager.getInstance()
                            copyMediaUrl(
                                url = address,
                                userAgent = userAgent,
                                cookies = cookies,
                                output = output,
                                onConnection = { AppDownloads.registry.attachConnection(dlId, it) },
                                onProgress = ::emitProgress,
                            )
                        }
                    }
                    ensureActive()
                    if (AppDownloads.registry.isCancelled(dlId)) return@launch
                    val content = type.substringBefore(';').ifBlank { mime.orEmpty() }.ifBlank { "application/octet-stream" }
                    val name = mediaName(if (local) "" else url, header ?: disposition, content)
                    val actualSize = cached.length().coerceAtLeast(0L)
                    AppDownloads.registry.updateProgress(dlId, actualSize, actualSize, System.currentTimeMillis() - startMs, name, content)
                    prepared = PreparedDownload(dlId, cached, name, content, actualSize)
                    picker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        this.type = content
                        putExtra(Intent.EXTRA_TITLE, name)
                        putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                        putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                            DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download"))
                    })
                    handedOff = true
                    file = null
                } catch (_: CancellationException) {
                    AppDownloads.registry.cancel(dlId)
                } catch (e: Exception) {
                    val msg = friendlyDownloadError(e)
                    AppDownloads.registry.markFailed(dlId, msg)
                    session.error = msg
                } finally {
                    if (!handedOff) {
                        AppDownloads.registry.releaseTempFile(dlId)
                        file?.let { runCatching { it.delete() } }
                        if (prepared?.id == dlId) prepared = null
                        if (activeId == dlId) activeId = null
                    }
                }
            }
            AppDownloads.registry.attachJob(dlId, job)
        }
        page.setDownloadListener(listener)
        session.downloadLink = { url, userAgent ->
            if (mediaUrl(url) != null || localMedia(url)) {
                listener.onDownloadStart(url, userAgent, null, null, -1)
                true
            } else false
        }
        onDispose {
            session.downloadLink = null
            if (!copying) {
                activeId?.let { AppDownloads.registry.cancel(it) }
                prepared?.let { pending ->
                    AppDownloads.registry.releaseTempFile(pending.id)
                    runCatching { pending.file.delete() }
                    prepared = null
                }
            }
        }
    }
    val current = activeId?.let { id -> allDownloads.find { it.id == id && it.status.isActive } }
    return current
}

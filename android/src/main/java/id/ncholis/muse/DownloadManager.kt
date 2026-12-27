package id.ncholis.muse

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal const val DOWNLOAD_HISTORY_LIMIT = 50
internal const val DOWNLOAD_STALE_TEMP_MS = 60 * 60 * 1000L
private const val DOWNLOAD_DIR_NAME = "muse-downloads"
private val ownedPartPattern = Regex("^dl-[A-Za-z0-9-]+\\.part$")
private val legacyMediaTempPattern = Regex("^muse-media-.*\\.tmp$")
private val downloadTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC)

internal enum class DownloadStatus(val label: String) {
    QUEUED("Antre"),
    DOWNLOADING("Mengunduh"),
    COMPLETED("Selesai"),
    FAILED("Gagal"),
    CANCELLED("Dibatalkan");

    val isTerminal: Boolean get() = this == COMPLETED || this == FAILED || this == CANCELLED
    val isActive: Boolean get() = !isTerminal
}

internal data class DownloadRecord(
    val id: String,
    val fileName: String,
    val mime: String = "application/octet-stream",
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = -1L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long? = null,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = createdAtMs,
    val error: String = "",
    /** Saved SAF `content://` URI only after COMPLETED; raw download URLs are never persisted. */
    val uri: String = "",
)

internal data class CleanupResult(
    val deletedCount: Int,
    val deletedBytes: Long,
    val skippedActive: Int,
    val failedCount: Int,
)

internal fun computeProgressPercent(downloaded: Long, total: Long): Int? {
    if (total < 0L) return null
    if (total == 0L) return if (downloaded == 0L) 100 else null
    val safeDownloaded = downloaded.coerceAtLeast(0L)
    return ((safeDownloaded.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100)
}

internal fun computeSpeedAndEta(downloaded: Long, total: Long, elapsedMs: Long): Pair<Long, Long?> {
    if (elapsedMs < 250L || downloaded <= 0L) return 0L to null
    val speed = ((downloaded.toDouble() * 1000.0) / elapsedMs.toDouble()).toLong().coerceAtLeast(0L)
    if (speed <= 0L || total <= downloaded) return speed to null
    val remaining = total - downloaded
    val eta = ((remaining + speed - 1L) / speed).coerceAtLeast(0L)
    return speed to eta
}

internal fun formatBytes(bytes: Long): String {
    if (bytes < 0L) return "—"
    if (bytes < 1024L) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB")
    var value = bytes.toDouble() / 1024.0
    var idx = 0
    while (value >= 1024.0 && idx < units.lastIndex) {
        value /= 1024.0
        idx++
    }
    return if (value >= 10.0) String.format(Locale.US, "%.0f %s", value, units[idx])
    else String.format(Locale.US, "%.1f %s", value, units[idx])
}

internal fun formatEta(seconds: Long?): String {
    if (seconds == null || seconds < 0L) return ""
    if (seconds < 60L) return "${seconds} dtk"
    val mins = seconds / 60L
    val remSec = seconds % 60L
    return if (remSec == 0L) "${mins} mnt" else "${mins} mnt ${remSec} dtk"
}

internal fun formatDownloadTime(ms: Long): String =
    if (ms <= 0L) "" else "${downloadTimeFormatter.format(Instant.ofEpochMilli(ms))} UTC"

internal fun friendlyDownloadError(error: Throwable): String = when (error) {
    is SocketTimeoutException -> "Koneksi melampaui batas waktu. Coba unduh lagi."
    is UnknownHostException -> "Server tidak terjangkau. Periksa koneksi internet atau VPN."
    is EOFException -> "Koneksi terputus sebelum file selesai diunduh."
    is IllegalArgumentException, is IllegalStateException ->
        error.message?.takeIf { it.isNotBlank() && it.length <= 160 }
            ?: "Gagal mengunduh media. Coba lagi."
    is IOException -> "Koneksi atau penyimpanan bermasalah. Coba unduh lagi."
    else -> "Gagal mengunduh media. Periksa koneksi dan ruang penyimpanan."
}

internal fun ownedDownloadsDir(cacheDir: File): File = File(cacheDir, DOWNLOAD_DIR_NAME)

internal fun createOwnedTempFile(cacheDir: File, id: String): File {
    val safeId = id.replace(Regex("[^A-Za-z0-9-]"), "").ifBlank { UUID.randomUUID().toString() }
    val dir = ownedDownloadsDir(cacheDir).apply { mkdirs() }
    val target = File(dir, "dl-$safeId.part")
    val canonicalDir = dir.canonicalPath + File.separator
    require(target.canonicalPath.startsWith(canonicalDir)) { "Lokasi file sementara tidak valid." }
    target.createNewFile()
    return target
}

/**
 * Cleans ONLY strictly stale temp files owned by Muse downloads:
 * - `cacheDir/muse-downloads/dl-*.part`
 * - legacy `cacheDir/muse-media-*.tmp`
 * Active/claimed files and unrelated `.tmp` files are never deleted.
 */
internal fun cleanupStaleTempFiles(
    cacheDir: File,
    activePaths: Set<String>,
    nowMs: Long = System.currentTimeMillis(),
    staleAfterMs: Long = DOWNLOAD_STALE_TEMP_MS,
): CleanupResult {
    val cutoff = nowMs - staleAfterMs
    val normalizedActive = activePaths.mapNotNull { runCatching { File(it).canonicalPath }.getOrNull() }.toSet()
    var deletedCount = 0
    var deletedBytes = 0L
    var skippedActive = 0
    var failedCount = 0

    fun sweep(dir: File, pattern: Regex) {
        if (!dir.exists() || !dir.isDirectory) return
        val canonicalDir = runCatching { dir.canonicalPath + File.separator }.getOrNull() ?: return
        dir.listFiles()?.forEach { candidate ->
            if (!candidate.isFile || !pattern.matches(candidate.name)) return@forEach
            val canonical = runCatching { candidate.canonicalPath }.getOrNull() ?: return@forEach
            if (!canonical.startsWith(canonicalDir)) return@forEach
            if (canonical in normalizedActive) {
                skippedActive++
                return@forEach
            }
            if (candidate.lastModified() >= cutoff) return@forEach
            val size = candidate.length().coerceAtLeast(0L)
            if (runCatching { candidate.delete() }.getOrDefault(false)) {
                deletedCount++
                deletedBytes += size
            } else {
                failedCount++
            }
        }
    }

    sweep(ownedDownloadsDir(cacheDir), ownedPartPattern)
    sweep(cacheDir, legacyMediaTempPattern)
    return CleanupResult(deletedCount, deletedBytes, skippedActive, failedCount)
}

internal fun encodeDownloadHistory(records: List<DownloadRecord>): String {
    val array = JSONArray()
    records.filter { it.status.isTerminal }.take(DOWNLOAD_HISTORY_LIMIT).forEach { r ->
        array.put(
            JSONObject()
                .put("id", r.id)
                .put("fileName", r.fileName)
                .put("mime", r.mime)
                .put("bytesDownloaded", r.bytesDownloaded)
                .put("totalBytes", r.totalBytes)
                .put("status", r.status.name)
                .put("createdAtMs", r.createdAtMs)
                .put("updatedAtMs", r.updatedAtMs)
                .put("error", r.error)
                .put("uri", if (r.status == DownloadStatus.COMPLETED) r.uri else ""),
        )
    }
    return array.toString()
}

internal fun decodeDownloadHistory(raw: String?): List<DownloadRecord> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        buildList {
            for (i in 0 until minOf(array.length(), DOWNLOAD_HISTORY_LIMIT)) {
                val obj = array.optJSONObject(i) ?: continue
                val status = runCatching { DownloadStatus.valueOf(obj.optString("status")) }.getOrNull()
                    ?: continue
                if (!status.isTerminal) continue
                val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                val fileName = obj.optString("fileName").ifBlank { "Unduhan Muse" }
                add(
                    DownloadRecord(
                        id = id,
                        fileName = fileName,
                        mime = obj.optString("mime").ifBlank { "application/octet-stream" },
                        bytesDownloaded = obj.optLong("bytesDownloaded", 0L).coerceAtLeast(0L),
                        totalBytes = obj.optLong("totalBytes", -1L),
                        status = status,
                        createdAtMs = obj.optLong("createdAtMs", 0L),
                        updatedAtMs = obj.optLong("updatedAtMs", 0L),
                        error = obj.optString("error"),
                        uri = if (status == DownloadStatus.COMPLETED) obj.optString("uri") else "",
                    ),
                )
            }
        }
    }.getOrDefault(emptyList())
}

/**
 * Pure JVM thread-safe registry coordinating download state, cancellation, and temp-file ownership.
 * Guards against races between cancel, completion, and cleanup.
 */
internal class DownloadRegistry(
    private val maxHistory: Int = DOWNLOAD_HISTORY_LIMIT,
    private val nowProvider: () -> Long = System::currentTimeMillis,
    private val onPersist: (List<DownloadRecord>) -> Unit = {},
) {
    private val lock = Any()
    private val records = LinkedHashMap<String, DownloadRecord>()
    private val activeTempPaths = HashSet<String>()
    private val tempOwnerById = HashMap<String, String>()
    private val activeJobs = HashMap<String, Job>()
    private val activeConnections = HashMap<String, HttpsURLConnection>()
    private val _state = MutableStateFlow<List<DownloadRecord>>(emptyList())

    val state: StateFlow<List<DownloadRecord>> = _state.asStateFlow()

    fun loadHistory(history: List<DownloadRecord>) {
        synchronized(lock) {
            records.clear()
            history.filter { it.status.isTerminal }.take(maxHistory).forEach { records[it.id] = it }
            emitLocked()
        }
    }

    fun snapshot(): List<DownloadRecord> = synchronized(lock) { sortedLocked() }

    fun find(id: String): DownloadRecord? = synchronized(lock) { records[id] }

    fun activeTempPaths(): Set<String> = synchronized(lock) { activeTempPaths.toSet() }

    fun enqueue(id: String = UUID.randomUUID().toString(), fileName: String, mime: String = "application/octet-stream", totalBytes: Long = -1L): DownloadRecord {
        val now = nowProvider()
        val record = DownloadRecord(
            id = id,
            fileName = fileName.ifBlank { "Unduhan Muse" },
            mime = mime.ifBlank { "application/octet-stream" },
            totalBytes = totalBytes,
            status = DownloadStatus.QUEUED,
            createdAtMs = now,
            updatedAtMs = now,
        )
        synchronized(lock) {
            records[id] = record
            emitLocked()
        }
        return record
    }

    fun claimTempFile(id: String, file: File) {
        val canonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        synchronized(lock) {
            tempOwnerById[id]?.let { activeTempPaths.remove(it) }
            tempOwnerById[id] = canonical
            activeTempPaths.add(canonical)
        }
    }

    fun releaseTempFile(id: String): String? = synchronized(lock) {
        val removed = tempOwnerById.remove(id)
        if (removed != null) activeTempPaths.remove(removed)
        removed
    }

    fun attachJob(id: String, job: Job) {
        val shouldCancel = synchronized(lock) {
            val current = records[id]
            if (current == null || current.status == DownloadStatus.CANCELLED) true
            else {
                activeJobs[id] = job
                false
            }
        }
        if (shouldCancel) job.cancel()
    }

    fun attachConnection(id: String, connection: HttpsURLConnection?) {
        val shouldDisconnect = synchronized(lock) {
            val current = records[id]
            if (connection == null) {
                activeConnections.remove(id)
                false
            } else if (current == null || current.status == DownloadStatus.CANCELLED) {
                true
            } else {
                activeConnections[id] = connection
                false
            }
        }
        if (shouldDisconnect) runCatching { connection?.disconnect() }
    }

    fun markDownloading(id: String, totalBytes: Long = -1L, fileName: String? = null, mime: String? = null): Boolean {
        synchronized(lock) {
            val current = records[id] ?: return false
            if (current.status.isTerminal) return false
            records[id] = current.copy(
                fileName = fileName?.takeIf { it.isNotBlank() } ?: current.fileName,
                mime = mime?.takeIf { it.isNotBlank() } ?: current.mime,
                totalBytes = if (totalBytes >= 0L) totalBytes else current.totalBytes,
                status = DownloadStatus.DOWNLOADING,
                updatedAtMs = nowProvider(),
                error = "",
            )
            emitLocked()
            return true
        }
    }

    fun updateProgress(
        id: String,
        bytesDownloaded: Long,
        totalBytes: Long,
        elapsedMs: Long,
        fileName: String? = null,
        mime: String? = null,
    ): Boolean {
        synchronized(lock) {
            val current = records[id] ?: return false
            if (current.status.isTerminal) return false
            val resolvedTotal = if (totalBytes >= 0L) totalBytes else current.totalBytes
            val (speed, eta) = computeSpeedAndEta(bytesDownloaded, resolvedTotal, elapsedMs)
            records[id] = current.copy(
                fileName = fileName?.takeIf { it.isNotBlank() } ?: current.fileName,
                mime = mime?.takeIf { it.isNotBlank() } ?: current.mime,
                bytesDownloaded = bytesDownloaded.coerceAtLeast(0L),
                totalBytes = resolvedTotal,
                speedBytesPerSec = speed,
                etaSeconds = eta,
                status = DownloadStatus.DOWNLOADING,
                updatedAtMs = nowProvider(),
            )
            emitLocked()
            return true
        }
    }

    fun markCompleted(id: String, fileName: String, mime: String, bytes: Long, uri: String): Boolean {
        val persisted: List<DownloadRecord>
        synchronized(lock) {
            val current = records[id] ?: return false
            if (current.status.isTerminal) return false
            val safeBytes = bytes.coerceAtLeast(0L)
            records[id] = current.copy(
                fileName = fileName.ifBlank { current.fileName },
                mime = mime.ifBlank { current.mime },
                bytesDownloaded = safeBytes,
                totalBytes = safeBytes,
                speedBytesPerSec = 0L,
                etaSeconds = 0L,
                status = DownloadStatus.COMPLETED,
                updatedAtMs = nowProvider(),
                error = "",
                uri = uri,
            )
            activeJobs.remove(id)
            activeConnections.remove(id)
            pruneLocked()
            persisted = sortedLocked()
            emitLocked()
        }
        onPersist(persisted)
        return true
    }

    fun markFailed(id: String, errorMessage: String): Boolean {
        val persisted: List<DownloadRecord>
        synchronized(lock) {
            val current = records[id] ?: return false
            if (current.status.isTerminal) return false
            records[id] = current.copy(
                speedBytesPerSec = 0L,
                etaSeconds = null,
                status = DownloadStatus.FAILED,
                updatedAtMs = nowProvider(),
                error = errorMessage.ifBlank { "Gagal mengunduh media." },
                uri = "",
            )
            activeJobs.remove(id)
            activeConnections.remove(id)
            pruneLocked()
            persisted = sortedLocked()
            emitLocked()
        }
        onPersist(persisted)
        return true
    }

    /**
     * Atomically cancels an active download. Returns false if it already completed/failed/cancelled.
     * Disconnects any live HTTPS connection before cancelling the coroutine job.
     */
    fun cancel(id: String): Boolean {
        val job: Job?
        val conn: HttpsURLConnection?
        val persisted: List<DownloadRecord>
        synchronized(lock) {
            val current = records[id] ?: return false
            if (current.status.isTerminal) return false
            records[id] = current.copy(
                speedBytesPerSec = 0L,
                etaSeconds = null,
                status = DownloadStatus.CANCELLED,
                updatedAtMs = nowProvider(),
                error = "",
                uri = "",
            )
            job = activeJobs.remove(id)
            conn = activeConnections.remove(id)
            pruneLocked()
            persisted = sortedLocked()
            emitLocked()
        }
        runCatching { conn?.disconnect() }
        job?.cancel(CancellationException("Dibatalkan oleh pengguna."))
        onPersist(persisted)
        return true
    }

    fun removeHistory(id: String): Boolean {
        val persisted: List<DownloadRecord>
        synchronized(lock) {
            val current = records[id] ?: return false
            if (current.status.isActive) return false
            records.remove(id)
            persisted = sortedLocked()
            emitLocked()
        }
        onPersist(persisted)
        return true
    }

    fun clearTerminalHistory() {
        val persisted: List<DownloadRecord>
        synchronized(lock) {
            val toRemove = records.values.filter { it.status.isTerminal }.map { it.id }
            toRemove.forEach { records.remove(it) }
            persisted = sortedLocked()
            emitLocked()
        }
        onPersist(persisted)
    }

    fun isCancelled(id: String): Boolean = synchronized(lock) { records[id]?.status == DownloadStatus.CANCELLED }

    private fun pruneLocked() {
        val terminal = records.values.filter { it.status.isTerminal }.sortedByDescending { it.updatedAtMs }
        terminal.drop(maxHistory).forEach { records.remove(it.id) }
    }

    private fun sortedLocked(): List<DownloadRecord> =
        records.values.sortedWith(compareByDescending<DownloadRecord> { it.status.isActive }.thenByDescending { it.updatedAtMs })

    private fun emitLocked() {
        _state.value = sortedLocked()
    }
}

internal object AppDownloads {
    @Volatile private var prefsRef: SharedPreferences? = null
    private val cleanupExecutor = Executors.newSingleThreadExecutor()

    val registry = DownloadRegistry(onPersist = { list ->
        prefsRef?.edit()?.putString("history", encodeDownloadHistory(list))?.apply()
    })

    fun init(context: Context) {
        if (prefsRef == null) {
            val prefs = context.applicationContext.getSharedPreferences("downloads", Context.MODE_PRIVATE)
            prefsRef = prefs
            registry.loadHistory(decodeDownloadHistory(prefs.getString("history", null)))
        }
        val cacheDir = context.applicationContext.cacheDir
        cleanupExecutor.execute {
            runCatching { cleanupStaleTempFiles(cacheDir, registry.activeTempPaths()) }
        }
    }
}

private fun openDownloadFile(context: Context, record: DownloadRecord) {
    val uri = runCatching { Uri.parse(record.uri) }.getOrNull()
    if (uri == null || uri.scheme != "content") {
        Toast.makeText(context, "Lokasi file tidak tersedia.", Toast.LENGTH_SHORT).show()
        return
    }
    try {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, record.mime.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "Tidak ada aplikasi untuk membuka file ini.", Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, "Akses ke file sudah berakhir atau dipindahkan.", Toast.LENGTH_SHORT).show()
    }
}

private fun shareDownloadFile(context: Context, record: DownloadRecord) {
    val uri = runCatching { Uri.parse(record.uri) }.getOrNull()
    if (uri == null || uri.scheme != "content") {
        Toast.makeText(context, "Lokasi file tidak tersedia.", Toast.LENGTH_SHORT).show()
        return
    }
    try {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = record.mime.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_SUBJECT, record.fileName)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(record.fileName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Bagikan unduhan"))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "Tidak ada aplikasi untuk membagikan file.", Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, "Akses ke file sudah berakhir atau dipindahkan.", Toast.LENGTH_SHORT).show()
    }
}

internal fun downloadProgressLine(record: DownloadRecord): String {
    val downloadedText = formatBytes(record.bytesDownloaded)
    val pct = computeProgressPercent(record.bytesDownloaded, record.totalBytes)
    val parts = mutableListOf<String>()
    if (record.totalBytes >= 0L) {
        parts += "$downloadedText / ${formatBytes(record.totalBytes)}"
        if (pct != null) parts += "$pct%"
    } else if (record.bytesDownloaded > 0L) {
        parts += downloadedText
    }
    if (record.status == DownloadStatus.DOWNLOADING && record.speedBytesPerSec > 0L) {
        parts += "${formatBytes(record.speedBytesPerSec)}/dtk"
        val eta = formatEta(record.etaSeconds)
        if (eta.isNotEmpty()) parts += "sisa $eta"
    }
    return parts.joinToString(" · ").ifBlank { record.status.label }
}

@Composable
internal fun DownloadsSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(context) { AppDownloads.init(context) }
    val items by AppDownloads.registry.state.collectAsState()
    var cleaning by remember { mutableStateOf(false) }

    Text(
        "Riwayat unduhan media dan file dari Muse. Menghapus entri tidak menghapus file yang sudah tersimpan.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = {
                cleaning = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        cleanupStaleTempFiles(context.cacheDir, AppDownloads.registry.activeTempPaths())
                    }
                    cleaning = false
                    val msg = if (result.deletedCount > 0) {
                        "Dibersihkan ${result.deletedCount} file sementara (${formatBytes(result.deletedBytes)})."
                    } else {
                        "Tidak ada file sementara kedaluwarsa."
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            },
            enabled = !cleaning,
        ) { Text(if (cleaning) "Membersihkan…" else "Bersihkan sementara") }
        if (items.any { it.status.isTerminal }) {
            TextButton({ AppDownloads.registry.clearTerminalHistory() }) { Text("Bersihkan riwayat") }
        }
    }
    if (items.isEmpty()) {
        Text(
            "Belum ada riwayat unduhan.",
            Modifier.padding(vertical = 6.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { record ->
            Surface(
                Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            record.fileName,
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            record.status.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = when (record.status) {
                                DownloadStatus.FAILED -> MaterialTheme.colorScheme.error
                                DownloadStatus.COMPLETED -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    val detail = when (record.status) {
                        DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING -> downloadProgressLine(record)
                        else -> listOfNotNull(
                            formatBytes(record.bytesDownloaded).takeIf { record.bytesDownloaded > 0L || record.totalBytes == 0L },
                            formatDownloadTime(record.updatedAtMs).takeIf { it.isNotEmpty() },
                        ).joinToString(" · ")
                    }
                    if (detail.isNotEmpty()) {
                        Text(
                            detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    if (record.status.isActive) {
                        val pct = computeProgressPercent(record.bytesDownloaded, record.totalBytes)
                        if (pct != null) {
                            LinearProgressIndicator(
                                progress = { pct / 100f },
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            )
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 2.dp))
                        }
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            TextButton({ AppDownloads.registry.cancel(record.id) }) { Text("Batal") }
                        }
                    } else {
                        if (record.error.isNotEmpty()) {
                            Text(record.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (record.status == DownloadStatus.COMPLETED && record.uri.isNotEmpty()) {
                                TextButton({ openDownloadFile(context, record) }) { Text("Buka") }
                                TextButton({ shareDownloadFile(context, record) }) { Text("Bagikan") }
                            }
                            TextButton({ AppDownloads.registry.removeHistory(record.id) }) { Text("Hapus") }
                        }
                    }
                }
            }
        }
    }
}

package id.ncholis.muse

import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Debug
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val diagTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC)

private val urlPattern = Regex("https?://\\S+", RegexOption.IGNORE_CASE)
private val emailPattern = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
private val ipv4Pattern = Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b")
private val bearerPattern = Regex("(?i)\\bBearer\\s+[A-Za-z0-9._\\-+/=]+")
private val secretPairPattern = Regex(
    "(?i)\\b(cookie|set-cookie|token|access_token|refresh_token|session|sessionid|authorization|password|passphrase|sandi|secret|api[-_]?key|private[-_]?key|preshared[-_]?key|x-api-key)\\s*[:=]\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s,;]+)",
)
private val longTokenPattern = Regex("\\b[A-Za-z0-9_\\-=.+/]{40,}\\b")

/** Exact, leak-free counter of live `Session` WebView instances (stores Long IDs only). */
internal object SessionTracker {
    private val next = AtomicLong(1L)
    private val active = HashSet<Long>()

    fun register(): Long {
        val id = next.getAndIncrement()
        synchronized(active) { active.add(id) }
        return id
    }

    fun unregister(id: Long) {
        synchronized(active) { active.remove(id) }
    }

    fun activeCount(): Int = synchronized(active) { active.size }
}

internal enum class HealthLevel(val label: String) {
    OK("Sehat"),
    WARN("Perhatian"),
    INFO("Info"),
    UNAVAILABLE("Tidak tersedia"),
}

internal data class DiagnosticRow(val label: String, val value: String)

internal data class DiagnosticCategory(
    val id: String,
    val title: String,
    val level: HealthLevel,
    val summary: String,
    val rows: List<DiagnosticRow>,
)

internal data class TempStats(
    val ownedCount: Int,
    val ownedBytes: Long,
    val legacyCount: Int,
    val legacyBytes: Long,
)

internal data class DiagnosticsSnapshot(
    val capturedAtMs: Long,
    // 1. Application Health
    val appVersion: String,
    val versionCode: Long,
    val androidRelease: String,
    val sdkInt: Int,
    val deviceLabel: String,
    val webViewPackage: String,
    val webViewVersion: String,
    val supportsMultiProfile: Boolean,
    val supportsWebMessageListener: Boolean,
    val supportsDocumentStartScript: Boolean,
    val workspacePrefsOk: Boolean,
    val workspacePrefsKeyCount: Int,
    val downloadsPrefsOk: Boolean,
    val downloadsPrefsKeyCount: Int,
    val storageFreeBytes: Long?,
    val storageTotalBytes: Long?,
    val downloadManagerReady: Boolean,
    // 2. Account & Session Health (counts only; never cookies/tokens/names)
    val accountCount: Int,
    val hasDefaultAccount: Boolean,
    val namedAccountCount: Int,
    val profileStoreCount: Int?,
    val removedProfilesPendingCount: Int,
    // 3. Resource Monitoring (actual measurements only)
    val appHeapUsedBytes: Long,
    val appHeapMaxBytes: Long,
    val nativeHeapBytes: Long?,
    val deviceAvailRamBytes: Long?,
    val deviceTotalRamBytes: Long?,
    val deviceLowMemory: Boolean?,
    val activeWebViews: Int,
    val totalCacheBytes: Long?,
    val downloadTempCacheBytes: Long?,
    val shareCacheBytes: Long?,
    // 4. Network & VPN (no IPs/SSID/endpoints/keys)
    val hasActiveConnection: Boolean,
    val transportLabel: String,
    val vpnActive: Boolean,
    val vpnBusy: Boolean,
    val vpnBlocked: Boolean,
    val vpnLabel: String,
    // 5. Download Health
    val downloadsActive: Int,
    val downloadsCompleted: Int,
    val downloadsFailed: Int,
    val downloadsCancelled: Int,
    val tempStats: TempStats,
    // 6. Task Scheduler Health (counts only; never titles/prompts/errors)
    val tasksScheduledActive: Int = 0,
    val tasksScheduledPaused: Int = 0,
    val tasksSyncActive: Int = 0,
    val tasksSyncQueued: Int = 0,
    val tasksSyncPaused: Int = 0,
    val tasksSyncFailed: Int = 0,
)

/** Defense-in-depth redaction for any generated diagnostic text. */
internal fun redactSensitive(raw: String): String = raw
    .replace(urlPattern, "[url-disamarkan]")
    .replace(bearerPattern, "Bearer [disamarkan]")
    .replace(secretPairPattern) { match -> "${match.groupValues[1]}=[disamarkan]" }
    .replace(emailPattern, "[email-disamarkan]")
    .replace(ipv4Pattern, "[ip-disamarkan]")
    .replace(longTokenPattern, "[disamarkan]")

internal fun profileRecoveryStatus(supportsMultiProfile: Boolean, removedPendingCount: Int): Pair<HealthLevel, String> = when {
    !supportsMultiProfile -> HealthLevel.WARN to "Multi-profil tidak didukung WebView"
    removedPendingCount > 0 -> HealthLevel.WARN to "$removedPendingCount profil menunggu restart/pemulihan"
    else -> HealthLevel.OK to "Bersih (tidak ada antrean)"
}

internal fun buildDiagnosticCategories(snap: DiagnosticsSnapshot): List<DiagnosticCategory> {
    val webViewLevel = if (snap.supportsMultiProfile && snap.webViewVersion.isNotBlank()) HealthLevel.OK else HealthLevel.WARN
    val storageLevel = when {
        !snap.workspacePrefsOk || !snap.downloadsPrefsOk -> HealthLevel.WARN
        snap.storageFreeBytes != null && snap.storageFreeBytes < 200L * 1024L * 1024L -> HealthLevel.WARN
        else -> HealthLevel.OK
    }
    val appLevel = if (webViewLevel == HealthLevel.OK && storageLevel == HealthLevel.OK) HealthLevel.OK else HealthLevel.WARN
    val appCat = DiagnosticCategory(
        id = "app",
        title = "Aplikasi & WebView",
        level = appLevel,
        summary = "v${snap.appVersion} (${snap.versionCode}) · WebView ${snap.webViewVersion.ifBlank { "tidak diketahui" }}",
        rows = listOf(
            DiagnosticRow("Versi aplikasi", "${snap.appVersion} (code ${snap.versionCode})"),
            DiagnosticRow("Android", "${snap.androidRelease} (API ${snap.sdkInt})"),
            DiagnosticRow("Perangkat", snap.deviceLabel.ifBlank { "Tidak diketahui" }),
            DiagnosticRow("WebView", "${snap.webViewPackage.ifBlank { "—" }} ${snap.webViewVersion.ifBlank { "(tidak terbaca)" }}"),
            DiagnosticRow("MULTI_PROFILE", if (snap.supportsMultiProfile) "Didukung" else "Tidak didukung"),
            DiagnosticRow("WEB_MESSAGE_LISTENER", if (snap.supportsWebMessageListener) "Didukung" else "Tidak didukung"),
            DiagnosticRow("DOCUMENT_START_SCRIPT", if (snap.supportsDocumentStartScript) "Didukung" else "Tidak didukung"),
            DiagnosticRow("Layanan Unduhan", if (snap.downloadManagerReady) "Siap" else "Belum diinisialisasi"),
            DiagnosticRow("Layanan VPN", snap.vpnLabel),
            DiagnosticRow("Preferences workspace", if (snap.workspacePrefsOk) "Terbaca (${snap.workspacePrefsKeyCount} kunci)" else "Gagal dibaca"),
            DiagnosticRow("Preferences unduhan", if (snap.downloadsPrefsOk) "Terbaca (${snap.downloadsPrefsKeyCount} kunci)" else "Gagal dibaca"),
            DiagnosticRow(
                "Ruang penyimpanan",
                if (snap.storageFreeBytes != null && snap.storageTotalBytes != null) {
                    "${formatBytes(snap.storageFreeBytes)} bebas / ${formatBytes(snap.storageTotalBytes)}"
                } else {
                    "Tidak tersedia"
                },
            ),
        ),
    )

    val (recoveryLevel, recoveryText) = profileRecoveryStatus(snap.supportsMultiProfile, snap.removedProfilesPendingCount)
    val accCat = DiagnosticCategory(
        id = "accounts",
        title = "Akun & Sesi",
        level = recoveryLevel,
        summary = "${snap.accountCount} akun · antrean removed-profiles: ${snap.removedProfilesPendingCount}",
        rows = listOf(
            DiagnosticRow("Jumlah akun", snap.accountCount.toString()),
            DiagnosticRow("Profil default", if (snap.hasDefaultAccount) "Terdaftar" else "Tidak ada"),
            DiagnosticRow("Profil bernama", snap.namedAccountCount.toString()),
            DiagnosticRow("Jumlah profil WebView", snap.profileStoreCount?.toString() ?: "Tidak tersedia"),
            DiagnosticRow("Antrean removed-profiles", snap.removedProfilesPendingCount.toString()),
            DiagnosticRow("Status pemulihan profil", recoveryText),
            DiagnosticRow("Privasi", "Cookie dan token sesi tidak dibaca atau ditampilkan"),
        ),
    )

    val ramLevel = when {
        snap.deviceLowMemory == true -> HealthLevel.WARN
        snap.appHeapMaxBytes > 0L && (snap.appHeapUsedBytes.toDouble() / snap.appHeapMaxBytes.toDouble()) > 0.85 -> HealthLevel.WARN
        else -> HealthLevel.OK
    }
    val ramSummary = buildString {
        append("Heap ${formatBytes(snap.appHeapUsedBytes)} / ${formatBytes(snap.appHeapMaxBytes)}")
        append(" · ${snap.activeWebViews} WebView aktif")
    }
    val resCat = DiagnosticCategory(
        id = "resources",
        title = "Resource & RAM",
        level = ramLevel,
        summary = ramSummary,
        rows = listOf(
            DiagnosticRow("Heap JVM aplikasi", "${formatBytes(snap.appHeapUsedBytes)} / ${formatBytes(snap.appHeapMaxBytes)}"),
            DiagnosticRow("Native heap aplikasi", snap.nativeHeapBytes?.let(::formatBytes) ?: "Tidak tersedia"),
            DiagnosticRow(
                "RAM perangkat",
                if (snap.deviceAvailRamBytes != null && snap.deviceTotalRamBytes != null) {
                    "${formatBytes(snap.deviceAvailRamBytes)} bebas / ${formatBytes(snap.deviceTotalRamBytes)}"
                } else {
                    "Tidak tersedia"
                },
            ),
            DiagnosticRow(
                "Status memori rendah",
                when (snap.deviceLowMemory) {
                    true -> "Ya (tekanan memori)"
                    false -> "Tidak"
                    null -> "Tidak tersedia"
                },
            ),
            DiagnosticRow("WebView aktif", snap.activeWebViews.toString()),
            DiagnosticRow("Cache total aplikasi", snap.totalCacheBytes?.let(::formatBytes) ?: "Tidak tersedia"),
            DiagnosticRow("Cache unduhan sementara", snap.downloadTempCacheBytes?.let(::formatBytes) ?: "Tidak tersedia"),
            DiagnosticRow("Cache berbagi (Share Sheet)", snap.shareCacheBytes?.let(::formatBytes) ?: "Tidak tersedia"),
        ),
    )

    val netLevel = when {
        snap.vpnBlocked -> HealthLevel.WARN
        !snap.hasActiveConnection -> HealthLevel.WARN
        else -> HealthLevel.OK
    }
    val netCat = DiagnosticCategory(
        id = "network",
        title = "Jaringan & VPN",
        level = netLevel,
        summary = "${snap.transportLabel} · ${snap.vpnLabel}",
        rows = listOf(
            DiagnosticRow("Konektivitas", if (snap.hasActiveConnection) "Terhubung" else "Tidak terhubung"),
            DiagnosticRow("Jenis koneksi", snap.transportLabel),
            DiagnosticRow("Status VPN", snap.vpnLabel),
            DiagnosticRow("VPN aktif", if (snap.vpnActive) "Ya" else "Tidak"),
            DiagnosticRow("VPN memeriksa", if (snap.vpnBusy) "Ya" else "Tidak"),
            DiagnosticRow("Akses diblokir VPN", if (snap.vpnBlocked) "Ya" else "Tidak"),
            DiagnosticRow("Privasi jaringan", "Alamat IP, SSID, dan endpoint VPN tidak disertakan"),
        ),
    )

    val dlLevel = if (snap.downloadsFailed > 0 || snap.tempStats.legacyCount > 0) HealthLevel.WARN else HealthLevel.OK
    val dlCat = DiagnosticCategory(
        id = "downloads",
        title = "Unduhan",
        level = dlLevel,
        summary = "${snap.downloadsActive} aktif · ${snap.downloadsCompleted} selesai · ${snap.downloadsFailed} gagal",
        rows = listOf(
            DiagnosticRow("Unduhan aktif", snap.downloadsActive.toString()),
            DiagnosticRow("Selesai", snap.downloadsCompleted.toString()),
            DiagnosticRow("Gagal", snap.downloadsFailed.toString()),
            DiagnosticRow("Dibatalkan", snap.downloadsCancelled.toString()),
            DiagnosticRow(
                "File sementara milik unduhan",
                "${snap.tempStats.ownedCount} file (${formatBytes(snap.tempStats.ownedBytes)})",
            ),
            DiagnosticRow(
                "File sementara legacy",
                "${snap.tempStats.legacyCount} file (${formatBytes(snap.tempStats.legacyBytes)})",
            ),
        ),
    )

    val taskLevel = if (snap.tasksSyncFailed > 0) HealthLevel.WARN else HealthLevel.OK
    val taskCat = DiagnosticCategory(
        id = "tasks",
        title = "Tugas & Penjadwal",
        level = taskLevel,
        summary = "${snap.tasksScheduledActive} aktif · ${snap.tasksSyncQueued + snap.tasksSyncActive} antre · ${snap.tasksSyncFailed} gagal",
        rows = listOf(
            DiagnosticRow("Tugas terjadwal aktif", snap.tasksScheduledActive.toString()),
            DiagnosticRow("Tugas terjadwal dijeda", snap.tasksScheduledPaused.toString()),
            DiagnosticRow("Sinkronisasi berjalan", snap.tasksSyncActive.toString()),
            DiagnosticRow("Sinkronisasi antre", snap.tasksSyncQueued.toString()),
            DiagnosticRow("Sinkronisasi dijeda", snap.tasksSyncPaused.toString()),
            DiagnosticRow("Sinkronisasi gagal (riwayat)", snap.tasksSyncFailed.toString()),
            DiagnosticRow("Privasi tugas", "Judul tugas, prompt, dan pesan tidak disertakan"),
        ),
    )

    return listOf(appCat, accCat, resCat, netCat, dlCat, taskCat)
}

internal fun overallHealth(categories: List<DiagnosticCategory>): HealthLevel = when {
    categories.any { it.level == HealthLevel.WARN } -> HealthLevel.WARN
    categories.any { it.level == HealthLevel.OK } -> HealthLevel.OK
    else -> HealthLevel.INFO
}

internal fun formatDiagnosticsReport(snap: DiagnosticsSnapshot): String {
    val categories = buildDiagnosticCategories(snap)
    val overall = overallHealth(categories)
    val timeText = diagTimeFormatter.format(Instant.ofEpochMilli(snap.capturedAtMs))
    val raw = buildString {
        appendLine("Laporan Diagnostik Muse Workspace (Android)")
        appendLine("Waktu laporan: $timeText")
        appendLine("Status keseluruhan: ${overall.label}")
        appendLine("Catatan: Tanpa cookie, token, API key, kata sandi, IP, URL, atau isi pesan.")
        for (cat in categories) {
            appendLine()
            appendLine("[${cat.title}] — ${cat.level.label}")
            for (row in cat.rows) {
                appendLine("- ${row.label}: ${row.value}")
            }
        }
    }
    return redactSensitive(raw)
}

internal fun inspectDownloadTempStats(cacheDir: File): TempStats {
    var ownedCount = 0
    var ownedBytes = 0L
    var legacyCount = 0
    var legacyBytes = 0L
    val ownedDir = ownedDownloadsDir(cacheDir)
    if (ownedDir.isDirectory) {
        ownedDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.startsWith("dl-") && file.name.endsWith(".part")) {
                ownedCount++
                ownedBytes += file.length().coerceAtLeast(0L)
            }
        }
    }
    if (cacheDir.isDirectory) {
        cacheDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.startsWith("muse-media-") && file.name.endsWith(".tmp")) {
                legacyCount++
                legacyBytes += file.length().coerceAtLeast(0L)
            }
        }
    }
    return TempStats(ownedCount, ownedBytes, legacyCount, legacyBytes)
}

private fun dirSize(dir: File): Long {
    if (!dir.exists()) return 0L
    var total = 0L
    dir.walkTopDown().maxDepth(4).forEach { file ->
        if (file.isFile) total += file.length().coerceAtLeast(0L)
    }
    return total
}

internal fun collectDiagnosticsSnapshot(context: Context, workspacePrefs: SharedPreferences): DiagnosticsSnapshot {
    val now = System.currentTimeMillis()
    val pkgInfo = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
    val versionName = pkgInfo?.versionName.orEmpty().ifBlank { "tidak diketahui" }
    val versionCode = pkgInfo?.longVersionCode ?: 0L

    val webViewPkg = runCatching { WebViewCompat.getCurrentWebViewPackage(context) }.getOrNull()
    val supportsMulti = runCatching { profilesAvailable() }.getOrDefault(false)
    val supportsMsg = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) }.getOrDefault(false)
    val supportsDoc = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)

    val wsResult = runCatching { workspacePrefs.all.size }
    val dlPrefs = runCatching { context.applicationContext.getSharedPreferences("downloads", Context.MODE_PRIVATE) }.getOrNull()
    val dlResult = runCatching { dlPrefs?.all?.size ?: error("unavailable") }

    val ids = runCatching { workspacePrefs.getStringSet("ids", emptySet()).orEmpty() }.getOrDefault(emptySet())
    val removed = runCatching { workspacePrefs.getStringSet("removed-profiles", emptySet()).orEmpty() }.getOrDefault(emptySet())
    val profileCount = if (supportsMulti) {
        runCatching { ProfileStore.getInstance().allProfileNames.size }.getOrNull()
    } else {
        null
    }

    val rt = Runtime.getRuntime()
    val heapUsed = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
    val heapMax = rt.maxMemory().coerceAtLeast(0L)
    val nativeHeap = runCatching { Debug.getNativeHeapAllocatedSize().coerceAtLeast(0L) }.getOrNull()
    val am = runCatching { context.getSystemService(ActivityManager::class.java) }.getOrNull()
    val memInfo = if (am != null) {
        ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
    } else {
        null
    }

    val cacheDir = context.cacheDir
    val filesDir = context.filesDir
    val storageFree = runCatching { filesDir.usableSpace.coerceAtLeast(0L) }.getOrNull()
    val storageTotal = runCatching { filesDir.totalSpace.coerceAtLeast(0L) }.getOrNull()
    val totalCache = runCatching { dirSize(cacheDir) }.getOrNull()
    val dlTempCache = runCatching { dirSize(ownedDownloadsDir(cacheDir)) }.getOrNull()
    val shareCache = runCatching { dirSize(File(cacheDir, "shared")) }.getOrNull()

    val cm = runCatching { context.getSystemService(ConnectivityManager::class.java) }.getOrNull()
    val activeNet = runCatching { cm?.activeNetwork }.getOrNull()
    val caps = runCatching { activeNet?.let { cm?.getNetworkCapabilities(it) } }.getOrNull()
    val transport = when {
        cm == null -> "Tidak tersedia"
        caps == null -> "Tidak terhubung"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Seluler"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        else -> "Lainnya"
    }

    val downloads = AppDownloads.registry.snapshot()
    val tempStats = inspectDownloadTempStats(cacheDir)
    val taskSummary = AppTasks.registry.diagnosticsSummary(ids, now)

    return DiagnosticsSnapshot(
        capturedAtMs = now,
        appVersion = versionName,
        versionCode = versionCode,
        androidRelease = Build.VERSION.RELEASE.orEmpty().ifBlank { "?" },
        sdkInt = Build.VERSION.SDK_INT,
        deviceLabel = listOfNotNull(Build.MANUFACTURER, Build.MODEL).joinToString(" ").trim(),
        webViewPackage = webViewPkg?.packageName.orEmpty(),
        webViewVersion = webViewPkg?.versionName.orEmpty(),
        supportsMultiProfile = supportsMulti,
        supportsWebMessageListener = supportsMsg,
        supportsDocumentStartScript = supportsDoc,
        workspacePrefsOk = wsResult.isSuccess,
        workspacePrefsKeyCount = wsResult.getOrDefault(0),
        downloadsPrefsOk = dlResult.isSuccess,
        downloadsPrefsKeyCount = dlResult.getOrDefault(0),
        storageFreeBytes = storageFree,
        storageTotalBytes = storageTotal,
        downloadManagerReady = true,
        accountCount = ids.size,
        hasDefaultAccount = "default" in ids,
        namedAccountCount = ids.count { it != "default" },
        profileStoreCount = profileCount,
        removedProfilesPendingCount = removed.size,
        appHeapUsedBytes = heapUsed,
        appHeapMaxBytes = heapMax,
        nativeHeapBytes = nativeHeap,
        deviceAvailRamBytes = memInfo?.availMem,
        deviceTotalRamBytes = memInfo?.totalMem,
        deviceLowMemory = memInfo?.lowMemory,
        activeWebViews = SessionTracker.activeCount(),
        totalCacheBytes = totalCache,
        downloadTempCacheBytes = dlTempCache,
        shareCacheBytes = shareCache,
        hasActiveConnection = caps != null,
        transportLabel = transport,
        vpnActive = MuseVpn.active,
        vpnBusy = MuseVpn.busy,
        vpnBlocked = MuseVpn.blocked,
        vpnLabel = MuseVpn.label,
        downloadsActive = downloads.count { it.status.isActive },
        downloadsCompleted = downloads.count { it.status == DownloadStatus.COMPLETED },
        downloadsFailed = downloads.count { it.status == DownloadStatus.FAILED },
        downloadsCancelled = downloads.count { it.status == DownloadStatus.CANCELLED },
        tempStats = tempStats,
        tasksScheduledActive = taskSummary.scheduledActive,
        tasksScheduledPaused = taskSummary.scheduledPaused,
        tasksSyncActive = taskSummary.jobsActive,
        tasksSyncQueued = taskSummary.jobsQueued,
        tasksSyncPaused = taskSummary.jobsPaused,
        tasksSyncFailed = taskSummary.jobsFailed,
    )
}

@Composable
internal fun DiagnosticsSection(prefs: SharedPreferences) {
    val context = LocalContext.current
    var snapshot by remember { mutableStateOf<DiagnosticsSnapshot?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var refreshTick by remember { mutableIntStateOf(0) }
    val expanded = remember { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(refreshTick) {
        loading = true
        error = ""
        try {
            snapshot = withContext(Dispatchers.IO) { collectDiagnosticsSnapshot(context, prefs) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Gagal mengumpulkan data diagnostik."
        } finally {
            loading = false
        }
    }

    Text(
        "Ringkasan kesehatan aplikasi, profil, RAM, jaringan, dan unduhan di perangkat ini. Tidak dikirim ke server mana pun.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (loading) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
    }
    if (error.isNotEmpty()) {
        Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }

    val snap = snapshot
    if (snap != null) {
        val categories = remember(snap) { buildDiagnosticCategories(snap) }
        val overall = remember(categories) { overallHealth(categories) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = if (overall == HealthLevel.OK) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.errorContainer,
            ) {
                Text(
                    overall.label,
                    Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (overall == HealthLevel.OK) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            Text(
                diagTimeFormatter.format(Instant.ofEpochMilli(snap.capturedAtMs)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            categories.forEach { cat ->
                val isOpen = expanded[cat.id] == true
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Column {
                        Row(
                            Modifier.fillMaxWidth().clickable { expanded[cat.id] = !isOpen }.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(cat.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                                Text(cat.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(
                                cat.level.label,
                                Modifier.padding(end = 6.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (cat.level == HealthLevel.WARN) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            )
                            Icon(
                                if (isOpen) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = if (isOpen) "Tutup ${cat.title}" else "Buka ${cat.title}",
                            )
                        }
                        AnimatedVisibility(isOpen) {
                            Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                HorizontalDivider(Modifier.padding(bottom = 4.dp))
                                cat.rows.forEach { row ->
                                    Row(Modifier.fillMaxWidth()) {
                                        Text(row.label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(row.value, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ refreshTick++ }, enabled = !loading) { Text("Muat ulang") }
            TextButton({
                val report = formatDiagnosticsReport(snap)
                val ok = runCatching {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                        ?: error("Clipboard tidak tersedia")
                    clipboard.setPrimaryClip(ClipData.newPlainText("Laporan diagnostik Muse Workspace", report))
                }.isSuccess
                Toast.makeText(context, if (ok) "Laporan disalin." else "Gagal menyalin laporan.", Toast.LENGTH_SHORT).show()
            }) { Text("Salin laporan") }
            TextButton({
                val report = formatDiagnosticsReport(snap)
                try {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "Laporan Diagnostik Muse Workspace")
                        putExtra(Intent.EXTRA_TEXT, report)
                    }
                    context.startActivity(Intent.createChooser(send, "Bagikan laporan diagnostik"))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(context, "Tidak ada aplikasi tujuan — pakai Salin laporan.", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    Toast.makeText(context, "Gagal membagikan laporan.", Toast.LENGTH_SHORT).show()
                }
            }) { Text("Bagikan") }
        }
    } else if (!loading) {
        OutlinedButton({ refreshTick++ }) { Text("Muat diagnostik") }
    }
}

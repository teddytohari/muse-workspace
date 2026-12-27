package id.ncholis.muse

import android.content.Context
import android.content.SharedPreferences
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal const val TASK_STALE_MS = 15 * 60 * 1000L
internal const val TASK_HISTORY_LIMIT = 50
private const val TASK_PREFS_NAME = "tasks"
private const val KEY_CACHE = "cache"
private const val KEY_HISTORY = "history"
private const val KEY_QUEUE = "queue"

internal enum class TaskJobStatus(val label: String) {
    QUEUED("Antre"),
    RUNNING("Berjalan"),
    PAUSED("Dijeda"),
    COMPLETED("Selesai"),
    FAILED("Gagal"),
    CANCELLED("Dibatalkan");

    val isTerminal: Boolean get() = this == COMPLETED || this == FAILED || this == CANCELLED
    val isActive: Boolean get() = !isTerminal
}

internal enum class TaskKind(val label: String) {
    RECURRING("Berulang"),
    ONE_TIME("Sekali"),
}

internal enum class TaskStatusFilter(val label: String) {
    ALL("Semua status"),
    ACTIVE("Aktif"),
    PAUSED("Dijeda"),
}

internal enum class TaskKindFilter(val label: String) {
    ALL("Semua jenis"),
    RECURRING("Berulang"),
    ONE_TIME("Sekali"),
}

internal data class CachedAccountTasks(
    val accountId: String,
    val items: List<Scheduled>,
    val updatedAtMs: Long,
    val zoneId: String = defaultTaskZoneId(),
)

internal data class TaskJobRecord(
    val id: String,
    val accountId: String,
    val accountName: String,
    val status: TaskJobStatus = TaskJobStatus.QUEUED,
    val createdAtMs: Long = System.currentTimeMillis(),
    val startedAtMs: Long? = null,
    val finishedAtMs: Long? = null,
    val error: String = "",
    val attempt: Int = 1,
    val runToken: Long = 0L,
)

internal data class FilteredTaskRow(
    val accountId: String,
    val accountName: String,
    val task: Scheduled,
    val kind: TaskKind,
    val updatedAtMs: Long,
    val zoneId: String,
    val stale: Boolean,
)

internal data class TaskOverview(
    val scheduledActive: Int,
    val scheduledPaused: Int,
    val jobsActive: Int,
    val jobsQueued: Int,
    val jobsPaused: Int,
    val jobsCompleted: Int,
    val jobsFailed: Int,
    val jobsCancelled: Int,
)

internal data class TaskDiagnosticsSummary(
    val scheduledActive: Int,
    val scheduledPaused: Int,
    val accountsWithCache: Int,
    val accountsStale: Int,
    val jobsActive: Int,
    val jobsQueued: Int,
    val jobsPaused: Int,
    val jobsFailed: Int,
)

internal fun defaultTaskZoneId(): String = runCatching { ZoneId.systemDefault().id }.getOrDefault("UTC")

internal fun resolveZoneId(zoneId: String): ZoneId =
    runCatching { ZoneId.of(zoneId.ifBlank { "UTC" }) }.getOrDefault(ZoneOffset.UTC)

internal fun classifyTaskKind(task: Scheduled): TaskKind =
    if (task.repeat.isNotBlank()) TaskKind.RECURRING else TaskKind.ONE_TIME

internal fun isTaskCacheStale(updatedAtMs: Long, nowMs: Long, staleMs: Long = TASK_STALE_MS): Boolean =
    updatedAtMs <= 0L || (nowMs - updatedAtMs) > staleMs

internal fun formatTaskTimestamp(ms: Long, zoneId: String = defaultTaskZoneId()): String {
    if (ms <= 0L) return "—"
    val zone = resolveZoneId(zoneId)
    val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone)
    return "${formatter.format(Instant.ofEpochMilli(ms))} (${zone.id})"
}

internal fun friendlyTaskError(raw: String): String {
    val clean = redactSensitive(raw).trim()
    val lower = clean.lowercase()
    return when {
        clean.isBlank() -> "Jadwal belum terbaca. Periksa halaman Muse."
        "restart" in lower || "ditutup" in lower -> "Terputus saat aplikasi ditutup."
        "timeout" in lower || "waktu habis" in lower -> "Waktu baca jadwal habis. Coba ulangi."
        "vpn" in lower -> "Koneksi VPN belum siap. Periksa pengaturan VPN."
        "login" in lower || "masuk" in lower -> "Sesi akun perlu masuk ulang."
        else -> clean.take(140)
    }
}

private val dayPrefixPattern = Regex("^(today|hari ini|tomorrow|besok|sun|mon|tue|wed|thu|fri|sat)\\w*,?\\s+(?:at\\s+)?(.+)$", RegexOption.IGNORE_CASE)

internal fun formatNextRunHint(
    task: Scheduled,
    updatedAtMs: Long,
    zoneId: String,
    nowMs: Long,
): String {
    if (task.paused) return "Dijeda di akun Muse"
    val nextText = task.next.trim()
    val staleSuffix = if (isTaskCacheStale(updatedAtMs, nowMs)) " · data usang" else ""
    if (nextText.isBlank()) return "Waktu berikutnya belum tersedia$staleSuffix"
    val match = dayPrefixPattern.matchEntire(nextText)
    if (match == null) return "$nextText (${resolveZoneId(zoneId).id})$staleSuffix"
    val zone = resolveZoneId(zoneId)
    val readDate = Instant.ofEpochMilli(updatedAtMs.takeIf { it > 0L } ?: nowMs).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val word = match.groupValues[1].lowercase().take(3)
    val timePart = match.groupValues[2].trim()
    val targetDate: LocalDate = when {
        match.groupValues[1].equals("today", true) || match.groupValues[1].equals("hari ini", true) -> readDate
        match.groupValues[1].equals("tomorrow", true) || match.groupValues[1].equals("besok", true) -> readDate.plusDays(1)
        else -> {
            val targetDow = when (word) {
                "mon" -> 1; "tue" -> 2; "wed" -> 3; "thu" -> 4; "fri" -> 5; "sat" -> 6; "sun" -> 7
                else -> readDate.dayOfWeek.value
            }
            val delta = Math.floorMod(targetDow - readDate.dayOfWeek.value, 7).let { if (it == 0) 7 else it }
            readDate.plusDays(delta.toLong())
        }
    }
    val dayWord = when (java.time.temporal.ChronoUnit.DAYS.between(today, targetDate)) {
        in Long.MIN_VALUE..-1 -> "Sudah lewat"
        0L -> "Hari ini"
        1L -> "Besok"
        else -> targetDate.toString()
    }
    return "$dayWord · $timePart (${zone.id})$staleSuffix"
}

internal fun buildFilteredTaskRows(
    cachedByAccount: Map<String, CachedAccountTasks>,
    accounts: List<Account>,
    statusFilter: TaskStatusFilter,
    kindFilter: TaskKindFilter,
    accountFilterId: String?,
    nowMs: Long,
): List<FilteredTaskRow> {
    val accountMap = accounts.associateBy { it.id }
    val rows = cachedByAccount.entries.flatMap { (id, cached) ->
        val account = accountMap[id] ?: return@flatMap emptyList()
        if (accountFilterId != null && accountFilterId != id) return@flatMap emptyList()
        val stale = isTaskCacheStale(cached.updatedAtMs, nowMs)
        cached.items.map { task ->
            FilteredTaskRow(
                accountId = id,
                accountName = account.name,
                task = task,
                kind = classifyTaskKind(task),
                updatedAtMs = cached.updatedAtMs,
                zoneId = cached.zoneId,
                stale = stale,
            )
        }
    }
    return rows.filter { row ->
        val matchStatus = when (statusFilter) {
            TaskStatusFilter.ALL -> true
            TaskStatusFilter.ACTIVE -> !row.task.paused
            TaskStatusFilter.PAUSED -> row.task.paused
        }
        val matchKind = when (kindFilter) {
            TaskKindFilter.ALL -> true
            TaskKindFilter.RECURRING -> row.kind == TaskKind.RECURRING
            TaskKindFilter.ONE_TIME -> row.kind == TaskKind.ONE_TIME
        }
        matchStatus && matchKind
    }
}

internal fun computeTaskOverview(
    cachedByAccount: Map<String, CachedAccountTasks>,
    validAccountIds: Set<String>,
    jobs: List<TaskJobRecord>,
    history: List<TaskJobRecord>,
): TaskOverview {
    val validCache = cachedByAccount.filterKeys { it in validAccountIds }.values
    val scheduledActive = validCache.sumOf { c -> c.items.count { !it.paused } }
    val scheduledPaused = validCache.sumOf { c -> c.items.count { it.paused } }
    val allJobs = jobs + history
    return TaskOverview(
        scheduledActive = scheduledActive,
        scheduledPaused = scheduledPaused,
        jobsActive = jobs.count { it.status == TaskJobStatus.RUNNING },
        jobsQueued = jobs.count { it.status == TaskJobStatus.QUEUED },
        jobsPaused = jobs.count { it.status == TaskJobStatus.PAUSED },
        jobsCompleted = allJobs.count { it.status == TaskJobStatus.COMPLETED },
        jobsFailed = allJobs.count { it.status == TaskJobStatus.FAILED },
        jobsCancelled = allJobs.count { it.status == TaskJobStatus.CANCELLED },
    )
}

internal fun queuePositionOf(jobs: List<TaskJobRecord>, jobId: String): Int? {
    val ordered = jobs.filter { it.status.isActive }
    val idx = ordered.indexOfFirst { it.id == jobId }
    return if (idx >= 0) idx + 1 else null
}

/**
 * Thread-safe local task sync queue & cache manager.
 *
 * Manages read-only refresh jobs against Muse accounts with:
 * - Duplicate execution prevention (at most one active/queued/paused job per accountId).
 * - Atomic run-token checks so cancel/pause races can never be overwritten by late completion.
 * - Idempotent retry only for FAILED/CANCELLED jobs without an existing active job.
 * - Safe cold-start recovery (interrupted RUNNING -> FAILED; QUEUED stays PAUSED so no
 *   hidden desktop WebViews auto-spawn on startup on 6 GB RAM devices).
 */
internal class TaskRegistry(
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> String = { defaultTaskZoneId() },
    private val onPersistCache: (Map<String, CachedAccountTasks>) -> Unit = {},
    private val onPersistQueue: (List<TaskJobRecord>) -> Unit = {},
    private val onPersistHistory: (List<TaskJobRecord>) -> Unit = {},
    private val historyLimit: Int = TASK_HISTORY_LIMIT,
) {
    private val lock = Any()
    private val cache = linkedMapOf<String, CachedAccountTasks>()
    private val queue = mutableListOf<TaskJobRecord>()
    private val history = mutableListOf<TaskJobRecord>()
    private var nextToken = 1L

    private val _cacheFlow = MutableStateFlow<Map<String, CachedAccountTasks>>(emptyMap())
    val cacheFlow: StateFlow<Map<String, CachedAccountTasks>> = _cacheFlow.asStateFlow()

    private val _queueFlow = MutableStateFlow<List<TaskJobRecord>>(emptyList())
    val queueFlow: StateFlow<List<TaskJobRecord>> = _queueFlow.asStateFlow()

    private val _historyFlow = MutableStateFlow<List<TaskJobRecord>>(emptyList())
    val historyFlow: StateFlow<List<TaskJobRecord>> = _historyFlow.asStateFlow()

    fun restore(
        restoredCache: Map<String, CachedAccountTasks>,
        restoredQueue: List<TaskJobRecord>,
        restoredHistory: List<TaskJobRecord>,
    ) {
        val now = nowProvider()
        var queueSnap: List<TaskJobRecord>
        var historySnap: List<TaskJobRecord>
        var cacheSnap: Map<String, CachedAccountTasks>
        var queueDirty = false
        var historyDirty = false
        synchronized(lock) {
            cache.clear()
            cache.putAll(restoredCache)
            history.clear()
            history.addAll(restoredHistory.take(historyLimit))
            queue.clear()
            val seenAccounts = mutableSetOf<String>()
            for (item in restoredQueue) {
                if (item.runToken >= nextToken) nextToken = item.runToken + 1L
                when (item.status) {
                    TaskJobStatus.RUNNING -> {
                        val interrupted = item.copy(
                            status = TaskJobStatus.FAILED,
                            finishedAtMs = now,
                            error = "Terputus saat aplikasi ditutup.",
                        )
                        history.add(0, interrupted)
                        queueDirty = true
                        historyDirty = true
                    }
                    TaskJobStatus.QUEUED, TaskJobStatus.PAUSED -> {
                        if (seenAccounts.add(item.accountId)) {
                            val paused = if (item.status == TaskJobStatus.QUEUED) {
                                queueDirty = true
                                item.copy(status = TaskJobStatus.PAUSED)
                            } else item
                            queue.add(paused)
                        } else {
                            queueDirty = true
                        }
                    }
                    else -> {
                        history.add(0, item)
                        queueDirty = true
                        historyDirty = true
                    }
                }
            }
            if (history.size > historyLimit) {
                val trimmed = history.take(historyLimit)
                history.clear()
                history.addAll(trimmed)
                historyDirty = true
            }
            cacheSnap = cache.toMap()
            queueSnap = queue.toList()
            historySnap = history.toList()
            _cacheFlow.value = cacheSnap
            _queueFlow.value = queueSnap
            _historyFlow.value = historySnap
        }
        if (queueDirty) onPersistQueue(queueSnap)
        if (historyDirty) onPersistHistory(historySnap)
    }

    /** Enqueues accounts skipping any accountId that already has an active/queued/paused job. */
    fun enqueueAll(accounts: List<Account>): List<TaskJobRecord> {
        val added = mutableListOf<TaskJobRecord>()
        val snap: List<TaskJobRecord>
        val now = nowProvider()
        synchronized(lock) {
            val activeIds = queue.asSequence().filter { it.status.isActive }.map { it.accountId }.toMutableSet()
            for (account in accounts) {
                if (!activeIds.add(account.id)) continue
                val job = TaskJobRecord(
                    id = UUID.randomUUID().toString(),
                    accountId = account.id,
                    accountName = account.name,
                    status = TaskJobStatus.QUEUED,
                    createdAtMs = now,
                    attempt = 1,
                )
                queue.add(job)
                added.add(job)
            }
            snap = queue.toList()
            _queueFlow.value = snap
        }
        if (added.isNotEmpty()) onPersistQueue(snap)
        return added
    }

    fun enqueueAccount(account: Account): TaskJobRecord? = enqueueAll(listOf(account)).firstOrNull()

    /** Picks the next QUEUED job if nothing is currently RUNNING. */
    fun startNext(): TaskJobRecord? {
        val started: TaskJobRecord?
        val snap: List<TaskJobRecord>
        val now = nowProvider()
        synchronized(lock) {
            if (queue.any { it.status == TaskJobStatus.RUNNING }) return null
            val idx = queue.indexOfFirst { it.status == TaskJobStatus.QUEUED }
            if (idx < 0) return null
            val token = nextToken++
            val next = queue[idx].copy(
                status = TaskJobStatus.RUNNING,
                startedAtMs = queue[idx].startedAtMs ?: now,
                runToken = token,
                error = "",
            )
            queue[idx] = next
            started = next
            snap = queue.toList()
            _queueFlow.value = snap
        }
        onPersistQueue(snap)
        return started
    }

    fun pause(jobId: String): Boolean {
        val snap: List<TaskJobRecord>
        synchronized(lock) {
            val idx = queue.indexOfFirst { it.id == jobId }
            if (idx < 0) return false
            val job = queue[idx]
            if (job.status != TaskJobStatus.QUEUED && job.status != TaskJobStatus.RUNNING) return false
            // Bump runToken to invalidate any in-flight completion for this job.
            queue[idx] = job.copy(status = TaskJobStatus.PAUSED, runToken = nextToken++)
            snap = queue.toList()
            _queueFlow.value = snap
        }
        onPersistQueue(snap)
        return true
    }

    fun pauseAll(): Int {
        var changed = 0
        val snap: List<TaskJobRecord>
        synchronized(lock) {
            for (i in queue.indices) {
                val job = queue[i]
                if (job.status == TaskJobStatus.QUEUED || job.status == TaskJobStatus.RUNNING) {
                    queue[i] = job.copy(status = TaskJobStatus.PAUSED, runToken = nextToken++)
                    changed++
                }
            }
            if (changed == 0) return 0
            snap = queue.toList()
            _queueFlow.value = snap
        }
        onPersistQueue(snap)
        return changed
    }

    /** Pauses only if the exact running attempt is still active (e.g., user left the Tasks tab). */
    fun pauseIfRunning(jobId: String, runToken: Long): Boolean {
        val snap: List<TaskJobRecord>
        synchronized(lock) {
            val idx = queue.indexOfFirst { it.id == jobId }
            if (idx < 0) return false
            val job = queue[idx]
            if (job.status != TaskJobStatus.RUNNING || job.runToken != runToken) return false
            queue[idx] = job.copy(status = TaskJobStatus.PAUSED, runToken = nextToken++)
            snap = queue.toList()
            _queueFlow.value = snap
        }
        onPersistQueue(snap)
        return true
    }

    fun resume(jobId: String): Boolean {
        val snap: List<TaskJobRecord>
        synchronized(lock) {
            val idx = queue.indexOfFirst { it.id == jobId }
            if (idx < 0) return false
            val job = queue[idx]
            if (job.status != TaskJobStatus.PAUSED) return false
            queue[idx] = job.copy(status = TaskJobStatus.QUEUED, error = "")
            snap = queue.toList()
            _queueFlow.value = snap
        }
        onPersistQueue(snap)
        return true
    }

    fun resumeAll(): Int {
        var changed = 0
        val snap: List<TaskJobRecord>
        synchronized(lock) {
            for (i in queue.indices) {
                val job = queue[i]
                if (job.status == TaskJobStatus.PAUSED) {
                    queue[i] = job.copy(status = TaskJobStatus.QUEUED, error = "")
                    changed++
                }
            }
            if (changed == 0) return 0
            snap = queue.toList()
            _queueFlow.value = snap
        }
        onPersistQueue(snap)
        return changed
    }

    fun cancel(jobId: String): Boolean {
        val queueSnap: List<TaskJobRecord>
        val historySnap: List<TaskJobRecord>
        val now = nowProvider()
        synchronized(lock) {
            val idx = queue.indexOfFirst { it.id == jobId }
            if (idx < 0) return false
            val job = queue.removeAt(idx)
            if (job.status.isTerminal) return false
            val cancelled = job.copy(
                status = TaskJobStatus.CANCELLED,
                finishedAtMs = now,
                error = "Dibatalkan pengguna.",
                runToken = nextToken++,
            )
            addHistoryLocked(cancelled)
            queueSnap = queue.toList()
            historySnap = history.toList()
            _queueFlow.value = queueSnap
            _historyFlow.value = historySnap
        }
        onPersistQueue(queueSnap)
        onPersistHistory(historySnap)
        return true
    }

    fun cancelAll(): Int {
        val count: Int
        val queueSnap: List<TaskJobRecord>
        val historySnap: List<TaskJobRecord>
        val now = nowProvider()
        synchronized(lock) {
            val active = queue.filter { it.status.isActive }
            if (active.isEmpty()) return 0
            count = active.size
            queue.clear()
            for (job in active.asReversed()) {
                addHistoryLocked(
                    job.copy(
                        status = TaskJobStatus.CANCELLED,
                        finishedAtMs = now,
                        error = "Dibatalkan pengguna.",
                        runToken = nextToken++,
                    ),
                )
            }
            queueSnap = queue.toList()
            historySnap = history.toList()
            _queueFlow.value = queueSnap
            _historyFlow.value = historySnap
        }
        onPersistQueue(queueSnap)
        onPersistHistory(historySnap)
        return count
    }

    /** Atomically marks job completed only if still RUNNING with matching runToken. */
    fun complete(jobId: String, runToken: Long, items: List<Scheduled>): Boolean {
        val cacheSnap: Map<String, CachedAccountTasks>
        val queueSnap: List<TaskJobRecord>
        val historySnap: List<TaskJobRecord>
        val now = nowProvider()
        val zone = zoneProvider()
        synchronized(lock) {
            val idx = queue.indexOfFirst { it.id == jobId }
            if (idx < 0) return false
            val job = queue[idx]
            if (job.status != TaskJobStatus.RUNNING || job.runToken != runToken) return false
            queue.removeAt(idx)
            cache[job.accountId] = CachedAccountTasks(job.accountId, items, now, zone)
            addHistoryLocked(job.copy(status = TaskJobStatus.COMPLETED, finishedAtMs = now, error = ""))
            cacheSnap = cache.toMap()
            queueSnap = queue.toList()
            historySnap = history.toList()
            _cacheFlow.value = cacheSnap
            _queueFlow.value = queueSnap
            _historyFlow.value = historySnap
        }
        onPersistCache(cacheSnap)
        onPersistQueue(queueSnap)
        onPersistHistory(historySnap)
        return true
    }

    /** Atomically marks job failed only if still RUNNING with matching runToken; preserves previous cache. */
    fun fail(jobId: String, runToken: Long, rawError: String): Boolean {
        val queueSnap: List<TaskJobRecord>
        val historySnap: List<TaskJobRecord>
        val now = nowProvider()
        synchronized(lock) {
            val idx = queue.indexOfFirst { it.id == jobId }
            if (idx < 0) return false
            val job = queue[idx]
            if (job.status != TaskJobStatus.RUNNING || job.runToken != runToken) return false
            queue.removeAt(idx)
            addHistoryLocked(job.copy(status = TaskJobStatus.FAILED, finishedAtMs = now, error = friendlyTaskError(rawError)))
            queueSnap = queue.toList()
            historySnap = history.toList()
            _queueFlow.value = queueSnap
            _historyFlow.value = historySnap
        }
        onPersistQueue(queueSnap)
        onPersistHistory(historySnap)
        return true
    }

    /** Retries a FAILED or CANCELLED job if no active job already exists for the same account. */
    fun retry(historyJobId: String, accountNameOverride: String? = null): TaskJobRecord? {
        val retried: TaskJobRecord
        val queueSnap: List<TaskJobRecord>
        val now = nowProvider()
        synchronized(lock) {
            val old = history.firstOrNull { it.id == historyJobId } ?: return null
            if (old.status != TaskJobStatus.FAILED && old.status != TaskJobStatus.CANCELLED) return null
            if (queue.any { it.accountId == old.accountId && it.status.isActive }) return null
            retried = TaskJobRecord(
                id = UUID.randomUUID().toString(),
                accountId = old.accountId,
                accountName = accountNameOverride ?: old.accountName,
                status = TaskJobStatus.QUEUED,
                createdAtMs = now,
                attempt = old.attempt + 1,
            )
            queue.add(retried)
            queueSnap = queue.toList()
            _queueFlow.value = queueSnap
        }
        onPersistQueue(queueSnap)
        return retried
    }

    fun clearHistory() {
        val snap: List<TaskJobRecord>
        synchronized(lock) {
            history.clear()
            snap = emptyList()
            _historyFlow.value = snap
        }
        onPersistHistory(snap)
    }

    /** Removes cached entries & non-running jobs for accounts deleted outside TaskManager (no Accounts.kt edit). */
    fun pruneOrphanAccounts(validAccountIds: Set<String>) {
        var cacheDirty = false
        var queueDirty = false
        val cacheSnap: Map<String, CachedAccountTasks>
        val queueSnap: List<TaskJobRecord>
        synchronized(lock) {
            val beforeCache = cache.size
            cache.keys.retainAll(validAccountIds)
            cacheDirty = cache.size != beforeCache
            val beforeQueue = queue.size
            queue.removeAll { it.accountId !in validAccountIds && it.status != TaskJobStatus.RUNNING }
            queueDirty = queue.size != beforeQueue
            cacheSnap = cache.toMap()
            queueSnap = queue.toList()
            if (cacheDirty) _cacheFlow.value = cacheSnap
            if (queueDirty) _queueFlow.value = queueSnap
        }
        if (cacheDirty) onPersistCache(cacheSnap)
        if (queueDirty) onPersistQueue(queueSnap)
    }

    fun diagnosticsSummary(validAccountIds: Set<String>, nowMs: Long = nowProvider()): TaskDiagnosticsSummary {
        synchronized(lock) {
            val validCache = cache.filterKeys { it in validAccountIds }
            val scheduledActive = validCache.values.sumOf { c -> c.items.count { !it.paused } }
            val scheduledPaused = validCache.values.sumOf { c -> c.items.count { it.paused } }
            val staleAccounts = validAccountIds.count { id ->
                val cached = validCache[id]
                cached == null || isTaskCacheStale(cached.updatedAtMs, nowMs)
            }
            return TaskDiagnosticsSummary(
                scheduledActive = scheduledActive,
                scheduledPaused = scheduledPaused,
                accountsWithCache = validCache.size,
                accountsStale = staleAccounts,
                jobsActive = queue.count { it.status == TaskJobStatus.RUNNING },
                jobsQueued = queue.count { it.status == TaskJobStatus.QUEUED },
                jobsPaused = queue.count { it.status == TaskJobStatus.PAUSED },
                jobsFailed = history.count { it.status == TaskJobStatus.FAILED },
            )
        }
    }

    fun activeScheduledCount(validAccountIds: Set<String>): Int = synchronized(lock) {
        cache.filterKeys { it in validAccountIds }.values.sumOf { c -> c.items.count { !it.paused } }
    }

    private fun addHistoryLocked(record: TaskJobRecord) {
        history.add(0, record)
        while (history.size > historyLimit) history.removeAt(history.lastIndex)
    }
}

internal object AppTasks {
    @Volatile
    private var prefs: SharedPreferences? = null

    val registry: TaskRegistry = TaskRegistry(
        onPersistCache = ::saveCache,
        onPersistQueue = ::saveQueue,
        onPersistHistory = ::saveHistory,
    )

    fun init(context: Context) {
        if (prefs != null) return
        val store = context.applicationContext.getSharedPreferences(TASK_PREFS_NAME, Context.MODE_PRIVATE)
        prefs = store
        registry.restore(
            restoredCache = loadCache(store),
            restoredQueue = loadJobs(store, KEY_QUEUE),
            restoredHistory = loadJobs(store, KEY_HISTORY),
        )
    }

    private fun saveCache(cache: Map<String, CachedAccountTasks>) {
        val store = prefs ?: return
        runCatching {
            val root = JSONObject()
            for ((accountId, entry) in cache) {
                val arr = JSONArray()
                for (item in entry.items) {
                    arr.put(
                        JSONObject()
                            .put("title", item.title)
                            .put("next", item.next)
                            .put("repeat", item.repeat)
                            .put("paused", item.paused),
                    )
                }
                root.put(
                    accountId,
                    JSONObject()
                        .put("updatedAtMs", entry.updatedAtMs)
                        .put("zoneId", entry.zoneId)
                        .put("items", arr),
                )
            }
            store.edit().putString(KEY_CACHE, root.toString()).apply()
        }
    }

    private fun loadCache(store: SharedPreferences): Map<String, CachedAccountTasks> {
        val raw = store.getString(KEY_CACHE, null) ?: return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val result = linkedMapOf<String, CachedAccountTasks>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val accountId = keys.next()
                val obj = root.optJSONObject(accountId) ?: continue
                val arr = obj.optJSONArray("items") ?: JSONArray()
                val items = List(arr.length()) { i ->
                    val row = arr.getJSONObject(i)
                    Scheduled(
                        title = row.optString("title"),
                        next = row.optString("next"),
                        repeat = row.optString("repeat"),
                        paused = row.optBoolean("paused"),
                    )
                }
                result[accountId] = CachedAccountTasks(
                    accountId = accountId,
                    items = items,
                    updatedAtMs = obj.optLong("updatedAtMs", 0L),
                    zoneId = obj.optString("zoneId", defaultTaskZoneId()),
                )
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun saveQueue(jobs: List<TaskJobRecord>) = saveJobs(KEY_QUEUE, jobs)

    private fun saveHistory(jobs: List<TaskJobRecord>) = saveJobs(KEY_HISTORY, jobs.take(TASK_HISTORY_LIMIT))

    private fun saveJobs(key: String, jobs: List<TaskJobRecord>) {
        val store = prefs ?: return
        runCatching {
            val arr = JSONArray()
            for (job in jobs) {
                arr.put(
                    JSONObject()
                        .put("id", job.id)
                        .put("accountId", job.accountId)
                        .put("accountName", job.accountName)
                        .put("status", job.status.name)
                        .put("createdAtMs", job.createdAtMs)
                        .put("startedAtMs", job.startedAtMs ?: -1L)
                        .put("finishedAtMs", job.finishedAtMs ?: -1L)
                        .put("error", redactSensitive(job.error).take(140))
                        .put("attempt", job.attempt)
                        .put("runToken", job.runToken),
                )
            }
            store.edit().putString(key, arr.toString()).apply()
        }
    }

    private fun loadJobs(store: SharedPreferences, key: String): List<TaskJobRecord> {
        val raw = store.getString(key, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val status = runCatching { TaskJobStatus.valueOf(obj.optString("status")) }.getOrNull() ?: continue
                    val id = obj.optString("id")
                    val accountId = obj.optString("accountId")
                    if (id.isBlank() || accountId.isBlank()) continue
                    add(
                        TaskJobRecord(
                            id = id,
                            accountId = accountId,
                            accountName = obj.optString("accountName"),
                            status = status,
                            createdAtMs = obj.optLong("createdAtMs", 0L),
                            startedAtMs = obj.optLong("startedAtMs", -1L).takeIf { it > 0L },
                            finishedAtMs = obj.optLong("finishedAtMs", -1L).takeIf { it > 0L },
                            error = obj.optString("error"),
                            attempt = obj.optInt("attempt", 1).coerceAtLeast(1),
                            runToken = obj.optLong("runToken", 0L),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}

package id.ncholis.muse

import android.content.SharedPreferences
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CancellationException

data class Scheduled(val title: String, val next: String, val repeat: String, val paused: Boolean)

// Panel jadwal Muse hanya tersedia pada tata letak desktop.
@Composable
fun SessionPage(session: Session, desktop: Boolean = false, visible: Boolean = false) {
    val size = if (desktop) Modifier.requiredSize(1360.dp, 880.dp) else Modifier.fillMaxSize()
    AndroidView({ session.page }, size,
        onRelease = { it.stopLoading(); it.destroy(); SessionTracker.unregister(session.trackerId) }, update = {
            it.visibility = if (visible) View.VISIBLE else View.INVISIBLE
            if (!visible) it.clearFocus()
        })
}

// Halaman akun chat berpindah antara layar chat dan wadah tersembunyi. Yang dipindah hanya WebView-nya:
// memindahkan AndroidView lewat movableContentOf membuat Compose berhenti saat chat dibuka ulang.
@Composable
fun HostedPage(session: Session, visible: Boolean, modifier: Modifier = Modifier.fillMaxSize()) {
    AndroidView({ FrameLayout(it) }, modifier, update = { box ->
        val page = session.page
        if (page.parent !== box) {
            (page.parent as? ViewGroup)?.removeView(page)
            box.addView(page)
        }
        page.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        if (!visible) page.clearFocus()
    })
}

@Composable
fun ColumnScope.Tasks(
    accounts: List<Account>,
    open: (String) -> Unit,
    prefs: SharedPreferences? = null,
    validAccounts: List<Account> = accounts,
) {
    val context = LocalContext.current
    val registry = AppTasks.registry
    LaunchedEffect(context) { AppTasks.init(context) }

    val cache by registry.cacheFlow.collectAsState()
    val queue by registry.queueFlow.collectAsState()
    val history by registry.historyFlow.collectAsState()

    val validIds = remember(validAccounts) { validAccounts.map { it.id }.toSet() }
    val syncableIds = remember(accounts) { accounts.map { it.id }.toSet() }
    LaunchedEffect(validIds) {
        registry.pruneOrphanAccounts(validIds)
    }

    var statusFilter by remember { mutableStateOf(TaskStatusFilter.ALL) }
    var kindFilter by remember { mutableStateOf(TaskKindFilter.ALL) }
    var accountFilterId by remember { mutableStateOf<String?>(null) }
    var showAccountMenu by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }

    // Keep accountFilterId valid only while the account still exists (not tied to quota availability).
    LaunchedEffect(validIds, accountFilterId) {
        if (accountFilterId != null && accountFilterId !in validIds) accountFilterId = null
    }

    val activeJobs = remember(queue) { queue.filter { it.status.isActive } }
    val runningJob = remember(queue) { queue.firstOrNull { it.status == TaskJobStatus.RUNNING } }
    val hasQueued = remember(queue) { queue.any { it.status == TaskJobStatus.QUEUED } }
    val hasPaused = remember(queue) { queue.any { it.status == TaskJobStatus.PAUSED } }

    // Start the next queued job strictly one at a time (6 GB RAM friendly; zero duplicate runs).
    LaunchedEffect(runningJob?.id, hasQueued, accounts) {
        if (runningJob == null && hasQueued) {
            registry.startNext()
        }
    }

    val nowMs = System.currentTimeMillis()
    val overview = remember(cache, validIds, queue, history) {
        computeTaskOverview(cache, validIds, queue, history)
    }
    val filteredRows = remember(cache, validAccounts, statusFilter, kindFilter, accountFilterId, nowMs) {
        buildFilteredTaskRows(cache, validAccounts, statusFilter, kindFilter, accountFilterId, nowMs)
    }

    val days = remember(filteredRows) {
        filteredRows
            .sortedWith(compareBy({ dayOrder(it.task) }, { it.task.next.substringAfterLast(' ').padStart(5, '0') }))
            .groupBy { dayLabel(it.task) }
    }

    val c = MaterialTheme.colorScheme
    val t = MaterialTheme.typography

    Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Tugas", Modifier.weight(1f), style = t.headlineSmall)
        if (runningJob != null || hasQueued) {
            TextButton({ registry.pauseAll() }) { Text("Jeda") }
        } else if (hasPaused) {
            TextButton({ registry.resumeAll() }) { Text("Lanjutkan") }
        }
        if (activeJobs.isNotEmpty()) {
            TextButton({ registry.cancelAll() }) { Text("Batal", color = c.error) }
        }
        TextButton(
            onClick = { registry.enqueueAll(accounts) },
            enabled = accounts.isNotEmpty() && activeJobs.count { it.accountId in syncableIds } < accounts.size,
        ) {
            Text(if (cache.isEmpty()) "Baca jadwal" else "Perbarui")
        }
    }

    if (runningJob != null) LinearProgressIndicator(Modifier.fillMaxWidth())

    Box(Modifier.weight(1f).fillMaxWidth()) {
        if (runningJob != null) key(runningJob.id, runningJob.runToken) {
            val session = remember { Session(context, runningJob.accountId) {} }
            SessionPage(session, desktop = true)
            DisposableEffect(runningJob.id, runningJob.runToken) {
                onDispose {
                    registry.pauseIfRunning(runningJob.id, runningJob.runToken)
                }
            }
            LaunchedEffect(session, runningJob.id, runningJob.runToken) {
                try {
                    val result = session.tasks()
                    if (result != null) {
                        val applied = registry.complete(runningJob.id, runningJob.runToken, result)
                        if (applied && prefs?.getBoolean("alerts", false) == true && result.isNotEmpty()) {
                            alert(context, "Jadwal ${runningJob.accountName} diperbarui: ${result.size} tugas.")
                        }
                    } else {
                        val failed = registry.fail(runningJob.id, runningJob.runToken, "Jadwal belum terbaca. Periksa halaman Muse.")
                        if (failed && prefs?.getBoolean("alerts", false) == true) {
                            alert(context, "Gagal membaca jadwal ${runningJob.accountName}.")
                        }
                    }
                } catch (e: CancellationException) {
                    registry.pauseIfRunning(runningJob.id, runningJob.runToken)
                    throw e
                } catch (e: Exception) {
                    registry.fail(runningJob.id, runningJob.runToken, e.message ?: "Gagal membaca jadwal.")
                }
            }
        }

        LazyColumn(contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item(key = "disclaimer") {
                Text(
                    "Tugas terjadwal dijalankan oleh server Muse. Sinkronisasi di aplikasi ini hanya berjalan saat aplikasi dibuka (tanpa cron latar belakang).",
                    style = t.bodySmall,
                    color = c.onSurfaceVariant,
                )
            }

            item(key = "overview") {
                Surface(shape = MaterialTheme.shapes.medium, color = c.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        OverviewStat("Aktif", overview.scheduledActive)
                        OverviewStat("Dijeda", overview.scheduledPaused)
                        OverviewStat("Antre", overview.jobsQueued + overview.jobsActive)
                        OverviewStat("Selesai", overview.jobsCompleted)
                        OverviewStat("Gagal", overview.jobsFailed, isError = overview.jobsFailed > 0)
                    }
                }
            }

            if (activeJobs.isNotEmpty()) {
                item(key = "queue-header") {
                    Text("Antrean sinkronisasi (${activeJobs.size})", style = t.titleSmall, fontWeight = FontWeight.SemiBold)
                }
                items(activeJobs, key = { "job-${it.id}" }) { job ->
                    val pos = queuePositionOf(queue, job.id) ?: 0
                    Surface(shape = MaterialTheme.shapes.medium, color = c.surface, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("#$pos", style = t.titleSmall, color = c.primary, fontWeight = FontWeight.Bold)
                            Column(Modifier.weight(1f)) {
                                Text(job.accountName.ifBlank { job.accountId }, style = t.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${job.status.label} · percobaan #${job.attempt} · ${formatTaskTimestamp(job.createdAtMs)}",
                                    style = t.bodySmall,
                                    color = c.onSurfaceVariant,
                                )
                            }
                            if (job.status == TaskJobStatus.PAUSED) {
                                TextButton({ registry.resume(job.id) }) { Text("Lanjut") }
                            } else {
                                TextButton({ registry.pause(job.id) }) { Text("Jeda") }
                            }
                            TextButton({ registry.cancel(job.id) }) { Text("Batal", color = c.error) }
                        }
                    }
                }
            }

            if (accounts.isNotEmpty()) {
                item(key = "filters") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TaskStatusFilter.entries.forEach { f ->
                                FilterChip(
                                    selected = statusFilter == f,
                                    onClick = { statusFilter = f },
                                    label = { Text(f.label) },
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            TaskKindFilter.entries.forEach { f ->
                                FilterChip(
                                    selected = kindFilter == f,
                                    onClick = { kindFilter = f },
                                    label = { Text(f.label) },
                                )
                            }
                            Box {
                                val selectedName = validAccounts.firstOrNull { it.id == accountFilterId }?.name ?: "Semua akun"
                                TextButton({ showAccountMenu = true }) {
                                    Text(selectedName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                DropdownMenu(showAccountMenu, { showAccountMenu = false }) {
                                    DropdownMenuItem({ Text("Semua akun") }, { accountFilterId = null; showAccountMenu = false })
                                    validAccounts.forEach { a ->
                                        DropdownMenuItem({ Text(a.name) }, { accountFilterId = a.id; showAccountMenu = false })
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (validAccounts.isEmpty()) {
                item(key = "no-accounts") { Text("Masuk ke akun Muse untuk melihat jadwal.", color = c.onSurfaceVariant) }
            } else if (filteredRows.isEmpty()) {
                item(key = "empty-tasks") {
                    Text(
                        if (cache.isEmpty()) "Belum ada jadwal tersimpan. Ketuk Baca jadwal untuk menyinkronkan."
                        else "Tidak ada tugas yang cocok dengan filter.",
                        style = t.bodySmall,
                        color = c.onSurfaceVariant,
                    )
                }
            }

            days.forEach { (day, list) ->
                item(key = "hari-$day") { Text(day, style = t.titleMedium) }
                itemsIndexed(list, key = { idx, row -> "${row.accountId}-${row.task.title}-${row.task.next}-$idx" }) { index, row ->
                    val account = validAccounts.firstOrNull { it.id == row.accountId } ?: return@itemsIndexed
                    Surface(onClick = { open(account.id) }, shape = MaterialTheme.shapes.large, modifier = Modifier.rise(index).fillMaxWidth()) {
                        Row(
                            Modifier.padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (!row.task.paused) {
                                Text(
                                    row.task.next.substringAfterLast(' '),
                                    Modifier.width(58.dp),
                                    maxLines = 1,
                                    style = t.titleMedium,
                                )
                            }
                            AccountAvatar(account, around = c.surface)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(row.task.title, style = t.titleSmall)
                                Text(
                                    listOf(account.name, row.kind.label, row.task.repeat).filter { it.isNotBlank() }.joinToString(" · "),
                                    style = t.bodySmall,
                                    color = c.onSurfaceVariant,
                                )
                                Text(
                                    "Berikutnya: ${formatNextRunHint(row.task, row.updatedAtMs, row.zoneId, nowMs)}",
                                    style = t.labelSmall,
                                    color = if (row.stale) c.error else c.onSurfaceVariant,
                                )
                                Text(
                                    "Dibaca: ${formatTaskTimestamp(row.updatedAtMs, row.zoneId)}",
                                    style = t.labelSmall,
                                    color = c.onSurfaceVariant,
                                )
                            }
                            Text(
                                if (row.task.paused) "Dijeda" else "Aktif",
                                style = t.labelSmall,
                                color = if (row.task.paused) c.onSurfaceVariant else c.primary,
                            )
                        }
                    }
                }
            }

            if (validAccounts.isNotEmpty()) {
                item(key = "account-status-header") {
                    Text("Status per akun", style = t.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
                }
                items(validAccounts, key = { "acct-${it.id}" }) { a ->
                    val cached = cache[a.id]
                    val activeJob = activeJobs.firstOrNull { it.accountId == a.id }
                    val lastHistory = history.firstOrNull { it.accountId == a.id }
                    val canSync = a.id in syncableIds
                    val statusLine = when {
                        activeJob != null -> "${activeJob.status.label} (posisi #${queuePositionOf(queue, activeJob.id) ?: 1})"
                        cached != null -> {
                            val staleTag = if (isTaskCacheStale(cached.updatedAtMs, nowMs)) " · usang" else ""
                            val syncNote = if (!canSync) " · kuota belum tersedia" else ""
                            "${cached.items.size} tugas · dibaca ${formatTaskTimestamp(cached.updatedAtMs, cached.zoneId)}$staleTag$syncNote"
                        }
                        !canSync -> if (a.login) "Perlu masuk untuk menyinkronkan." else "Menunggu status kuota."
                        lastHistory?.status == TaskJobStatus.FAILED -> "Gagal: ${lastHistory.error}"
                        else -> "Belum diperiksa."
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(a.name, style = t.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(statusLine, style = t.bodySmall, color = if (lastHistory?.status == TaskJobStatus.FAILED && cached == null) c.error else c.onSurfaceVariant)
                        }
                        if (activeJob == null && canSync) {
                            TextButton({ registry.enqueueAccount(a) }) { Text("Sinkronkan") }
                        }
                    }
                }
            }

            item(key = "history-header") {
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Riwayat sinkronisasi (${history.size})", Modifier.weight(1f), style = t.titleSmall, fontWeight = FontWeight.SemiBold)
                    if (history.isNotEmpty()) {
                        TextButton({ showHistory = !showHistory }) { Text(if (showHistory) "Sembunyikan" else "Tampilkan") }
                    }
                }
            }

            if (showHistory && history.isNotEmpty()) {
                item(key = "history-clear") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton({ registry.clearHistory() }) { Text("Bersihkan riwayat", color = c.error) }
                    }
                }
                items(history, key = { "hist-${it.id}" }) { h ->
                    val canRetry = (h.status == TaskJobStatus.FAILED || h.status == TaskJobStatus.CANCELLED) &&
                        h.accountId in syncableIds && activeJobs.none { it.accountId == h.accountId }
                    Surface(shape = MaterialTheme.shapes.medium, color = c.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(h.accountName.ifBlank { h.accountId }, Modifier.weight(1f), style = t.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    h.status.label,
                                    style = t.labelSmall,
                                    color = if (h.status == TaskJobStatus.FAILED) c.error else if (h.status == TaskJobStatus.COMPLETED) c.primary else c.onSurfaceVariant,
                                )
                            }
                            Text(
                                "Dibuat: ${formatTaskTimestamp(h.createdAtMs)} · Mulai: ${formatTaskTimestamp(h.startedAtMs ?: 0L)} · Selesai: ${formatTaskTimestamp(h.finishedAtMs ?: 0L)}",
                                style = t.labelSmall,
                                color = c.onSurfaceVariant,
                            )
                            if (h.error.isNotBlank()) {
                                Text(h.error, style = t.bodySmall, color = c.error)
                            }
                            if (canRetry) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    TextButton({
                                        val name = validAccounts.firstOrNull { it.id == h.accountId }?.name
                                        registry.retry(h.id, accountNameOverride = name)
                                    }) { Text("Ulangi") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OverviewStat(label: String, value: Int, isError: Boolean = false) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            value.toString(),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** "Tomorrow 13.15" menjadi "Besok". Jadwal dibaca saat itu juga, jadi tidak perlu dihitung ulang. */
internal fun dayLabel(row: Scheduled): String {
    if (row.paused) return "Dijeda"
    val day = row.next.substringBeforeLast(' ', "").removeSuffix(" at").trimEnd(',')
    return when (day.lowercase()) {
        "" -> "Lainnya"
        "today" -> "Hari ini"
        "tomorrow" -> "Besok"
        "mon" -> "Senin"
        "tue" -> "Selasa"
        "wed" -> "Rabu"
        "thu" -> "Kamis"
        "fri" -> "Jumat"
        "sat" -> "Sabtu"
        "sun" -> "Minggu"
        else -> day
    }
}

private fun dayOrder(row: Scheduled, today: Int = java.time.LocalDate.now().dayOfWeek.value): Int {
    val week = listOf("Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu", "Minggu")
    return when (val label = dayLabel(row)) {
        "Hari ini" -> 0
        "Besok" -> 1
        "Dijeda" -> 100
        "Lainnya" -> 90
        in week -> 2 + Math.floorMod(week.indexOf(label) + 1 - today - 2, 7)
        else -> 20
    }
}

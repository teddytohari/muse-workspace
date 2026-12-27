package id.ncholis.muse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskManagerTest {
    private fun account(id: String, name: String) = Account(
        id = id,
        name = name,
        tags = "",
        pinned = false,
        quota = "Sisa 80%",
        extra = -1,
        reset = "",
        time = 0L,
    )

    @Test fun enqueueStartCompletePersistsCacheAndHistory() {
        var now = 1_766_822_400_000L
        var savedCache: Map<String, CachedAccountTasks> = emptyMap()
        var savedHistory: List<TaskJobRecord> = emptyList()
        val registry = TaskRegistry(
            nowProvider = { now },
            zoneProvider = { "Asia/Jakarta" },
            onPersistCache = { savedCache = it },
            onPersistHistory = { savedHistory = it },
        )

        val added = registry.enqueueAll(listOf(account("a1", "Utama")))
        assertEquals(1, added.size)
        assertEquals(TaskJobStatus.QUEUED, added[0].status)

        now += 1_000L
        val started = registry.startNext()!!
        assertEquals(TaskJobStatus.RUNNING, started.status)
        assertEquals(1_766_822_401_000L, started.startedAtMs)

        now += 4_000L
        val items = listOf(Scheduled("Cek laporan", "Tomorrow 09.00", "Daily", false))
        assertTrue(registry.complete(started.id, started.runToken, items))
        assertTrue(registry.queueFlow.value.isEmpty())
        assertEquals(1, savedCache["a1"]?.items?.size)
        assertEquals("Asia/Jakarta", savedCache["a1"]?.zoneId)
        assertEquals(TaskJobStatus.COMPLETED, savedHistory[0].status)
        assertEquals(1_766_822_400_000L, savedHistory[0].createdAtMs)
        assertEquals(1_766_822_401_000L, savedHistory[0].startedAtMs)
        assertEquals(1_766_822_405_000L, savedHistory[0].finishedAtMs)
    }

    @Test fun emptyAccountTaskListStillUpdatesCacheTimestamp() {
        val registry = TaskRegistry(nowProvider = { 5_000L }, zoneProvider = { "UTC" })
        registry.enqueueAccount(account("a1", "Kosong"))
        val started = registry.startNext()!!
        assertTrue(registry.complete(started.id, started.runToken, emptyList()))
        assertNotNull(registry.cacheFlow.value["a1"])
        assertTrue(registry.cacheFlow.value["a1"]!!.items.isEmpty())
        assertEquals(5_000L, registry.cacheFlow.value["a1"]!!.updatedAtMs)
        assertEquals(0, registry.activeScheduledCount(setOf("a1")))
    }

    @Test fun failedRefreshPreservesOldCacheAndSupportsIdempotentRetry() {
        var now = 10_000L
        val registry = TaskRegistry(nowProvider = { now }, zoneProvider = { "UTC" })
        val acc = account("a1", "Kerja")
        registry.enqueueAccount(acc)
        val ok = registry.startNext()!!
        registry.complete(ok.id, ok.runToken, listOf(Scheduled("Ringkas email", "Today 10.00", "Daily", false)))

        now = 20_000L
        registry.enqueueAccount(acc)
        val second = registry.startNext()!!
        assertTrue(registry.fail(second.id, second.runToken, "timeout token=rahasia123"))
        assertEquals(1, registry.cacheFlow.value["a1"]?.items?.size)
        val failed = registry.historyFlow.value.first()
        assertEquals(TaskJobStatus.FAILED, failed.status)
        assertFalse(failed.error.contains("rahasia123"))
        assertTrue(failed.error.contains("Waktu baca"))

        val retried = registry.retry(failed.id)
        assertNotNull(retried)
        assertEquals(2, retried!!.attempt)
        // Retrying again while active is blocked (no duplicate).
        assertNull(registry.retry(failed.id))
        // Cannot retry a COMPLETED job.
        val completed = registry.historyFlow.value.first { it.status == TaskJobStatus.COMPLETED }
        assertNull(registry.retry(completed.id))
    }

    @Test fun duplicateExecutionIsPreventedAcrossQueueAndStart() {
        val registry = TaskRegistry()
        val a1 = account("a1", "Satu")
        val a2 = account("a2", "Dua")
        assertEquals(2, registry.enqueueAll(listOf(a1, a2, a1)).size)
        assertEquals(0, registry.enqueueAll(listOf(a1)).size)
        val running = registry.startNext()!!
        assertEquals("a1", running.accountId)
        // Second startNext must not run concurrently while a1 is still RUNNING.
        assertNull(registry.startNext())
        assertNull(registry.enqueueAccount(a1))
        assertEquals(1, queuePositionOf(registry.queueFlow.value, running.id))
        assertEquals(2, queuePositionOf(registry.queueFlow.value, registry.queueFlow.value[1].id))
    }

    @Test fun pauseResumeAndPauseIfRunningPreventStaleCompletion() {
        val registry = TaskRegistry()
        registry.enqueueAccount(account("a1", "Satu"))
        val running = registry.startNext()!!
        assertTrue(registry.pause(running.id))
        assertEquals(TaskJobStatus.PAUSED, registry.queueFlow.value[0].status)
        // Stale completion from before pause must be rejected.
        assertFalse(registry.complete(running.id, running.runToken, listOf(Scheduled("X", "Today 12.00", "", false))))
        assertTrue(registry.resume(running.id))
        val resumed = registry.startNext()!!
        assertTrue(registry.pauseIfRunning(resumed.id, resumed.runToken))
        assertFalse(registry.fail(resumed.id, resumed.runToken, "late error"))
        // Mismatched token must not pause a newer run.
        assertTrue(registry.resume(resumed.id))
        val latest = registry.startNext()!!
        assertFalse(registry.pauseIfRunning(latest.id, resumed.runToken))
        assertEquals(TaskJobStatus.RUNNING, registry.queueFlow.value[0].status)
    }

    @Test fun cancelWhileRunningAndCancelVsCompletionRaceAreAtomic() {
        val r1 = TaskRegistry()
        r1.enqueueAccount(account("a1", "Satu"))
        val run1 = r1.startNext()!!
        assertTrue(r1.cancel(run1.id))
        assertFalse(r1.complete(run1.id, run1.runToken, listOf(Scheduled("Late", "Today 10.00", "", false))))
        assertEquals(TaskJobStatus.CANCELLED, r1.historyFlow.value.first().status)
        assertTrue(r1.cacheFlow.value.isEmpty())

        val r2 = TaskRegistry()
        r2.enqueueAccount(account("a2", "Dua"))
        val run2 = r2.startNext()!!
        assertTrue(r2.complete(run2.id, run2.runToken, listOf(Scheduled("Done", "Today 10.00", "", false))))
        assertFalse(r2.cancel(run2.id))
        assertEquals(TaskJobStatus.COMPLETED, r2.historyFlow.value.first().status)
        assertEquals(1, r2.cacheFlow.value["a2"]?.items?.size)
    }

    @Test fun restartRecoveryMarksRunningAsFailedAndKeepsQueuedPaused() {
        val registry = TaskRegistry(nowProvider = { 99_000L })
        val cached = mapOf(
            "a1" to CachedAccountTasks("a1", listOf(Scheduled("T1", "Today 09.00", "Daily", false)), 50_000L, "UTC"),
        )
        val persistedQueue = listOf(
            TaskJobRecord("j-run", "a1", "Satu", TaskJobStatus.RUNNING, createdAtMs = 1_000L, startedAtMs = 2_000L, runToken = 5L),
            TaskJobRecord("j-q", "a2", "Dua", TaskJobStatus.QUEUED, createdAtMs = 3_000L, runToken = 6L),
            TaskJobRecord("j-dup", "a2", "Dua", TaskJobStatus.PAUSED, createdAtMs = 4_000L, runToken = 7L),
        )
        registry.restore(cached, persistedQueue, emptyList())
        assertEquals(1, registry.cacheFlow.value.size)
        // Interrupted RUNNING moved to history as FAILED.
        assertEquals(1, registry.historyFlow.value.size)
        assertEquals(TaskJobStatus.FAILED, registry.historyFlow.value[0].status)
        assertEquals(99_000L, registry.historyFlow.value[0].finishedAtMs)
        // QUEUED converted to PAUSED and duplicate a2 dropped (never auto-runs on startup).
        assertEquals(1, registry.queueFlow.value.size)
        assertEquals(TaskJobStatus.PAUSED, registry.queueFlow.value[0].status)
        assertNull(registry.startNext())
    }

    @Test fun timestampTimezoneStaleAndFilteringWorkAccurately() {
        val baseMs = 1_766_822_400_000L // 2025-12-27 08:00 UTC
        val formattedUtc = formatTaskTimestamp(baseMs, "UTC")
        val formattedWib = formatTaskTimestamp(baseMs, "Asia/Jakarta")
        assertTrue(formattedUtc.contains("08:00") && formattedUtc.contains("(UTC)"))
        assertTrue(formattedWib.contains("15:00") && formattedWib.contains("(Asia/Jakarta)"))
        assertFalse(isTaskCacheStale(baseMs, baseMs + TASK_STALE_MS))
        assertTrue(isTaskCacheStale(baseMs, baseMs + TASK_STALE_MS + 1L))

        val hint = formatNextRunHint(Scheduled("T", "Tomorrow 09.00", "Daily", false), baseMs, "Asia/Jakarta", baseMs)
        assertTrue(hint.contains("Besok") && hint.contains("09.00") && hint.contains("Asia/Jakarta"))

        val accounts = listOf(account("a1", "Utama"), account("a2", "Kedua"))
        val cache = mapOf(
            "a1" to CachedAccountTasks(
                "a1",
                listOf(
                    Scheduled("Harian", "Today 09.00", "Daily", false),
                    Scheduled("Sekali", "Tomorrow 11.00", "", false),
                ),
                baseMs,
                "UTC",
            ),
            "a2" to CachedAccountTasks(
                "a2",
                listOf(Scheduled("Dijeda", "Today 12.00", "", true)),
                baseMs,
                "UTC",
            ),
            "deleted" to CachedAccountTasks(
                "deleted",
                listOf(Scheduled("Orphan", "Today 12.00", "Daily", false)),
                baseMs,
                "UTC",
            ),
        )
        assertEquals(3, buildFilteredTaskRows(cache, accounts, TaskStatusFilter.ALL, TaskKindFilter.ALL, null, baseMs).size)
        assertEquals(2, buildFilteredTaskRows(cache, accounts, TaskStatusFilter.ACTIVE, TaskKindFilter.ALL, null, baseMs).size)
        assertEquals(1, buildFilteredTaskRows(cache, accounts, TaskStatusFilter.PAUSED, TaskKindFilter.ALL, null, baseMs).size)
        assertEquals(1, buildFilteredTaskRows(cache, accounts, TaskStatusFilter.ALL, TaskKindFilter.RECURRING, null, baseMs).size)
        assertEquals(2, buildFilteredTaskRows(cache, accounts, TaskStatusFilter.ALL, TaskKindFilter.ONE_TIME, null, baseMs).size)
        assertEquals(1, buildFilteredTaskRows(cache, accounts, TaskStatusFilter.ALL, TaskKindFilter.ALL, "a2", baseMs).size)

        val overview = computeTaskOverview(cache, setOf("a1", "a2"), emptyList(), emptyList())
        assertEquals(2, overview.scheduledActive)
        assertEquals(1, overview.scheduledPaused)
    }

    @Test fun pruneOrphanAccountsRemovesDeletedCacheWithoutTouchingRunningJob() {
        val registry = TaskRegistry()
        registry.enqueueAll(listOf(account("keep", "Keep"), account("gone", "Gone")))
        val running = registry.startNext()!!
        assertEquals("keep", running.accountId)
        registry.pruneOrphanAccounts(setOf("keep"))
        assertEquals(listOf("keep"), registry.queueFlow.value.map { it.accountId })
    }

    @Test fun validAccountWithNullQuotaRetainsCacheAndMatchesDiagnostics() {
        val registry = TaskRegistry(nowProvider = { 10_000L }, zoneProvider = { "UTC" })
        val connected = account("connected", "Aktif")
        val unknownQuota = Account(
            id = "null-quota",
            name = "Kuota Belum Terbaca",
            tags = "",
            pinned = false,
            quota = "Belum diperiksa",
            extra = -1,
            reset = "",
            time = 0L,
        )
        assertNull(unknownQuota.percent)

        // Seed cache for both accounts, plus a paused job for unknownQuota and a deleted orphan.
        registry.enqueueAccount(connected)
        val cRun = registry.startNext()!!
        registry.complete(cRun.id, cRun.runToken, listOf(Scheduled("T1", "Today 09.00", "Daily", false)))

        registry.enqueueAccount(unknownQuota)
        val uRun = registry.startNext()!!
        registry.complete(uRun.id, uRun.runToken, listOf(Scheduled("T2", "Tomorrow 10.00", "Daily", false)))
        val uPaused = registry.enqueueAccount(unknownQuota)!!
        registry.pause(uPaused.id)

        registry.enqueueAccount(account("deleted", "Terhapus"))
        val dRun = registry.startNext()!!
        registry.complete(dRun.id, dRun.runToken, listOf(Scheduled("Orphan", "Today 11.00", "Daily", false)))

        // Prune strictly by account existence (allIds), NOT by quota availability.
        val allIds = setOf(connected.id, unknownQuota.id)
        registry.pruneOrphanAccounts(allIds)

        assertTrue(registry.cacheFlow.value.containsKey("connected"))
        assertTrue(registry.cacheFlow.value.containsKey("null-quota"))
        assertFalse(registry.cacheFlow.value.containsKey("deleted"))
        assertEquals(listOf("null-quota"), registry.queueFlow.value.map { it.accountId })

        val diag = registry.diagnosticsSummary(allIds, nowMs = 10_000L)
        assertEquals(2, registry.activeScheduledCount(allIds))
        assertEquals(2, diag.scheduledActive)
        assertEquals(1, diag.jobsPaused)
    }
}

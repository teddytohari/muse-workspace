package id.ncholis.muse

import java.io.EOFException
import java.io.File
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadManagerTest {
    @Test fun downloadCompletesWithAccurateProgressSpeedEtaAndMetadata() {
        var now = 1_000L
        val persisted = mutableListOf<List<DownloadRecord>>()
        val registry = DownloadRegistry(nowProvider = { now }, onPersist = { persisted += it })

        val started = registry.enqueue(id = "dl-1", fileName = "video.mp4", mime = "video/mp4", totalBytes = 10_000L)
        assertEquals(DownloadStatus.QUEUED, started.status)

        now = 1_100L
        assertTrue(registry.markDownloading("dl-1", 10_000L))
        now = 2_100L
        assertTrue(registry.updateProgress("dl-1", 4_000L, 10_000L, elapsedMs = 1_000L))
        val mid = registry.find("dl-1")!!
        assertEquals(DownloadStatus.DOWNLOADING, mid.status)
        assertEquals(40, computeProgressPercent(mid.bytesDownloaded, mid.totalBytes))
        assertEquals(4_000L, mid.speedBytesPerSec)
        assertEquals(2L, mid.etaSeconds)
        assertTrue(downloadProgressLine(mid).contains("40%"))
        assertTrue(downloadProgressLine(mid).contains("sisa 2 dtk"))

        now = 3_500L
        assertTrue(registry.markCompleted("dl-1", "video.mp4", "video/mp4", 10_000L, "content://downloads/1"))
        val done = registry.find("dl-1")!!
        assertEquals(DownloadStatus.COMPLETED, done.status)
        assertEquals(10_000L, done.bytesDownloaded)
        assertEquals(10_000L, done.totalBytes)
        assertEquals("content://downloads/1", done.uri)
        assertEquals(1, persisted.size)
    }

    @Test fun downloadFailureStoresFriendlyErrorAndClearsActiveState() {
        val registry = DownloadRegistry()
        val rec = registry.enqueue(id = "dl-fail", fileName = "doc.pdf", mime = "application/pdf")
        assertTrue(registry.markDownloading(rec.id))
        assertTrue(registry.markFailed(rec.id, "Koneksi terputus sebelum file selesai diunduh."))
        val failed = registry.find(rec.id)!!
        assertEquals(DownloadStatus.FAILED, failed.status)
        assertEquals("Koneksi terputus sebelum file selesai diunduh.", failed.error)
        assertEquals("", failed.uri)
        assertFalse(registry.markCompleted(rec.id, "doc.pdf", "application/pdf", 100L, "content://x"))
    }

    @Test fun cancelWhileDownloadingCancelsJobAndBlocksFurtherProgress() {
        val registry = DownloadRegistry()
        val rec = registry.enqueue(id = "dl-cancel", fileName = "big.bin")
        val job: CompletableJob = Job()
        registry.attachJob(rec.id, job)
        assertTrue(registry.markDownloading(rec.id, totalBytes = 100_000L))
        assertTrue(registry.cancel(rec.id))
        assertTrue(job.isCancelled)
        assertEquals(DownloadStatus.CANCELLED, registry.find(rec.id)!!.status)
        assertFalse(registry.updateProgress(rec.id, 50_000L, 100_000L, 1_000L))
        assertFalse(registry.cancel(rec.id))
    }

    @Test fun cancelVsCompletionRaceIsAtomicAndConsistent() {
        val r1 = DownloadRegistry()
        r1.enqueue(id = "race-1", fileName = "a.mp4")
        r1.markDownloading("race-1", 1024L)
        assertTrue(r1.cancel("race-1"))
        assertFalse(r1.markCompleted("race-1", "a.mp4", "video/mp4", 1024L, "content://done"))
        assertEquals(DownloadStatus.CANCELLED, r1.find("race-1")!!.status)
        assertEquals("", r1.find("race-1")!!.uri)

        val r2 = DownloadRegistry()
        r2.enqueue(id = "race-2", fileName = "b.mp4")
        r2.markDownloading("race-2", 1024L)
        assertTrue(r2.markCompleted("race-2", "b.mp4", "video/mp4", 1024L, "content://done"))
        assertFalse(r2.cancel("race-2"))
        assertEquals(DownloadStatus.COMPLETED, r2.find("race-2")!!.status)
        assertEquals("content://done", r2.find("race-2")!!.uri)
    }

    @Test fun emptyFileDownloadCompletesAt100Percent() {
        assertEquals(100, computeProgressPercent(0L, 0L))
        val registry = DownloadRegistry()
        registry.enqueue(id = "dl-empty", fileName = "kosong.txt", mime = "text/plain", totalBytes = 0L)
        registry.markDownloading("dl-empty", 0L)
        assertTrue(registry.markCompleted("dl-empty", "kosong.txt", "text/plain", 0L, "content://empty"))
        val done = registry.find("dl-empty")!!
        assertEquals(DownloadStatus.COMPLETED, done.status)
        assertEquals(0L, done.bytesDownloaded)
        assertEquals(0L, done.totalBytes)
    }

    @Test fun largeFileProgressSpeedAndEtaCalculateAccuratelyWithoutOverflow() {
        val maxMedia = 128L * 1024L * 1024L
        val downloaded = 64L * 1024L * 1024L
        assertEquals(50, computeProgressPercent(downloaded, maxMedia))
        val (speed, eta) = computeSpeedAndEta(downloaded, maxMedia, elapsedMs = 8_000L)
        assertEquals(8L * 1024L * 1024L, speed)
        assertEquals(8L, eta)
        assertEquals("128 MB", formatBytes(maxMedia))
        assertEquals("1 mnt 5 dtk", formatEta(65L))
        assertEquals(0L to null, computeSpeedAndEta(downloaded, maxMedia, elapsedMs = 100L))
        assertNull(computeProgressPercent(1024L, -1L))
    }

    @Test fun unicodeFileNameSurvivesProgressAndHistoryRoundTrip() {
        val unicodeName = "Laporan Café 日本語 🚀.pdf"
        val registry = DownloadRegistry()
        registry.enqueue(id = "dl-uni", fileName = unicodeName, mime = "application/pdf", totalBytes = 2048L)
        registry.markCompleted("dl-uni", unicodeName, "application/pdf", 2048L, "content://uni/1")
        val done = registry.find("dl-uni")!!
        assertEquals(unicodeName, done.fileName)
        assertTrue(downloadProgressLine(done).contains("2.0 KB"))
    }

    @Test fun friendlyDownloadErrorMapsNetworkTimeoutsAndDisconnects() {
        assertTrue(friendlyDownloadError(SocketTimeoutException("timeout")).contains("batas waktu"))
        assertTrue(friendlyDownloadError(UnknownHostException("offline")).contains("tidak terjangkau"))
        assertTrue(friendlyDownloadError(EOFException("eof")).contains("terputus"))
        assertEquals("Ukuran media maksimal 128 MB.", friendlyDownloadError(IllegalArgumentException("Ukuran media maksimal 128 MB.")))
    }

    @Test fun cleanupNeverDeletesActiveOrUnrelatedTmpFiles() {
        val tempRoot = Files.createTempDirectory("muse-dl-test-active").toFile()
        try {
            val now = 10_000_000L
            val staleTime = now - (2 * DOWNLOAD_STALE_TEMP_MS)
            val activeOwned = createOwnedTempFile(tempRoot, "active1").apply {
                writeText("downloading")
                setLastModified(staleTime)
            }
            val unrelatedTmp = File(tempRoot, "other-app-cache.tmp").apply {
                writeText("keep-me")
                setLastModified(staleTime)
            }
            val freshOwned = createOwnedTempFile(tempRoot, "fresh1").apply {
                writeText("recent")
                setLastModified(now - 5_000L)
            }
            val result = cleanupStaleTempFiles(
                cacheDir = tempRoot,
                activePaths = setOf(activeOwned.canonicalPath),
                nowMs = now,
            )
            assertEquals(0, result.deletedCount)
            assertEquals(1, result.skippedActive)
            assertTrue(activeOwned.exists())
            assertTrue(unrelatedTmp.exists())
            assertTrue(freshOwned.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test fun cleanupRemovesOnlyStaleOwnedAndLegacyMediaTempFiles() {
        val tempRoot = Files.createTempDirectory("muse-dl-test-stale").toFile()
        try {
            val now = 10_000_000L
            val staleTime = now - (2 * DOWNLOAD_STALE_TEMP_MS)
            val staleOwned = createOwnedTempFile(tempRoot, "stale-1").apply {
                writeBytes(ByteArray(128))
                setLastModified(staleTime)
            }
            val staleLegacy = File(tempRoot, "muse-media-12345.tmp").apply {
                writeBytes(ByteArray(64))
                setLastModified(staleTime)
            }
            val activeLegacy = File(tempRoot, "muse-media-active.tmp").apply {
                writeBytes(ByteArray(32))
                setLastModified(staleTime)
            }
            val unrelatedTmp = File(tempRoot, "random.tmp").apply {
                writeBytes(ByteArray(16))
                setLastModified(staleTime)
            }
            val result = cleanupStaleTempFiles(
                cacheDir = tempRoot,
                activePaths = setOf(activeLegacy.canonicalPath),
                nowMs = now,
            )
            assertEquals(2, result.deletedCount)
            assertEquals(192L, result.deletedBytes)
            assertEquals(1, result.skippedActive)
            assertEquals(0, result.failedCount)
            assertFalse(staleOwned.exists())
            assertFalse(staleLegacy.exists())
            assertTrue(activeLegacy.exists())
            assertTrue(unrelatedTmp.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test fun historyPersistsTerminalRecordsCapsAtLimitAndNeverRemovesActive() {
        var now = 1_000L
        val registry = DownloadRegistry(maxHistory = 3, nowProvider = { now })
        val active = registry.enqueue(id = "keep-active", fileName = "aktif.mp4")
        registry.markDownloading(active.id, 100L)

        repeat(5) { idx ->
            now += 100L
            val id = "done-$idx"
            registry.enqueue(id = id, fileName = "file-$idx.png")
            registry.markCompleted(id, "file-$idx.png", "image/png", idx.toLong(), "content://f/$idx")
        }
        val snap = registry.snapshot()
        assertEquals(4, snap.size)
        assertEquals("keep-active", snap.first().id)
        assertEquals(listOf("done-4", "done-3", "done-2"), snap.drop(1).map { it.id })

        assertFalse(registry.removeHistory("keep-active"))
        assertTrue(registry.removeHistory("done-3"))
        assertEquals(listOf("keep-active", "done-4", "done-2"), registry.snapshot().map { it.id })
        registry.clearTerminalHistory()
        assertEquals(listOf("keep-active"), registry.snapshot().map { it.id })
    }

    @Test fun mediaUrlAllowlistPreservesExistingSecurityChecks() {
        assertNotNull(mediaUrl("https://muse.ai/files/a.mp4"))
        assertNotNull(mediaUrl("https://scontent.fbcdn.net/v/video.mp4"))
        assertNotNull(mediaUrl("https://cdn.cdninstagram.com/image.webp"))
        assertNull(mediaUrl("http://muse.ai/files/a.mp4"))
        assertNull(mediaUrl("https://evil.example.com/a.mp4"))
        assertNull(mediaUrl("https://user:pass@muse.ai/a.mp4"))
        assertNull(mediaUrl("https://muse.ai:8443/a.mp4"))
    }
}

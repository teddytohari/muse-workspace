package id.ncholis.muse

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsTest {
    private fun baseSnapshot(
        accountCount: Int = 0,
        hasDefault: Boolean = false,
        namedCount: Int = 0,
        removedPending: Int = 0,
        vpnActive: Boolean = false,
        vpnBlocked: Boolean = false,
        downloadsActive: Int = 0,
        downloadsFailed: Int = 0,
        activeWebViews: Int = 0,
        lowMemory: Boolean? = false,
        legacyCount: Int = 0,
    ) = DiagnosticsSnapshot(
        capturedAtMs = 1_766_822_400_000L,
        appVersion = "0.1.0-beta11",
        versionCode = 17L,
        androidRelease = "15",
        sdkInt = 35,
        deviceLabel = "Pixel 6",
        webViewPackage = "com.google.android.webview",
        webViewVersion = "124.0.6367.219",
        supportsMultiProfile = true,
        supportsWebMessageListener = true,
        supportsDocumentStartScript = true,
        workspacePrefsOk = true,
        workspacePrefsKeyCount = 12,
        downloadsPrefsOk = true,
        downloadsPrefsKeyCount = 1,
        storageFreeBytes = 2L * 1024L * 1024L * 1024L,
        storageTotalBytes = 64L * 1024L * 1024L * 1024L,
        downloadManagerReady = true,
        accountCount = accountCount,
        hasDefaultAccount = hasDefault,
        namedAccountCount = namedCount,
        profileStoreCount = namedCount,
        removedProfilesPendingCount = removedPending,
        appHeapUsedBytes = 32L * 1024L * 1024L,
        appHeapMaxBytes = 256L * 1024L * 1024L,
        nativeHeapBytes = 48L * 1024L * 1024L,
        deviceAvailRamBytes = 3L * 1024L * 1024L * 1024L,
        deviceTotalRamBytes = 6L * 1024L * 1024L * 1024L,
        deviceLowMemory = lowMemory,
        activeWebViews = activeWebViews,
        totalCacheBytes = 10L * 1024L * 1024L,
        downloadTempCacheBytes = 0L,
        shareCacheBytes = 1024L,
        hasActiveConnection = true,
        transportLabel = if (vpnActive) "VPN" else "Wi-Fi",
        vpnActive = vpnActive,
        vpnBusy = false,
        vpnBlocked = vpnBlocked,
        vpnLabel = when {
            vpnBlocked -> "VPN terputus"
            vpnActive -> "VPN aktif"
            else -> "Atur VPN"
        },
        downloadsActive = downloadsActive,
        downloadsCompleted = 3,
        downloadsFailed = downloadsFailed,
        downloadsCancelled = 1,
        tempStats = TempStats(ownedCount = 0, ownedBytes = 0L, legacyCount = legacyCount, legacyBytes = 0L),
    )

    @Test fun versionAndResourceSamplingAppearAccuratelyInReport() {
        val snap = baseSnapshot(activeWebViews = 4)
        val report = formatDiagnosticsReport(snap)
        assertTrue(report.contains("0.1.0-beta11 (code 17)"))
        assertTrue(report.contains("124.0.6367.219"))
        assertTrue(report.contains("Heap JVM aplikasi: 32 MB / 256 MB"))
        assertTrue(report.contains("Native heap aplikasi: 48 MB"))
        assertTrue(report.contains("RAM perangkat: 3.0 GB bebas / 6.0 GB"))
        assertTrue(report.contains("WebView aktif: 4"))
        assertTrue(report.contains("Waktu laporan:"))
        assertTrue(report.contains("UTC"))
    }

    @Test fun emptyAndManyAccountsAndRemovedProfilesQueueReflectStatus() {
        val emptyCats = buildDiagnosticCategories(baseSnapshot(accountCount = 0, removedPending = 0))
        val emptyAcc = emptyCats.first { it.id == "accounts" }
        assertEquals(HealthLevel.OK, emptyAcc.level)
        assertTrue(emptyAcc.summary.contains("0 akun"))
        assertTrue(emptyAcc.summary.contains("antrean removed-profiles: 0"))

        val manyCats = buildDiagnosticCategories(
            baseSnapshot(accountCount = 50, hasDefault = true, namedCount = 49, removedPending = 2),
        )
        val manyAcc = manyCats.first { it.id == "accounts" }
        assertEquals(HealthLevel.WARN, manyAcc.level)
        assertTrue(manyAcc.summary.contains("50 akun"))
        assertTrue(manyAcc.rows.any { it.label == "Status pemulihan profil" && it.value.contains("2 profil menunggu") })
        assertEquals(HealthLevel.WARN, overallHealth(manyCats))
    }

    @Test fun downloadsAndVpnStatesReportCorrectLevels() {
        val okCats = buildDiagnosticCategories(baseSnapshot(vpnActive = true, downloadsActive = 2, downloadsFailed = 0))
        assertEquals(HealthLevel.OK, okCats.first { it.id == "network" }.level)
        assertEquals(HealthLevel.OK, okCats.first { it.id == "downloads" }.level)
        assertTrue(okCats.first { it.id == "downloads" }.summary.contains("2 aktif"))

        val warnCats = buildDiagnosticCategories(baseSnapshot(vpnActive = false, vpnBlocked = true, downloadsFailed = 1, legacyCount = 1))
        assertEquals(HealthLevel.WARN, warnCats.first { it.id == "network" }.level)
        assertEquals(HealthLevel.WARN, warnCats.first { it.id == "downloads" }.level)
    }

    @Test fun redactSensitiveStripsCookiesTokensPasswordsEmailsIpsAndUrls() {
        val raw = """
            Cookie: sid=supersecretcookie123
            authorization: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.payload.signature
            api_key="sk-1234567890abcdef"
            password=rahasiaBanget!
            endpoint=https://muse.ai/files/video.mp4?token=abc123&sig=xyz
            email=user@contoh.id
            ip=203.0.113.42
            raw=ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789abcdef
        """.trimIndent()
        val redacted = redactSensitive(raw)
        assertFalse(redacted.contains("supersecretcookie123"))
        assertFalse(redacted.contains("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"))
        assertFalse(redacted.contains("sk-1234567890abcdef"))
        assertFalse(redacted.contains("rahasiaBanget"))
        assertFalse(redacted.contains("abc123"))
        assertFalse(redacted.contains("user@contoh.id"))
        assertFalse(redacted.contains("203.0.113.42"))
        assertFalse(redacted.contains("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789abcdef"))
        assertTrue(redacted.contains("[disamarkan]"))
        assertTrue(redacted.contains("[url-disamarkan]"))
        assertTrue(redacted.contains("[email-disamarkan]"))
        assertTrue(redacted.contains("[ip-disamarkan]"))
    }

    @Test fun reportContainsZeroUserMessagesCookiesOrCredentials() {
        val snap = baseSnapshot(accountCount = 3, hasDefault = true, namedCount = 2, vpnActive = true)
        val report = formatDiagnosticsReport(snap)
        val forbidden = listOf("sid=", "password=", "api_key=", "Bearer ", "https://", "203.0.113", "@", "Pesan rahasia")
        for (item in forbidden) {
            assertFalse("Report leaked '$item'", report.contains(item, ignoreCase = true))
        }
    }

    @Test fun sessionTrackerCountsLiveWebViewsAccuratelyAndIsIdempotent() {
        val before = SessionTracker.activeCount()
        val id1 = SessionTracker.register()
        val id2 = SessionTracker.register()
        assertEquals(before + 2, SessionTracker.activeCount())
        SessionTracker.unregister(id1)
        SessionTracker.unregister(id1)
        assertEquals(before + 1, SessionTracker.activeCount())
        SessionTracker.unregister(id2)
        assertEquals(before, SessionTracker.activeCount())
    }

    @Test fun inspectDownloadTempStatsReadsWithoutDeletingAnything() {
        val root = Files.createTempDirectory("muse-diag-temp").toFile()
        try {
            val owned = createOwnedTempFile(root, "abc").apply { writeBytes(ByteArray(100)) }
            val legacy = File(root, "muse-media-old.tmp").apply { writeBytes(ByteArray(50)) }
            val unrelated = File(root, "keep.tmp").apply { writeBytes(ByteArray(25)) }

            val stats = inspectDownloadTempStats(root)
            assertEquals(1, stats.ownedCount)
            assertEquals(100L, stats.ownedBytes)
            assertEquals(1, stats.legacyCount)
            assertEquals(50L, stats.legacyBytes)
            assertTrue(owned.exists())
            assertTrue(legacy.exists())
            assertTrue(unrelated.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun tasksCategoryReportsCountsWithoutLeakingTitles() {
        val snap = baseSnapshot().copy(
            tasksScheduledActive = 3,
            tasksScheduledPaused = 1,
            tasksSyncActive = 1,
            tasksSyncQueued = 2,
            tasksSyncPaused = 0,
            tasksSyncFailed = 1,
        )
        val cats = buildDiagnosticCategories(snap)
        val taskCat = cats.first { it.id == "tasks" }
        assertEquals(HealthLevel.WARN, taskCat.level)
        assertTrue(taskCat.summary.contains("3 aktif"))
        assertTrue(taskCat.summary.contains("3 antre"))
        assertTrue(taskCat.summary.contains("1 gagal"))
        val report = formatDiagnosticsReport(snap)
        assertTrue(report.contains("Tugas terjadwal aktif: 3"))
        assertTrue(report.contains("Tugas terjadwal dijeda: 1"))
        assertTrue(report.contains("Sinkronisasi berjalan: 1"))
        assertTrue(report.contains("Sinkronisasi antre: 2"))
        assertTrue(report.contains("Sinkronisasi gagal (riwayat): 1"))
    }
}

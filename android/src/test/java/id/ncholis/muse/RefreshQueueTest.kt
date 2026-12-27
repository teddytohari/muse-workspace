package id.ncholis.muse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RefreshQueueTest {
    private val queue = listOf("a", "b")

    @Test fun emptyQueueStaysEmptyWhenGroupOpens() {
        assertNull(activeRefresh(emptyList(), blocked = false, tab = GROUP_TAB, groupId = "group-1"))
    }

    @Test fun queuedRefreshDoesNotStartWhileGroupIsOpen() {
        assertNull(activeRefresh(queue, blocked = false, tab = GROUP_TAB, groupId = "group-1"))
    }

    @Test fun normalNavigationRunsTheHead() {
        for (tab in 0..5) assertEquals("a", activeRefresh(queue, blocked = false, tab = tab, groupId = null))
    }

    // groupId tetap tersimpan setelah pindah tab, tetapi GroupChat hanya tampil di tab Grup.
    @Test fun rememberedGroupOnAnotherTabDoesNotHoldTheQueue() {
        assertEquals("a", activeRefresh(queue, blocked = false, tab = 0, groupId = "group-1"))
    }

    @Test fun blockedVpnStillHolds() {
        assertNull(activeRefresh(queue, blocked = true, tab = 0, groupId = null))
    }

    @Test fun runningRefreshIsSuspendedAndResumesWithoutLossOrDuplicate() {
        var pending = listOf("a", "b", "c")
        val finished = mutableListOf<String>()
        fun step(tab: Int, group: String?) {
            val running = activeRefresh(pending, false, tab, group) ?: return
            finished += running
            pending = pending.drop(1)
        }
        step(0, null)                        // a selesai, b menjadi aktif
        assertEquals("b", activeRefresh(pending, false, 0, null))
        repeat(3) { step(GROUP_TAB, "group-1") }   // deep-link: tidak ada yang berjalan
        assertEquals(listOf("b", "c"), pending)
        repeat(3) { step(0, null) }          // kembali ke Dashboard
        assertEquals(listOf("a", "b", "c"), finished)
        assertEquals(emptyList<String>(), pending)
    }

    @Test fun closingTheGroupReleasesTheQueue() {
        assertEquals("a", activeRefresh(queue, blocked = false, tab = GROUP_TAB, groupId = null))
    }
}

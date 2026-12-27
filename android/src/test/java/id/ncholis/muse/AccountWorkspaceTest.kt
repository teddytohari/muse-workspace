package id.ncholis.muse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountWorkspaceTest {
    private fun acc(
        id: String,
        name: String,
        tags: String = "",
        pinned: Boolean = false,
        quota: String = "Sisa 50%",
        time: Long = 0L,
    ) = Account(id = id, name = name, tags = tags, pinned = pinned, quota = quota, extra = -1, reset = "", time = time)

    @Test fun viewSortAndMotionKeysRoundTripWithSafeDefaults() {
        assertEquals(AccountViewMode.LIST, AccountViewMode.fromKey(null))
        assertEquals(AccountViewMode.GRID, AccountViewMode.fromKey("grid"))
        assertEquals(AccountViewMode.COMPACT, AccountViewMode.fromKey("COMPACT"))
        assertEquals(AccountViewMode.LIST, AccountViewMode.fromKey("invalid"))

        assertEquals(AccountSortMode.PINNED, AccountSortMode.fromKey(null))
        assertEquals(AccountSortMode.NAME, AccountSortMode.fromKey("name"))
        assertEquals(AccountSortMode.STATUS, AccountSortMode.fromKey("status"))
        assertEquals(AccountSortMode.QUOTA, AccountSortMode.fromKey("quota"))
        assertEquals(AccountSortMode.RECENT, AccountSortMode.fromKey("recent"))
        assertEquals(AccountSortMode.PINNED, AccountSortMode.fromKey("bogus"))

        assertEquals(MotionMode.SYSTEM, MotionMode.fromKey(null))
        assertEquals(MotionMode.OFF, MotionMode.fromKey("off"))
        assertEquals(MotionMode.ON, MotionMode.fromKey("on"))
        assertEquals(MotionMode.SYSTEM, MotionMode.fromKey("unknown"))
    }

    @Test fun reducedMotionRespectsUserChoiceAndSystemAnimatorScale() {
        assertTrue(shouldEnableMotion(MotionMode.SYSTEM, 1f))
        assertTrue(shouldEnableMotion(MotionMode.SYSTEM, 0.5f))
        assertFalse(shouldEnableMotion(MotionMode.SYSTEM, 0f))
        assertTrue(shouldEnableMotion(MotionMode.ON, 0f))
        assertFalse(shouldEnableMotion(MotionMode.OFF, 1f))
    }

    @Test fun gridColumnsAdaptSafelyWithoutHorizontalOverflow() {
        assertEquals(2, gridColumnsForWidth(360))
        assertEquals(2, gridColumnsForWidth(412))
        assertEquals(3, gridColumnsForWidth(600))
        assertEquals(3, gridColumnsForWidth(840))
        assertEquals(4, gridColumnsForWidth(900))
        assertEquals(4, gridColumnsForWidth(1200))
    }

    @Test fun emptySingleAndManyAccountsFilterAndSearchAccurately() {
        assertTrue(filterAndSortAccounts(emptyList(), "", AccountFilterMode.ALL, AccountSortMode.NAME, emptySet()).isEmpty())

        val single = listOf(acc("1", "Utama", tags = "kerja"))
        assertEquals(1, filterAndSortAccounts(single, "", AccountFilterMode.ALL, AccountSortMode.PINNED, emptySet()).size)
        assertEquals(1, filterAndSortAccounts(single, "KERJA", AccountFilterMode.ALL, AccountSortMode.PINNED, emptySet()).size)
        assertTrue(filterAndSortAccounts(single, "tidak-ada", AccountFilterMode.ALL, AccountSortMode.PINNED, emptySet()).isEmpty())

        val many = (1..50).map { i ->
            acc(
                id = "a$i",
                name = "Akun ${i.toString().padStart(2, '0')}",
                tags = if (i % 5 == 0) "tim" else "pribadi",
                pinned = i == 42,
                quota = when {
                    i == 3 -> "Perlu masuk"
                    i == 4 -> "Sisa 0%"
                    else -> "Sisa ${i}%"
                },
                time = i * 1_000L,
            )
        }
        assertEquals(50, filterAndSortAccounts(many, "", AccountFilterMode.ALL, AccountSortMode.NAME, emptySet()).size)
        assertEquals(10, filterAndSortAccounts(many, "tim", AccountFilterMode.ALL, AccountSortMode.NAME, emptySet()).size)
        assertEquals(1, filterAndSortAccounts(many, "", AccountFilterMode.PINNED, AccountSortMode.NAME, emptySet()).size)
        assertEquals(1, filterAndSortAccounts(many, "", AccountFilterMode.LOGIN, AccountSortMode.NAME, emptySet()).size)
        assertEquals(2, filterAndSortAccounts(many, "", AccountFilterMode.UNREAD, AccountSortMode.NAME, setOf("a5", "a10")).size)
        assertEquals(49, filterAndSortAccounts(many, "", AccountFilterMode.CONNECTED, AccountSortMode.NAME, emptySet()).size)
    }

    @Test fun sortingByPinnedNameStatusQuotaAndRecentIsDeterministic() {
        val accounts = listOf(
            acc("ready", "Budi", quota = "Sisa 80%", time = 200L),
            acc("login", "Andi", quota = "Perlu masuk", time = 500L),
            acc("unread", "Cici", quota = "Sisa 40%", time = 300L),
            acc("empty", "Dina", quota = "Sisa 0%", time = 100L),
            acc("pin", "Zara", pinned = true, quota = "Sisa 20%", time = 400L),
            acc("ask", "Eko", quota = "Sisa 60%", time = 50L),
        )
        assertEquals(
            "pin",
            filterAndSortAccounts(accounts, "", AccountFilterMode.ALL, AccountSortMode.PINNED, emptySet()).first().id,
        )
        assertEquals(
            listOf("login", "ready", "unread", "empty", "ask", "pin"),
            filterAndSortAccounts(accounts, "", AccountFilterMode.ALL, AccountSortMode.NAME, emptySet()).map { it.id },
        )
        assertEquals(
            listOf("ask", "unread", "login", "empty", "ready", "pin"),
            filterAndSortAccounts(
                accounts,
                "",
                AccountFilterMode.ALL,
                AccountSortMode.STATUS,
                unreadIds = setOf("unread"),
                approvalsIds = setOf("ask"),
            ).map { it.id },
        )
        assertEquals(
            listOf("ready", "ask", "unread", "pin", "empty", "login"),
            filterAndSortAccounts(accounts, "", AccountFilterMode.ALL, AccountSortMode.QUOTA, emptySet()).map { it.id },
        )
        assertEquals(
            listOf("login", "pin", "unread", "ready", "empty", "ask"),
            filterAndSortAccounts(accounts, "", AccountFilterMode.ALL, AccountSortMode.RECENT, emptySet()).map { it.id },
        )
    }
}

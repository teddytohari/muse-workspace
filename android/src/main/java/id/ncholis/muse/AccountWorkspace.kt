package id.ncholis.muse

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape

internal const val PREF_ACCOUNT_VIEW = "account-view"
internal const val PREF_ACCOUNT_SORT = "account-sort"
internal const val PREF_MOTION_MODE = "motion-mode"

internal enum class AccountViewMode(val key: String, val label: String) {
    GRID("grid", "Grid"),
    LIST("list", "Daftar"),
    COMPACT("compact", "Ringkas");

    companion object {
        fun fromKey(raw: String?): AccountViewMode =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: LIST
    }
}

internal enum class AccountSortMode(val key: String, val label: String) {
    PINNED("pinned", "Disematkan"),
    NAME("name", "Nama A–Z"),
    STATUS("status", "Status"),
    QUOTA("quota", "Sisa kuota"),
    RECENT("recent", "Terbaru");

    companion object {
        fun fromKey(raw: String?): AccountSortMode =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: PINNED
    }
}

internal enum class AccountFilterMode(val label: String) {
    ALL("Semua akun"),
    CONNECTED("Terhubung"),
    LOGIN("Perlu masuk"),
    UNREAD("Belum dibaca"),
    PINNED("Disematkan"),
}

internal enum class MotionMode(val key: String, val label: String) {
    SYSTEM("system", "Ikuti sistem"),
    ON("on", "Nyala"),
    OFF("off", "Ringan (mati)");

    companion object {
        fun fromKey(raw: String?): MotionMode =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: SYSTEM
    }
}

internal fun shouldEnableMotion(mode: MotionMode, systemAnimatorScale: Float): Boolean = when (mode) {
    MotionMode.ON -> true
    MotionMode.OFF -> false
    MotionMode.SYSTEM -> systemAnimatorScale > 0f
}

internal var motionMode by mutableStateOf(MotionMode.SYSTEM)
internal var systemAnimatorScale by mutableFloatStateOf(1f)
internal val motionEnabled: Boolean get() = shouldEnableMotion(motionMode, systemAnimatorScale)

internal fun readSystemAnimatorScale(context: Context): Float = runCatching {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
}.getOrDefault(1f)

internal fun initMotionPreference(context: Context, prefs: SharedPreferences) {
    systemAnimatorScale = readSystemAnimatorScale(context)
    motionMode = MotionMode.fromKey(prefs.getString(PREF_MOTION_MODE, null))
}

internal fun chooseMotionMode(prefs: SharedPreferences, mode: MotionMode) {
    motionMode = mode
    prefs.edit().putString(PREF_MOTION_MODE, mode.key).apply()
}

internal fun loadAccountViewMode(prefs: SharedPreferences): AccountViewMode =
    AccountViewMode.fromKey(prefs.getString(PREF_ACCOUNT_VIEW, null))

internal fun saveAccountViewMode(prefs: SharedPreferences, mode: AccountViewMode) {
    prefs.edit().putString(PREF_ACCOUNT_VIEW, mode.key).apply()
}

internal fun loadAccountSortMode(prefs: SharedPreferences): AccountSortMode =
    AccountSortMode.fromKey(prefs.getString(PREF_ACCOUNT_SORT, null))

internal fun saveAccountSortMode(prefs: SharedPreferences, mode: AccountSortMode) {
    prefs.edit().putString(PREF_ACCOUNT_SORT, mode.key).apply()
}

internal fun gridColumnsForWidth(widthDp: Int): Int = when {
    widthDp >= 900 -> 4
    widthDp >= 600 -> 3
    else -> 2
}

/**
 * Deterministic status priority for sorting (lower = needs attention sooner):
 * 0 = waiting approval, 1 = writing, 2 = unread, 3 = needs login,
 * 4 = depleted quota, 5 = ready, 6 = unknown/not checked.
 */
internal fun accountStatusRank(
    account: Account,
    waitingApproval: Boolean,
    working: Boolean,
    unread: Boolean,
): Int = when {
    waitingApproval -> 0
    working -> 1
    unread -> 2
    account.login -> 3
    account.percent == 0 -> 4
    account.percent != null -> 5
    else -> 6
}

internal fun accountStatusText(
    account: Account,
    enabled: Boolean,
    updating: Boolean,
    waitingApproval: Boolean,
    working: Boolean,
    unread: Boolean,
    recent: Boolean,
): String = when {
    !enabled -> "Perbarui WebView"
    updating -> "Memperbarui…"
    waitingApproval -> "Menunggu Anda"
    working -> "Sedang menulis"
    account.login -> "Perlu masuk"
    unread && account.percent != null -> "Balasan baru"
    account.percent == 0 -> "Kuota habis"
    account.stale && account.percent != null -> "Kuota terakhir"
    recent && account.percent != null -> "Lanjut chat"
    account.pinned -> "Disematkan"
    account.tags.isNotBlank() -> account.tags
    account.percent != null -> "Siap"
    else -> account.quota
}

internal fun filterAndSortAccounts(
    accounts: List<Account>,
    query: String,
    filter: AccountFilterMode,
    sort: AccountSortMode,
    unreadIds: Set<String>,
    approvalsIds: Set<String> = emptySet(),
    workingIds: Set<String> = emptySet(),
): List<Account> {
    val needle = query.trim().lowercase()
    val filtered = accounts.filter { a ->
        val matchesText = needle.isEmpty() ||
            a.name.lowercase().contains(needle) ||
            a.tags.lowercase().contains(needle)
        val matchesFilter = when (filter) {
            AccountFilterMode.ALL -> true
            AccountFilterMode.CONNECTED -> a.percent != null
            AccountFilterMode.LOGIN -> a.login
            AccountFilterMode.UNREAD -> a.id in unreadIds
            AccountFilterMode.PINNED -> a.pinned
        }
        matchesText && matchesFilter
    }
    return when (sort) {
        AccountSortMode.PINNED -> filtered.sortedWith(
            compareByDescending<Account> { it.pinned }.thenBy { it.name.lowercase() },
        )
        AccountSortMode.NAME -> filtered.sortedBy { it.name.lowercase() }
        AccountSortMode.STATUS -> filtered.sortedWith(
            compareBy<Account> {
                accountStatusRank(it, it.id in approvalsIds, it.id in workingIds, it.id in unreadIds)
            }.thenBy { it.name.lowercase() },
        )
        AccountSortMode.QUOTA -> filtered.sortedWith(
            compareByDescending<Account> { it.percent ?: -1 }.thenBy { it.name.lowercase() },
        )
        AccountSortMode.RECENT -> filtered.sortedWith(
            compareByDescending<Account> { it.time }.thenBy { it.name.lowercase() },
        )
    }
}

@Composable
internal fun MotionPicker(prefs: SharedPreferences) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Animasi & Mode Ringan", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MotionMode.entries.forEach { mode ->
                val picked = motionMode == mode
                OutlinedButton(
                    onClick = {
                        systemAnimatorScale = readSystemAnimatorScale(context)
                        chooseMotionMode(prefs, mode)
                    },
                    modifier = Modifier.weight(1f).semantics { selected = picked },
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    border = BorderStroke(if (picked) 2.dp else 1.dp, if (picked) c.primary else c.outlineVariant),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (picked) c.primaryContainer else Color.Transparent,
                        contentColor = if (picked) c.onPrimaryContainer else c.onSurface,
                    ),
                ) {
                    Text(mode.label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
        if (motionMode == MotionMode.SYSTEM && systemAnimatorScale <= 0f) {
            Text(
                "Skala animasi sistem Android sedang mati, sehingga aplikasi otomatis memakai mode ringan.",
                style = MaterialTheme.typography.bodySmall,
                color = c.onSurfaceVariant,
            )
        } else if (motionMode == MotionMode.OFF) {
            Text(
                "Animasi non-esensial dimatikan untuk menghemat RAM, CPU, dan baterai.",
                style = MaterialTheme.typography.bodySmall,
                color = c.onSurfaceVariant,
            )
        }
    }
}

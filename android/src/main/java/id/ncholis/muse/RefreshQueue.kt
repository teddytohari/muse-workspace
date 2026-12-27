package id.ncholis.muse

/** Indeks tab Grup di Dashboard. */
internal const val GROUP_TAB = 2

/**
 * Akun yang kuotanya boleh diperbarui sekarang. Selama GroupChat terbuka (misalnya lewat deep-link)
 * antrean ditahan, tidak dibuang. Kepala antrean dibaca ulang setelah grup ditutup.
 */
internal fun activeRefresh(queue: List<String>, blocked: Boolean, tab: Int, groupId: String?): String? =
    queue.firstOrNull()?.takeUnless { blocked || (tab == GROUP_TAB && groupId != null) }

package id.ncholis.muse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupProductivityTest {
    @Test fun exportEmptyGroupProducesHeaderWithZeroCount() {
        val md = groupMarkdown("Tim Riset", emptyList(), "2026-12-27 08:00 UTC")
        assertEquals(
            "# Tim Riset\n\nDiekspor dari muse-workspace pada 2026-12-27 08:00 UTC, 0 pesan.\n",
            md,
        )
        assertFalse(md.contains("---"))
    }

    @Test fun exportSingleMessageWithAndWithoutTimestamp() {
        val withTime = groupMarkdown(
            "Tim A",
            listOf(ExportMessage("Ketua", "Halo tim!", "2026-12-27 08:01 UTC")),
            "2026-12-27 08:05 UTC",
        )
        assertEquals(
            "# Tim A\n\n" +
                "Diekspor dari muse-workspace pada 2026-12-27 08:05 UTC, 1 pesan.\n\n" +
                "---\n\n" +
                "**Ketua** · `2026-12-27 08:01 UTC`\n\n" +
                "Halo tim!\n",
            withTime,
        )

        val noTime = groupMarkdown("Tim A", listOf(ExportMessage("Anggota", "Siap.")))
        assertTrue(noTime.contains("Diekspor dari muse-workspace, 1 pesan."))
        assertTrue(noTime.contains("**Anggota**\n\nSiap.\n"))
        assertFalse(noTime.contains(" · `"))
    }

    @Test fun exportMultipleMessagesPreservesOrderAndTimestamps() {
        val rows = listOf(
            ExportMessage("Ketua", "Langkah 1", "2026-12-27 08:00 UTC"),
            ExportMessage("Riset", "Langkah 2", "2026-12-27 08:02 UTC"),
            ExportMessage("Editor", "Langkah 3", "2026-12-27 08:04 UTC"),
        )
        val md = groupMarkdown("Rapat Mingguan", rows, "2026-12-27 08:10 UTC")
        assertTrue(md.contains("3 pesan."))
        val p1 = md.indexOf("Langkah 1")
        val p2 = md.indexOf("Langkah 2")
        val p3 = md.indexOf("Langkah 3")
        assertTrue(p1 in 0 until p2 && p2 < p3)
        assertTrue(md.indexOf("2026-12-27 08:00 UTC") < md.indexOf("2026-12-27 08:02 UTC"))
        assertTrue(md.indexOf("2026-12-27 08:02 UTC") < md.indexOf("2026-12-27 08:04 UTC"))
    }

    @Test fun exportHandlesUnicodeEmojiAndMarkdownSpecialChars() {
        val body = "# Judul\r\n---\n*tebal* `kode` > kutip\nCafé 日本語 🚀"
        val md = groupMarkdown(
            "Tim\nCafé 🚀",
            listOf(ExportMessage("Akun\nSatu", body, "2026-12-27\n08:00 UTC")),
            "2026-12-27 08:10 UTC",
        )
        assertTrue(md.startsWith("# Tim Café 🚀\n\n"))
        assertTrue(md.contains("**Akun Satu** · `2026-12-27 08:00 UTC`"))
        assertTrue(md.contains("# Judul\n---\n*tebal* `kode` > kutip\nCafé 日本語 🚀\n"))
        assertFalse(md.contains("\r\n"))

        val longFileName = groupExportFileName("Grup Sangat Panjang " + "x".repeat(90), "2026-12-27")
        assertTrue(longFileName.endsWith(" 2026-12-27.md"))
        assertTrue(longFileName.removeSuffix(".md").length <= 80)
        assertEquals("Grup-Riset- A 2026-12-27.md", groupExportFileName("../Grup/Riset: A?", "2026-12-27"))
    }

    @Test fun exportMessagesFromPeerPreservesOrderLeaderAndAttachments() {
        val merged = mergePeerLogs(
            listOf(
                listOf(
                    PeerMessage("Riset", true, "2026-12-27T08:00:00Z", "Halo semua"),
                    PeerMessage("Riset", false, "2026-12-27T08:01:00Z", "Siap!", listOf(PeerFile("laporan.pdf", ""))),
                ),
                listOf(
                    PeerMessage("Editor", true, "2026-12-27T08:00:05Z", "Halo semua"),
                    PeerMessage("", false, "invalid-time", "", listOf(PeerFile("foto-🚀.png", ""))),
                ),
            ),
        )
        val exported = exportMessagesFromPeer(merged, "Ketua Utama")
        assertEquals(3, exported.size)
        // invalid-time sorts as 0L first in mergePeerLogs
        assertEquals("Anggota", exported[0].author)
        assertEquals("Lampiran: foto-🚀.png", exported[0].text)
        assertEquals("invalid-time", exported[0].timestamp)
        assertEquals("Ketua Utama", exported[1].author)
        assertEquals("Halo semua", exported[1].text)
        assertEquals("2026-12-27 08:00 UTC", exported[1].timestamp)
        assertEquals("Riset", exported[2].author)
        assertEquals("Siap!\n\nLampiran: laporan.pdf", exported[2].text)
        assertEquals("2026-12-27 08:01 UTC", exported[2].timestamp)
    }

    @Test fun clipboardPayloadPreservesLongMessageVerbatimAndRejectsEmpty() {
        assertNull(clipboardPayload(""))
        val longMessage = "Paragraf panjang 🚀 #1 *markdown*\n".repeat(400) + "AKHIR"
        assertTrue(longMessage.length > 10_000)
        assertEquals(longMessage, clipboardPayload(longMessage))
    }

    @Test fun slashCommandsMatchValidPartialAndRejectInvalidAndNewlines() {
        val entries = listOf(
            Entry(false, "Ringkas", "Ringkas menjadi 3 poin.", id = "p1"),
            Entry(false, "Tulis ulang", "Tulis ulang dengan sopan.", id = "p2"),
            Entry(true, "Riset Fakta", "Verifikasi semua sumber.", id = "s1"),
        )
        val inactive = filterSlashEntries(entries, "halo")
        assertFalse(inactive.active)
        assertEquals(3, inactive.matches.size)

        val root = filterSlashEntries(entries, "/")
        assertTrue(root.active)
        assertEquals("", root.query)
        assertEquals(3, root.matches.size)

        val partial = filterSlashEntries(entries, "/ri")
        assertTrue(partial.active)
        assertEquals(listOf("p1", "s1"), partial.matches.map(Entry::id))

        val invalid = filterSlashEntries(entries, "/tidakada")
        assertTrue(invalid.active)
        assertEquals("tidakada", invalid.query)
        assertTrue(invalid.matches.isEmpty())

        val multiline = filterSlashEntries(entries, "/ringkas\nbaris kedua")
        assertFalse(multiline.active)
        assertEquals(3, multiline.matches.size)
    }

    @Test fun applySlashEntryReplacesSlashEnforcesLimitAndPreservesSurrogatePairs() {
        val prompt = Entry(false, "Ringkas", "Ringkas isi berikut.", id = "p1")
        val skill = Entry(true, "Editor", "Perbaiki tata bahasa.", id = "s1")

        val (pOut, pCut) = applySlashEntry(prompt, "/ring", maxLength = 4000)
        assertEquals("Ringkas isi berikut.", pOut)
        assertFalse(pCut)

        val (sOut, sCut) = applySlashEntry(skill, "/ed", maxLength = 4000)
        assertEquals("Perbaiki tata bahasa.\n\n---\n\n", sOut)
        assertFalse(sCut)

        val huge = Entry(false, "Panjang", "a".repeat(3999) + "😀b", id = "p2")
        val (hOut, hCut) = applySlashEntry(huge, "/panj", maxLength = 4000)
        assertTrue(hCut)
        assertTrue(hOut.length <= 4000)
        assertFalse(hOut.last().isHighSurrogate())
    }

    @Test fun singleAccountMarkdownRemainsUnchanged() {
        val single = markdown(listOf("Saya" to "Halo", "Muse" to "Hai!"))
        assertTrue(single.startsWith("# Muse Workspace\n"))
        assertTrue(single.contains("## Saya\n\nHalo"))
        assertTrue(single.contains("## Muse\n\nHai!"))
    }
}

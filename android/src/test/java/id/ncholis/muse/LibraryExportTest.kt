package id.ncholis.muse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryExportTest {
    @Test fun skillExportMatchesCrossPlatformFormatAndRoundTrips() {
        val skill = Entry(
            skill = true,
            name = "ringkas: \"cepat\"",
            body = "# Judul\n\n---\n\nIsi: \"ok\"",
            description = "Baris: satu\nbaris 'dua' \\ #x\t\u0007😀",
        )
        val markdown = skill.toMarkdown()
        val expected =
            "---\n" +
                "name: \"ringkas: \\\"cepat\\\"\"\n" +
                "description: \"Baris: satu\\nbaris 'dua' \\\\ #x\\t\\u0007😀\"\n" +
                "---\n\n" +
                "# Judul\n\n---\n\nIsi: \"ok\"\n"
        assertEquals(expected, markdown)

        val parsed = parseSkill(markdown)
        assertTrue(parsed.skill)
        assertEquals(skill.name, parsed.name)
        assertEquals(skill.description, parsed.description)
        assertEquals(skill.body, parsed.body)

        val noDesc = Entry(skill = true, name = "sederhana", body = "Instruksi singkat.", description = "")
        val parsedNoDesc = parseSkill(noDesc.toMarkdown())
        assertEquals("sederhana", parsedNoDesc.name)
        assertEquals("", parsedNoDesc.description)
        assertEquals("Instruksi singkat.", parsedNoDesc.body)
    }

    @Test fun promptExportPreservesBodyAndRoundTripsWithFileName() {
        val plain = Entry(skill = false, name = "Ringkas rapat", body = "\uFEFFRingkas menjadi tiga poin.")
        val plainMd = plain.toMarkdown()
        assertEquals("Ringkas menjadi tiga poin.\n", plainMd)
        val reimportedPlain = parsePromptMarkdown(plainMd, plain.exportFileName())
        assertFalse(reimportedPlain.skill)
        assertEquals("Ringkas rapat", reimportedPlain.name)
        assertEquals(plainMd, reimportedPlain.body)

        val headed = Entry(skill = false, name = "Judul daftar", body = "# Judul Heading\n\nIsi prompt\n")
        val headedMd = headed.toMarkdown()
        assertEquals("# Judul Heading\n\nIsi prompt\n", headedMd)
        val reimportedHeaded = parsePromptMarkdown(headedMd, headed.exportFileName())
        assertEquals("Judul Heading", reimportedHeaded.name)
        assertEquals(headedMd, reimportedHeaded.body)
    }

    @Test fun safeExportFileNameSanitizesInvalidCharsAndLimitsLength() {
        assertEquals("secret.md", safeExportFileName("../secret", "prompt"))
        assertEquals("a-b-c.md", safeExportFileName("a\\b/:*?\"<>|c", "prompt"))
        assertEquals("halo-dunia.md", safeExportFileName("halo\u0000\ndunia   ", "prompt"))
        assertEquals("prompt.md", safeExportFileName("   ...---  ", "prompt"))
        assertEquals("Catatan.MD", safeExportFileName("Catatan.MD", "prompt"))

        val longWithEmoji = "a".repeat(79) + "😀b"
        val sanitized = safeExportFileName(longWithEmoji, "prompt")
        assertTrue(sanitized.endsWith(".md"))
        val base = sanitized.removeSuffix(".md")
        assertTrue(base.length <= 80)
        assertFalse(base.last().isHighSurrogate())
    }

    @Test fun entryExportFileNameMatchesWindowsContract() {
        val skill = Entry(skill = true, name = "Riset Mendalam", body = "Cari fakta.")
        val prompt = Entry(skill = false, name = "Tulis/Balasan: Cepat", body = "Balas sopan.")
        assertEquals("SKILL.md", skill.exportFileName())
        assertEquals("Tulis-Balasan- Cepat.md", prompt.exportFileName())
    }
}

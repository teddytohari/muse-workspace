package id.ncholis.muse

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryShareExportTest {
    @Test fun shareMarkdownWritesSafeFileProviderUriAndReadableContents() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sharedDir = File(context.cacheDir, "shared")
        val createdFiles = mutableListOf<File>()
        try {
            val skill = Entry(
                skill = true,
                name = "Skill: \"Uji\"",
                body = "# Instruksi\n\nTulis ringkas.",
                description = "Deskripsi uji\nbaris kedua",
            )
            val prompt = Entry(
                skill = false,
                name = "../Prompt/Uji: Cepat?",
                body = "Ringkas menjadi 3 poin.",
            )

            val (skillName, skillUri) = writeSharedMarkdown(context, skill)
            assertEquals("SKILL.md", skillName)
            assertEquals("content", skillUri.scheme)
            assertEquals("${context.packageName}.share", skillUri.authority)
            val skillFile = File(sharedDir, skillName)
            createdFiles += skillFile
            assertTrue(skillFile.canonicalPath.startsWith(sharedDir.canonicalPath + File.separator))
            val skillRead = context.contentResolver.openInputStream(skillUri)?.bufferedReader(Charsets.UTF_8)?.use {
                it.readText()
            }
            assertEquals(skill.toMarkdown(), skillRead)

            val (promptName, promptUri) = writeSharedMarkdown(context, prompt)
            assertEquals("Prompt-Uji- Cepat.md", promptName)
            assertEquals("content", promptUri.scheme)
            assertEquals("${context.packageName}.share", promptUri.authority)
            val promptFile = File(sharedDir, promptName)
            createdFiles += promptFile
            assertTrue(promptFile.canonicalPath.startsWith(sharedDir.canonicalPath + File.separator))
            val promptRead = context.contentResolver.openInputStream(promptUri)?.bufferedReader(Charsets.UTF_8)?.use {
                it.readText()
            }
            assertEquals(prompt.toMarkdown(), promptRead)

            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/markdown"
                putExtra(Intent.EXTRA_STREAM, skillUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            assertEquals("text/markdown", sendIntent.type)
            assertEquals(
                skillUri,
                androidx.core.content.IntentCompat.getParcelableExtra(
                    sendIntent,
                    Intent.EXTRA_STREAM,
                    android.net.Uri::class.java,
                ),
            )
        } finally {
            for (file in createdFiles) {
                runCatching { file.delete() }
            }
        }
    }
}

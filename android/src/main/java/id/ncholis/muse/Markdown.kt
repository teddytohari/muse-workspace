package id.ncholis.muse

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*

private val exportTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC)

internal data class ExportMessage(val author: String, val text: String, val timestamp: String = "")

internal fun formatExportTimestamp(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    return runCatching { exportTimeFormatter.format(Instant.parse(trimmed)) }
        .getOrElse { trimmed.replace('\r', ' ').replace('\n', ' ') }
}

internal fun exportMessagesFromPeer(messages: List<PeerMessage>, leaderName: String): List<ExportMessage> =
    messages.map { m ->
        val author = if (m.mine) {
            leaderName.ifBlank { "Saya" }
        } else {
            m.from.ifBlank { "Anggota" }
        }
        val attachmentLine = if (m.files.isEmpty()) {
            ""
        } else {
            "Lampiran: " + m.files.joinToString(", ") { it.name }
        }
        val body = when {
            m.text.isEmpty() -> attachmentLine
            attachmentLine.isEmpty() -> m.text
            else -> "${m.text}\n\n$attachmentLine"
        }
        ExportMessage(author = author, text = body, timestamp = formatExportTimestamp(m.time))
    }

internal fun groupMarkdown(title: String, messages: List<ExportMessage>, exportedAt: String = ""): String = buildString {
    val safeTitle = title.replace('\r', ' ').replace('\n', ' ').trim().ifBlank { "Grup Muse" }
    append("# ").append(safeTitle).append('\n').append('\n')
    val whenText = exportedAt.replace('\r', ' ').replace('\n', ' ').trim()
    if (whenText.isNotEmpty()) {
        append("Diekspor dari muse-workspace pada ").append(whenText).append(", ")
    } else {
        append("Diekspor dari muse-workspace, ")
    }
    append(messages.size).append(" pesan.\n")
    if (messages.isEmpty()) return@buildString
    for (msg in messages) {
        val safeAuthor = msg.author.replace('\r', ' ').replace('\n', ' ').trim().ifBlank { "Anggota" }
        val safeTime = msg.timestamp.replace('\r', ' ').replace('\n', ' ').trim()
        append("\n---\n\n**")
        append(safeAuthor)
        append("**")
        if (safeTime.isNotEmpty()) {
            append(" · `").append(safeTime).append('`')
        }
        append("\n\n")
        append(msg.text.replace("\r\n", "\n").trimEnd('\n'))
        append('\n')
    }
}

internal fun groupExportFileName(title: String, dateIso: String): String {
    val safeDate = dateIso.trim().take(10).ifBlank { LocalDate.now(ZoneOffset.UTC).toString() }
    val rawBase = safeExportFileName(title, "grup-muse").removeSuffix(".md").removeSuffix(".MD")
    val maxBase = (80 - safeDate.length - 1).coerceAtLeast(1)
    val base = rawBase.take(maxBase).dropLastWhile { it.isHighSurrogate() }.trimEnd(' ', '.', '-')
        .ifBlank { "grup-muse" }
    return safeExportFileName("$base $safeDate", "grup-muse-$safeDate")
}

fun markdown(rows: List<Pair<String, String>>) = buildString {
    appendLine("# Muse Workspace")
    appendLine()
    appendLine("Salinan ${rows.size} pesan yang dimuat. Riwayat dapat terpotong. Lampiran tidak disertakan.")
    for ((author, body) in rows) {
        appendLine()
        appendLine("## " + author.replace('\n', ' '))
        appendLine()
        appendLine(body)
    }
}

@Composable
fun rememberExport(): (List<Pair<String, String>>) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    val launcher = rememberLauncherForActivityResult(CreateDocument("text/markdown")) { uri ->
        val rows = snapshot
        snapshot = emptyList()
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val status = try {
                withContext(Dispatchers.IO) {
                    require(rows.isNotEmpty() && uri.scheme == "content")
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                        it.write(markdown(rows))
                    }
                }
                "${rows.size} pesan tersimpan."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { "Ekspor gagal. Coba lagi." }
            Toast.makeText(context, status, Toast.LENGTH_LONG).show()
        }
    }
    return {
        snapshot = it
        launcher.launch("Obrolan-Muse.md")
    }
}

@Composable
internal fun rememberGroupExport(): (String, List<ExportMessage>) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<Pair<String, List<ExportMessage>>?>(null) }
    val launcher = rememberLauncherForActivityResult(CreateDocument("text/markdown")) { uri ->
        val current = snapshot
        snapshot = null
        if (uri == null || current == null) return@rememberLauncherForActivityResult
        val (title, rows) = current
        scope.launch {
            val status = try {
                val now = Instant.now()
                val content = groupMarkdown(title, rows, exportTimeFormatter.format(now))
                withContext(Dispatchers.IO) {
                    require(rows.isNotEmpty() && uri.scheme == "content")
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                        .bufferedWriter(Charsets.UTF_8).use { it.write(content) }
                }
                "${rows.size} pesan diekspor."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                "Ekspor gagal. Coba lagi."
            }
            Toast.makeText(context, status, Toast.LENGTH_LONG).show()
        }
    }
    return { title, rows ->
        if (rows.isEmpty()) {
            Toast.makeText(context, "Grup ini masih kosong.", Toast.LENGTH_SHORT).show()
        } else {
            snapshot = title to rows
            launcher.launch(groupExportFileName(title, LocalDate.now(ZoneOffset.UTC).toString()))
        }
    }
}

package id.ncholis.muse

import android.content.SharedPreferences
import org.json.JSONArray
import java.util.UUID

data class Entry(val skill: Boolean, val name: String = "", val body: String = "",
                 val description: String = "", val id: String = UUID.randomUUID().toString()) {
    fun insert(draft: String): String = when {
        skill -> body + "\n\n---\n\n" + draft
        draft.isBlank() -> body
        else -> draft + "\n" + body
    }
}

fun SharedPreferences.entries(): List<Entry> = all.mapNotNull { (key, value) ->
    if (!key.startsWith("entry-") || value !is String) return@mapNotNull null
    val a = JSONArray(value)
    Entry(a.getBoolean(0), a.getString(1), a.getString(2), a.getString(3), key.removePrefix("entry-"))
}.sortedBy { it.name.lowercase() }

fun SharedPreferences.saveEntry(entry: Entry) {
    val data = JSONArray().put(entry.skill).put(entry.name).put(entry.body).put(entry.description)
    edit().putString("entry-" + entry.id, data.toString()).apply()
}

private val markdownHeading = Regex("^#{1,6}[ \\t]+(.+)$")
private val promptFile = Regex("\\.(md|txt)$", RegexOption.IGNORE_CASE)
private val closingHeading = Regex("[ \\t]+#+[ \\t]*$")

internal fun parsePromptMarkdown(markdown: String, fileName: String?): Entry {
    require(fileName == null || promptFile.containsMatchIn(fileName)) { "Pilih berkas .md atau .txt." }
    val body = markdown.removePrefix("\uFEFF")
    require(body.isNotBlank()) { "Berkas prompt kosong." }
    val firstLine = body.trimStart().lineSequence().first()
    val heading = markdownHeading.matchEntire(firstLine)?.groupValues?.get(1)
        ?.replace(closingHeading, "")?.trim().orEmpty()
    val fileTitle = fileName?.replace(promptFile, "")?.trim().orEmpty()
    val title = heading.ifBlank { fileTitle.ifBlank { "Prompt baru" } }
    val name = title.take(40).dropLastWhile { it.isHighSurrogate() }.trimEnd()
    return Entry(false, name, body)
}

// Sesuai format desktop, hanya baca kolom teks tingkat atas dan isi Markdown.
fun parseSkill(markdown: String): Entry {
    val lines = markdown.removePrefix("\uFEFF").lines()
    val end = lines.drop(1).indexOf("---") + 1
    require(lines.first() == "---" && end > 1) { "Bagian awal berkas skill harus diapit dua baris ---." }
    fun field(key: String): String {
        val i = (1 until end).firstOrNull { lines[it].startsWith("$key:") } ?: return ""
        val raw = lines[i].substringAfter(':').trim()
        if (raw in listOf(">", ">-", ">+", "|", "|-", "|+")) {
            return lines.subList(i + 1, end).takeWhile { it.isBlank() || it.first().isWhitespace() }
                .joinToString(if (raw.startsWith(">")) " " else "\n") { it.trim() }.trim()
        }
        if (raw.startsWith('"') && raw.endsWith('"')) return unescapeJsonString(raw)
        return raw.removeSurrounding("'").replace("''", "'")
    }
    val name = field("name")
    require(name.isNotBlank()) { "Berkas skill perlu kolom name." }
    return Entry(true, name, lines.drop(end + 1).joinToString("\n").trim(), field("description"))
}

private fun quoteYamlString(value: String): String = buildString(value.length + 2) {
    append('"')
    for (ch in value) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (ch.code < 0x20) {
                append("\\u")
                append(ch.code.toString(16).padStart(4, '0'))
            } else {
                append(ch)
            }
        }
    }
    append('"')
}

private fun unescapeJsonString(raw: String): String {
    if (raw.length < 2 || raw.first() != '"' || raw.last() != '"') return raw
    val out = StringBuilder(raw.length - 2)
    var i = 1
    val end = raw.length - 1
    while (i < end) {
        val ch = raw[i]
        if (ch != '\\') {
            out.append(ch)
            i++
            continue
        }
        require(i + 1 < end) { "Escape sequence tidak lengkap." }
        val next = raw[i + 1]
        when (next) {
            '"', '\\', '/' -> out.append(next)
            'b' -> out.append('\b')
            'f' -> out.append('\u000C')
            'n' -> out.append('\n')
            'r' -> out.append('\r')
            't' -> out.append('\t')
            'u' -> {
                require(i + 5 < end) { "Escape unicode tidak lengkap." }
                val hex = raw.substring(i + 2, i + 6)
                out.append(hex.toInt(16).toChar())
                i += 4
            }
            else -> throw IllegalArgumentException("Escape sequence tidak didukung: \\$next")
        }
        i += 2
    }
    return out.toString()
}

private val invalidFileChars = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]+")

/** Sanitizes a display title into a portable `.md` filename matching `core/src/skills.rs`. */
internal fun safeExportFileName(title: String, fallback: String): String {
    val cleaned = title
        .replace(invalidFileChars, "-")
        .replace(Regex("\\s+"), " ")
        .trim(' ', '.', '-')
        .take(80)
        .dropLastWhile { it.isHighSurrogate() }
        .trimEnd(' ', '.', '-')
    val base = cleaned.ifBlank { fallback }
    return if (base.endsWith(".md", ignoreCase = true)) base else "$base.md"
}

/** Canonical export filename: `SKILL.md` for skills (matches Windows), sanitized `<name>.md` for prompts. */
internal fun Entry.exportFileName(): String =
    if (skill) "SKILL.md" else safeExportFileName(name, "prompt")

/** Serializes a Skill or Prompt to Markdown matching `core/src/skills.rs`. */
internal fun Entry.toMarkdown(): String = if (skill) {
    "---\nname: ${quoteYamlString(name)}\ndescription: ${quoteYamlString(description)}\n---\n\n$body\n"
} else {
    val normalized = body.removePrefix("\uFEFF")
    if (normalized.endsWith("\n")) normalized else "$normalized\n"
}

fun contextDraft(messages: List<Message>): String {
    if (messages.isEmpty()) return ""
    val intro = "Lanjutkan percakapan ini dari akun lain:\n\n"
    val body = messages.takeLast(12).joinToString("\n\n") {
        (if (it.user) "Saya: " else "Muse: ") + it.text
    }
    val skip = (body.codePointCount(0, body.length) - (8000 - intro.length)).coerceAtLeast(0)
    return intro + body.substring(body.offsetByCodePoints(0, skip))
}

package id.ncholis.muse

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.*

private const val SHARE_STALE_MS = 60 * 60 * 1000L

/** Writes a single Skill or Prompt Markdown file inside `cacheDir/shared/` and returns its FileProvider URI. */
internal fun writeSharedMarkdown(context: Context, entry: Entry): Pair<String, Uri> {
    val sharedDir = File(context.cacheDir, "shared").apply { mkdirs() }
    val cutoff = System.currentTimeMillis() - SHARE_STALE_MS
    sharedDir.listFiles()?.forEach { candidate ->
        if (candidate.isFile && candidate.lastModified() < cutoff) {
            runCatching { candidate.delete() }
        }
    }
    val fileName = entry.exportFileName()
    val target = File(sharedDir, fileName)
    val canonicalDir = sharedDir.canonicalPath + File.separator
    require(target.canonicalPath.startsWith(canonicalDir)) { "Nama berkas ekspor tidak valid." }
    target.writeText(entry.toMarkdown(), Charsets.UTF_8)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.share", target)
    return fileName to uri
}

private suspend fun shareEntry(context: Context, entry: Entry): String? {
    return try {
        val (fileName, uri) = withContext(Dispatchers.IO) { writeSharedMarkdown(context, entry) }
        val markdown = entry.toMarkdown()
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/markdown"
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            putExtra(Intent.EXTRA_TEXT, markdown)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(fileName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val title = if (entry.skill) "Bagikan skill" else "Bagikan prompt"
        context.startActivity(Intent.createChooser(send, title))
        null
    } catch (e: CancellationException) {
        throw e
    } catch (_: ActivityNotFoundException) {
        "Tidak ada aplikasi untuk membagikan berkas."
    } catch (_: Exception) {
        "Gagal menyiapkan berkas untuk dibagikan."
    }
}

@Composable
fun ColumnScope.Skills(prefs: SharedPreferences) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf(prefs.entries()) }
    var skill by rememberSaveable { mutableStateOf(true) }
    var premium by rememberSaveable { mutableStateOf(true) }
    var edit by remember { mutableStateOf<Entry?>(null) }
    var remove by remember { mutableStateOf<Entry?>(null) }
    var pendingExport by remember { mutableStateOf<Entry?>(null) }
    var error by remember { mutableStateOf("") }
    var reading by remember { mutableStateOf(false) }
    var importSkill by rememberSaveable { mutableStateOf(false) }
    val exportDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val target = pendingExport
        pendingExport = null
        if (uri == null || target == null) return@rememberLauncherForActivityResult
        scope.launch {
            error = ""
            val status = try {
                withContext(Dispatchers.IO) {
                    require(uri.scheme == "content") { "Pilih lokasi penyimpanan dari HP." }
                    val output = requireNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                    output.bufferedWriter(Charsets.UTF_8).use { it.write(target.toMarkdown()) }
                }
                "${target.exportFileName()} tersimpan."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "Gagal mengekspor berkas. Coba lokasi lain."
                null
            }
            if (status != null) Toast.makeText(context, status, Toast.LENGTH_SHORT).show()
        }
    }
    fun launchExport(entry: Entry) {
        error = ""
        pendingExport = entry
        exportDoc.launch(entry.exportFileName())
    }
    fun launchShare(entry: Entry) {
        error = ""
        scope.launch {
            shareEntry(context, entry)?.let { error = it }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val asSkill = importSkill
        scope.launch {
            reading = true
            error = ""
            premium = false
            skill = asSkill
            try {
                edit = withContext(Dispatchers.IO) {
                    require(uri.scheme == "content") { "Pilih dokumen dari HP." }
                    val limit = if (asSkill) 1024 * 1024 else 256 * 1024
                    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                        val buffer = ByteArray(limit + 1)
                        var n = 0
                        while (n < buffer.size) {
                            val count = input.read(buffer, n, buffer.size - n)
                            if (count <= 0) break
                            n += count
                        }
                        require(n <= limit) {
                            if (asSkill) "Ukuran berkas skill maksimal 1 MB." else "Ukuran berkas prompt maksimal 256 KB."
                        }
                        buffer.copyOf(n)
                    } ?: error("Berkas tidak terbaca")
                    val markdown = bytes.decodeToString(throwOnInvalidSequence = true)
                    if (asSkill) parseSkill(markdown) else {
                        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),
                            null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) cursor.getString(0) else null
                        }
                        parsePromptMarkdown(markdown, name)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                error = e.message ?: "Periksa format berkas .md atau .txt."
            } catch (_: Exception) {
                error = "Gagal membaca dokumen. Pilih berkas .md atau .txt berformat UTF-8."
            } finally {
                reading = false
            }
        }
    }
    fun chooseMarkdown(asSkill: Boolean) {
        importSkill = asSkill
        pick.launch(arrayOf("*/*"))
    }
    val type = MaterialTheme.typography
    val selected = entries.filter { it.skill == skill }
    Column(Modifier.weight(1f).padding(horizontal = 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Koleksi", Modifier.weight(1f), style = type.headlineSmall)
            if (!premium) Button({ edit = Entry(skill) }, enabled = !reading) {
                Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                Text(if (skill) " Buat skill" else " Buat prompt")
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(premium, { premium = true }, { Text("Premium") }, enabled = !reading)
            FilterChip(!premium && skill, { premium = false; skill = true }, { Text("Skills") }, enabled = !reading)
            FilterChip(!premium && !skill, { premium = false; skill = false }, { Text("Prompt cepat") }, enabled = !reading)
        }
        if (premium) {
            TextButton({ chooseMarkdown(false) }) { Text("Sudah punya filenya? Impor ke Prompt cepat") }
            Products()
        } else LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (selected.isEmpty()) item {
                Text(if (skill) "Simpan instruksi untuk dipakai sebelum pesan di chat."
                    else "Simpan pesan yang sering kamu pakai. Kamu bisa mengeditnya sebelum mengirim.",
                    Modifier.padding(vertical = 18.dp), style = type.bodyMedium)
            }
            items(selected, key = { it.id }) { entry ->
                var menu by remember(entry.id) { mutableStateOf(false) }
                Surface(Modifier.animateItem().fillMaxWidth(), shape = MaterialTheme.shapes.large) { Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable { edit = entry }.padding(18.dp, 16.dp)) {
                        Text(entry.name, style = type.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(entry.description.ifBlank { entry.body }, style = type.bodySmall,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "Menu " + entry.name) }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Ekspor (${entry.exportFileName()})") }, {
                                menu = false
                                launchExport(entry)
                            })
                            DropdownMenuItem({ Text("Bagikan") }, {
                                menu = false
                                launchShare(entry)
                            })
                            HorizontalDivider()
                            DropdownMenuItem({ Text("Hapus", color = MaterialTheme.colorScheme.error) }, {
                                menu = false
                                remove = entry
                            })
                        }
                    }
                } }
            }
        }
        if (!premium) {
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            OutlinedButton({ chooseMarkdown(skill) }, Modifier.fillMaxWidth().padding(vertical = 12.dp),
                enabled = !reading) { Text(when {
                    reading -> "Membaca…"
                    else -> "Impor .md atau .txt"
                }) }
        }
    }
    edit?.let { initial ->
        var entry by remember(initial) { mutableStateOf(initial) }
        val duplicate = entries.any { it.id != entry.id && it.skill == entry.skill && it.name.equals(entry.name.trim(), true) }
        val canSave = !duplicate && entry.name.isNotBlank() && entry.body.isNotBlank()
        val existing = entries.any { it.id == initial.id }
        AlertDialog({ edit = null }, title = { Text(if (entry.skill) "Skill" else "Prompt cepat") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(entry.name, { entry = entry.copy(name = it) }, singleLine = true,
                        label = { Text("Nama") }, isError = duplicate)
                    if (duplicate) Text("Nama sudah dipakai.", color = MaterialTheme.colorScheme.error)
                    if (entry.skill) OutlinedTextField(entry.description, { entry = entry.copy(description = it) },
                        label = { Text("Deskripsi") }, maxLines = 3)
                    OutlinedTextField(entry.body, { entry = entry.copy(body = it) },
                        label = { Text(if (entry.skill) "Instruksi" else "Isi prompt") }, minLines = 4, maxLines = 9)
                    if (existing && canSave) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton({ launchExport(entry.copy(name = entry.name.trim())) }) { Text("Ekspor") }
                        TextButton({ launchShare(entry.copy(name = entry.name.trim())) }) { Text("Bagikan") }
                    }
                    Text("Tersimpan di HP ini. Periksa isinya sebelum dipakai.", style = type.bodySmall)
                }
            },
            dismissButton = { TextButton({ edit = null }) { Text("Batal") } },
            confirmButton = { Button({
                prefs.saveEntry(entry.copy(name = entry.name.trim()))
                entries = prefs.entries()
                edit = null
            }, enabled = canSave) { Text("Simpan") } })
    }
    remove?.let { entry ->
        AlertDialog({ remove = null }, title = { Text("Hapus " + entry.name + "?") },
            dismissButton = { TextButton({ remove = null }) { Text("Batal") } },
            confirmButton = { TextButton({
                prefs.edit().remove("entry-" + entry.id).apply()
                entries = prefs.entries()
                remove = null
            }) { Text("Hapus", color = MaterialTheme.colorScheme.error) } })
    }
}

internal data class SlashState(val active: Boolean, val query: String, val matches: List<Entry>)

/** Matches web/js/prompts.js: slash command triggers only when draft starts with `/` without newline. */
internal fun filterSlashEntries(entries: List<Entry>, draft: String): SlashState {
    val active = draft.startsWith("/") && !draft.contains('\n')
    if (!active) return SlashState(active = false, query = "", matches = entries)
    val query = draft.drop(1)
    val matches = entries.filter { it.name.contains(query, ignoreCase = true) }
    return SlashState(active = true, query = query, matches = matches)
}

/** Inserts a prompt or skill entry, replacing active slash text and enforcing maxLength safely. */
internal fun applySlashEntry(entry: Entry, draft: String, maxLength: Int = Int.MAX_VALUE): Pair<String, Boolean> {
    val slash = draft.startsWith("/") && !draft.contains('\n')
    val inserted = entry.insert(if (slash) "" else draft)
    if (inserted.length <= maxLength) return inserted to false
    val clipped = inserted.take(maxLength).dropLastWhile { it.isHighSurrogate() }
    return clipped to true
}

@Composable
fun Shortcuts(
    entries: List<Entry>,
    draft: String,
    enabled: Boolean,
    insert: (String) -> Unit,
    maxLength: Int = Int.MAX_VALUE,
    onTruncated: () -> Unit = {},
) {
    if (entries.isEmpty()) return
    val state = filterSlashEntries(entries, draft)
    if (state.active && state.matches.isEmpty()) {
        Text(
            "Tidak ada prompt atau skill untuk \"/${state.query}\".",
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        return
    }
    LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(state.matches, key = { it.id }) { entry ->
            val label = when {
                state.active && entry.skill -> "Skill · /${entry.name}"
                state.active -> "/${entry.name}"
                entry.skill -> "Skill · ${entry.name}"
                else -> entry.name
            }
            AssistChip({
                val (next, truncated) = applySlashEntry(entry, draft, maxLength)
                insert(next)
                if (truncated) onTruncated()
            }, {
                Text(label, Modifier.widthIn(max = 200.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }, enabled = enabled)
        }
    }
}

@Composable
fun ContinueDialog(accounts: List<Account>, initial: String, dismiss: () -> Unit, transfer: (String, String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    var target by remember { mutableStateOf(bestAccount(accounts)?.id ?: accounts.firstOrNull()?.id) }
    AlertDialog(dismiss, title = { Text("Lanjut di akun lain") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (accounts.isEmpty()) Text("Masuk ke akun kedua dan perbarui kuotanya dari halaman Akun.")
            else {
                Text("Pilih tujuan dan periksa teks. Pesan belum dikirim.")
                accounts.forEach { a ->
                    Row(Modifier.fillMaxWidth().clickable { target = a.id }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(target == a.id, { target = a.id })
                        Text(a.name + " · " + a.quota)
                    }
                }
                OutlinedTextField(text, { text = it }, label = { Text("Konteks terakhir") }, minLines = 4, maxLines = 9)
            }
        }
    }, dismissButton = { TextButton(dismiss) { Text("Batal") } },
        confirmButton = { if (target != null) Button({ target?.let { transfer(it, text) } },
            enabled = text.isNotBlank()) { Text("Buka akun") } })
}

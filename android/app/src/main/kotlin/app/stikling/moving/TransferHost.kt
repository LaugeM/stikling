package app.stikling.moving

import android.content.res.Resources
import android.util.AtomicFile
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import app.stikling.problems.BackButton
import app.stikling.problems.Page
import app.stikling.problems.PrimaryButton
import app.stikling.problems.SecondaryButton
import app.stikling.problems.Title
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.*
import app.stikling.R
import app.stikling.core.compare.*
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.imports.*
import app.stikling.core.moving.*
import app.stikling.imports.ReceiptFile
import app.stikling.core.names.*
import app.stikling.core.settings.DateStyle
import app.stikling.core.settings.SettingsReader
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.latestSettings
import app.stikling.core.today.*
import app.stikling.catalogue.dayText
import app.stikling.edits.sheetOwner
import app.stikling.storage.saveWrites
import java.io.File
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone
import kotlin.time.Clock

/** Connections and permission checks shared by the five independent destinations. No network request is made here. */
internal class TransferSession(
    val store: RecordStore, val active: ActiveRecords, val language: String, val dictionary: PlantDictionary,
    private val current: () -> Boolean, private val changed: () -> Unit,
    val everyday:List<EverydayNames> = emptyList(),
    val clock: Clock = Clock.System, val zone: TimeZone = TimeZone.currentSystemDefault(),
    val dateStyle: DateStyle = DateStyle.DayFirst,
) {
    val everydayIndex by lazy { importEveryday(everyday) }
    val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer
    /** A stored day in the person's own date order. A month or a year alone is shown as that. */
    fun date(value: String): String = if (Regex("[0-9]{4}-[0-9]{2}").matches(value)) runCatching {
        java.time.YearMonth.parse(value).format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.forLanguageTag(language)))
    }.getOrDefault(value) else dayText(value, language, dateStyle)
    fun context() = WriteContext(active.space, clock.now(), zone, active.personId) { UUID.randomUUID().toString() }
    suspend fun moving() = MovingHousePageLoader(store).load(context(), role, language)
    suspend fun importing(kind: ImportKind) = ImportPageLoader(store, context()).load(kind, role, listOf(language))
    suspend fun comparing() = FriendCompareLoader(store, active.space).load(language, role)
    suspend fun <T> write(build: suspend () -> Pair<List<RecordWrite>, T>): T =
        store.saveWrites({ current() && active.canEdit }, changed) {
            val (writes,result)=build()
            // These are commands on current rows (not a replace-object edit form). The batch screen also
            // checks its opened snapshot; no resurrection or silent merge is authorised by a button tap.
            val newlyCreated=writes.filterIsInstance<RecordWrite.New>().mapTo(mutableSetOf()){it.record.key}
            val checked=writes.map { write ->
                if(write is RecordWrite.Edit && write.key !in newlyCreated) {
                    val live=requireNotNull(store.find(write.key))
                    val base=EditBase.of(live,live,EditAnswers(),context())
                    base.writes(listOf(write),context()).single()
                } else write
            }
            checked to result
        }.second
}

internal class Words(val res: Resources) {
    fun get(key: String, vararg args: Any?): String {
        val template = res.getString(requireNotNull(transferStrings[key]) { key })
        return Regex("""\{(\d+)(?:[^}]*)?\}""").replace(template) { hit ->
            args.getOrNull(hit.groupValues[1].toInt())?.toString() ?: hit.value
        }
    }
    fun count(key: String, n: Int) = get(key + (if (n == 1) "_One" else "_Other"), n)
}

/** The saved-state bundle holds a random file token, never the person's pasted file or a large map of rows. */
internal class TransferDraft(root: File, token: String, private val owner: String) : ReceiptFile {
    private val disk = AtomicFile(File(root, UUID.fromString(token).toString()))
    override fun load(): String? = try {
        disk.openRead().bufferedReader(Charsets.UTF_8).use { if (it.readLine() == owner) it.readText() else null }
    } catch (_: java.io.FileNotFoundException) { null }
    override fun save(text: String) {
        disk.baseFile.parentFile?.mkdirs()
        val out = disk.startWrite()
        try {
            out.write((owner + "\n" + text).toByteArray(Charsets.UTF_8)); disk.finishWrite(out)
        } catch (e: Exception) { disk.failWrite(out); throw e }
    }
    override fun clear() = disk.delete()
}

/** Supply only around a destination reached from a different parent (e.g. Wishlist rather than More). */
internal val LocalTransferParentLabel = compositionLocalOf<String?> { null }

@Composable
internal fun TransferHost(view: CollectionView, page: String, title: String, defaultParent: Int, edit: Boolean, back: () -> Unit,
    body: @Composable (TransferSession, Words, File) -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val resources = LocalResources.current
    val language = stringResource(R.string.today_language)
    val words = remember(resources, language) { Words(resources) }
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val active = sync.active?.takeIf { it.space == view.space }
    key(page, active?.sheetOwner) {
        Page {
            BackButton(LocalTransferParentLabel.current ?: stringResource(defaultParent), back)
            Title(words.get(title))
            if (active == null || edit && !active.canEdit) {
                val msg = if (active == null) words.get("Shared.Loading") else words.get("Gate")
                Notice(msg)
            } else {
                var session by remember(active, language) { mutableStateOf<TransferSession?>(null) }
                var failed by remember(active) { mutableStateOf(false) }
                var attempt by remember { mutableIntStateOf(0) }
                LaunchedEffect(active, language, attempt) {
                    failed=false
                    try {
                        val files=withContext(Dispatchers.IO){listOf(language.substringBefore('-'),"en").distinct().mapNotNull{lang ->
                            try { app.assets.open("everyday-names."+lang+".json").bufferedReader().use { EverydayNames.read(it.readText()) } }
                            catch(_:java.io.FileNotFoundException){null}
                        }}
                        val store = app.records.open()
                        val dates = SettingsReader(store.latestSettings(active.person, TimeZone.currentSystemDefault())?.data)
                            .choice("dates", DateStyle.entries) ?: DateStyle.DayFirst
                        session = TransferSession(store, active, language, app.names.dictionary(),
                        { app.sync.state.value.active == active }, { app.sync.localWrite(active) }, files, dateStyle = dates) }
                    catch(e: CancellationException) { throw e } catch(_: Exception) { failed=true }
                }
                val ready = session
                if (ready != null) body(ready, words, File(app.noBackupFilesDir, "transfer-drafts"))
                else if (failed) TButton(words.get("Retry")) { attempt++ } else Notice(words.get("Shared.Loading"))
            }
        }
    }
}

@Composable internal fun TButton(label: String, enabled: Boolean = true, click: () -> Unit) =
    SecondaryButton(label, enabled, click)

@Composable internal fun TPrimary(label: String, enabled: Boolean = true, click: () -> Unit) =
    PrimaryButton(label, enabled, click, Modifier.fillMaxWidth())

@Composable internal fun Notice(label:String) { Text(label, Modifier.semantics { liveRegion=LiveRegionMode.Polite }) }

@Composable internal fun Choice(label:String, value:String, choices:List<Pair<String,String>>, choose:(String)->Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val shown=choices.firstOrNull { it.first==value }?.second.orEmpty()
    TButton(listOf(label,shown).filter { it.isNotBlank() }.joinToString(": ")) { open=!open }
    if(open) Column { choices.forEach { (id,text) -> TButton(text) { open=false;choose(id) } } }
}


internal const val LostDraft = "!lost"

internal fun ReceiptFile.saveDraft(value: String, token: String): String = try {
    save(value)
    if (load() == value) token else LostDraft
} catch (_: Exception) { LostDraft }

internal fun ReceiptFile.restoreDraft(saved: String, token: String): String = try {
    if (saved == token) load() ?: LostDraft else LostDraft
} catch (_: Exception) { LostDraft }

/** Large transient selections are not parcelled in the activity's transaction. Only their UUID is. */
@Composable internal fun diskDraft(root:File,owner:String,default:String):MutableState<String> {
    val token=rememberSaveable { UUID.randomUUID().toString() }
    val disk=remember(root,token,owner){ TransferDraft(root,token,owner) }
    return rememberSaveable(token,stateSaver=androidx.compose.runtime.saveable.Saver<String,String>(
        save={ value->disk.saveDraft(value,token) },
        restore={ saved->disk.restoreDraft(saved,token) }
    )) { mutableStateOf(default) }
}

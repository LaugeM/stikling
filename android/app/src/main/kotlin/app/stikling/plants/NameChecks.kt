package app.stikling.plants

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.model.NameQualifier
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isDeleted
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One check of a plant's name, as it is stored. */
internal data class NameCheckRow(val id: String, val checkedOn: LocalDate, val how: String?, val photoId: String?, val createdAt: Instant?)

/** The checks of one plant, and whether its name is still unsure. */
internal data class NameCheckHistory(val needsChecking: Boolean, val checks: List<NameCheckRow>) {
    val latest get() = checks.firstOrNull()
    /** The panel is shown when the name is unsure or a check is kept, as on the web. */
    val shown get() = needsChecking || checks.isNotEmpty()
}

internal object NameChecks {
    /** The ways a name can be checked, as the web stores them. */
    val ways = listOf("sellerTag", "societyList", "key", "person", "other")

    /** Cf, Aff and Sp say the name is unsure, and so worth checking. */
    fun needsChecking(qualifier: NameQualifier?) =
        qualifier == NameQualifier.Cf || qualifier == NameQualifier.Aff || qualifier == NameQualifier.Sp

    /** How a stored [how] reads: one of [ways], or "other" for one that isn't known. Null when there is none. */
    fun knownHow(how: String?): String? {
        val text = how?.trim() ?: return null
        if (text.isEmpty()) return null
        return ways.firstOrNull { it.equals(text, ignoreCase = true) } ?: "other"
    }

    /** The plant's checks, newest first by day, then by when they were written, then by id, as the web orders them. */
    suspend fun history(store: RecordStore, space: RecordSpace, plantId: String, qualifier: NameQualifier?, zone: TimeZone): NameCheckHistory {
        val target = guid(plantId) ?: return NameCheckHistory(needsChecking(qualifier), emptyList())
        val checks = store.listReadable(space, RecordKinds.nameChecks.name).mapNotNull { row ->
            if (row.isDeleted()) return@mapNotNull null
            val data = row.data
            if (guid(data.text("plantId")) != target) return@mapNotNull null
            val day = data.text("checkedOn")?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return@mapNotNull null
            NameCheckRow(row.key.id, day, data.text("how"), data.text("photoId")?.let(::guid), timestamp(data.text("createdAt"), zone))
        }.sortedWith(compareByDescending<NameCheckRow> { it.checkedOn }.thenByDescending { it.createdAt }.thenByDescending { it.id })
        return NameCheckHistory(needsChecking(qualifier), checks)
    }
}

/** A field read as the web reads it: a string, trimmed, or null. */
private fun JsonObject.text(name: String): String? =
    (webField(name) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.ifEmpty { null }

/** What the form for a check holds. The day is null for today, as in the note form. */
@Serializable
internal data class NameCheckDraft(val day: String? = null, val how: String = "sellerTag", val photoId: String? = null) {
    val date get() = day?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
}

internal val nameCheckDraftSaver = Saver<NameCheckDraft, String>(
    save = { Json.encodeToString(NameCheckDraft.serializer(), it) },
    restore = { Json.decodeFromString(NameCheckDraft.serializer(), it) },
)

/** How the check was made, in words. A way that isn't known reads as other, as the web reads it. */
@Composable
internal fun howLabel(how: String?): String = stringResource(when (NameChecks.knownHow(how)) {
    "sellerTag" -> R.string.name_check_how_seller_tag
    "societyList" -> R.string.name_check_how_society_list
    "key" -> R.string.name_check_how_key
    "person" -> R.string.name_check_how_person
    else -> R.string.name_check_how_other
})

/**
 * The checks of the plant's name, under the name on the page. Shown when the name is unsure or a check is kept.
 * An editor gets the link that opens the form; everyone can read the checks and open the photo of a check.
 */
@Composable
internal fun NameCheckPanel(
    history: NameCheckHistory, pictures: List<PlantPicture>, name: String, photos: PagePhotos, text: DiaryText,
    today: LocalDate, canEdit: Boolean, open: () -> Unit, openPhoto: (String) -> Unit, modifier: Modifier = Modifier,
) {
    if (!history.shown) return
    var unfolded by rememberSaveable { mutableStateOf(false) }
    Column(modifier) {
        Text(stringResource(R.string.name_check_heading), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        val latest = history.latest
        Meta(if (latest == null) stringResource(R.string.name_check_never) else
            stringResource(R.string.name_check_latest, text.date(latest.checkedOn, today), howLabel(latest.how)))
        if (history.needsChecking && canEdit) {
            TextButton({ open() }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.name_check_link)) }
        }
        if (history.checks.isEmpty()) return@Column
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { unfolded = !unfolded }.semantics(mergeDescendants = true) {
            if (unfolded) collapse { unfolded = false; true } else expand { unfolded = true; true }
        }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.name_check_all, history.checks.size.toString()), Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall)
            Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(20.dp).rotate(if (unfolded) 180f else 0f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnimatedVisibility(unfolded) {
            Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (check in history.checks) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("${text.date(check.checkedOn, today)} · ${howLabel(check.how)}", Modifier.weight(1f))
                        check.photoId?.let { id ->
                            val picture = pictures.firstOrNull { it.id == id }
                            // A check keeps the id of its photo even when the photo is gone
                            if (picture == null) Meta(stringResource(R.string.name_check_evidence_gone))
                            else photos.Show(picture, name, Modifier.size(56.dp)) { openPhoto(picture.id) }
                        }
                    }
                }
            }
        }
    }
}

/** The form that saves a check of the name. The name itself is not changed, and every check is kept as a new row. */
@Composable
internal fun NameCheckSheet(
    draft: NameCheckDraft, pictures: List<PlantPicture>, name: String, photos: PagePhotos, today: LocalDate,
    words: DiaryText, busy: Boolean, problem: SaveProblem?, change: (NameCheckDraft) -> Unit, close: () -> Unit, submit: () -> Unit,
) {
    val day = draft.date ?: today
    Sheet(stringResource(R.string.name_check_heading), stringResource(R.string.plant_page_save),
        ready = draft.date != null, busy = busy, problem = problem, close = close, submit = submit,
        holds = true, changed = draft != NameCheckDraft(day = today.toString())) {
        DayField(stringResource(R.string.name_check_day), words.picked(day, today), day, today, today) {
            change(draft.copy(day = it.toString()))
        }
        Choices(R.string.name_check_how) {
            for (way in NameChecks.ways) Choice(draft.how == way, howLabel(way)) { change(draft.copy(how = way)) }
        }
        Choices(R.string.name_check_photo_label) {
            for ((index, picture) in pictures.withIndex()) EvidencePick(picture, draft.photoId == picture.id, name, photos,
                stringResource(R.string.name_check_evidence, (index + 1).toString(), photos.caption(picture, words, today)).trim()) {
                change(draft.copy(photoId = if (draft.photoId == picture.id) null else picture.id))
            }
            Choice(draft.photoId == null, stringResource(R.string.name_check_no_photo)) { change(draft.copy(photoId = null)) }
        }
        Meta(stringResource(R.string.name_check_photo_hint))
        Meta(stringResource(R.string.name_check_form_hint))
    }
}

/** A photo of the plant as the evidence of a check. Tap it to pick it, and tap it again to take it back. */
@Composable
private fun EvidencePick(picture: PlantPicture, picked: Boolean, name: String, photos: PagePhotos, label: String, pick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(64.dp).clip(ControlShape)
        .border(2.dp, if (picked) colors.primary else colors.outlineVariant, ControlShape)
        .semantics(mergeDescendants = true) {
            selected = picked
            contentDescription = label
        }
        .clickable(role = Role.Button, onClick = pick)) {
        photos.Show(picture, name, Modifier.fillMaxSize())
    }
}

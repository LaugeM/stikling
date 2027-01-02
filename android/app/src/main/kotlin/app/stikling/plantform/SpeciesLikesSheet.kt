package app.stikling.plantform

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import app.stikling.ActiveRecords
import app.stikling.FormSheet
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.plantform.SpeciesLikesChanged
import app.stikling.core.plantform.SpeciesLikesOffer
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.GoodMonthKind
import app.stikling.core.today.WriteContext
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.MainButton
import app.stikling.rooms.SheetBody
import app.stikling.storage.saveWrites
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

private val revisedOffers = draftSaver<SpeciesLikesOffer>()

@Composable
internal fun SpeciesLikesSheet(app: StiklingApplication, active: ActiveRecords, initial: SpeciesLikesOffer, text: PlantFormText, close: () -> Unit) {
    var revised by rememberSaveable(initial.version, stateSaver = revisedOffers) { mutableStateOf<SpeciesLikesOffer?>(null) }
    val offer = revised ?: initial
    var stale by rememberSaveable(initial.version) { mutableStateOf(false) }
    var names by remember(offer) { mutableStateOf<List<String>?>(null) }
    var failure by rememberSaveable(offer.version) { mutableStateOf(false) }
    var waiting by remember { mutableStateOf(false) }
    fun recheck(changed: SpeciesLikesChanged) {
        names = null
        stale = true
        if (changed.next != null) revised = changed.next
    }
    val scope = rememberCoroutineScope()
    var readAttempt by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(offer, active, readAttempt) {
        failure = false
        try {
            names = withContext(Dispatchers.IO) { offer.names(app.records.open().list(active.space, RecordKinds.plants.name), active.space) }
        } catch (e: CancellationException) { throw e }
        catch (e: SpeciesLikesChanged) { recheck(e) }
        catch (_: Exception) { failure = true }
    }
    GuardForm("plant-likes:" + offer.sourceId, active.space.id, null, false, false, close, saving = waiting)
    FormSheet({ if (!waiting) close() }, saving = waiting) {
        SheetBody(stringResource(R.string.plant_offer_title, offer.genus + " " + offer.species)) {
            val lines = mutableListOf<String>()
            for ((key, raw) in offer.values) {
                val kind = GoodMonthKind.entries.firstOrNull { it.name == key }
                lines += when {
                    kind != null -> text.months(kind) + ": " + text.months((raw as JsonArray).map { it.jsonPrimitive.int })
                    raw == JsonNull -> stringResource(when (key) {
                        "likesLight" -> R.string.plant_no_likes_light
                        "likesWater" -> R.string.plant_no_likes_water
                        "likesHumidity" -> R.string.plant_no_likes_humidity
                        "growingSeason" -> R.string.plant_no_likes_season
                        "restHow" -> R.string.plant_no_likes_rest
                        else -> R.string.plant_no_likes_temperature
                    })
                    key == "lowestTemperature" -> text.units.boxed(key, raw) + " " + text.degrees
                    else -> text.choice(key, raw.jsonPrimitive.content)
                }
            }
            Hint(stringResource(if (offer.count == 1) R.string.plant_offer_one else R.string.plant_offer_many, lines.joinToString(" · "), offer.count))
            names?.forEach { Text(it) }
            if (stale) Hint(stringResource(R.string.plant_offer_changed))
            if (failure) {
                Text(stringResource(R.string.list_failed), color = MaterialTheme.colorScheme.error)
                if (names == null) LinkButton(stringResource(R.string.plants_retry), { readAttempt++ })
            }
            MainButton(stringResource(R.string.plant_set_for_all, offer.count), go@{
                if (waiting || names == null) return@go
                waiting = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val store = app.records.open()
                            store.saveWrites(isCurrent = { active.canEdit && app.sync.state.value.active == active }, saved = { app.sync.localWrite(active) }) {
                                val ctx = WriteContext(active.space, Clock.System.now(), TimeZone.currentSystemDefault(), active.personId) { Uuid.random().toString() }
                                offer.writes(store.list(active.space, RecordKinds.plants.name), CollectionRole.Editor, ctx) to Unit
                            }
                        }
                        close()
                    } catch (e: CancellationException) { throw e }
                    catch (e: SpeciesLikesChanged) { recheck(e) }
                    catch (_: Exception) { failure = true }
                    finally { waiting = false }
                }
            }, enabled = names != null && active.canEdit && !waiting)
            LinkButton(stringResource(R.string.plant_only_this), close, enabled = !waiting)
        }
    }
}

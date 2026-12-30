package app.stikling.swap

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.compare.CompareCover
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.RecordReader
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.plantform.PlantActionWrites
import app.stikling.core.swap.*
import app.stikling.moving.*
import app.stikling.numbers.yearOwnerIdentity
import app.stikling.plantform.Chips
import app.stikling.problems.*
import app.stikling.rooms.PickChip
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import kotlinx.coroutines.*

private fun Resources.stage(stage: PropagationStage?) = getString(when (stage) {
    PropagationStage.Rooted -> R.string.offer_text_swapstagerooted
    PropagationStage.Rooting -> R.string.offer_text_swapstagerooting
    else -> R.string.offer_text_swapstagestarted
})

private fun Resources.detail(kind: Offer, count: Int, stage: PropagationStage?) = when (kind) {
    Offer.Cutting -> getString(if (count == 1) R.string.offer_text_swaptilecuttings_one
        else R.string.offer_text_swaptilecuttings_other, count, stage(stage))
    Offer.OnRequest -> getString(R.string.offer_text_swaplistonrequest)
    Offer.Plant -> if (count == 1) getString(R.string.offer_text_swaptileplant)
        else getString(R.string.offer_text_swaptileplants, count)
}

internal fun Resources.swapText(list: SwapList, nicknames: Boolean, footer: Boolean, details: Boolean): String {
    val lines = list.text(getString(R.string.offer_text_swapunnamedplant), nicknames, details)
    val money = DecimalFormat("0.##", DecimalFormatSymbols.getInstance(configuration.locales[0]))
    return buildString {
        append(getString(R.string.offer_text_swaplistheading))
        for ((kind, group) in lines.groupBy { it.kind }) {
            append("\n\n")
            append(getString(when (kind) {
                Offer.Cutting -> R.string.offer_text_swaplistcuttings
                Offer.OnRequest -> R.string.offer_text_swaplistonrequest
                Offer.Plant -> R.string.offer_text_swaplistplants
            }))
            for (row in group) {
                appendLine()
                append(when {
                    row.stage != null -> getString(R.string.offer_text_swapcuttingline, row.name, row.count, stage(row.stage))
                    row.count > 1 -> getString(R.string.offer_text_swapplantcount, row.name, row.count)
                    else -> row.name
                })
                if (row.details.isNotEmpty()) {
                    val names = row.details.joinToString(", ") {
                        val price = it.price?.toBigDecimalOrNull()?.takeIf { n -> n.signum() > 0 }
                        if (price == null) it.name else getString(R.string.offer_text_swapreservednameprice, it.name, money.format(price))
                    }
                    append(getString(R.string.offer_text_swapreservedfor, names))
                }
            }
        }
        if (footer) append("\n\n" + getString(R.string.offer_text_keptinstikling))
    }
}

private suspend fun TransferSession.offers() = loadSwap(store, active.space, RecordReader(zone),
    EverydayNameBook(everyday, language), language)

@Composable
internal fun SwapScreen(view: CollectionView, parent: Int, back: () -> Unit, open: (String) -> Unit, plants: (() -> Unit)?) {
    var sharing by rememberSaveable(view.space.id) { mutableStateOf(false) }
    BackHandler(sharing) { sharing = false }
    TransferHost(view, "swap", if (sharing) "SwapShare" else "Swap",
        if (sharing) R.string.offer_swaptitle else parent, false, { if (sharing) sharing = false else back() }) { session, words, _ ->
        var attempt by remember { mutableIntStateOf(0) }
        var failed by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        var list by remember(session, view, attempt) { mutableStateOf<SwapList?>(null) }
        LaunchedEffect(session, view, attempt) {
            failed = false
            try { list = withContext(Dispatchers.IO) { session.store.withPullLock { session.offers() } } }
            catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
        }
        Muted(stringResource(R.string.offer_intro))
        if (failed) {
            ErrorLine(stringResource(R.string.offer_reload))
            TButton(words.get("Retry")) { attempt++ }
            return@TransferHost
        }
        val shown = list ?: return@TransferHost
        LaunchedEffect(shown) { if (shown.rows.isEmpty()) sharing = false }
        if (sharing && shown.rows.isNotEmpty()) {
            ShareOptions(view, shown, session)
            return@TransferHost
        }
        if (shown.rows.isNotEmpty()) TPrimary(stringResource(R.string.offer_swapsharetitle)) { sharing = true }
        TButton(stringResource(R.string.r7_transfer_compare_entrylink)) { open("compare:") }
        if (shown.rows.isEmpty()) Panel {
            Body(stringResource(R.string.offer_swapemptynothing))
            if (session.active.canEdit) Muted(stringResource(R.string.offer_swapemptyhow))
            if (plants != null) TButton(stringResource(R.string.offer_swapgotoplants)) { plants() }
        }
        for ((kind, rows) in shown.rows.groupBy { it.kind }) {
            Heading(stringResource(when (kind) {
                Offer.Cutting -> R.string.offer_swapcuttings
                Offer.OnRequest -> R.string.offer_swaponrequest
                Offer.Plant -> R.string.offer_swapplants
            }))
            for (row in rows) Panel {
                if (kind != Offer.Cutting) CompareCover(view.space, row.cover?.id, null, true, false)
                QuietButton(row.display, true, { open(if (kind == Offer.Cutting) "propagation:${row.id}" else "plant:${row.id}") })
                if (kind == Offer.Cutting) {
                    Body(if (row.count == 0) stringResource(R.string.offer_swapallreserved)
                        else words.res.detail(kind, row.count, row.stage))
                } else row.subtitle?.let { Muted(it) }
                if (row.held.isNotEmpty()) Muted(stringResource(R.string.offer_swapreservedfor, row.held.joinToString { it.name }))
            }
        }
        val n = shown.tagged.size
        if (n > 0 && session.active.canEdit) Panel {
            fun convert(mark: String) {
                if (busy) return
                busy = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            session.write {
                                val fresh = session.offers().tagged
                                check(fresh.associate { it.key to it.json } == shown.tagged.associate { it.key to it.json })
                                PlantActionWrites.setSpare(fresh, mark, session.role, session.context()) to Unit
                            }
                        }
                        attempt++
                    } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
                    finally { busy = false }
                }
            }
            Heading(stringResource(R.string.offer_swapconverttitle, pluralStringResource(R.plurals.today_plants, n, n.toString())))
            Muted(stringResource(if (n == 1) R.string.offer_swapconvertbody_one else R.string.offer_swapconvertbody_other))
            TButton(stringResource(R.string.offer_swapconvertcuttings), !busy) { convert("CuttingsToSpare") }
            TButton(stringResource(if (n == 1) R.string.offer_swapconvertitself_one else R.string.offer_swapconvertitself_other),
                !busy) { convert("UpForSwap") }
        }
    }
}

@Composable
private fun ShareOptions(view: CollectionView, list: SwapList, session: TransferSession) {
    val context = LocalContext.current
    val app = context.applicationContext as StiklingApplication
    val res = context.resources
    var pictures by rememberSaveable { mutableStateOf(true) }
    var nicknames by rememberSaveable { mutableStateOf(false) }
    var footer by rememberSaveable { mutableStateOf(true) }
    // Consent belongs to this preview only. Never restore it or carry it over to a changed list.
    var details by remember(list) { mutableStateOf(false) }
    Chips {
        for (picture in listOf(true, false)) {
            PickChip(stringResource(if (picture) R.string.offer_swaptabpicture else R.string.offer_swaptabtext),
                pictures == picture, onClick = {
                    if (pictures != picture) details = false
                    pictures = picture
                })
        }
    }
    CheckRow(stringResource(R.string.offer_swapnicknames), nicknames, { nicknames = it })
    if (pictures) {
        val tiles = remember(list, nicknames) {
            list.pictures(res.getString(R.string.offer_text_swapunnamedplant), nicknames).map {
                SwapTile(it.name, res.detail(it.kind, it.count, it.stage), it.kind == Offer.Cutting, it.cover?.id, it.cover)
            }
        }
        if (tiles.isEmpty()) Muted(stringResource(R.string.offer_none))
        else SwapPictures(view, tiles, yearOwnerIdentity(session.active))
    } else {
        CheckRow(stringResource(R.string.offer_swapfooter), footer, { footer = it })
        if (list.rows.any { it.held.isNotEmpty() })
            CheckRow(stringResource(R.string.offer_swapsharedetails), details, { details = it })
        val text = res.swapText(list, nicknames, footer, details)
        var message by remember(text) { mutableIntStateOf(0) }
        Panel { Heading(stringResource(R.string.offer_swappreview)); Body(text) }
        fun send(copy: Boolean) {
            if (app.collectionView.value != view || app.sync.state.value.active != session.active) {
                message = R.string.offer_reload
                return
            }
            try {
                if (copy) {
                    requireNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(ClipData.newPlainText("", text))
                    message = R.string.offer_sharecopied
                } else context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
                    .setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
            } catch (_: Exception) { message = R.string.offer_sharefailed }
        }
        TPrimary(stringResource(R.string.offer_swapsharetitle)) { send(false) }
        TButton(stringResource(R.string.compare_web_compare_copy)) { send(true) }
        if (message != 0) Notice(stringResource(message))
    }
}

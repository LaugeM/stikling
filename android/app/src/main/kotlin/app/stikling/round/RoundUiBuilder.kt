package app.stikling.round

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.care.CareKind
import app.stikling.core.care.CareLog
import app.stikling.core.care.WateringForm
import app.stikling.core.care.WateringGuess
import app.stikling.core.care.WateringMode
import app.stikling.core.model.Plant
import app.stikling.core.model.Propagation
import app.stikling.core.today.GoingRound
import app.stikling.core.today.NeedsAHand
import app.stikling.core.today.RoundCard
import app.stikling.core.today.RoundDay
import app.stikling.core.today.WateringForms
import app.stikling.today.SubjectNames
import app.stikling.today.TodayUiBuilder
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/**
 * Turns what a [RoundSession] holds into what the round screen shows, with every text resolved. The wording
 * follows the web app's round page. [language] is "da" or "en", the same one the strings in [resources] are in.
 */
internal class RoundUiBuilder(
    private val resources: Resources,
    private val language: String,
    private val request: RoundRequest,
) {
    private val names = SubjectNames(resources)
    private val today = TodayUiBuilder(resources, language)

    fun build(snapshot: RoundSnapshot): RoundUi = when (snapshot.phase) {
        RoundPhase.Loading -> RoundUi.Loading
        RoundPhase.Failed -> RoundUi.Failed(title(snapshot), snapshot.failure.orEmpty(), snapshot.backPlaceName)
        RoundPhase.RoomGone -> RoundUi.Empty(text(R.string.round_going_round), text(R.string.round_room_gone))
        RoundPhase.Empty -> RoundUi.Empty(title(snapshot), nothing(snapshot), snapshot.backPlaceName)
        RoundPhase.Round -> if (snapshot.done) done(snapshot) else going(snapshot)
    }

    private fun title(snapshot: RoundSnapshot) = when (request) {
        RoundRequest.Back -> text(R.string.round_back_list)
        RoundRequest.Due -> text(R.string.round_title_due)
        RoundRequest.Next -> text(R.string.round_title_next)
        is RoundRequest.Room -> snapshot.roomName ?: text(R.string.round_going_round)
    }

    private fun nothing(snapshot: RoundSnapshot) = when (request) {
        RoundRequest.Back -> text(R.string.round_nothing_back)
        RoundRequest.Due -> text(R.string.round_nothing_due)
        RoundRequest.Next -> text(R.string.round_nothing_next)
        is RoundRequest.Room -> text(R.string.round_nothing_in_room, title(snapshot))
    }

    private fun done(snapshot: RoundSnapshot): RoundUi.Done {
        val summary = GoingRound.summarise(snapshot.days)
        val tiles = buildList {
            if (summary.watered > 0) add(RoundTile(summary.watered, text(R.string.round_done_watered)))
            if (summary.lookedOver > 0) add(RoundTile(summary.lookedOver, text(R.string.round_tile_looked_over)))
            add(RoundTile(summary.skipped, text(R.string.round_tile_skipped)))
        }
        return RoundUi.Done(
            title = if (request is RoundRequest.Room) text(R.string.round_room_done, title(snapshot)) else text(R.string.round_all_done),
            tiles = tiles,
            meta = listOfNotNull(
                summary.readings.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.round_readings, it, it) },
                summary.photos.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.round_camera_photos, it, it) },
            ).joinToString(SEPARATOR).ifEmpty { null },
            goThroughSkipped = summary.skipped.takeIf { it > 0 && snapshot.queue.isNotEmpty() }
                ?.let { text(R.string.round_go_through_skipped, it) },
            leaveOutHand = snapshot.leaveOutHand.takeIf { snapshot.hasHand && snapshot.queue.isEmpty() },
            busy = snapshot.busy,
            status = snapshot.failure?.let { text(R.string.round_save_failed) },
            onePlant = snapshot.queue.isEmpty(),
            backPlaceName = snapshot.backPlaceName,
        )
    }

    private fun going(snapshot: RoundSnapshot): RoundUi.Going {
        val index = snapshot.queue[snapshot.pos]
        val card = snapshot.cards[index]
        // As the web: the card before in the round's order, not in the queue, so going through the skipped keeps it
        val previous = snapshot.cards.getOrNull(index - 1)?.heading
        return RoundUi.Going(
            title = title(snapshot),
            position = text(R.string.round_position, snapshot.pos + 1, snapshot.queue.size),
            step = snapshot.pos,
            total = snapshot.queue.size,
            canGoBack = snapshot.pos > 0,
            leaveOutHand = snapshot.leaveOutHand.takeIf { snapshot.hasHand && snapshot.pos == 0 },
            onePlant = snapshot.pos == 0,
            backPlaceName = snapshot.backPlaceName,
            heading = card.heading?.takeIf { snapshot.pos == 0 || previous != it },
            card = card(card, snapshot.days[index], snapshot.careLogs, snapshot.today)
                .copy(photoId = snapshot.covers[card.subject.id], photoToday = snapshot.days[index].photo,
                    canLookOver = snapshot.canLookOver),
            busy = snapshot.busy,
            status = snapshot.failure?.let {
                text(if (it == SOMEONE_ELSES) R.string.round_someone_elses else R.string.round_save_failed)
            },
        )
    }

    private fun card(card: RoundCard, day: RoundDay, logs: List<CareLog>, today: LocalDate): RoundCardUi {
        val subject = card.subject
        val plant = subject as? Plant
        val form = card.form
        val name = card.name
        val dueLine = card.guess?.takeIf { plant != null && card.dueNow && day.wateredId == null }
            ?.let { dueLine(it, today) }
        val dueNamesReading = dueLine != null && card.guess?.let {
            it.form == WateringForm.TopWatered && it.mode == WateringMode.Meter && it.latestReading != null
        } == true
        val lines = listOfNotNull(
            plant?.let { NeedsAHand.line(it, language) }?.let { text(R.string.round_hand_line, it) },
            meta(card, day, logs, today, dueNamesReading)?.takeIf { it.isNotEmpty() }, dueLine,
        )
        val dormantLabel = text(R.string.round_dormant).takeIf { card.dormant }
        return RoundCardUi(
            key = subject.id,
            name = name,
            italicName = plant != null && names.isBotanical(plant),
            species = names.botanicalUnderNickname(subject),
            isPropagation = subject is Propagation,
            lines = lines,
            dormant = card.dormant,
            dormantLabel = dormantLabel,
            showReadings = form == WateringForm.TopWatered,
            reading = day.reading?.value,
            waterLabel = form?.let(::doneLabel),
            watered = day.wateredId != null,
            lookedOver = day.lookedOverId != null,
            description = (listOfNotNull(name, names.botanicalUnderNickname(subject)) + lines + listOfNotNull(dormantLabel))
                .joinToString(", "),
        )
    }

    /** Why the plant is due, as the web's `WateringText.Row`: its usual pace, or what the meter's trend says. */
    internal fun dueLine(guess: WateringGuess, today: LocalDate): String {
        val since = this.today.days(guess.daysSince ?: 0)
        val usual = guess.usualDays ?: 1
        val every = if (usual == 1) text(R.string.round_every_day) else text(R.string.round_every_days, usual)
        val line = when {
            guess.form == WateringForm.TopWatered && guess.mode == WateringMode.Meter -> meterLine(guess, today)
            guess.form == WateringForm.TopWatered -> text(R.string.round_usual_top, every, since)
            guess.form == WateringForm.Reservoir -> text(R.string.round_usual_reservoir, this.today.days(usual), since)
            else -> text(R.string.round_usual_in_water, every, since)
        }
        return if (guess.seasonAdjusted && guess.daysShortening) line + SEPARATOR + text(R.string.round_longer) else line
    }

    private fun meterLine(guess: WateringGuess, today: LocalDate): String {
        val days = today.daysUntil(guess.checkOn ?: today)
        val reading = guess.latestReading ?: return when {
            days <= 0 -> text(R.string.round_dry_now)
            days == 1 -> text(R.string.round_dry_tomorrow)
            else -> text(R.string.round_dry_in, days)
        }
        val ago = this.today.daysAgo(reading.daysAgo)
        return when {
            days <= 0 -> text(R.string.round_dry_now_reading, reading.value, ago)
            days == 1 -> text(R.string.round_dry_tomorrow_reading, reading.value, ago)
            else -> text(R.string.round_dry_in_reading, days, reading.value, ago)
        }
    }

    // "watered 9 days ago · reads 4", or the newest reading when none is logged today
    private fun meta(
        card: RoundCard, day: RoundDay, logs: List<CareLog>, today: LocalDate, dueNamesReading: Boolean,
    ): String? {
        val form = card.form ?: return null
        val mine = logs.filter { !it.isDeleted && it.plantId == card.subject.id }
            .sortedWith(compareByDescending<CareLog> { it.occurredOn }.thenByDescending { it.createdAt })
        val kind = WateringForms.doneKind(form)
        val (done, notYet) = when (form) {
            WateringForm.TopWatered -> R.string.round_last_watered to R.string.round_not_watered
            WateringForm.Reservoir -> R.string.round_last_refilled to R.string.round_not_refilled
            WateringForm.InWater -> R.string.round_last_topped_up to R.string.round_not_topped_up
        }
        val parts = mutableListOf(
            mine.firstOrNull { it.kind == kind }?.let { text(done, this.today.daysAgo(daysBetween(it.occurredOn, today))) }
                ?: text(notYet),
        )
        val reading = day.reading
        if (reading != null) {
            parts += text(R.string.round_reads, reading.value)
        } else if (!dueNamesReading) {
            mine.firstOrNull { it.kind == CareKind.MoistureReading && it.moisture != null }?.let {
                parts += text(R.string.round_last_reading, it.moisture!!, this.today.daysAgo(daysBetween(it.occurredOn, today)))
            }
        }
        return parts.joinToString(SEPARATOR)
    }

    // Floored at 0, so an entry dated today never reads as negative
    private fun daysBetween(then: LocalDate, today: LocalDate) = then.daysUntil(today).coerceAtLeast(0)

    internal fun doneLabel(form: WateringForm) = text(
        when (form) {
            WateringForm.TopWatered -> R.string.round_done_watered
            WateringForm.Reservoir -> R.string.round_done_refilled
            WateringForm.InWater -> R.string.round_done_topped_up
        },
    )

    private fun text(id: Int) = resources.getString(id)

    private fun text(id: Int, vararg args: Any) = resources.getString(id, *args)

    private companion object {
        const val SEPARATOR = " · "
    }
}

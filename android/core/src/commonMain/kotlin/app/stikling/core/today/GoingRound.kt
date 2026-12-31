package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.rooms.RoundOrders
import app.stikling.core.model.*
import kotlinx.datetime.*

data class RoundCard(
    val subject: Subject, val name: String, val heading: String?, val form: WateringForm?,
    val guess: WateringGuess?, val dueNow: Boolean, val dormant: Boolean,
) {
    val subjectType get() = when (subject) {
        is Plant -> SubjectType.Plant
        is Propagation -> SubjectType.Propagation
    }
}
data class RoundReading(val id: String, val value: Int)
data class RoundDay(val reading: RoundReading?, val wateredId: String?, val lookedOverId: String?, val photo: Boolean) {
    val any get() = reading != null || wateredId != null || lookedOverId != null || photo
}
data class RoundSummary(val watered: Int, val lookedOver: Int, val readings: Int, val photos: Int, val skipped: Int)

object GoingRound {
    internal fun <T : Subject> ordered(items: List<T>, scope: Place, places: Places, language: String) =
        items.map { item -> item to places.find(item.placeId)?.takeIf { it.id != scope.id }?.name }
            .sortedWith(compareBy({ it.second != null }, { it.second?.sortName(language) }, { it.first.sortName(language) }))
            .map { it.first to it.second.takeIf { scope.roomId == null } }

    private fun card(
        subject: Subject, name: String, heading: String?, data: TodayData, day: LocalDate, round: WateringRound,
    ): RoundCard {
        val plant = subject as? Plant
        val guess = if (plant != null && data.settings.wateringReminder && plant.wateringReminder)
            round.guessFor(plant).takeIf { it.mode != WateringMode.Learning && it.checkOn != null } else null
        val due = guess?.checkOn != null && guess.checkOn <= day &&
            !data.putOffs.isPutOff(PutOffs.water(subject.id, guess.lastWatered), day)
        return RoundCard(subject, name, heading, plant?.let { WateringForms.of(it, data.potsById) }, guess, due, subject.isDormant)
    }

    /**
     * The card of [subject] as it stands in [data], for a card on screen whose plant or cutting was changed since.
     * [roomId] is the place a round of one room or spot is of, and null on the other rounds. [keepDue] is set on the
     * due round and the next round, which build every card as due now by the round's own rule, whatever the plant's own
     * check day is: a round day can bring a plant forward onto it.
     */
    fun refreshed(
        old: RoundCard, subject: Subject, roomId: String?, data: TodayData, day: LocalDate, zone: TimeZone, language: String,
        keepDue: Boolean = false,
    ): RoundCard {
        val places = data.places
        val scope = roomId?.let(places::find)
        val heading = when {
            subject.placeId == old.subject.placeId -> old.heading
            roomId == null -> places.nameOf(subject.placeId)
            scope == null || scope.roomId != null -> null
            else -> places.find(subject.placeId)?.takeIf { it.id != scope.id }?.name
        }
        val card = card(subject, subject.displayName(language, true), heading, data, day, WateringRound(data, day, zone))
        return if (keepDue) card.copy(dueNow = old.dueNow) else card
    }

    /** True while [subject] is still on a round: not deleted, and in the collection or going. */
    fun stillHere(subject: Subject?) = when (subject) {
        is Plant -> !subject.isDeleted && subject.inCollection
        is Propagation -> !subject.isDeleted && subject.isActive
        null -> false
    }

    fun needsHand(card: RoundCard) = (card.subject as? Plant)?.needsAHand?.isNotEmpty() == true

    /** The cards a round goes through, as places in [cards], without the plants that need a hand when [leaveOutHand]. */
    fun queue(cards: List<RoundCard>, leaveOutHand: Boolean) =
        cards.indices.filterNot { leaveOutHand && needsHand(cards[it]) }

    /** Where in [queue] a round begins: the first card at or after [startAt], or the length of the queue. */
    fun positionIn(queue: List<Int>, startAt: Int) = queue.count { it < startAt }

    fun forPlace(
        placeId: String, data: TodayData, day: LocalDate, zone: TimeZone, language: String = "en",
    ): List<RoundCard> {
        val scope = data.places.find(placeId) ?: return emptyList()
        val round = WateringRound(data, day, zone)
        fun cards(items: List<Subject>) =
            ordered(items.filter { data.places.isIn(it.placeId, scope.id) }, scope, data.places, language)
                .map { (subject, heading) -> card(subject, subject.displayName(language, true), heading, data, day, round) }
        val all = cards(data.activePlants) + cards(data.activeCuttings)
        val order = data.places.roomOf(scope.id)?.roundOrder.orEmpty()
        return if (order.isEmpty()) all else RoundOrders.apply(all, order, { it.subject.id }, { it.subject.placeId })
    }

    fun startingAt(cards: List<RoundCard>, spotId: String, places: Places): List<RoundCard> {
        val spot = places.find(spotId)?.takeIf { it.roomId != null } ?: return cards
        fun onSpot(card: RoundCard) = places.find(card.subject.placeId)?.id == spot.id
        val first = cards.indexOfFirst(::onSpot)
        if (first < 0) return cards
        return cards.filter(::onSpot) + cards.drop(first).filterNot(::onSpot) + cards.take(first)
    }

    fun forDue(data: TodayData, day: LocalDate, zone: TimeZone, language: String = "en") =
        inRoomOrder(WateringRound(data, day, zone).due(language).filter { it.dueNow }, data.places, language)

    /** A watering or a wait can take a plant off the due list while it still belongs to this visit. */
    fun forSavedWatering(order: List<String>, data: TodayData, day: LocalDate, zone: TimeZone, language: String): List<RoundCard> {
        val plants = data.activePlants.associateBy { it.id }
        val round = WateringRound(data, day, zone)
        return order.mapNotNull { id ->
            val plant = plants[id]?.takeIf { it.wateringReminder } ?: return@mapNotNull null
            val guess = round.guessFor(plant)
            RoundCard(plant, plant.displayName(language), data.places.nameOf(plant.placeId), guess.form, guess, true, plant.isDormant)
        }
    }

    fun forNext(data: TodayData, day: LocalDate, zone: TimeZone, language: String = "en"): List<RoundCard> {
        val next = RoundSchedule.next(data.settings.roundDays, day)
        return inRoomOrder(WateringRound(data, day, zone).due(language).filter {
            it.gathered && !it.dueNow && it.showOn == next
        }, data.places, language)
    }

    private fun inRoomOrder(due: List<WateringDue>, places: Places, language: String) =
        due.map {
            val room = places.roomOf(it.plant.placeId)
            val spot = places.find(it.plant.placeId)?.takeIf { p -> p.roomId != null && p.id != room?.id }
            Triple(it, room, spot)
        }.sortedWith(compareBy(
            { it.second == null }, { it.second?.name?.sortName(language) }, { it.third != null },
            { it.third?.name?.sortName(language) }, { it.first.plant.sortName(language) },
        )).map { (row, _, _) ->
            RoundCard(row.plant, row.plant.displayName(language), places.nameOf(row.plant.placeId),
                row.guess.form, row.guess, true, row.plant.isDormant)
        }

    fun forBack(rows: List<BackRow>, data: TodayData, day: LocalDate, zone: TimeZone): List<RoundCard> {
        val round = WateringRound(data, day, zone)
        return rows.map { card(it.subject, it.name, data.places.nameOf(it.subject.placeId), data, day, round) }
    }

    fun days(
        cards: List<RoundCard>, logs: List<CareLog>, timeline: List<TimelineEntry>, day: LocalDate, zone: TimeZone,
    ): List<RoundDay> {
        val care = logs.filter { !it.isDeleted && it.occurredOn == day }.groupBy { it.plantId }
        val timelineToday = timeline.filter { !it.isDeleted && it.occurredAt.day(zone) == day }.groupBy { it.subjectType to it.subjectId }
        return cards.map { card ->
            val mine = if (card.subject is Plant) care[card.subject.id].orEmpty().sortedBy { it.createdAt } else emptyList()
            val entries = timelineToday[card.subjectType to card.subject.id].orEmpty()
            val reading = mine.lastOrNull { it.kind == CareKind.MoistureReading && it.moisture != null }
            RoundDay(
                reading?.let { RoundReading(it.id, it.moisture!!) },
                card.form?.let { form -> mine.lastOrNull { it.kind == WateringForms.doneKind(form) }?.id },
                entries.sortedBy { it.createdAt }.lastOrNull { it.event == TimelineEvent.LookedOver }?.id,
                entries.any { it.kind == TimelineKind.Photo || it.kind == TimelineKind.Note && it.photoIds.isNotEmpty() },
            )
        }
    }

    fun startAt(cards: List<RoundCard>, days: List<RoundDay>) =
        cards.indices.firstOrNull { days.getOrNull(it)?.any != true } ?: cards.size

    fun summarise(days: List<RoundDay>) = RoundSummary(
        days.count { it.wateredId != null }, days.count { it.lookedOverId != null && it.wateredId == null },
        days.count { it.reading != null }, days.count { it.photo }, days.count { !it.any },
    )
}

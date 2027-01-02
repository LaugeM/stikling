package app.stikling.today

import app.stikling.DisplayFormats
import app.stikling.displayFormats
import android.content.res.Resources
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.core.tour.ColeusFamily
import app.stikling.careintervals.CareIntervalTexts
import app.stikling.core.care.AwayKind
import app.stikling.core.care.AwaySpan
import app.stikling.core.care.AwayTime
import app.stikling.core.today.soilCheckMethods
import app.stikling.core.care.SitterMethod
import app.stikling.core.care.GrowingSeason
import app.stikling.core.care.WateringForm
import app.stikling.core.care.WateringGuess
import app.stikling.core.care.WateringMode
import app.stikling.core.model.FloweringStage
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.HistoryLine
import app.stikling.core.model.LooseDate
import app.stikling.core.model.Pest
import app.stikling.core.model.PestScope
import app.stikling.core.model.Plant
import app.stikling.core.model.Propagation
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.PropagationType
import app.stikling.core.model.Subject
import app.stikling.core.propagations.PropagationCareWrites
import app.stikling.core.settings.personalUnits
import app.stikling.core.storage.ReadRecords
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.timeline.notesComingBack
import app.stikling.core.today.BackReason
import app.stikling.core.today.BackRow
import app.stikling.core.today.DailyRound
import app.stikling.core.today.DaylightToday
import app.stikling.core.today.GoodMonthKind
import app.stikling.core.today.IntervalGroup
import app.stikling.core.today.IntervalItem
import app.stikling.core.today.NeedsAHand
import app.stikling.core.today.NextRoundCount
import app.stikling.core.today.PestCaseView
import app.stikling.core.today.PestText
import app.stikling.core.today.PollenMatches
import app.stikling.core.today.PollenText
import app.stikling.core.today.ProblemText
import app.stikling.core.today.PromiseRules
import app.stikling.core.today.PropagationCheck
import app.stikling.core.today.SitterVisits
import app.stikling.core.today.TodayBoard
import app.stikling.core.today.TodayData
import app.stikling.core.today.TodayLoader
import app.stikling.core.today.TodayReminders
import app.stikling.core.today.TodaySections
import app.stikling.core.today.WateringDue
import app.stikling.plants.DiaryText
import app.stikling.propagations.PropagationText
import app.stikling.round.RoundRequest
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.time.DurationUnit
import kotlin.time.Instant
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Turns what `:core` worked out for one day into what the Today tab shows, with every text
 * resolved. The wording and the order follow the web app's Today page. Buttons that need an
 * action are left out unless their caller supplies it.
 *
 * [language] is "da" or "en", the same one the strings in [resources] are in.
 */
internal class TodayUiBuilder(
    private val resources: Resources,
    private val language: String,
    private val formats: DisplayFormats = displayFormats,
) {
    private val locale = if (language == "da") Locale.forLanguageTag("da-DK") else Locale.ENGLISH
    private val names = SubjectNames(resources)
    private val formatters = mutableMapOf<Int, DateTimeFormatter>()
    private val lineJson = Json { }

    /** The long date in the heading, like "Thursday 17 December". */
    fun date(day: LocalDate) = format(day, R.string.today_format_long_day)

    /** The short date for a small widget, like "Thu 17 Dec". */
    fun shortDate(day: LocalDate) = format(day, R.string.widget_format_short_day)

    suspend fun load(
        store: RecordStore, owner: ActiveRecords, zone: TimeZone, now: Instant, lastBackup: LocalDate?,
        kept: ReadRecords = ReadRecords(), includeLookBack: Boolean = true,
    ): TodayUi {
        val today = now.toLocalDateTime(zone).date
        val data = TodayLoader(store, owner.person, kept).load(owner.space, today, zone)
        currentCoroutineContext().ensureActive()
        val sections = TodaySections.forDay(data, today, zone, now, language).shown()
        val units = store.personalUnits(owner.person, zone)
        val fahrenheit = units.fahrenheit
        // As AwaySession has it: signed out there is only the owner
        val role = if (owner.canEdit) CollectionRole.Editor else owner.role ?: CollectionRole.Viewer
        // A refresh may precede the Activity applying newly read personal settings. Keep the dates on
        // this page (including Lately and the photo memories) on the same local snapshot.
        val page = if (formats.dates == data.settings.dateStyle) this
            else TodayUiBuilder(resources, language, DisplayFormats(data.settings.dateStyle, formats.clock))
        val ui = page.build(data, sections, lastBackup, owner.login != null, fahrenheit, role, owner.personId, zone, units.inches)
        if (ui !is TodayUi.Ready) return ui
        return ui.withPhotos(store, owner.space, data.plants + data.propagations, zone).copy(
            lookBack = if (includeLookBack) readLookBack(store, owner, data, sections, resources, language, zone) else null,
        )
    }

    fun build(
        data: TodayData, sections: TodaySections, lastBackup: LocalDate? = null, signedIn: Boolean = false, fahrenheit: Boolean = false,
        role: CollectionRole = CollectionRole.Editor, personId: String? = null,
        zone: TimeZone = TimeZone.currentSystemDefault(), inches: Boolean = false,
    ): TodayUi {
        val day = sections.day
        val plants = data.plants.filterNot { it.isDeleted }
        val propagations = data.propagations.filterNot { it.isDeleted }
        if (plants.isEmpty() && propagations.isEmpty()) {
            // What can't be read may be the plants, so the app mustn't look empty
            return if (data.unreadable == 0) TodayUi.FirstRun(date(day), away = sections.away)
            else TodayUi.Failed(date(day), "Unreadable records: ${data.unreadable}")
        }

        val active = propagations.count { it.isActive }
        val month = TodayBoard.finishedThisMonth(propagations, day)
        val counts = joined(
            plantCount(plants.count { it.inCollection }),
            plural(R.plurals.today_propagations_going, active),
            month?.let { text(R.string.today_potted_up, it.pottedUp, it.total) },
        )
        val away = sections.awayNow
        val reminders = away == null && !sections.isEasyDay
        val hasExample = role == CollectionRole.Editor && (plants.any { it.id in ColeusFamily.plants } ||
            propagations.any { it.id in ColeusFamily.propagations })
        return TodayUi.Ready(
            date = date(day),
            counts = counts,
            hasExample = hasExample,
            example = if (hasExample && !sections.isEasyDay) {
                val name = plants.firstOrNull { it.id == ColeusFamily.mother }?.nickname?.takeIf { it.isNotBlank() }
                text(R.string.tour_example_is, name ?: text(R.string.tour_mother_nickname))
            } else null,
            // Same rule as MovingService.CountStillToPlace. Reuse today's local snapshot, including resolved merged spots.
            stillToPlace = if (role == CollectionRole.Editor && reminders && !sections.holding)
                app.stikling.core.rooms.countStillToPlace(data.places, plants, propagations)
            else 0,
            unreadable = data.unreadable.takeIf { it > 0 }?.let { plural(R.plurals.today_unreadable, it) },
            backup = if (reminders) TodayReminders.backup(data, lastBackup, signedIn, day)?.let {
                TodayReminders.backupText(it, language)
            } else null,
            upcoming = if (reminders) TodayReminders.upcomingAway(data, day)?.let {
                text(R.string.today_upcoming, date(it.from))
            } else null,
            away = away?.let { away(it, day, SitterVisits.forDay(data, day)) },
            back = back(data, sections),
            buttons = todayButtonsBoard(data, sections, resources, { plantRow(it, day) }) { format(it, R.string.today_format_date) },
            todo = if (away == null) todo(data, sections, fahrenheit, role, inches) else emptyList(),
            worthALook = if (reminders && !sections.holding) worthALook(sections, active, role) else null,
            onePlant = away == null,
            showWeek = reminders && role != CollectionRole.Viewer && (sections.wateringOn || data.careIntervals.isNotEmpty()),
            easyEnd = if (sections.isEasyDay && away == null) easyEnd(sections) else null,
            showLookBack = !sections.isEasyDay,
            comingBack = if (sections.isEasyDay) emptyList() else comingBack(data, day, role, personId, zone),
            lately = if (sections.isEasyDay) emptyList() else lately(data, day, inches, zone),
            showWaitingPhotos = reminders && role != CollectionRole.Viewer,
        )
    }

    private fun comingBack(
        data: TodayData, day: LocalDate, role: CollectionRole, personId: String?, zone: TimeZone,
    ): List<ComingBackUi> = data.notesComingBack(day, language).map { (entry, subject) ->
        val name = if (subject is Plant) names.plant(subject) else names.propagation(subject as Propagation)
        ComingBackUi(
            id = entry.id,
            name = name.text,
            italicName = name.italic,
            page = (if (subject is Plant) "plant:" else "propagation:") + entry.subjectId,
            note = entry.text.orEmpty(),
            written = text(
                R.string.today_coming_back_written,
                format(entry.occurredAt.toLocalDateTime(zone).date, R.string.today_format_date),
            ),
            comesBackOn = checkNotNull(entry.comesBackOn),
            canChange = PropagationCareWrites.mayRemove(entry.createdBy, role, personId),
        )
    }

    /** The last 30 days' notes and photos, newest first, as the web's Lately list shows them. */
    private fun lately(data: TodayData, day: LocalDate, inches: Boolean, zone: TimeZone): List<LatelyUi> {
        val entries = TodayBoard.lately(data, day, zone)
        if (entries.isEmpty()) return emptyList()
        val diary = DiaryText(resources, language, inches)
        val propagationText = PropagationText(resources, inches)
        return entries.map { (entry, subject) ->
            val name = if (subject is Plant) names.plant(subject) else names.propagation(subject as Propagation)
            val lines = entry.lines.orEmpty().map { lineJson.encodeToJsonElement(HistoryLine.serializer(), it) as JsonObject }
            val written = if (subject is Plant) diary.lines(entry.text, lines, entry.kind, entry.event)
            else propagationText.lines(entry.text, lines, entry.kind, entry.event)
            val summary = written?.replace(LINE_ENDINGS, SEPARATOR)?.takeIf { it.isNotBlank() }
                ?: plural(R.plurals.today_photo_added, entry.photoIds.size)
            val occurred = entry.occurredAt.toLocalDateTime(zone).date
            val shown = when (occurred.daysUntil(day)) {
                0 -> text(R.string.today_days_ago_today)
                1 -> text(R.string.today_days_ago_yesterday)
                else -> format(occurred, R.string.today_format_date)
            }
            LatelyUi(
                id = entry.id,
                name = name.text,
                italicName = name.italic,
                summary = summary,
                day = shown,
                page = (if (subject is Plant) "plant:" else "propagation:") + entry.subjectId,
                description = listOf(name.text, summary, shown).joinToString(", "),
            )
        }
    }

    private fun easyEnd(sections: TodaySections): String {
        val showsSomething = sections.dueTreatments.isNotEmpty() || sections.flaggedNow.isNotEmpty() ||
            (!sections.holding && sections.waterChanges.isNotEmpty())
        return text(if (showsSomething) R.string.today_easy_rest_can_wait else R.string.today_easy_nothing)
    }

    private fun away(span: AwaySpan, day: LocalDate, visits: List<LocalDate>): AwayUi {
        val total = span.from.daysUntil(span.until)
        val dayNumber = span.from.daysUntil(day) + 1
        val toGo = day.daysUntil(span.until)
        val isAway = span.kind == AwayKind.Away
        val until = text(if (isAway) R.string.today_away_back else R.string.today_away_until) +
            " " + format(span.until, R.string.today_format_short_day)
        val from = format(span.from, R.string.today_format_day_month)
        val end = format(span.until, R.string.today_format_day_month)
        fun position(date: LocalDate) = ((span.from.daysUntil(date) + 0.5) / total).toFloat().coerceIn(0f, 1f)
        return AwayUi(
            label = text(if (isAway) R.string.today_youre_away else R.string.today_quiet_time),
            daysToGo = plural(R.plurals.today_days_to_go, toGo),
            from = format(span.from, R.string.today_format_short_day),
            until = until,
            progress = position(day),
            visits = visits.map(::position),
            note = if (isAway) {
                text(R.string.today_nothing_asks_away)
            } else {
                text(R.string.today_nothing_asks_quiet, date(span.until))
            },
            barDescription = if (visits.isEmpty()) {
                text(R.string.today_bar_label, from, end, dayNumber, total)
            } else {
                text(R.string.today_bar_visits, from, end, dayNumber, total, plural(R.plurals.today_visits, visits.size))
            },
            stretchId = span.stretches.singleOrNull()?.id,
        )
    }

    private fun back(data: TodayData, sections: TodaySections): BackUi? {
        if (!sections.holding) return null
        val span = AwayTime.spans(data.stretches).lastOrNull { it.until == sections.backDay } ?: return null
        val days = span.from.daysUntil(span.until)
        val gone = plural(
            if (span.kind == AwayKind.Away) R.plurals.today_back_away else R.plurals.today_back_quiet,
            days,
        )
        return BackUi(
            title = text(R.string.today_welcome_back),
            lead = gone + " " + text(R.string.today_back_lead),
            rows = sections.backRows.map { backRow(it, sections.day) },
        )
    }

    private fun backRow(back: BackRow, day: LocalDate): RowUi {
        var alert: String? = null
        val meta = when (back.reason) {
            BackReason.Pest -> {
                alert = pest(back.pest!!)
                text(R.string.today_back_case, format(back.caseStart!!, R.string.today_format_day_month))
            }
            BackReason.InWater -> plural(R.plurals.today_back_in_water, back.daysSinceLogged ?: 0)
            BackReason.PastPace ->
                text(R.string.today_back_pace, days(back.usualDays ?: 0), days(back.daysSince ?: 0))
            BackReason.Flagged -> text(
                R.string.today_back_flagged,
                back.flagReason.orEmpty(),
                daysAgo((back.flagSince ?: day).daysUntil(day)),
            )
        }
        return row(
            key = back.subject.id,
            name = back.name,
            italic = back.subject is Plant && names.isBotanical(back.subject),
            alert = alert,
            meta = meta,
            thumb = thumb(back.subject, day),
            subjectId = back.subject.id,
        )
    }

    private fun todo(data: TodayData, sections: TodaySections, fahrenheit: Boolean, role: CollectionRole, inches: Boolean): List<SectionUi> {
        val day = sections.day
        val result = mutableListOf<SectionUi>()
        fun add(key: String, heading: String, rows: List<RowUi>, lead: String? = null) {
            if (rows.isNotEmpty()) result += SectionUi(key, heading, lead = lead, rows = rows)
        }

        sections.roundSuggestion?.takeIf { role != CollectionRole.Viewer }?.let { suggested ->
            val due = if (sections.wateringOn) DailyRound.dueIn(suggested.room.id, sections.waterNow, data.places) else 0
            val meta = joined(
                suggested.plants.takeIf { it > 0 }?.let(::plantCount),
                suggested.propagations.takeIf { it > 0 }?.let { plural(R.plurals.today_round_propagations, it) },
                due.takeIf { it > 0 }?.let { text(R.string.today_round_due, it) },
            )
            add(
                "round", text(R.string.today_round),
                listOf(
                    row(suggested.room.id, suggested.room.name, Thumb(ThumbKind.Room), meta = meta)
                        .copy(round = RoundRequest.Room(suggested.room.id, daily = true)),
                ),
            )
        }

        for (group in sections.duePests) {
            add(
                if (group.cases.first().isCheck) "pestChecks" else "pestTreatments",
                group.heading,
                group.cases.map { dueCase(it, day) },
            )
        }

        add(
            "ready", text(R.string.today_ready_to_resolve),
            sections.readyNow.map {
                pestRow(it, plural(R.plurals.today_clean_for, it.cleanTarget / 7))
            },
        )
        add("planDone", text(R.string.today_plan_done), sections.planDoneNow.map {
            val plan = if (it.case.planName.isNullOrBlank()) null else PestText.doneWith(it.case, language)
            pestRow(it, joined(plan, scopeAndCount(it)))
        })

        add(
            "attention", text(R.string.today_needs_attention),
            sections.flaggedNow.map { item ->
                val since = item.from?.let(::flagFrom) ?: daysAgo(item.attention.since.daysUntil(day))
                val hand = (item.subject as? Plant)?.let { NeedsAHand.line(it, language) }
                row(
                    key = sections.flagRowId(item),
                    name = item.name,
                    italic = item.subject is Plant && names.isBotanical(item.subject),
                    meta = joined(item.attention.reason, since),
                    details = listOfNotNull(hand?.let { text(R.string.today_needs_hand, it) }),
                    thumb = thumb(item.subject, day),
                    subjectId = item.subject.id,
                )
            },
        )

        add(
            "lookAgain", text(R.string.today_look_again),
            sections.lookAgainNow.map { item ->
                val signs = ProblemText.signs(item.problem.knownSigns, language)
                val lasted = ProblemText.daysLasted(item.problem, day)
                plantRow(item.plant, day, key = item.problem.id, details = listOf(joined(signs, days(lasted))))
                    .copy(open = "problem:${item.problem.id}", lookAgainOn = item.since)
            },
        )

        add(
            "orders", text(R.string.today_orders_on_the_way),
            sections.ordersArriving.map {
                val name = text(
                    if (it.isToday) R.string.today_order_arriving else R.string.today_order_expected,
                    it.sellerName.orEmpty(),
                    format(it.expectedOn, R.string.today_format_day),
                )
                row(it.orderId, name, Thumb(ThumbKind.Order)).copy(open = "order:${it.orderId}|unpack")
            },
        )

        add(
            "quarantine", text(R.string.today_quarantine_up),
            sections.quarantineNow.map {
                val since = it.quarantinedSince!!.daysUntil(day).coerceAtLeast(0)
                plantRow(it, day, meta = text(R.string.today_quarantine_meta, days(since)))
            },
        )

        add(
            "semiHydro", text(R.string.today_semi_hydro),
            sections.transitionNow.map {
                val weeks = it.transitionLastNews!!.daysUntil(day) / 7
                plantRow(it, day, meta = text(R.string.today_nothing_new, plural(R.plurals.today_weeks, weeks)))
            },
        )

        if (!sections.isEasyDay && !sections.holding) {
            add(
                "flowers", text(R.string.today_flowers),
                PollenMatches.forDay(data, day, language).map { match ->
                    val stage = if (match.stage == FloweringStage.InFlower) R.string.today_in_flower else R.string.today_buds
                    plantRow(
                        match.plant, day, meta = text(stage),
                        details = match.pollen.map { PollenText.todayLine(it, day, language) },
                    ).copy(open = "plant:" + match.plant.id,
                        recordCross = if (role == CollectionRole.Editor) match.pollen.firstOrNull()?.let {
                            "breeding:crosses/new?pod=" + match.plant.id + "&stored=" + it.pollen.id
                        } else null)
                },
            )
        }

        add(
            "dormant", text(R.string.today_gone_dormant),
            sections.restNow.map {
                val rests = if (it.plant.growingSeason == GrowingSeason.Summer) {
                    R.string.today_rests_winter
                } else {
                    R.string.today_rests_summer
                }
                plantRow(it.plant, day, meta = text(rests))
            },
        )

        sections.firstFrost?.let { frost ->
            add(
                "bringIn", text(R.string.today_bring_in),
                sections.bringInNow.map { plant ->
                    val place = data.places.nameOf(plant.placeId)
                    val meta = plant.lowestTemperature?.let {
                        joined(place, text(R.string.today_bring_in_lowest, temperature(it, fahrenheit)))
                    } ?: place.orEmpty()
                    plantRow(plant, day, meta = meta).copy(placeId = data.places.find(plant.placeId)?.id)
                },
                lead = text(R.string.today_bring_in_text, date(frost)),
            )
        }

        if (sections.lastFrost != null) {
            add(
                "putOut", text(R.string.today_put_out),
                sections.putOutNow.map { plantRow(it, day, meta = data.places.nameOf(it.placeId).orEmpty()) },
                lead = text(R.string.today_put_out_text),
            )
        }

        if (sections.winterLightSeason != null) {
            add(
                "winterLight", text(R.string.today_winter_light),
                sections.winterLightNow.map { plantRow(it, day, thumb = Thumb(ThumbKind.Light)) },
                lead = listOfNotNull(sections.daylight?.let(::daylight), text(R.string.today_winter_advice))
                    .joinToString(" "),
            )
        }

        if (sections.goodMonthsNow.isNotEmpty()) {
            result += SectionUi(
                "goodMonths", text(R.string.today_good_month_for),
                goodMonths = sections.goodMonthsNow.associate {
                    it.kind to text(R.string.today_good_month_for_kind, goodMonth(it.kind), plantCount(it.plants))
                },
            )
        }

        add(
            "outerPot", text(R.string.today_empty_outer_pot),
            sections.outerPot.due.map { plantRow(it.plant, day) },
        )

        if (!sections.holding) {
            water(sections, inches)?.let { result += it }
            care(sections)?.let { result += it }

            add(
                "changeWater", text(R.string.today_change_water),
                sections.waterChanges.map {
                    val meta = if (it.lastChanged == null) {
                        text(R.string.today_water_not_changed)
                    } else {
                        text(R.string.today_water_changed, daysAgo(it.daysSince))
                    }
                    val name = names.propagation(it.propagation)
                    row(
                        key = it.propagation.id,
                        name = name.text,
                        italic = name.italic,
                        meta = meta,
                        thumb = thumb(it.propagation, day),
                        subjectId = it.propagation.id,
                    )
                },
            )
        }

        if (sections.photoRoundShows) {
            val month = format(day, R.string.today_format_photo_month)
            add(
                "photoRound", "",
                listOf(
                    row(
                        "photoRound",
                        plural(R.plurals.today_photos_to_take, sections.photosDue.size),
                        Thumb(ThumbKind.Photo),
                        meta = text(R.string.today_photos_for, month),
                    ),
                ),
            )
        }

        if (role == CollectionRole.Editor && !sections.isEasyDay && !sections.holding && sections.stocktakeShows) {
            val total = sections.stocktakeTotal
            val meta = if (sections.stocktakeRemaining == total) {
                plural(R.plurals.today_stocktake_all, total)
            } else {
                text(R.string.today_stocktake_remaining, sections.stocktakeRemaining, total)
            }
            add(
                "stocktake", "",
                listOf(row("stocktake", text(R.string.today_stocktake), Thumb(ThumbKind.Stocktake), meta = meta)),
            )
        }
        if (!sections.isEasyDay && !sections.holding && data.settings.promisesOnToday == true) {
            add(
                "promises", PromiseRules.heading(language),
                PromiseRules.rootedReservations(data, language).map { item ->
                    val propagation = item.propagation
                    row(
                        propagation.id, names.propagation(propagation).text, thumb(propagation, day),
                        details = listOf(PromiseRules.todayLine(item, language)),
                        subjectId = propagation.id,
                    )
                },
            )
        }
        return result
    }

    private fun water(sections: TodaySections, inches: Boolean): SectionUi? {
        val day = sections.day
        val foot = sections.nextRound?.let { nextRound(it, R.plurals.today_next_round_plants, day) }
        if (sections.waterNow.isEmpty() && sections.waterComing.isEmpty() && foot == null) return null
        return SectionUi(
            "water", text(R.string.today_water),
            rows = sections.waterNow.map { waterRow(it, day) },
            comingHeading = text(R.string.today_coming_up).takeIf { sections.waterComing.isNotEmpty() },
            coming = sections.waterComing.map { waterRow(it, day) },
            foot = foot,
            soilChecks = sections.soilCheckMethods()?.let { methods ->
                buildList {
                    for (method in methods) add(text(when (method) {
                        SitterMethod.Bottom -> R.string.today_soil_check_bottom
                        SitterMethod.Top -> R.string.today_soil_check_top
                        SitterMethod.Soak -> R.string.today_soil_check_soak
                    }))
                    add(text(if (inches) R.string.today_soil_check_finger_inches else R.string.today_soil_check_finger))
                    add(text(R.string.today_soil_check_skewer))
                    add(text(R.string.today_soil_check_lift))
                    add(text(R.string.today_soil_check_meter))
                }
            }.orEmpty(),
            // As on the web: Start the round when plants are due, Go round now on the days between round days.
            action = when {
                sections.waterNow.isNotEmpty() -> SectionAction(text(R.string.round_start), RoundRequest.Due, primary = true)
                foot != null -> SectionAction(text(R.string.round_go_now), RoundRequest.Next, primary = false)
                else -> null
            },
        )
    }

    internal fun waterRow(due: WateringDue, day: LocalDate): RowUi =
        plantRow(due.plant, day, meta = waterMeta(due.guess))

    /** The line under a plant due for water, as the web's `WateringText.RowShort`. */
    private fun waterMeta(guess: WateringGuess): String =
        if (guess.form == WateringForm.TopWatered && guess.mode == WateringMode.Meter) {
            guess.latestReading?.let { text(R.string.today_row_reading, it.value) } ?: text(R.string.today_row_meter)
        } else {
            daysAgo(guess.daysSince ?: 0)
        }

    private fun care(sections: TodaySections): SectionUi? {
        val day = sections.day
        val lead = sections.careNextRound?.let { nextRound(it, R.plurals.today_next_round_plants, day) }
        if (sections.careNow.isEmpty() && sections.careComing.isEmpty() && lead == null) return null
        fun groups(intervals: List<IntervalGroup>, coming: Boolean) = intervals.map { group ->
            val items = group.items.map { item ->
                val row = careRow(group, item, day, coming)
                CareItemUi(item.interval.id, item.plant.id, row.name, item.last, row)
            }
            CareGroupUi(
                key = "${group.kind}:${group.ownKindId}:${group.feedId}",
                rows = items.map { it.row },
                label = group.label,
                every = CareIntervalTexts.everyText(resources, group.interval.every, group.interval.unit),
                kind = group.kind,
                ownKindId = group.ownKindId,
                feedId = group.feedId,
                items = items,
                coming = coming,
            )
        }
        return SectionUi(
            "care", text(R.string.today_care),
            lead = lead,
            care = groups(sections.careNow, coming = false),
            comingHeading = text(R.string.today_coming_up).takeIf { sections.careComing.isNotEmpty() },
            careComing = groups(sections.careComing, coming = true),
        )
    }

    private fun careRow(group: IntervalGroup, item: IntervalItem, day: LocalDate, coming: Boolean): RowUi {
        val last = item.last?.let { text(R.string.today_card_last, daysAgo(it.daysUntil(day))) }
            ?: text(R.string.today_card_first_time)
        val due = if (!coming) {
            null
        } else {
            val days = day.daysUntil(item.due)
            when {
                days <= 0 -> text(R.string.today_card_due_today)
                days == 1 -> text(R.string.today_card_due_tomorrow)
                else -> text(R.string.today_card_due_in, days)
            }
        }
        val row = plantRow(item.plant, day, key = "${item.interval.id}:${item.plant.id}", meta = joined(due, last))
        // The card's title says what is due, as on the web. A screen reader on the row alone still hears it.
        return row.copy(description = listOf(row.name, joined(group.label, due, last)).joinToString(", "))
    }

    private fun worthALook(sections: TodaySections, active: Int, role: CollectionRole): SectionUi {
        val day = sections.day
        val next = sections.nextRoundChecks?.let { nextRound(it, R.plurals.today_next_round_props, day) }
        val empty = if (sections.checksNow.isEmpty() && next == null) {
            text(
                when {
                    // Only somebody who can start one is told how
                    active == 0 && role != CollectionRole.Editor -> R.string.today_no_propagations_reader
                    active == 0 -> R.string.today_no_propagations
                    sections.checks.isNotEmpty() -> R.string.today_nothing_else
                    else -> R.string.today_nothing_waiting
                },
            )
        } else {
            null
        }
        return SectionUi(
            "worthALook", text(R.string.today_worth_a_look),
            lead = next,
            rows = sections.checksNow.map { checkRow(it, day) },
            empty = empty,
        )
    }

    private fun checkRow(check: PropagationCheck, day: LocalDate): RowUi {
        val propagation = check.propagation
        val name = names.propagation(propagation)
        val seen = if (check.daysSince >= age(propagation, day)) {
            text(R.string.today_no_notes)
        } else {
            text(R.string.today_last_seen, daysAgo(check.daysSince))
        }
        return row(
            key = propagation.id,
            name = name.text,
            italic = name.italic,
            badge = stage(propagation.stage, propagation.type),
            meta = joined(
                text(
                    R.string.today_batch, propagation.startedCount,
                    type(propagation.type).lowercase(locale), medium(propagation.medium),
                ),
                seen,
            ),
            thumb = Thumb(ThumbKind.Propagation, age(propagation, day)),
            subjectId = propagation.id,
        )
    }

    private fun dueCase(view: PestCaseView, day: LocalDate): RowUi {
        val step = view.step
        val meta = joined(
            view.eatingWaitUntil?.takeIf { day < it }
                ?.let { text(R.string.today_wait_until, format(it, R.string.today_format_date)) },
            step?.takeIf { (view.case.planRepeatAfterDays ?: 0) >= 1 }
                ?.let { text(R.string.today_plan_round, view.round) },
            step?.let { text(R.string.today_step, view.stepNumber, view.stepCount) },
            step?.what?.trim()?.ifEmpty { null },
            scopeAndCount(view),
        )
        val untreated = !view.isCheck && view.last == null
        val due = if (untreated && view.isDue && view.stepNumber <= 1) {
            text(R.string.today_due_no_treatment)
        } else {
            due(view.daysUntilDue ?: 0, view.isCheck)
        }
        return pestRow(view, meta, alert = due)
    }

    private fun pestRow(view: PestCaseView, meta: String, alert: String? = null) =
        row(view.case.id, pest(view.case.pest), Thumb(ThumbKind.Pest), meta = meta, alert = alert)
            .copy(open = "case:${view.case.id}")

    private fun due(days: Int, check: Boolean): String = when {
        days == 0 -> text(if (check) R.string.today_check_due_today else R.string.today_due_today)
        days < 0 -> plural(if (check) R.plurals.today_check_overdue else R.plurals.today_due_overdue, abs(days))
        days == 1 -> text(if (check) R.string.today_check_due_tomorrow else R.string.today_due_tomorrow)
        else -> text(if (check) R.string.today_check_due_in else R.string.today_due_in, days)
    }

    private fun scopeAndCount(view: PestCaseView): String {
        val count = plantCount(view.plants.size)
        val scope = when (view.case.scope) {
            PestScope.Everywhere -> text(R.string.today_scope_all_plants)
            PestScope.Room -> view.room ?: text(R.string.today_scope_a_room)
            PestScope.PickedPlants -> return count
        }
        return joined(scope, count)
    }

    private fun nextRound(round: NextRoundCount, plurals: Int, day: LocalDate): String {
        val name = if (round.day == day.plus(1, kotlinx.datetime.DateTimeUnit.DAY)) {
            text(R.string.today_tomorrow)
        } else {
            java.time.DayOfWeek.of(round.day.dayOfWeek.ordinal + 1).getDisplayName(TextStyle.FULL, locale)
        }
        return resources.getQuantityString(plurals, round.count, name, round.count)
    }

    private fun daylight(daylight: DaylightToday): String {
        if (daylight.midnightSun) return text(R.string.today_sun_never_sets)
        if (daylight.polarNight) return text(R.string.today_sun_never_rises)
        val total = floor(daylight.length.toDouble(DurationUnit.MINUTES) + 0.5).toInt()
        val length = text(R.string.today_daylight_hours, total / 60, (total % 60).toString().padStart(2, '0'))
        val change = daylight.minutesChange
        if (change == 0) return text(R.string.today_daylight_same, length)
        val minutes = plural(R.plurals.today_daylight_minutes, abs(change))
        return text(if (change < 0) R.string.today_daylight_less else R.string.today_daylight_more, length, minutes)
    }

    private fun plantRow(
        plant: Plant,
        day: LocalDate,
        key: String = plant.id,
        meta: String = "",
        thumb: Thumb = thumb(plant, day),
        details: List<String> = emptyList(),
    ): RowUi {
        val name = names.plant(plant)
        return row(key, name.text, thumb, italic = name.italic, meta = meta, details = details, subjectId = plant.id)
    }

    private fun row(
        key: String,
        name: String,
        thumb: Thumb,
        italic: Boolean = false,
        badge: String? = null,
        alert: String? = null,
        meta: String = "",
        details: List<String> = emptyList(),
        subjectId: String? = null,
    ) = RowUi(
        key = key,
        name = name,
        italicName = italic,
        badge = badge,
        alertMeta = alert,
        meta = meta,
        thumb = thumb,
        subjectId = subjectId,
        open = subjectId?.let { if (thumb.kind == ThumbKind.Propagation) "propagation:$it" else "plant:$it" },
        details = details,
        description = (listOfNotNull(name, badge, alert, meta.ifEmpty { null }, thumb.days?.let(::days)) + details).joinToString(", "),
    )

    private fun thumb(subject: Subject, day: LocalDate) = when (subject) {
        is Plant -> Thumb(ThumbKind.Plant)
        is Propagation -> Thumb(ThumbKind.Propagation, if (subject.isActive) age(subject, day) else null)
    }

    private fun age(propagation: Propagation, day: LocalDate) = propagation.startedOn.daysUntil(day).coerceAtLeast(0)

    private fun plantCount(count: Int) = plural(R.plurals.today_plants, count)

    fun days(count: Int) = plural(R.plurals.today_days, count)

    fun daysAgo(days: Int) = when {
        days <= 0 -> text(R.string.today_days_ago_today)
        days == 1 -> text(R.string.today_days_ago_yesterday)
        else -> text(R.string.today_days_ago_many, days)
    }

    private fun flagFrom(from: LooseDate) = if (from.text.trim().length > 7) {
        text(R.string.today_flag_from_day, format(from.start, R.string.today_format_day))
    } else {
        text(R.string.today_flag_from_month, format(from.start, R.string.today_format_month))
    }

    private fun temperature(celsius: Double, fahrenheit: Boolean): String {
        val number = NumberFormat.getNumberInstance(locale).apply {
            maximumFractionDigits = 1
            isGroupingUsed = false
            roundingMode = RoundingMode.HALF_UP
        }
        return if (fahrenheit) text(R.string.today_temperature_fahrenheit, number.format(celsius * 9 / 5 + 32))
        else text(R.string.today_temperature_celsius, number.format(celsius))
    }

    private fun pest(pest: Pest) = text(
        when (pest) {
            Pest.SpiderMites -> R.string.today_pest_spider_mites
            Pest.Thrips -> R.string.today_pest_thrips
            Pest.FungusGnats -> R.string.today_pest_fungus_gnats
            Pest.Mealybugs -> R.string.today_pest_mealybugs
            Pest.Scale -> R.string.today_pest_scale
            Pest.Aphids -> R.string.today_pest_aphids
            Pest.Whitefly -> R.string.today_pest_whitefly
            Pest.Other -> R.string.today_pest_other
        },
    )

    private fun stage(stage: PropagationStage, type: PropagationType): String {
        val seed = type == PropagationType.Seed
        return text(
            when (stage) {
                PropagationStage.Started -> if (seed) R.string.today_stage_sown else R.string.today_stage_started
                PropagationStage.Rooting -> if (seed) R.string.today_stage_germinating else R.string.today_stage_rooting
                PropagationStage.Rooted -> if (seed) R.string.today_stage_sprouted else R.string.today_stage_rooted
                PropagationStage.Done -> R.string.today_stage_done
                PropagationStage.Failed -> R.string.today_stage_failed
            },
        )
    }

    private fun type(type: PropagationType) = text(
        when (type) {
            PropagationType.Cutting -> R.string.today_type_cutting
            PropagationType.Corm -> R.string.today_type_corm
            PropagationType.Offset -> R.string.today_type_offset
            PropagationType.Seed -> R.string.today_type_seed
            PropagationType.Division -> R.string.today_type_division
            PropagationType.AirLayer -> R.string.today_type_air_layer
            PropagationType.Leaf -> R.string.today_type_leaf
            PropagationType.Other -> R.string.today_type_other
        },
    )

    private fun medium(medium: GrowingMedium) = text(
        when (medium) {
            GrowingMedium.Soil -> R.string.today_medium_soil
            GrowingMedium.OrchidBark -> R.string.today_medium_orchid_bark
            GrowingMedium.Leca -> R.string.today_medium_leca
            GrowingMedium.Pon -> R.string.today_medium_pon
            GrowingMedium.Perlite -> R.string.today_medium_perlite
            GrowingMedium.Sphagnum -> R.string.today_medium_sphagnum
            GrowingMedium.Water -> R.string.today_medium_water
            GrowingMedium.CormRiser -> R.string.today_medium_corm_riser
            GrowingMedium.Other -> R.string.today_medium_other
        },
    )

    private fun goodMonth(kind: GoodMonthKind) = text(
        when (kind) {
            GoodMonthKind.Cuttings -> R.string.today_good_month_cuttings
            GoodMonthKind.Repotting -> R.string.today_good_month_repotting
            GoodMonthKind.Pruning -> R.string.today_good_month_pruning
            GoodMonthKind.Dividing -> R.string.today_good_month_dividing
        },
    ).replaceFirstChar { it.lowercase(locale) }

    private fun format(day: LocalDate, pattern: Int): String {
        val formatter = formatters.getOrPut(pattern) { formats.date(resources.getString(pattern), locale) }
        return formatter.format(java.time.LocalDate.of(day.year, day.month.ordinal + 1, day.day))
    }

    private fun text(id: Int) = resources.getString(id)

    private fun text(id: Int, vararg args: Any) = resources.getString(id, *args)

    private fun plural(id: Int, count: Int) = resources.getQuantityString(id, count, count)

    private fun joined(vararg parts: String?) = parts.filterNot { it.isNullOrEmpty() }.joinToString(SEPARATOR)

    private companion object {
        // The same newline sequences as String.ReplaceLineEndings in Home.Summary.
        val LINE_ENDINGS = Regex("\r\n|[\r\n\u000C\u0085\u2028\u2029]")
        const val SEPARATOR = " · "
    }
}

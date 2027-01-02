package app.stikling.core.plantform

import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.GrowingMedium
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import app.stikling.core.today.Places
import app.stikling.core.today.PlantLogMoment
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.atTime
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

/**
 * The plant actions on the plant's page that `PlantService` writes, as pure rules. Each function gets the
 * stored records it needs and returns the writes in the order the service makes them, so the caller applies
 * them together and never saves half an action. Only an editor of the collection may write, and any other
 * role is refused before the first write is planned. An edit names only the fields that change, so fields
 * this version doesn't know stay in the record. A refusal is an [IllegalArgumentException] with "role",
 * "record", "deleted", "format" or "invalid", and then nothing is written.
 */
object PlantActionWrites {
    private const val defaultQuarantineDays = 14
    private const val defaultTransitionCheckWeeks = 6
    private const val maxReasonLength = 200

    private enum class Step { RootsWashed, FirstWaterRoot, FirstNewLeaf }

    // ---- the answers the screens offer ----

    /** `PlantService.StartsInQuarantine`: the setting is on and the plant came from outside the home. */
    fun startsInQuarantine(origin: String, settingOn: Boolean): Boolean {
        if (!settingOn) return false
        return when (DotNetEnum.parse(origin, PlantOriginName.entries)) {
            PlantOriginName.Purchased, PlantOriginName.Swap, PlantOriginName.Gift -> true
            else -> false
        }
    }

    /** `PlantService.CameInside`: a plant moved from an outdoor place to an indoor one. */
    fun cameInside(from: String?, to: String?, places: Places): Boolean =
        places.isOutdoors(from) && to != null && !places.isOutdoors(to)

    /** `PlantService.OffersTransition`: changing the medium this way is a move to semi-hydro. */
    fun offersTransition(before: String, after: String): Boolean {
        val was = DotNetEnum.parse(before, GrowingMedium.entries)
        val now = DotNetEnum.parse(after, GrowingMedium.entries)
        val from = was == GrowingMedium.Soil || was == GrowingMedium.Water
        val to = now == GrowingMedium.Leca || now == GrowingMedium.Pon
        return from && to
    }

    // ---- actions that go through the update rules, with their history ----

    /**
     * `PlantService.MoveAsync`: moves several plants to a room or spot, recording it on each like a room
     * change on the edit form does. Plants that are already there or are deleted are left alone.
     */
    fun move(selected: List<RawRecord>, placeId: String?, lookups: PlantLookups, role: CollectionRole,
             ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val target = placeId?.let(::guid)
        require(placeId == null || target != null) { "format" }
        val moving = live(selected, ctx).filter { PlantRow(it.data).id("placeId") != target }
        // A refusal in any plant aborts the whole action before anything is returned
        return moving.flatMap { record ->
            val after: MutableMap<String, JsonElement> = LinkedHashMap(record.data)
            after["placeId"] = JsonPrimitive(target)
            FullPlantFormWrites.update(record, after, lookups, ctx)
        }
    }

    /** `PlantService.SetQuarantineAsync`: puts a plant in quarantine from a day, or takes it out with null. */
    fun setQuarantine(record: RawRecord, since: LocalDate?, days: Int?, lookups: PlantLookups,
                      role: CollectionRole, ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val data = plant(record, ctx)
        val row = PlantRow(data)
        if (row.day("quarantinedSince") == since) return emptyList()
        val after = LinkedHashMap<String, JsonElement>(data)
        after["quarantinedSince"] = JsonPrimitive(since?.toString())
        after["quarantineDays"] = if (since == null) JsonNull
            else JsonPrimitive(row.whole("quarantineDays") ?: days ?: defaultQuarantineDays)
        return FullPlantFormWrites.update(record, after, lookups, ctx)
    }

    /** Another length for a quarantine that is under way, as the plant's form changes it. */
    fun setQuarantineDays(record: RawRecord, days: Int, lookups: PlantLookups, role: CollectionRole, ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val data = plant(record, ctx)
        if (PlantRow(data).whole("quarantineDays") == days) return emptyList()
        return FullPlantFormWrites.update(record, LinkedHashMap<String, JsonElement>(data).apply { put("quarantineDays", JsonPrimitive(days)) }, lookups, ctx)
    }

    /**
     * `PlantService.StartTransitionAsync`: starts tracking a move to LECA or PON. The steps start empty,
     * so a second move starts clean, and a check of the default length is stored as null.
     */
    fun startTransition(record: RawRecord, since: LocalDate, to: String, checkWeeks: Int?, lookups: PlantLookups,
                        role: CollectionRole, ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val data = plant(record, ctx)
        val medium = DotNetEnum.parse(to, GrowingMedium.entries)
        require(medium != null) { "format" }
        val after = LinkedHashMap<String, JsonElement>(data)
        after["transitionSince"] = JsonPrimitive(since.toString())
        after["transitionTo"] = JsonPrimitive(medium.name)
        after["transitionCheckWeeks"] =
            if (checkWeeks == defaultTransitionCheckWeeks) JsonNull else JsonPrimitive(checkWeeks)
        after["rootsWashedOn"] = JsonNull
        after["firstWaterRootOn"] = JsonNull
        after["firstNewLeafOn"] = JsonNull
        return FullPlantFormWrites.update(record, after, lookups, ctx)
    }

    /** `PlantService.SetTransitionStepAsync`: sets the day of one step of the move, or clears it with null. */
    fun setTransitionStep(record: RawRecord, step: String, on: LocalDate?, lookups: PlantLookups,
                          role: CollectionRole, ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val data = plant(record, ctx)
        val parsed = DotNetEnum.parse(step, Step.entries)
        require(parsed != null) { "format" }
        val key = when (parsed) {
            Step.RootsWashed -> "rootsWashedOn"
            Step.FirstWaterRoot -> "firstWaterRootOn"
            Step.FirstNewLeaf -> "firstNewLeafOn"
        }
        val before = PlantRow(data)
        val after = LinkedHashMap<String, JsonElement>(data)
        after[key] = JsonPrimitive(on?.toString())
        val row = PlantRow(after)
        // Nothing is saved when all three steps are as they were
        if (before.day("rootsWashedOn") == row.day("rootsWashedOn") &&
            before.day("firstWaterRootOn") == row.day("firstWaterRootOn") &&
            before.day("firstNewLeafOn") == row.day("firstNewLeafOn")) return emptyList()
        return FullPlantFormWrites.update(record, after, lookups, ctx)
    }

    /** `PlantService.StopTransitionAsync`: stops tracking a move that isn't settled, and clears its days. */
    fun stopTransition(record: RawRecord, lookups: PlantLookups, role: CollectionRole,
                       ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val data = plant(record, ctx)
        val row = PlantRow(data)
        if (row.day("transitionSince") == null || row.transitionSettled) return emptyList()
        val after = LinkedHashMap<String, JsonElement>(data)
        for (key in listOf("transitionSince", "transitionTo", "transitionCheckWeeks",
            "rootsWashedOn", "firstWaterRootOn", "firstNewLeafOn")) after[key] = JsonNull
        return FullPlantFormWrites.update(record, after, lookups, ctx)
    }

    /** `PlantService.SetDormantAsync`: marks a plant dormant from a day, or woken up again with null. */
    fun setDormant(record: RawRecord, since: LocalDate?, lookups: PlantLookups, role: CollectionRole,
                   ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val data = plant(record, ctx)
        if (PlantRow(data).day("dormantSince") == since) return emptyList()
        val after = LinkedHashMap<String, JsonElement>(data)
        after["dormantSince"] = JsonPrimitive(since?.toString())
        return FullPlantFormWrites.update(record, after, lookups, ctx)
    }

    /**
     * `PlantService.SetVerdictAsync`: keeps, passes on or leaves undecided, with a short reason and a rating
     * from 1 to 5. Null for the verdict clears all three.
     */
    fun setVerdict(record: RawRecord, verdict: String?, reason: String?, rating: Int?, lookups: PlantLookups,
                   role: CollectionRole, ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val data = plant(record, ctx)
        val parsed = if (verdict == null) null else DotNetEnum.parse(verdict, VerdictName.entries)
        require(verdict == null || parsed != null) { "format" }
        // Verdicts.Normalize: the reason trimmed and cut short, a rating outside 1 to 5 as none
        val why = if (parsed == null) null else formText(reason)?.let {
            if (it.length > maxReasonLength) DotNetText.trim(it.take(maxReasonLength)) else it
        }
        val stars = if (parsed == null) null else rating?.takeIf { it in 1..5 }
        val row = PlantRow(data)
        if (row.tolerant("verdict", VerdictName.entries) == parsed &&
            row.text("verdictReason") == why && row.whole("verdictRating") == stars) return emptyList()
        val after = LinkedHashMap<String, JsonElement>(data)
        after["verdict"] = JsonPrimitive(parsed?.name)
        after["verdictReason"] = JsonPrimitive(why)
        after["verdictRating"] = JsonPrimitive(stars)
        return FullPlantFormWrites.update(record, after, lookups, ctx)
    }

    // ---- actions that save the plant with no history ----

    /**
     * `PlantService.SetAttentionAsync`: flags a plant as needing something, or clears the flag with null.
     * Nothing goes on the history. With [from] (a month or a day) the flag stays off Today until then.
     */
    fun setAttention(record: RawRecord, reason: String?, from: String?, role: CollectionRole,
                     ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val data = plant(record, ctx)
        val later = from?.let(DotNetText::trim)
        require(later == null || looseStart(later) != null) { "format" }
        val current = data["attention"] as? JsonObject
        val cleaned = formText(reason)
        // Attention.Change: a reworded flag keeps the day it was first raised
        val flag = if (cleaned == null) JsonNull else buildJsonObject {
            put("reason", JsonPrimitive(cleaned))
            put("since", JsonPrimitive(if (current == null) today(ctx).toString()
                else (current["since"] as? JsonPrimitive)?.contentOrNull ?: "0001-01-01"))
            if (current != null)
                for ((key, value) in current) if (key != "reason" && key != "since") put(key, value)
        }
        // AttentionLater.For: a later only counts while it was set for the current flag
        val since = (flag as? JsonObject)?.get("since")?.let { (it as? JsonPrimitive)?.contentOrNull }
        val after = LinkedHashMap<String, JsonElement>(data)
        after["attention"] = flag
        after["attentionLater"] = if (flag is JsonObject && later != null) buildJsonObject {
            put("flagSince", JsonPrimitive(since)); put("from", JsonPrimitive(later))
        } else JsonNull
        return listOf(checked(record, after, ctx))
    }

    /** `PlantService.SetFavouriteAsync`: pins a plant to the top of the list, or unpins it. No history. */
    fun setFavourite(record: RawRecord, favourite: Boolean, role: CollectionRole,
                     ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val data = plant(record, ctx)
        if (PlantRow(data).flag("favourite") == favourite) return emptyList()
        val after = LinkedHashMap<String, JsonElement>(data)
        after["favourite"] = JsonPrimitive(favourite)
        return listOf(checked(record, after, ctx))
    }

    /**
     * `PlantService.SetHiddenFromPublicPageAsync`: keeps a plant off the public collection page, or lets it
     * show again. No history.
     */
    fun setHiddenFromPublicPage(record: RawRecord, hidden: Boolean, role: CollectionRole,
                                ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val data = plant(record, ctx)
        if (PlantRow(data).flag("hiddenFromPublicPage") == hidden) return emptyList()
        val after = LinkedHashMap<String, JsonElement>(data)
        after["hiddenFromPublicPage"] = JsonPrimitive(hidden)
        return listOf(checked(record, after, ctx))
    }

    /**
     * `PlantService.SetNameNoteAsync`: writes a locality or code into the plant's own name note, but only
     * when it has none. Never overwrites, and a deleted plant is left alone, as the repository finds none.
     */
    fun setNameNote(record: RawRecord, note: String, role: CollectionRole, ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val cleaned = formText(note) ?: return emptyList()
        require(record.key.space == ctx.space && record.key.kind == RecordKinds.plants.name) { "record" }
        val data = plantAsRead(record).data
        if (deleted(data)) return emptyList()
        require(PlantRecordRules.readable(data)) { "record" }
        if (formText(PlantRow(data).text("nameNote")) != null) return emptyList()
        val after = LinkedHashMap<String, JsonElement>(data)
        after["nameNote"] = JsonPrimitive(cleaned)
        return listOf(checked(record, after, ctx))
    }

    // ---- actions on several plants ----

    /**
     * `PlantService.SetSpareAsync`: marks several plants as offered for swap, or clears the mark with null.
     * Plants that aren't in the collection on their own are left alone.
     */
    fun setSpare(selected: List<RawRecord>, mark: String?, role: CollectionRole,
                 ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val parsed = if (mark == null) null else DotNetEnum.parse(mark, SpareName.entries)
        require(mark == null || parsed != null) { "format" }
        val plans = live(selected, ctx).mapNotNull { record ->
            val row = PlantRow(record.data)
            // The read record already normalizes known enum values. An unknown numeric
            // mark is non-null too; clearing it must not be mistaken for an already cleared plant.
            val next = JsonPrimitive(parsed?.name)
            if (!row.inCollection || (record.data["spare"] ?: JsonNull) == next) return@mapNotNull null
            val after: MutableMap<String, JsonElement> = LinkedHashMap(record.data)
            after["spare"] = next
            record to after
        }
        return saveAll(plans, ctx)
    }

    /**
     * `PlantService.SetRaisedAsync`: sets how several plants were raised, or clears it with null. Plants grown
     * from seed or propagated here are left as they are, and so are plants not in the collection on their own.
     */
    fun setRaised(selected: List<RawRecord>, raised: String?, role: CollectionRole,
                  ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val parsed = if (raised == null) null else DotNetEnum.parse(raised, RaisedName.entries)
        require(raised == null || parsed != null) { "format" }
        val plans = live(selected, ctx).mapNotNull { record ->
            val row = PlantRow(record.data)
            // AsksHowRaised: a bought, given or swapped plant, or one of unknown origin
            val origin = row.text("origin")
            val asks = origin == "Purchased" || origin == "Gift" || origin == "Swap" || origin == "Unknown"
            if (!row.inCollection || !asks || row.tolerant("raisedAs", RaisedName.entries) == parsed)
                return@mapNotNull null
            val after: MutableMap<String, JsonElement> = LinkedHashMap(record.data)
            after["raisedAs"] = JsonPrimitive(parsed?.name)
            record to after
        }
        return saveAll(plans, ctx)
    }

    /**
     * `PlantService.RenameTagAsync`: renames a tag on every plant that has it, and merges it into another tag
     * when the new name is one already in use. [plants] are all the stored plants of the collection. An empty
     * new name does nothing.
     */
    fun renameTag(plants: List<RawRecord>, from: String, to: String, role: CollectionRole,
                  ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val name = cleanTag(to) ?: return emptyList()
        val source = cleanTag(from) ?: return emptyList()
        val plans = live(plants, ctx).mapNotNull { record ->
            val tags = PlantRow(record.data).texts("tags")
            if (tags.none { sameTag(it, source) }) return@mapNotNull null
            val renamed = PlantRecordRules.labels(tags.map { if (sameTag(it, source)) name else it })
            if (renamed == tags) return@mapNotNull null
            val after: MutableMap<String, JsonElement> = LinkedHashMap(record.data)
            after["tags"] = JsonArray(renamed.map(::JsonPrimitive))
            record to after
        }
        return saveAll(plans, ctx)
    }

    // ---- actions that save the plant and write a history entry of their own ----

    /**
     * `PlantService.AddTagsAsync`: adds the same tags to several plants and records it on each plant's
     * history. Like the service, a deleted plant is not left out here.
     */
    fun addTags(selected: List<RawRecord>, tags: List<String>, role: CollectionRole,
                ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val adding = PlantRecordRules.labels(tags)
        val plans = mutableListOf<Triple<RawRecord, MutableMap<String, JsonElement>, List<PlantLine>>>()
        // AddTagsAsync includes deleted plants when they were explicitly selected.
        for (stored in selected) {
            val record = plantAsRead(stored)
            require(record.key.space == ctx.space && record.key.kind == RecordKinds.plants.name) { "record" }
            require(PlantRecordRules.readable(record.data)) { "record" }
            val row = PlantRow(record.data)
            val was = PlantRecordRules.labels(row.texts("tags"))
            val updated = PlantRecordRules.labels(row.texts("tags") + adding)
            if (updated.size == was.size) continue
            // PlantChanges.AddTags, in the same order
            val lines = buildList {
                for (tag in updated) if (was.none { sameTag(it, tag) })
                    add(PlantLine("Tagged", "Tagged $tag", textArg(tag)))
                for (tag in was) if (updated.none { sameTag(it, tag) })
                    add(PlantLine("Untagged", "No longer tagged $tag", textArg(tag)))
            }
            val after: MutableMap<String, JsonElement> = LinkedHashMap(record.data)
            after["tags"] = JsonArray(updated.map(::JsonPrimitive))
            plans += Triple(record, after, lines)
        }
        for ((record, after, _) in plans)
            require(PlantRecordRules.valid(PlantRow(after), record.key.id, today(ctx))) { "invalid" }
        return plans.flatMap { (record, after, lines) ->
            listOf(save(record, after, ctx), entry(record.key.id, PlantLogMoment(ctx.now), lines, ctx))
        }
    }

    /** `PlantService.SomeDiedAsync`: some of the plants in the pot died. At least one is left. */
    fun someDied(record: RawRecord, count: Int, date: LocalDate, role: CollectionRole,
                 ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val data = plant(record, ctx)
        require(date <= today(ctx)) { "invalid" }
        val howMany = PlantRow(data).howMany
        require(count >= 1 && count < howMany) { "invalid" }
        val left = howMany - count
        val after = LinkedHashMap<String, JsonElement>(data)
        // One is never stored
        after["count"] = if (left <= 1) JsonNull else JsonPrimitive(left)
        val line = PlantLine("SomeDied", "$count died, $left left", numberArg(count), numberArg(left))
        return listOf(checked(record, after, ctx), entry(record.key.id, momentOn(date, ctx), listOf(line), ctx))
    }

    /** `PlantService.GaveSomeAwayAsync`: some of the plants in the pot were given away. At least one is left. */
    fun gaveSomeAway(record: RawRecord, count: Int, to: String?, date: LocalDate, role: CollectionRole,
                     ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        val data = plant(record, ctx)
        require(date <= today(ctx)) { "invalid" }
        val howMany = PlantRow(data).howMany
        require(count >= 1 && count < howMany) { "invalid" }
        val left = howMany - count
        val after = LinkedHashMap<String, JsonElement>(data)
        after["count"] = if (left <= 1) JsonNull else JsonPrimitive(left)
        val who = formText(to)
        val line = if (who == null)
            PlantLine("GaveSomeAway", "Gave $count away, $left left", numberArg(count), numberArg(left))
        else
            PlantLine("GaveSomeTo", "Gave $count to $who, $left left",
                numberArg(count), textArg(who), numberArg(left))
        return listOf(checked(record, after, ctx), entry(record.key.id, momentOn(date, ctx), listOf(line), ctx))
    }

    // Plant.Duplicate keeps the name and growing conditions. The new plants have their own pots and origin.
    private val inherited = setOf(
        "genus", "species", "cultivar", "nameQualifier", "nameNote", "placeId", "light", "likesLight",
        "likesWater", "likesHumidity", "growingSeason", "restHow", "eatsIt", "lowestTemperature", "goodMonths",
        "medium", "soilMixId", "soilBatchId", "wateringFeedId", "wateringFeedEvery", "waterBy", "waterType",
        "tags", "needsAHand", "traits", "ownFields"
    )

    /** PlantService.SplitOffAsync. Each new plant gets its own history and the original keeps at least one. */
    fun splitOff(record: RawRecord, count: Int, nickname: String?, date: LocalDate, role: CollectionRole,
                 ctx: WriteContext, danish: Boolean): List<RecordWrite> {
        permit(role, ctx)
        val data = plant(record, ctx)
        val parent = PlantRow(data)
        val today = today(ctx)
        require(parent.inCollection && date <= today && count in 1 until parent.howMany) { "invalid" }
        val left = parent.howMany - count
        val edit = checked(record, data.toMutableMap().apply {
            put("count", if (left == 1) JsonNull else JsonPrimitive(left))
        }, ctx)

        val base = PlantRow.defaults.toMutableMap()
        base.putAll(data.filterKeys { it in inherited })
        base["parentPlantId"] = JsonPrimitive(record.key.id)
        base["origin"] = JsonPrimitive("Propagated")
        base["acquiredOn"] = JsonPrimitive(date.toString())
        val stamp = JsonPrimitive(formStamp(ctx.now))
        base["createdAt"] = stamp
        base["updatedAt"] = stamp
        val name = formText(nickname)
        val parentName = PottedTogetherWrites.displayName(parent, danish)
        val from = PlantLine("SplitOffFrom", "Split off from $parentName", textArg(parentName))
        val at = momentOn(date, ctx)
        val names = mutableListOf<String>()
        var onlyChild: String? = null
        return buildList {
            for (n in 1..count) {
                val id = ctx.newId()
                if (count == 1) onlyChild = id
                val child = base.toMutableMap()
                child["id"] = JsonPrimitive(id)
                child["nickname"] = JsonPrimitive(if (name == null || count == 1) name else "$name $n")
                PlantRecordRules.normalize(child, numberChanged = true)
                val row = PlantRow(child)
                require(PlantRecordRules.valid(row, id, today)) { "invalid" }
                names += PottedTogetherWrites.displayName(row, danish)
                add(RecordWrite.New(RawRecord.read(ctx.space, RecordKinds.plants.name, JsonObject(child).toString())))
                add(FullPlantFormWrites.entry(id, at, "Created", listOf(from), ctx, relatedPlantId = record.key.id))
            }
            add(edit)
            val joined = names.joinToString(", ")
            val line = PlantLine("PottedUpOnTheirOwn", "Potted $count up on their own: $joined", numberArg(count), textArg(joined))
            add(FullPlantFormWrites.entry(record.key.id, at, "Change", listOf(line), ctx, relatedPlantId = onlyChild))
        }
    }

    // ---- the shared pieces ----

    private fun permit(role: CollectionRole, ctx: WriteContext) {
        require(role == CollectionRole.Editor && ctx.space.owner == RecordOwner.Collection) { "role" }
    }

    /** The stored plant a single-plant action changes. A deleted plant is refused, as the screens refuse it. */
    private fun plant(record: RawRecord, ctx: WriteContext): JsonObject {
        require(record.key.space == ctx.space && record.key.kind == RecordKinds.plants.name) { "record" }
        val data = plantAsRead(record).data
        require(!deleted(data)) { "deleted" }
        require(PlantRecordRules.readable(data)) { "record" }
        return data
    }

    /** The live, readable plants of [selected], with the record checks every action makes up front. */
    private fun live(selected: List<RawRecord>, ctx: WriteContext): List<RawRecord> {
        val rows = mutableListOf<RawRecord>()
        for (stored in selected) {
            val record = plantAsRead(stored)
            require(record.key.space == ctx.space && record.key.kind == RecordKinds.plants.name) { "record" }
            if (deleted(record.data)) continue
            require(PlantRecordRules.readable(record.data)) { "record" }
            rows += record
        }
        return rows
    }

    private fun deleted(data: JsonObject) = data["deletedAt"].let { it != null && it != JsonNull }

    private fun today(ctx: WriteContext) = ctx.now.toLocalDateTime(ctx.zone).date

    /**
     * Every plant of a multi-plant action is checked before the first write is planned, so a refusal never
     * leaves half an action behind.
     */
    private fun saveAll(plans: List<Pair<RawRecord, MutableMap<String, JsonElement>>>,
                        ctx: WriteContext): List<RecordWrite> {
        for ((record, after) in plans)
            require(PlantRecordRules.valid(PlantRow(after), record.key.id, today(ctx))) { "invalid" }
        return plans.map { (record, after) -> save(record, after, ctx) }
    }

    /** A save the repository would keep: the plant still passes its own check afterwards. */
    private fun checked(record: RawRecord, after: MutableMap<String, JsonElement>,
                        ctx: WriteContext): RecordWrite.Edit {
        require(PlantRecordRules.valid(PlantRow(after), record.key.id, today(ctx))) { "invalid" }
        return save(record, after, ctx)
    }

    /**
     * The repository's save as an edit: the creation time when it was never set, the changed time advanced,
     * and only the fields that change named, so fields this version doesn't know stay.
     */
    private fun save(record: RawRecord, after: MutableMap<String, JsonElement>,
                     ctx: WriteContext): RecordWrite.Edit {
        val stored = plantAsRead(record).data
        val created = (stored["createdAt"] as? JsonPrimitive)?.contentOrNull
        if ((timestamp(created, ctx.zone) ?: formEpoch) == formEpoch)
            after["createdAt"] = JsonPrimitive(formStamp(ctx.now))
        after["updatedAt"] = JsonPrimitive(updatedPast(stored, ctx))
        // A field the record lacks is only written when it gets another value than the default
        val edits = after.filter { (key, value) -> value != (stored[key] ?: PlantRow.defaults[key]) }
            .map { (key, value) -> JsonEdit.Set(listOf(JsonStep.Field(key)), value) }
        return RecordWrite.Edit(record.key, edits)
    }

    /** A change entry on a plant's history, as `PlantService.AddChangeAsync` writes it. */
    private fun entry(plantId: String, at: PlantLogMoment, lines: List<PlantLine>, ctx: WriteContext) =
        FullPlantFormWrites.entry(plantId, at, "Change", lines, ctx)

    /** The moment a day is recorded at: now for today, noon where the device is for an earlier day. */
    private fun momentOn(day: LocalDate, ctx: WriteContext): PlantLogMoment {
        if (day == today(ctx)) return PlantLogMoment(ctx.now, ctx.zone.offsetAt(ctx.now))
        val at = day.atTime(12, 0).toInstant(ctx.zone, TransitionHandler.USE_OFFSET_BEFORE)
        return PlantLogMoment(at, ctx.zone.offsetAt(at))
    }

    private fun arg(key: String, value: JsonPrimitive) = buildJsonObject {
        for (field in listOf("text", "enum", "enums", "number", "day"))
            put(field, if (field == key) value else JsonNull)
    }

    private fun textArg(value: String) = arg("text", JsonPrimitive(value))

    private fun numberArg(value: Int) = arg("number", JsonPrimitive(value))

    /** `PlantTags.Clean`: a typed tag tidied, or null when nothing worth keeping was typed. */
    private fun cleanTag(tag: String?): String? {
        if (tag == null || tag.all(DotNetText::isWhiteSpace)) return null
        return tag.split(' ').map(DotNetText::trim).filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** `PlantTags.Same`: two tags are the same when they only differ in case or spacing. */
    private fun sameTag(a: String?, b: String?): Boolean {
        val x = cleanTag(a) ?: return false
        val y = cleanTag(b) ?: return false
        return DotNetText.ignoreCaseKey(x) == DotNetText.ignoreCaseKey(y)
    }
}

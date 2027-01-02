package app.stikling.core.problems

import app.stikling.core.feeds.storedObjectList
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.plantform.formText
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

private fun JsonObject.ids(name: String): List<String>? =
    webField(name)?.takeUnless { it == JsonNull }?.jsonArray?.mapNotNull {
        // The entire treatedPlantIds list may be null (old whole-case treatment). A null
        // inside a list is just an empty slot, as in C#'s StoredJson.ListConverter<Guid>.
        if (it == JsonNull) return@mapNotNull null
        require(it.jsonPrimitive.isString)
        requireNotNull(guid(it.jsonPrimitive.content))
    }
private fun JsonObject.ordinal(name: String, names: List<String>, default: Int): Int {
    val raw = webField(name) ?: return default
    require(raw is JsonPrimitive && raw != JsonNull)
    val word = DotNetText.trim(raw.content)
    word.toIntOrNull()?.let { return it }
    require(raw.isString)
    return word.removeSuffix(",").split(',').fold(0) { bits, part ->
        val i = names.indexOfFirst { it.equals(DotNetText.trim(part),true) }
        require(i >= 0); bits or i
    }
}
private fun JsonObject.date(name: String) = text(name)?.let(LocalDate::parse)
private fun JsonObject.stitch(fields: JsonObject): JsonObject = JsonObject(filterKeys { old -> fields.keys.none { it.isWebField(old) } } + fields)
private fun List<String>.array() = JsonArray(map(::JsonPrimitive))
private val kinds = PestTreatmentKind.entries.map { it.name }

data class TreatmentTickRow(val id: String, val label: String)
data class TreatmentTickGroup(val foundOn: Boolean, val noRoom: Boolean, val name: String?, val rows: List<TreatmentTickRow>) {
    fun all(ticks: List<String>?) = rows.isNotEmpty() && rows.all { it.id in ticks.orEmpty() }
}
object TreatmentTicks {
    fun toggle(before: List<String>?, id: String): List<String> = before.orEmpty().toMutableList().apply {
        if (!remove(id)) add(id)
    }
    fun group(before: List<String>?, ids: List<String>, on: Boolean): List<String> {
        val members = ids.toSet()
        return before.orEmpty().filterNot { it in members } + if (on) members.toList() else emptyList()
    }
    fun progress(groups: List<TreatmentTickGroup>, ticks: List<String>?): Pair<Int,Int> {
        val selected = ticks.orEmpty().toSet()
        return groups.sumOf { g -> g.rows.count { it.id in selected } } to groups.sumOf { it.rows.size }
    }
}

/** An unpersisted entry stays a draft until the first tick. Store the returned edit before accepting the next tap. */
data class TreatmentRoundEntry(val caseId: String, val id: String, val original: RawRecord?, val fields: JsonObject) {
    val ticks get() = fields.ids("treatedPlantIds")
    val recipeId get() = fields.idAt("recipeId")
    val typedWhat get() = fields.text("what").takeIf { recipeId == null }
    val notes get() = fields.text("notes")
    fun useRecipe(recipe: TreatmentPlanChoice?, what: String? = null) = copy(fields = fields.stitch(buildJsonObject {
        put("recipeId",recipe?.id.planJson()); put("what",(if (recipe == null) formText(what) else recipe.name?.let(DotNetText::trim)).planJson())
        put("ingredients",JsonArray(recipe?.ingredients.orEmpty())); put("method",formText(recipe?.method).planJson())
        // Clearing the recipe does not clear the label's wait in TreatmentRound.UseRecipe.
        if (recipe != null) put("daysBeforeEating",JsonPrimitive(recipe.waitDays))
    }))
    /** Overlay only details the editor changed, leaving unrelated names and raw values as they are. */
    fun withDetailChanges(changes: JsonObject) = copy(fields = fields.stitch(changes))
    /** The words of the notes, which keeps the records still named in them and drops the names taken out. */
    fun note(value: String?) = copy(fields = fields.stitch(buildJsonObject {
        put("notes",formText(value).planJson())
        put("mentions",Mentions.wire(formText(value),Mentions.stored(fields)))
    }))
    /** The records an @ names in the notes, of which only those still named in the words are kept. */
    fun pick(value: List<JsonObject>) = copy(fields = fields.stitch(buildJsonObject {
        put("mentions",Mentions.wire(fields.text("notes"),value))
    }))
    val picked get() = Mentions.stored(fields)
    fun withTicks(ids: List<String>) = copy(fields = fields.stitch(buildJsonObject { put("treatedPlantIds",ids.array()) }))

    /** No new row from leaving a draft, changing the notes, or only choosing a recipe. */
    fun write(context: WriteContext, role: CollectionRole, tick: Boolean): RecordWrite? {
        require(role == CollectionRole.Editor)
        authorize(context, role, "pestTreatments")
        if (original == null) {
            if (!tick) return null
            return makeRecord("pestTreatments",{fields.forEach { (k,v) -> put(k,v) }},id,context)
        }
        require(original.key == RecordKey(context.space,"pestTreatments",id) && original.live(context))
        val changes = if (tick) setOf("treatedPlantIds") else setOf("recipeId","what","ingredients","method","daysBeforeEating","notes","mentions")
        // The last case-insensitive spelling is the actual value. Never send a shadowed spelling
        // or rewrite aliases of fields that the person's action did not change.
        val changed = buildJsonObject {
            for (name in changes) {
                val value = fields.webField(name) ?: continue
                if (value != (original.data.webField(name) ?: JsonNull)) put(name, value)
            }
        }
        return if (changed.isEmpty()) null else edit(original, changed, context)
    }
}
/** One instruction for the checklist. Hide a blank note as on the web, but keep a person's non-blank text as written. */
fun PlanStep.checklistInstruction(label: String): String =
    notes?.takeUnless { it.all(DotNetText::isWhiteSpace) }?.let { "$label $it" } ?: label

data class TreatmentChecklistPage(val entry: TreatmentRoundEntry, val round: Boolean, val canEdit: Boolean, val groups: List<TreatmentTickGroup>,
    val recipes: List<TreatmentPlanChoice>, val planName: String?, val step: PlanStep?, val number: Int, val totalSteps: Int) {
    val progress get() = TreatmentTicks.progress(groups,entry.ticks)
    val picked get() = recipes.firstOrNull { it.id == entry.recipeId }
    val showWhatInput get() = canEdit && picked == null
    fun showGroupButton(group: TreatmentTickGroup) = canEdit && group.rows.size >= 2
}

class TreatmentChecklistLoader(private val store: RecordStore, private val context: WriteContext) {
    private val space get() = context.space

    /** Missing, deleted, non-treatment, or wrong-case deep links return no page. An existing treatment can belong to a closed case. */
    suspend fun load(caseId: String, treatmentId: String?, today: LocalDate, language: String, role: CollectionRole, restored: RawRecord? = null, startNew: Boolean = false): TreatmentChecklistPage? {
        val caseKey = id(caseId)
        val caseRow = store.find(RecordKey(space,"pestCases",caseKey))?.takeIf { it.live(context) } ?: return null
        val c = caseRow.data
        val status = c.ordinal("status",PestCaseStatus.entries.map { it.name },0)
        val scope = c.ordinal("scope",PestScope.entries.map { it.name },0)
        val steps = c.storedObjectList("planSteps").map { s -> PlanStep(s.planStepId(),
            if (s.webField("daysAfter")==null) 0 else requireNotNull(s.planInt("daysAfter")),s.text("what"),s.idAt("recipeId"),s.text("notes")) }
        val parent = PestCase(id=caseKey,status=PestCaseStatus.entries.getOrNull(status) ?: PestCaseStatus.Monitoring,
            scope=PestScope.entries.getOrNull(scope) ?: PestScope.PickedPlants, placeId=c.idAt("placeId"),plantIds=c.ids("plantIds").orEmpty(),
            foundOnPlantIds=c.ids("foundOnPlantIds").orEmpty(),planSteps=steps,planName=c.text("planName"),
            planStartedOn=c.date("planStartedOn"),planStoppedOn=c.date("planStoppedOn"),planRepeatAfterDays=c.planInt("planRepeatAfterDays"))
        if (treatmentId == null && !parent.isOpen) return null
        val recipes = TreatmentPlanLoader(store,space).recipes(language)
        val rows = if (treatmentId == null) store.list(space,"pestTreatments") else {
            val key = RecordKey(space,"pestTreatments",id(treatmentId))
            require(restored == null || restored.key == key)
            listOfNotNull(restored ?: store.find(key))
        }
        val treatments = rows.filter { it.live(context) && it.data.idAt("caseId") == caseKey }.map { row ->
            val r = row.data
            val ordinal = r.ordinal("kind",kinds,0)
            val typed = PestTreatment(id=row.key.id,caseId=caseKey,kind=PestTreatmentKind.entries.getOrNull(ordinal) ?: PestTreatmentKind.Checked,
                occurredOn=r.date("occurredOn") ?: MIN_DAY,planStepId=r.idAt("planStepId"),planRound=r.planInt("planRound") ?: 0,
                skipped=r.bool("skipped") ?: false,createdAt=r.instant("createdAt",context),updatedAt=r.instant("updatedAt",context))
            typed to row
        }.sortedWith(compareByDescending<Pair<PestTreatment,RawRecord>> { it.first.occurredOn }.thenByDescending { it.first.createdAt })
        val existing = if (treatmentId != null) treatments.singleOrNull { it.first.kind == PestTreatmentKind.Treated }?.second ?: return null
            else if (startNew) null else treatments.filter { (t,r) -> t.kind == PestTreatmentKind.Treated && !t.skipped && r.data.bool("isRelease") != true &&
                t.occurredOn == today && r.data.ids("treatedPlantIds") != null }
                .maxWithOrNull(compareBy<Pair<PestTreatment,RawRecord>> { it.first.createdAt }.thenBy { it.first.updatedAt })?.second
        val entry = if (existing != null) TreatmentRoundEntry(caseKey,existing.key.id,existing,existing.data) else {
            val view = PestService.describe(TodayData(pestCases=listOf(parent),pestTreatments=treatments.map { it.first }),today,language,true).single()
            val step = view.step
            val prior = if (step != null) null else treatments.firstOrNull { (t,r) -> t.kind == PestTreatmentKind.Treated && !t.skipped && r.data.bool("isRelease") != true }?.second?.data
            val sourceRecipe = step?.recipeId ?: prior?.idAt("recipeId")
            val recipe = recipes.firstOrNull { it.id == sourceRecipe }
            val typedWhat = if (step != null) formText(step.what) else if (sourceRecipe == null) prior?.text("what") else null
            val fields = buildJsonObject {
                put("caseId",caseKey);put("planRound",if (step != null) view.round else 0);put("plantId",JsonNull);put("kind","Treated")
                put("occurredOn",today.toString());put("what",typedWhat.planJson());put("recipeId",JsonNull);put("ingredients",JsonArray(emptyList()))
                put("method",JsonNull);put("notes",JsonNull);put("mentions",JsonNull);put("nextDueOn",JsonNull);put("onTrap",JsonNull);put("newTrap",false)
                put("planStepId",step?.id.planJson());put("isRelease",false);put("skipped",false);put("treatedPlantIds",JsonArray(emptyList()))
                put("daysBeforeEating",JsonPrimitive(if (step==null && sourceRecipe==null) prior?.planInt("daysBeforeEating") else null))
            }
            TreatmentRoundEntry(caseKey,id(context.newId()),null,fields).let { if (recipe == null) it else it.useRecipe(recipe) }
        }
        val places = Places(store.list(space,"places").map { row ->
            val d=row.data
            Place(row.key.id,d.text("name").orEmpty(),d.idAt("roomId"),d.idAt("mergedIntoId"),
                createdAt=d.instant("createdAt",context),deletedAt=if (row.live(context)) null else d.instant("deletedAt",context))
        })
        val plants = store.list(space,"plants").filter { it.live(context) }.mapNotNull { row ->
            val d=row.data
            if (d.ordinal("status",PlantStatus.entries.map { it.name },0)!=0 || d.idAt("pottedWithPlantId")!=null || d.bool("livesElsewhere")==true) return@mapNotNull null
            val qual = runCatching { NameQualifier.entries.getOrNull(d.ordinal("nameQualifier",NameQualifier.entries.map { it.name },-1)) }.getOrNull()
            Plant(id=row.key.id,nickname=formText(d.text("nickname")),genus=d.text("genus"),species=d.text("species"),cultivar=d.text("cultivar"),
                nameNote=d.text("nameNote"),nameQualifier=qual,placeId=d.idAt("placeId"))
        }.filter { PestService.covers(parent,it,places) }.sortedWith(compareBy(treatmentOrder(language)) { it.displayName(language) })
        fun group(list: List<Plant>,name: String?,foundOn: Boolean=false,noRoom: Boolean=false) =
            TreatmentTickGroup(foundOn,noRoom,name,list.map { TreatmentTickRow(it.id,it.displayName(language)) })
        val (found,rest) = plants.partition { it.id in parent.foundOnPlantIds }
        val groups = buildList {
            if (found.isNotEmpty()) add(group(found,null,foundOn=true))
            val byRoom = rest.groupBy { places.roomOf(it.placeId)?.id }
            val roomIds = places.rooms.map { it.id }.toSet()
            for (room in places.rooms) byRoom[room.id]?.let { add(group(it,room.name)) }
            val elsewhere = rest.filter { places.roomOf(it.placeId)?.id !in roomIds }
            if (elsewhere.isNotEmpty()) add(group(elsewhere,null,noRoom=true))
        }
        val idx = steps.indexOfFirst { it.id == entry.fields.idAt("planStepId") }
        val round = treatmentId==null || parent.isOpen && entry.ticks!=null && entry.fields.date("occurredOn")==today
        return TreatmentChecklistPage(entry,round,role==CollectionRole.Editor,groups,recipes,parent.planName,steps.getOrNull(idx),idx+1,steps.size)
    }
}

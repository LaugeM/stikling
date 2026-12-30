package app.stikling.core.wishes

import app.stikling.core.storage.webField
import app.stikling.core.model.DotNetText
import app.stikling.core.plantform.formText
import app.stikling.core.stock.storedDecimal
import app.stikling.core.sync.CollectionRole
import app.stikling.core.text.shownNumber
import app.stikling.core.today.sortName
import kotlinx.serialization.json.*
import kotlin.time.Instant

/** What old names are called now, and the everyday names in the app's language. */
interface WishNames {
    fun current(genus: String?, species: String?): Pair<String?, String?> = genus to species
    fun everyday(genus: String?, species: String?, cultivar: String?): String? = null
    companion object None : WishNames
}

data class WishSubject(val id: String, val name: String, val listName: String, val form: WishForm,
    val inSearch: Boolean, val wouldNotRepeat: Boolean = false, val reason: String? = null,
    val botanical: String? = null)
data class WishOrderChoice(val id: String, val seller: String?, val wishIds: List<String>)
data class WishEntry(val id: String, val form: WishForm, val createdAt: Instant, val gotOn: String?,
    val plantId: String?, val propagationId: String?, val photoIds: List<String>, val title: String, val botanical: String?, val thumbnail: String? = null)
data class WishHave(val same: Int, val anotherOf: String?)
data class WishCard(val wish: WishEntry, val subtitle: String?, val have: WishHave, val onOrder: WishOrderChoice?,
    val became: WishSubject?, val becamePlant: Boolean, val priorityLabel: WishPriority?, val foundAt: String?,
    val price: String?, val note: String?)
enum class WishNotice { Empty, NoMatch, NoOpen, NoLevelMatch }
data class WishListing(val open: List<WishCard>, val got: List<WishCard>, val plants: List<WishSubject>,
    val propagations: List<WishSubject>, val showLevels: Boolean, val showSearch: Boolean, val shareAllowed: Boolean,
    val mayEdit: Boolean, val notice: WishNotice?, val orderChoices: List<WishOrderChoice>)
data class WishShareOptions(val notes: Boolean = false, val price: Boolean = false, val app: Boolean = true, val priority: Boolean = false)
data class WishShareLabels(val heading: String, val mustHave: String, val maybe: String, val appLine: String,
    val amount: (String) -> String)
enum class WishError {
    NeedsName, QualifierNeedsSpecies, QualifierNeedsGenus, NegativePrice,
    /** What is typed as the price can't be read, which only the form knows. */
    PriceNotNumber,
}

/** These decisions return data only. The caller owns navigation, storage and staged picture bytes. */
object WishScreenRules {
    val priorities = listOf(WishPriority.MustHave, WishPriority.Want, WishPriority.Maybe)
    val levels = listOf(null) + priorities

    fun initial(genus: String?, species: String?, cultivar: String?): WishForm =
        formText(genus).let { g -> WishForm(g, if (g != null) formText(species) else null, if (g != null) formText(cultivar) else null) }

    fun priority(form: WishForm) = priorities.firstOrNull { it.name == form.priority } ?: WishPriority.Want
    fun errors(form: WishForm): List<WishError> = buildList {
        if (formText(form.genus) == null && formText(form.name) == null && form.nameQualifier != "Unknown") add(WishError.NeedsName)
        if (form.nameQualifier in listOf("Cf","Aff") && formText(form.species) == null) add(WishError.QualifierNeedsSpecies)
        if (form.nameQualifier == "Sp" && formText(form.genus) == null) add(WishError.QualifierNeedsGenus)
        if (storedDecimal(form.mostToPay)?.startsWith('-') == true) add(WishError.NegativePrice)
    }

    private fun known(f: WishForm) = f.species.takeUnless { f.nameQualifier == "Sp" || f.nameQualifier == "Unknown" }
    private fun clean(s: String?) = formText(s)?.let(DotNetText::lower)
    private fun key(f: WishForm, names: WishNames): Triple<String?,String?,String?> {
        val (g,s) = names.current(f.genus, known(f))
        return Triple(clean(g),clean(s),clean(formText(f.cultivar)?.trim('\'', '"')))
    }

    /** The plants to compare wishes with, with what each is called now worked out once for all the wishes. */
    private class Mine(plants: List<WishSubject>, val names: WishNames) {
        val plants = plants.filter { it.inSearch }.map { it to key(it.form, names) }
    }

    fun have(form: WishForm, plants: List<WishSubject>, names: WishNames = WishNames.None) = have(form, Mine(plants, names))

    private fun have(form: WishForm, mine: Mine): WishHave {
        val target = key(form, mine.names)
        val count = mine.plants.count { (p, k) -> if (target.first != null) k == target
            else clean(form.name) != null && clean(form.name) == clean(p.form.name) }
        val another = if (count == 0 && target.second != null && mine.plants.any { (_, k) ->
                    k.first == target.first && k.second == target.second })
            botanical(WishForm(form.genus, known(form))) else null
        return WishHave(count,another)
    }

    fun warnings(isNew: Boolean, form: WishForm, plants: List<WishSubject>, language: String): List<WishSubject> {
        if (!isNew) return emptyList()
        return plants.filter { p ->
            p.wouldNotRepeat && ((clean(form.genus) == null && clean(form.name) != null && clean(p.form.name) == clean(form.name))
                || (clean(form.genus) != null && clean(form.genus) == clean(p.form.genus) && clean(known(form)) == clean(known(p.form)) &&
                    clean(form.cultivar) == clean(p.form.cultivar) && form.nameQualifier == p.form.nameQualifier &&
                    clean(form.nameNote) == clean(p.form.nameNote)))
        }.sortedBy { it.name.sortName(language) }
    }

    internal fun botanical(form: WishForm): String? = WishWrites.displayName(buildJsonObject {
        form.genus?.let { put("genus",it) }; form.species?.let { put("species",it) }; form.cultivar?.let { put("cultivar",it) }
        form.nameQualifier?.let { put("nameQualifier",it) }; form.nameNote?.let { put("nameNote",it) }
    })

    internal fun match(f: WishForm, q: String, names: WishNames): Boolean {
        if (formText(q) == null) return false
        val s = known(f)
        val (gNow,sNow) = names.current(f.genus,s)
        val text = listOf(f.name,f.genus,s,f.cultivar,gNow,sNow,names.everyday(f.genus,s,f.cultivar),
            names.everyday(gNow,sNow,f.cultivar)).mapNotNull(::formText).joinToString(" ")
        return q.split(' ').filter(String::isNotEmpty).all { text.contains(it,ignoreCase=true) }
    }

    /** At most two decimals, as [language] writes them. */
    private fun price(value: JsonElement?, language: String) = plainPrice(value)?.let { shownNumber(it, language) }

    /** Format as the web's 0.## without converting decimal money to binary floating point. */
    private fun plainPrice(value: JsonElement?): String? {
        val raw = storedDecimal(value) ?: return null
        val unsigned = raw.removePrefix("-")
        val digits = unsigned.substringAfter('.', "")
        if (digits.length <= 2) return raw
        val fixed = (unsigned.substringBefore('.') + digits.take(2)).toCharArray()
        var i = fixed.lastIndex
        if (digits[2] >= '5') {
            while (i >= 0 && fixed[i] == '9') { fixed[i--] = '0' }
            if (i >= 0) fixed[i] = fixed[i] + 1
        }
        val amount = (if (i < 0) "1" else "") + fixed.concatToString()
        val out = (amount.dropLast(2) + "." + amount.takeLast(2)).trimEnd('0').trimEnd('.')
        return (if (raw.startsWith('-') && out != "0") "-" else "") + out
    }

    fun listing(all: List<WishEntry>, plants: List<WishSubject>, batches: List<WishSubject>, orders: List<WishOrderChoice>,
                language: String, role: CollectionRole, query: String = "", level: WishPriority? = null,
                names: WishNames = WishNames.None): WishListing {
        val open = all.filter { it.gotOn == null }.sortedWith(compareBy({ priority(it.form).ordinal },{ it.createdAt }))
        val got = all.filter { it.gotOn != null }.sortedByDescending { it.gotOn }
        val levels = open.any { it.form.priority != null }
        val searching = formText(query) != null
        val visibleOpen = open.filter { (!levels || level == null || priority(it.form) == level) && (!searching || match(it.form,query,names)) }
        val visibleGot = got.filter { !searching || match(it.form,query,names) }
        val mine = Mine(plants, names)
        fun card(w: WishEntry): WishCard {
            val f = w.form
            val plant = plants.firstOrNull { it.id == w.plantId }
            val sub = if (w.botanical == null) null else formText(names.everyday(f.genus,f.species,f.cultivar)) ?: formText(f.name)
            return WishCard(w,sub,have(f,mine),orders.firstOrNull { w.id in it.wishIds },
                plant ?: batches.firstOrNull { it.id == w.propagationId },plant != null,
                priority(f).takeIf { it != WishPriority.Want },formText(f.foundAt),price(f.mostToPay, language),formText(f.notes))
        }
        fun shown(subjects: List<WishSubject>) = subjects.filter { searching && it.inSearch && match(it.form,query,names) }
            .sortedBy { it.name.sortName(language) }
        val notice = when {
            all.isEmpty() -> WishNotice.Empty
            searching && visibleOpen.isEmpty() && visibleGot.isEmpty() -> WishNotice.NoMatch
            !searching && open.isEmpty() -> WishNotice.NoOpen
            levels && level != null && visibleOpen.isEmpty() -> WishNotice.NoLevelMatch
            else -> null
        }
        return WishListing(visibleOpen.map(::card),visibleGot.map(::card),shown(plants),shown(batches),levels,all.isNotEmpty(),
            open.isNotEmpty(),role == CollectionRole.Editor,notice,orders)
    }

    fun share(all: List<WishEntry>, language: String, labels: WishShareLabels, options: WishShareOptions = WishShareOptions(),
              names: WishNames = WishNames.None): String = buildString {
        append(labels.heading)
        val ordered = all.filter { it.gotOn == null }.sortedWith(compareBy({ priority(it.form).ordinal },{ it.title.sortName(language) }))
        for (w in ordered) {
            val f = w.form
            val called = if (w.botanical == null) null else formText(names.everyday(f.genus,known(f),f.cultivar)) ?: formText(f.name)
            append("\n- ").append(w.title)
            if (called != null) append(" (").append(called).append(')')
            if (options.priority && priority(f) != WishPriority.Want) append(" (")
                .append(if (priority(f) == WishPriority.MustHave) labels.mustHave else labels.maybe).append(')')
            if (options.notes) formText(f.notes)?.let { append("\n  ").append(it.replace(Regex("\\r\\n|[\\r\\n\\u000c\\u0085\\u2028\\u2029]")," ")) }
            if (options.price) price(f.mostToPay, language)?.let { append("\n  ").append(labels.amount(it)) }
        }
        if (options.app) append("\n\n").append(labels.appLine)
    }
}

package app.stikling.core.wishes

import app.stikling.core.model.DotNetText
import app.stikling.core.plantform.formText
import kotlinx.serialization.json.*

/** The host supplies the bundled name files, not a network service. Build one catalog per collection and language. */
class WishNameCatalog(book: JsonObject, files: List<JsonObject>, language: String, used: List<WishSubject>) : WishNames {
    private data class Entry(val pick: WishNameChoice, val text: String, val genus: String, val species: String?)
    private data class Full(val pick: WishNameChoice, val text: String, val common: Boolean, val known: Boolean,
        val rank: Int = 0, val everyday: Boolean = false)
    private val genusMoves = mutableMapOf<String,String>()
    private val speciesMoves = mutableMapOf<Pair<String,String>,Pair<String,String>>()
    private val shown = mutableMapOf<Triple<String,String,String>,String>()
    private val catalog = mutableMapOf<WishNameField,List<Entry>>()
    private val personal = mutableMapOf<WishNameField,List<Entry>>()
    private val full: Map<Char,List<Full>>

    init {
        val everyday = files.flatMap { it.rows("plants") }
        val ordered = files.sortedBy { when(it.str("language")) {language -> 0; "en" -> 1; else -> 2} }
        for (f in ordered) for (p in f.rows("plants")) {
            val g=p.str("genus")!!; val s=p.str("species"); val c=p.str("cultivar")
            p.words("names").firstOrNull { key(it) !in listOf(key(g),key("$g ${s.orEmpty()}")) }?.let {
                val entry = Triple(key(g),key(s),key(c))
                if (entry !in shown) shown[entry] = it
            }
        }
        val genera=mutableListOf<Entry>(); val species=mutableListOf<Entry>(); val cultivars=mutableListOf<Entry>()
        for (p in book.rows("genera")) {
            val g=p.str("name")!!; val now=p.str("now")
            if (now!=null) genusMoves[key(g)]=now
            genera += Entry(WishNameChoice(now ?: g, formerly=if(now!=null) g else null),key(g),g,null)
            for (s in p.words("species")) species += Entry(WishNameChoice(g,s),key(s),g,s)
            for ((old,v) in p["synonyms"]?.jsonObject.orEmpty()) {
                val parts=v.jsonPrimitive.content.split(' ',limit=2); if(parts.size!=2) continue
                speciesMoves[key(g) to key(old)] = parts[0] to parts[1]
                species += Entry(WishNameChoice(parts[0],parts[1],formerly="$g $old"),key(old),g,old)
            }
            for (c in p.rows("cultivars")) cultivars += Entry(WishNameChoice(g,c.str("species"),c.str("name")),key(c.str("name")),g,c.str("species"))
        }
        catalog[WishNameField.Genus]=genera; catalog[WishNameField.Species]=species; catalog[WishNameField.Cultivar]=cultivars
        val names=used.mapNotNull { r -> val f=r.form
            formText(f.genus)?.let {
                WishNameChoice(it.lowercase().replaceFirstChar(Char::uppercaseChar),formText(f.species)?.lowercase(),
                    formText(f.cultivar)?.trim('\'', '"')?.ifEmpty { null })
            }
        }
        for (field in listOf(WishNameField.Genus,WishNameField.Species,WishNameField.Cultivar)) {
            val choices = names.mapNotNull { n -> when(field) {
                WishNameField.Genus -> n.copy(species=null,cultivar=null)
                WishNameField.Species -> n.takeIf { it.species!=null }?.copy(cultivar=null)
                else -> n.takeIf { it.cultivar!=null }
            } }
            fun term(n: WishNameChoice) = when(field) { WishNameField.Genus -> n.genus; WishNameField.Species -> n.species!!; else -> n.cultivar!! }
            personal[field]=choices.groupBy(::identity).values.sortedWith(compareByDescending<List<WishNameChoice>> { it.size }
                .thenBy { DotNetText.ignoreCaseKey(term(it.first())) }).map { group -> val n=group.first(); Entry(n,key(term(n)),n.genus,n.species) }
        }
        val common=everyday.filter { it["common"]==JsonPrimitive(true) }
        val commonGen=common.map { key(it.str("genus")) }.toSet()
        val commonSp=common.filter { it.str("species")!=null }.map { key(it.str("genus")) to key(it.str("species")) }.toSet()
        val whole=buildList {
            for ((field,items) in catalog) for(e in items) {
                val n=e.pick
                val call=everyday(n.genus,n.species,n.cultivar)
                val isCommon=if(n.species==null) n.cultivar==null && key(n.genus) in commonGen else (key(n.genus) to key(n.species)) in commonSp
                val title=when(field) { WishNameField.Genus -> n.formerly ?: n.genus; WishNameField.Species -> e.genus+" "+e.text; else -> e.genus+" "+n.species.orEmpty()+" "+e.text }
                add(Full(n.copy(everyday=call),key(title),isCommon,field==WishNameField.Genus || call!=null))
            }
            for(p in everyday) for ((rank,n) in p.words("names").withIndex()) add(Full(WishNameChoice(p.str("genus")!!,p.str("species"),p.str("cultivar"),everyday=n),
                key(n),p["common"]==JsonPrimitive(true),true,rank,true))
        }
        full=whole.flatMap { e -> e.text.split(' ').mapNotNull { it.firstOrNull() }.distinct().map { it to e } }.groupBy({it.first},{it.second})
    }

    override fun current(genus: String?, species: String?): Pair<String?,String?> {
        val g=key(genus)
        return speciesMoves[g to key(species)] ?: ((genusMoves[g] ?: genus) to species)
    }
    override fun everyday(genus: String?, species: String?, cultivar: String?): String? {
        val g=key(genus); val s=key(species); val c=key(cultivar)
        if(g.isEmpty()) return null
        return (if(c.isEmpty()) null else shown[Triple(g,s,c)] ?: shown[Triple(g,"",c)]) ?: shown[Triple(g,s,"")]
    }
    fun suggest(field: WishNameField, f: WishForm, limit: Int = 6): List<WishNameChoice> {
        require(field!=WishNameField.Search && limit>=0)
        val g=key(f.genus); val s=key(f.species); val c=key(f.cultivar)
        val typed=when(field){WishNameField.Genus->g;WishNameField.Species->s;else->c}
        val inG=if(field==WishNameField.Genus) "" else g
        fun fits(e: Entry)=(inG.isEmpty() || key(e.genus)==inG) && (field!=WishNameField.Cultivar || s.isEmpty() || e.species==null || key(e.species)==s)
        fun scored(source: List<Entry>)=source.filter(::fits).mapNotNull { e -> score(e.text,typed)?.let { e to it } }
        val mine=scored(personal[field].orEmpty()).sortedBy { it.second }
        val include=(typed.isNotEmpty() || (field==WishNameField.Cultivar && inG.isNotEmpty())) && (field==WishNameField.Genus || inG.isNotEmpty() || typed.length>=2)
        val others=if(!include) emptyList() else scored(catalog[field].orEmpty()).sortedWith(compareBy({it.first.pick.formerly!=null},{it.second}))
        return (mine+others).map { it.first.pick }.filterNot { n -> key(n.genus)==g && (n.species==null || key(n.species)==s) && (n.cultivar==null || key(n.cultivar)==c) }
            .distinctBy(::identity).take(limit)
    }
    fun search(query: String?, limit: Int = 8): List<WishNameChoice> {
        val typed=key(query); if(typed.length<2) return emptyList()
        val mine=listOf(WishNameField.Cultivar,WishNameField.Species,WishNameField.Genus).flatMap { personal[it].orEmpty() }
            .mapNotNull { e -> val n=e.pick; score(key(WishScreenRules.botanical(WishForm(n.genus,n.species,n.cultivar))),typed)?.let { n to it } }
            .sortedBy { it.second }.map { (n,_) -> n.copy(everyday=everyday(n.genus,n.species,n.cultivar)) }
        val others=full[typed.first()].orEmpty().mapNotNull { e -> score(e.text,typed)?.let { e to it } }
            .sortedWith(compareBy<Pair<Full,Int>>({it.first.pick.formerly!=null},{it.first.pick.cultivar!=null && !it.first.everyday},
                {!it.first.common},{it.second},{!it.first.known},{it.first.rank},{it.first.text.length},{!it.first.everyday},{it.first.text})).map { it.first.pick }
        return (mine+others).distinctBy(::identity).take(limit)
    }
    private companion object {
        fun JsonObject.str(k: String)=(get(k) as? JsonPrimitive)?.contentOrNull
        fun JsonObject.rows(k: String)=(get(k) as? JsonArray).orEmpty().map { it.jsonObject }
        fun JsonObject.words(k: String)=(get(k) as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
        fun key(s: String?)=formText(s)?.let(DotNetText::lower)?.split(' ','×','\'','‘','’','"','“','”','-')?.filter(String::isNotEmpty)?.joinToString(" ").orEmpty()
        fun identity(n: WishNameChoice)=Triple(key(n.genus),key(n.species),key(n.cultivar))
        fun score(k: String,t: String): Int?=if(k.startsWith(t)) 0 else if(" $t" in k) 1 else null
    }
}

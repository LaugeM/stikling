package app.stikling.core.compare

import app.stikling.core.model.DotNetText
import app.stikling.core.names.*

enum class CompareInputKind { Empty, Plants, Wishlist, Plain }
data class ReadCompareList(val kind: CompareInputKind, val plants: List<TheirPlant>, val wishes: List<CompareName>, val unread: List<String>) {
    fun choose(plainHas: Boolean? = null): TheirList {
        require(kind != CompareInputKind.Empty && (kind != CompareInputKind.Plain || plainHas != null))
        val has = kind == CompareInputKind.Plants || kind == CompareInputKind.Plain && plainHas == true
        return TheirList(plants=if(has) plants else emptyList(),wishes=if(has) emptyList() else wishes,wishlistShared=!has,unread=unread)
    }
}
enum class CompareLookup { Result, Offline, NotFound, Gone, Failed }
fun compareLookup(ok: Boolean, offline: Boolean, code: Int?) = when {
    ok -> CompareLookup.Result
    offline -> CompareLookup.Offline
    code==404 -> CompareLookup.NotFound
    code==410 -> CompareLookup.Gone
    else -> CompareLookup.Failed
}

object CompareInput {
    private val host = Regex("^(?:https?://)?(?:share\\.stikling\\.app|localhost(?::[0-9]+)?)(/.*)?$",RegexOption.IGNORE_CASE)
    private val pageCode = Regex("[A-Za-z0-9_-]{22}")
    private val reserved = ("admin administrator support help about api app www share s static assets photos plants cuttings " +
        "swap wishlist sitemap robots login signin sign-in signup sign-up account settings privacy terms security official team staff moderator " +
        "mod root system null undefined contact abuse report mail email status blog news docs dev test").split(" ").toSet()
    fun address(text: String?): String? {
        var s = DotNetText.trim(text.orEmpty())
        if(s.isEmpty() || s.any(DotNetText::isWhiteSpace)) return null
        val onHost = host.matchEntire(s)
        if(onHost!=null) s=onHost.groupValues[1]
        s=s.substringBefore('?').substringBefore('#')
        val local=s.startsWith("/s/",true)
        if(local) s=s.drop(2)
        val part=s.trimStart('/').substringBefore('/')
        if(!part.startsWith('@')) return part.takeIf { (onHost!=null || local) && pageCode.matches(it) }
        val name=DotNetText.lower(part.drop(1))
        return ("@"+name).takeIf { name.length in 3..30 && name.all { c -> c in 'a'..'z' || c in '0'..'9' || c=='-' } &&
            !name.startsWith('-') && !name.endsWith('-') && "--" !in name && !name.startsWith("stikling") && name !in reserved }
    }
    /** Only an already validated HTTPS address or an email address can be offered for opening. Never opens it. */
    fun contact(s: String?): String? {
        if(s==null || s.isEmpty() || s.length>200 || s.any { DotNetText.isWhiteSpace(it) || it.isISOControl() }) return null
        if(s.startsWith("https://",true)) {
            val authority=s.drop(8).takeWhile { it !in "/?#" }.substringAfterLast('@')
            val hostPort = Regex("""(?:\[[0-9a-fA-F:.]+\]|[\p{L}\p{N}_.-]+)(?::([0-9]*))?""").matchEntire(authority) ?: return null
            val port=hostPort.groupValues[1]
            return s.takeIf { port.isEmpty() || port.toIntOrNull() in 0..65535 }
        }
        val parts=s.split('@')
        if(parts.size!=2 || parts[0].isEmpty() || parts[0].any { !it.isLetterOrDigit() && it !in ".!$'*+-/=^_@{|}~" && it.code!=96 }) return null
        val domain=parts[1].split('.')
        return s.takeIf { domain.size>=2 && domain.all { d -> d.isNotEmpty() && !d.startsWith('-') && !d.endsWith('-') && d.all { it.isLetterOrDigit() || it=='-' } } }
    }

    // Both sets of words are part of the interchange format, independent of the screen language.
    private val headers = mapOf(
        "wish" to listOf("Plants I'm looking for","Planter jeg leder efter"),
        "swap" to listOf("Available for swap","Kan byttes"),
        "footer" to listOf("Kept in Stikling, stikling.app","Samlet i Stikling, stikling.app"),
        "cut" to listOf("Cuttings","Stiklinger"),"request" to listOf("Cuttings on request","Stiklinger på forespørgsel"),
        "plants" to listOf("Plants","Planter"),"markCut" to listOf("Cuttings to spare","Stiklinger til overs"),
        "markSwap" to listOf("Up for swap","Til bytte"),"Rooted" to listOf("rooted","har slået rødder"),
        "Rooting" to listOf("rooting","slår rødder"),"Started" to listOf("just started","lige startet"))
    private fun isWord(s: String, k: String) = headers.getValue(k).any { it.equals(DotNetText.trim(s),true) }
    // .NET regex uses Unicode whitespace (including NBSP, NNBSP and U+0085).
    // JVM's default regex uses ASCII whitespace, while JS has yet another set.
    // Use the char.IsWhiteSpace set, as in DotNetText; don't replace spaces in
    // names or notes, since the user's original visible text must be retained.
    private const val whitespaceChars = """\u0009-\u000D\u0020\u0085\u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000"""
    private val ws="["+whitespaceChars+"]"
    private val notWs="[^"+whitespaceChars+"]"
    private val cutting=Regex("^(.+?)"+ws+"+×"+ws+"*([0-9]+)"+ws+"*,"+ws+"*(.+)$")
    private val number=Regex("^#"+notWs+"+"+ws+"+")
    private val count=Regex(ws+"+×"+ws+"*[0-9]+"+ws+"*$")
    private val nickname=Regex(ws+"""*["“”][^"“”]*["“”]"""+ws+"*$")
    private val everydaySuffix=Regex(ws+"""*\([^)]*\)"""+ws+"*$")
    private val quoted=Regex("^([^']*?)"+ws+"*'([^']+)'$")
    fun read(text: String?, dictionary: PlantDictionary = PlantDictionary.Empty, everyday: List<EverydayNames> = emptyList()): ReadCompareList {
        val raw=text.orEmpty()
        val lines=raw.split(Regex("\\r\\n|[\\r\\n\\u000c\\u0085\\u2028\\u2029]")).map { it.dropLastWhile(DotNetText::isWhiteSpace) }
        val kind=when {
            lines.all { it.all(DotNetText::isWhiteSpace) } -> CompareInputKind.Empty
            lines.any { isWord(it,"wish") } -> CompareInputKind.Wishlist
            lines.any { isWord(it,"swap") || isWord(it,"footer") } -> CompareInputKind.Plants
            else -> CompareInputKind.Plain
        }
        val plants=mutableListOf<TheirPlant>(); val wishes=mutableListOf<CompareName>(); val skipped=mutableListOf<String>()
        fun readable(s: String): Boolean { if(s.length<=120 && s.any(Char::isLetter)) return true; skipped+=s; return false }
        fun named(s: String)=readName(s,dictionary,everyday)
        when {
            kind==CompareInputKind.Empty -> Unit
            kind==CompareInputKind.Wishlist -> for(line in lines.filter { it.startsWith("- ") }) {
                val n=DotNetText.trim(line.drop(2)); if(readable(n)) wishes+=named(n)
            }
            kind==CompareInputKind.Plain -> for(str in raw.split('\n','\r',',',';')) {
                val n=DotNetText.trim(str); if(n.isNotEmpty() && readable(n)) { val x=named(n); plants+=TheirPlant(x); wishes+=x }
            }
            lines.any { isWord(it,"swap") } -> {
                var section: CompareSpare?=null
                for(str in lines) {
                    val l=DotNetText.trim(str)
                    when {
                        l.isEmpty() || isWord(l,"swap") || isWord(l,"footer") -> Unit
                        isWord(l,"cut") -> section=CompareSpare.Cuttings
                        isWord(l,"request") -> section=CompareSpare.CuttingsToSpare
                        isWord(l,"plants") -> section=CompareSpare.UpForSwap
                        section!=null && readable(l) -> {
                            if(section==CompareSpare.Cuttings) {
                                val m=cutting.matchEntire(l)
                                plants+=TheirPlant(named(m?.groupValues?.get(1)?:l),section,
                                    m?.groupValues?.get(2)?.toIntOrNull()?.takeIf { it>0 }?:1,
                                    listOf("Rooted","Rooting","Started").firstOrNull { isWord(m?.groupValues?.get(3).orEmpty(),it) },true)
                            } else plants+=TheirPlant(named(l),section)
                        }
                    }
                }
            }
            else -> for(str in lines) {
                val l=DotNetText.trim(str); if(l.isEmpty() || isWord(l,"footer") || !readable(l)) continue
                val suffix=listOf("markCut" to CompareSpare.CuttingsToSpare,"markSwap" to CompareSpare.UpForSwap)
                    .flatMap { (k,m) -> headers.getValue(k).map { ", "+it to m } }.firstOrNull { l.endsWith(it.first,true) }
                plants+=TheirPlant(named(suffix?.let { l.dropLast(it.first.length).dropLastWhile(DotNetText::isWhiteSpace) }?:l),suffix?.second?:CompareSpare.None)
            }
        }
        return ReadCompareList(kind,plants,wishes,skipped)
    }
    private fun readName(item: String,d: PlantDictionary,everyday: List<EverydayNames>): CompareName {
        val name=DotNetText.trim(DotNetText.trim(item).replace(count,"").replace(number,""))
        val text=DotNetText.trim(name.replace(nickname,"").replace(everydaySuffix,""))
        val pieces=text.split(' ').filter(String::isNotEmpty)
        if(pieces.isEmpty()) return CompareName(name)
        fun of(g: String,s: String?,c: String?)=CompareName(name,PlantNames.genus(g),PlantNames.species(s),PlantNames.cultivar(c))
        quoted.matchEntire(text)?.let { m ->
            val w=m.groupValues[1].split(' ').filter(String::isNotEmpty)
            if(w.size in 1..4 && w.first()[0].isLetter()) return of(w.first(),w.drop(1).takeUnless { it.firstOrNull()=="sp." }
                ?.filterNot { it=="cf." || it=="aff." }?.joinToString(" "),m.groupValues[2])
        }
        val genus=d.genera.firstOrNull { it.key==nameKey(pieces[0]) }
        if(genus==null) {
            for(n in minOf(6,pieces.size) downTo 1) {
                val k=nameKey(pieces.take(n).joinToString(" "))
                val matches=everyday.flatMap { it.plants }.filter { e-> e.names.any { nameKey(it)==k } }.map { Triple(it.genus,it.species,it.cultivar) }.distinct()
                if(matches.size>1) return CompareName(name)
                matches.singleOrNull()?.let { return of(it.first,it.second,it.third) }
            }
            return CompareName(name)
        }
        fun longest(start: Int, candidates: List<NameEntry>): Pair<NameEntry,Int>? {
            for(n in minOf(6,pieces.size-start) downTo 1) {
                val k=nameKey(pieces.drop(start).take(n).joinToString(" "))
                candidates.firstOrNull { k.isNotEmpty() && it.key==k }?.let { return it to n }
            }
            return null
        }
        val species=longest(1,d.species(genus.genus).toList())
        val choices=d.cultivars(genus.genus).filter { species==null || it.species==null || it.species==species.first.species }.toList()
        val cultivar=longest(1+(species?.second?:0),choices)?.first
        val s=species?.first?.name?.species ?: cultivar?.let { c-> choices.filter { it.key==c.key }.map { it.name.species }.distinct().singleOrNull() }
        return of(species?.first?.name?.genus?:genus.name.genus,s,cultivar?.name?.cultivar)
    }
}

package app.stikling.core.compare

import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.names.*
import kotlinx.serialization.json.JsonPrimitive

/** Requests for the screen to present, not permission to open a link, write a record or send a message. */
sealed interface ComparePageState {
    data class Input(val text:String="",val errorKey:String?=null,val choice:ReadCompareList?=null):ComparePageState
    data class Loading(val address:String):ComparePageState
    data class Failed(val outcome:CompareLookup):ComparePageState
    data class Result(val list:TheirList,val fromPage:Boolean):ComparePageState
}
object ComparePage {
    fun submit(input:String,dictionary:PlantDictionary,everyday:List<EverydayNames>):ComparePageState {
        CompareInput.address(input)?.let { return ComparePageState.Loading(it) }
        val read=CompareInput.read(input,dictionary,everyday)
        return when(read.kind) {
            CompareInputKind.Empty->ComparePageState.Input(input,errorKey="ErrorEmpty")
            CompareInputKind.Plain->ComparePageState.Input(input,choice=read)
            else->ComparePageState.Result(read.choose(),false)
        }
    }
    fun choose(input:ComparePageState.Input,has:Boolean)=ComparePageState.Result(requireNotNull(input.choice).choose(has),false)
    /** A later navigation/disposal wins over a slow result from an earlier request. */
    fun accepted(state:ComparePageState,address:String,page:TheirList?,offline:Boolean,code:Int?,disposed:Boolean=false):ComparePageState {
        if(disposed || state !is ComparePageState.Loading || address!=state.address) return state
        return page?.let { ComparePageState.Result(it,true) } ?: ComparePageState.Failed(compareLookup(false,offline,code))
    }
}
enum class ReplyAction { Sheet, CopyFailed, OpenHttpsAfterCopy, ComposeMailAfterCopy }
fun replyAction(contact:String?,copied:Boolean):ReplyAction {
    val safe=CompareInput.contact(contact) ?: return ReplyAction.Sheet
    return when { !copied -> ReplyAction.CopyFailed; safe.startsWith("https://",true) -> ReplyAction.OpenHttpsAfterCopy; else -> ReplyAction.ComposeMailAfterCopy }
}
/** Use these resource keys with ComparePhrase; the system supplies strings, never formats using a second language. */
fun CompareLabel.show(w:ComparePhrase)=if(raw) key else w.get(key,null,values)
fun ComparedVerdict.show(w:ComparePhrase)=listOfNotNull(w.words(key),rating?.let { w.words("VerdictRatingOf",it.toString()) },reason).joinToString(" · ")
fun ComparedLeaf.show(w:ComparePhrase,localDate:(kotlinx.datetime.LocalDate)->String)=w.words("CompareLeafLine",localDate(on),w.words("Variegation"+rating))
fun ComparedMeasure.show(w:ComparePhrase,inches:Boolean,danish:Boolean,lengthUnit:String):String {
    val number=MeasurementForm.shown(length,JsonPrimitive(value),inches,danish)+(if(length)" "+lengthUnit else "")
    return when(kind){
        "Height","Width","RootLength" -> w.words("Phrase"+kind,number)
        "Leaves" -> w.get("PhraseLeaves",if(value=="1") 1 else 2,listOf(number))
        else -> w.words("PhraseOwn",ownName.orEmpty(),number)
    }
}
fun ComparedPair.totalLine(w:ComparePhrase)=buildList {
    add(w.quantity("PairCrosses",count))
    if(took>0) add(w.words("PairTook",took.toString()))
    for((key,n) in counts.positive()) add(w.words(key,n.toString()))
}.joinToString(" · ")


/** SeedAmounts.Describe: display at most two places; keep the exact original for singular/plural. */
fun SeedQuantity.show(w:ComparePhrase,danish:Boolean):String {
    val whole=value.substringBefore('.')
    val frac=value.substringAfter('.',"")
    val digits=(whole+frac.padEnd(3,'0').take(2)).toMutableList()
    if(frac.getOrElse(2){'0'}>='5') {
        var i=digits.lastIndex
        while(i>=0 && digits[i]=='9') {digits[i]='0';i--}
        if(i<0) digits.add(0,'1') else digits[i]=digits[i]+1
    }
    val raw=digits.joinToString("")
    val right=raw.takeLast(2).trimEnd('0')
    val number=raw.dropLast(2)+(if(right.isEmpty()) "" else (if(danish) "," else ".")+right)
    val unit=if(grams) w.words("AmountGrams",number) else w.get("AmountSeeds",if(value=="1") 1 else 2,listOf(number))
    return if(about) w.words("AmountAbout",unit) else unit
}

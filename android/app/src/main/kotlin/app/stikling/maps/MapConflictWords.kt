package app.stikling.maps

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.edits.EditUnit
import app.stikling.core.rooms.Furniture
import app.stikling.core.rooms.MapSide
import app.stikling.edits.EditWords
import kotlinx.serialization.json.*
import java.text.NumberFormat
import java.util.Locale

/** A field is named in both the conflict heading and its choices, even when two
 * fields happen to have identical numbers. Uses the same units as the editor. */
internal class MapConflictWords(
    private val res:Resources, private val who:String, private val feet:Boolean, private val language:String, private val changed:String
):EditWords {
    private val unit=res.getString(if(feet)R.string.map_unit_ft else R.string.map_unit_m)
    private fun title(name:String):String=when(name){
        "width"->res.getString(R.string.map_width,unit)
        "depth"->res.getString(R.string.map_depth,unit)
        "height"->res.getString(R.string.map_wall_height,unit)
        "raised"->res.getString(R.string.map_conflict_raised,unit)
        "kind"->res.getString(R.string.map_kind)
        "levels"->res.getString(R.string.map_levels)
        "wall"->res.getString(R.string.map_where)
        "x"->res.getString(R.string.map_conflict_horizontal)
        "y"->res.getString(R.string.map_conflict_vertical)
        "homeRow"->res.getString(R.string.map_conflict_row)
        "homeColumn"->res.getString(R.string.map_conflict_column)
        "homeTurn"->res.getString(R.string.map_turn)
        else -> res.getString(R.string.map_where)
    }
    private fun number(n:Double)=NumberFormat.getNumberInstance(Locale.forLanguageTag(language)).apply{
        maximumFractionDigits=2;isGroupingUsed=false
    }.format(n)
    private fun read(field:String,v:JsonElement?):String {
        val raw=(v as? JsonPrimitive)?.takeUnless{it==JsonNull} ?: return res.getString(R.string.map_conflict_unset)
        val n=raw.doubleOrNull
        return when(field){
            "wall"->(MapSide.entries.find{it.name.equals(raw.contentOrNull,true)}?:raw.intOrNull?.let{MapSide.entries.getOrNull(it)})?.let{res.getString(it.caption)}
            "kind"->(Furniture.entries.find{it.name.equals(raw.contentOrNull,true)}?:raw.intOrNull?.let{Furniture.entries.getOrNull(it)})?.let{res.getString(it.caption)}
            "homeRow","homeColumn"->n?.let{(it.toInt()+1).toString()}
            "homeTurn"->n?.let{(it.toInt()*90).toString()+"°"}
            "x","y"->n?.let{number(it*100)+"%"}
            "height","raised","width","depth"->n?.let{number(if(feet)it/.3048 else it)+" "+unit}
            "levels"->n?.let{it.toInt().toString()}
            else -> null
        } ?: res.getString(R.string.map_conflict_unknown,raw.content)
    }
    override fun heading(unit:EditUnit)=who+": "+unit.fields.joinToString(", ",transform=::title)
    override fun value(unit:EditUnit,values:JsonObject)=unit.fields.joinToString("\n"){title(it)+": "+read(it,values[it])}
    override fun reason(reason:Any)=changed
}

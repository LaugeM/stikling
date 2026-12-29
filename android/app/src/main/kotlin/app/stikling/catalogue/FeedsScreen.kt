package app.stikling.catalogue

import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.core.feeds.*
import app.stikling.core.stock.SupplyTakeoff
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

@Composable internal fun FeedsScreen(view:CollectionView,back:()->Unit,toProducts:()->Unit,
    backLabel: Int = R.string.more, shownId: String? = null) =
    CataloguePage(view,FeedCatalogue.Feed,back,{ ui -> FeedList(ui,toProducts) },{ ui ->
        when(ui.op) {
            "edit" -> {
                Header(stringResource(if(ui.source.isEmpty())R.string.feeds_feeds_add else R.string.feeds_feeds_edit))
                FormField(ui,"name",R.string.plant_form_name)
                RowsEditor(ui,ui.data.feeds!!.products,emptyList(),true)
                Action(R.string.feeds_products_link, !ui.saving, toProducts)
                FormField(ui,"notes",R.string.plant_page_notes)
                FormField(ui,"keepsMonths",R.string.feeds_feeds_keeps,true)
                SaveFeedForm(ui,ui.data.feeds.products)
            }
            "delete" -> DeleteEntry(ui)
            "measure" -> MeasureFeed(ui)
            "removeMix" -> RemoveCan(ui)
            "stock" -> StockSheet(ui)
        }
    }, backLabel = backLabel, shownId = shownId)

@Composable private fun FeedList(ui:GardenUi,toProducts:()->Unit) {
    val page=ui.data.feeds!!

    if(ui.editor) {
        CataloguePrimary(R.string.feeds_feeds_add_button, !ui.saving){ui.edit()}
        Action(R.string.feeds_products_link){toProducts()}
    }
    if(page.feeds.isEmpty()) {
        CatalogueEmpty(R.string.feeds_feeds_empty_title, R.string.feeds_feeds_empty_hint)
    }
    page.feeds.forEach { card -> key(card.feed.txt("id")) {
        val row=card.feed
        CatalogueCard(ui, row.txt("id")) {
            Header(row.txt("name"))
            val n=card.use.count
            var showPlants by rememberSaveable { mutableStateOf(false) }
            val usage=if(n==0) stringResource(R.string.feeds_feeds_not_given) else stringResource(R.string.feeds_feeds_given,
                plantCount(n),ui.day(card.use.lastUsed.toString()))
            if (n>0) Action(usage){showPlants=!showPlants} else Text(usage)
            if(showPlants) card.plants.forEach { plant ->
                if(plant.inCollection) Action(plant.displayName){ui.plant(plant.plant.txt("id"))} else Text(plant.displayName)
                val dates=plant.dates.joinToString(", ") {ui.day(it.toString())}
                Text(if(plant.more>0)stringResource(R.string.feeds_feeds_dates_more,dates,plant.more) else dates)
            }
            History(ui,row,card.cans,false)
            card.doses.forEach { DoseLine(it) }
            if(row.txt("notes").isNotBlank()) Text(row.txt("notes"))
            val measure = { ui.open("measure", row, volumeForm()) }
            if (!ui.editor && card === page.feeds.first())
                CataloguePrimary(R.string.feeds_feeds_mix_batch, true, measure)
            else Action(R.string.feeds_feeds_mix_batch, click = measure)
            EditDelete(ui,row,if(n>0) stringResource(R.string.feeds_feeds_delete_given,row.txt("name"),plantCount(n))
                else stringResource(R.string.feeds_feeds_delete_confirm,row.txt("name")))
        }
    }}
}

@Composable internal fun plantCount(n:Int)=androidx.compose.ui.res.pluralStringResource(R.plurals.ci_plants,n,n)
@Composable internal fun DoseLine(row:JsonObject) {
    val rate = FeedScreenRules.rate(row)
    val label = rate?.let {
        val quantity = doseText(it.amount, it.unit, it.singleDrop)
        quantity + " " + stringResource(R.string.feeds_dose_per) + " " + it.per + " " + unitName(displayWaterUnit(it.perUnit))
    }
    Text(listOfNotNull(row.txt("name"), label).joinToString(" · "))
}
@Composable private fun doseText(value: String, unit: String, one: Boolean): String =
    if (unit == "Drops") androidx.compose.ui.res.pluralStringResource(R.plurals.feeds_dose_drops, if (one) 1 else 2, value)
    else value + " " + unitName(displayDoseUnit(unit))

@Composable internal fun EditDelete(ui:GardenUi,row:JsonObject,warning:String) {
    if(ui.editor) {
        Action(R.string.rooms_edit){ui.edit(row)}
        Action(R.string.ci_delete){ui.open("delete",row,buildJsonObject { put("message",warning) })}
    }
}
@Composable internal fun DeleteEntry(ui:GardenUi) {
    val row=ui.source;val request=ui.request;val page=ui.owner.page
    Text(ui.draft.txt("message"))
    Action(R.string.ci_delete,!ui.saving) { ui.submit {
        commit(request) { feed.delete(page,unchanged(page.kind,row)) }
    }}
}
@Composable internal fun History(ui:GardenUi,source:JsonObject,items:List<JsonObject>,bottle:Boolean) {
    val last=items.firstOrNull() ?: return
    var show by rememberSaveable(source.txt("id")) { mutableStateOf(false) }
    val day=last.txt("mixedOn")
    Action(stringResource(if(bottle)R.string.feeds_recipes_bottle_mixed else R.string.feeds_can_last_mixed,ui.day(day))) { show=!show }
    val limit=FeedScreenRules.useBy(runCatching {LocalDate.parse(day)}.getOrNull(),source.txt("keepsMonths").toIntOrNull())
    if(limit!=null) Text(stringResource(if(limit<dayNow())R.string.feeds_throw_away_passed else R.string.feeds_throw_away_day,ui.day(limit.toString())))
    if(show) (if(bottle) items.take(1) else items).forEach { item ->
        Text(ui.day(item.txt("mixedOn"))+" · "+item.txt("litres")+" "+unitName("Litres"))
        if(ui.editor) Action(R.string.rooms_remove){ui.open("removeMix",item)}
    }
}
@Composable internal fun RemoveCan(ui:GardenUi) {
    val item=ui.source;val request=ui.request
    Header(stringResource(R.string.rooms_remove));Text(ui.day(item.txt("mixedOn")))
    Action(R.string.rooms_remove,!ui.saving){ ui.submit {
        removeShownMix(request, item, ui.owner.page == FeedCatalogue.TreatmentRecipe, ui.language)
    }}
}
@Composable internal fun SizeFields(ui:GardenUi,day:Boolean=true,label:Int=R.string.soil_mixes_batch_volume) {
    Field(stringResource(label),ui.draft.txt("volume"),true,!ui.saving) {ui.set("volume",JsonPrimitive(it))}
    Choice(stringResource(R.string.plant_page_water_unit),ui.draft.txt("unit"),FeedScreenRules.waterUnits,!ui.saving,{unitName(it)}){ui.set("unit",JsonPrimitive(it))}
    if(day && ui.editor) FormField(ui,"day",R.string.soil_mixes_batch_day)
}
@Composable internal fun MeasureFeed(ui:GardenUi) {
    val r=ui.source;val isRecipe=ui.owner.page==FeedCatalogue.TreatmentRecipe
    val current=if(isRecipe) ui.data.recipes?.recipes?.firstOrNull{ it.recipe.txt("id")==r.txt("id") }?.recipe
        else ui.data.feeds?.feeds?.firstOrNull{ it.feed.txt("id")==r.txt("id") }?.feed
    Header(r.txt("name"));AwakeWhileMixing()
    SizeFields(ui,day=false,label=if(isRecipe)R.string.feeds_recipes_bottle else R.string.plant_form_water)
    val v=volume(ui.draft)
    val doses=if(isRecipe)r.rows("ingredients") else ui.data.feeds?.feeds?.find{it.feed.txt("id")==r.txt("id")}?.doses.orEmpty()
    if(v!=null) {
        val n=JsonPrimitive(v)
        doses.forEach { row ->
            val amount = FeedScreenRules.measure(row,n,places=28)
            val qty = amount?.let { doseText(measuredNumber(it), FeedScreenRules.rate(row)?.unit.orEmpty(),
                it.toBigDecimal().compareTo(java.math.BigDecimal.ONE) == 0) }
            Text(listOfNotNull(row.txt("name"), qty).joinToString(" · "))
        }
        if (isRecipe) {
            val l = v.toBigDecimal()
            val ml = l < java.math.BigDecimal.ONE
            val water = measuredNumber((if (ml) l.movePointRight(3) else l).toPlainString()) + " " + unitName(if (ml) "Millilitres" else "Litres")
            Text(stringResource(R.string.feeds_recipes_fill_up, water))
        }
        if(!isRecipe) OrderHint(r,ui.data.feeds!!.products)
    }
    if(r.txt("method").isNotBlank()) Text(r.txt("method"))
    if(!ui.editor) return
    val request=ui.request
    Action(if(isRecipe) R.string.feeds_recipes_mixed_bottle else R.string.rooms_save,
        !ui.saving&&v!=null&&current==r) {
        val n=JsonPrimitive(requireNotNull(v));val mixed=dayNow()
        ui.submitForStock {
            saveCan(request, r, n, mixed, isRecipe)
        }
    }
}
@Composable internal fun StockSheet(ui:GardenUi) {
    Header(stringResource(R.string.feeds_takeoff_title));Text(stringResource(R.string.feeds_takeoff_intro))
    val rows=ui.draft.rows("lines");val src=ui.source;val request=ui.request
    Action(R.string.feeds_takeoff_skip,!ui.saving){ui.skip()}
    rows.forEachIndexed { index,row ->
        val enabled=row.txt("selected")=="true"
        val change={k:String,v:JsonElement->ui.set("lines",JsonArray(rows.toMutableList().apply { set(index,row.with(k,v)) }))}
        FilterChip(modifier=androidx.compose.ui.Modifier.heightIn(min=48.dp),enabled=!ui.saving,selected=enabled,onClick={change("selected",JsonPrimitive(!enabled))},label={Text(row.txt("name"))})
        if(row.txt("what")!=row.txt("name")) Text(row.txt("what"))
        Field(stringResource(R.string.feeds_takeoff_amount_for,row.txt("name"))+" "+unitName(row.txt("unit")),row.txt("amount"),true,
            enabled&&!ui.saving){change("amount",JsonPrimitive(it))}
        if(enabled && row.txt("amount").isEmpty()) Text(stringResource(R.string.feeds_takeoff_not_worked_out))
    }
    val chosen=rows.filter{it.txt("selected")=="true"}
    val valid=chosen.all { runCatching { numeric(it.txt("amount")) }.getOrNull()?.let { n->n==JsonNull || n.jsonPrimitive.content.toBigDecimal().signum()>=0 }==true }
    Action(R.string.feeds_takeoff_confirm,!ui.saving&&valid){
        ui.submit {
            acceptStock(request, src, chosen)
        }
    }
}

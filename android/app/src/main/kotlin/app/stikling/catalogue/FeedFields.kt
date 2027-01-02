package app.stikling.catalogue

import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.feeds.*
import app.stikling.core.sync.guid
import kotlinx.serialization.json.*

internal fun GardenUi.edit(src:JsonObject=emptyForm, shownDoses: List<JsonObject>? = null) =
    open("edit",src,draftFor(owner.page,src,shownDoses))

@Composable internal fun unitName(wire:String):String = when(wire) {
    "Millilitres" -> stringResource(R.string.supplies_stock_unit_short_millilitres)
    "Litres" -> stringResource(R.string.supplies_stock_unit_short_litres)
    "Grams" -> stringResource(R.string.plant_page_grams)
    "Drops" -> stringResource(R.string.plant_page_drops)
    "Kilograms" -> "kg"
    else -> wire
}
@Composable internal fun Choice(label:String,current:String,choices:List<String>,enabled:Boolean,
                               name:@Composable (String)->String,select:(String)->Unit) {
    Text(label)
    Wrap {
        choices.forEach { option ->
            FilterChip(selected=current==option,onClick={select(option)},enabled=enabled,
                label={Text(name(option))},modifier=androidx.compose.ui.Modifier.heightInTouch())
        }
    }
}
private fun androidx.compose.ui.Modifier.heightInTouch() = this.heightIn(min=48.dp)

@Composable internal fun DoseFields(row: JsonObject, amountKey: String, enabled: Boolean, pickDoseUnit: Boolean = true,
                                    doseUnitLabel: Int = R.string.feeds_dose_unit_label, changed: (JsonObject) -> Unit) {
    val language = stringResource(R.string.today_language)
    val unit = displayDoseUnit(row.txt("unit"))
    Field(stringResource(R.string.feeds_dose_placeholder),row.numberField(amountKey,language),true,enabled) { changed(row.with(amountKey,JsonPrimitive(it))) }
    if (pickDoseUnit) {
        Choice(stringResource(doseUnitLabel),unit,FeedScreenRules.doseUnits,enabled,{unitName(it)}) {
            changed(row.with("unit",JsonPrimitive(it))) }
    } else {
        // A feed keeps the unit copied from the product. A later change of the product must
        // not reinterpret an existing dose, but the amount of water is still editable.
        Text(unitName(unit))
    }
    Field(stringResource(R.string.feeds_dose_for_water_default),row.numberField("per",language),true,enabled) { changed(row.with("per",JsonPrimitive(it))) }
    Choice(stringResource(R.string.plant_form_water),displayWaterUnit(row.txt("perUnit")),FeedScreenRules.waterUnits,enabled,{unitName(it)}) {
        changed(row.with("perUnit",JsonPrimitive(it))) }
}
@Composable internal fun RowsEditor(ui:GardenUi, products:List<JsonObject>,suggestions:List<String>,isFeed:Boolean) {
    val k=if(isFeed) "products" else "ingredients"
    val rows=ui.draft.rows(k)
    fun put(a: List<JsonObject>, oldPositions: List<Int?> = a.indices.map { it.takeIf(rows.indices::contains) }) {
        ui.set(if (isFeed) ui.draft.with(k, JsonArray(a)) else withIngredientRows(ui.draft, ui.source, a, oldPositions))
    }
    fun moved(index: Int, by: Int) = rows.indices.toMutableList().apply { add(index + by, removeAt(index)) }
    val productNames = remember(products) {
        products.associate { guid(it.txt("id")) to it.txt("name") }
    }
    rows.forEachIndexed { index,row ->
        val savedName = row.txt("name")
        val position = stringResource(R.string.feeds_recipes_ingredient_n,index+1)
        val title = if (isFeed) SoilMixPageRules.ingredientName(productNames[guid(row.txt("productId"))],
            SoilMixPageRules.ingredientName(savedName,position)) else position
        Header(title)
        val change={ v:JsonObject -> put(rows.toMutableList().apply { set(index,v) }) }
        if(!isFeed) Field(stringResource(R.string.plant_form_name),row.txt("name"),enabled=!ui.saving) { change(row.with("name",JsonPrimitive(it))) }
        DoseFields(row,"amount",!ui.saving,pickDoseUnit = !isFeed,changed = change)
        val rowName = if (isFeed) title else SoilMixPageRules.ingredientName(savedName,title)
        Wrap {
            Action(stringResource(R.string.soil_mixes_mixes_move_up,rowName),!ui.saving && index>0){ put(FeedScreenRules.move(rows,index,-1), moved(index,-1)) }
            Action(stringResource(R.string.soil_mixes_mixes_move_down,rowName),!ui.saving && index<rows.lastIndex){ put(FeedScreenRules.move(rows,index,1), moved(index,1)) }
            RemoveAction(rowName,enabled = !ui.saving) { put(rows.toMutableList().apply {removeAt(index)}, rows.indices.filterNot { it == index }) }
        }
    }
    if(isFeed) {
        Text(stringResource(R.string.feeds_feeds_products_to_add))
        Wrap { FeedScreenRules.productChoices(products,ui.draft).forEach { p -> Action(p.txt("name"),!ui.saving){ put(rows+FeedScreenRules.newDose(p)) } } }
        if(products.isEmpty()) Text(stringResource(R.string.feeds_feeds_add_products_first))
        OrderHint(ui.draft,products)
    } else {
        Text(stringResource(R.string.feeds_recipes_ingredients_to_add))
        Wrap {
            FeedScreenRules.ingredientChoices(suggestions,ui.draft).forEach { n -> Action(n,!ui.saving) { put(rows+FeedScreenRules.newIngredient(n)) } }
            Action(R.string.soil_mixes_mixes_something_else,!ui.saving) { put(rows+FeedScreenRules.newIngredient(null)) }
        }
    }
}
@Composable internal fun OrderHint(form:JsonObject,products:List<JsonObject>) {
    when(FeedScreenRules.orderNote(form,products)) {
        FeedOrderNote.SilicaFirst->Text(stringResource(R.string.feeds_feed_order_silica))
        FeedOrderNote.PhLast->Text(stringResource(R.string.feeds_feed_order_ph))
        null->Unit
    }
}
internal fun nutrientsOf(draft:JsonObject,src:JsonObject):FeedNutrients {
    val base=FeedScreenRules.productNutrients(src)
    return (draft["_nutrients"] as? JsonObject)?.let { custom ->
        FeedNutrients(custom.keys.toList(),custom.mapValues { it.value.jsonPrimitive.content },base.existingNumbers)
    } ?: base
}
internal fun fromNutrients(n:FeedNutrients)=buildJsonObject { n.listed.forEach { put(it,n.text[it].orEmpty()) } }

internal fun validationMessage(key: String) = when(key.substringBefore(':')) {
        "FeedNeedsName"->R.string.feeds_feed_needs_name
        "FeedNeedsProduct"->R.string.feeds_feed_needs_product
        "FeedProductNeedsName"->R.string.feeds_feed_product_needs_name
        "ProductNeedsName"->R.string.feeds_product_needs_name
        "RecipeNeedsName"->R.string.feeds_recipe_needs_name
        "DoseNegative"->R.string.feeds_dose_negative
        "NoWater"->R.string.feeds_no_water
        "KeepsMonthsRange"->R.string.feeds_keeps_months_range
        "NutrientOnce"->R.string.feeds_nutrient_once
        "NutrientRange"->R.string.feeds_nutrient_range
        "IngredientNeedsName"->R.string.feeds_ingredient_needs_name
        "IngredientAmountBelowZero"->R.string.feeds_ingredient_amount_below_zero
        "IngredientPerAboveZero"->R.string.feeds_ingredient_per_above_zero
        "DaysBeforeEatingRange"->R.string.problems_days_before_eating_range
        "ProductNumberError"->R.string.feeds_product_number_error
        else ->R.string.measure_not_a_number
    }
@Composable internal fun Validation(key:String) {
    val res=validationMessage(key)
    Feedback(if(res==R.string.feeds_product_number_error || res==R.string.measure_not_a_number)
        stringResource(res,key.substringAfter(':',stringResource(R.string.crosses_seeds_crosses_lot_amount)))
        else stringResource(res))
}

@Composable private fun BadNumberMessage(bad:BadNumber) {
    val whole=bad.key=="keepsMonths" || bad.key=="daysBeforeEating"
    val label=when(bad.key) {
        "keepsMonths"->R.string.feeds_feeds_keeps
        "daysBeforeEating"->R.string.problems_treat_days_before_eating
        "per"->R.string.feeds_dose_for_water_default
        else->R.string.feeds_dose_placeholder
    }
    Feedback(stringResource(if(whole)R.string.measure_not_a_whole_number else R.string.measure_not_a_number,stringResource(label)))
}

@Composable internal fun SaveFeedForm(ui:GardenUi,products:List<JsonObject>) {
    val page=ui.owner.page;val request=ui.request;val src=ui.source
    val nu=if(page==FeedCatalogue.Product) nutrientsOf(ui.draft,src) else null
    val checked=checkNumbers(page,JsonObject(ui.draft.filterKeys { it!="_nutrients" && it!="_origins" }))
    val errors=runCatching { FeedScreenRules.errors(page,checked.fields,nu,products) }.getOrElse { listOf("InvalidNumber") }
    if(ui.draft!=ui.start) {
        // The rows share their field labels, so the same message is only shown once
        checked.bad.distinctBy { it.key }.forEach { BadNumberMessage(it) }
        errors.forEach { Validation(it) }
    }
    val label = if (src.isNotEmpty()) R.string.feeds_save_changes else when (page) {
        FeedCatalogue.Feed -> R.string.feeds_feeds_submit_add
        FeedCatalogue.Product -> R.string.feeds_product_submit_add
        else -> R.string.feeds_recipes_add_button
    }
    EditSave(ui,label,enabled=!ui.saving&&checked.bad.isEmpty()&&errors.isEmpty()) { answers ->
        val wanted=checked.fields
        ui.submit {
            commit(request) {
                val currentProducts = if (page == FeedCatalogue.Feed) list("products") else emptyList()
                val origins = if (page == FeedCatalogue.TreatmentRecipe) {
                    val tracked = ingredientOrigins(ui.draft, src)
                    tracked?.let { CatalogueFormEdits.retainedIngredientPositions(wanted).map(it::getOrNull) }
                } else null
                saveForm(page, src, answers, ingredientOrigins = origins) { prior ->
                    when(page) {
                        FeedCatalogue.Feed -> feed.saveFeed(wanted,prior,currentProducts)
                        FeedCatalogue.Product -> feed.saveProduct(wanted,requireNotNull(nu),prior)
                        FeedCatalogue.TreatmentRecipe -> feed.saveRecipe(wanted,prior)
                        else -> error("Not a feed form")
                    }
                }
            }
        }
    }
}

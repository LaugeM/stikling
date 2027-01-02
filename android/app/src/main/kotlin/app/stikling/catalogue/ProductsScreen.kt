package app.stikling.catalogue

import app.stikling.LocalMenuLabel
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.plantform.TextBox
import app.stikling.core.feeds.*
import app.stikling.core.stock.StockWrites
import kotlinx.serialization.json.*

@Composable internal fun ProductsScreen(view: CollectionView, backLabel: Int = LocalMenuLabel.current, shownId: String? = null, back: () -> Unit) =
    CataloguePage(view,FeedCatalogue.Product,back,{ui ->

        CataloguePrimary(R.string.feeds_product_add_button, !ui.saving){ui.edit()}
        if(ui.data.products.isEmpty()) {
            CatalogueEmpty(R.string.feeds_products_empty_title, R.string.feeds_products_empty_hint)
        }
        ui.data.products.forEach { card -> key(card.product.txt("id")) {
            val p=card.product;val f=FeedScreenRules.initial(FeedCatalogue.Product,p);val n=card.use.count
            CatalogueCard(ui, p.txt("id")) {
                Header(p.txt("name"))
                if(card.level!=FeedSupplyLevel.Have) Text(stringResource(if(card.level==FeedSupplyLevel.Low)R.string.feeds_level_low else R.string.feeds_level_out))
                val used=if(n==0) stringResource(R.string.feeds_product_not_logged) else stringResource(R.string.feeds_product_used,
                    plantCount(n),ui.day(card.use.lastUsed.toString()))
                Text(kindText(f.txt("kind"))+" · "+used)
                FeedScreenRules.nutrientLabel(f)?.let {Text(localDecimal(it))}
                if(f.txt("defaultDose").isEmpty()) Text(stringResource(R.string.feeds_product_no_usual_dose))
                else DoseLine(FeedScreenRules.newDose(p), showName = false)
                if(f.txt("notes").isNotBlank()) Text(f.txt("notes"))
                val warning=if(n>0)stringResource(R.string.feeds_product_delete_logged,p.txt("name"),plantCount(n))
                    else stringResource(R.string.feeds_product_delete_confirm,p.txt("name"))
                Wrap {
                    if(card.level==FeedSupplyLevel.Have) Action(R.string.feeds_product_running_low){ui.open("low",p)}
                    EditDelete(ui,p,warning)
                }
            }
        }}
    },{ui -> when(ui.op) {
        "edit"->ProductForm(ui)
        "delete"->DeleteEntry(ui)
        "low"->{
            val row=ui.source;val request=ui.request
            Header(row.txt("name"))
            FormButtons { Action(R.string.feeds_product_running_low,!ui.saving) { ui.submit {
                commit(request,"supplyEntries") {
                    val product=unchanged("products",row)
                    val state=load(FeedCatalogue.Product,ui.language,FeedScreenLabels(emptyList(),"",""),emptyList())
                        .products.firstOrNull{ it.product.txt("id").equals(product.key.id,true) }?.level ?: throw GardenGone()
                    if(state==FeedSupplyLevel.Out) throw GardenChanged()
                    if(state==FeedSupplyLevel.Low) return@commit emptyList()
                    val supply=find("supplies",StockWrites.productSupplyId(product.key.id))
                    feed.runningLow(product,supply)
                }
            }} }
        }
    }}, backLabel = backLabel, shownId = shownId)

@Composable private fun kindText(s:String):String=when(s) {
    "Fertiliser"->stringResource(R.string.feeds_product_fertiliser)
    "Stimulant"->stringResource(R.string.feeds_product_stimulant)
    "Silica"->stringResource(R.string.feeds_product_silica)
    "CalMag"->stringResource(R.string.feeds_product_cal_mag)
    "Ph"->stringResource(R.string.feeds_product_ph)
    "Other"->stringResource(R.string.plant_page_feed_other)
    else->s
}
@Composable private fun nutrientText(s:String):String {
    val r=when(s) {
        "Nitrogen"->R.string.feeds_nutrient_nitrogen;"Phosphorus"->R.string.feeds_nutrient_phosphorus;"Potassium"->R.string.feeds_nutrient_potassium
        "Calcium"->R.string.feeds_nutrient_calcium;"Magnesium"->R.string.feeds_nutrient_magnesium;"Sulphur"->R.string.feeds_nutrient_sulphur
        "Silicon"->R.string.feeds_nutrient_silicon;"Iron"->R.string.feeds_nutrient_iron;"Manganese"->R.string.feeds_nutrient_manganese
        "Zinc"->R.string.feeds_nutrient_zinc;"Boron"->R.string.feeds_nutrient_boron;"Copper"->R.string.feeds_nutrient_copper
        "Molybdenum"->R.string.feeds_nutrient_molybdenum;else->return s
    }
    return stringResource(r)
}
@Composable private fun ProductForm(ui:GardenUi) {
    Header(stringResource(if(ui.source.isEmpty()) R.string.feeds_product_add else R.string.feeds_product_edit))
    TextBox(ui.draft.txt("name"), { ui.set("name", JsonPrimitive(it)) }, stringResource(R.string.plant_form_name),
        example = stringResource(R.string.feeds_product_name_placeholder), correct = false, enabled = !ui.saving)
    val kind=ui.draft.txt("kind")
    Choice(stringResource(R.string.feeds_what_it_is),kind,FeedScreenRules.productKinds,!ui.saving,{kindText(it)}){ui.set("kind",JsonPrimitive(it))}
    Text(stringResource(R.string.feeds_product_kind_hint))
    Header(stringResource(R.string.feeds_product_usual_dose));Text(stringResource(R.string.feeds_product_dose_hint))
    DoseFields(ui.draft,"defaultDose",!ui.saving,doseUnitLabel = R.string.feeds_product_measured_in,changed = ui::set)
    Header(stringResource(R.string.feeds_whats_in_it));Text(stringResource(R.string.feeds_product_label_hint))
    val nu=nutrientsOf(ui.draft,ui.source)
    val update={v:FeedNutrients->ui.set("_nutrients",fromNutrients(v))}
    if(FeedScreenRules.showNpk(kind)) FeedScreenRules.npk.forEach { name ->
        Field(nutrientText(name)+" (%)",localDecimal(nu.text[name].orEmpty()),true,!ui.saving){ update(nu.setNpk(name,it)) }
    }
    FeedScreenRules.nutrientRows(kind,nu.listed).forEach { name ->
        Field(nutrientText(name)+" (%)",localDecimal(nu.text[name].orEmpty()),true,!ui.saving){ update(nu.copy(text=nu.text+(name to it))) }
        RemoveAction(nutrientText(name),enabled = !ui.saving){update(nu.remove(name))}
    }
    var adding by rememberSaveable(ui.owner.active.space.id, ui.request) { mutableStateOf(false) }
    val addable = FeedScreenRules.addableNutrients(kind,nu.listed)
    if (addable.isNotEmpty()) {
        if (adding) {
            Header(stringResource(R.string.feeds_product_nutrients_to_add))
            Wrap { addable.forEach { name -> Action(nutrientText(name), !ui.saving) { update(nu.add(name)); adding = false } } }
        } else Action(R.string.feeds_product_add_nutrient, !ui.saving) { adding = true }
    }
    FormField(ui,"notes",R.string.plant_page_notes)
    SaveFeedForm(ui,emptyList())
}

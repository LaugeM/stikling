package app.stikling.catalogue

import app.stikling.LocalMenuLabel
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.core.guides.CareGuide
import app.stikling.guides.CareGuideLink
import app.stikling.core.feeds.*
import app.stikling.core.storage.isLiveForLinks
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

@Composable internal fun SoilScreen(view:CollectionView,back:()->Unit, backLabel: Int = LocalMenuLabel.current, shownId: String? = null) = CataloguePage(view,FeedCatalogue.SoilMix,back,{ui ->
    val data=ui.data.soil!!

    val from = stringResource(R.string.soil_mixes_mixes_title)
    if (data.mixes.isNotEmpty()) CareGuideLink(CareGuide.Mixing, from)
    CataloguePrimary(R.string.soil_mixes_mixes_add_button, !ui.saving){ui.open("edit",emptyForm,emptyForm)}
    if (data.mixes.isEmpty()) CatalogueEmpty(R.string.soil_mixes_mixes_empty_title, R.string.soil_mixes_mixes_empty_hint) {
        CareGuideLink(CareGuide.Mixing, from)
    }
    val groups = remember(data.mixes) { data.mixes.groupBy { it.mix.retiredOn != null } }
    groups.forEach { (retired, mixes) ->
        Header(stringResource(if (retired) R.string.soil_mixes_mixes_no_longer_mixed else R.string.soil_mixes_mixes_your))
        mixes.forEach { use -> key(use.record.key.id) { CatalogueCard(ui, use.record.key.id) { SoilCard(ui,use) } } }
    }
},{ui -> when(ui.op) {
    "edit"->SoilEditor(ui)
    "delete"->DeleteEntry(ui)
    "soilMeasure","newBatch","topUp"->SoilMeasure(ui)
    "links"->SoilLinks(ui)
    "stock"->StockSheet(ui)
    "retire","used","removeBatch","removeSoilMixing"->SoilConfirm(ui)
}}, backLabel = backLabel, shownId = shownId)
@Composable private fun soilVolume(litres:String)=SoilMixPageRules.volumeLabel(litres,stringResource(R.string.today_language))

@Composable private fun SoilCard(ui:GardenUi,use:SoilUse) {
    val r=use.record.data;val mix=use.mix
    Header(mix.name.orEmpty());Text(mix.recipe(ui.language))
    mix.notes?.takeIf{it.isNotBlank()}?.let{Text(it)}
    if(mix.retiredOn!=null) Text(stringResource(R.string.soil_mixes_mixes_last_mixed, ui.day(mix.retiredOn.toString())))
    var plants by rememberSaveable { mutableStateOf(false) }
    if(use.plantCount>0){
        Action(stringResource(R.string.soil_mixes_plant_count_in_use,plantCount(use.plantCount))){plants=!plants}
        if(plants) {
            if(use.plants.isEmpty()) Text(stringResource(R.string.soil_mixes_mixes_none_in_collection))
            use.plants.forEach{plant->Action(plant.name){ui.plant(plant.id)}}
        }
    } else Text(stringResource(R.string.soil_mixes_mixes_no_plants_in_it))
    val page=ui.data.soil!!
    Wrap {
        if(mix.canMeasure) Action(R.string.soil_mixes_mixes_measure_out){ui.open("soilMeasure",r,volumeForm())}
        Action(R.string.soil_mixes_link_action) { ui.open("links",r,buildJsonObject {
            put("links",JsonArray(page.links(mix).map { it?.let(::JsonPrimitive)?:JsonNull }))
        }) }
        Action(R.string.soil_mixes_batch_mix){ui.open("newBatch",r,volumeForm())}
    }
    if(use.batches.isNotEmpty()) Header(stringResource(R.string.soil_mixes_batches_heading))
    use.batches.forEach { b -> key(b.record.key.id) {
        var open by rememberSaveable { mutableStateOf(false) }
        val record=b.record.data;val d=ui.day(b.day.toString())
        Action(d+" · "+soilVolume(b.litres)){open=!open}
        if(b.usedUp) Text(stringResource(R.string.soil_mixes_batch_used_up_tag))
        if(open) {
            b.mixings.forEach { line ->
                Text(ui.day(line.day.toString())+" · "+soilVolume(line.litres))
                RemoveAction(ui.day(line.day.toString()),dated = true){ui.open("removeSoilMixing",line.record.data)}
            }
            val prompt=stringResource(R.string.soil_mixes_batch_delete_confirm,d)
            Wrap {
                Action(R.string.soil_mixes_batch_top_up){ui.open("topUp",r,volumeForm().with("batch",record))}
                Action(if(b.usedUp)R.string.soil_mixes_batch_use_again else R.string.soil_mixes_batch_mark_used_up){
                    ui.open("used",record,buildJsonObject{put("used",!b.usedUp)})}
                Action(R.string.ci_delete){ui.open("removeBatch",record,buildJsonObject { put("message",prompt) },
                    shownMixings=JsonArray(b.mixings.map { it.record.data }))}
            }
        }
    }}
    val warning=when(SoilMixPageRules.warning(use.plantCount,use.cuttings)) {
        SoilWarning.None->stringResource(R.string.soil_mixes_mixes_delete_confirm,mix.name.orEmpty())
        SoilWarning.Plants->pluralStringResource(R.plurals.soil_mixes_mixes_delete_in_use,use.plantCount,use.plantCount)
        SoilWarning.PlantsAndCuttings->pluralStringResource(R.plurals.soil_mixes_mixes_delete_in_use_with_cuttings,use.affected,use.affected)
    }
    val action=if(mix.retiredOn==null)R.string.soil_mixes_mixes_no_longer_mixing else R.string.soil_mixes_mixes_mixing_again
    val label=stringResource(action)
    Wrap {
        EditDelete(ui,r,warning)
        Action(label){ui.open("retire",r,buildJsonObject {put("message",label)})}
    }
}

@Composable private fun SoilEditor(ui:GardenUi) {
    val page=ui.data.soil!!;val source=ui.source
    val item=page.mixes.find { it.record.key.id.equals(source.txt("id"),true) }
    val shape=ui.draft
    Header(stringResource(if(source.isEmpty())R.string.soil_mixes_mixes_add else R.string.soil_mixes_mixes_edit))
    if(item!=null&&item.affected>0) Text(pluralStringResource(if(item.cuttings>0)R.plurals.soil_mixes_mixes_edit_warning_with_cuttings
        else R.plurals.soil_mixes_mixes_edit_warning,item.affected,item.affected))
    FormField(ui,"name",R.string.plant_form_name)
    Choice(stringResource(R.string.soil_mixes_mixes_how_counted),shape.txt("unit").ifEmpty{"None"},SoilMixPageRules.units,!ui.saving,
        { s -> stringResource(when(s){"Parts"->R.string.soil_mixes_mix_parts;"Percent"->R.string.soil_mixes_mix_percent;else->R.string.soil_mixes_mix_no_amounts}) }
    ){ui.set("unit",JsonPrimitive(it))}
    Text(stringResource(R.string.soil_mixes_mixes_first_is_most))
    val rows=shape.rows("ingredients")
    rows.forEachIndexed { index,row ->
        val title=stringResource(R.string.soil_mixes_mixes_ingredient_n,index+1)
        val change={v:JsonObject -> ui.set(SoilMixPageRules.editRows(shape,rows.toMutableList().apply { set(index,v) })) }
        Field(title,row.txt("name"),enabled=!ui.saving){change(row.with("name",JsonPrimitive(it)))}
        if(shape.txt("unit").ifEmpty{"None"}!="None")
            Field(stringResource(R.string.soil_mixes_mixes_how_much,row.txt("name").ifEmpty{title}),row.numberField("amount",ui.language),true,!ui.saving){change(row.with("amount",JsonPrimitive(it)))}
        val rowName=SoilMixPageRules.ingredientName(row.txt("name"),title)
        Wrap {
            Action(stringResource(R.string.soil_mixes_mixes_move_up,rowName),!ui.saving&&index>0){ui.set(SoilMixPageRules.move(shape,index,-1))}
            Action(stringResource(R.string.soil_mixes_mixes_move_down,rowName),!ui.saving&&index<rows.lastIndex){ui.set(SoilMixPageRules.move(shape,index,1))}
            RemoveAction(rowName,enabled = !ui.saving){ui.set(SoilMixPageRules.remove(shape,index))}
        }
    }
    Text(stringResource(R.string.soil_mixes_mixes_ingredients_to_add))
    Wrap {
        page.suggestions.forEach {name->Action(name,!ui.saving){ui.set(SoilMixPageRules.add(shape,name))}}
        Action(R.string.soil_mixes_mixes_something_else,!ui.saving){ui.set(SoilMixPageRules.add(shape,null))}
    }
    FormField(ui,"notes",R.string.plant_page_notes)
    val checked=checkNumbers(FeedCatalogue.SoilMix,shape)
    val normalized=checked.fields.takeIf { checked.bad.isEmpty() }
    val mix=runCatching { SoilMixDraft(checked.fields) }.getOrNull()
    val errors=mix?.let { SoilMixPageRules.problems(it) }
    if(shape!=ui.start) {
        checked.bad.forEach { bad ->
            val row=checked.fields.rows("ingredients")[requireNotNull(bad.row)]
            val name=row.txt("name").ifEmpty{stringResource(R.string.soil_mixes_mixes_ingredient_n,bad.row+1)}
            Feedback(stringResource(R.string.measure_not_a_number,stringResource(R.string.soil_mixes_mixes_how_much,name)))
        }
        if(errors==null) Validation("InvalidNumber") else errors.forEach { err -> Feedback(stringResource(when(err){
            SoilFormProblem.NeedsName->R.string.soil_mixes_mix_needs_name;SoilFormProblem.NeedsIngredient->R.string.soil_mixes_mix_needs_ingredient
            SoilFormProblem.NegativeAmount->R.string.soil_mixes_mix_amount_negative
        }))}
    }
    if(mix!=null && checked.bad.isEmpty() && !mix.percentAddsUp) Text(stringResource(R.string.soil_mixes_percent_total,localDecimal(mix.total)))
    val request=ui.request;val enabled=checked.bad.isEmpty()&&errors?.isEmpty()==true&&!ui.saving
    val copy=item?.showCopy==true
    if(copy) Text(pluralStringResource(R.plurals.soil_mixes_mixes_copy_hint,item.affected,item.affected))
    val label=if(source.isEmpty())R.string.soil_mixes_mixes_submit_add else R.string.feeds_save_changes
    EditSave(ui,label,enabled,more={
        if(copy) Action(R.string.soil_mixes_mixes_save_as_new,enabled) {
            val month=java.time.LocalDate.parse(dayNow().toString()).format(DateTimeFormatter.ofPattern("MMM yyyy",Locale.forLanguageTag(ui.language)))
            val wanted=requireNotNull(normalized)
            ui.submit { saveSoilCopy(request,source,wanted,month) }
        }
    }){ answers ->
        val wanted=requireNotNull(normalized)
        ui.submit {
            commit(request) {
                saveForm(FeedCatalogue.SoilMix,source,answers) { prior -> soil.save(wanted,prior) }
            }
        }
    }
}
@Composable private fun SoilMeasure(ui:GardenUi) {
    val src = ui.source
    val measuring = ui.op == "soilMeasure"
    // A calculation follows the live card, while a form that writes must keep its opening snapshot.
    val mix = if (measuring) {
        val page = requireNotNull(ui.data.soil)
        val id = src.txt("id")
        remember(page, id) { page.measureRecipe(id) }
    } else remember(src) { SoilMixDraft(src) }
    if (measuring && ui.model.readFailed(ui.owner)) {
        Feedback(stringResource(R.string.problems_app_read_failed))
        FormButtons { Action(R.string.plants_retry, click = ui.retryRead) }
        return
    }
    if (mix == null) {
        Feedback(stringResource(R.string.garden_measure_gone))
        FormButtons { Action(R.string.garden_measure_choose_another, !ui.saving) { ui.skip() } }
        return
    }
    Header(mix.name.orEmpty())
    if (ui.op == "newBatch") AwakeWhileMixing()
    SizeFields(ui, day = !measuring)
    val v = volume(ui.draft)
    if (v != null) mix.measuredBatch(v)?.forEach { part ->
        Text(part.name + " · " + soilVolume(part.litres))
    }
    if (measuring) { FormButtons(); return }
    val date=runCatching {LocalDate.parse(ui.draft.txt("day"))}.getOrNull()
    val batch=ui.draft["batch"] as? JsonObject
    val r=ui.request
    FormButtons {
        Action(if(batch==null)R.string.soil_mixes_batch_save else R.string.soil_mixes_batch_top_up_save,
            date!=null&&SoilMixPageRules.canSaveBatch(ui.saving,v,date,dayNow())) {
            val n=requireNotNull(v);val d=requireNotNull(date)
            ui.submitWithResult { GardenSave(nextSheet=saveSoilMixing(r,src,batch,JsonPrimitive(n),d,ui.language,ui.form.hasStableStockRequest())) }
        }
    }
}

@Composable private fun SoilLinks(ui:GardenUi) {
    val page=ui.data.soil!!;val mix=SoilMixDraft(ui.source)
    Header(stringResource(R.string.soil_mixes_link_action));Text(stringResource(R.string.soil_mixes_link_hint))
    if(page.supplies.isEmpty())Text(stringResource(R.string.soil_mixes_link_no_supplies))
    val links=ui.draft.getValue("links").jsonArray.map{it.jsonPrimitive.contentOrNull}
    mix.ingredients.forEachIndexed { i,row ->
        Choice(row.name.orEmpty(),links[i].orEmpty(),listOf("")+page.supplies.map{it.id},!ui.saving,{ id ->
            if(id.isEmpty())stringResource(R.string.soil_mixes_link_none) else page.supplies.first {it.id==id}.name.orEmpty()
        }) { id -> ui.set("links",JsonArray(links.toMutableList().apply {set(i,id.ifEmpty{null})}.map{it?.let(::JsonPrimitive)?:JsonNull})) }
    }
    val r=ui.request;val src=ui.source
    EditSave(ui,R.string.soil_mixes_link_save,!ui.saving){answers -> ui.submit {
        commit(r) {
            links.filterNotNull().distinct().forEach { live("supplies",it) }
            saveForm(FeedCatalogue.SoilMix,src,answers,tidy=false) { row -> soil.saveLinks(requireNotNull(row),links) }
        }
    }}
}
@Composable private fun SoilConfirm(ui:GardenUi) {
    val op=ui.op;val r=ui.request;val src=ui.source
    val used=ui.draft.txt("used")=="true"
    val button=when(op){
        "used"->if(used)R.string.soil_mixes_batch_mark_used_up else R.string.soil_mixes_batch_use_again
        "retire"->R.string.rooms_save
        else->R.string.ci_delete
    }
    Header(ui.draft.txt("message").ifEmpty{src.txt("name").ifEmpty{ui.day(src.txt("mixedOn"))}})
    FormButtons {
        Action(button,!ui.saving){ui.submit {
            if (op == "removeBatch") {
                val shown = (ui.form?.get("shownMixings") as? JsonArray)?.map { it.jsonObject }
                removeShownBatch(r,src,shown)
            } else commit(r) {
                when(op){
                    "used"->listOfNotNull(soil.batch.setUsedUp(unchanged("soilBatches",src),used))
                    "retire"->{
                        // The button acts on the state it showed. A newer decision stands, as on the web.
                        val row=find("soilMixes",src.txt("id"))
                        if (row==null || !row.isLiveForLinks() ||
                            row.data.value("retiredOn") != src.value("retiredOn")) emptyList()
                        else listOf(soil.toggleRetired(row,dayNow()))
                    }
                    else->{val m=unchanged("batchMixings",src);soil.batch.deleteMixing(m.key.id,m,list("supplyEntries"))}
                }
            }
        }}
    }
}

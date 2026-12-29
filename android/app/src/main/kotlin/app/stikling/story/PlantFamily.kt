package app.stikling.story

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.*
import app.stikling.R
import app.stikling.problems.BackButton
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import app.stikling.core.plants.*
import app.stikling.plants.LocalPhoto

/** The menu host supplies navigation callbacks. No family action writes directly to a collection. */
internal data class FamilyLinks(
    val back: () -> Unit, val family: (String) -> Unit, val plant: (String) -> Unit,
    val batch: (String) -> Unit, val cross: ((String) -> Unit)?, val startPropagation: (String)->Unit,
    val setOrigin: (String)->Unit,
    val relatedFamily: ((plantId: String, previousPlantName: String) -> Unit)? = null,
)

@Composable
internal fun PlantFamily(
    collection: CollectionView, plantId: String, links: FamilyLinks,
    // Optional when another family's page, rather than the plant itself, opened this one.
    backLabel: String? = null,
) {
    StoryHost(collection,plantId,R.string.plant_story_not_found,links.back,read={ s ->
        PlantHistoryPages(s.store,s.owner.space,s.zone).family(plantId,s.language)
    }) { page, owner, app, dates ->
        val language=stringResource(R.string.today_language)
        val go:(String,(String)->Unit)->Unit={ id, action ->
            if(app.sync.state.value.active?.let { it.space==owner.space && it.person==owner.person }==true) action(id)
        }
        val relative: (String) -> Unit = { id ->
            go(id) { next -> links.relatedFamily?.invoke(next, page.focus.plant.name) ?: links.family(next) }
        }
        val openCross: ((String) -> Unit)? = links.cross?.let { open -> { id -> go(id, open) } }
        StoryList {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BackButton(backLabel ?: page.focus.plant.name, links.back)
                    Title(stringResource(R.string.plant_story_family_title_of,page.focus.plant.name))
                }
                if(page.ancestors.isNotEmpty()) Heading(stringResource(R.string.st_history_family_came_from_label))
                if(page.moreAbove && page.ancestors.isNotEmpty()) StoryLink(stringResource(R.string.plant_story_family_earlier)){
                    relative(page.ancestors.first().plant.id)
                }
            }
            items(page.ancestors.size) { i -> FamilyNode(page.ancestors[i],app,owner,language,
                relative,openCross,ancestor=true) }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FamilyNode(page.focus,app,owner,language,{go(it,links.plant)},openCross,focus=true)
                    PrimaryButton(stringResource(R.string.plant_story_family_open_plant), enabled = true,
                        onClick = { go(page.focus.plant.id,links.plant) })
                    if (page.showsEmptyActions) {
                        Panel {
                            FamilyEmptyActions(page.focus.plant.name,owner.canEdit,
                                start = { guardedEdit(app,owner,plantId,links.startPropagation) },
                                origin = { guardedEdit(app,owner,plantId,links.setOrigin) })
                        }
                    }
                }
            }
            if(page.pollenPlants.isNotEmpty() || page.pollenGrowing.isNotEmpty()) {
                item { val n=page.pollenPlants.size+page.pollenGrowing.size; Heading(pluralStringResource(R.plurals.plant_story_family_as_pollen,n,n)) }
                items(page.pollenPlants.size){i->FamilyNode(page.pollenPlants[i],app,owner,language,relative,openCross)}
                items(page.pollenGrowing.size){i->FamilyBatch(page.pollenGrowing[i],app,owner, dates){go(it,links.batch)}}
            }
            if(page.siblings.isNotEmpty()) {
                item { val n=page.siblings.size; Heading(pluralStringResource(R.plurals.plant_story_family_siblings,n,n)) }
                items(page.siblings.size){i->FamilyNode(page.siblings[i],app,owner,language,relative,openCross)}
            }
            if(page.children.isNotEmpty()) {
                item { val n=page.children.size; Heading(pluralStringResource(R.plurals.plant_story_family_grown_from_it,n,n)) }
                items(page.children.size){i->FamilyNode(page.children[i],app,owner,language,relative,openCross)}
            }
            if(page.growing.isNotEmpty()) {
                item {val n=page.growing.size; Heading(pluralStringResource(R.plurals.plant_story_family_on_the_way,n,n))}
                items(page.growing.size){i->FamilyBatch(page.growing[i],app,owner, dates){go(it,links.batch)}}
            }
        }
    }
}

@Composable
private fun FamilyNode(n:StoryFamilyNode,app:StiklingApplication,owner:ActiveRecords,language:String,
                       onPlant:(String)->Unit,onCross:((String)->Unit)?, ancestor:Boolean=false, focus:Boolean=false) {
    val r=LocalResources.current
    Panel {
        n.plant.coverId?.let { id ->
            LocalPhoto(app.media,owner.space,PlantPicture(id,null,null),n.plant.name, Modifier.size(if(focus) 116.dp else 56.dp),
                large=focus,inRow=!focus)
        }
        if(focus) Heading(n.plant.name) else StoryLink(n.plant.name){onPlant(n.plant.id)}
        if(n.plant.nickname!=null && n.plant.name!=n.plant.botanical) n.plant.botanical?.let { Text(it) }
        n.plant.statusLabel(r,n.livesWith)?.let {Text(it)}
        n.tile.number?.let { Text(it) }
        if (n.tile.count > 1) Text(stringResource(R.string.st_history_card_in_pot,n.tile.count))
        when (n.tile.spare) {
            "CuttingsToSpare" -> Text(stringResource(R.string.st_history_cuttings_to_spare))
            "UpForSwap" -> Text(stringResource(R.string.st_history_up_for_swap))
        }
        if(n.tile.favourite) Text(stringResource(R.string.plants_favourite))
        if(n.tile.inQuarantine) Text(stringResource(R.string.plants_quarantine))
        if(n.tile.showDormant) Text(stringResource(R.string.plants_dormant))
        n.generation?.let {Text(stringResource(R.string.plant_story_tree_generation,ordinal(it,language.startsWith("da"))))}
        if(ancestor && n.guessBelow) Text(stringResource(R.string.st_history_maybe))
        if(n.below>0) Text(pluralStringResource(R.plurals.plant_story_family_below,n.below,n.below))
        n.cross?.let { c ->
            val label = if (ancestor) stringResource(R.string.plant_story_family_pollen_line,c.pollenName)
                else stringResource(R.string.plant_story_family_cross_line,c.fullName)
            if (onCross == null) Text(label) else StoryLink(label) { onCross(c.id) }
        }
    }
}

@Composable
private fun FamilyBatch(b:StoryBatch,app:StiklingApplication,owner:ActiveRecords,dates: StoryDates,onBatch:(String)->Unit) {
    Panel {
        b.coverId?.let {LocalPhoto(app.media,owner.space,PlantPicture(it,null,null),b.name,Modifier.size(56.dp),inRow=true)}
        StoryLink(b.name){onBatch(b.id)}
        val parentName = b.parentName
        if (parentName != null) Text(stringResource(R.string.st_history_card_from,parentName))
        else b.botanical?.takeUnless { it == b.name }?.let { Text(it) }
        Text(dates.day(b.startedOn))
        familyStage(b.stage, b.type)?.let {Text(stringResource(it))}
        b.number?.let { Text(it) }
        if(b.dormant) Text(stringResource(R.string.plants_dormant))
        if(b.spareAvailable>0) Text(stringResource(R.string.st_history_card_to_swap,b.spareAvailable))
        val medium=when(b.medium) {
            "Water" -> R.string.st_history_medium_water
            "OrchidBark" -> R.string.st_history_medium_orchidbark
            "Leca" -> R.string.st_history_medium_leca
            "Pon" -> R.string.st_history_medium_pon
            "Sphagnum" -> R.string.st_history_medium_sphagnum
            "CormRiser" -> R.string.st_history_medium_cormriser
            "Soil" -> R.string.st_history_medium_soil
            "Perlite" -> R.string.st_history_medium_perlite
            else -> R.string.st_history_medium_other
        }
        val type = when(b.type) {
            "Cutting" -> R.string.st_history_type_cutting
            "Corm" -> R.string.st_history_type_corm
            "Offset" -> R.string.st_history_type_offset
            "Seed" -> R.string.st_history_type_seed
            "Division" -> R.string.st_history_type_division
            "AirLayer" -> R.string.st_history_type_air_layer
            "Leaf" -> R.string.st_history_type_leaf
            else -> R.string.st_history_type_other
        }
        Text(stringResource(R.string.st_history_batch_summary,b.startedCount,
            stringResource(type).lowercase(java.util.Locale.ROOT),stringResource(medium)))
        if(b.remaining != b.startedCount) Text(stringResource(R.string.st_history_card_left,b.remaining))
        b.daysToRoot?.let { Text(pluralStringResource(R.plurals.st_history_rooted_in,it,it)) }
    }
}
internal fun familyStage(s:String, type: String):Int?=when(s){
    "Started"->if (type == "Seed") R.string.today_stage_sown else R.string.today_stage_started
    "Rooting"->if (type == "Seed") R.string.today_stage_germinating else R.string.today_stage_rooting
    "Rooted"->if (type == "Seed") R.string.today_stage_sprouted else R.string.today_stage_rooted
    "Done", "PottedUp"->R.string.today_stage_done
    "Sown"->R.string.today_stage_sown
    "Germinating"->R.string.today_stage_germinating
    "Sprouted"->R.string.today_stage_sprouted
    "Failed"->R.string.today_stage_failed
    else->null
}

private fun guardedEdit(app: StiklingApplication, owner: ActiveRecords, id: String, edit: (String) -> Unit) {
    val live = app.sync.state.value.active ?: return
    if (live.space == owner.space && live.person == owner.person && live.canEdit) edit(id)
}

@Composable
internal fun FamilyEmptyActions(name: String, editable: Boolean, start: () -> Unit, origin: () -> Unit) {
    Muted(stringResource(R.string.plant_story_family_empty,name))
    if (editable) {
        StoryLink(stringResource(R.string.st_history_family_start_propagation),start)
        StoryLink(stringResource(R.string.plant_story_family_set_origin),origin)
    }
}

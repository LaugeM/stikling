package app.stikling.catalogue

import app.stikling.LocalMenuLabel
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.core.feeds.*

@Composable internal fun RecipesScreen(view: CollectionView, backLabel: Int = LocalMenuLabel.current, shownId: String? = null, back: () -> Unit) =
    CataloguePage(view,FeedCatalogue.TreatmentRecipe,back,{ui ->
        val data=ui.data.recipes!!

        if(ui.editor) CataloguePrimary(R.string.feeds_recipes_add_button, !ui.saving){ui.edit()}
        if(data.recipes.isEmpty()){
            CatalogueEmpty(R.string.feeds_recipes_none, R.string.feeds_recipes_none_hint)
        }
        val firstReadable = if (!ui.editor) data.recipes.firstOrNull { FeedScreenRules.canMeasureRecipe(it.recipe) } else null
        data.recipes.forEach { card -> key(card.recipe.txt("id")) {
            val r=card.recipe;val n=card.use.count
            CatalogueCard(ui, r.txt("id")) {
                Header(r.txt("name"))
                val uses=pluralStringResource(R.plurals.feeds_recipes_time,n,n)
                Text(if(n>0) stringResource(R.string.feeds_recipes_used,uses,ui.day(card.use.lastUsed.toString()))
                    else stringResource(R.string.feeds_recipes_not_used))
                r.rows("ingredients").forEach { DoseLine(it) }
                if(r.txt("method").isNotBlank()) { Header(stringResource(R.string.feeds_recipes_how_to_use));Text(r.txt("method")) }
                r.txt("daysBeforeEating").toIntOrNull()?.takeIf{it>0}?.let {Text(pluralStringResource(R.plurals.feeds_wait_days,it,it))}
                History(ui,r,card.bottles,true)
                val warning=if(n>0)stringResource(R.string.feeds_recipes_delete_used,r.txt("name"),uses)
                    else stringResource(R.string.feeds_recipes_delete,r.txt("name"))
                Wrap {
                    if (FeedScreenRules.canMeasureRecipe(r)) {
                        val measure = { ui.open("measure", r, volumeForm()) }
                        if (card === firstReadable) CataloguePrimary(R.string.feeds_recipes_mix_batch, true, measure)
                        else Action(R.string.feeds_recipes_mix_batch, click = measure)
                    }
                    EditDelete(ui,r,warning)
                }
            }
        }}
    },{ui -> when(ui.op) {
        "edit"->{
            Header(stringResource(if(ui.source.isEmpty())R.string.feeds_recipes_add else R.string.feeds_recipes_edit))
            FormField(ui,"name",R.string.plant_form_name)
            Text(stringResource(R.string.feeds_recipes_amount_hint))
            RowsEditor(ui,emptyList(),ui.data.recipes!!.ingredients,false)
            FormField(ui,"method",R.string.feeds_recipes_how_to_use)
            FormField(ui,"keepsMonths",R.string.feeds_recipes_keeps,true)
            Text(stringResource(R.string.feeds_recipes_keeps_hint))
            FormField(ui,"daysBeforeEating",R.string.problems_treat_days_before_eating,true)
            Text(stringResource(R.string.feeds_recipes_days_before_eating_hint))
            SaveFeedForm(ui,emptyList())
        }
        "delete"->DeleteEntry(ui)
        "measure"->MeasureFeed(ui)
        "removeMix"->RemoveCan(ui)
    }}, backLabel = backLabel, shownId = shownId)

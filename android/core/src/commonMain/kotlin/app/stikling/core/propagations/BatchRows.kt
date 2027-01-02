package app.stikling.core.propagations

import app.stikling.core.model.PropagationStage

/** Stable keys for scrolling to the same batch or heading after the filtered view changes. */
sealed class BatchListItem(val key: String) {
    class Heading(val experiment: BatchExperiment) : BatchListItem("experiment:${experiment.name}")
    class StageHeading(val stage: PropagationStage?, val count: Int) : BatchListItem("stage:${stage?.name ?: "unknown"}")
    class Entry(val batch: Batch, val experiment: BatchExperiment?) : BatchListItem(batch.id)
}

/** Both views are prepared on the worker, from the same search and progress as [rows]. */
class BatchRows(val rows: List<Batch>, progress: Progress, language: String) {
    private val experiments = rows.experiments(language)
    val items: List<BatchListItem> = buildList {
        for (group in experiments) {
            add(BatchListItem.Heading(group))
            group.batches.forEach { add(BatchListItem.Entry(it, group)) }
        }
        val ordinary = rows.filter { it.experiment == null }
        if (progress == Progress.Active) {
            // filter(Active) already put the stages in order, and the oldest first within each one.
            for ((stage, batches) in ordinary.groupBy { it.stage }) {
                add(BatchListItem.StageHeading(stage, batches.size))
                batches.forEach { add(BatchListItem.Entry(it, null)) }
            }
        } else {
            ordinary.forEach { add(BatchListItem.Entry(it, null)) }
        }
    }

    // Picking changes experiment cards into checkboxes, not the order of the batches or the stage headings.
    val pickingItems = if (experiments.isEmpty()) items else items.filterNot { it is BatchListItem.Heading }

    /** Experiment batches come first, even when their start dates sort after a stage group. */
    val pickedOrder = pickingItems.filterIsInstance<BatchListItem.Entry>().map { it.batch.id }
}

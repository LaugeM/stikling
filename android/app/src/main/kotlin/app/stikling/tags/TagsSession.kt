package app.stikling.tags

import app.stikling.ActiveRecords
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.tags.TagActions
import app.stikling.core.tags.TagMessage
import app.stikling.core.tags.TagPageRules
import app.stikling.core.tags.TagResult
import app.stikling.core.tags.TagsPage
import app.stikling.core.tags.TagsPageLoader
import app.stikling.core.today.WriteContext
import app.stikling.storage.saveWrites
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone

/** A plant or tag picked on the page has since disappeared. Nothing from this form was saved. */
internal class TagSelectionGone : Exception()
internal class TagChanged(val spelling: String, val targets: List<String>) : Exception()

/** What the person should see after the records have actually been saved. No record payload is kept by the UI. */
internal data class TagReceipt(val message: TagMessage, val count: Int, val name: String, val pageFailed: Boolean = false)

/** Reads and writes only the signed-in owner's collection, or the local collection when signed out. */
internal class TagsSession(
    private val store: RecordStore,
    private val active: ActiveRecords,
    private val isCurrent: () -> Boolean,
    private val saved: () -> Unit,
    private val clock: Clock = Clock.System,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
    private val newId: () -> String = { Uuid.random().toString() },
    private val queueRename: (app.stikling.core.tags.PageTagRename, kotlin.time.Instant) -> Unit = { _, _ -> },
) {
    private val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer
    private fun allowed() = check(active.canEdit && isCurrent())
    private fun ctx() = WriteContext(active.space, clock.now(), zone, active.personId, newId)

    suspend fun load(language: String): TagsPage {
        allowed()
        return TagsPageLoader(store, active.space, zone).load(role, language).also { allowed() }
    }

    /** Recheck the whole selection under the pull lock. Never partially apply it after sync removed a plant. */
    suspend fun save(from: String?, name: String, selected: Set<String>, language: String,
                     targets: List<String> = emptyList()): TagReceipt {
        allowed()
        val at = clock.now()
        val (writes, result) = store.saveWrites(isCurrent, {}, ::TagSelectionGone) {
            val rows = store.list(active.space, RecordKinds.plants.name)
            val page = TagsPageLoader.read(rows, zone, language)
            val result: TagResult = if (from == null) {
                val choices = page.activePlants.mapTo(mutableSetOf()) { it.id }
                if (!choices.containsAll(selected)) throw TagSelectionGone()
                TagActions.add(rows, selected, name, language, role, ctx())
            } else {
                val tag = page.tags.firstOrNull { TagPageRules.same(it.name, from) } ?: throw TagSelectionGone()
                val current = page.renameTargets(from)
                if (current != targets) throw TagChanged(tag.name, current)
                TagActions.rename(rows, from, name, language, role, ctx())
            }
            result.writes to result
        }
        val failed = try {
            if (active.login != null) result.publicRename?.let { queueRename(it, at) }
            false
        } catch (_: java.io.IOException) {
            true
        } catch (_: IllegalStateException) {
            true
        } finally {
            if (writes.isNotEmpty()) saved()
        }
        return TagReceipt(result.message, result.count, result.name, failed)
    }
}

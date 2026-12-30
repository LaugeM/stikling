package app.stikling.numbers

import app.stikling.ActiveRecords
import app.stikling.core.stats.YearSaveTicket
import java.io.File
import java.io.OutputStream

internal fun yearOwnerIdentity(owner: ActiveRecords): String = yearFingerprint(
    listOf((owner.login!=null).toString(), owner.personId, owner.collectionId, owner.role?.name))

/** [revision] is that of the collection the cards were read at. */
internal data class YearSaveSnapshot(val year: Int,val selected: List<YearArtwork>,val media: YearMediaAccess,
    val revision: Long? = null, val subjectOptions: String? = null) {
    val owner get()=media.ownerIdentity
    val deck: String get()=yearFingerprint(buildList {
        subjectOptions?.let { add(it) }
        add(year.toString());add(selected.size.toString())
        selected.forEach { spec ->
            val card=spec.card
            if (subjectOptions != null) { add(spec.subtitle);add(spec.pin.toString());add(spec.footer) }
            add(card.id);add(spec.format.name);add(card.heading);add(card.title);add(card.line);add(card.before);add(card.after)
            add(card.figures.size.toString());card.figures.forEach { add(it.value.toString());add(it.caption) }
            add(spec.photos.size.toString());spec.photos.forEach { add(it.id);add(it.x.toString());add(it.y.toString());add(it.zoom.toString()) }
        }
    })
    suspend fun photoIdentity()=media.photoIdentity(selected.photoIds())
}

internal fun List<YearArtwork>.photoIds()=flatMap { it.photos }.map { it.id }.distinct()

internal suspend fun YearPendingStore.prepare(file: File, snapshot: YearSaveSnapshot): YearSaveTicket {
    snapshot.media.checkOwner()
    val owner=snapshot.owner; val deck=snapshot.deck; val photos=snapshot.photoIdentity()
    return preparePayload(file,owner,deck,photos) { snapshot.media.checkOwner() }
}

internal suspend fun YearPendingStore.write(ticket: YearSaveTicket,snapshot: YearSaveSnapshot,checkCurrent: () -> Unit,
    destination: () -> OutputStream) {
    snapshot.media.checkOwner()
    writePayload(ticket,snapshot.owner,snapshot.deck,snapshot.photoIdentity(),{
        snapshot.media.checkOwner();checkCurrent()
    },destination)
}

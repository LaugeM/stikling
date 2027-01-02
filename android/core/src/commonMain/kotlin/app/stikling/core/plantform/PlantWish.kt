package app.stikling.core.plantform

import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.NameQualifier
import app.stikling.core.propagations.BatchFormChoices
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isDeleted
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.today.WriteContext
import app.stikling.core.wishes.WishWrites

/** PlantForms.NewAsync: a wished-for plant starts with its names and source, not a copy of the wish. */
fun PlantFormRecords.startFromWish(draft: PlantFormDraft, id: String?): PlantFormDraft {
    if (id == null) return draft
    val wish = openWish(id) ?: return draft.copy(wishId = id)
    val data = wish.data
    var named = draft
    for (field in listOf("genus", "species", "cultivar", "nameQualifier", "nameNote")) {
        val value = data.webField(field).string
        named = named.pick(field, if (field == "nameQualifier") value?.let { DotNetEnum.parse(it, NameQualifier.entries)?.name } else value)
    }
    if (named.text("genus").isBlank()) named = named.pick("nickname", data.webField("name").string)
    // The seller is proposed but only created inside the eventual save.
    return named.copy(opened = named.values, seller = data.webField("foundAt").string, wishId = wish.key.id)
}

private fun PlantFormRecords.openWish(id: String): RawRecord? =
    rows(RecordKinds.wishes.name).firstOrNull { it.key.id == guid(id) && !it.isDeleted() && !WishWrites.isGot(it.data) }

/** The explicit wish wins; losing it must never move another wish's photos. Without a choice the web matches by name. */
fun PlantFormRecords.wishFor(draft: PlantFormDraft, currentName: (String?, String?) -> Pair<String?, String?>): RawRecord? {
    if (!draft.isNew) return null
    if (draft.wishId != null) return openWish(draft.wishId)
    return BatchFormChoices.wishHere(draft.values, null, rows(RecordKinds.wishes.name), zone, currentName)
}

/** Re-read exactly the wish offered in the form. All writes are returned to the plant's single transaction. */
fun PlantFormRecords.withGotWish(
    saved: PlantFormOutcome, draft: PlantFormDraft, shownId: String?, role: CollectionRole, ctx: WriteContext,
): PlantFormOutcome {
    if (saved !is PlantFormOutcome.Save || !draft.isNew || !draft.markWishGot || shownId == null || isStored(draft.id)) return saved
    if (draft.wishId != null && guid(draft.wishId) != shownId) return saved
    val wish = openWish(shownId) ?: return saved
    val photos = rows(RecordKinds.photos.name)
    val writes = WishWrites.markGot(wish, photos, draft.id, null, ctx, role).writes
    return saved.copy(records = saved.records + PlantFormSave.records(writes, photos + wish))
}

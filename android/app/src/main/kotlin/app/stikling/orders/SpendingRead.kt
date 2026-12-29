package app.stikling.orders

import android.content.res.Resources
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.core.money.MoneyLoader
import app.stikling.core.money.MoneyPage
import app.stikling.core.money.MoneyPart
import app.stikling.core.propagations.potChoice
import app.stikling.core.propagations.usesInches
import app.stikling.core.storage.RecordStore
import app.stikling.propagations.potName
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** Orders and Numbers read the same spending lines and the same pot names in the owner's units. */
internal suspend fun readSpendingPage(store: RecordStore, owner: ActiveRecords, resources: Resources,
    language: String, zone: TimeZone, today: LocalDate): MoneyPage {
    val inches = store.usesInches(owner.person)
    return MoneyLoader(store, owner.space, zone, language) { pot ->
        potName(potChoice(pot.key.id, pot.data), inches, resources)
    }.load(today)
}

/** Category names from the web spending page, shared with the Orders entry. */
internal val MoneyPart.spendingLabel: Int get() = when (this) {
    MoneyPart.Plants -> R.string.money_part_plants
    MoneyPart.Shipping -> R.string.money_part_shipping
    MoneyPart.Supplies -> R.string.money_part_supplies
    MoneyPart.Other -> R.string.money_part_other
    MoneyPart.BroughtIn -> R.string.money_brought_in
}

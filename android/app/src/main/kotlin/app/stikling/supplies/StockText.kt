package app.stikling.supplies

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.stock.BoughtStart
import app.stikling.core.stock.DueKind
import app.stikling.core.stock.DueStock
import app.stikling.core.stock.ShelfLevel
import app.stikling.core.stock.ShelfRow
import app.stikling.core.stock.ShelfSubline
import app.stikling.core.stock.ShelfView
import app.stikling.core.stock.StockKind
import app.stikling.core.stock.StockSellers
import app.stikling.core.stock.StockUnit
import app.stikling.core.stock.SupplyError
import app.stikling.core.stock.SupplyScreenRules
import app.stikling.plants.DiaryText
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** The words on the supply pages for what the records have as names and numbers. */
internal class StockText(private val resources: Resources, private val language: String) {
    private val diary = DiaryText(resources, language)
    private fun text(id: Int, vararg args: Any) = resources.getString(id, *args)
    private fun count(id: Int, count: Int) = resources.getQuantityString(id, count, count)

    /** The suggestions the web has written in its code. The ones from recipes come from the records. */
    val mixing = listOf(R.string.supplies_supplies_ingredient_potting_soil, R.string.supplies_supplies_ingredient_perlite, R.string.prop_medium_leca,
        R.string.supplies_supplies_ingredient_bark, R.string.supplies_supplies_ingredient_pumice, R.string.supplies_supplies_ingredient_coco_coir,
        R.string.supplies_supplies_ingredient_sphagnum, R.string.supplies_supplies_ingredient_worm_castings,
        R.string.supplies_supplies_ingredient_sand, R.string.supplies_supplies_ingredient_charcoal).map { text(it) }
    val pests = listOf(R.string.supplies_stock_suggest_sticky_traps, R.string.supplies_stock_suggest_alcohol, R.string.supplies_stock_suggest_neem,
        R.string.supplies_stock_suggest_soap, R.string.supplies_stock_suggest_mites).map { text(it) }

    fun kind(kind: StockKind) = text(when (kind) {
        StockKind.Mixing -> R.string.supplies_stock_kind_mixing
        StockKind.Water -> R.string.supplies_stock_kind_water
        StockKind.Pests -> R.string.supplies_stock_kind_pests
        StockKind.Other -> R.string.prop_medium_other
    })

    fun unit(unit: StockUnit) = text(when (unit) {
        StockUnit.Litres -> R.string.supplies_stock_unit_litres
        StockUnit.Kilograms -> R.string.supplies_stock_unit_kilograms
        StockUnit.Grams -> R.string.supplies_stock_unit_grams
        StockUnit.Millilitres -> R.string.supplies_stock_unit_millilitres
        StockUnit.Pieces -> R.string.supplies_stock_unit_pieces
        StockUnit.Packs -> R.string.supplies_stock_unit_packs
    })

    fun short(unit: StockUnit) = text(when (unit) {
        StockUnit.Litres -> R.string.supplies_stock_unit_short_litres
        StockUnit.Kilograms -> R.string.supplies_stock_unit_short_kilograms
        StockUnit.Grams -> R.string.plant_page_grams
        StockUnit.Millilitres -> R.string.supplies_stock_unit_short_millilitres
        StockUnit.Pieces -> R.string.supplies_stock_unit_short_pieces
        StockUnit.Packs -> R.string.supplies_stock_unit_short_packs
    })

    fun level(level: ShelfLevel) = text(when (level) {
        ShelfLevel.Have -> R.string.supplies_stock_action_have_it
        ShelfLevel.Low -> R.string.supplies_stock_level_low
        ShelfLevel.Out -> R.string.supplies_stock_level_out
    })

    /** What needs buying is said on a supply. Having it is not. */
    fun badge(level: ShelfLevel) = level.takeIf { it != ShelfLevel.Have }?.let(::level)

    fun error(error: SupplyError) = text(when (error) {
        SupplyError.NeedsName -> R.string.supplies_stock_supply_needs_name
        SupplyError.KeepsMonthsRange -> R.string.supplies_stock_keeps_months_range
        SupplyError.OpenedInFuture -> R.string.supplies_stock_opened_in_future
    })

    fun picked(day: LocalDate, today: LocalDate) = diary.picked(day, today)

    /** What is typed in a number box, with the sign the reader writes decimals with. */
    fun typed(number: String) = if (language == "da") number.replace('.', ',') else number

    fun withUnit(plain: Int, inUnit: Int, unit: StockUnit?) = if (unit == null) text(plain) else text(inUnit, short(unit))

    private fun amount(amount: String, unit: StockUnit?) =
        diary.number(amount).let { if (unit == null) it else text(R.string.plant_page_harvest, it, short(unit)) }

    /** "10 L · 45 · Plantorama" of what was written down about a purchase, or null when nothing was. */
    fun details(purchase: BoughtStart, sellers: StockSellers) = parts(purchase, sellers).ifEmpty { null }?.joinToString(DOT)

    private fun parts(purchase: BoughtStart, sellers: StockSellers) = listOfNotNull(
        purchase.amount?.let { amount(it, purchase.unit) }, purchase.price?.let(diary::number), sellers.name(purchase.sellerId))

    /** "About 5 L, counted 3 November", else what the last purchase was, else nothing. */
    fun subline(row: ShelfRow, sellers: StockSellers, today: LocalDate, zone: TimeZone): String? = when (SupplyScreenRules.subline(row)) {
        ShelfSubline.Counted -> text(R.string.supplies_stock_stock_about, amount(checkNotNull(row.amount), row.form.unit),
            diary.date(checkNotNull(row.countedOn), today))
        ShelfSubline.Purchase -> SupplyScreenRules.lastPurchase(row, today, zone)?.let {
            (listOf(text(R.string.supplies_stock_stock_last_bought, diary.date(it.day, today))) + parts(it, sellers)).joinToString(DOT)
        }
        ShelfSubline.None -> null
    }

    /** "Opened 3 November · use by 3 February", or that the day has passed. */
    fun opened(row: ShelfRow, today: LocalDate): String? {
        val opened = row.form.openedOn ?: return null
        val by = row.useBy ?: return text(R.string.supplies_stock_stock_opened, diary.date(opened, today))
        return if (by < today) text(R.string.supplies_stock_stock_use_by_passed, diary.date(by, today))
        else text(R.string.supplies_stock_stock_opened_use_by, diary.date(opened, today), diary.date(by, today))
    }

    fun due(line: DueStock, today: LocalDate) = text(when {
        line.kind == DueKind.Supply -> if (line.isPast) R.string.supplies_supplies_use_by_passed else R.string.supplies_supplies_use_by_day
        line.isPast -> R.string.supplies_supplies_throw_away_passed
        else -> R.string.supplies_supplies_throw_away_day
    }, diary.date(line.day, today))

    fun shoppingRow(shelf: ShelfView) = if (shelf.toBuy.isEmpty()) text(R.string.supplies_stock_shopping_nothing)
        else count(R.plurals.supplies_stock_shopping_to_buy, shelf.toBuy.size)

    fun stockRow(shelf: ShelfView): String {
        if (shelf.supplies.isEmpty()) return text(R.string.supplies_stock_stock_none)
        val supplies = count(R.plurals.supplies_stock_stock_supply, shelf.supplies.size)
        return if (shelf.runningLow == 0) supplies else text(R.string.supplies_stock_stock_detail_low, supplies, shelf.runningLow)
    }

    private companion object {
        const val DOT = " · "
    }
}

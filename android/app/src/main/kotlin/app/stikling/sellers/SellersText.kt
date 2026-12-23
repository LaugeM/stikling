package app.stikling.sellers

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.sellers.SellerDetailData
import app.stikling.core.sellers.SellerEntry
import app.stikling.core.sellers.SellerKind
import app.stikling.core.sellers.SellerThing
import app.stikling.core.today.OrderView
import app.stikling.plants.DiaryText
import kotlinx.datetime.LocalDate

/** The words on the sellers pages for what the records have as names and numbers. */
internal class SellersText(private val resources: Resources, language: String) {
    val danish = language == "da"
    private val diary = DiaryText(resources, language)
    private fun text(id: Int, vararg args: Any) = resources.getString(id, *args)
    private fun count(id: Int, n: Int) = resources.getQuantityString(id, n, n)

    fun kind(kind: SellerKind) = text(when (kind) {
        SellerKind.Shop -> R.string.promises_sellers_labels_seller_shop
        SellerKind.OnlineShop -> R.string.promises_sellers_labels_seller_online_shop
        SellerKind.Person -> R.string.promises_sellers_labels_seller_person
        SellerKind.SwapEvent -> R.string.promises_sellers_labels_seller_swap_event
        SellerKind.Other -> R.string.promises_sellers_labels_seller_other
    })

    /** The status note of a plant that is not in the collection, or null when there is nothing to say. */
    fun statusNote(thing: SellerThing): String? {
        val note = thing.statusNote ?: return null
        return when (note) {
            "StatusNotYours" -> text(R.string.promises_sellers_labels_status_not_yours)
            "StatusLivesWith" -> text(R.string.promises_sellers_labels_status_lives_with, thing.livesWith.orEmpty())
            "StatusPottedWithOther" -> text(R.string.plants_status_potted_with_other)
            else -> note.removePrefix("Status").let { status ->
                when (status) {
                    "Active" -> text(R.string.plants_status_active)
                    "Died" -> text(R.string.plants_status_died)
                    "GivenAway" -> text(R.string.plants_status_given_away)
                    "Sold" -> text(R.string.plants_status_sold)
                    else -> status
                }
            }
        }
    }

    /** "arrived in poor shape" or "arrived in poor shape: pests, root rot", or null when it was not poor. */
    fun poorArrival(thing: SellerThing): String? {
        if (!thing.poorArrival) return null
        val problems = thing.problems.map(::problem)
        return if (problems.isEmpty()) text(R.string.promises_sellers_arrived_poor)
        else text(R.string.promises_sellers_arrived_poor_with, problems.joinToString(", "))
    }

    fun problem(name: String): String {
        val id = when (name) {
            "Pests" -> R.string.promises_sellers_problem_pests
            "Damaged" -> R.string.promises_sellers_problem_damaged
            "RootRot" -> R.string.promises_sellers_problem_root_rot
            "WrongPlant" -> R.string.promises_sellers_problem_wrong_plant
            "SmallerThanShown" -> R.string.promises_sellers_problem_smaller
            else -> return name
        }
        return text(id)
    }

    /** What a row on the list says under the name: the kind and how many plants and propagations. */
    fun used(entry: SellerEntry): String {
        val plants = entry.plantCount
        val batches = entry.batchCount
        val kind = kind(entry.kind)
        val used = when {
            plants == 0 && batches == 0 -> text(R.string.promises_sellers_supplies_sellers_nothing_yet)
            batches == 0 -> count(R.plurals.rooms_plants, plants)
            plants == 0 -> count(R.plurals.rooms_propagations, batches)
            else -> text(R.string.promises_sellers_supplies_sellers_plants_and_propagations,
                count(R.plurals.rooms_plants, plants), count(R.plurals.rooms_propagations, batches))
        }
        return "$kind · $used"
    }

    /** The numbers of one seller under "How they have done". */
    fun howTheyDid(detail: SellerDetailData, today: LocalDate): List<Pair<String, String>> {
        val rows = mutableListOf<Pair<String, String>>()
        val plants = detail.plants.size
        val batches = detail.batches.size
        if (plants + batches == 0) return rows

        val breakdown = buildList {
            if (detail.stillHere > 0) add(text(R.string.promises_sellers_supplies_seller_still_here, detail.stillHere))
            if (detail.died > 0) add(text(R.string.promises_sellers_supplies_seller_died, detail.died))
            if (detail.givenAway > 0) add(text(R.string.promises_sellers_supplies_seller_given_away, detail.givenAway))
            if (detail.sold > 0) add(text(R.string.promises_sellers_supplies_seller_sold, detail.sold))
        }
        rows.add(text(R.string.promises_sellers_supplies_seller_plants) to
            if (plants == 0) text(R.string.promises_sellers_supplies_seller_none)
            else text(R.string.promises_sellers_supplies_seller_plants_breakdown,
                count(R.plurals.rooms_plants, plants), breakdown.joinToString(", ")))

        if (batches > 0) {
            rows.add(text(R.string.promises_sellers_supplies_seller_propagations) to
                count(R.plurals.rooms_propagations, batches))
        }

        val window = PEST_WINDOW_DAYS
        rows.add(text(R.string.promises_sellers_supplies_seller_pests_early) to
            if (detail.pestCases == 0) text(R.string.promises_sellers_supplies_seller_no_pest_cases, window)
            else text(R.string.promises_sellers_supplies_seller_pest_cases,
                count(R.plurals.promises_sellers_supplies_pest_case, detail.pestCases),
                window, count(R.plurals.rooms_plants, detail.plantsWithPests)))

        val ratings = detail.ratings
        val arrived = buildList {
            ratings["Good"]?.takeIf { it > 0 }?.let { add(text(R.string.promises_sellers_supplies_seller_arrived_good, it)) }
            ratings["Ok"]?.takeIf { it > 0 }?.let { add(text(R.string.promises_sellers_supplies_seller_arrived_ok, it)) }
            ratings["Poor"]?.takeIf { it > 0 }?.let { add(text(R.string.promises_sellers_supplies_seller_arrived_poor, it)) }
        }
        // As on the web: the ratings, and the problems on a line of their own, in the order of the form
        val problems = detail.problems.entries.joinToString(", ") { (name, n) -> "${problem(name).lowercase()} $n" }
        val rated = if (arrived.isEmpty()) text(R.string.promises_sellers_supplies_seller_not_rated)
            else arrived.joinToString(", ")
        rows.add(text(R.string.promises_sellers_supplies_seller_how_arrived) to
            listOf(rated, problems).filter { it.isNotEmpty() }.joinToString("\n"))

        if (detail.paidCount > 0) {
            val (total, average) = detail.paid
            rows.add(text(R.string.promises_sellers_supplies_seller_paid) to
                text(R.string.promises_sellers_supplies_seller_paid_text,
                    diary.number(total), diary.number(average ?: "0"), count(R.plurals.rooms_plants, detail.paidCount)))
        }
        return rows
    }

    /** The note under a plant or propagation on the detail page. */
    fun thingNote(thing: SellerThing): String? =
        listOfNotNull(statusNote(thing), poorArrival(thing)).joinToString(" · ").ifEmpty { null }

    /** One order as a plain row: the day and whether it is on the way, and how many plants. */
    fun order(view: OrderView, today: LocalDate): Pair<String, String> {
        val day = diary.date(view.order.orderedOn, today)
        val state = text(if (view.isOnTheWay) R.string.promises_sellers_orders_seller_order_on_the_way
            else R.string.promises_sellers_orders_seller_order_arrived, day)
        return state to count(R.plurals.rooms_plants, view.items.size)
    }

    /** The detail line under the Sellers row on the Supplies page. */
    fun sellersRow(count: Int) = if (count == 0) text(R.string.promises_sellers_supplies_supplies_sellers_none)
        else count(R.plurals.promises_sellers_supplies_supplies_seller, count)

    private companion object {
        /** A pest case counts when it started this many days after the plant was got, or sooner. */
        const val PEST_WINDOW_DAYS = 30
    }
}

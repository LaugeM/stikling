package app.stikling.core.wishes

import app.stikling.core.orders.OrderPageLoader
import app.stikling.core.orders.Parcel
import app.stikling.core.sellers.SellerPageLoader
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.TodayStore
import app.stikling.core.today.WriteContext
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class WishlistSellerPathTest {
    private val zone = TimeZone.UTC
    private fun id(n: Int) = "ef000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun fixture(orderSeller: String, sellers: String) = wireJson.parseToJsonElement("""
        {
          "wishes":[{"id":"${id(1)}","name":"Moon Fern"},{"id":"${id(2)}","name":"Blue Bell"}],
          "orders":[{"id":"${id(3)}","orderedOn":"2026-03-15",$orderSeller}],
          "orderItems":[{"id":"${id(4)}","orderId":"${id(3)}","wishId":"${id(1)}","name":"Moon Fern"}],
          "sellers":[$sellers]
        }
    """).jsonObject

    // Each screen reads the same immutable collection; TodayStore rejects any write.
    private suspend fun orderFromWishlist(rows: JsonObject, role: CollectionRole, language: String, shown: String): Parcel {
        val wishes = TodayStore(rows)
        val data = WishScreenLoader(wishes, wishes.space, zone).load(language, WishFallbacks("?", "?"))
        val match = data.list(language, role, "FERN  moon").open.single()
        assertEquals(id(1), match.wish.id)
        assertEquals(setOf(id(1), id(2)), data.list(language, role, "").open.map { it.wish.id }.toSet())
        val link = assertNotNull(match.onOrder)
        assertEquals(shown, link.seller)
        assertEquals(id(3), link.id)
        val orders = TodayStore(rows)
        val context = WriteContext(orders.space, Instant.parse("2026-04-01T12:00:00Z"), zone, null) { error("Read only") }
        val parcel = assertNotNull(OrderPageLoader(orders, context).load(role, language).parcel(link.id))
        assertEquals(shown, parcel.sellerName)
        return parcel
    }

    private suspend fun follow(rows: JsonObject, role: CollectionRole, language: String, shown: String, expected: String) {
        val parcel = orderFromWishlist(rows, role, language, shown)
        val resolved = assertNotNull(parcel.sellerId)
        assertEquals(expected, resolved)
        val sellers = TodayStore(rows)
        val page = assertNotNull(SellerPageLoader.load(sellers, sellers.space, zone, language, role, resolved).detail)
        assertEquals(expected, page.entry.seller.id)
        assertEquals("Right seller", page.entry.notes)
        assertEquals(listOf(parcel.id), page.orders.map { it.order.id })
        assertEquals(role == CollectionRole.Editor, page.editable)
    }

    @Test fun followsTheMergedIdEvenWhenAnotherSellerHasTheSameName() = runTest {
        val rows = fixture(""""sellerId":"${id(5)}","sellerName":"Old stall"""", """
            {"id":"${id(5)}","name":"Old stall","deletedAt":"2026-03-16T12:00:00Z","mergedIntoId":"${id(7)}"},
            {"id":"${id(6)}","name":"Twin Leaves","notes":"Wrong seller"},
            {"id":"${id(7)}","name":"Twin Leaves","notes":"Right seller"}
        """)
        for (role in CollectionRole.entries) for (language in listOf("da", "en")) {
            follow(rows, role, language, "Twin Leaves", id(7))
        }
    }

    @Test fun aMissingOrDeletedExplicitIdNeverLinksToAnUnrelatedNamesake() = runTest {
        val sellers = """{"id":"${id(5)}","name":"Last name","deletedAt":"2026-03-16T12:00:00Z"},
            {"id":"${id(6)}","name":"Twin Leaves"}"""
        for ((key, shown) in listOf(id(5) to "Last name", id(9) to "Twin Leaves")) {
            val rows = fixture(""""sellerId":"$key","sellerName":"Twin Leaves"""", sellers)
            assertNull(orderFromWishlist(rows, CollectionRole.Viewer, "en", shown).sellerId)
        }
    }

    @Test fun oldNameOnlyOrdersUseTheSameNameOnTheWishOrderAndSellerPages() = runTest {
        // The stored original has non-breaking spaces. SellerName.IdFor("İris House") keeps the dotted I.
        val expected = "80214f00-0ba4-5f52-9a13-1284cefad704"
        val rows = fixture(""""sellerName":"İris\u00a0\u00a0House"""",
            """{"id":"$expected","name":"New Leaf","notes":"Right seller"}""")
        follow(rows, CollectionRole.Viewer, "da", "New Leaf", expected)
    }
}

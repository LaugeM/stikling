package app.stikling.core.stats

import kotlin.test.*

class YearSaveTicketTest {
    private val ticket = YearSaveTicket("00000000-0000-4000-8000-000000000057","stikling-2026-title.jpg",
        "a".repeat(64),"b".repeat(64),"c".repeat(64),"d".repeat(64),4096)
    @Test fun pickerStateCanBeRecreatedWithoutAnyLiveFileOrOwnerObject() {
        val reconstructed=YearSaveTicket.restore(ticket.saved().toList())
        assertEquals(ticket,reconstructed)
        assertTrue(reconstructed!!.matches(ticket.owner,ticket.deck,ticket.photos))
        assertEquals(ticket.forZip(),YearSaveTicket.restore(ticket.forZip().saved()))
        assertEquals(ticket.forMp4(),YearSaveTicket.restore(ticket.forMp4().saved()))
    }
    private fun YearSaveTicket.forZip()=copy(name="stikling-2026.zip")
    private fun YearSaveTicket.forMp4()=copy(name="stikling-2026-year.mp4")
    @Test fun outdatedOwnerDeckOrPhotoIsNeverAccepted() {
        for ((owner,deck,photos) in listOf(
            Triple("e".repeat(64),ticket.deck,ticket.photos),
            Triple(ticket.owner,"e".repeat(64),ticket.photos),
            Triple(ticket.owner,ticket.deck,"e".repeat(64)))) {
            assertFalse(YearSaveTicket.restore(ticket.saved())!!.matches(owner,deck,photos))
        }
    }
    @Test fun noUntrustedFileReferenceOrEmptyPayloadCanBeRestored() {
        for (invalid in listOf(ticket.copy(token="../other"),ticket.copy(name="../other.jpg"),
            ticket.copy(name="/tmp/a.mp4"),ticket.copy(length=0),ticket.copy(content="x"))) {
            assertNull(YearSaveTicket.restore(invalid.saved()))
        }
        assertNull(YearSaveTicket.restore(null))
        assertNull(YearSaveTicket.restore(ticket.saved().dropLast(1)))
    }
}

package app.stikling.story

import app.stikling.core.plants.StoryIdentity
import app.stikling.core.plants.StoryPaper
import app.stikling.core.plants.StoryPrintRequest
import app.stikling.core.plants.StoryPhoto
import app.stikling.core.settings.DateStyle
import app.stikling.core.sync.PhotoRules
import app.stikling.core.sync.PhotoSize
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class StoryLogicTest {
    private val day = LocalDate(2026, 9, 19)
    private fun settings(json: String) = Json.parseToJsonElement(json).jsonObject

    @Test fun threeStylesReadFromTheSameWebCompatibleSettingsField() {
        val english = listOf("19 Sep 2026", "Sep 19, 2026", "2026-09-19")
        val danish = listOf("19. sep. 2026", "sep. 19, 2026", "2026-09-19")
        DateStyle.entries.forEachIndexed { index, style ->
            val localeEN = StoryDates.fromSettings("en", settings("""{"Dates":"${style.name}"}"""))
            val localeDA = StoryDates.fromSettings("da", settings("""{"dates":"$index"}"""))
            assertEquals(english[index], localeEN.day(day))
            assertEquals(danish[index], localeDA.day(day))
            assertEquals("September 2026", localeEN.loose("2026-09"))
            assertEquals("september 2026", localeDA.loose("2026-09"))
            assertEquals("2026", localeEN.loose("2026"))
            assertEquals(localeEN.day(day), localeEN.loose("2026-09-19"))
        }
        assertEquals(DateStyle.DayFirst, StoryDates.fromSettings("en",settings("""{"dates":99}""")).style)
        assertEquals(DateStyle.DayFirst, StoryDates.fromSettings("en",settings("""{"dates":2}""")).style)
        assertEquals(DateStyle.DayFirst, StoryDates.fromSettings("da", null).style)
    }

    private fun jpeg(): ByteArray = ByteArrayOutputStream().use {
        assertTrue(ImageIO.write(BufferedImage(36,24,BufferedImage.TYPE_INT_RGB),"jpeg",it))
        it.toByteArray()
    }

    @Test fun printingFetchesAndDecodesTheFullPictureBeforeUsingAThumbnail() = runBlocking {
        var fetched = false
        val order = mutableListOf<String>()
        val jpeg = jpeg()
        val result = printablePhoto("chosen", load = { _, size ->
            order += size.name
            jpeg.takeIf { size == PhotoSize.Thumbnail || fetched }
        }, fetchFull = { id -> order += id; fetched = true; true }, decode = { "decoded" })
        assertEquals("decoded", result)
        assertEquals(listOf("Full", "chosen", "Full"), order)
    }

    @Test fun unavailableOriginalFallsBackAndALocalFullImageMakesNoRequest() = runBlocking {
        val jpeg = jpeg()
        var requests = 0
        suspend fun which(hasFull: Boolean): String? {
            var used = ""
            return printablePhoto("chosen", load = { _, size ->
                used = size.name
                jpeg.takeIf { size == PhotoSize.Thumbnail || hasFull }
            }, fetchFull = { requests++; false }, decode = { used })
        }
        assertEquals("Full", which(true))
        assertEquals(0, requests)
        assertEquals("Thumbnail", which(false))
        assertEquals(1, requests)
    }

    @Test fun onlyActuallyDecodedPhotosDetermineMissingCountAndGrid() = runBlocking {
        val good = jpeg()
        val truncated = good.copyOf(good.size / 2)
        val badBody = byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte(),0,0xff.toByte(),0xd9.toByte())
        assertTrue(PhotoRules.reads(truncated))
        assertFalse(completePhotoBytes(truncated))
        assertTrue(completePhotoBytes(badBody)) // plausible ends alone are not a successful decode
        val ids = listOf("full", "truncated", "fallback", "bad-body", "absent")
        val paper = StoryPaper(StoryIdentity("plant","Fern",null,null,null,"Active",false,false,null),
            null,null,null,ids.map { StoryPhoto(it,day) },emptyList(),null,emptyList())
        val sources = mapOf(
            ("full" to PhotoSize.Full) to good,
            ("truncated" to PhotoSize.Full) to truncated,
            ("fallback" to PhotoSize.Full) to badBody,
            ("fallback" to PhotoSize.Thumbnail) to good,
            ("bad-body" to PhotoSize.Full) to badBody,
        )
        var decodes = 0
        var releases = 0
        val selected = requireNotNull(StoryPrintRequest(paper) { true }.printablePhotos(
            decode = { id ->
                printablePhoto(id, { key, size -> sources[key to size] }) { bytes ->
                    decodes++
                    try { ImageIO.read(ByteArrayInputStream(bytes)) } catch (_: java.io.IOException) { null }
                }
            },
            release = { image -> releases++; image.flush() },
        ))
        assertEquals(4, decodes)
        assertEquals(2, releases)
        assertEquals(3, selected.missing)
        assertEquals(listOf("full","fallback"), selected.paper.photos.map { it.id })
        assertEquals(3, paper.photoColumns)
        assertEquals(2, selected.paper.photoColumns)
    }
}

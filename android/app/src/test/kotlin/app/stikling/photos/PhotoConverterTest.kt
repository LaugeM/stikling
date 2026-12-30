package app.stikling.photos

import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoConverterTest {
    @get:Rule val folder = TemporaryFolder()

    private fun convert(bytes: ByteArray) =
        PhotoConverter.convert(File(folder.root, "photo").apply { writeBytes(bytes) })

    private fun problem(bytes: ByteArray) = assertThrows(PhotoException::class.java) { convert(bytes) }.problem

    private fun bitmap(bytes: ByteArray) = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

    private fun isWebp(bytes: ByteArray) = bytes.copyOfRange(8, 12).toString(Charsets.US_ASCII) == "WEBP"

    @Test
    fun receiptsRetainMoreDetailThanPlantPhotos() {
        val source = folder.newFile().apply { writeBytes(TestPhotos.jpeg(3000, 1500)) }
        val converted = PhotoConverter.attachment(source)
        assertTrue(isWebp(converted))
        val receipt = bitmap(converted)
        assertEquals(2400 to 1200, receipt.width to receipt.height)
    }

    @Test
    fun aLargePhotoGetsTheSizesAndTheFormatOfTheWeb() {
        val made = convert(TestPhotos.jpeg(3001, 2000))

        // 2000 * 1600 / 3001 is 1066.3 and 2000 * 360 / 3001 is 239.9
        assertEquals(1600 to 1066, made.width to made.height)
        assertEquals(1600 to 1066, bitmap(made.full).run { width to height })
        assertEquals(360 to 240, bitmap(made.thumbnail).run { width to height })
        assertTrue(isWebp(made.full) && isWebp(made.thumbnail))
    }

    @Test
    fun aSmallPhotoIsNotMadeLarger() {
        val made = convert(TestPhotos.jpeg(300, 200))
        assertEquals(300 to 200, made.width to made.height)
        assertEquals(300 to 200, bitmap(made.thumbnail).run { width to height })
    }

    @Test
    fun halvesAreRoundedUpAsInJavaScript() {
        assertEquals(1600 to 3, PhotoConverter.fit(3200, 5, 1600))
        assertEquals(1600 to 1, PhotoConverter.fit(16000, 1, 1600))
        assertEquals(1599 to 1600, PhotoConverter.fit(1599, 1600, 1600))
    }

    private fun assertTurned() {
        val made = convert(TestPhotos.jpeg(2000, 1000, mapOf(ExifInterface.TAG_ORIENTATION to "6")))
        assertEquals(800 to 1600, made.width to made.height)
        for (bytes in listOf(made.full, made.thumbnail)) {
            val image = bitmap(bytes)
            val top = image.getPixel(image.width / 2, image.height / 8)
            val bottom = image.getPixel(image.width / 2, image.height * 7 / 8)
            assertTrue(Color.red(top) > 200 && Color.blue(top) < 60)
            assertTrue(Color.blue(bottom) > 200 && Color.red(bottom) < 60)
        }
    }

    @Test
    fun aPhotoTakenOnItsSideIsTurnedUpright() = assertTurned()

    @Test
    @Config(sdk = [27])
    fun aPhotoTakenOnItsSideIsTurnedUprightOnAndroid8() = assertTurned()

    @Test
    fun theDateIsReadAndTheRestOfWhatTheCameraWroteIsGone() {
        val made = convert(TestPhotos.jpeg(exif = mapOf(
            ExifInterface.TAG_DATETIME_ORIGINAL to "2026:05:03 10:20:30",
            ExifInterface.TAG_DATETIME to "2026:05:04 10:20:30",
            ExifInterface.TAG_MAKE to "SecretCamera",
            ExifInterface.TAG_GPS_LATITUDE to "55/1,40/1,0/1", ExifInterface.TAG_GPS_LATITUDE_REF to "N",
            ExifInterface.TAG_GPS_LONGITUDE to "12/1,30/1,0/1", ExifInterface.TAG_GPS_LONGITUDE_REF to "E",
        )))

        assertEquals("2026:05:03 10:20:30", made.cameraDate)
        val jpeg = PhotoConverter.identification(File(folder.root, "photo"))
        assertEquals(0xff, jpeg.first().toInt() and 255)
        assertEquals(0xd8, jpeg[1].toInt() and 255)
        for (bytes in listOf(made.full, made.thumbnail, jpeg)) {
            assertFalse(ExifInterface(ByteArrayInputStream(bytes)).getLatLong(FloatArray(2)))
            val text = bytes.toString(Charsets.ISO_8859_1)
            assertFalse("EXIF" in text || "Exif" in text || "SecretCamera" in text || "XMP " in text)
        }
    }

    @Test
    fun theOtherDateIsUsedWhenTheCameraSavedOnlyThat() {
        assertEquals("2026:05:04 10:20:30",
            convert(TestPhotos.jpeg(exif = mapOf(ExifInterface.TAG_DATETIME to "2026:05:04 10:20:30"))).cameraDate)
        assertEquals(null, convert(TestPhotos.jpeg()).cameraDate)
    }

    @Test
    fun aVeryLargePhotoIsShrunkWhileItIsRead() {
        val made = convert(TestPhotos.png(16000, 12000))
        assertEquals(1600 to 1200, made.width to made.height)
    }

    @Test
    fun anImpossiblyLargeImageIsRefusedBeforeItIsUnpacked() {
        assertEquals(PhotoProblem.Unreadable, problem(TestPhotos.png(40_000, 40_000, pixels = false)))
    }

    @Test
    fun aDamagedPhotoIsUnreadableAndSomethingElseIsUnsupported() {
        val photo = TestPhotos.jpeg()
        assertEquals(PhotoProblem.Unreadable, problem(photo.copyOf(20)))
        assertEquals(PhotoProblem.Unreadable, problem(ByteArray(0)))
        assertEquals(PhotoProblem.Unsupported, problem("Not a photo at all".toByteArray()))
        assertEquals(PhotoProblem.Unsupported, problem("<svg xmlns='http://www.w3.org/2000/svg'/>".toByteArray()))
    }
}

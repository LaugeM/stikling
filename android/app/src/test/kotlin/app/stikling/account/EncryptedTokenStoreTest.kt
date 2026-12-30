package app.stikling.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
// Robolectric's Conscrypt stops the JDK from starting its own ciphers.
@ConscryptMode(ConscryptMode.Mode.OFF)
class EncryptedTokenStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val key = newKey()
    private val account = StoredAccount("secret-access", 42L, "secret-refresh", "Sam", "sam@example.com")

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private val file by lazy { File(folder.root, "account") }

    private fun store(secret: SecretKey = key) = EncryptedTokenStore(file, TokenCipher { secret })

    private fun assertSame(expected: StoredAccount, actual: StoredAccount?) {
        assertEquals(expected.accessToken, actual?.accessToken)
        assertEquals(expected.accessExpiresAt, actual?.accessExpiresAt)
        assertEquals(expected.refreshToken, actual?.refreshToken)
        assertEquals(expected.name, actual?.name)
        assertEquals(expected.email, actual?.email)
    }

    @Test
    fun aLeaveWithoutAnAnswerIsRememberedAcrossARestart() {
        store().save(account.copy(mainCollectionId = "shared", leaving = mapOf("shared" to 7L, "other" to 8L)))
        val saved = checkNotNull(store().load())
        assertEquals("shared", saved.mainCollectionId)
        assertEquals(mapOf("shared" to 7L, "other" to 8L), saved.leaving)
        assertTrue(StoredAccount.fromJson(account.toJson()).leaving.isEmpty())
    }

    @Test
    fun whatIsSavedComesBack() {
        store().save(account)
        assertSame(account, store().load())

        val nameless = StoredAccount("secret-access", 42L, "secret-refresh", null, null)
        store().clear()
        store().save(nameless)
        assertSame(nameless, store().load())
    }

    @Test
    fun aNewerSignInReplacesTheSavedOne() {
        // AtomicFile renames over the old file, which a Windows host can't do.
        assumeFalse(System.getProperty("os.name")!!.startsWith("Windows"))
        val rotated = account.copy(refreshToken = "rotated-refresh")

        store().save(account)
        store().save(rotated)

        assertSame(rotated, store().load())
    }

    @Test
    fun theFileHoldsNoTokenInTheClear() {
        store().save(account)

        val text = file.readBytes().toString(Charsets.ISO_8859_1)

        assertFalse(text.contains("secret-refresh"))
        assertFalse(text.contains("secret-access"))
        assertFalse(text.contains("sam@example.com"))
    }

    @Test
    fun sealingTheSameDataTwiceGivesDifferentBytes() {
        val cipher = TokenCipher { key }
        val plain = "the same".encodeToByteArray()

        assertFalse(cipher.seal(plain).contentEquals(cipher.seal(plain)))
    }

    @Test
    fun aSaveThatCannotReplaceTheFileThrows() {
        // A directory with something in it can't be renamed over, on any host.
        File(file, "in the way").apply { parentFile!!.mkdirs() }.writeText("x")

        assertThrows(Exception::class.java) { store().save(account) }
    }

    @Test
    fun aDamagedFileReadsAsSignedOut() {
        store().save(account)
        val sealed = file.readBytes()
        // The format byte, the IV, the ciphertext and the tag.
        for (position in listOf(0, 1, 20, sealed.lastIndex)) {
            file.writeBytes(sealed.clone().also { it[position] = (it[position].toInt() xor 1).toByte() })
            assertNull("byte $position", store().load())
        }
    }

    @Test
    fun anotherKeyReadsAsSignedOut() {
        store().save(account)

        assertNull(store(newKey()).load())
    }

    @Test
    fun aSignInThatCannotBeReadCountsAsEndedAndOneSignedOutByHandDoesNot() {
        assertFalse(store().hasEnded())
        store().save(account)
        assertNull(store(newKey()).load())
        assertTrue(store(newKey()).hasEnded())
        store().clear()
        assertFalse(store().hasEnded())
    }

    @Test
    fun anEndedSignInIsRememberedOnDiskUntilItIsCleared() {
        store().markEnded(true)
        store().markEnded(true)
        assertTrue(store().hasEnded())
        assertFalse(file.exists())
        store().markEnded(false)
        store().markEnded(false)
        assertFalse(store().hasEnded())
    }

    @Test
    fun nothingIsLoadedWithoutAFile() {
        assertNull(store().load())

        store().save(account)
        store().clear()

        assertNull(store().load())
        assertFalse(file.exists())
    }

    @Test
    fun theAccountAsTextShowsNoToken() {
        val text = account.toString()

        assertFalse(text.contains("secret-access"))
        assertFalse(text.contains("secret-refresh"))
    }
}

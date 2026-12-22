package app.stikling.account

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface TokenStore {
    /** Null when nobody is signed in, or the saved sign-in can't be read any more. */
    fun load(): StoredAccount?

    /** Returns only once the account is on disk. Throws when it isn't. */
    fun save(account: StoredAccount)

    fun clear()

    /** Only asked when [load] found nobody: true when the last sign-in ended without the person signing out. */
    fun hasEnded(): Boolean

    fun markEnded(ended: Boolean)
}

/**
 * Keeps the sign-in in one file, sealed with AES-GCM. The file lives in `noBackupFilesDir`, and
 * the manifest's backup rules leave out everything as well, so it never leaves the device.
 */
internal class EncryptedTokenStore(file: File, private val cipher: TokenCipher) : TokenStore {
    private val file = AtomicFile(file)

    // Empty, so it says nothing about who was signed in.
    private val endedMark = File(file.path + "-ended")

    override fun load(): StoredAccount? {
        if (!file.baseFile.exists()) return null
        // A key Android has dropped, or a damaged file, leaves the person signed out. The file is
        // kept: the next sign-in replaces it.
        return runCatching { StoredAccount.fromJson(cipher.open(file.readFully()).decodeToString()) }.getOrNull()
    }

    override fun save(account: StoredAccount) {
        val sealed = cipher.seal(account.toJson().encodeToByteArray())
        val out = file.startWrite()
        try {
            out.write(sealed)
            file.finishWrite(out) // flushes to disk before the rename
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
        // finishWrite only logs a failed rename, so read the file back to know it is there.
        if (!file.readFully().contentEquals(sealed)) throw IOException("The account file wasn't replaced.")
    }

    override fun clear() = file.delete()

    // An account file that can't be read is a sign-in that ended too.
    override fun hasEnded() = endedMark.exists() || file.baseFile.exists()

    override fun markEnded(ended: Boolean) {
        if (ended) FileOutputStream(endedMark).use { it.fd.sync() } else endedMark.delete()
    }
}

/**
 * AES-GCM with a fresh IV for each write: a version byte, the 12-byte IV, then the ciphertext
 * and tag. On the phone the key is made and kept in the Android Keystore and never leaves it.
 * Tests pass a plain key, since Robolectric has no Keystore.
 */
internal class TokenCipher(private val key: () -> SecretKey) {
    fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(AAD)
        val iv = cipher.iv
        check(iv.size == IV_BYTES)
        return byteArrayOf(FORMAT) + iv + cipher.doFinal(plain)
    }

    fun open(sealed: ByteArray): ByteArray {
        require(sealed.size > 1 + IV_BYTES && sealed[0] == FORMAT) { "Not a sealed account file." }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed, 1, IV_BYTES))
        cipher.updateAAD(AAD)
        return cipher.doFinal(sealed, 1 + IV_BYTES, sealed.size - 1 - IV_BYTES)
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FORMAT: Byte = 1
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private val AAD = "stikling-account".encodeToByteArray()
        private const val KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "stikling-account"

        fun keystore() = TokenCipher(::keystoreKey)

        @Synchronized
        private fun keystoreKey(): SecretKey {
            val keys = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            (keys.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            // No user authentication: the widget and background work need tokens while the
            // phone is locked.
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
            generator.init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return generator.generateKey()
        }
    }
}

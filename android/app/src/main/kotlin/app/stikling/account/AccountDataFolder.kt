package app.stikling.account

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import app.stikling.BuildConfig
import app.stikling.StiklingApplication
import app.stikling.core.sync.AccountDataExport
import app.stikling.photos.PhotoInbox
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Only a name and MIME type read from the published document can confirm a saved ZIP. */
internal sealed interface AccountZipReceipt {
    data class Confirmed(val name: String) : AccountZipReceipt
    data object CheckFolder : AccountZipReceipt
}

private const val ZIP_MIME = "application/zip"

/** Selected with ACTION_OPEN_DOCUMENT_TREE, without taking a lasting directory grant. */
internal interface AccountDataFolder<D : Any> {
    fun createTemporary(name: String): D
    fun canPublish(document: D, temporaryName: String): Boolean
    fun open(document: D): OutputStream
    fun publish(document: D, name: String): AccountZipReceipt
    fun remove(document: D)
}

internal class CannotSaveAccountData : IOException()

internal class PickedAccountFolder(private val resolver: ContentResolver, private val tree: Uri) : AccountDataFolder<Uri> {
    private val id = DocumentsContract.getTreeDocumentId(tree)
    private val parent = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    override fun createTemporary(name: String): Uri =
        DocumentsContract.createDocument(resolver, parent, ZIP_MIME, name) ?: throw CannotSaveAccountData()

    override fun canPublish(document: Uri, temporaryName: String): Boolean =
        resolver.query(document, arrayOf(OpenableColumns.DISPLAY_NAME, Document.COLUMN_FLAGS), null, null)?.use {
            // Some providers add the extension for the MIME type. The independent "partial-"
            // prefix is visible even then; never open an ordinary finished-looking name.
            it.moveToFirst() && it.getString(0) in setOf(temporaryName, "$temporaryName.zip",
                temporaryName.removeSuffix(".partial") + ".zip") && it.getInt(1) and Document.FLAG_SUPPORTS_RENAME != 0
        } == true

    override fun open(document: Uri): OutputStream =
        resolver.openOutputStream(document, "wt") ?: throw CannotSaveAccountData()

    override fun publish(document: Uri, name: String): AccountZipReceipt {
        // No list-then-rename. A directory result may be stale, partial, or change immediately.
        // The requested final name has a fresh 122-bit UUID, independent of the temporary name.
        // SAF does not offer a general rename-if-absent operation.
        val actual = try {
            val final = DocumentsContract.renameDocument(resolver, document, name) ?: return AccountZipReceipt.CheckFolder
            resolver.query(final, arrayOf(OpenableColumns.DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null, null)?.use {
                if (it.moveToFirst() && it.getString(1).equals(ZIP_MIME, ignoreCase = true)) it.getString(0) else null
            }
        } catch (_: Exception) { null }
        // The provider can choose a different name, or take access away after renaming.
        // The complete document stays put; do not guess its name, delete it or invite a duplicate.
        return if (actual != null && !actual.startsWith("partial-", ignoreCase = true) && actual.endsWith(".zip", ignoreCase = true))
            AccountZipReceipt.Confirmed(actual) else AccountZipReceipt.CheckFolder
    }

    override fun remove(document: Uri) { DocumentsContract.deleteDocument(resolver, document) }
}

/** Only a fresh .partial is opened. Process death needs no finally block to keep a broken ZIP
 * out of the user's files. Providers without safe publication are declined before the write. */
internal suspend fun <D : Any> saveAccountZip(
    folder: AccountDataFolder<D>, name: String,
    write: suspend (OutputStream) -> Unit, ifCurrent: suspend (() -> Unit) -> Unit,
): AccountZipReceipt {
    val temporary = "partial-stikling-data-${UUID.randomUUID()}.partial"
    val part = folder.createTemporary(temporary)
    var saved: AccountZipReceipt? = null
    try {
        if (!folder.canPublish(part, temporary)) throw CannotSaveAccountData()
        folder.open(part).use { write(it) }
        currentCoroutineContext().ensureActive()
        ifCurrent {
            val uniqueName = "${name.removeSuffix(".zip")}-${UUID.randomUUID()}.zip"
            saved = folder.publish(part, uniqueName)
        }
        return checkNotNull(saved)
    } finally {
        if (saved == null) try { folder.remove(part) } catch (_: Exception) { /* Still has its partial name. */ }
    }
}

private val exportHttp by lazy {
    HttpClient(Android) {
        followRedirects = false
        engine { connectTimeout = 15_000; socketTimeout = 60_000 }
    }
}

/** Does [work], and stops it as soon as [signedOut] returns, also while it waits for an answer from the server. */
internal suspend fun <T> untilSignedOut(signedOut: suspend () -> Unit, work: suspend () -> T): T = coroutineScope {
    val result = async { work() }
    val watch = launch {
        signedOut()
        result.cancel()
    }
    try { result.await() } finally { watch.cancel() }
}

internal suspend fun downloadAccountData(app: StiklingApplication, session: AccountSession, login: Login, tree: Uri): AccountZipReceipt {
    if (tree.scheme != ContentResolver.SCHEME_CONTENT || !DocumentsContract.isTreeUri(tree) ||
        tree.authority?.substringAfterLast('@') == PhotoInbox.authority(app)) throw CannotSaveAccountData()
    app.sync.beforeAccountDownload(login)
    session.ifCurrent(login) { }
    val api = AccountDataExport(exportHttp, AccountConfig.API_BASE, AccountConfig.ISSUER, BuildConfig.VERSION_CODE,
        { session.accessToken(login) }, { rejected, retried -> session.unauthorized(login, rejected, retried) })
    return untilSignedOut({ app.sync.state.first { it.accountLogin !== login } }) {
        saveAccountZip(PickedAccountFolder(app.contentResolver, tree), "stikling-data-${LocalDate.now()}.zip",
            write = { output ->
                api.writeTo { bytes, count ->
                    if (app.sync.state.value.accountLogin !== login) throw CancellationException()
                    output.write(bytes, 0, count)
                }
            }, ifCurrent = { rename -> session.ifCurrent(login) { currentCoroutineContext().ensureActive(); rename() } })
    }
}

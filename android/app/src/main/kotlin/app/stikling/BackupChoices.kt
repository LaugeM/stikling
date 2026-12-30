package app.stikling

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow

internal data class BackupOptions(
    val readable: Boolean = true, val small: Boolean = false, val folder: Uri? = null, val name: String? = null,
)

/** A folder chosen for one collection must never receive a different collection's backups. */
internal class BackupChoices(private val app: Context, space: String) {
    private val prefs = app.getSharedPreferences("backup-options", Context.MODE_PRIVATE)
    private val key = "tree-$space"
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    val options = MutableStateFlow(BackupOptions(
        prefs.getBoolean("readable", true), prefs.getBoolean("small", false),
        prefs.getString(key, null)?.let(Uri::parse), prefs.getString("name-$key", null),
    ))

    fun set(readable: Boolean, small: Boolean) {
        prefs.edit { putBoolean("readable", readable); putBoolean("small", small) }
        options.value = options.value.copy(readable = readable, small = small)
    }

    fun folder(uri: Uri?) {
        val old = options.value.folder
        val resolver = app.contentResolver
        val name = uri?.let {
            val parent = DocumentsContract.buildDocumentUriUsingTree(it, DocumentsContract.getTreeDocumentId(it))
            val title = resolver.query(parent, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
            resolver.takePersistableUriPermission(it, flags)
            title ?: DocumentsContract.getTreeDocumentId(it)
        }
        prefs.edit { putString(key, uri?.toString()); putString("name-$key", name) }
        options.value = options.value.copy(folder = uri, name = name)
        if (old != null && prefs.all.none { it.key.startsWith("tree-") && it.value == old.toString() }) {
            runCatching { resolver.releasePersistableUriPermission(old, flags) }
        }
    }
}

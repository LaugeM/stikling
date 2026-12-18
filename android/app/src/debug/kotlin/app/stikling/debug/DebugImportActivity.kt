package app.stikling.debug

import android.annotation.SuppressLint
import android.os.Bundle
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import app.stikling.StiklingApplication
import app.stikling.core.backup.BackupFile
import app.stikling.core.backup.BackupRestore
import app.stikling.core.storage.MainSpaces
import java.io.File
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/**
 * In debug builds only: restores a backup's `data.json` from `files/debug-import` into the app's
 * records, so the screens can be tried with something in them. See android/README.md.
 */
class DebugImportActivity : ComponentActivity() {
    // Only a developer sees this, so the text stays in English here
    @SuppressLint("SetTextI18n")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val view = TextView(this).apply {
            fitsSystemWindows = true
            setPadding(48, 48, 48, 48)
            text = "Importing"
        }
        setContentView(view)
        lifecycleScope.launch { view.text = import() }
    }

    private suspend fun import(): String = withContext(Dispatchers.Default) {
        val source = File(filesDir, "debug-import/data.json")
        if (!source.isFile) return@withContext "There is no debug-import/data.json in the app's files."
        try {
            val zone = TimeZone.currentSystemDefault()
            val store = (application as StiklingApplication).records.open()
            val counts = BackupRestore.restore(
                store,
                BackupFile.read(source.readText(), zone),
                MainSpaces.collection,
                MainSpaces.person,
                Clock.System.now(),
                zone,
            ).counts
            "Imported.\n$counts"
        } catch (e: Exception) {
            "The import failed: ${e.message}"
        }
    }
}

package app.stikling.calendar

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.util.AtomicFile
import app.stikling.core.calendar.CalendarAddress
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest

/** Only fingerprints of retired links may wait for window focus. Never persist clipboard contents. */
internal class CalendarClipboard(private val context: Context) {
    private val pending = AtomicFile(File(context.noBackupFilesDir, "calendar-clip-cleanup"))

    private fun fingerprint(text: String) = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).toHexString()

    private fun read(): Set<String> = try {
        pending.readFully().decodeToString().lines().filter { it.length == 64 }.toSet()
    } catch (_: FileNotFoundException) { emptySet() }

    @Synchronized fun retire(address: CalendarAddress) {
        val hash = fingerprint(address.https)
        try {
            val old = read()
            if (hash !in old) {
                val out = pending.startWrite()
                try { out.write((old + hash).joinToString("\n").encodeToByteArray()); pending.finishWrite(out) }
                catch (e: Exception) { pending.failWrite(out); throw e }
            }
        } catch (_: Exception) {
            // Even a full disk must not block sign-out or prevent clearing a currently readable clip.
        }
        tryClear(focused = false, justRetired = hash)
    }

    @Synchronized fun onFocus() = tryClear(focused = true)

    private fun tryClear(focused: Boolean, justRetired: String? = null) {
        if (justRetired == null && !pending.baseFile.exists()) return
        try {
            val manager = context.getSystemService(ClipboardManager::class.java)
            val clip = manager.primaryClip
            if (clip == null && !focused) return // no permission while in the background is not proof of an empty clip
            val only = clip?.takeIf { it.itemCount == 1 }?.getItemAt(0)
            val text = only?.takeIf { it.uri == null && it.intent == null && it.htmlText == null }?.text
            val hash = text?.let { fingerprint(it.toString()) }
            if (hash != null && (hash == justRetired || hash in read())) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) manager.clearPrimaryClip()
                else manager.setPrimaryClip(ClipData.newPlainText("", ""))
            }
            pending.delete() // an unrelated value must not be changed, now or later
        } catch (_: Exception) {
            // A background sign-out or a locked device can deny clipboard access. Retry at the next focus.
        }
    }
}

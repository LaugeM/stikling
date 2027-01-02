package app.stikling.calendar

import android.util.AtomicFile
import app.stikling.account.AccountConfig
import app.stikling.core.calendar.CalendarAddress
import java.io.File
import java.io.FileNotFoundException
import org.json.JSONObject

/** Device-private, outside records, exports, Android backup and device transfer. Never write the URL to logs. */
internal class CalendarDevice(noBackupDir: File) {
    private val file = AtomicFile(File(noBackupDir, "calendar-on-device"))

    @Synchronized fun clear() { file.delete() }

    private fun read(person: String): JSONObject {
        val bytes = try { file.readFully() } catch (_: FileNotFoundException) { return JSONObject() }
        val value = JSONObject(bytes.decodeToString())
        return value.takeIf { it.optString("person") == person } ?: JSONObject()
    }

    private fun update(person: String, edit: JSONObject.() -> Unit) {
        val value = read(person)
        value.put("person", person)
        value.edit()
        val bytes = value.toString().encodeToByteArray()
        val out = file.startWrite()
        try {
            out.write(bytes)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
        check(file.readFully().contentEquals(bytes)) { "Calendar settings were not saved." }
    }

    @Synchronized fun link(person: String): CalendarAddress? {
        val token = read(person).optString("link").takeIf { it.isNotEmpty() } ?: return null
        return CalendarAddress.fromToken(AccountConfig.API_BASE, token)
    }

    /** Keep the previous credential privately, but never offer it while the remote outcome is unknown. */
    @Synchronized fun begin(person: String, on: Boolean) = update(person) {
        val known = optString("link").takeIf { it.isNotEmpty() }
        if (known == null) remove("previous") else put("previous", known)
        remove("link")
        remove("sent")
        put("wanted", on)
    }

    /** A pre-operation HTTP refusal proves that this request did not replace or deactivate the prior credential. */
    @Synchronized fun rejected(person: String) = update(person) {
        optString("previous").takeIf { it.isNotEmpty() }?.let { put("link", it) }
        remove("previous")
        remove("wanted")
    }

    /** DELETE succeeded; the local preference half can still be outstanding. */
    @Synchronized fun removed(person: String) = update(person) { remove("previous"); remove("link") }

    @Synchronized fun wanted(person: String): Boolean? = read(person).let { if (it.has("wanted")) it.getBoolean("wanted") else null }

    /** Never promote a possibly obsolete credential just because a boolean GET completed. */
    @Synchronized fun settled(person: String) = update(person) { remove("wanted"); remove("previous") }

    @Synchronized fun replace(person: String, address: CalendarAddress) = update(person) {
        put("link", address.https.substringAfterLast('/').removeSuffix(".ics"))
        remove("previous")
        remove("sent")
    }

    @Synchronized fun stamp(person: String): String? = read(person).optString("sent").takeIf(String::isNotEmpty)

    @Synchronized fun setStamp(person: String, stamp: String?) = update(person) {
        if (stamp == null) remove("sent") else put("sent", stamp)
    }
}

package app.stikling.calendar

import android.util.AtomicFile
import app.stikling.account.AccountConfig
import app.stikling.core.calendar.CalendarAddress
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** Device-private, outside records, exports, Android backup and device transfer. Never write the URL to logs. */
internal class CalendarDevice(noBackupDir: File, private val retire: (CalendarAddress) -> Unit = {}) {
    private val changes = MutableStateFlow(0L)
    val version = changes.asStateFlow()
    private val file = AtomicFile(File(noBackupDir, "calendar-on-device"))

    @Synchronized fun clear() {
        // A corrupt old file must not prevent sign-out.
        val old = runCatching { contents() }.getOrNull()
        try {
            old?.let { retireKnown(it) }
        } finally {
            file.delete()
            if (old?.has("link") == true) changes.value++
        }
    }

    private fun contents(): JSONObject {
        val bytes = try { file.readFully() } catch (_: FileNotFoundException) { return JSONObject() }
        return JSONObject(bytes.decodeToString())
    }

    private fun read(person: String) = contents().takeIf { it.optString("person") == person } ?: JSONObject()

    private fun retireKnown(value: JSONObject) {
        for (field in listOf("link", "previous", "held")) {
            val token = value.optString(field).takeIf { it.isNotEmpty() } ?: continue
            val address = runCatching { CalendarAddress.fromToken(AccountConfig.API_BASE, token) }.getOrNull() ?: continue
            retire(address)
        }
    }

    private fun update(person: String, edit: JSONObject.() -> Unit) {
        val value = read(person)
        val before = value.optString("link")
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
        if (value.optString("link") != before) changes.value++
    }

    @Synchronized fun link(person: String): CalendarAddress? {
        val token = read(person).optString("link").takeIf { it.isNotEmpty() } ?: return null
        return CalendarAddress.fromToken(AccountConfig.API_BASE, token)
    }

    /** A settings disagreement alone is not proof that the sole copy of a token is invalid. */
    @Synchronized fun candidate(person: String): CalendarAddress? {
        val row = read(person)
        val token = row.optString("link").ifEmpty { if (row.has("wanted")) "" else row.optString("held") }.takeIf { it.isNotEmpty() } ?: return null
        return CalendarAddress.fromToken(AccountConfig.API_BASE, token)
    }

    @Synchronized fun holdAddress(person: String) {
        if (link(person) == null) return
        update(person) { retireKnown(this); put("held", getString("link")); remove("link") }
    }

    /** Called only after checking BOTH current personal settings and the issuer's HEAD. */
    @Synchronized fun releaseAddress(person: String) {
        if (!read(person).has("held")) return
        update(person) { put("link", getString("held")); remove("held") }
    }

    /** Keep the previous credential privately, but never offer it while the remote outcome is unknown. */
    @Synchronized fun begin(person: String, on: Boolean) = update(person) {
        retireKnown(this)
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
    @Synchronized fun removed(person: String) = update(person) { remove("previous"); remove("link"); remove("held") }

    /** Positive evidence that the cached address is obsolete. Do not lose an outstanding activation intent. */
    @Synchronized fun forgetAddress(person: String) {
        val known = read(person)
        if (!known.has("link") && !known.has("held") && !known.has("previous") && !known.has("sent")) return
        retireKnown(known)
        update(person) { remove("link"); remove("held"); remove("previous"); remove("sent") }
    }

    @Synchronized fun wanted(person: String): Boolean? = read(person).let { if (it.has("wanted")) it.getBoolean("wanted") else null }

    /** Never promote a possibly obsolete credential just because a boolean GET completed. */
    @Synchronized fun settled(person: String) = update(person) { remove("wanted"); remove("previous"); remove("held") }

    @Synchronized fun replace(person: String, address: CalendarAddress) = update(person) {
        remove("held")
        put("link", address.https.substringAfterLast('/').removeSuffix(".ics"))
        remove("previous")
        remove("sent")
    }

    @Synchronized fun stamp(person: String): String? = read(person).optString("sent").takeIf(String::isNotEmpty)

    @Synchronized fun setStamp(person: String, stamp: String?) = update(person) {
        if (stamp == null) remove("sent") else put("sent", stamp)
    }
}

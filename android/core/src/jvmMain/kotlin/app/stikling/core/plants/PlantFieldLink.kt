package app.stikling.core.plants

import app.stikling.core.fields.FieldKind
import java.net.IDN
import java.net.URI
import java.net.URISyntaxException

/** The browser target and the short label are deliberately different, as in OwnFieldValues.ShortAddress. */
class PlantFieldLink private constructor(val address: String, val label: String) {
    companion object {
        /** Parsing is local. Never infer a scheme here, resolve a host, or open a page while rendering. */
        fun from(field: PlantFieldValue): PlantFieldLink? {
            if (field.kind != FieldKind.Text || !field.isLink) return null
            val stored = field.stored.trim()
            val scheme = stored.substringBefore("://", "").lowercase()
            if (scheme != "http" && scheme != "https") return null
            if (stored.any { it.isISOControl() || it == '\\' } || !Charsets.UTF_8.newEncoder().canEncode(stored)) return null
            val afterScheme = stored.substringAfter("://")
            val authority = afterScheme.takeWhile { it !in "/?#" }
            // Do not turn a misleading username (or password) in front of the real host into a button.
            if (authority.isEmpty() || '@' in authority) return null
            val tail = escapedTail(afterScheme.drop(authority.length))
            return try {
                // IDN.toASCII is only a syntax check: its older rules turn e.g. straße into strasse.
                // Keep the IRI host in the actual target, like Uri.AbsoluteUri on the web.
                val checkedAuthority = if (authority.startsWith('[')) authority else {
                    val name = authority.substringBefore(':')
                    if (name.isEmpty()) return null
                    IDN.toASCII(name, IDN.USE_STD3_ASCII_RULES) + authority.drop(name.length)
                }
                val uri = URI("$scheme://$checkedAuthority$tail").parseServerAuthority()
                if (uri.host.isNullOrEmpty() || authority.endsWith(':') || uri.port !in -1..65535) return null
                val label = (if (afterScheme.startsWith("www.", true)) afterScheme.drop(4) else afterScheme).trimEnd('/')
                PlantFieldLink(URI("$scheme://$authority$tail").toString(), label.ifBlank { authority })
            } catch (_: IllegalArgumentException) {
                null // The internationalized host can't be represented as a legal domain.
            } catch (_: URISyntaxException) {
                null
            }
        }

        // URI.toASCIIString normalizes Unicode to NFC. Escape the original UTF-8 bytes instead:
        // two differently encoded paths can name different pages. Existing % escapes stay untouched.
        private fun escapedTail(value: String): String = buildString {
            for (byte in value.encodeToByteArray()) {
                val n = byte.toInt() and 0xff
                if (n in 0x21..0x7e) append(n.toChar())
                else {
                    append('%')
                    append(hex[n ushr 4])
                    append(hex[n and 0x0f])
                }
            }
        }

        private const val hex = "0123456789ABCDEF"
    }
}

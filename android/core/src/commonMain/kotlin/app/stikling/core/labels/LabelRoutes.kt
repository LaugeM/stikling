package app.stikling.core.labels

import app.stikling.core.model.DotNetText
import app.stikling.core.sync.guid
import io.ktor.http.*

/** Only internal navigation paths are returned; reading a label never opens a URL or reads the network. */
object LabelRoutes {
    const val defaultBase = "https://stikling.app/"

    internal fun guidInput(raw: String, wrappers: Boolean = false): String? {
        var s = DotNetText.trim(raw)
        if (wrappers && ((s.startsWith('{') && s.endsWith('}')) || (s.startsWith('(') && s.endsWith(')')))) {
            s = s.substring(1,s.length - 1)
            // Braced and parenthesized Guid formats include the dashes.
            return guid(s)
        }
        if (s.length == 32) s = listOf(s.substring(0,8),s.substring(8,12),s.substring(12,16),s.substring(16,20),s.substring(20)).joinToString("-")
        return guid(s)
    }

    fun parseCode(raw: String?): String? = raw?.let { guidInput(it) }?.takeUnless { it == "00000000-0000-0000-0000-000000000000" }

    private fun absolute(raw: String): Url? {
        val s = DotNetText.trim(raw)
        if (!s.startsWith("https://", true) && !s.startsWith("http://", true)) return null
        if (s.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').isEmpty()) return null
        return try { Url(s).takeIf { it.host.isNotEmpty() } } catch (_: IllegalArgumentException) { null }
    }

    /**
     * Uri.AbsolutePath in Core turns percent-escaped unreserved ASCII characters back into letters,
     * digits or punctuation. Ktor keeps those escapes in encodedPath. Decode those characters once,
     * not percent, slashes or other reserved characters that would change the path's structure.
     */
    private fun path(uri: Url): String {
        val encoded = uri.encodedPath
        return buildString(encoded.length) {
            var i = 0
            while (i < encoded.length) {
                val c = encoded[i]
                if (c == '%' && i + 2 < encoded.length) {
                    val hi = encoded[i+1].digitToIntOrNull(16)
                    val lo = encoded[i+2].digitToIntOrNull(16)
                    if (hi != null && lo != null) {
                        val decoded = (hi * 16 + lo).toChar()
                        if (decoded in 'a'..'z' || decoded in 'A'..'Z' || decoded in '0'..'9' || decoded in "-._~") {
                            append(decoded)
                            i += 3
                            continue
                        }
                    }
                }
                append(c)
                i++
            }
        }
    }

    private fun directory(uri: Url): String = path(uri).let { if (it.endsWith('/')) it else "$it/" }

    fun forId(id: String, base: String = defaultBase): String {
        val uri = requireNotNull(absolute(base))
        val code = requireNotNull(guidInput(id)).replace("-","").uppercase()
        val authority = uri.host.uppercase() + (if (uri.port != uri.protocol.defaultPort) ":" + uri.port else "")
        return uri.protocol.name.uppercase() + "://" + authority + directory(uri) + "L/" + code
    }

    /** A repeated bad read does not restart the visible three-second notice. This only describes the next action. */
    fun scan(text: String, shownNotice: String?, base: String = defaultBase): ScanDecision {
        val path = appPath(text,base)
        return when {
            path != null -> ScanDecision.Replace(path)
            text == shownNotice -> ScanDecision.KeepNotice
            else -> ScanDecision.ShowNotice
        }
    }

    fun appPath(scanned: String?, base: String = defaultBase): String? {
        val uri = scanned?.let(::absolute) ?: return null
        val app = absolute(base) ?: return null
        val prefix = when {
            uri.host.equals("stikling.app", true) -> "/"
            uri.host.equals(app.host, true) -> directory(app)
            else -> return null
        }
        val path = path(uri)
        if (!path.startsWith(prefix,true)) return null
        val parts = path.substring(prefix.length).trimEnd('/').split('/')
        if (parts.size != 2) return null
        val id = parseCode(parts[1]) ?: return null
        return when (val kind = parts[0].lowercase()) {
            "l" -> "l/" + id.replace("-","")
            "plants", "propagations" -> "$kind/$id"
            else -> null
        }
    }
}


sealed interface ScanDecision {
    data class Replace(val path: String): ScanDecision
    data object KeepNotice: ScanDecision
    data object ShowNotice: ScanDecision
    companion object { const val noticeMillis = 3_000 }
}

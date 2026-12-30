package app.stikling.edits

import java.util.UUID

/** A restored opening and unchanged input mean retry. An intentional edit or a new opening is a new entry. */
internal fun submissionKey(opening: String, typed: String): String =
    UUID.nameUUIDFromBytes("$opening|$typed".encodeToByteArray()).toString()

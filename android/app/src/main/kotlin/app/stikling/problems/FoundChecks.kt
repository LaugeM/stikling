package app.stikling.problems

/** Only the person's taps belong to this draft. Untouched boxes follow the latest case, even after rotation. */
internal data class FoundChecks(val on: Set<String> = emptySet(), val off: Set<String> = emptySet()) {
    fun checked(found: Set<String>) = found + on - off

    fun pick(id: String, yes: Boolean, found: Set<String>) = FoundChecks(
        if (yes && id !in found) on + id else on - id,
        if (!yes && id in found) off + id else off - id,
    )

    fun changes(shown: Set<String>) = on.filter { it in shown } to off.filter { it in shown }
}

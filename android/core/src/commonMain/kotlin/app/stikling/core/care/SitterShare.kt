package app.stikling.core.care

/** Keep the editor's room-based walk intact; its headings are not public when places are hidden. */
fun SitterPage.forSitter(words: SitterWords): SitterPage {
    if (!choices.hidePlaces) return copy(candidates = emptyList())
    val heading = words.text(sitterResource("SitterListTitle"))
    val cards = mutableMapOf<Pair<Boolean, String>, SitterCard>()
    fun publicGroups(groups: List<SitterGroup>): List<SitterGroup> {
        val listed = groups.flatMap { it.cards }.map { card ->
            cards.getOrPut(card.candidate.isPlant to card.candidate.id) {
                card.copy(candidate = card.candidate.copy(place = null), room = null, spot = null, place = null)
            }
        }
        return if (listed.isEmpty()) emptyList() else listOf(SitterGroup(heading, listed))
    }
    return copy(candidates = emptyList(), groups = publicGroups(groups), byVisit = byVisit.map { it.copy(groups = publicGroups(it.groups)) })
}

/** Plain text for an explicit share or copy action. Nothing is sent from core. */
fun SitterPage.shareText(words: SitterWords): String = forSitter(words).publicText(words)

private fun SitterPage.publicText(words: SitterWords): String = buildString {
    fun t(key: String, vararg args: String) = words.text(sitterResource(key), *args)
    appendLine(title)
    if (header.isNotEmpty()) appendLine(header)
    generalNote?.let { appendLine(); appendLine(it) }
    appendLine(); appendLine(t("SitterHeading"))
    box.check.forEach { appendLine(it) }
    if (box.steps.isNotEmpty()) {
        appendLine(); appendLine(t("SitterStepsHeading"))
        box.steps.forEach { (name, body) -> appendLine(if (name == null) body else name + ": " + body) }
        box.topUp?.let { appendLine(it) }
    }
    if (choices.layout != SitterLayout.Labels && hasDates) {
        for (visit in byVisit) {
            appendLine(); appendLine(t("SitterTextVisit", words.day(visit.day, true), visit.count.toString()))
            for (g in visit.groups) {
                appendLine(g.heading)
                for (card in g.cards) appendLine("[ ] " + card.label + (card.spot?.let { " (" + it + ")" } ?: ""))
            }
        }
    }
    for (g in groups) {
        appendLine(); appendLine(g.heading.uppercase())
        for (card in g.cards) {
            appendLine(); appendLine(card.label + (card.species?.let { " (" + it + ")" } ?: ""))
            card.place?.let { appendLine(t("SitterTextWhere", it)) }
            card.how?.let { appendLine(t("SitterTextHow", it)) }
            listOfNotNull(card.water, card.meter, card.weight, card.pace, card.help).forEach { appendLine(it) }
            card.note?.let { appendLine(t("SitterTextNote", it)) }
            if (card.checkNote != null) appendLine(card.checkNote)
            else if (choices.layout == SitterLayout.Labels)
                appendLine(t("SitterTextCheckOn", card.visits.joinToString(", ") { words.day(it, true) }))
        }
    }
}.trimEnd() + "\n"

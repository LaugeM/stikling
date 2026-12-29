package app.stikling.crosses

internal data class BreedingRoute(val name: String, val id: String? = null, val pod: String? = null,
    val donor: String? = null, val stored: String? = null, val cross: String? = null,
    val another: Boolean = false, val ids: String? = null)

/** Only paths produced by the local screens are destinations. These never open a URL. */
internal fun breedingPagePath(path: String): BreedingRoute? {
    val parts = path.removePrefix("/").substringBefore('?').split('/')
    val args = path.substringAfter('?', "").split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
    val book = parts.first()
    val id = parts.getOrNull(1)?.takeIf { it.isNotBlank() && it !in setOf(".", "..") && it.none { c -> c in "#|:" } }
    if (parts.size == 1) return when (book) {
        "crosses" -> BreedingRoute("crosses")
        "seedlots" -> BreedingRoute("lots")
        "pollen" -> BreedingRoute("pollen")
        else -> null
    }
    if (id == null) return null
    if (parts.size == 2 && id == "new") return when (book) {
        "crosses" -> BreedingRoute("crossEdit", pod = args["pod"], donor = args["pollen"], stored = args["stored"])
        "seedlots" -> BreedingRoute("lotEdit", cross = args["cross"], another = args["another"] == "true")
        "pollen" -> BreedingRoute("pollenEdit", pod = args["plant"])
        else -> null
    }
    if (parts.size == 2) return when (book) {
        "crosses" -> BreedingRoute("cross", id)
        "seedlots" -> BreedingRoute("lot", id)
        else -> null
    }
    if (parts.size != 3 || id == "new") return null
    return when (book to parts.last()) {
        "crosses" to "edit" -> BreedingRoute("crossEdit", id)
        "crosses" to "pair" -> BreedingRoute("pair", id)
        "crosses" to "compare" -> BreedingRoute("compare", id, ids = args["ids"])
        "seedlots" to "edit" -> BreedingRoute("lotEdit", id)
        "pollen" to "edit" -> BreedingRoute("pollenEdit", id)
        else -> null
    }
}

/** Translate the cross book's web-shaped links into the same local stack as a plant or propagation. */
internal fun breedingDestination(path: String, newFormId: () -> String): String? {
    val local = path.removePrefix("/")
    if (breedingPagePath(local) != null) return "breeding:$local"
    if (local.startsWith("propagations/new?lot=")) {
        val lot = local.substringAfter('=').takeIf { it.isNotBlank() && it.none { c -> c in "/?&#|:" } } ?: return null
        return "sow:$lot|${newFormId()}"
    }
    val pieces = local.split('/')
    if (pieces.size != 2 || pieces[1].isBlank() || pieces[1].any { it in "?#|:" }) return null
    return when (pieces[0]) {
        "plants" -> "plant:${pieces[1]}"
        "propagations" -> "propagation:${pieces[1]}"
        "sellers" -> "breedingSeller:${pieces[1]}"
        else -> null
    }
}

/** The comparison's explicit “Back to cross” link is a return, never another detail page. */
internal fun returningToComparedCross(path: String, href: String): Boolean {
    val from = breedingPagePath(path) ?: return false
    val to = breedingPagePath(href) ?: return false
    return from.name == "compare" && to.name == "cross" && from.id == to.id
}

/** How many pages at the top of [pages] are about the record that [path] removed. Below them is where it was opened from. */
internal fun pagesOfRemoved(pages: List<String>, path: String): Int {
    fun record(of: String) = breedingPagePath(of)?.id?.let { of.removePrefix("/").substringBefore('/') to it }
    val gone = record(path) ?: return 1
    return pages.takeLastWhile { it.startsWith("breeding:") && record(it.removePrefix("breeding:")) == gone }.size.coerceAtLeast(1)
}

/** Close completed forms; discard invalid comparisons; other read-only links push once. */
internal fun followBreedingLink(
    path: String, href: String, newFormId: () -> String, push: (String) -> Unit,
    close: (String?) -> Unit, previousPage: String? = null,
) {
    val target = breedingDestination(href, newFormId) ?: return
    if (target == "breeding:$path") return
    when {
        returningToComparedCross(path, href) -> close(target.takeUnless { it == previousPage })
        path.substringBefore('?').endsWith("/new") && target.startsWith("breeding:") -> close(target)
        else -> push(target)
    }
}

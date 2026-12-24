package app.stikling.core.tags

import app.stikling.core.today.compareNames

internal actual fun tagNameOrder(danish: Boolean): Comparator<String> = Comparator { a, b -> compareNames(a, b, danish) }

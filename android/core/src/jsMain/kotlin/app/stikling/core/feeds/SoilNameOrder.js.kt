package app.stikling.core.feeds

private val englishSoilOrder = js("new Intl.Collator('en-US', { sensitivity: 'accent', ignorePunctuation: false })")
private val danishSoilOrder = js("new Intl.Collator('da-DK', { sensitivity: 'accent', ignorePunctuation: false })")

internal actual fun soilNameOrder(danish: Boolean): Comparator<String> {
    val collator = if (danish) danishSoilOrder else englishSoilOrder
    return Comparator { a, b -> collator.compare(a, b) as Int }
}

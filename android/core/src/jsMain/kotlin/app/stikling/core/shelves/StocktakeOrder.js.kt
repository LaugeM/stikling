package app.stikling.core.shelves

private val englishStocktakeOrder = js("new Intl.Collator('en-US', { sensitivity: 'accent', ignorePunctuation: false })")
private val danishStocktakeOrder = js("new Intl.Collator('da-DK', { sensitivity: 'accent', ignorePunctuation: false })")

internal actual fun stocktakeNameOrder(danish: Boolean): Comparator<String> {
    val collator = if (danish) danishStocktakeOrder else englishStocktakeOrder
    return Comparator { a, b -> collator.compare(a, b) as Int }
}

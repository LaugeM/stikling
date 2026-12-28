package app.stikling.core.model

private val englishOrder = js("new Intl.Collator('en-US', { sensitivity: 'accent', ignorePunctuation: false })")
private val danishOrder = js("new Intl.Collator('da-DK', { sensitivity: 'accent', ignorePunctuation: false })")

internal actual fun displayNameOrder(danish: Boolean): Comparator<String> {
    val collator = if (danish) danishOrder else englishOrder
    return Comparator { a, b -> collator.compare(a, b) as Int }
}

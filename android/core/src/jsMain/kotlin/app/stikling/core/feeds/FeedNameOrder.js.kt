package app.stikling.core.feeds

private val englishFeedOrder = js("new Intl.Collator('en-US', { sensitivity: 'accent', ignorePunctuation: false })")
private val danishFeedOrder = js("new Intl.Collator('da-DK', { sensitivity: 'accent', ignorePunctuation: false })")

internal actual fun feedNameOrder(danish: Boolean): Comparator<String> {
    val collator = if (danish) danishFeedOrder else englishFeedOrder
    return Comparator { a, b -> collator.compare(a, b) as Int }
}

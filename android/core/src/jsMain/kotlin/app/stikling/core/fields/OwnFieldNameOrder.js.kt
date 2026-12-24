package app.stikling.core.fields

private val englishFieldOrder = js("new Intl.Collator('en-US', { sensitivity: 'accent', ignorePunctuation: false })")
private val danishFieldOrder = js("new Intl.Collator('da-DK', { sensitivity: 'accent', ignorePunctuation: false })")

internal actual fun ownFieldNameOrder(danish: Boolean): Comparator<String> {
    val collator = if (danish) danishFieldOrder else englishFieldOrder
    return Comparator { a, b -> collator.compare(a, b) as Int }
}

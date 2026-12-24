package app.stikling.core.problems

private val englishTreatmentOrder = js("new Intl.Collator('en-US', { sensitivity: 'accent', ignorePunctuation: false })")
private val danishTreatmentOrder = js("new Intl.Collator('da-DK', { sensitivity: 'accent', ignorePunctuation: false })")

internal actual fun treatmentNameOrder(danish: Boolean): Comparator<String> {
    val collator = if (danish) danishTreatmentOrder else englishTreatmentOrder
    return Comparator { a, b -> collator.compare(a, b) as Int }
}

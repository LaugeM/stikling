package app.stikling.core.today

private val english = js("new Intl.Collator('en', { sensitivity: 'accent' })")
private val danish = js("new Intl.Collator('da', { sensitivity: 'accent' })")

internal actual fun compareNames(a: String, b: String, da: Boolean): Int =
    (if (da) danish else english).compare(a, b) as Int

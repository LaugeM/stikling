package app.stikling.core.stock

private val enLetters = js("new Intl.Collator('en', { sensitivity: 'base' })")
private val daLetters = js("new Intl.Collator('da', { sensitivity: 'base' })")

internal actual fun compareStockLetters(a: String, b: String, danish: Boolean): Int =
    (if (danish) daLetters else enLetters).compare(a, b) as Int

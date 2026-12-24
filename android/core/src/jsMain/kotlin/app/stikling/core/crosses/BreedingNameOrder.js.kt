package app.stikling.core.crosses

import app.stikling.core.today.compareNames

// The JavaScript helper already uses Intl.Collator with secondary strength.
internal actual fun compareBreedingNames(first: String, second: String, danish: Boolean): Int =
    compareNames(first,second,danish)

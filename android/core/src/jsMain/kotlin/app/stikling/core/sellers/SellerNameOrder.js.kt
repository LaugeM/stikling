package app.stikling.core.sellers

import app.stikling.core.today.compareNames

// Intl.Collator compares the whole name at secondary strength, including ligatures.
internal actual fun compareEnglishSellerNames(a: String, b: String) = compareNames(a,b,false)

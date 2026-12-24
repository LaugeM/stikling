package app.stikling.core.care

import app.stikling.core.today.compareNames

// The existing JavaScript implementation uses the platform ICU locale and secondary strength.
internal actual fun compareSitterNames(a: String, b: String, danish: Boolean) = compareNames(a, b, danish)

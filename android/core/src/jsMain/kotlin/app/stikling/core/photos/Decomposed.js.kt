package app.stikling.core.photos

internal actual fun decomposed(text: String): String = text.asDynamic().normalize("NFD") as String

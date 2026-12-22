package app.stikling.core.model

internal actual fun composed(text: String): String = text.asDynamic().normalize("NFC") as String

internal actual fun decomposed(text: String): String = text.asDynamic().normalize("NFD") as String

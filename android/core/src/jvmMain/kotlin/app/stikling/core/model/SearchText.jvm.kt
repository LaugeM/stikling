package app.stikling.core.model

import java.text.Normalizer

internal actual fun composed(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)

internal actual fun decomposed(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)

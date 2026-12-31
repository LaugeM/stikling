package app.stikling.core.propagations

import app.stikling.core.stats.YearCardFormat
import kotlinx.coroutines.CoroutineDispatcher

/** The readable part of the 1080px picture, from ExperimentCardService and experimentcard.js. */
data class ExperimentPictureStyle(val maxRows: Int, val safeBottom: Int, val titleSize: Int)

val YearCardFormat.experimentStyle: ExperimentPictureStyle get() = when (this) {
    YearCardFormat.Square -> ExperimentPictureStyle(5, height, 66)
    YearCardFormat.Portrait -> ExperimentPictureStyle(7, height, 76)
    YearCardFormat.Story -> ExperimentPictureStyle(8, height * 4 / 5, 84)
}

/** The same bounded filename for the document picker and the JPEG in the local share intent. */
fun experimentPictureFileName(name: String): String {
    val slug = buildString {
        for (c in name) {
            // .NET's invariant lowercase keeps the dotted capital I, unlike English lowercase.
            if (c.isLetterOrDigit()) append(if (c == '\u0130') c else c.lowercaseChar())
            else if (isNotEmpty() && last() != '-') append('-')
            if (length == 40) break
        }
    }.trimEnd('-').ifEmpty { "experiment" }
    return "stikling-$slug-result.jpg"
}

/** Choosing another size starts with no preview or error. A replaced draw cannot publish a late failure. */
suspend fun <T : Any> drawPicturePreview(
    worker: CoroutineDispatcher, publish: (Result<T>?) -> Unit, draw: suspend () -> T,
) {
    publish(null)
    publish(preparePropagationView(worker, draw))
}

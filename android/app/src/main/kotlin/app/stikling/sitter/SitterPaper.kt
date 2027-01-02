package app.stikling.sitter

import android.content.Context
import android.graphics.Bitmap
import android.print.*
import app.stikling.core.care.*

internal fun SitterCard.printedDetails() =
    listOfNotNull(species, place, how, water, meter, weight, pace, help, note, checkNote)

/** Render the same public sheet directly to a private PDF before the system can receive it.
 * WebView's print delegate requires the system's real descriptor and callback, and therefore
 * cannot enforce a privacy change between starting its asynchronous write and acknowledging it. */
internal fun printSitter(
    context: Context, page: SitterPage, words: SitterWords, photos: Map<String, Bitmap>,
    changes: SitterPrints, current: () -> Boolean,
): Boolean {
    val activity = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
        .filterIsInstance<android.app.Activity>().first()
    fun allowed() = current() && !activity.isFinishing && !activity.isDestroyed
    if (!allowed()) return false
    val adapter = SitterPrintAdapter(page.title, context.cacheDir, changes, ::allowed,
        render = { attrs, pages, out, check ->
            writeSitterPdf(context, attrs, pages, page, words, photos, out, check)
        })
    (context.getSystemService(Context.PRINT_SERVICE) as PrintManager).print(
        page.title, adapter, PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build(),
    )
    return true
}

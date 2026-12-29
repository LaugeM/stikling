package app.stikling.sitter

import android.content.Context
import android.graphics.Bitmap
import android.print.*
import android.text.TextUtils
import android.webkit.*
import app.stikling.core.care.*
import java.io.ByteArrayOutputStream

/** No remote images, javascript, base URL pointing at an external site, or raw user markup. */
internal fun sitterHtml(page: SitterPage, w: SitterWords, photos: Map<String, String>): String =
    publicSitterHtml(page.forSitter(w), w, photos)

private fun publicSitterHtml(page: SitterPage, w: SitterWords, photos: Map<String, String>): String =
    buildString {
        fun e(s: String) = TextUtils.htmlEncode(s)
        fun tag(t: String, s: String?) {
            if (!s.isNullOrBlank()) append("<" + t + ">" + e(s) + "</" + t + ">")
        }
        fun card(c: SitterCard) {
            append("<article>")
            if (page.showPhotos)
                c.photoId?.let(photos::get)?.let {
                    append("<img alt=\"\" src=\"data:image/jpeg;base64," + it + "\">")
                }
            tag("h3", c.label)
            listOf(
                    c.species,
                    c.place,
                    c.how,
                    c.water,
                    c.meter,
                    c.weight,
                    c.pace,
                    c.help,
                    c.note,
                    c.checkNote,
                )
                .forEach { tag("p", it) }
            if (
                c.checkNote == null &&
                    page.choices.layout == SitterLayout.Labels &&
                    c.visits.isNotEmpty()
            )
                tag(
                    "p",
                    w.text(
                        "sitter_sheet_text_check_on",
                        c.visits.joinToString(", ") { w.day(it, true) },
                    ),
                )
            append("</article>")
        }
        append(
            "<!doctype html><html lang=\"" +
                e(w.language) +
                "\"><head><meta charset=\"utf-8\"><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data:; style-src 'unsafe-inline'\"><style>"
        )
        append(
            "html{font:12pt sans-serif;color:#111;background:white}body{margin:0}article,tr{break-inside:avoid}p{white-space:pre-wrap;margin:2mm 0}article{border:1px solid #999;padding:3mm;display:flow-root;min-width:0;overflow-wrap:anywhere}article h3{margin:0}article p{margin:1mm 0 0}article img{float:left;margin:0 3mm 1mm 0}.cards{display:grid;grid-template-columns:repeat(auto-fill,minmax(75mm,1fr));gap:3mm}img{width:24mm;max-height:24mm;object-fit:contain}table{border-collapse:collapse;table-layout:auto}td,th{border:1px solid #777;padding:1mm}h2,h3{break-after:avoid}@page{margin:12mm}thead{display:table-header-group}.tick{display:inline-block;width:3.5mm;height:3.5mm;border:1px solid #222}.sr{position:absolute;clip:rect(0,0,0,0);height:1px;width:1px;overflow:hidden}</style></head><body>"
        )
        tag("h1", page.title)
        tag("p", page.header)
        tag("p", page.generalNote)
        page.box.check.forEach { tag("p", it) }
        page.box.steps.forEach { (n, s) -> tag("p", listOfNotNull(n, s).joinToString(": ")) }
        tag("p", page.box.topUp)
        if (page.choices.layout == SitterLayout.Visits)
            page.byVisit.forEach { v ->
                tag("h2", w.day(v.day, true))
                if (v.groups.isEmpty()) tag("p", w.text("sitter_sheet_nothing_to_check"))
                v.groups.forEach { g ->
                    tag("h3", g.heading)
                    g.cards.forEach {
                        tag("p", "□ " + it.label + it.spot?.let { s -> " (" + s + ")" }.orEmpty())
                    }
                }
            }
        if (page.choices.layout == SitterLayout.Chart && page.dates.isNotEmpty()) {
            // Repeat column headers instead of forcing a long absence across a single unprintable
            // row.
            page.dates.chunked(7).forEach { days ->
                append("<table><thead><tr>")
                tag("th", w.text("sitter_sheet_chart_plant"))
                days.forEach { tag("th", w.day(it)) }
                tag("th", w.text("sitter_sheet_chart_how"))
                append("</tr></thead><tbody>")
                page.groups.forEach { g ->
                    append(
                        "<tr><th colspan=\"" + (days.size + 2) + "\">" + e(g.heading) + "</th></tr>"
                    )
                    g.cards.forEach { c ->
                        append("<tr><th scope=\"row\">")
                        tag("b", c.label)
                        tag("small", c.spot)
                        if (page.showPhotos)
                            c.photoId?.let(photos::get)?.let {
                                append("<img alt=\"\" src=\"data:image/jpeg;base64," + it + "\">")
                            }
                        append("</th>")
                        days.forEach { day ->
                            val check = day in c.visits
                            append("<td>")
                            append(
                                if (check) "<span class=\"tick\" aria-hidden=\"true\"></span>"
                                else "<span aria-hidden=\"true\">·</span>"
                            )
                            append(
                                "<span class=\"sr\">" +
                                    e(
                                        w.text(
                                            if (check) "sitter_sheet_chart_check_it"
                                            else "sitter_sheet_chart_no_check"
                                        )
                                    ) +
                                    "</span></td>"
                            )
                        }
                        tag("td", listOfNotNull(c.how, c.water, c.meter).joinToString(" "))
                        append("</tr>")
                    }
                }
                append("</tbody></table>")
                tag("p", w.text("sitter_sheet_chart_key"))
            }
        }
        page.groups.forEach { g ->
            tag("h2", g.heading)
            append("<div class=\"cards\">")
            g.cards.forEach(::card)
            append("</div>")
        }
        append("</body></html>")
    }

internal fun imageData(bitmap: Bitmap): String? =
    ByteArrayOutputStream().use { out ->
        if (bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 75, out))
            android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        else null
    }

/**
 * Android's spooler provides both a printer and Save as PDF. Keep the webview alive through
 * onFinish.
 */
internal suspend fun printSitter(
    context: Context,
    title: String,
    html: String,
    current: () -> Boolean,
): Boolean {
    val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
    val web = WebView(context)
    web.settings.apply {
        javaScriptEnabled = false
        blockNetworkLoads = true
        allowFileAccess = false
        allowContentAccess = false
    }
    web.webViewClient =
        object : WebViewClient() {
            override fun onPageFinished(v: WebView, url: String?) {
                ready.complete(Unit)
            }
        }
    var handedOff = false
    try {
        web.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
        check(kotlinx.coroutines.withTimeoutOrNull(30_000) { ready.await() } != null)
        val activity =
            generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
                .filterIsInstance<android.app.Activity>()
                .first()
        if (!current() || activity.isFinishing || activity.isDestroyed) return false
        val delegate = web.createPrintDocumentAdapter(title)
        val adapter =
            object : PrintDocumentAdapter() {
                override fun onStart() = delegate.onStart()

                override fun onLayout(
                    old: PrintAttributes?,
                    new: PrintAttributes,
                    signal: android.os.CancellationSignal,
                    cb: LayoutResultCallback,
                    bundle: android.os.Bundle?,
                ) = delegate.onLayout(old, new, signal, cb, bundle)

                override fun onWrite(
                    ranges: Array<out PageRange>,
                    out: android.os.ParcelFileDescriptor,
                    signal: android.os.CancellationSignal,
                    cb: WriteResultCallback,
                ) = delegate.onWrite(ranges, out, signal, cb)

                override fun onFinish() {
                    try {
                        delegate.onFinish()
                    } finally {
                        web.destroy()
                    }
                }
            }
        (context.getSystemService(Context.PRINT_SERVICE) as PrintManager).print(
            title,
            adapter,
            PrintAttributes.Builder().build(),
        )
        handedOff = true
        return true
    } finally {
        if (!handedOff) web.destroy()
    }
}

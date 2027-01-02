package app.stikling.sitter

import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.*
import app.stikling.story.withPaperMargins
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.channels.Channels
import java.nio.file.Files
import kotlinx.coroutines.*

/** The screen and print callbacks use the main thread. Revocation precedes showing the new choice. */
internal class SitterPrints {
    private val running = mutableSetOf<() -> Unit>()
    fun watch(stop: () -> Unit): () -> Unit {
        running += stop
        return { running -= stop }
    }
    fun invalidate() = running.toList().forEach { it() }
}

internal typealias SitterPdfWriter =
    suspend (PrintAttributes, Array<out PageRange>, OutputStream, () -> Unit) -> Array<PageRange>

internal class SitterPrintAdapter(
    private val title: String, private val privateFolder: File, private val changes: SitterPrints,
    private val current: () -> Boolean, private val render: SitterPdfWriter,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val copyBody: suspend (RandomAccessFile, OutputStream, () -> Unit) -> ByteArray = ::copyPdfBody,
) : PrintDocumentAdapter() {
    private var attributes: PrintAttributes? = null

    override fun onLayout(old: PrintAttributes?, new: PrintAttributes, signal: CancellationSignal, cb: LayoutResultCallback, extras: Bundle?) {
        if (signal.isCanceled || !current()) { cb.onLayoutCancelled(); return }
        attributes = withPaperMargins(new)
        cb.onLayoutFinished(PrintDocumentInfo.Builder(title).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN).build(), old != new)
    }

    override fun onWrite(pages: Array<out PageRange>, destination: ParcelFileDescriptor, signal: CancellationSignal, cb: WriteResultCallback) {
        val attrs = attributes
        if (attrs == null) { destination.close(); cb.onWriteFailed(null); return }
        write(attrs, pages, destination, signal, cb::onWriteFinished, cb::onWriteCancelled, { cb.onWriteFailed(null) })
    }

    /** The very same write boundary is used by the held-renderer and slow-destination tests. No
     * system descriptor or completion callback is ever given to an asynchronous PDF renderer. */
    fun write(
        attrs: PrintAttributes, pages: Array<out PageRange>, destination: ParcelFileDescriptor, signal: CancellationSignal,
        done: (Array<PageRange>) -> Unit, cancelled: () -> Unit, failed: () -> Unit,
    ): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        val printing = coroutineContext.job
        val out = ParcelFileDescriptor.AutoCloseOutputStream(destination)
        // Retain a second handle only for seekable outputs. If a blocking write races with
        // revocation, truncate the file again after that writer has actually unwound.
        val rollback = try {
            out.channel.position()
            ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(destination.fileDescriptor))
        } catch (_: Exception) { null }
        fun discard() {
            // Regular file: remove any unacknowledged prefix. Pipe: cancellation discards
            // the incomplete spool; it never gets the PDF trailer or a success callback.
            try { (rollback ?: out).channel.truncate(0) } catch (_: IOException) { }
            try { out.close() } catch (_: IOException) { }
        }
        fun stop() { printing.cancel(); discard() }
        val unwatch = changes.watch(::stop)
        signal.setOnCancelListener { scope.launch { stop() } }
        fun checkWriting() {
            printing.ensureActive()
            if (signal.isCanceled) throw CancellationException()
        }
        fun checkHandoff() {
            checkWriting()
            if (!current()) throw CancellationException()
        }
        try {
            checkHandoff()
            privatePdf(privateFolder).use { scratch ->
                val result = withContext(Dispatchers.IO) {
                    render(attrs, pages, Channels.newOutputStream(scratch.channel), ::checkWriting)
                }
                checkHandoff()
                if (result.isEmpty()) throw IOException("No requested pages")
                val tail = withContext(Dispatchers.IO) { copyBody(scratch, out, ::checkWriting) }
                // No suspension between final generation check, the small PDF trailer and
                // the spooler receipt. A hide tap can never interleave with this main-thread step.
                checkHandoff()
                out.write(tail)
                out.close()
                done(result)
            }
        } catch (_: CancellationException) {
            discard()
            cancelled()
        } catch (_: Exception) {
            discard()
            if (!printing.isActive || signal.isCanceled || !current()) cancelled() else failed()
        } finally {
            signal.setOnCancelListener(null)
            unwatch()
            try { rollback?.close() } catch (_: IOException) { }
            try { out.close() } catch (_: IOException) { }
        }
    }

    override fun onFinish() { scope.cancel(); super.onFinish() }
}

private fun privatePdf(folder: File): RandomAccessFile {
    val file = File.createTempFile("sitter-paper-", ".pdf", folder)
    val pdf = RandomAccessFile(file, "rw")
    // Even abrupt process death must not leave a readable print file in the cache.
    try { Files.delete(file.toPath()) } catch (e: Exception) { pdf.close(); throw e }
    return pdf
}

private suspend fun copyPdfBody(scratch: RandomAccessFile, out: OutputStream, check: () -> Unit): ByteArray {
    scratch.seek(0)
    val tail = ByteArray(minOf(256L, scratch.length()).toInt())
    var left = scratch.length() - tail.size
    val buf = ByteArray(32 * 1024)
    while (left > 0) {
        check()
        val count = minOf(left, buf.size.toLong()).toInt()
        scratch.readFully(buf, 0, count)
        out.write(buf, 0, count)
        left -= count
    }
    check()
    scratch.readFully(tail)
    return tail
}

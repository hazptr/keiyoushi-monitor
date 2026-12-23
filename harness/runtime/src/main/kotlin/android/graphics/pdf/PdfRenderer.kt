package android.graphics.pdf

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.RandomAccessReadBufferedFile
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.rendering.RenderDestination
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.io.Closeable
import java.io.IOException

/**
 * android.graphics.pdf.PdfRenderer over PDFBox, rendering into the Java2D Bitmap shim. As on Android: page sizes are
 * in points (1/72 in), one page open at a time, render() draws over what the bitmap holds (a page is transparent
 * where it paints nothing), and without a transform the page is scaled to fill the bitmap (or [Rect] clip).
 */
class PdfRenderer(input: ParcelFileDescriptor) : Closeable {
    internal val document: PDDocument = try {
        Loader.loadPDF(RandomAccessReadBufferedFile(input.file))
    } catch (e: InvalidPasswordException) {
        throw SecurityException("password required or incorrect password")
    } catch (e: IOException) {
        throw IOException("file not in PDF format or corrupted", e)
    }
    internal val renderer = PDFRenderer(document)
    internal var current: Page? = null
    private var closed = false

    fun getPageCount(): Int {
        check(!closed) { "Already closed" }
        return document.numberOfPages
    }

    fun shouldScaleForPrinting(): Boolean = false

    fun openPage(index: Int): Page {
        check(!closed) { "Already closed" }
        check(current == null) { "Current page not closed" }
        if (index < 0 || index >= document.numberOfPages) throw IllegalArgumentException("Invalid page index")
        return Page(this, index).also { current = it }
    }

    override fun close() {
        check(current == null) { "Current page not closed" }
        if (closed) return
        closed = true
        document.close()
    }

    class Page internal constructor(private val owner: PdfRenderer, private val index: Int) : Closeable {
        private val box = owner.document.getPage(index).let { page ->
            val crop = page.cropBox
            if (page.rotation % 180 == 0) crop.width to crop.height else crop.height to crop.width
        }
        private var pageClosed = false

        fun getIndex(): Int = index

        fun getWidth(): Int = box.first.toInt()

        fun getHeight(): Int = box.second.toInt()

        fun render(destination: Bitmap, destClip: Rect?, transform: Matrix?, renderMode: Int) {
            check(!pageClosed) { "Already closed" }
            if (renderMode != RENDER_MODE_FOR_DISPLAY && renderMode != RENDER_MODE_FOR_PRINT) {
                throw IllegalArgumentException("Unsupported render mode")
            }
            if (destination.config != Bitmap.Config.ARGB_8888) throw IllegalArgumentException("Unsupported pixel format")
            val clip = destClip ?: Rect(0, 0, destination.width, destination.height)
            val g = destination.awt.createGraphics()
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                g.clipRect(clip.left, clip.top, clip.right - clip.left, clip.bottom - clip.top)
                if (transform != null) {
                    g.transform(AffineTransform(transform.transform))
                } else {
                    g.translate(clip.left, clip.top)
                    g.scale((clip.right - clip.left) / box.first.toDouble(), (clip.bottom - clip.top) / box.second.toDouble())
                }
                val destinationKind = if (renderMode == RENDER_MODE_FOR_PRINT) RenderDestination.PRINT else RenderDestination.VIEW
                owner.renderer.renderPageToGraphics(index, g, 1f, 1f, destinationKind)
            } finally {
                g.dispose()
            }
        }

        override fun close() {
            if (pageClosed) return
            pageClosed = true
            owner.current = null
        }

        companion object {
            const val RENDER_MODE_FOR_DISPLAY = 1
            const val RENDER_MODE_FOR_PRINT = 2
        }
    }
}

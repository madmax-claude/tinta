package com.octavio.tinta.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * «Mis diseños»: imágenes propias para usar de fondo de hoja (ver [com.octavio.tinta.model.Background.CUSTOM]),
 * en `files/disenos/`. Cada una con una muestra chica para los selectores. Al elegirla en una nota
 * se copia a su carpeta de medios ([NoteStore.DESIGN]), así la nota la lleva consigo (al exportarla,
 * en la copia de Drive) aunque después se saque de acá.
 */
object Designs {
    const val DIR = "disenos"
    private const val PREFIX = "diseno-"
    private const val SAMPLE = ".muestra.png"

    /** Lado mayor de un diseño guardado: unos 240 ppp en una A4. */
    private const val MAX_SIDE = 2800

    /** Lado mayor de la muestra. */
    private const val SAMPLE_SIDE = 360

    fun dir(context: Context) = File(context.filesDir, DIR).apply { mkdirs() }

    /** Los diseños guardados, del más viejo al más nuevo. */
    fun list(context: Context): List<File> =
        dir(context).listFiles { f -> f.isFile && f.name.startsWith(PREFIX) && f.name.endsWith(".png") && !f.name.endsWith(SAMPLE) }
            .orEmpty().sortedBy { it.name }

    /** La muestra chica de un diseño de la lista. */
    fun sample(design: File) = File(design.parentFile, design.name.removeSuffix(".png") + SAMPLE)

    /**
     * Guarda la imagen (o la primera página de un PDF) como un diseño nuevo, reducida a [MAX_SIDE].
     * Llamar fuera de la pantalla.
     */
    fun add(context: Context, uri: Uri): File {
        val resolver = context.contentResolver
        val pdf = resolver.getType(uri) == "application/pdf" || displayName(context, uri).endsWith(".pdf", ignoreCase = true)
        val bitmap = if (pdf) firstPdfPage(context, uri) else image(context, uri)
        try {
            val file = File(dir(context), "$PREFIX${System.currentTimeMillis()}.png")
            val small = scaled(bitmap, SAMPLE_SIDE)
            try {
                AtomicFile.write(sample(file)) { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally {
                if (small !== bitmap) small.recycle()
            }
            AtomicFile.write(file) { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return file
        } finally {
            bitmap.recycle()
        }
    }

    fun delete(design: File) {
        sample(design).delete()
        design.delete()
    }

    /** Copia el diseño a la nota sin dejar el archivo a medias. */
    fun copyTo(design: File, target: File) {
        target.parentFile?.mkdirs()
        AtomicFile.write(target) { out -> design.inputStream().use { it.copyTo(out) } }
    }

    /** Si `copy` es una copia de `design` (al aplicarlo se copia tal cual: alcanza con el tamaño). */
    fun same(design: File, copy: File): Boolean = copy.isFile && design.isFile && design.length() == copy.length()

    private fun image(context: Context, uri: Uri): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            val f = MAX_SIDE / max(w, h).toFloat()
            if (f < 1f) decoder.setTargetSize((w * f).roundToInt().coerceAtLeast(1), (h * f).roundToInt().coerceAtLeast(1))
        }

    /** La primera página, sobre blanco, con el lado mayor en [MAX_SIDE]. */
    private fun firstPdfPage(context: Context, uri: Uri): Bitmap {
        val fd = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("no se pudo abrir el PDF")
        fd.use {
            PdfRenderer(it).use { pdf ->
                if (pdf.pageCount == 0) throw IOException("el PDF no tiene páginas")
                pdf.openPage(0).use { page ->
                    val f = MAX_SIDE / max(page.width, page.height).toFloat()
                    val bitmap = createBitmap((page.width * f).roundToInt().coerceAtLeast(1), (page.height * f).roundToInt().coerceAtLeast(1))
                    Canvas(bitmap).drawColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    return bitmap
                }
            }
        }
    }

    private fun scaled(bitmap: Bitmap, side: Int): Bitmap {
        val f = side / max(bitmap.width, bitmap.height).toFloat()
        if (f >= 1f) return bitmap
        return bitmap.scale((bitmap.width * f).roundToInt().coerceAtLeast(1), (bitmap.height * f).roundToInt().coerceAtLeast(1))
    }

    private fun displayName(context: Context, uri: Uri): String =
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull().orEmpty()
}

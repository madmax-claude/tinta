package com.octavio.tinta

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.octavio.tinta.export.Render
import com.octavio.tinta.model.Clipboard
import com.octavio.tinta.model.History
import com.octavio.tinta.model.Media
import com.octavio.tinta.model.NoteImage
import com.octavio.tinta.storage.NoteStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min
import com.octavio.tinta.EditorActivity.Companion.CAPTURE_MAX_PIXELS
import com.octavio.tinta.EditorActivity.Companion.CAPTURE_MAX_SIDE
import com.octavio.tinta.EditorActivity.Companion.CAPTURE_PX_PER_DP

// Captura de lo visible o de un recorte.
// Funciones de EditorActivity: el estado sigue en la clase.

/**
 * Deja la captura en el portapapeles de la nota y en el del sistema. `dismiss` cierra el recuadro
 * (el botón Copiar); al marcar el área no, para poder guardarla o compartirla después.
 */
internal fun EditorActivity.copyCapture(dismiss: Boolean) {
    val token = ++captureCopy
    withCapture { bytes, area ->
        if (token != captureCopy) return@withCapture
        val file = NoteStore.keep(File(filesDir, "portapapeles").apply { mkdirs() }, bytes)
        val clip = Clipboard.Clip(
            emptyList(), listOf(NoteImage(area.left, area.top, area.width(), area.height(), 0f, file)), emptyList(), emptyList(), RectF(area),
        )
        val written = runCatching { writeClipboardImage(bytes, token) }
        val uri = written.getOrNull()
        val error = written.exceptionOrNull()?.message
        runOnUiThread {
            if (token != captureCopy) return@runOnUiThread
            Clipboard.clip = clip
            if (uri != null) {
                runCatching {
                    getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
                        ClipData.newUri(contentResolver, getString(R.string.capture), uri),
                    )
                }.onFailure { e -> toast("No se pudo copiar al portapapeles del sistema: ${e.message}", long = true) }
            } else if (error != null) {
                toast("No se pudo copiar al portapapeles del sistema: $error", long = true)
            }
            hint(getString(R.string.capture_copied), long = true)
            if (dismiss) canvas.clearCapture()
        }
    }
}

/**
 * PNG en Imágenes/Tinta para el portapapeles del sistema. Un content URI de la galería sí lo
 * pueden abrir otras apps; el de un archivo privado de la app llega sin permiso y pegar no muestra nada.
 * Es siempre el mismo archivo. Null si esta copia ya quedó vieja.
 */
internal fun EditorActivity.writeClipboardImage(bytes: ByteArray, token: Int): Uri? = synchronized(clipboardWrite) {
    if (token != captureCopy) return null
    val saved = prefs.clipboardImage?.let { runCatching { Uri.parse(it) }.getOrNull() }
    if (saved != null) {
        val wrote = runCatching {
            contentResolver.openOutputStream(saved)?.use { it.write(bytes) } ?: error("no se pudo escribir")
        }.isSuccess
        if (wrote) return if (token == captureCopy) saved else null
        prefs.clipboardImage = null
    }
    if (token != captureCopy) return null
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "Tinta portapapeles.png")
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Tinta")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        ?: error("no se pudo crear la imagen")
    try {
        contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("no se pudo escribir la imagen")
        contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
    } catch (e: Exception) {
        contentResolver.delete(uri, null, null)
        throw e
    }
    prefs.clipboardImage = uri.toString()
    if (token != captureCopy) null else uri
}

/**
 * Arma la imagen de lo capturado (en otro hilo, con una copia de la nota) y se la pasa a
 * `action`, que también corre en ese hilo. Se dibuja la nota misma, no la pantalla: sale
 * nítida, en colores claros y sin los botones encima.
 */
internal fun EditorActivity.withCapture(action: (ByteArray, RectF) -> Unit) {
    val n = note ?: return
    val area = captureArea?.let(::RectF) ?: return
    canvas.finishPending()
    val strokes = n.strokes.toList()
    val images = n.images.toList()
    val texts = n.texts.toList()
    val widgets = n.widgets.toList()
    val background = n.background
    val pages = n.pages
    val pageCount = canvas.pageCount
    val paperColor = n.paperColor
    val design = store.designFile(n.id)
    // Al menos 3 px por dp, o lo de la pantalla si está más cerca, sin pasar de 4096 px de
    // lado ni de 12 Mpx.
    val wanted = maxOf(CAPTURE_PX_PER_DP, canvas.camera.scale)
    val scale = min(wanted, min(CAPTURE_MAX_SIDE / maxOf(area.width(), area.height()), kotlin.math.sqrt(CAPTURE_MAX_PIXELS / (area.width() * area.height()))))
    hint(getString(R.string.capture_working))
    Thread({
        val result = runCatching {
            val bitmap = Render.area(strokes, images, texts, widgets, background, pages, pageCount, area, scale, paperColor, design)
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            action(out.toByteArray(), area)
        }
        result.onFailure { e -> runOnUiThread { toast("No se pudo hacer la captura: ${e.message}", long = true) } }
    }, "tinta-captura").start()
}

/** La captura como archivo para compartir o copiar a otra app (uno nuevo cada vez). */
internal fun EditorActivity.exportFile(bytes: ByteArray): File {
    val dir = File(cacheDir, "exports").apply { mkdirs() }
    return File(dir, captureName() + ".png").apply { writeBytes(bytes) }
}

internal fun EditorActivity.captureName(): String {
    val time = SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date())
    return Render.fileName("${note?.title ?: "Tinta"} $time")
}

internal fun EditorActivity.undoRedo(step: (History) -> History.Edit?) {
    val n = note ?: return
    val h = history ?: return
    canvas.clearSelection()
    val edit = step(h) ?: return
    if (edit.affects(n.images) || edit.affects(n.texts) || edit.affects(n.widgets)) canvas.elementsChanged()
    changed(redraw = true)
}

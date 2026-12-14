package com.octavio.tinta

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.view.View
import com.octavio.tinta.canvas.Elements
import com.octavio.tinta.canvas.NoteCanvasView.Mode
import com.octavio.tinta.model.Appearance
import com.octavio.tinta.model.Background
import com.octavio.tinta.model.Clipboard
import com.octavio.tinta.model.History
import com.octavio.tinta.model.NoteImage
import com.octavio.tinta.model.NoteText
import com.octavio.tinta.model.Tool
import com.octavio.tinta.model.Transform
import com.octavio.tinta.storage.Designs
import com.octavio.tinta.storage.NoteStore
import com.octavio.tinta.ui.CropDialog
import com.octavio.tinta.ui.Popups
import java.io.ByteArrayOutputStream
import java.io.File

// Lo elegido con el lazo y las acciones.
// Funciones de EditorActivity: el estado sigue en la clase.

/** Escribir o cambiar un texto adentro de su recuadro. */
internal fun EditorActivity.openTextEditor(screen: RectF, initial: String, size: Float, font: String, color: Int, newBox: Boolean) {
    textEditor.open(
        screen, initial, size, font, Appearance.ink(color, Tool.PEN, isDark), canvas.camera.scale, edgeObstacles(),
        onDone = { value, chosenSize, chosenFont ->
            prefs.textSize = chosenSize
            prefs.textFont = chosenFont
            if (newBox) {
                val box = pendingTextBox
                if (box != null) {
                    canvas.insert(
                        emptyList(), emptyList(),
                        listOf(NoteText(box.left, box.top, box.width(), box.height(), value, chosenSize, color, chosenFont, clip = true)),
                    )
                }
                pendingTextBox = null
                textTool = false
                mode = Mode.LASSO
                applyTool()
            } else {
                val current = canvas.selectedText
                if (current != null) {
                    canvas.replaceSelectedText(
                        NoteText(current.left, current.top, current.width, current.height, value, chosenSize, current.color, chosenFont, current.clip),
                    )
                }
                if (textTool) canvas.placingText = true
            }
        },
        onCancel = {
            val wasNew = pendingTextBox != null
            pendingTextBox = null
            if (wasNew) {
                // Cancelar un recuadro nuevo apaga la herramienta: el lápiz vuelve a escribir.
                leaveTextTool()
                applyTool()
            } else if (textTool) {
                canvas.placingText = true
            }
        },
    )
}

internal fun EditorActivity.editSelectedText() {
    val current = canvas.selectedText ?: return
    canvas.placingText = false
    val world = RectF(current.left, current.top, current.left + current.width, current.top + current.height)
    val screen = RectF()
    canvas.mapToScreen(world, screen)
    pendingTextBox = null
    openTextEditor(screen, current.text, current.size, current.font, current.color, newBox = false)
}

internal fun EditorActivity.paste(clip: Clipboard.Clip, at: android.graphics.PointF? = null) {
    if (note == null) return
    mode = Mode.LASSO
    applyTool()
    canvas.paste(clip, at?.x, at?.y)
}

/** Recorta la imagen: la parte que queda ocupa en la hoja el mismo lugar que ocupaba. */
internal fun EditorActivity.crop(image: NoteImage) {
    val dir = canvas.mediaDir ?: return
    Thread({
        val preview = Elements.decode(image.file, 1600, hardware = false)
        runOnUiThread {
            if (preview == null) {
                toast("No se pudo abrir la imagen")
                return@runOnUiThread
            }
            CropDialog.show(this, preview) { r ->
                Thread({
                    val result = runCatching {
                        val full = BitmapFactory.decodeFile(image.file.path) ?: error("no se pudo leer la imagen")
                        val x = (r.left * full.width).toInt().coerceIn(0, full.width - 1)
                        val y = (r.top * full.height).toInt().coerceIn(0, full.height - 1)
                        val w = (r.width() * full.width).toInt().coerceIn(1, full.width - x)
                        val h = (r.height() * full.height).toInt().coerceIn(1, full.height - y)
                        val part = Bitmap.createBitmap(full, x, y, w, h)
                        val out = ByteArrayOutputStream()
                        part.compress(if (part.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 92, out)
                        val file = NoteStore.keep(dir, out.toByteArray())
                        // En el marco de la imagen (sin girar), el centro del recorte se corre; después se gira.
                        val nw = image.width * r.width()
                        val nh = image.height * r.height()
                        val ox = (r.centerX() - 0.5f) * image.width
                        val oy = (r.centerY() - 0.5f) * image.height
                        val turn = Transform.rotation(Math.toRadians(image.rotation.toDouble()).toFloat(), 0f, 0f)
                        val cx = image.centerX + turn.x(ox, oy)
                        val cy = image.centerY + turn.y(ox, oy)
                        NoteImage(cx - nw / 2, cy - nh / 2, nw, nh, image.rotation, file, image.locked)
                    }
                    runOnUiThread {
                        result.onSuccess { canvas.replaceSelected(it, null) }
                            .onFailure { toast("No se pudo recortar: ${it.message}", long = true) }
                    }
                }, "tinta-recorte").start()
            }
        }
    }, "tinta-recorte").start()
}

internal fun EditorActivity.clearAll() {
    val n = note ?: return
    val h = history ?: return
    canvas.clearSelection()
    // Las páginas de un PDF quedan: son parte de la hoja.
    val edits = listOf(
        History.removeAt(n.strokes, n.strokes.indices.toList()),
        History.removeAt(n.images, n.images.indices.filter { !n.images[it].locked }),
        History.removeAt(n.texts, n.texts.indices.toList()),
        History.removeAt(n.widgets, n.widgets.indices.toList()),
    ).filter { it.removed.isNotEmpty() }
    if (edits.isEmpty()) return
    h.record(History.Group(edits))
    canvas.elementsChanged()
    changed(redraw = true)
}

/** Si el botón pasó al menú de desborde, el popup se abre desde ahí. */
internal fun EditorActivity.shownAnchor(preferred: View): View {
    if (preferred.isShown) return preferred
    val overflow = findViewById<View>(R.id.top_overflow)
    return if (overflow != null && overflow.isShown) overflow else preferred
}

internal fun EditorActivity.pickSheet(anchor: View) {
    val n = note ?: return
    Popups.sheet(
        this, anchor, n.pages, n.background, isDark, n.paperColor,
        onFormat = { format, remember -> setFormat(format, remember) },
        onPaperColor = { c ->
            n.paperColor = c
            canvas.paperColor = c
            prefs.newPaperColor = c
            pageThumbs.clear()
            changed(redraw = false)
            updatePageStrip(snapshot = true)
        },
        onBackground = { bg -> setNoteBackground(bg, null) },
        designs = designChoices { f -> setNoteBackground(Background.CUSTOM, f) },
    )
}

/**
 * El fondo de toda la nota, que pasa a ser el de las notas nuevas. Con diseño propio, `design`
 * es el de «Mis diseños» que se eligió: sólo así lo llevan también las notas nuevas.
 */
internal fun EditorActivity.setNoteBackground(bg: Background, design: File?) {
    val n = note ?: return
    n.background = bg
    canvas.paperStyle = bg
    if (bg != Background.CUSTOM) {
        prefs.newBackground = bg
    } else if (design != null && design.parentFile == Designs.dir(this)) {
        prefs.newBackground = bg
        prefs.newDesign = design.name
    }
    changed(redraw = false)
}

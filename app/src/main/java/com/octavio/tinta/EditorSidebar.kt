package com.octavio.tinta

import android.graphics.BitmapFactory
import android.graphics.RectF
import android.net.Uri
import android.view.View
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.octavio.tinta.canvas.NoteCanvasView.Mode
import com.octavio.tinta.model.Background
import com.octavio.tinta.model.Media
import com.octavio.tinta.model.MediaKind
import com.octavio.tinta.model.Figure2D
import com.octavio.tinta.model.FigureKind
import com.octavio.tinta.model.Tool
import com.octavio.tinta.model.Widget
import com.octavio.tinta.storage.Imports
import com.octavio.tinta.storage.Stickers
import com.octavio.tinta.ui.Popups
import com.octavio.tinta.ui.TimerState
import com.octavio.tinta.ui.ToolDock
import com.octavio.tinta.ui.VideoPlayer
import java.io.File
import java.util.UUID
import kotlin.math.min

// Barra lateral.
// Funciones de EditorActivity: el estado sigue en la clase.

internal fun EditorActivity.showTimer(show: Boolean) {
    timer.visibility = if (show) View.VISIBLE else View.GONE
    prefs.timerVisible = show
    if (show) timer.post { timer.placeAt(prefs.timerX, prefs.timerY) }
    val label = !show && (TimerState.running || TimerState.finished)
    dock.setLabel(ToolDock.Tool.TIMER, if (label) TimerState.text() else null, highlighted = label)
}

/**
 * Pantalla completa: se esconden las barras del sistema (vuelven un momento deslizando desde el
 * borde) y la barra de arriba; queda un botoncito para salir.
 */
/** Pantalla completa (sin barras); con dos notas a la vista, las dos (`both`), así la franja no se corta. */
internal fun EditorActivity.setFullscreen(on: Boolean, both: Boolean = true) {
    prefs.fullscreen = on
    findViewById<View>(R.id.topbar).visibility = if (on) View.GONE else View.VISIBLE
    findViewById<View>(R.id.topbar_divider).visibility = if (on) View.GONE else View.VISIBLE
    updateNodeBar()
    // Un solo botón para salir: el del lado de la flecha.
    exitFullscreen.visibility = if (on && topBack) View.VISIBLE else View.GONE
    if (both) otherShown()?.setFullscreen(on, both = false)
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    if (on) {
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    } else {
        controller.show(WindowInsetsCompat.Type.systemBars())
    }
    // Que el lugar de las barras del sistema se saque (o vuelva) ya, sin esperar al sistema.
    androidx.core.view.ViewCompat.requestApplyInsets(findViewById(R.id.root))
}

/** Agregar, insertar o borrar hojas. En una nota infinita, primero hay que elegir un tamaño. */
internal fun EditorActivity.pagesMenu(anchor: View) {
    if (!canvas.pages.paged) {
        hint(getString(R.string.pages_need_size), long = true)
        pickSheet(shownAnchor(findViewById(R.id.sheet)))
        return
    }
    val k = canvas.currentPage()
    fun shift(at: Int, delete: Boolean) {
        loading.visibility = View.VISIBLE
        canvas.shiftPages(at, delete) { loading.visibility = View.GONE }
    }
    Popups.pages(
        this, anchor, k, canvas.pageCount,
        horizontal = canvas.pages.horizontal,
        stripShown = !pageStrip.collapsed,
        onDirection = { horizontal ->
            loading.visibility = View.VISIBLE
            canvas.setDirection(horizontal) { loading.visibility = View.GONE }
        },
        onToggleStrip = {
            pageStrip.setCollapsed(!pageStrip.collapsed)
            prefs.pageStripCollapsed = pageStrip.collapsed
        },
        onAddAtEnd = { canvas.addPageAtEnd() },
        onInsert = { after ->
            val at = if (after) k + 1 else k
            val noteBg = note?.background ?: canvas.paperStyle
            fun insert(bg: Background) {
                loading.visibility = View.VISIBLE
                canvas.insertSheet(at, bg) { loading.visibility = View.GONE }
            }
            Popups.backgrounds(this, anchor, "Fondo de la hoja nueva", noteBg, isDark, designChoices { insert(Background.CUSTOM) }) { bg -> insert(bg) }
        },
        onDuplicate = {
            loading.visibility = View.VISIBLE
            canvas.duplicatePage(k) { loading.visibility = View.GONE }
        },
        onRename = { renamePage(k) },
        onPagePaper = {
            val noteBg = note?.background ?: canvas.paperStyle
            Popups.backgrounds(
                this, anchor, "Fondo de esta hoja", canvas.pages.paperOf(k, noteBg), isDark,
                designChoices { canvas.setPagePaper(k, Background.CUSTOM) },
            ) { bg -> canvas.setPagePaper(k, bg) }
        },
        onDelete = {
            confirm(getString(R.string.delete_page, k + 1), getString(R.string.delete)) { shift(k, delete = true) }
        },
    )
}

/** Tamaño de una figura plana al insertarla, en dp de pantalla. */
internal fun EditorActivity.figureSize(f: Figure2D) = when (f.kind) {
    FigureKind.SQUARE, FigureKind.CIRCLE, FigureKind.PENTAGON, FigureKind.HEXAGON,
    FigureKind.DIAMOND, FigureKind.TRIANGLE,
    -> 340f to 340f
    else -> 420f to 280f
}

/** Los gráficos y figuras nuevos salen del color del lápiz elegido (si no es un resaltador). */
internal fun EditorActivity.widgetColor() = pens[selected].takeIf { it.tool != Tool.HIGHLIGHTER }?.color ?: Tool.INK_COLORS[1]

/** Pone el widget en el centro de lo que se ve, de `w`×`h` dp de pantalla (o menos, si no entra). */
internal fun EditorActivity.insertWidget(widget: Widget, w: Float, h: Float) {
    val view = canvas.visibleWorld(RectF())
    val center = canvas.visibleCenter()
    val zoom = canvas.camera.zoom
    val f = min(1f, min(view.width() * 0.8f / (w / zoom), view.height() * 0.8f / (h / zoom)))
    val ww = w / zoom * f
    val hh = h / zoom * f
    canvas.clearSelection()
    mode = Mode.LASSO
    applyTool()
    canvas.insert(emptyList(), listOf(widget.placed(center.x - ww / 2, center.y - hh / 2, ww, hh)))
}

internal fun EditorActivity.startRecording() {
    val n = note ?: return
    player.close()
    val file = File(store.mediaDir(n.id), "voz-${UUID.randomUUID().toString().take(8)}.m4a")
    if (!recorder.start(file)) toast("No se pudo usar el micrófono")
}

internal fun EditorActivity.addRecording(file: File, ms: Long) {
    if (note == null || file.parentFile != canvas.mediaDir) {
        file.delete()
        return
    }
    insertWidget(Media(0f, 0f, 0f, 0f, MediaKind.AUDIO, file, null, ms), 260f, 64f)
}

internal fun EditorActivity.addVideo(uri: Uri) {
    val n = note ?: return
    val dir = store.mediaDir(n.id)
    hint("Agregando el video…")
    Thread({
        val result = runCatching { Imports.video(contentResolver, uri, dir) }
        runOnUiThread {
            if (note?.id != n.id) return@runOnUiThread
            result.onSuccess { v ->
                val w = 480f
                val h = (w * v.height / v.width.coerceAtLeast(1)).coerceIn(160f, 640f)
                insertWidget(Media(0f, 0f, 0f, 0f, MediaKind.VIDEO, v.file, v.thumb, v.durationMs), w, h)
            }.onFailure { toast("No se pudo agregar el video: ${it.message}", long = true) }
        }
    }, "tinta-video").start()
}

internal fun EditorActivity.play(media: Media) {
    if (!media.file.exists()) {
        toast("No encuentro el archivo")
        return
    }
    if (media.kind == MediaKind.VIDEO) {
        player.close()
        VideoPlayer.show(this, media.file)
    } else {
        player.play(media.file)
    }
}

/** Los stickers para pegar uno; con `at` (del mundo), ahí, y si no, en el centro de la pantalla. */
internal fun EditorActivity.showStickers(anchor: View, at: android.graphics.PointF? = null) {
    val stickers = Stickers(this)
    Thread({
        val list = stickers.list()
        val thumbs = list.map { BitmapFactory.decodeFile(it.thumbnail.path) }
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            Popups.stickers(
                this, anchor, thumbs,
                onPick = { i ->
                    Thread({
                        val clip = runCatching { stickers.load(list[i]) }.getOrNull()
                        runOnUiThread { clip?.let { paste(it, at) } ?: toast("No se pudo abrir el sticker") }
                    }, "tinta-sticker").start()
                },
                onDelete = { i ->
                    confirm(getString(R.string.delete_sticker), getString(R.string.delete)) {
                        Thread({ stickers.delete(list[i]) }, "tinta-sticker").start()
                    }
                },
            )
        }
    }, "tinta-sticker").start()
}

package com.octavio.tinta

import com.octavio.tinta.canvas.Elements
import com.octavio.tinta.export.Render
import com.octavio.tinta.model.Background
import com.octavio.tinta.model.Note
import com.octavio.tinta.model.PageLayout
import com.octavio.tinta.storage.Designs
import com.octavio.tinta.ui.Popups
import java.io.File
import com.octavio.tinta.EditorActivity.Companion.DESIGN_SIDE

// Diseño propio de la hoja.
// Funciones de EditorActivity: el estado sigue en la clase.

/** Decodifica el diseño propio de la nota (si tiene) fuera de la pantalla. */
internal fun EditorActivity.loadDesign(n: Note) {
    canvas.design = null
    val file = store.designFile(n.id)
    store.io.execute {
        val bitmap = if (file.isFile) Elements.decode(file, DESIGN_SIDE, hardware = false) else null
        if (bitmap != null) runOnUiThread { if (note === n) canvas.design = bitmap }
    }
}

/**
 * Las opciones de diseño propio para un selector de fondo. `apply` pone el fondo donde se pidió,
 * una vez que el diseño elegido ya es el de la nota.
 */
internal fun EditorActivity.designChoices(apply: (File) -> Unit) = Popups.DesignChoices(
    noteDesign = note?.let { store.designFile(it.id) }?.takeIf { it.isFile },
    saved = Designs.list(this),
    onPick = { f -> useDesign(f) { apply(f) } },
    onAdd = {
        designTarget = { f -> useDesign(f) { apply(f) } }
        launching { pickDesign.launch(arrayOf("image/*", "application/pdf")) }
    },
    onRemove = { f ->
        confirm("¿Sacar este diseño de «Mis diseños»? Las notas que ya lo usan lo conservan.", "Sacar") {
            Designs.delete(f)
            if (prefs.newDesign == f.name) {
                prefs.newDesign = null
                if (prefs.newBackground == Background.CUSTOM) prefs.newBackground = Background.GRID
            }
        }
    },
)

/**
 * Hace de `design` el diseño propio de la nota (lo copia a su carpeta si es otro), lo decodifica
 * para la pantalla y después llama a `then`.
 */
internal fun EditorActivity.useDesign(design: File, then: () -> Unit) {
    val n = note ?: return
    val target = store.designFile(n.id)
    store.io.execute {
        val result = runCatching {
            if (design != target && !Designs.same(design, target)) Designs.copyTo(design, target)
            Elements.decode(target, DESIGN_SIDE, hardware = false) ?: error("no se pudo leer la imagen")
        }
        runOnUiThread {
            if (note !== n) return@runOnUiThread
            result.onSuccess { bitmap ->
                canvas.design = bitmap
                pageThumbs.clear()
                then()
                changed(redraw = false)
                updatePageStrip(snapshot = true)
            }.onFailure { toast("No se pudo usar el diseño: ${it.message}") }
        }
    }
}

/**
 * Cambia el tamaño de hoja (el de `format`, con su medida si es a medida). Al pasar de infinita a
 * hojas, la primera hoja empieza un poco antes de lo escrito; entre tamaños de hoja se queda donde
 * estaba. Con `remember`, las notas nuevas (o los nodos nuevos, si es un nodo) salen así.
 */
internal fun EditorActivity.setFormat(format: PageLayout, remember: Boolean) {
    val n = note ?: return
    canvas.clearSelection()
    val old = n.pages
    n.pages = when {
        !format.paged -> PageLayout(left = old.left, top = old.top)
        old.paged -> old.withFormat(format)
        else -> Render.bounds(n.strokes, n.images, n.texts, n.widgets).let { b ->
            PageLayout.around(format, b?.left ?: Float.NaN, b?.top ?: Float.NaN)
        }
    }
    canvas.pages = n.pages
    canvas.fitToContent()
    pageThumbs.clear()
    updatePageStrip(snapshot = true)
    if (remember) {
        val chosen = PageLayout.around(format, Float.NaN, Float.NaN)
        if (store.map.isNode(n.id)) {
            // Un nodo no vuelve a infinita por defecto: los nodos son fichas.
            if (chosen.paged) prefs.nodePages = chosen
        } else {
            prefs.newPages = chosen
        }
    }
    changed(redraw = false)
}

/** Modo claro u oscuro: con dos notas a la vista, cambian las dos a la vez. */
internal fun EditorActivity.toggleDark() {
    prefs.dark = !isDark
    otherShown()?.refreshLook()
    refreshLook()
}

/** Guarda y se vuelve a armar con el modo y la apariencia de Configuración. */
internal fun EditorActivity.refreshLook() {
    handler.removeCallbacks(autosave)
    canvas.finishPending()
    save(withThumbnail = false)
    recreate()
}

internal fun EditorActivity.rename() {
    val n = note ?: return
    askText(getString(R.string.rename), n.title) { renameShown(it) }
}

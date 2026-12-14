package com.octavio.tinta

import android.app.AlertDialog
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import androidx.window.layout.WindowMetricsCalculator
import com.octavio.tinta.model.History
import com.octavio.tinta.model.Note
import com.octavio.tinta.storage.VistaCache
import com.octavio.tinta.EditorActivity.Drop
import com.octavio.tinta.EditorActivity.Companion.STYLUS_KEYS
import com.octavio.tinta.EditorActivity.Companion.createNote
import com.octavio.tinta.EditorActivity.Companion.openBeside

// Pestañas, y arrastrar una para ver dos notas a la vez.
// Funciones de EditorActivity: el estado sigue en la clase.

/** Guarda la nota que se ve y la deja en memoria para volver rápido a su pestaña. */
internal fun EditorActivity.leaveCurrent() {
    val n = note ?: return
    if (canvas.zoomOn) setZoom(false)
    canvas.clearCapture()
    closeSearch()
    searchLines = null
    if (recorder.recording) recorder.stop()
    player.close()
    canvas.finishPending()
    canvas.clearSelection()
    handler.removeCallbacks(autosave)
    save(withThumbnail = true, wait = true)
    // Si la escritura no terminó (o falló), la nota queda sucia en memoria. Una nota grande
    // también: si no, la caché la tira y el trazo no se reintenta.
    // La miniatura que se sigue dibujando en el hilo de disco no cuenta como pendiente.
    val thumbStale = saves.thumbnailStale && !thumbnailUnderway(n.id)
    val pending = saves.rememberDirty || thumbStale
    NoteCache.put(NoteCache.Entry(n, history ?: History(), saves.rememberDirty, thumbStale), always = pending)
    meshes?.cancel()
    meshes = null
    Tabs.setActive(slot, null)
    note = null
    history = null
    canvas.strokes = mutableListOf()
    canvas.images = mutableListOf()
    canvas.texts = mutableListOf()
    canvas.widgets = mutableListOf()
}

internal fun EditorActivity.closeTab(id: String) {
    val list = Tabs.list(prefs, slot)
    if (id == note?.id) {
        val i = list.indexOf(id)
        val next = list.getOrNull(i + 1) ?: list.getOrNull(i - 1)
        leaveCurrent()
        Tabs.remove(prefs, slot, id)
        if (next == null) finish() else openTab(next)
    } else {
        Tabs.remove(prefs, slot, id)
        refreshTabs()
    }
}

internal fun EditorActivity.refreshTabs() {
    val current = note
    val list = Tabs.list(prefs, slot).map { id -> id to ((if (id == current?.id) current.title else null) ?: titles[id] ?: "…") }
    tabs.setTabs(list, current?.id ?: loadingId)
}

internal fun EditorActivity.loadTitles() {
    store.io.execute {
        val all = store.list()
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            for (info in all) titles[info.id] = info.title
            refreshTabs()
        }
    }
}

/** La pestaña pasa a la otra mitad (que se abre si no estaba). */
internal fun EditorActivity.moveBeside(id: String) {
    closeTab(id)
    openBeside(this, id, 1 - slot)
}

/** Dónde quedaría la nota `id` si se suelta en (rawX, rawY) de la pantalla. */
internal fun EditorActivity.dropFor(rawX: Float, rawY: Float): Drop {
    val x = rawX.toInt()
    val y = rawY.toInt()
    otherShown()?.let { other ->
        return Drop(other.canvasOnScreen(), other.screenBounds().contains(x, y), getString(R.string.drop_to_other))
    }
    // Sola: con una sola pestaña no queda nada de este lado.
    if (Tabs.list(prefs, slot).size < 2) return Drop(null, false, getString(R.string.drop_need_two))
    // Se abre del lado de al lado: a la derecha, o abajo con la tablet parada (como divide [SideBySide]).
    val area = canvasOnScreen()
    val screen = WindowMetricsCalculator.getOrCreate().computeMaximumWindowMetrics(this).bounds
    val half = if (screen.height() > screen.width()) {
        android.graphics.Rect(area.left, area.centerY(), area.right, area.bottom)
    } else {
        android.graphics.Rect(area.centerX(), area.top, area.right, area.bottom)
    }
    return Drop(half, half.contains(x, y), getString(R.string.drop_beside))
}

internal fun EditorActivity.canvasOnScreen(): android.graphics.Rect {
    val at = IntArray(2)
    canvas.getLocationOnScreen(at)
    return android.graphics.Rect(at[0], at[1], at[0] + canvas.width, at[1] + canvas.height)
}

/** Elige una nota (o una nueva) para abrirla en una pestaña o en la otra mitad. */
internal fun EditorActivity.chooseNote(anchor: View, beside: Boolean) {
    val here = Tabs.list(prefs, slot).toSet()
    store.io.execute {
        val all = store.notes()
        val folders = store.library.folders().associate { it.id to it.name }
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            // Las que ya se están mostrando en alguna mitad no se ofrecen.
            // Una nota dañada no se abre: se ve en la lista, nada más.
            val others = all.filter { !it.damaged && Tabs.showing(it.id) < 0 && (beside || it.id !in here) }
            val names = listOf(getString(R.string.new_note)) +
                others.map { info -> folders[info.folder]?.let { "${info.title}  ·  $it" } ?: info.title }
            AlertDialog.Builder(this)
                .setTitle(if (beside) R.string.open_beside else R.string.open_tab)
                .setItems(names.toTypedArray()) { _, which ->
                    val folder = note?.id?.let { store.library.folderOf(it) }
                    val id = if (which == 0) createNote(store, prefs, folder).id else others[which - 1].id
                    if (beside) openBeside(this, id, 1 - slot) else openTab(id)
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }
}

internal fun EditorActivity.show(n: Note, h: History) {
    note = n
    history = h
    titles[n.id] = n.title
    canvas.mediaDir = store.mediaDir(n.id)
    canvas.paperStyle = n.background
    canvas.paperColor = n.paperColor
    loadDesign(n)
    canvas.pages = n.pages
    canvas.restoreViewport(n.viewport)
    canvas.strokes = n.strokes
    canvas.images = n.images
    canvas.texts = n.texts
    canvas.widgets = n.widgets
    updateUndo()
    refreshTabs()
    updateNodeBar()
    pageThumbs.clear()
    updatePageStrip(snapshot = true)
    // Una nota con hojas recién creada empieza con la primera hoja al ancho de la pantalla (una
    // chica, entera).
    if (n.pages.paged && n.viewport.x == 0f && n.viewport.y == 0f && n.strokes.isEmpty() && n.images.isEmpty()) {
        // Un nodo del mapa es una ficha: entera a la vista, aunque se le haya puesto una hoja grande.
        if (store.map.isNode(n.id)) canvas.post { canvas.fitWholePage() } else canvas.post { canvas.fitToContent() }
    }
    // Una nota grande puede abrir con la foto guardada y armar las mallas recién al escribir o al acercar.
    vistaGen++
    val gen = vistaGen
    canvas.armVista(store.vista(n.id), n.modified, n.strokes.size, canvas.dark)
    if (canvas.crowdedNote(n.strokes.size) && store.vista(n.id).isFile) {
        canvas.deferMeshes()
        val id = n.id
        val modified = n.modified
        val count = n.strokes.size
        val darkNow = canvas.dark
        store.io.execute {
            val loaded = runCatching { VistaCache.read(store.vista(id)) }.getOrNull()
                ?.takeIf { it.bands.isNotEmpty() && it.matches(modified, count, darkNow) }
            val bitmaps = loaded?.let { decodeVista(it) }
            runOnUiThread {
                if (isDestroyed || gen != vistaGen || note?.id != id) {
                    bitmaps?.forEach { it.first.recycle() }
                    return@runOnUiThread
                }
                if (loaded != null && bitmaps != null) {
                    canvas.adoptVista(bitmaps, loaded.scale, n.strokes)
                    if (canvas.vistaCovers()) canvas.holdVista() else ensureMeshes()
                } else {
                    bitmaps?.forEach { it.first.recycle() }
                    ensureMeshes()
                }
            }
        }
    } else {
        ensureMeshes()
    }
    pendingSearch?.let { q ->
        pendingSearch = null
        canvas.post { openSearch(q) }
    }
}

internal fun EditorActivity.isPenButtonKey(keyCode: Int, event: KeyEvent): Boolean {
    if (keyCode in STYLUS_KEYS) return true
    val d = event.device ?: return false
    // Las teclas que manda el lápiz por Bluetooth (no las del volumen ni las de un teclado).
    return d.name.contains("pen", ignoreCase = true) && !d.supportsSource(InputDevice.SOURCE_STYLUS) &&
        keyCode != KeyEvent.KEYCODE_BACK
}

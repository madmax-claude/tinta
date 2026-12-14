package com.octavio.tinta

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import com.octavio.tinta.canvas.NoteCanvasView.Mode
import com.octavio.tinta.model.Find
import com.octavio.tinta.model.MeshBuilder
import com.octavio.tinta.model.Tool
import com.octavio.tinta.model.Viewport
import com.octavio.tinta.storage.CloudBackup
import com.octavio.tinta.storage.EditorSave
import com.octavio.tinta.storage.HandText
import com.octavio.tinta.storage.VistaCache
import com.octavio.tinta.ui.PageThumbs
import com.octavio.tinta.ui.SearchPanel
import com.octavio.tinta.ui.ToolDock
import java.util.concurrent.CompletableFuture
import kotlin.math.min
import com.octavio.tinta.EditorActivity.Companion.AUTOSAVE_MS
import com.octavio.tinta.EditorActivity.Saving
import com.octavio.tinta.EditorActivity.Companion.THUMBS_DELAY_MS

// Lienzo, buscar en lo escrito, miniaturas de las hojas y lupa.
// Funciones de EditorActivity: el estado sigue en la clase.

/** Arma las mallas si todavía se está mostrando sólo la foto. */
internal fun EditorActivity.ensureMeshes() {
    val n = note ?: return
    if (meshes != null) return
    vistaGen++
    canvas.resumeLive()
    val metrics = resources.displayMetrics
    val w = if (canvas.width > 0) canvas.width else metrics.widthPixels
    val h = if (canvas.height > 0) canvas.height else metrics.heightPixels
    meshes = MeshBuilder(
        n.strokes, canvas.camera.toWorldX(w / 2f), canvas.camera.toWorldY(h / 2f),
        onChunk = { canvas.post { canvas.meshesChanged() } },
    ).also { it.start() }
}

/** Pasa las franjas PNG a la GPU. En el hilo de disco. */
internal fun EditorActivity.decodeVista(saved: VistaCache.Saved): List<Pair<Bitmap, RectF>>? {
    val out = ArrayList<Pair<Bitmap, RectF>>(saved.bands.size)
    for (b in saved.bands) {
        val soft = BitmapFactory.decodeByteArray(b.png, 0, b.png.size) ?: run {
            out.forEach { it.first.recycle() }
            return null
        }
        val gpu = soft.copy(Bitmap.Config.HARDWARE, false)
        if (gpu != null) soft.recycle()
        out.add((gpu ?: soft) to RectF(b.left, b.top, b.right, b.bottom))
    }
    return out
}

/** Sale del borrador y deja elegido el primer lápiz de la barra. */
internal fun EditorActivity.backToFirstPen() {
    leaveTextTool()
    selected = 0
    mode = Mode.PEN
    applyTool()
}

/** `redraw`: la lista cambió desde acá (deshacer, borrar todo) y el lienzo no lo sabe. */
internal fun EditorActivity.changed(redraw: Boolean) {
    val n = note ?: return
    n.modified = System.currentTimeMillis()
    canvas.armVista(store.vista(n.id), n.modified, n.strokes.size, canvas.dark)
    saves.noteEdited()
    if (redraw) canvas.refresh()
    updateUndo()
    scheduleAutosave(withThumbnail = false)
    handler.removeCallbacks(thumbsUpdate)
    handler.postDelayed(thumbsUpdate, THUMBS_DELAY_MS)
}

internal fun EditorActivity.openSearch(query: String? = null) {
    val n = note ?: return
    val box = findViewById<View>(R.id.canvas_box)
    searchPanel.layoutParams = (searchPanel.layoutParams as FrameLayout.LayoutParams).apply {
        width = min(dp(SearchPanel.WIDTH_DP).toInt(), box.width - dp(16f).toInt()).coerceAtLeast(dp(220f).toInt())
    }
    searchPanel.setMaxListHeight((box.height * 0.5f).toInt())
    searchPanel.open(query)
    if (searchLines == null || searchLinesAt != n.modified) readHandwriting()
}

internal fun EditorActivity.closeSearch() {
    if (!searchPanel.isOpen) return
    searchPanel.close()
    canvas.clearFound()
    searchHits = emptyList()
    if (searchReading) HandText.get(this).cancel()
    searchReading = false
}

/** Lee la letra de la nota (lo que cambió desde la última vez) y después busca. */
internal fun EditorActivity.readHandwriting() {
    val n = note ?: return
    val at = n.modified
    searchReading = true
    searchPanel.setStatus("Leyendo la letra…")
    HandText.get(this).read(n.id, at, n.strokes.toList(), n.texts.toList(), progress = { text ->
        if (note === n && searchPanel.isOpen) searchPanel.setStatus(text)
    }) { lines, error ->
        if (note !== n) return@read
        searchReading = false
        if (lines != null) {
            searchLines = lines
            searchLinesAt = at
        }
        if (error != null) searchPanel.setStatus(error) else runSearch()
    }
}

internal fun EditorActivity.runSearch() {
    val n = note ?: return
    val shown = searchPanel.query
    val q = Find.normalize(shown)
    val lines = searchLines
    if (q.isEmpty() || lines == null) {
        searchHits = emptyList()
        searchPanel.setResults(emptyList())
        canvas.clearFound()
        if (!searchReading) {
            searchPanel.setStatus(
                when {
                    lines == null -> null
                    lines.isEmpty() -> "No hay nada escrito para buscar."
                    else -> "Se puede buscar en ${count(lines.size, "renglón", "renglones")}."
                },
            )
        }
        return
    }
    val hits = ArrayList<Pair<HandText.Line, HandText.Match>>()
    for (line in lines) line.match(q)?.let { hits.add(line to it) }
    // Primero lo que está tal cual; después lo parecido (la letra reconocida tiene errores).
    hits.sortBy { it.second.errors }
    searchHits = hits.map { it.first }
    searchPanel.setResults(hits.map { (line, m) ->
        SearchPanel.Result(if (n.pages.paged) "Hoja ${n.pages.pageOf((line.left + line.right) / 2, (line.top + line.bottom) / 2).coerceAtLeast(0) + 1}" else "", m.text)
    })
    searchPanel.setStatus(
        (if (hits.isEmpty()) "No aparece «$shown»." else "Aparece en ${count(hits.size, "renglón", "renglones")}.") +
            if (searchReading) " Leyendo lo último…" else "",
    )
    canvas.showFound(searchHits.map { RectF(it.left, it.top, it.right, it.bottom) }, -1)
    if (hits.isNotEmpty()) onPick(0)
}

internal fun EditorActivity.count(k: Int, one: String, many: String) = if (k == 1) "1 $one" else "$k $many"

/** Muestra la tira si la nota tiene hojas; con `snapshot`, le pasa una copia nueva de la nota. */
internal fun EditorActivity.updatePageStrip(snapshot: Boolean) {
    val n = note
    val paged = n != null && n.pages.paged
    pageStrip.visibility = if (paged) View.VISIBLE else View.GONE
    if (!paged || n == null) {
        keepToolbarClear()
        return
    }
    pageStrip.setSide(left = dock.right)
    pageStrip.setPages(canvas.pageCount, n.pages.height / n.pages.width, n.pages.names)
    if (snapshot) {
        pageThumbs.update(
            PageThumbs.Snapshot(n.strokes.toList(), n.images.toList(), n.texts.toList(), n.widgets.toList(), n.background, n.pages, n.paperColor, store.designFile(n.id)),
        )
        pageStrip.refresh()
    }
    pageStrip.setCurrent(canvas.currentPage())
    keepToolbarClear()
}

internal fun EditorActivity.setZoom(on: Boolean) {
    if (on && (mode == Mode.LASSO || mode == Mode.LASER)) {
        mode = Mode.PEN
        applyTool()
    }
    canvas.setZoom(on)
    if (isActive()) barsWindow().dock.setLabel(ToolDock.Tool.ZOOM, null, highlighted = on)
}

internal fun EditorActivity.renamePage(k: Int) {
    askText("Nombre de la hoja ${k + 1}", canvas.pages.nameOf(k)) { canvas.renamePage(k, it) }
}

internal fun EditorActivity.scheduleAutosave(withThumbnail: Boolean) {
    autosaveThumbnail = withThumbnail
    handler.removeCallbacks(autosave)
    handler.postDelayed(autosave, AUTOSAVE_MS)
}

/**
 * Encola la nota en el hilo de disco. Con `wait`, espera a que el sync y el rename terminen
 * (con tope [EditorSave.WAIT_MS]) para que al pausar o al salir el proceso no muera con el
 * archivo a medias. Si la escritura falla, la nota sigue sucia y se reintenta.
 */
internal fun EditorActivity.save(withThumbnail: Boolean, wait: Boolean = false) {
    val n = note
    if (n != null && canvas.busy) {
        // Lo elegido está fuera de la nota mientras se mueve: se guarda cuando vuelva.
        scheduleAutosave(withThumbnail = false)
    } else if (n != null) {
        val attempt = saves.begin(withThumbnail, thumbnailMissing = !store.thumbnail(n.id).exists())
        if (attempt != null) {
            n.viewport = Viewport(
                canvas.camera.toWorldX(0f), canvas.camera.toWorldY(0f), canvas.camera.zoom,
                canvas.width.toFloat(), canvas.height.toFloat(),
            )
            val written = CompletableFuture<Unit>()
            val future = store.save(n, attempt.withThumbnail, written = written)
            val job = Saving(attempt, n.id, future, written)
            saving = job
            future.whenComplete { _, error ->
                if (Looper.myLooper() == Looper.getMainLooper()) settle(job, error)
                else handler.post { settle(job, error) }
            }
            // Al salir de la nota, su letra se pone al día para la búsqueda (sólo lo que cambió).
            if (withThumbnail && n.modified != searchLinesAt) HandText.get(this).update(n.id, n.modified, n.strokes.toList(), n.texts.toList())
            // Escribiendo mucho rato seguido, de vez en cuando también se sube la copia.
            CloudBackup.get(this).backup(minIntervalMs = CloudBackup.WHILE_WRITING_MS)
        }
    }
    if (wait) awaitSaving()
}

/**
 * Espera a que la nota en curso esté en el disco, sin su miniatura: dibujarla tarda (cientos de ms
 * en una nota grande) y no hace falta para no perder nada; sigue en el hilo de disco y [settle]
 * la cuenta al terminar. Si se vence el tope, la nota sigue sucia y el hilo de disco sigue.
 */
internal fun EditorActivity.awaitSaving() {
    val job = saving ?: return
    val outcome = EditorSave.await(job.written) ?: return
    if (outcome.timedOut) return
    if (outcome.error != null) settle(job, outcome.error)
    else if (note?.id == job.noteId) saves.wrote(job.attempt)
}

/** La miniatura de la nota `id` se está escribiendo ahora (después de esperar sólo la nota). */
internal fun EditorActivity.thumbnailUnderway(id: String): Boolean =
    saving?.let { it.noteId == id && it.attempt.withThumbnail && !it.future.isDone } == true

/** Corre en el hilo de la pantalla, una sola vez por escritura. */
internal fun EditorActivity.settle(job: Saving, error: Throwable?) {
    if (!job.claim()) return
    if (note?.id != job.noteId) return
    if (error != null) {
        if (saves.failed(job.attempt) && !isDestroyed) {
            toast("No se pudo guardar: ${error.message}", long = true)
            scheduleAutosave(withThumbnail = job.attempt.withThumbnail)
        }
    } else {
        saves.succeed(job.attempt)
    }
}

internal fun EditorActivity.updateUndo() {
    if (!dockReady || !isActive()) return
    val h = history
    // Las barras pueden estar en la otra mitad: muestran lo de la nota que se usa.
    barsWindow().toolbar.setUndoState(h?.canUndo == true, h?.canRedo == true)
}

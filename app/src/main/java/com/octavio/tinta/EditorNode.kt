package com.octavio.tinta

import android.content.Intent
import android.graphics.RectF
import android.net.Uri
import android.view.View
import android.widget.PopupMenu
import com.octavio.tinta.canvas.NoteCanvasView.Mode
import com.octavio.tinta.export.Exporter
import com.octavio.tinta.export.Render
import com.octavio.tinta.model.NoteImage
import com.octavio.tinta.model.Keywords
import com.octavio.tinta.model.MapGraph
import com.octavio.tinta.model.MapNode
import com.octavio.tinta.model.PageLayout
import com.octavio.tinta.storage.ImageImport
import com.octavio.tinta.storage.NoteStore
import com.octavio.tinta.ui.Fonts
import com.octavio.tinta.ui.NodeDialog
import com.octavio.tinta.ui.PageThumbs
import com.octavio.tinta.ui.Popups
import kotlin.math.min
import com.octavio.tinta.EditorActivity.Companion.createNote

// Nodos del mapa en el editor.
// Funciones de EditorActivity: el estado sigue en la clase.

internal fun EditorActivity.isNodeShown() = note?.let { store.map.isNode(it.id) } == true

/** El título y las palabras clave arriba de la hoja, sólo si la nota es un nodo. */
internal fun EditorActivity.updateNodeBar() {
    val bar = findViewById<View>(R.id.node_bar)
    val n = note
    if (n == null || !store.map.isNode(n.id) || prefs.fullscreen) {
        bar.visibility = View.GONE
        return
    }
    bar.visibility = View.VISIBLE
    findViewById<android.widget.TextView>(R.id.node_title).text = n.title
    val own = Keywords.key(n.title)
    val words = Keywords.split(store.map.keywords(n.id).orEmpty()).filter { Keywords.key(it) != own }
    findViewById<android.widget.TextView>(R.id.node_keywords).text =
        if (words.isEmpty()) getString(R.string.node_no_keywords) else words.joinToString("  ·  ")
}

/** El grafo de todos los nodos, armado en el hilo de disco; `then` en el de la pantalla. */
internal fun EditorActivity.withGraph(then: (MapGraph, List<MapNode>) -> Unit) {
    val shown = note
    store.io.execute {
        val all = store.list().associateBy { it.id }
        val nodes = store.map.entries().mapNotNull { (id, e) ->
            // La que se ve, con su título de ahora aunque todavía no se haya guardado.
            val title = if (id == shown?.id) shown.title else all[id]?.takeIf { !it.damaged }?.title
            title?.let { MapNode(id, it, e.keywords) }
        }
        val g = MapGraph.build(nodes)
        runOnUiThread { if (!isDestroyed) then(g, nodes) }
    }
}

internal fun EditorActivity.editNode() {
    val n = note ?: return
    if (!store.map.isNode(n.id)) return
    withGraph { g, nodes ->
        if (note?.id != n.id) return@withGraph
        val nodeTitles = nodes.map { Keywords.key(it.title) }.toSet()
        val names = g.vertices.indices.sortedByDescending { g.degree[it] }.map { g.vertices[it].label }
        NodeDialog.show(
            this, "Título y palabras clave", n.title, store.map.keywords(n.id).orEmpty(), names,
            { it in nodeTitles }, "Guardar",
        ) { t, words ->
            store.map.setKeywords(n.id, words)
            if (t != n.title) renameShown(t) else updateNodeBar()
        }
    }
}

/** A qué nodos apunta este y cuáles lo nombran: tocar uno lo abre en su lugar. */
internal fun EditorActivity.nodeLinks(anchor: View) {
    val n = note ?: return
    withGraph { g, _ ->
        val i = g.indexOf(n.id)
        if (i < 0 || note?.id != n.id) return@withGraph
        val out = g.links(i).map { g.vertices[it] }.sortedBy { it.label.lowercase() }
        val inn = g.backlinks(i).map { g.vertices[it] }.sortedBy { it.label.lowercase() }
        PopupMenu(this, anchor).apply {
            menu.add("Nombra a").isEnabled = false
            if (out.isEmpty()) menu.add("   (ninguno)").isEnabled = false
            for (v in out) {
                val label = if (v.ghost) "   ○ ${v.label}  (crear)" else "   ● ${v.label}"
                menu.add(label).setOnMenuItemClickListener {
                    val id = v.noteId
                    if (id != null) showNode(id) else createNodeFrom(v.label)
                    true
                }
            }
            menu.add("Lo nombran").isEnabled = false
            if (inn.isEmpty()) menu.add("   (ninguno)").isEnabled = false
            for (v in inn) menu.add("   ● ${v.label}").setOnMenuItemClickListener {
                v.noteId?.let(::showNode)
                true
            }
            Fonts.apply(menu, prefs.font)
            show()
        }
    }
}

/** Un nodo nuevo para una palabra clave que todavía no tenía. Se abre en lugar de este. */
internal fun EditorActivity.createNodeFrom(title: String) {
    withGraph { g, nodes ->
        val nodeTitles = nodes.map { Keywords.key(it.title) }.toSet()
        val names = g.vertices.map { it.label }
        NodeDialog.show(this, "Crear «$title»", title, "", names, { it in nodeTitles }, "Crear y escribir") { t, words ->
            val created = createNote(store, prefs, null, title = t, pages = prefs.nodePages)
            store.map.setKeywords(created.id, words)
            titles[created.id] = t
            showNode(created.id)
        }
    }
}

/** Vuelve al mapa con este nodo elegido. */
internal fun EditorActivity.showOnMap() {
    val id = note?.id ?: return
    MapActivity.shown?.let {
        it.focusNode(id)
        if (!it.isFinishing && Tabs.windows[1] === this) return // el mapa está al lado
    }
    save(withThumbnail = true)
    startActivity(
        Intent(this, MapActivity::class.java)
            .putExtra(MapActivity.EXTRA_SELECT, id)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
    )
}

/** Pega una imagen de la galería en el centro de la pantalla y la deja elegida para moverla. */
internal fun EditorActivity.addImage(uri: Uri) {
    val n = note ?: return
    val visible = canvas.visibleWorld(RectF())
    val center = canvas.visibleCenter()
    val pages = canvas.pages
    val density = resources.displayMetrics.density
    val dir = store.mediaDir(n.id)
    Thread({
        val result = runCatching {
            val loaded = ImageImport.load(contentResolver, uri)
            // A tamaño real en la pantalla, sin pasar de un 60 % de lo que se ve (ni de la hoja).
            var w = loaded.width / density
            var h = loaded.height / density
            var maxW = visible.width() * 0.6f
            if (pages.paged) maxW = min(maxW, pages.width - 2 * PageLayout.MARGIN)
            val f = min(1f, min(maxW / w, visible.height() * 0.6f / h))
            w *= f
            h *= f
            NoteImage(center.x - w / 2, center.y - h / 2, w, h, 0f, NoteStore.keep(dir, loaded.bytes))
        }
        runOnUiThread {
            if (note?.id != n.id) return@runOnUiThread
            result.onSuccess { image ->
                canvas.clearSelection()
                mode = Mode.LASSO
                applyTool()
                canvas.insert(listOf(image), emptyList())
            }.onFailure { toast("No se pudo abrir la imagen: ${it.message}", long = true) }
        }
    }, "tinta-imagen").start()
}

/** Exportar la nota que se ve (en el formato elegido). La nota entera se guarda antes. */
internal fun EditorActivity.export(format: Exporter.Format, saveAs: Boolean) {
    val n = note ?: return
    canvas.finishPending()
    if (format == Exporter.Format.PDF && n.pages.paged) {
        val box = Render.bounds(n.strokes, n.images, n.texts, n.widgets)
        val used = n.pages.used(if (box == null) Float.NaN else n.pages.endOf(box.right, box.bottom))
        if (used > 1) {
            Popups.pickPages(
                this,
                used,
                canvas.currentPage(),
                PageThumbs.Snapshot(n.strokes.toList(), n.images.toList(), n.texts.toList(), n.widgets.toList(), n.background, n.pages, n.paperColor, store.designFile(n.id)),
            ) { which ->
                if (which.isEmpty()) toast("Marcá al menos una hoja") else exportNow(format, which, saveAs)
            }
            return
        }
    }
    exportNow(format, null, saveAs)
}

/** `pages`: hojas del PDF, o null para la nota entera. `saveAs`: el usuario elige dónde, en vez de compartir. */
internal fun EditorActivity.exportNow(format: Exporter.Format, pages: List<Int>?, saveAs: Boolean) {
    val n = note ?: return
    canvas.finishPending()
    if (format == Exporter.Format.NOTE) {
        handler.removeCallbacks(autosave)
        save(withThumbnail = true)
    }
    if (format != Exporter.Format.TEXT) hint(getString(R.string.exporting))
    Exporter.start(this, store, Exporter.snapshot(n), format, pages, saveAs = saveAs, saver = exportSaver) { open -> launching(open) }
}

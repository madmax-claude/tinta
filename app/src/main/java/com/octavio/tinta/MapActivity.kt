package com.octavio.tinta

import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import com.octavio.tinta.model.Keywords
import com.octavio.tinta.model.MapGraph
import com.octavio.tinta.model.MapNode
import com.octavio.tinta.model.NoteInfo
import com.octavio.tinta.storage.NoteStore
import com.octavio.tinta.ui.Chrome
import com.octavio.tinta.ui.Fonts
import com.octavio.tinta.ui.GraphView
import com.octavio.tinta.ui.NodeDialog

/**
 * El mapa de nodos, como Obsidian: notas chicas (una hoja A6) con un título y palabras clave que
 * las unen con los nodos que se llaman así. Los nodos se juntan solos en racimos; los que tienen
 * más vínculos se ven más grandes. Tocar un nodo muestra su ficha; dos toques lo abren para
 * escribir. Los nodos no aparecen en la lista de notas de siempre.
 */
class MapActivity : TintaActivity(), GraphView.Listener {
    private lateinit var store: NoteStore
    private lateinit var prefs: Prefs
    private lateinit var graphView: GraphView
    private lateinit var card: View
    private lateinit var search: EditText

    /** Título de cada nodo (de su nota). */
    private var nodes: List<MapNode> = emptyList()
    private var infos: Map<String, NoteInfo> = emptyMap()

    /** Lugar para un nodo recién creado sin vecinos: donde se estaba mirando. */
    private val spawn = HashMap<String, FloatArray>()

    /** La primera vez se muestra todo el mapa. */
    private var fitNext = true

    /** Nodo para elegir y mostrar cuando se termine de cargar (el recién creado). */
    private var pickAfterLoad: String? = null
    private var loadGen = 0
    private var thumbGen = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_map)
        SideBySide.watch(this)
        findViewById<View>(R.id.root).padForSystemBars()
        store = NoteStore.get(this)
        prefs = Prefs(this)
        graphView = findViewById(R.id.graph)
        graphView.listener = this
        card = findViewById(R.id.map_card)
        search = findViewById(R.id.map_search)

        findViewById<View>(R.id.map_back).setOnClickListener { finish() }
        findViewById<View>(R.id.map_fit).apply {
            tip(contentDescription)
            setOnClickListener { graphView.fit(animate = true) }
        }
        findViewById<View>(R.id.map_new).setOnClickListener { newNode() }
        // Al lado de una nota, con la división corrida, el mapa puede quedar angosto.
        findViewById<View>(R.id.root).addOnLayoutChangeListener { v, l, _, r, _, ol, _, or_, _ ->
            if (r - l != or_ - ol) v.post { fitWidth(r - l) }
        }
        findViewById<View>(R.id.card_open).setOnClickListener { selectedId()?.let { openNode(it, beside = false) } ?: createSelectedGhost() }
        findViewById<View>(R.id.card_beside).setOnClickListener { selectedId()?.let { openNode(it, beside = true) } }
        findViewById<View>(R.id.card_edit).apply {
            tip(contentDescription)
            setOnClickListener { selectedId()?.let(::editNode) }
        }
        findViewById<View>(R.id.card_more).setOnClickListener { v -> graphView.selected.takeIf { it >= 0 }?.let { nodeMenu(it, v) } }
        search.doAfterTextChanged { applySearch() }
        search.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            // Lleva al primero que coincide.
            val g = graphView.graph
            val q = Keywords.key(search.text.toString())
            if (g != null && q.isNotEmpty()) {
                val first = (0 until g.size).firstOrNull { Keywords.key(g.vertices[it].label).startsWith(q) }
                    ?: (0 until g.size).firstOrNull { Keywords.key(g.vertices[it].label).contains(q) }
                if (first != null) {
                    graphView.select(first)
                    onPick(first)
                    graphView.center(first)
                }
            }
            getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(search.windowToken, 0)
            true
        }
        applyColors()
        Fonts.apply(window.decorView, prefs.font)
        pickAfterLoad = intent.getStringExtra(EXTRA_SELECT)
    }

    /**
     * Angosto (la división corrida hacia el mapa): sin el título, «Nodo nuevo» sólo con el «+», la
     * búsqueda ocupa lo que queda y la ficha no pasa del ancho.
     */
    private fun fitWidth(widthPx: Int) {
        if (widthPx <= 0) return
        val narrow = widthPx < dp(NARROW_DP)
        val title = findViewById<TextView>(R.id.map_title)
        val add = findViewById<Button>(R.id.map_new)
        title.visibility = if (narrow) View.GONE else View.VISIBLE
        add.text = if (narrow) "" else getString(R.string.map_new_node)
        add.contentDescription = getString(R.string.map_new_node)
        (search.layoutParams as LinearLayout.LayoutParams).apply {
            width = if (narrow) 0 else dp(SEARCH_DP).toInt()
            weight = if (narrow) 1f else 0f
        }
        search.requestLayout()
        card.layoutParams = card.layoutParams.apply { width = minOf(dp(CARD_DP), widthPx - dp(32f)).toInt() }
    }

    override fun onStart() {
        super.onStart()
        visible = java.lang.ref.WeakReference(this)
    }

    override fun onStop() {
        if (shown === this) visible = java.lang.ref.WeakReference(null)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_SELECT)?.let { pickAfterLoad = it }
    }

    override fun onResume() {
        super.onResume()
        // Se cambiaron colores o el modo en Configuración mientras el mapa estaba atrás.
        if (prefs.dark != isDark || prefs.look != lookShown) {
            recreate()
            return
        }
        // La letra puede haber cambiado mientras el mapa estaba atrás.
        Fonts.apply(window.decorView, prefs.font)
        graphView.setFont(Fonts.typeface(prefs.font))
        load()
    }

    /** Elige el nodo y lo trae al centro (desde el nodo abierto al lado: «Ver en el mapa»). */
    fun focusNode(id: String) {
        pickAfterLoad = id
        load()
    }

    override fun onPause() {
        super.onPause()
        savePlaces()
    }

    private fun applyColors() {
        graphView.setNodeColor(prefs.nodeColor ?: getColor(R.color.accent))
        // El elegido para el mapa; si no, como la lista de notas: su fondo detrás del mapa y arriba.
        (prefs.mapColor ?: prefs.listColor)?.let { c ->
            findViewById<View>(R.id.root).setBackgroundColor(c)
            graphView.setBackdrop(c)
            Chrome.contrast(findViewById(R.id.map_bar), c)
            Chrome.contrast(findViewById(R.id.map_empty), c)
            for (id in listOf(R.id.map_search, R.id.map_new, R.id.map_fit, R.id.map_back)) Chrome.paint(findViewById(id), c)
            androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
                isAppearanceLightStatusBars = !Chrome.isDark(c)
                isAppearanceLightNavigationBars = !Chrome.isDark(c)
            }
        }
    }

    // --- Datos ---

    /** Lee los nodos (títulos de las notas y palabras clave) y arma el grafo. */
    private fun load() {
        val gen = ++loadGen
        store.io.execute {
            val all = store.list().associateBy { it.id }
            val entries = store.map.entries()
            val places = store.map.places()
            val list = entries.mapNotNull { (id, e) ->
                val info = all[id]?.takeIf { !it.damaged } ?: return@mapNotNull null
                MapNode(id, info.title, e.keywords)
            }
            runOnUiThread {
                if (isDestroyed || gen != loadGen) return@runOnUiThread
                nodes = list
                infos = all
                val g = MapGraph.build(list)
                // La primera vez, o cuando aparece el primer nodo, se muestra todo.
                val wasEmpty = (graphView.graph?.size ?: 0) == 0
                graphView.setGraph(g, places + spawn, fit = fitNext || (wasEmpty && g.size > 0))
                spawn.clear()
                fitNext = false
                findViewById<View>(R.id.map_empty).visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                pickAfterLoad?.let { id ->
                    pickAfterLoad = null
                    val i = g.indexOf(id)
                    if (i >= 0) {
                        graphView.select(i)
                        graphView.center(i)
                    }
                }
                applySearch()
                onPick(graphView.selected)
            }
        }
    }

    private fun savePlaces() {
        if (!graphView.moved) return
        val g = graphView.graph ?: return
        val now = graphView.places()
        graphView.placesSaved()
        store.map.savePlaces(now, g.vertices.map { it.id }.toSet())
    }

    private fun selectedId(): String? {
        val g = graphView.graph ?: return null
        return g.vertices.getOrNull(graphView.selected)?.noteId
    }

    /** Títulos y palabras que ya están en el mapa, para sugerir al escribir. */
    private fun knownNames(): List<String> {
        val g = graphView.graph ?: return emptyList()
        return g.vertices.sortedByDescending { g.degree[g.indexOf(it.id)] }.map { it.label }
    }

    private fun isNodeTitle(key: String) = nodes.any { Keywords.key(it.title) == key }

    // --- Búsqueda ---

    private fun applySearch() {
        val g = graphView.graph ?: return
        val q = Keywords.key(search.text.toString())
        if (q.isEmpty()) {
            graphView.highlight(null)
            return
        }
        // Coincide el nombre o alguna de sus palabras clave.
        val keys = nodes.associate { it.id to Keywords.split(it.keywords).map(Keywords::key) }
        val hits = (0 until g.size).filter { i ->
            val v = g.vertices[i]
            Keywords.key(v.label).contains(q) || v.noteId?.let { id -> keys[id]?.any { it.contains(q) } } == true
        }.toSet()
        graphView.highlight(hits)
    }

    // --- Lo que hace el grafo ---

    override fun onPick(i: Int) {
        val g = graphView.graph
        val v = g?.vertices?.getOrNull(i)
        if (v == null) {
            card.hideSoftly()
            return
        }
        val title = findViewById<TextView>(R.id.card_title)
        val keywords = findViewById<TextView>(R.id.card_keywords)
        val links = findViewById<TextView>(R.id.card_links)
        val thumb = findViewById<ImageView>(R.id.card_thumb)
        val open = findViewById<TextView>(R.id.card_open)
        title.text = v.label
        if (v.ghost) {
            val by = g.backlinks(i).size
            keywords.setText(R.string.map_ghost)
            links.text = resources.getQuantityString(R.plurals.map_ghost_used, by, by)
            thumb.visibility = View.GONE
            open.setText(R.string.map_create_node)
            findViewById<View>(R.id.card_beside).visibility = View.GONE
            findViewById<View>(R.id.card_edit).visibility = View.GONE
        } else {
            val words = nodes.firstOrNull { it.id == v.noteId }?.keywords?.let(Keywords::split).orEmpty()
                .filter { Keywords.key(it) != v.key }
            keywords.text = if (words.isEmpty()) getString(R.string.map_no_keywords) else words.joinToString("  ·  ")
            val out = g.links(i).size
            val inn = g.backlinks(i).size
            links.text = resources.getQuantityString(R.plurals.map_links, g.degree[i], g.degree[i], out, inn)
            open.setText(R.string.map_open)
            findViewById<View>(R.id.card_beside).visibility = View.VISIBLE
            findViewById<View>(R.id.card_edit).visibility = View.VISIBLE
            showThumb(thumb, v.noteId!!)
        }
        card.showSoftly()
    }

    /** La hoja en chico (la miniatura que guarda el editor). */
    private fun showThumb(view: ImageView, id: String) {
        val gen = ++thumbGen
        view.visibility = View.VISIBLE
        view.setImageDrawable(null)
        store.io.execute {
            val f = store.thumbnail(id)
            val bitmap = if (f.isFile) runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull() else null
            runOnUiThread {
                if (isDestroyed || gen != thumbGen) return@runOnUiThread
                if (bitmap != null) view.setImageBitmap(bitmap) else view.visibility = View.GONE
            }
        }
    }

    override fun onOpen(i: Int) {
        val v = graphView.graph?.vertices?.getOrNull(i) ?: return
        val id = v.noteId
        if (id != null) openNode(id, beside = false) else newNode(v.label)
    }

    override fun onHold(i: Int, x: Float, y: Float) {
        val anchor = findViewById<View>(R.id.map_anchor)
        (anchor.layoutParams as FrameLayout.LayoutParams).apply {
            leftMargin = x.toInt()
            topMargin = y.toInt()
        }
        anchor.requestLayout()
        graphView.select(i)
        onPick(i)
        anchor.post { nodeMenu(i, anchor) }
    }

    private fun nodeMenu(i: Int, anchor: View) {
        val v = graphView.graph?.vertices?.getOrNull(i) ?: return
        val id = v.noteId
        PopupMenu(this, anchor).apply {
            if (id == null) {
                menu.add("Crear el nodo «${v.label}»").setOnMenuItemClickListener { newNode(v.label); true }
            } else {
                menu.add(R.string.map_open).setOnMenuItemClickListener { openNode(id, beside = false); true }
                menu.add("Abrir al lado del mapa").setOnMenuItemClickListener { openNode(id, beside = true); true }
                menu.add(R.string.map_edit).setOnMenuItemClickListener { editNode(id); true }
                menu.add("Borrar el nodo").setOnMenuItemClickListener { deleteNode(id, v.label); true }
            }
            Fonts.apply(menu, prefs.font)
            show()
        }
    }

    private fun createSelectedGhost() {
        val v = graphView.graph?.vertices?.getOrNull(graphView.selected) ?: return
        if (v.ghost) newNode(v.label)
    }

    // --- Nodos ---

    private fun newNode(title: String = "") {
        NodeDialog.show(
            this, if (title.isEmpty()) "Nodo nuevo" else "Crear «$title»", title, "",
            knownNames(), ::isNodeTitle, "Crear y escribir",
        ) { t, words -> createNode(t, words) }
    }

    private fun createNode(title: String, words: String) {
        val note = EditorActivity.createNote(store, prefs, null, title = title, pages = prefs.nodePages)
        store.map.setKeywords(note.id, words)
        // Sin vecinos que ya estén en el mapa, aparece donde se estaba mirando.
        val keys = Keywords.split(words).map(Keywords::key)
        val g = graphView.graph
        val near = g != null && g.vertices.any { it.key in keys }
        if (!near) spawn[note.id] = graphView.viewCenter()
        pickAfterLoad = note.id
        openNode(note.id, beside = false)
    }

    private fun editNode(id: String) {
        val node = nodes.firstOrNull { it.id == id } ?: return
        NodeDialog.show(this, "Título y palabras clave", node.title, node.keywords, knownNames(), ::isNodeTitle, "Guardar") { t, words ->
            store.map.setKeywords(id, words)
            if (t == node.title) {
                load()
                return@show
            }
            // Los que lo nombraban pasan al nombre nuevo, salvo que otro nodo se siga llamando así.
            val old = Keywords.key(node.title)
            if (nodes.none { it.id != id && Keywords.key(it.title) == old }) store.map.retitle(node.title, t)
            renameNote(id, t)
        }
    }

    /** El título es el de la nota: se cambia en su archivo (o en la ventana que la tiene abierta). */
    private fun renameNote(id: String, title: String) {
        Tabs.windows.firstOrNull { it != null && it.showingNote() == id }?.let { editor ->
            editor.renameShown(title, relink = false)
            load()
            return
        }
        val now = System.currentTimeMillis()
        // Una pestaña que se dejó hace poco queda en memoria y es lo más nuevo: se cambia ahí, si no
        // al volver a abrirla se vería (y se guardaría) el título viejo.
        NoteCache.peek(id)?.let { e ->
            e.note.title = title
            e.note.modified = now
            store.save(e.note, withThumbnail = false).whenComplete { _, err ->
                runOnUiThread {
                    if (err != null) toast("No se pudo cambiar el título: ${err.message}")
                    load()
                }
            }
            return
        }
        store.io.execute {
            // Ya en el hilo de disco: se escribe acá mismo (save() encolaría detrás de esto).
            val result = runCatching {
                val n = store.load(id)
                n.title = title
                n.modified = now
                store.write(id, store.header(n), n.strokes, n.images, n.texts, n.widgets, n.preservedWidgets)
            }
            runOnUiThread {
                result.exceptionOrNull()?.let { toast("No se pudo cambiar el título: ${it.message}") }
                load()
            }
        }
    }

    private fun deleteNode(id: String, title: String) {
        if (EditorActivity.isOpen(id)) {
            toast("Cerrá primero el nodo, que está abierto")
            return
        }
        confirm("¿Borrar el nodo «$title» con lo que tiene escrito?", getString(R.string.delete)) {
            NoteCache.drop(id)
            store.io.execute {
                store.delete(id)
                runOnUiThread {
                    graphView.select(-1)
                    card.hideSoftly()
                    load()
                }
            }
        }
    }

    /** Abre el nodo para escribir: en toda la pantalla o al lado del mapa. */
    private fun openNode(id: String, beside: Boolean) {
        savePlaces()
        val side = Tabs.windows[1]?.takeIf { !it.isFinishing && it.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
        if (side != null) {
            // Ya hay un nodo al lado: se cambia por este.
            side.showNode(id)
            return
        }
        if (EditorActivity.isOpen(id)) {
            toast(getString(R.string.already_open))
            return
        }
        if (beside) {
            EditorActivity.openBeside(this, id, slot = 1)
        } else {
            startActivity(Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_ID, id))
        }
    }

    companion object {
        /** El nodo a elegir al abrir el mapa. */
        /** Más angosto que esto, la barra de arriba se achica (ver fitWidth). */
        private const val NARROW_DP = 600f
        private const val SEARCH_DP = 240f
        private const val CARD_DP = 340f

        const val EXTRA_SELECT = "elegir"

        /** El mapa, mientras se ve (para que un nodo abierto al lado lo pueda mover). */
        private var visible = java.lang.ref.WeakReference<MapActivity>(null)
        val shown: MapActivity? get() = visible.get()
    }
}

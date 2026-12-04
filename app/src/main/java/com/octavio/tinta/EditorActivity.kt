package com.octavio.tinta

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.FrameMetrics
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.PopupMenu
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.window.layout.WindowMetricsCalculator
import com.octavio.tinta.canvas.Elements
import com.octavio.tinta.canvas.NoteCanvasView
import com.octavio.tinta.canvas.NoteCanvasView.Mode
import com.octavio.tinta.export.ExportSaver
import com.octavio.tinta.export.Exporter
import com.octavio.tinta.export.Render
import com.octavio.tinta.model.Appearance
import com.octavio.tinta.model.Background
import com.octavio.tinta.model.Clipboard
import com.octavio.tinta.model.Find
import com.octavio.tinta.model.Graph2D
import com.octavio.tinta.model.Graph3D
import com.octavio.tinta.model.History
import com.octavio.tinta.model.InkStroke
import com.octavio.tinta.model.Media
import com.octavio.tinta.model.MediaKind
import com.octavio.tinta.model.MeshBuilder
import com.octavio.tinta.model.Note
import com.octavio.tinta.model.NoteImage
import com.octavio.tinta.model.NoteText
import com.octavio.tinta.model.Figure2D
import com.octavio.tinta.model.FigureKind
import com.octavio.tinta.model.Keywords
import com.octavio.tinta.model.MapGraph
import com.octavio.tinta.model.MapNode
import com.octavio.tinta.model.PageLayout
import com.octavio.tinta.model.Pen
import com.octavio.tinta.model.Solid
import com.octavio.tinta.model.SolidKind
import com.octavio.tinta.model.Tool
import com.octavio.tinta.model.Transform
import com.octavio.tinta.model.Viewport
import com.octavio.tinta.model.Widget
import com.octavio.tinta.storage.CloudBackup
import com.octavio.tinta.storage.Designs
import com.octavio.tinta.storage.EditorSave
import com.octavio.tinta.storage.HandText
import com.octavio.tinta.storage.ImageImport
import com.octavio.tinta.storage.Imports
import com.octavio.tinta.storage.NoteStore
import com.octavio.tinta.storage.VistaCache
import com.octavio.tinta.storage.Stickers
import com.octavio.tinta.ui.AudioPlayerBar
import com.octavio.tinta.ui.CaptureBar
import com.octavio.tinta.ui.Chrome
import com.octavio.tinta.ui.Fonts
import com.octavio.tinta.ui.NodeDialog
import com.octavio.tinta.ui.CropDialog
import com.octavio.tinta.ui.DropHint
import com.octavio.tinta.ui.FloatingToolbar
import com.octavio.tinta.ui.PageStrip
import com.octavio.tinta.ui.PageThumbs
import com.octavio.tinta.ui.Popups
import com.octavio.tinta.ui.RecorderBar
import com.octavio.tinta.ui.SearchPanel
import com.octavio.tinta.ui.SelectionBar
import com.octavio.tinta.ui.TabStrip
import com.octavio.tinta.ui.TopBarFit
import com.octavio.tinta.ui.TextBoxEditor
import com.octavio.tinta.ui.TimerPanel
import com.octavio.tinta.ui.TimerState
import com.octavio.tinta.ui.ToolDock
import com.octavio.tinta.ui.VideoPlayer
import com.octavio.tinta.ui.ZoomBar
import com.octavio.tinta.ui.WidgetEditors
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Future
import kotlin.math.min

/**
 * Una mitad de la pantalla con notas en pestañas. La ventana 0 se abre desde la lista; la 1, al
 * lado (ver [Tabs]). Una nota se muestra en una sola ventana a la vez.
 */
class EditorActivity :
    TintaActivity(),
    NoteCanvasView.Listener,
    FloatingToolbar.Callbacks,
    SelectionBar.Callbacks,
    ToolDock.Callbacks,
    TabStrip.Callbacks,
    PageStrip.Callbacks,
    ZoomBar.Callbacks,
    SearchPanel.Callbacks,
    CaptureBar.Callbacks {

    private lateinit var store: NoteStore
    private lateinit var prefs: Prefs
    private lateinit var canvas: NoteCanvasView
    private lateinit var toolbar: FloatingToolbar
    private lateinit var selectionBar: SelectionBar
    private lateinit var dock: ToolDock
    private lateinit var tabs: TabStrip
    private lateinit var recorder: RecorderBar
    private lateinit var player: AudioPlayerBar
    private lateinit var loading: View
    private lateinit var timer: TimerPanel
    private lateinit var pageThumbs: PageThumbs
    private lateinit var pageStrip: PageStrip
    private lateinit var zoomBar: ZoomBar
    private lateinit var searchPanel: SearchPanel
    private lateinit var captureBar: CaptureBar
    private lateinit var textEditor: TextBoxEditor
    private var textTool = false
    private var pendingTextBox: RectF? = null

    /** Lo marcado con la herramienta de captura (rectángulo del mundo), o null. */
    private var captureArea: RectF? = null
    private val captureScreen = RectF()

    /** Copia en curso: si llega otra más nueva, la que termina tarde no pisa el portapapeles. */
    @Volatile private var captureCopy = 0
    private val clipboardWrite = Any()

    /** Los renglones leídos de la nota abierta, y para qué versión de la nota (su `modified`). */
    private var searchLines: List<HandText.Line>? = null
    private var searchLinesAt = 0L
    private var searchReading = false
    private var searchHits: List<HandText.Line> = emptyList()

    /** Lo que hay que buscar al terminar de abrir la nota (al venir de la búsqueda de la lista). */
    private var pendingSearch: String? = null

    /** Las miniaturas se rehacen un rato después del último cambio, no con cada trazo. */
    private val thumbsUpdate = Runnable { updatePageStrip(snapshot = true) }
    private lateinit var exitFullscreen: ImageButton

    /** Dónde va la nota de una pestaña que se arrastra fuera de la barra (ver [onTabDragOut]). */
    private lateinit var dropHint: DropHint

    /** Qué le toca a la barra de arriba de esta mitad (ver [applyTopRole]). */
    private var topBack = true
    private var topButtons = true

    /** Esta ventana: 0 la de la lista, 1 la de al lado. */
    private var slot = 0

    private var note: Note? = null
    private var history: History? = null
    private var meshes: MeshBuilder? = null

    /** Sube cuando la foto guardada ya no se espera: el hilo que la lee la descarta. */
    private var vistaGen = 0

    /** La nota que se está leyendo del disco para mostrar. */
    private var loadingId: String? = null

    /** Títulos de las notas, para las pestañas. */
    private val titles = HashMap<String, String>()

    private var pens: List<Pen> = emptyList()
    private var selected = 0
    private var mode = Mode.PEN

    /** A qué volver cuando se apaga el láser. */
    private var previousMode = Mode.PEN

    /** Qué falta escribir. No se baja al encolar: recién cuando el archivo quedó en disco. */
    private val saves = EditorSave()

    /** Escritura en curso, para esperarla al pausar o al salir. */
    private var saving: Saving? = null

    private val handler = Handler(Looper.getMainLooper())

    /** El próximo autosave también rehace la miniatura: es el reintento de un guardado que la pedía. */
    private var autosaveThumbnail = false
    private val autosave = Runnable {
        val thumb = autosaveThumbnail
        autosaveThumbnail = false
        save(withThumbnail = thumb)
    }
    private val selectionRect = RectF()

    private val pickMedia = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@registerForActivityResult
        val mime = contentResolver.getType(uri).orEmpty()
        if (mime.startsWith("video/")) addVideo(uri) else addImage(uri)
    }
    private val askMicrophone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording() else toast("Sin permiso para el micrófono no se puede grabar")
    }

    /** Qué hacer con el diseño que se termine de agregar: ponerlo donde se pidió (la nota, una hoja). */
    private var designTarget: ((File) -> Unit)? = null
    private val pickDesign = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = designTarget
        designTarget = null
        if (uri == null) return@registerForActivityResult
        toast("Agregando el diseño…")
        store.io.execute {
            val result = runCatching { Designs.add(this, uri) }
            runOnUiThread {
                result.onSuccess { f -> target?.invoke(f) ?: toast("Diseño agregado a «Mis diseños»") }
                    .onFailure { toast("No se pudo usar ese archivo: ${it.message}") }
            }
        }
    }

    /** "Guardar como…" de una exportación. Tiene que existir antes de que la pantalla arranque. */
    private val exportSaver = ExportSaver(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_editor)
        SideBySide.watch(this)
        findViewById<View>(R.id.root).padForSystemBars { prefs.fullscreen }
        store = NoteStore.get(this)
        prefs = Prefs(this)
        Diag.init(this)
        slot = intent.getIntExtra(EXTRA_SLOT, 0).coerceIn(0, 1)
        canvas = findViewById(R.id.canvas)
        canvas.listener = this
        canvas.onNeedMeshes = { ensureMeshes() }
        canvas.dark = isDark
        loading = findViewById(R.id.loading)
        tabs = findViewById(R.id.tabs)
        tabs.callbacks = this

        // Con dos notas a la vista hay una sola franja arriba: la flecha y los botones actúan sobre
        // la nota que se está usando (la última que se tocó), esté en la mitad que esté.
        findViewById<View>(R.id.back).setOnClickListener { leaveEditor() }
        findViewById<View>(R.id.search).setOnClickListener { target().toggleSearch() }
        findViewById<View>(R.id.sheet).setOnClickListener { val t = target(); t.pickSheet(t.popupAnchor(it, this)) }
        findViewById<View>(R.id.beside).setOnClickListener { val t = target(); t.chooseNote(t.popupAnchor(it, this), beside = true) }
        findViewById<ImageButton>(R.id.dark).apply {
            setImageResource(if (isDark) R.drawable.ic_light else R.drawable.ic_dark)
            contentDescription = getString(if (isDark) R.string.light_mode else R.string.dark_mode)
            setOnClickListener { toggleDark() }
        }
        findViewById<View>(R.id.fit).setOnClickListener { target().canvas.fitToContent(animate = true) }
        findViewById<View>(R.id.export).setOnClickListener { v ->
            val t = target()
            Popups.exportFormats(t, t.popupAnchor(v, this)) { format, saveAs -> t.export(format, saveAs) }
        }
        findViewById<View>(R.id.fullscreen).setOnClickListener { setFullscreen(true) }
        findViewById<View>(R.id.node_map).apply {
            tip(contentDescription)
            setOnClickListener { showOnMap() }
        }
        findViewById<View>(R.id.node_edit).apply {
            tip(contentDescription)
            setOnClickListener { editNode() }
        }
        findViewById<View>(R.id.node_title).setOnClickListener { editNode() }
        findViewById<View>(R.id.node_keywords).setOnClickListener { editNode() }
        findViewById<View>(R.id.node_links).setOnClickListener { nodeLinks(it) }
        listOf(R.id.search, R.id.sheet, R.id.beside, R.id.dark, R.id.fit, R.id.fullscreen, R.id.export).forEach {
            findViewById<View>(it).apply { tip(contentDescription) }
        }
        TopBarFit.install(findViewById(R.id.topbar))

        setupOverlays()
        dropHint = DropHint(this).also { (window.decorView as ViewGroup).addView(it, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
        applyColors()
        setFullscreen(prefs.fullscreen, both = false)

        Tabs.windows[slot]?.takeIf { it !== this && !it.isFinishing }?.finish() // una sola pantalla por ventana
        Tabs.windows[slot] = this
        // Al volver a crearse (por ejemplo, al cambiar de modo) sigue en la pestaña que mostraba.
        val again = savedInstanceState?.let { Tabs.lastShown(slot) }
        val id = again ?: intent.getStringExtra(EXTRA_ID) ?: Tabs.list(prefs, slot).firstOrNull() ?: return finish()
        if (savedInstanceState == null) pendingSearch = intent.getStringExtra(EXTRA_SEARCH)?.takeIf { it.isNotBlank() }
        // Un nodo del mapa reemplaza al nodo que hubiera en las pestañas: si no, cada nodo que se
        // abre desde el mapa deja una pestaña más.
        if (savedInstanceState == null && store.map.isNode(id)) {
            for (t in Tabs.list(prefs, slot)) if (t != id && store.map.isNode(t) && Tabs.showing(t) < 0) Tabs.remove(prefs, slot, t)
        }
        loadTitles()
        openTab(id)
        // La nota que se acaba de abrir (al lado o sola) es la que se va a usar.
        if (savedInstanceState == null) Tabs.activeSlot = slot
        refreshBars()
        // Al dividirse o juntarse las mitades (o girar), cada ventana cambia de tamaño: ahí se vuelve a
        // ver qué mitad lleva las barras.
        window.decorView.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) {
                handler.removeCallbacks(barsCheck)
                handler.post(barsCheck)
            }
        }
        window.addOnFrameMetricsAvailableListener(slowFrames, frameHandler)
    }

    override fun onResume() {
        super.onResume()
        // Una nota pudo borrarse desde la lista.
        Tabs.prune(prefs) { store.file(it).exists() }
        loadTitles()
        updateNodeBar()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(closedCheck)
        handler.removeCallbacks(barsCheck)
        runCatching { window.removeOnFrameMetricsAvailableListener(slowFrames) }
        meshes?.cancel()
        recorder.cancel()
        val n = note
        val h = history
        if (n != null && h != null && isChangingConfigurations) NoteCache.put(NoteCache.Entry(n, h, saves.rememberDirty, saves.thumbnailStale), always = true)
        // Si ya hay otra pantalla en esta ventana, la nota que muestra es suya.
        if (Tabs.windows[slot] === this) {
            Tabs.setActive(slot, null)
            Tabs.windows[slot] = null
            // Se cerró la mitad de al lado: sus pestañas vuelven a la ventana principal.
            if (slot == 1 && isFinishing && !isChangingConfigurations) {
                Tabs.moveAll(prefs, 1, 0)
                Tabs.windows[0]?.tabsChanged()
            }
            // La nota que sigue a la vista se queda con las barras y es la que se usa.
            if (!isChangingConfigurations) {
                if (Tabs.activeSlot == slot) Tabs.activeSlot = 1 - slot
                Tabs.windows[1 - slot]?.refreshBars()
            }
        }
    }

    // --- Una sola barra con dos notas a la vista ---
    //
    // Con dos notas a la vista, la barra lateral y la de lápices quedan fijas en una sola mitad: la
    // del lado donde está la barra lateral (una arriba de la otra, la mitad donde estaba la de
    // lápices). Las herramientas son las mismas en las dos notas; lo que es de una nota (deshacer,
    // hojas, foto, lupa, gráficos...) va a la última que se tocó.

    private val barsCheck = Runnable {
        refreshBars()
        otherShown()?.refreshBars()
    }

    /** La otra mitad, si está a la vista. */
    private fun otherShown(): EditorActivity? = Tabs.windows[1 - slot]?.takeIf {
        it !== this && !it.isFinishing && it.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }

    /** Si esta mitad lleva las barras: sola, o la del lado elegido. */
    private fun holdsBars(): Boolean {
        val other = otherShown() ?: return true
        val mine = screenBounds()
        val theirs = other.screenBounds()
        return when {
            mine.left != theirs.left -> (mine.left > theirs.left) == prefs.dockRight
            mine.top != theirs.top -> (mine.top > theirs.top) == (prefs.toolbarY >= 0.5f)
            else -> slot == 0
        }
    }

    /**
     * Dónde está esta ventana en la pantalla. Recién dividida, lo que informa el sistema puede ser
     * todavía la ventana entera; por eso se mira la vista ya ubicada y se vuelve a decidir con cada
     * cambio de tamaño (ver `onCreate`).
     */
    private fun screenBounds(): android.graphics.Rect {
        val decor = window.decorView
        if (decor.width > 0 && decor.height > 0) {
            decor.getLocationOnScreen(location)
            return android.graphics.Rect(location[0], location[1], location[0] + decor.width, location[1] + decor.height)
        }
        return WindowMetricsCalculator.getOrCreate().computeCurrentWindowMetrics(this).bounds
    }

    /** La mitad que muestra las barras (esta, si está sola). */
    private fun barsWindow(): EditorActivity =
        if (dock.isVisible) this else otherShown()?.takeIf { it.dock.isVisible } ?: this

    /** Si esta es la nota que se está usando (o está sola). */
    private fun isActive() = Tabs.activeSlot == slot || otherShown() == null

    /** La nota que se está usando: la última que se tocó. */
    private fun target(): EditorActivity = if (isActive()) this else otherShown() ?: this

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // Tocar una nota (fuera de las barras) la vuelve la que se usa. No cambia nada en pantalla
        // salvo deshacer y la lupa de las barras.
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && !onBars(ev) && !onTopButtons(ev)) becomeActive()
        return super.dispatchTouchEvent(ev)
    }

    /** Si el toque cae en los botones de arriba (no en las pestañas): actúan sobre la nota en uso, no la cambian. */
    private fun onTopButtons(ev: MotionEvent): Boolean {
        if (!::tabs.isInitialized) return false
        val bar = findViewById<View>(R.id.topbar)
        if (!bar.isShown) return false
        bar.getLocationInWindow(location)
        val x = ev.x - location[0]
        val y = ev.y - location[1]
        return y >= 0 && y < bar.height && x >= tabs.right && x < bar.width
    }

    private val location = IntArray(2)

    /** Si el toque cae en la barra lateral o en la de lápices. */
    private fun onBars(ev: MotionEvent): Boolean {
        if (!::dock.isInitialized || !dock.isVisible) return false
        val box = dock.parent as? View ?: return false
        box.getLocationInWindow(location)
        val x = ev.x - location[0]
        val y = ev.y - location[1]
        if (dock.occupied()?.contains(x, y) == true) return true
        return x >= toolbar.x && x < toolbar.x + toolbar.width && y >= toolbar.y && y < toolbar.y + toolbar.height
    }

    private fun becomeActive() {
        if (Tabs.activeSlot == slot || !::dock.isInitialized) return
        Tabs.activeSlot = slot
        if (otherShown() != null) Diag.log("nota en uso: ventana $slot")
        showActiveState()
        showFocus()
    }

    /** La pestaña elegida de la nota que no se usa se ve apagada. */
    private fun showFocus() {
        if (!::tabs.isInitialized) return
        tabs.focused = isActive()
        otherShown()?.let { it.tabs.focused = it.isActive() }
    }

    /**
     * Las dos barras de arriba forman una franja: a un costado la flecha, al otro los botones; las
     * pestañas, sobre cada nota. Una arriba de la otra, la de arriba lleva todo y la de abajo sólo
     * sus pestañas.
     */
    private fun applyTopRole() {
        val other = otherShown()
        var back = true
        var buttons = true
        if (other != null) {
            val mine = screenBounds()
            val theirs = other.screenBounds()
            when {
                mine.left != theirs.left -> {
                    back = mine.left < theirs.left
                    buttons = !back
                }
                mine.top != theirs.top -> {
                    back = mine.top < theirs.top
                    buttons = back
                }
            }
        }
        topBack = back
        topButtons = buttons
        TopBarFit.setRole(findViewById(R.id.topbar), back, buttons)
        if (::exitFullscreen.isInitialized) exitFullscreen.visibility = if (prefs.fullscreen && back) View.VISIBLE else View.GONE
    }

    /** Dónde abrir la ventanita de un botón de arriba: junto al botón, o en esta mitad si el botón está en la otra. */
    private fun popupAnchor(button: View, bar: EditorActivity): View =
        if (bar === this) shownAnchor(button) else findViewById(R.id.top_anchor)

    private fun toggleSearch() {
        if (searchPanel.isOpen) closeSearch() else openSearch()
    }

    /** La flecha: vuelve a la lista. Con dos notas a la vista (una sola franja arriba), se cierran las dos. */
    private fun leaveEditor() {
        otherShown()?.finish()
        finish()
    }

    /** Lo que muestran las barras de la nota que se usa: si se puede deshacer, y la lupa. */
    private fun showActiveState() {
        if (!::dock.isInitialized) return
        updateUndo()
        if (isActive()) barsWindow().dock.setLabel(ToolDock.Tool.ZOOM, null, highlighted = canvas.zoomOn)
    }

    /** Muestra las barras si esta mitad las lleva. */
    fun refreshBars() {
        if (!::dock.isInitialized || isFinishing) return
        splitShown = otherShown() != null
        setBarsShown(holdsBars())
        applyTopRole()
        // Deshacer y la lupa, de la nota que se usa (pudo cerrarse la otra mitad).
        if (dock.isVisible) target().showActiveState()
        showFocus()
    }

    private fun setBarsShown(shown: Boolean) {
        if (dock.isVisible == shown && toolbar.isVisible == shown) return
        if (splitShown) Diag.log("barras ${if (shown) "en" else "fuera de"} la ventana $slot")
        dock.isVisible = shown
        toolbar.isVisible = shown
        timer.isVisible = shown && prefs.timerVisible
        if (shown) {
            // Como estaban en la otra mitad: de qué lado, plegada, el orden, dónde iba la de lápices.
            dock.setOrder(prefs.dockOrder)
            dock.setState(prefs.dockRight, prefs.dockCollapsed)
            dock.setBias(prefs.dockBias)
            toolbar.vertical = prefs.toolbarVertical
            toolbar.placeAt(prefs.toolbarX, prefs.toolbarY)
        }
        keepToolbarClear()
    }

    /** Las herramientas son las mismas en las dos notas: toma las que se eligieron en la otra. */
    private fun followTools(from: EditorActivity) {
        pens = from.pens
        selected = from.selected
        mode = from.mode
        previousMode = from.previousMode
        if (textTool != from.textTool) {
            textTool = from.textTool
            canvas.placingText = textTool
        }
        canvas.eraserRadius = from.canvas.eraserRadius
        canvas.partialErase = from.canvas.partialErase
        canvas.lassoFilter = from.canvas.lassoFilter
        applyTool(push = false)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Girar la tablet o dividir la ventana cambia qué mitad está de qué lado.
        handler.post(barsCheck)
    }

    // --- Cuadros lentos ---

    /** Si hay dos notas a la vista (para el registro, que corre en otro hilo). */
    @Volatile private var splitShown = false

    /** Anota en diag.txt cada cuadro de esta ventana que tarda más de [SLOW_FRAME_MS], con sus partes. */
    private val slowFrames = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
        fun ms(id: Int) = metrics.getMetric(id) / 1_000_000
        val total = ms(FrameMetrics.TOTAL_DURATION)
        if (total < SLOW_FRAME_MS) return@OnFrameMetricsAvailableListener
        val gpu = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) ms(FrameMetrics.GPU_DURATION) else -1
        Diag.log(
            "cuadro lento $total ms (ventana $slot, ${if (splitShown) "dos notas" else "sola"}): " +
                "espera ${ms(FrameMetrics.UNKNOWN_DELAY_DURATION)}, entrada ${ms(FrameMetrics.INPUT_HANDLING_DURATION)}, " +
                "animación ${ms(FrameMetrics.ANIMATION_DURATION)}, medir ${ms(FrameMetrics.LAYOUT_MEASURE_DURATION)}, " +
                "dibujar ${ms(FrameMetrics.DRAW_DURATION)}, sincronizar ${ms(FrameMetrics.SYNC_DURATION)}, " +
                "mandar ${ms(FrameMetrics.COMMAND_ISSUE_DURATION)}, intercambiar ${ms(FrameMetrics.SWAP_BUFFERS_DURATION)}, gpu $gpu",
        )
    }

    // --- Cerrar una mitad ---

    /** Se abrió otra pantalla encima en esta mitad (el selector de fotos): no es que se cerró. */
    private var childOpen = false

    private val closedCheck = Runnable { mergeIntoOther() }

    override fun onStart() {
        super.onStart()
        childOpen = false
        handler.removeCallbacks(closedCheck)
        // Después de onStart: recién ahí esta pantalla cuenta como a la vista para la otra mitad.
        handler.post(barsCheck)
    }

    override fun onStop() {
        super.onStop()
        // Si la otra mitad sigue a la vista y no tenía las barras, ahora las muestra ella.
        otherShown()?.refreshBars()
        // Si al rato esta mitad sigue sin verse pero la otra sí, es que se cerró esta mitad
        // (arrastrando la división hasta el borde, o poniendo otra app en su lugar). Con el botón de
        // inicio se dejan de ver las dos y no pasa nada.
        if (!isChangingConfigurations && !isFinishing && !childOpen) handler.postDelayed(closedCheck, CLOSED_CHECK_MS)
    }

    /** Las pestañas de esta mitad pasan a la que quedó a la vista, y esta pantalla se cierra. */
    private fun mergeIntoOther() {
        if (isFinishing || lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val other = Tabs.windows[1 - slot] ?: return
        if (other === this || other.isFinishing || !other.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        leaveCurrent()
        Tabs.moveAll(prefs, slot, 1 - slot)
        other.tabsChanged()
        finish()
    }

    /** Abre otra pantalla (selector, compartir) sin que esta mitad crea que la cerraron. */
    private fun launching(action: () -> Unit) {
        childOpen = true
        action()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(autosave)
        if (recorder.recording) recorder.stop()
        canvas.finishPending() // lo que se estaba moviendo vuelve a la nota antes de guardarla
        save(withThumbnail = true, wait = true)
        // Después del guardado (va en el mismo hilo de disco): la copia en Drive, si hay cambios.
        CloudBackup.get(this).backup()
    }

    // --- Pestañas ---

    /** Muestra en esta ventana la nota `id`, en su pestaña (que se agrega si no estaba). */
    fun openTab(id: String) {
        if (id == note?.id || id == loadingId) return
        val other = Tabs.showing(id)
        if (other >= 0 && other != slot) {
            toast(getString(R.string.already_open))
            return
        }
        leaveCurrent()
        Tabs.add(prefs, slot, id)
        Tabs.setActive(slot, id)
        refreshTabs()
        NoteCache.take(id)?.let { e ->
            saves.shown(e.dirty, e.thumbnailStale)
            show(e.note, e.history)
            // Un guardado que falló al salir deja la nota sucia: se reintenta al volver a verla.
            if (saves.rememberDirty || saves.thumbnailStale) scheduleAutosave(withThumbnail = saves.thumbnailStale)
            return
        }
        loadingId = id
        loading.visibility = View.VISIBLE
        store.io.execute {
            val clipFiles = Clipboard.clip?.let { c -> c.images.map { it.file } + c.widgets.flatMap { it.files } }.orEmpty()
            val result = runCatching { store.load(id).also { store.cleanMedia(it, clipFiles) } }
            runOnUiThread {
                if (isDestroyed || loadingId != id) return@runOnUiThread
                loadingId = null
                loading.visibility = View.GONE
                result.onSuccess {
                    saves.shown(dirty = false, thumbnailStale = false)
                    show(it, History())
                }.onFailure {
                    toast("No se pudo abrir la nota: ${it.message}", long = true)
                    Tabs.remove(prefs, slot, id)
                    Tabs.setActive(slot, null)
                    val next = Tabs.list(prefs, slot).firstOrNull()
                    if (next == null) finish() else openTab(next)
                }
            }
        }
    }

    /** Guarda la nota que se ve y la deja en memoria para volver rápido a su pestaña. */
    private fun leaveCurrent() {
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
        val pending = saves.rememberDirty || saves.thumbnailStale
        NoteCache.put(NoteCache.Entry(n, history ?: History(), saves.rememberDirty, saves.thumbnailStale), always = pending)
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

    private fun closeTab(id: String) {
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

    /** La otra ventana se quedó con una de nuestras pestañas. */
    fun tabsChanged() = refreshTabs()

    private fun refreshTabs() {
        val current = note
        val list = Tabs.list(prefs, slot).map { id -> id to ((if (id == current?.id) current.title else null) ?: titles[id] ?: "…") }
        tabs.setTabs(list, current?.id ?: loadingId)
    }

    private fun loadTitles() {
        store.io.execute {
            val all = store.list()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                for (info in all) titles[info.id] = info.title
                refreshTabs()
            }
        }
    }

    override fun onTabClick(id: String) {
        if (id == note?.id) rename() else openTab(id)
    }

    override fun onTabClose(id: String) = closeTab(id)

    override fun onTabsReordered(ids: List<String>) {
        Tabs.reorder(prefs, slot, ids)
        refreshTabs()
    }

    override fun onTabMenu(id: String, anchor: View) {
        PopupMenu(this, anchor).apply {
            if (id == note?.id) menu.add(R.string.rename).setOnMenuItemClickListener { rename(); true }
            menu.add(R.string.move_beside).setOnMenuItemClickListener {
                moveBeside(id)
                true
            }
            menu.add(R.string.close_tab).setOnMenuItemClickListener { closeTab(id); true }
            show()
        }
    }

    override fun onAddTab(anchor: View) = chooseNote(anchor, beside = false)

    /** La pestaña pasa a la otra mitad (que se abre si no estaba). */
    private fun moveBeside(id: String) {
        closeTab(id)
        openBeside(this, id, 1 - slot)
    }

    // --- Arrastrar una pestaña para ver dos notas a la vez ---

    private class Drop(val zone: android.graphics.Rect?, val hot: Boolean, val label: String)

    /** Dónde quedaría la nota `id` si se suelta en (rawX, rawY) de la pantalla. */
    private fun dropFor(rawX: Float, rawY: Float): Drop {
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

    private fun canvasOnScreen(): android.graphics.Rect {
        val at = IntArray(2)
        canvas.getLocationOnScreen(at)
        return android.graphics.Rect(at[0], at[1], at[0] + canvas.width, at[1] + canvas.height)
    }

    override fun onTabDragOut(id: String, title: String, rawX: Float, rawY: Float) {
        val d = dropFor(rawX, rawY)
        dropHint.face = Fonts.typeface(prefs.font)
        dropHint.show(d.zone, d.hot, d.label, title, rawX, rawY)
        otherShown()?.let {
            it.dropHint.face = dropHint.face
            it.dropHint.show(d.zone, d.hot, d.label, title, rawX, rawY)
        }
    }

    override fun onTabDragOutEnd(id: String, rawX: Float, rawY: Float, drop: Boolean) {
        val d = dropFor(rawX, rawY)
        dropHint.hide()
        otherShown()?.dropHint?.hide()
        if (!drop || !d.hot) return
        Diag.log("pestaña llevada al lado (ventana $slot)")
        val other = otherShown()
        moveBeside(id)
        // La que se llevó es la que se va a usar (una que se abre al lado ya lo es al abrirse).
        other?.takeIf { !it.isFinishing }?.becomeActive()
    }

    /** Elige una nota (o una nueva) para abrirla en una pestaña o en la otra mitad. */
    private fun chooseNote(anchor: View, beside: Boolean) {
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

    private fun show(n: Note, h: History) {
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

    /**
     * El botón lateral del lápiz. Sólo manda el toque, no cuánto está apretado: pasa al borrador y,
     * de nuevo, al primer lápiz. Puede llegar en los eventos del lápiz (lo ve el lienzo), como tecla
     * del lápiz, o, en el Lenovo Tab Pen Plus, como tecla de su "control multimedia" por Bluetooth.
     */
    @SuppressLint("InlinedApi")
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (isPenButtonKey(keyCode, event)) {
            if (event.repeatCount == 0) {
                Diag.log("tecla del botón: $event de ${event.device?.name}")
                canvas.penButton(down = true, event.eventTime)
            }
            return true
        }
        if (event.device?.supportsSource(InputDevice.SOURCE_STYLUS) == true) Diag.log("tecla del lápiz: $event")
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (isPenButtonKey(keyCode, event)) {
            // Soltar no alterna: el clic ya contó al bajar. Se consume la tecla para que no haga otra cosa.
            canvas.penButton(down = false, event.eventTime)
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun isPenButtonKey(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode in STYLUS_KEYS) return true
        val d = event.device ?: return false
        // Las teclas que manda el lápiz por Bluetooth (no las del volumen ni las de un teclado).
        return d.name.contains("pen", ignoreCase = true) && !d.supportsSource(InputDevice.SOURCE_STYLUS) &&
            keyCode != KeyEvent.KEYCODE_BACK
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        // Con dos notas en paralelo, lo que se cambió en la otra (modo, lápices) vale acá también.
        if (prefs.dark != isDark || prefs.look != lookShown) {
            refreshLook()
            return
        }
        val saved = prefs.pens
        if (saved != pens) {
            pens = saved
            selected = selected.coerceIn(0, pens.lastIndex)
            applyTool()
        }
        canvas.lassoFilter = prefs.lassoFilter
        canvas.holdToErase = prefs.holdToErase
        canvas.holdForShapes = prefs.holdForShapes
        canvas.fingerUndo = prefs.fingerUndo
    }

    // --- Lienzo ---

    override fun onStrokesAdded(strokes: List<InkStroke>) {
        val n = note ?: return
        history?.add(n.strokes, strokes) ?: return
        ensureMeshes()
        changed(redraw = false)
    }

    override fun onStrokesErased(removed: List<Pair<Int, InkStroke>>) {
        val n = note ?: return
        history?.recordRemoved(n.strokes, removed) ?: return
        ensureMeshes()
        changed(redraw = false)
    }

    override fun onEdited(edit: History.Edit) {
        history?.record(edit) ?: return
        ensureMeshes()
        changed(redraw = false)
    }

    override fun onViewportChanged() {
        saves.viewportEdited()
        if (note?.pages?.paged == true) pageStrip.setCurrent(canvas.currentPage())
        if (meshes == null && canvas.vistaZoomNeedsMeshes()) ensureMeshes()
    }

    /** Arma las mallas si todavía se está mostrando sólo la foto. */
    private fun ensureMeshes() {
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
    private fun decodeVista(saved: VistaCache.Saved): List<Pair<Bitmap, RectF>>? {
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

    override fun onSelectionChanged() {
        val shown = canvas.selectionScreenBounds(selectionRect)
        val editAs = when {
            canvas.selectedWidget is Media -> SelectionBar.Edit.PLAY
            canvas.selectedWidget != null -> SelectionBar.Edit.WIDGET
            canvas.selectedImage != null -> SelectionBar.Edit.CROP
            canvas.selectedText != null -> SelectionBar.Edit.TEXT
            else -> null
        }
        selectionBar.showFor(if (shown && !canvas.busy) selectionRect else null, canvas.selectionHasInk, editAs)
        if (captureArea != null && canvas.captureOnScreen(captureScreen)) captureBar.showFor(captureScreen)
    }

    /** El botón lateral: al borrador, y de nuevo al primer lápiz de la barra. */
    override fun onStylusButtonClick() {
        if (mode == Mode.ERASER) backToFirstPen()
        else {
            leaveTextTool()
            mode = Mode.ERASER
            applyTool()
        }
    }

    /** Sale del borrador y deja elegido el primer lápiz de la barra. */
    private fun backToFirstPen() {
        leaveTextTool()
        selected = 0
        mode = Mode.PEN
        applyTool()
    }

    override fun onMediaTap(media: Media) = play(media)

    override fun onPagesChanged(pages: PageLayout) {
        note?.pages = pages
        changed(redraw = false)
        if (::pageStrip.isInitialized && pages.paged) {
            pageStrip.setPages(canvas.pageCount, pages.height / pages.width.coerceAtLeast(1f), pages.names)
        }
    }

    /** `redraw`: la lista cambió desde acá (deshacer, borrar todo) y el lienzo no lo sabe. */
    private fun changed(redraw: Boolean) {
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

    // --- Buscar en lo escrito ---

    private fun openSearch(query: String? = null) {
        val n = note ?: return
        val box = findViewById<View>(R.id.canvas_box)
        searchPanel.layoutParams = (searchPanel.layoutParams as FrameLayout.LayoutParams).apply {
            width = min(dp(SearchPanel.WIDTH_DP).toInt(), box.width - dp(16f).toInt()).coerceAtLeast(dp(220f).toInt())
        }
        searchPanel.setMaxListHeight((box.height * 0.5f).toInt())
        searchPanel.open(query)
        if (searchLines == null || searchLinesAt != n.modified) readHandwriting()
    }

    private fun closeSearch() {
        if (!searchPanel.isOpen) return
        searchPanel.close()
        canvas.clearFound()
        searchHits = emptyList()
        if (searchReading) HandText.get(this).cancel()
        searchReading = false
    }

    /** Lee la letra de la nota (lo que cambió desde la última vez) y después busca. */
    private fun readHandwriting() {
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

    override fun onSearch(query: String) {
        val n = note ?: return
        // Se escribió algo desde la última lectura: se vuelve a leer (sólo lo nuevo) y se busca.
        if (!searchReading && (searchLines == null || searchLinesAt != n.modified)) readHandwriting() else runSearch()
    }

    private fun runSearch() {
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

    override fun onPick(k: Int) {
        if (k !in searchHits.indices) return
        canvas.showFound(searchHits.map { RectF(it.left, it.top, it.right, it.bottom) }, k)
        searchPanel.setCurrent(k)
    }

    override fun onSearchClose() = closeSearch()

    private fun count(k: Int, one: String, many: String) = if (k == 1) "1 $one" else "$k $many"

    // --- Miniaturas de las hojas ---

    /** Muestra la tira si la nota tiene hojas; con `snapshot`, le pasa una copia nueva de la nota. */
    private fun updatePageStrip(snapshot: Boolean) {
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

    // --- Lupa ---

    private fun setZoom(on: Boolean) {
        if (on && (mode == Mode.LASSO || mode == Mode.LASER)) {
            mode = Mode.PEN
            applyTool()
        }
        canvas.setZoom(on)
        if (isActive()) barsWindow().dock.setLabel(ToolDock.Tool.ZOOM, null, highlighted = on)
    }

    override fun onZoomChanged() {
        val r = RectF()
        zoomBar.showFor(if (canvas.zoomPanelRect(r)) r else null)
    }

    override fun onZoomBack() = canvas.zoomMove(-0.5f)
    override fun onZoomForward() = canvas.zoomMove(0.5f)
    override fun onZoomNewLine() = canvas.zoomNewLine()
    override fun onZoomBigger() = canvas.zoomResize(1 / 1.25f)
    override fun onZoomSmaller() = canvas.zoomResize(1.25f)
    override fun onZoomClose() = setZoom(false)

    override fun onPageCountChanged(count: Int) {
        val n = note ?: return
        if (n.pages.paged) pageStrip.setPages(count, n.pages.height / n.pages.width, n.pages.names)
    }

    override fun onPageClick(k: Int) = canvas.scrollToPage(k, animate = true)

    override fun onPageMove(from: Int, to: Int) {
        loading.visibility = View.VISIBLE
        canvas.movePage(from, to) { loading.visibility = View.GONE }
    }

    override fun onAddPage() = canvas.addPageAtEnd()

    override fun onPageLabel(k: Int) = renamePage(k)

    private fun renamePage(k: Int) {
        askText("Nombre de la hoja ${k + 1}", canvas.pages.nameOf(k)) { canvas.renamePage(k, it) }
    }

    override fun onStripCollapsed(collapsed: Boolean) {
        prefs.pageStripCollapsed = collapsed
    }

    private fun scheduleAutosave(withThumbnail: Boolean) {
        autosaveThumbnail = withThumbnail
        handler.removeCallbacks(autosave)
        handler.postDelayed(autosave, AUTOSAVE_MS)
    }

    /**
     * Encola la nota en el hilo de disco. Con `wait`, espera a que el sync y el rename terminen
     * (con tope [EditorSave.WAIT_MS]) para que al pausar o al salir el proceso no muera con el
     * archivo a medias. Si la escritura falla, la nota sigue sucia y se reintenta.
     */
    private fun save(withThumbnail: Boolean, wait: Boolean = false) {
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
                val future = store.save(n, attempt.withThumbnail)
                val job = Saving(attempt, n.id, future)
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

    /** Espera la escritura en curso. Si se vence el tope, la nota sigue sucia y el hilo de disco sigue. */
    private fun awaitSaving() {
        val job = saving ?: return
        val outcome = EditorSave.await(job.future) ?: return
        if (outcome.timedOut) return
        settle(job, outcome.error)
    }

    /** Corre en el hilo de la pantalla, una sola vez por escritura. */
    private fun settle(job: Saving, error: Throwable?) {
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

    private class Saving(
        val attempt: EditorSave.Attempt,
        val noteId: String,
        val future: Future<*>,
    ) {
        private var settled = false
        fun claim(): Boolean = if (settled) false else {
            settled = true
            true
        }
    }

    private fun updateUndo() {
        if (!::dock.isInitialized || !isActive()) return
        val h = history
        // Las barras pueden estar en la otra mitad: muestran lo de la nota que se usa.
        barsWindow().toolbar.setUndoState(h?.canUndo == true, h?.canRedo == true)
    }

    // --- Barras ---

    private fun setupOverlays() {
        val box = findViewById<FrameLayout>(R.id.canvas_box)
        fun wrap() = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT)
        dock = ToolDock(this)
        dock.callbacks = this
        box.addView(dock, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL))
        dock.setOrder(prefs.dockOrder)
        dock.setState(prefs.dockRight, prefs.dockCollapsed)
        dock.setBias(prefs.dockBias)
        dock.onPlaced = { keepToolbarClear() }
        toolbar = FloatingToolbar(this, isDark)
        toolbar.callbacks = this
        toolbar.vertical = prefs.toolbarVertical
        toolbar.placeAt(prefs.toolbarX, prefs.toolbarY)
        box.addView(toolbar, wrap())
        // Sólo si cambió el tamaño (pantalla dividida, girar): el listener también salta con cada
        // cambio de adentro (el reloj, cada segundo), y si no la barra volvía a donde estaba
        // mientras se la arrastraba.
        box.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) {
                toolbar.placeAt(prefs.toolbarX, prefs.toolbarY)
                keepToolbarClear()
            }
        }
        selectionBar = SelectionBar(this)
        selectionBar.callbacks = this
        box.addView(selectionBar, wrap())
        recorder = RecorderBar(this)
        recorder.onDone = ::addRecording
        box.addView(recorder, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(12f).toInt()
        })
        player = AudioPlayerBar(this)
        box.addView(player, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(12f).toInt()
        })
        pageThumbs = PageThumbs(dp(com.octavio.tinta.ui.PageStrip.THUMB_DP).toInt())
        pageStrip = PageStrip(this, pageThumbs)
        pageStrip.callbacks = this
        box.addView(pageStrip, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START).apply {
            setMargins(0, dp(10f).toInt(), 0, dp(10f).toInt())
        })
        pageStrip.setCollapsed(prefs.pageStripCollapsed)
        pageStrip.setBias(prefs.pageStripBias)
        pageStrip.onPlaced = { keepToolbarClear() }
        pageStrip.visibility = View.GONE
        zoomBar = ZoomBar(this)
        zoomBar.callbacks = this
        box.addView(zoomBar, wrap())
        captureBar = CaptureBar(this)
        captureBar.callbacks = this
        box.addView(captureBar, wrap())
        searchPanel = SearchPanel(this)
        searchPanel.callbacks = this
        box.addView(searchPanel, FrameLayout.LayoutParams(dp(SearchPanel.WIDTH_DP).toInt(), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            setMargins(0, dp(8f).toInt(), dp(8f).toInt(), 0)
        })
        timer = TimerPanel(this)
        timer.visibility = if (prefs.timerVisible) View.VISIBLE else View.GONE
        timer.onHide = { showTimer(false) }
        timer.onMoved = { fx, fy ->
            prefs.timerX = fx
            prefs.timerY = fy
        }
        timer.onTick = { text ->
            // Escondido, el tiempo se ve en la barra lateral mientras corre o si ya terminó.
            val show = timer.visibility != View.VISIBLE && (TimerState.running || TimerState.finished)
            dock.setLabel(ToolDock.Tool.TIMER, if (show) text else null, highlighted = show)
        }
        timer.onFinished = finished@{
            // Con dos notas a la vista, avisa sólo la mitad que tiene las barras (y el reloj).
            if (!dock.isVisible) return@finished
            showTimer(true)
            toast(getString(R.string.timer_done))
        }
        box.addView(timer, wrap())
        box.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) timer.placeAt(prefs.timerX, prefs.timerY)
        }
        exitFullscreen = ImageButton(this).apply {
            setImageResource(R.drawable.ic_fullscreen_exit)
            background = getDrawable(R.drawable.bg_toolbar)
            elevation = dp(4f)
            alpha = 0.75f
            contentDescription = getString(R.string.exit_fullscreen)
            tip(contentDescription)
            setOnClickListener { setFullscreen(false) }
            visibility = View.GONE
        }
        box.addView(exitFullscreen, FrameLayout.LayoutParams(dp(44f).toInt(), dp(44f).toInt(), Gravity.TOP or Gravity.START).apply {
            setMargins(dp(10f).toInt(), dp(10f).toInt(), 0, 0)
        })
        textEditor = TextBoxEditor(this)
        // "Atrás" con el cuadro de texto abierto lo cierra (como tocar afuera) en vez de cerrar la nota.
        val textBack = object : androidx.activity.OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = textEditor.dismiss()
        }
        onBackPressedDispatcher.addCallback(this, textBack)
        textEditor.onOpenChanged = { textBack.isEnabled = it }
        box.addView(textEditor, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        pens = prefs.pens
        selected = prefs.selectedPen.coerceIn(0, pens.lastIndex)
        mode = prefs.mode.takeIf { it != Mode.LASER && it != Mode.CAPTURE } ?: Mode.PEN
        canvas.eraserRadius = prefs.eraserRadius
        canvas.partialErase = prefs.eraserPartial
        canvas.lassoFilter = prefs.lassoFilter
        canvas.holdToErase = prefs.holdToErase
        canvas.holdForShapes = prefs.holdForShapes
        canvas.fingerUndo = prefs.fingerUndo
        applyTool()
    }

    private fun applyTool(push: Boolean = true) {
        canvas.pen = pens[selected]
        canvas.mode = mode
        toolbar.setPens(pens, selected, mode)
        dock.setActive(when {
            textTool -> ToolDock.Tool.TEXT
            mode == Mode.LASER -> ToolDock.Tool.LASER
            else -> null
        })
        prefs.selectedPen = selected
        prefs.mode = mode
        // La otra nota a la vista usa las mismas herramientas.
        if (push) otherShown()?.followTools(this)
    }

    override fun onPenClick(index: Int, button: View) {
        leaveTextTool()
        if (index == selected && mode == Mode.PEN) {
            editPen(index, button) // segundo toque: opciones del lápiz
            return
        }
        selected = index
        mode = Mode.PEN
        applyTool()
    }

    override fun onPenLongClick(index: Int, button: View) {
        Popups.penQuick(
            this, button, canDelete = pens.size > 1,
            onOptions = {
                selected = index
                mode = Mode.PEN
                applyTool()
                toolbar.post { toolbar.penButton(index)?.let { editPen(index, it) } }
            },
            onDelete = { deletePen(index) },
        )
    }

    /** Cambiar un lápiz de lugar en la barra; el elegido sigue elegido. */
    override fun onPenMoved(from: Int, to: Int) {
        if (from !in pens.indices || to !in pens.indices || from == to) return
        pens = pens.toMutableList().also { it.add(to, it.removeAt(from)) }
        fun follow(i: Int) = when {
            i == from -> to
            from < to && i in from + 1..to -> i - 1
            from > to && i in to until from -> i + 1
            else -> i
        }
        selected = follow(selected)
        prefs.pens = pens
        applyTool()
    }

    private fun deletePen(index: Int) {
        if (pens.size <= 1 || index !in pens.indices) return
        pens = pens.toMutableList().also { it.removeAt(index) }
        selected = when {
            selected > index -> selected - 1
            else -> selected.coerceAtMost(pens.lastIndex)
        }
        prefs.pens = pens
        applyTool()
    }

    /** Mantener apretada la manija de la barra: borrar todos los lápices o volver a los de siempre. */
    override fun onGripLongPress(grip: View) {
        PopupMenu(this, grip).apply {
            menu.add(R.string.delete_all_pens).setOnMenuItemClickListener {
                confirm(getString(R.string.delete_all_pens_confirm), getString(R.string.delete)) {
                    // Queda una pluma negra para poder seguir escribiendo; con + se agregan más.
                    pens = listOf(Pen.DEFAULTS[0])
                    selected = 0
                    mode = Mode.PEN
                    prefs.pens = pens
                    applyTool()
                }
                true
            }
            menu.add(R.string.default_pens).setOnMenuItemClickListener {
                pens = Pen.DEFAULTS
                selected = 0
                mode = Mode.PEN
                prefs.pens = pens
                applyTool()
                true
            }
            show()
        }
    }

    override fun onAddPen(button: View) {
        pens = pens + pens[selected]
        selected = pens.lastIndex
        mode = Mode.PEN
        prefs.pens = pens
        applyTool()
        toolbar.post { toolbar.penButton(selected)?.let { editPen(selected, it) } }
    }

    private fun editPen(index: Int, anchor: View) {
        Popups.pen(
            this, anchor, pens[index], isDark,
            savedColors = { prefs.savedColors },
            onSaveColor = { c -> prefs.savedColors = (listOf(c) + prefs.savedColors).distinct().take(MAX_SAVED_COLORS) },
            onForgetColor = { c ->
                prefs.savedColors = prefs.savedColors - c
                hint("Color quitado de la paleta")
            },
            canDelete = pens.size > 1,
            holdForShapes = canvas.holdForShapes,
            onHoldForShapes = {
                canvas.holdForShapes = it
                prefs.holdForShapes = it
            },
            holdToErase = canvas.holdToErase,
            onHoldToErase = {
                canvas.holdToErase = it
                prefs.holdToErase = it
            },
            onChange = { pen ->
                pens = pens.toMutableList().also { it[index] = pen }
                prefs.pens = pens
                applyTool()
            },
            onDelete = { deletePen(index) },
            fingerUndo = canvas.fingerUndo,
            onFingerUndo = {
                canvas.fingerUndo = it
                prefs.fingerUndo = it
            },
        )
    }

    override fun onEraserClick(button: View) {
        leaveTextTool()
        if (mode == Mode.ERASER) {
            Popups.eraser(
                this, button, canvas.eraserRadius, canvas.partialErase,
                onRadius = {
                    canvas.eraserRadius = it
                    prefs.eraserRadius = it
                    otherShown()?.followTools(this)
                },
                onPartial = {
                    canvas.partialErase = it
                    prefs.eraserPartial = it
                    otherShown()?.followTools(this)
                },
                onClearAll = { confirm(getString(R.string.clear_all), getString(R.string.delete)) { target().clearAll() } },
            )
            return
        }
        mode = Mode.ERASER
        applyTool()
    }

    override fun onLassoClick(button: View) {
        leaveTextTool()
        if (mode == Mode.LASSO) {
            Popups.lasso(
                this, button, canvas.lassoFilter, canPaste = Clipboard.clip != null,
                onFilter = {
                    canvas.lassoFilter = it
                    prefs.lassoFilter = it
                    otherShown()?.followTools(this)
                },
                onPaste = { Clipboard.clip?.let(target()::paste) },
            )
            return
        }
        mode = Mode.LASSO
        applyTool()
    }

    // --- Colores de Configuración ---

    /** Los colores elegidos para la barra de arriba, las barras de herramientas y la pestaña. */
    private fun applyColors() {
        prefs.topBarColor?.let { c ->
            Chrome.paint(findViewById(R.id.topbar), c)
            Chrome.paint(findViewById(R.id.node_bar), c)
            Chrome.paint(findViewById(R.id.node_links), c)
            findViewById<android.widget.TextView>(R.id.node_keywords).setTextColor(Chrome.muted(c))
            // Arriba, detrás de la barra del sistema, el mismo color (abajo queda el de siempre).
            val root = findViewById<View>(R.id.root)
            val rest = getColor(R.color.chrome)
            root.background = object : android.graphics.drawable.ColorDrawable(rest) {
                private val top = android.graphics.Paint().apply { color = c }
                override fun draw(canvas: android.graphics.Canvas) {
                    super.draw(canvas)
                    canvas.drawRect(0f, 0f, bounds.width().toFloat(), root.paddingTop.toFloat(), top)
                }
            }
            WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = !Chrome.isDark(c)
        }
        tabs.barColor = prefs.topBarColor
        tabs.activeColor = prefs.tabColor
        prefs.toolsColor?.let { c ->
            Chrome.paint(toolbar, c)
            dock.paint(c)
            pageStrip.paint(c)
            for (bar in listOf(selectionBar, captureBar, zoomBar, timer, searchPanel)) Chrome.paint(bar, c)
            timer.textColor = Chrome.ink(c)
            searchPanel.barColor = c
        }
        val bar = prefs.toolsColor
        toolbar.setIndicatorColor(if (bar != null) Chrome.ink(bar) else getColor(R.color.ink))
        pageStrip.setFont(prefs.font)
        tabs.setFont(prefs.font)
        Fonts.apply(window.decorView, prefs.font)
        canvas.labelFace = Fonts.typeface(prefs.font)
    }

    /** Barras de un costado: la de lápices, la lupa, el reloj y lo elegido no pueden taparlas. */
    private fun edgeObstacles(): List<RectF> {
        val rects = ArrayList<RectF>()
        if (::dock.isInitialized && dock.isVisible) dock.occupied()?.let(rects::add)
        if (::pageStrip.isInitialized && pageStrip.visibility == View.VISIBLE) pageStrip.occupied()?.let(rects::add)
        return rects
    }

    private fun keepToolbarClear() {
        if (!::toolbar.isInitialized || !::dock.isInitialized) return
        val rects = edgeObstacles()
        toolbar.setBlocked(rects)
        if (::selectionBar.isInitialized) selectionBar.setBlocked(rects)
        if (::zoomBar.isInitialized) zoomBar.setBlocked(rects)
        if (::timer.isInitialized) timer.setBlocked(rects)
        if (::textEditor.isInitialized) textEditor.setBlocked(rects)
    }

    private fun leaveTextTool() {
        textTool = false
        if (::canvas.isInitialized) canvas.placingText = false
        if (::dock.isInitialized) dock.setActive(if (mode == Mode.LASER) ToolDock.Tool.LASER else null)
        // El texto es una herramienta más: se apaga también en la otra nota.
        otherShown()?.takeIf { it.textTool }?.leaveTextTool()
    }

    // --- Captura ---

    override fun onCaptureClick(button: View) {
        leaveTextTool()
        if (mode == Mode.CAPTURE) {
            // Segundo toque: capturar todo lo que se ve, sin marcar.
            PopupMenu(this, button).apply {
                menu.add(getString(R.string.capture_visible)).setOnMenuItemClickListener {
                    target().canvas.captureVisible()
                    true
                }
                show()
            }
            return
        }
        mode = Mode.CAPTURE
        applyTool()
        if (!prefs.captureHintShown) {
            prefs.captureHintShown = true
            hint(getString(R.string.capture_hint), long = true)
        }
    }

    override fun onCaptureArea(world: RectF) {
        captureArea = RectF(world)
        if (canvas.captureOnScreen(captureScreen)) captureBar.showFor(captureScreen)
        // El recorte ya es la copia: se puede pegar sin tocar el botón. La barra queda para guardar o compartir.
        copyCapture(dismiss = false)
    }

    override fun onCaptureCleared() {
        captureArea = null
        captureBar.showFor(null)
    }

    override fun onCaptureClose() = canvas.clearCapture()

    override fun onCaptureCopy() = copyCapture(dismiss = true)

    /**
     * Deja la captura en el portapapeles de la nota y en el del sistema. `dismiss` cierra el recuadro
     * (el botón Copiar); al marcar el área no, para poder guardarla o compartirla después.
     */
    private fun copyCapture(dismiss: Boolean) {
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
    private fun writeClipboardImage(bytes: ByteArray, token: Int): Uri? = synchronized(clipboardWrite) {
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

    override fun onCaptureSave() = withCapture { bytes, _ ->
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, captureName() + ".png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Tinta")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("no se pudo crear la imagen")
        try {
            contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("no se pudo escribir la imagen")
        } catch (e: Exception) {
            contentResolver.delete(uri, null, null)
            throw e
        }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        contentResolver.update(uri, values, null, null)
        runOnUiThread {
            hint(getString(R.string.capture_saved))
            canvas.clearCapture()
        }
    }

    override fun onCaptureShare() = withCapture { bytes, _ ->
        val uri = FileProvider.getUriForFile(this, "$packageName.files", exportFile(bytes))
        val send = Intent(Intent.ACTION_SEND)
            .setType("image/png")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runOnUiThread {
            launching { startActivity(Intent.createChooser(send, getString(R.string.capture))) }
            canvas.clearCapture()
        }
    }

    /**
     * Arma la imagen de lo capturado (en otro hilo, con una copia de la nota) y se la pasa a
     * `action`, que también corre en ese hilo. Se dibuja la nota misma, no la pantalla: sale
     * nítida, en colores claros y sin los botones encima.
     */
    private fun withCapture(action: (ByteArray, RectF) -> Unit) {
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
    private fun exportFile(bytes: ByteArray): File {
        val dir = File(cacheDir, "exports").apply { mkdirs() }
        return File(dir, captureName() + ".png").apply { writeBytes(bytes) }
    }

    private fun captureName(): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date())
        return Render.fileName("${note?.title ?: "Tinta"} $time")
    }

    override fun onUndo() {
        target().undoRedo { it.undo() }
    }

    override fun onRedo() {
        target().undoRedo { it.redo() }
    }

    override fun onFingerUndo() = onUndo()

    override fun onFingerRedo() = onRedo()

    private fun undoRedo(step: (History) -> History.Edit?) {
        val n = note ?: return
        val h = history ?: return
        canvas.clearSelection()
        val edit = step(h) ?: return
        if (edit.affects(n.images) || edit.affects(n.texts) || edit.affects(n.widgets)) canvas.elementsChanged()
        changed(redraw = true)
    }

    override fun onMoved(fx: Float, fy: Float) {
        prefs.toolbarX = fx
        prefs.toolbarY = fy
    }

    override fun onOrientationChanged(vertical: Boolean) {
        prefs.toolbarVertical = vertical
    }

    // --- Barra lateral ---

    override fun onDockTool(tool: ToolDock.Tool, button: View) {
        // Lo que es de una nota va a la que se está usando; el texto, el láser y el reloj son de las dos.
        val target = target()
        if (target !== this && tool !in SHARED_DOCK_TOOLS) {
            target.onDockTool(tool, button)
            return
        }
        if (note == null) return
        if (tool != ToolDock.Tool.TEXT) leaveTextTool()
        when (tool) {
            ToolDock.Tool.PAGES -> pagesMenu(button)
            ToolDock.Tool.ZOOM -> setZoom(!canvas.zoomOn)
            ToolDock.Tool.IMAGE -> launching {
                pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            }
            ToolDock.Tool.TEXT -> if (textTool) {
                // Segundo toque: se apaga y vuelve la herramienta de antes.
                leaveTextTool()
                applyTool()
            } else {
                textTool = true
                canvas.placingText = true
                dock.setActive(ToolDock.Tool.TEXT)
                otherShown()?.followTools(this)
                hint("Dibujá el recuadro y escribí adentro")
            }
            ToolDock.Tool.GRAPH2D -> {
                val start = Graph2D(0f, 0f, 0f, 0f, listOf("x^2"), -5f, 5f, -5f, 5f, autoY = true, grid = true, color = widgetColor())
                WidgetEditors.graph2d(this, start, isDark, isNew = true) { insertWidget(it, 600f, 420f) }
            }
            ToolDock.Tool.GRAPH3D -> {
                val start = Graph3D(0f, 0f, 0f, 0f, "sen(x)*cos(y)", -3f, 3f, -3f, 3f, 35f, 25f, widgetColor())
                WidgetEditors.graph3d(this, start, isDark, isNew = true) { insertWidget(it, 540f, 480f) }
            }
            ToolDock.Tool.SOLID -> {
                val start = Solid(0f, 0f, 0f, 0f, SolidKind.CUBE, 1f, 1f, 1f, 30f, 20f, widgetColor(), hiddenEdges = true, shaded = true)
                WidgetEditors.solid(this, start, isDark, isNew = true) { w ->
                    val (ww, hh) = if (w is Figure2D) figureSize(w) else 380f to 380f
                    insertWidget(w, ww, hh)
                }
            }
            ToolDock.Tool.AUDIO -> {
                if (recorder.recording) {
                    recorder.stop()
                } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    startRecording()
                } else {
                    launching { askMicrophone.launch(Manifest.permission.RECORD_AUDIO) }
                }
            }
            ToolDock.Tool.LASER -> {
                if (mode == Mode.LASER) {
                    mode = previousMode
                } else {
                    previousMode = mode
                    mode = Mode.LASER
                }
                applyTool()
            }
            ToolDock.Tool.STICKERS -> showStickers(button)
            ToolDock.Tool.TIMER -> showTimer(timer.visibility != View.VISIBLE)
        }
    }

    private fun showTimer(show: Boolean) {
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
    private fun setFullscreen(on: Boolean, both: Boolean = true) {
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

    override fun onDockOrder(order: List<ToolDock.Tool>) {
        prefs.dockOrder = order
    }

    override fun onDockChanged(right: Boolean, collapsed: Boolean) {
        prefs.dockRight = right
        prefs.dockCollapsed = collapsed
        // La tira va del otro lado. Al abrir, la barra se pone como quedó antes de que exista la
        // tira (y la tira después toma el lado en updatePageStrip).
        if (::pageStrip.isInitialized) pageStrip.setSide(left = right)
        keepToolbarClear()
        // Con dos notas a la vista, las barras van a la mitad de ese lado.
        handler.post(barsCheck)
    }

    override fun onDockBias(bias: Float) {
        prefs.dockBias = bias
        keepToolbarClear()
    }

    override fun onStripBias(bias: Float) {
        prefs.pageStripBias = bias
        keepToolbarClear()
    }

    /** Agregar, insertar o borrar hojas. En una nota infinita, primero hay que elegir un tamaño. */
    private fun pagesMenu(anchor: View) {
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
    private fun figureSize(f: Figure2D) = when (f.kind) {
        FigureKind.SQUARE, FigureKind.CIRCLE, FigureKind.PENTAGON, FigureKind.HEXAGON,
        FigureKind.DIAMOND, FigureKind.TRIANGLE,
        -> 340f to 340f
        else -> 420f to 280f
    }

    /** Los gráficos y figuras nuevos salen del color del lápiz elegido (si no es un resaltador). */
    private fun widgetColor() = pens[selected].takeIf { it.tool != Tool.HIGHLIGHTER }?.color ?: Tool.INK_COLORS[1]

    /** Pone el widget en el centro de lo que se ve, de `w`×`h` dp de pantalla (o menos, si no entra). */
    private fun insertWidget(widget: Widget, w: Float, h: Float) {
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

    private fun startRecording() {
        val n = note ?: return
        player.close()
        val file = File(store.mediaDir(n.id), "voz-${UUID.randomUUID().toString().take(8)}.m4a")
        if (!recorder.start(file)) toast("No se pudo usar el micrófono")
    }

    private fun addRecording(file: File, ms: Long) {
        if (note == null || file.parentFile != canvas.mediaDir) {
            file.delete()
            return
        }
        insertWidget(Media(0f, 0f, 0f, 0f, MediaKind.AUDIO, file, null, ms), 260f, 64f)
    }

    private fun addVideo(uri: Uri) {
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

    private fun play(media: Media) {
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
    private fun showStickers(anchor: View, at: android.graphics.PointF? = null) {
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

    // --- Lo elegido con el lazo ---

    override fun onCopySelection() {
        if (canvas.copySelection()) hint(getString(R.string.copied))
    }

    /** Copiar y borrar en un paso (el borrado se puede deshacer). */
    override fun onCutSelection() {
        if (!canvas.copySelection()) return
        canvas.deleteSelection()
        hint(getString(R.string.cut_done))
    }

    override fun onDuplicateSelection() = canvas.duplicateSelection()

    override fun onColorSelection(button: View) {
        val colors = Tool.INK_COLORS.toList() + prefs.savedColors + pens.filter { it.tool != Tool.HIGHLIGHTER }.map { it.color }
        Popups.colors(this, button, colors, isDark) { canvas.recolorSelection(it) }
    }

    override fun onDeleteSelection() = canvas.deleteSelection()

    override fun onEditSelection(button: View) {
        canvas.selectedWidget?.let { w ->
            fun replace(new: Widget) = canvas.replaceSelected(null, new.placed(w.left, w.top, w.width, w.height))
            when (w) {
                is Graph2D -> WidgetEditors.graph2d(this, w, isDark, isNew = false, onDone = ::replace)
                is Graph3D -> WidgetEditors.graph3d(this, w, isDark, isNew = false, onDone = ::replace)
                is Solid, is Figure2D -> WidgetEditors.solid(this, w, isDark, isNew = false, onDone = ::replace)
                is Media -> play(w)
            }
            return
        }
        canvas.selectedText?.let {
            editSelectedText()
            return
        }
        canvas.selectedImage?.let(::crop)
    }

    override fun onTextFrame(world: RectF) {
        pendingTextBox = RectF(world)
        canvas.placingText = false
        val screen = RectF()
        canvas.mapToScreen(world, screen)
        val size = prefs.textSize.takeIf { it > 0f } ?: (world.height() * 0.42f).coerceIn(14f, 28f)
        openTextEditor(screen, "", size, prefs.textFont, widgetColor(), newBox = true)
    }

    override fun onTextDoubleTap(text: NoteText) {
        canvas.select(emptyList(), emptyList(), listOf(text))
        onSelectionChanged()
        editSelectedText()
    }

    /** Escribir o cambiar un texto adentro de su recuadro. */
    private fun openTextEditor(screen: RectF, initial: String, size: Float, font: String, color: Int, newBox: Boolean) {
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

    private fun editSelectedText() {
        val current = canvas.selectedText ?: return
        canvas.placingText = false
        val world = RectF(current.left, current.top, current.left + current.width, current.top + current.height)
        val screen = RectF()
        canvas.mapToScreen(world, screen)
        pendingTextBox = null
        openTextEditor(screen, current.text, current.size, current.font, current.color, newBox = false)
    }

    override fun onStickerSelection() {
        val clip = canvas.selectionClip() ?: return
        Thread({
            val ok = runCatching { Stickers(this).save(clip) }.isSuccess
            runOnUiThread { if (ok) hint(getString(R.string.sticker_saved)) else toast("No se pudo guardar el sticker") }
        }, "tinta-sticker").start()
    }

    private fun paste(clip: Clipboard.Clip, at: android.graphics.PointF? = null) {
        if (note == null) return
        mode = Mode.LASSO
        applyTool()
        canvas.paste(clip, at?.x, at?.y)
    }

    /** Mantener apretado con el lazo en un lugar vacío: pegar ahí. */
    override fun onLassoLongPress(sx: Float, sy: Float, wx: Float, wy: Float) {
        val loc = IntArray(2)
        canvas.getLocationInWindow(loc)
        val at = android.graphics.PointF(wx, wy)
        Popups.pasteHere(
            this, canvas.rootView, loc[0] + sx.toInt(), loc[1] + sy.toInt(), canPaste = Clipboard.clip != null,
            onPaste = { Clipboard.clip?.let { paste(it, at) } },
            onStickers = { showStickers(canvas, at) },
        )
    }

    /** Recorta la imagen: la parte que queda ocupa en la hoja el mismo lugar que ocupaba. */
    private fun crop(image: NoteImage) {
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

    // --- Acciones ---

    private fun clearAll() {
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
    private fun shownAnchor(preferred: View): View {
        if (preferred.isShown) return preferred
        val overflow = findViewById<View>(R.id.top_overflow)
        return if (overflow != null && overflow.isShown) overflow else preferred
    }

    private fun pickSheet(anchor: View) {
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
    private fun setNoteBackground(bg: Background, design: File?) {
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

    // --- Diseño propio ---

    /** Decodifica el diseño propio de la nota (si tiene) fuera de la pantalla. */
    private fun loadDesign(n: Note) {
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
    private fun designChoices(apply: (File) -> Unit) = Popups.DesignChoices(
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
    private fun useDesign(design: File, then: () -> Unit) {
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
    private fun setFormat(format: PageLayout, remember: Boolean) {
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
    private fun toggleDark() {
        prefs.dark = !isDark
        otherShown()?.refreshLook()
        refreshLook()
    }

    /** Guarda y se vuelve a armar con el modo y la apariencia de Configuración. */
    private fun refreshLook() {
        handler.removeCallbacks(autosave)
        canvas.finishPending()
        save(withThumbnail = false)
        recreate()
    }

    private fun rename() {
        val n = note ?: return
        askText(getString(R.string.rename), n.title) { renameShown(it) }
    }

    /** La nota que muestra esta ventana. */
    fun showingNote(): String? = note?.id

    /**
     * Cambia el título de la nota que se ve (también desde el mapa, si está abierta acá). Si es un
     * nodo y `relink`, los nodos que lo nombraban pasan al nombre nuevo.
     */
    fun renameShown(title: String, relink: Boolean = true) {
        val n = note ?: return
        val old = n.title
        if (relink && old != title && store.map.isNode(n.id)) {
            val oldKey = Keywords.key(old)
            val twin = titles.any { (id, t) -> id != n.id && store.map.isNode(id) && Keywords.key(t) == oldKey }
            if (!twin) store.map.retitle(old, title)
        }
        n.title = title
        titles[n.id] = title
        refreshTabs()
        updateNodeBar()
        changed(redraw = false)
    }

    // --- Nodos del mapa ---

    /** Muestra un nodo en lugar del nodo que se está viendo (sin dejar una pestaña por cada uno). */
    fun showNode(id: String) {
        val cur = note?.id
        if (id == cur) return
        if (Tabs.showing(id) >= 0) {
            toast(getString(R.string.already_open))
            return
        }
        openTab(id)
        if (cur != null && cur != id && store.map.isNode(cur)) {
            Tabs.remove(prefs, slot, cur)
            refreshTabs()
        }
    }

    private fun isNodeShown() = note?.let { store.map.isNode(it.id) } == true

    /** El título y las palabras clave arriba de la hoja, sólo si la nota es un nodo. */
    private fun updateNodeBar() {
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
    private fun withGraph(then: (MapGraph, List<MapNode>) -> Unit) {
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

    private fun editNode() {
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
    private fun nodeLinks(anchor: View) {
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
    private fun createNodeFrom(title: String) {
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
    private fun showOnMap() {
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
    private fun addImage(uri: Uri) {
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
    private fun export(format: Exporter.Format, saveAs: Boolean) {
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
    private fun exportNow(format: Exporter.Format, pages: List<Int>?, saveAs: Boolean) {
        val n = note ?: return
        canvas.finishPending()
        if (format == Exporter.Format.NOTE) {
            handler.removeCallbacks(autosave)
            save(withThumbnail = true)
        }
        if (format != Exporter.Format.TEXT) hint(getString(R.string.exporting))
        Exporter.start(this, store, Exporter.snapshot(n), format, pages, saveAs = saveAs, saver = exportSaver) { open -> launching(open) }
    }

    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_SLOT = "slot"

        private const val CAPTURE_PX_PER_DP = 3f
        private const val CAPTURE_MAX_SIDE = 4096f
        private const val CAPTURE_MAX_PIXELS = 12_000_000f

        /** Al abrir desde la búsqueda de la lista: lo buscado, para mostrarlo en la nota. */
        const val EXTRA_SEARCH = "buscar"
        private const val AUTOSAVE_MS = 1500L

        /** Un cuadro más lento que esto se anota en diag.txt (ver `slowFrames`). */
        private const val SLOW_FRAME_MS = 100L

        /** Herramientas de la barra lateral que valen para las dos notas a la vista. */
        private val SHARED_DOCK_TOOLS = setOf(ToolDock.Tool.TEXT, ToolDock.Tool.LASER, ToolDock.Tool.TIMER)

        /** El hilo donde llegan las medidas de los cuadros. */
        private val frameHandler by lazy { Handler(HandlerThread("tinta-cuadros").apply { start() }.looper) }

        /** Las miniaturas se rehacen este tiempo después del último cambio. */
        private const val THUMBS_DELAY_MS = 1200L

        /** Lado mayor del diseño propio en pantalla: una A4 se ve nítida hasta un zoom de 2 o 3. */
        private const val DESIGN_SIDE = 2048

        /** Cuánto esperar para ver si la otra mitad sigue a la vista después de dejar de verse esta. */
        private const val CLOSED_CHECK_MS = 800L
        private const val MAX_SAVED_COLORS = 24

        @SuppressLint("InlinedApi")
        private val STYLUS_KEYS = setOf(
            KeyEvent.KEYCODE_STYLUS_BUTTON_PRIMARY,
            KeyEvent.KEYCODE_STYLUS_BUTTON_SECONDARY,
            KeyEvent.KEYCODE_STYLUS_BUTTON_TERTIARY,
        )

        /** Si la nota se está mostrando en alguna mitad de la pantalla. */
        fun isOpen(id: String) = Tabs.showing(id) >= 0

        /**
         * Muestra la nota en la ventana `slot`: si esa mitad ya está a la vista, en una pestaña
         * nueva; si no, la abre al lado, en la otra mitad de la app (ver [SideBySide]).
         */
        fun openBeside(activity: Activity, id: String, slot: Int = 1) {
            val window = Tabs.windows[slot]
            if (window != null && window !== activity && !window.isFinishing &&
                window.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            ) {
                window.openTab(id)
                return
            }
            window?.finish()
            activity.startActivity(
                SideBySide.prepare(
                    activity,
                    Intent(activity, EditorActivity::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_SLOT, slot),
                ),
            )
        }

        /** Una nota nueva con la hoja y el fondo que se usaron la última vez. */
        fun createNote(store: NoteStore, prefs: Prefs, folder: String?, title: String? = null, pages: PageLayout? = null): Note {
            val name = title ?: SimpleDateFormat("'Nota del' d 'de' MMMM, HH:mm", Locale.forLanguageTag("es-AR")).format(Date())
            // Con diseño propio, la nota nueva se lleva una copia; si ya no está en «Mis diseños», cuadrícula.
            var background = prefs.newBackground
            val design = if (background == Background.CUSTOM) prefs.newDesign?.let { File(prefs.designsDir, it) }?.takeIf { it.isFile } else null
            if (background == Background.CUSTOM && design == null) background = Background.GRID
            val note = store.create(name, background, pages ?: prefs.newPages, folder, prefs.newPaperColor)
            // En el hilo de disco, antes de que el editor cargue la nota (va por el mismo hilo).
            if (design != null) store.io.execute { runCatching { Designs.copyTo(design, store.designFile(note.id)) } }
            return note
        }
    }
}

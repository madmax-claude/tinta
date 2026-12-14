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
import com.octavio.tinta.canvas.Tiles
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

    internal lateinit var store: NoteStore
    internal lateinit var prefs: Prefs
    internal lateinit var canvas: NoteCanvasView
    internal val canvasReady get() = ::canvas.isInitialized
    internal lateinit var toolbar: FloatingToolbar
    internal val toolbarReady get() = ::toolbar.isInitialized
    internal lateinit var selectionBar: SelectionBar
    internal val selectionBarReady get() = ::selectionBar.isInitialized
    internal lateinit var dock: ToolDock
    internal val dockReady get() = ::dock.isInitialized
    internal lateinit var tabs: TabStrip
    internal val tabsReady get() = ::tabs.isInitialized
    internal lateinit var recorder: RecorderBar
    internal lateinit var player: AudioPlayerBar
    internal lateinit var loading: View
    internal lateinit var timer: TimerPanel
    internal val timerReady get() = ::timer.isInitialized
    internal lateinit var pageThumbs: PageThumbs
    internal lateinit var pageStrip: PageStrip
    internal val pageStripReady get() = ::pageStrip.isInitialized
    internal lateinit var zoomBar: ZoomBar
    internal val zoomBarReady get() = ::zoomBar.isInitialized
    internal lateinit var searchPanel: SearchPanel
    internal lateinit var captureBar: CaptureBar
    internal lateinit var textEditor: TextBoxEditor
    internal val textEditorReady get() = ::textEditor.isInitialized
    internal var textTool = false
    internal var pendingTextBox: RectF? = null

    /** Lo marcado con la herramienta de captura (rectángulo del mundo), o null. */
    internal var captureArea: RectF? = null
    private val captureScreen = RectF()

    /** Copia en curso: si llega otra más nueva, la que termina tarde no pisa el portapapeles. */
    @Volatile internal var captureCopy = 0
    internal val clipboardWrite = Any()

    /** Los renglones leídos de la nota abierta, y para qué versión de la nota (su `modified`). */
    internal var searchLines: List<HandText.Line>? = null
    internal var searchLinesAt = 0L
    internal var searchReading = false
    internal var searchHits: List<HandText.Line> = emptyList()

    /** Lo que hay que buscar al terminar de abrir la nota (al venir de la búsqueda de la lista). */
    internal var pendingSearch: String? = null

    /** Las miniaturas se rehacen un rato después del último cambio, no con cada trazo. */
    internal val thumbsUpdate = Runnable { updatePageStrip(snapshot = true) }
    internal lateinit var exitFullscreen: ImageButton
    internal val exitFullscreenReady get() = ::exitFullscreen.isInitialized

    /** Dónde va la nota de una pestaña que se arrastra fuera de la barra (ver [onTabDragOut]). */
    private lateinit var dropHint: DropHint

    /** Qué le toca a la barra de arriba de esta mitad (ver [applyTopRole]). */
    internal var topBack = true
    internal var topButtons = true

    /** Esta ventana: 0 la de la lista, 1 la de al lado. */
    internal var slot = 0

    internal var note: Note? = null
    internal var history: History? = null
    internal var meshes: MeshBuilder? = null

    /** Sube cuando la foto guardada ya no se espera: el hilo que la lee la descarta. */
    internal var vistaGen = 0

    /** La nota que se está leyendo del disco para mostrar. */
    internal var loadingId: String? = null

    /** Títulos de las notas, para las pestañas. */
    internal val titles = HashMap<String, String>()

    internal var pens: List<Pen> = emptyList()
    internal var selected = 0
    internal var mode = Mode.PEN

    /** A qué volver cuando se apaga el láser. */
    internal var previousMode = Mode.PEN

    /** Qué falta escribir. No se baja al encolar: recién cuando el archivo quedó en disco. */
    internal val saves = EditorSave()

    /** Escritura en curso, para esperarla al pausar o al salir. */
    internal var saving: Saving? = null

    internal val handler = Handler(Looper.getMainLooper())

    /** El próximo autosave también rehace la miniatura: es el reintento de un guardado que la pedía. */
    internal var autosaveThumbnail = false
    internal val autosave = Runnable {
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
    internal var designTarget: ((File) -> Unit)? = null
    internal val pickDesign = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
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
    internal val exportSaver = ExportSaver(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_editor)
        SideBySide.watch(this)
        findViewById<View>(R.id.root).padForSystemBars { prefs.fullscreen }
        store = NoteStore.get(this)
        prefs = Prefs(this)
        Diag.init(this)
        Diag.watchMainThread()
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

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // Tocar una nota (fuera de las barras) la vuelve la que se usa. No cambia nada en pantalla
        // salvo deshacer y la lupa de las barras.
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && !onBars(ev) && !onTopButtons(ev)) becomeActive()
        return super.dispatchTouchEvent(ev)
    }

    internal val location = IntArray(2)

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

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Girar la tablet o dividir la ventana cambia qué mitad está de qué lado.
        handler.post(barsCheck)
    }

    // --- Cuadros lentos ---

    /** Si hay dos notas a la vista (para el registro, que corre en otro hilo). */
    @Volatile internal var splitShown = false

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
                "mandar ${ms(FrameMetrics.COMMAND_ISSUE_DURATION)}, intercambiar ${ms(FrameMetrics.SWAP_BUFFERS_DURATION)}, gpu $gpu, " +
                "baldosas ${Tiles.live()}",
        )
    }

    // --- Cerrar una mitad ---

    /** Se abrió otra pantalla encima en esta mitad (el selector de fotos): no es que se cerró. */
    internal var childOpen = false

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

    /** La otra ventana se quedó con una de nuestras pestañas. */
    fun tabsChanged() = refreshTabs()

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

    // --- Arrastrar una pestaña para ver dos notas a la vez ---

    internal class Drop(val zone: android.graphics.Rect?, val hot: Boolean, val label: String)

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

    override fun onMediaTap(media: Media) = play(media)

    override fun onPagesChanged(pages: PageLayout) {
        note?.pages = pages
        changed(redraw = false)
        if (::pageStrip.isInitialized && pages.paged) {
            pageStrip.setPages(canvas.pageCount, pages.height / pages.width.coerceAtLeast(1f), pages.names)
        }
    }

    // --- Buscar en lo escrito ---

    override fun onSearch(query: String) {
        val n = note ?: return
        // Se escribió algo desde la última lectura: se vuelve a leer (sólo lo nuevo) y se busca.
        if (!searchReading && (searchLines == null || searchLinesAt != n.modified)) readHandwriting() else runSearch()
    }

    override fun onPick(k: Int) {
        if (k !in searchHits.indices) return
        canvas.showFound(searchHits.map { RectF(it.left, it.top, it.right, it.bottom) }, k)
        searchPanel.setCurrent(k)
    }

    override fun onSearchClose() = closeSearch()

    // --- Miniaturas de las hojas ---

    // --- Lupa ---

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

    override fun onStripCollapsed(collapsed: Boolean) {
        prefs.pageStripCollapsed = collapsed
    }

    internal class Saving(
        val attempt: EditorSave.Attempt,
        val noteId: String,
        val future: Future<*>,
        /** Termina cuando la nota (sin la miniatura) ya está en el disco. */
        val written: Future<*>,
    ) {
        private var settled = false
        fun claim(): Boolean = if (settled) false else {
            settled = true
            true
        }
    }

    // --- Barras ---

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

    override fun onUndo() {
        target().undoRedo { it.undo() }
    }

    override fun onRedo() {
        target().undoRedo { it.redo() }
    }

    override fun onFingerUndo() = onUndo()

    override fun onFingerRedo() = onRedo()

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

    override fun onStickerSelection() {
        val clip = canvas.selectionClip() ?: return
        Thread({
            val ok = runCatching { Stickers(this).save(clip) }.isSuccess
            runOnUiThread { if (ok) hint(getString(R.string.sticker_saved)) else toast("No se pudo guardar el sticker") }
        }, "tinta-sticker").start()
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

    // --- Acciones ---

    // --- Diseño propio ---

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

    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_SLOT = "slot"

        internal const val CAPTURE_PX_PER_DP = 3f
        internal const val CAPTURE_MAX_SIDE = 4096f
        internal const val CAPTURE_MAX_PIXELS = 12_000_000f

        /** Al abrir desde la búsqueda de la lista: lo buscado, para mostrarlo en la nota. */
        const val EXTRA_SEARCH = "buscar"
        internal const val AUTOSAVE_MS = 1500L

        /** Un cuadro más lento que esto se anota en diag.txt (ver `slowFrames`). */
        private const val SLOW_FRAME_MS = 100L

        /** Herramientas de la barra lateral que valen para las dos notas a la vista. */
        private val SHARED_DOCK_TOOLS = setOf(ToolDock.Tool.TEXT, ToolDock.Tool.LASER, ToolDock.Tool.TIMER)

        /** El hilo donde llegan las medidas de los cuadros. */
        private val frameHandler by lazy { Handler(HandlerThread("tinta-cuadros").apply { start() }.looper) }

        /** Las miniaturas se rehacen este tiempo después del último cambio. */
        internal const val THUMBS_DELAY_MS = 1200L

        /** Lado mayor del diseño propio en pantalla: una A4 se ve nítida hasta un zoom de 2 o 3. */
        internal const val DESIGN_SIDE = 2048

        /** Cuánto esperar para ver si la otra mitad sigue a la vista después de dejar de verse esta. */
        private const val CLOSED_CHECK_MS = 800L
        internal const val MAX_SAVED_COLORS = 24

        @SuppressLint("InlinedApi")
        internal val STYLUS_KEYS = setOf(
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

package com.octavio.tinta

import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import com.octavio.tinta.canvas.NoteCanvasView.Mode
import com.octavio.tinta.model.Tool
import com.octavio.tinta.ui.AudioPlayerBar
import com.octavio.tinta.ui.CaptureBar
import com.octavio.tinta.ui.Chrome
import com.octavio.tinta.ui.Fonts
import com.octavio.tinta.ui.FloatingToolbar
import com.octavio.tinta.ui.PageStrip
import com.octavio.tinta.ui.PageThumbs
import com.octavio.tinta.ui.Popups
import com.octavio.tinta.ui.RecorderBar
import com.octavio.tinta.ui.SearchPanel
import com.octavio.tinta.ui.SelectionBar
import com.octavio.tinta.ui.TextBoxEditor
import com.octavio.tinta.ui.TimerPanel
import com.octavio.tinta.ui.TimerState
import com.octavio.tinta.ui.ToolDock
import com.octavio.tinta.ui.ZoomBar
import com.octavio.tinta.EditorActivity.Companion.MAX_SAVED_COLORS

// Barras y colores de Configuración.
// Funciones de EditorActivity: el estado sigue en la clase.

internal fun EditorActivity.setupOverlays() {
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

internal fun EditorActivity.applyTool(push: Boolean = true) {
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

internal fun EditorActivity.deletePen(index: Int) {
    if (pens.size <= 1 || index !in pens.indices) return
    pens = pens.toMutableList().also { it.removeAt(index) }
    selected = when {
        selected > index -> selected - 1
        else -> selected.coerceAtMost(pens.lastIndex)
    }
    prefs.pens = pens
    applyTool()
}

internal fun EditorActivity.editPen(index: Int, anchor: View) {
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

/** Los colores elegidos para la barra de arriba, las barras de herramientas y la pestaña. */
internal fun EditorActivity.applyColors() {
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
internal fun EditorActivity.edgeObstacles(): List<RectF> {
    val rects = ArrayList<RectF>()
    if (dockReady && dock.isVisible) dock.occupied()?.let(rects::add)
    if (pageStripReady && pageStrip.visibility == View.VISIBLE) pageStrip.occupied()?.let(rects::add)
    return rects
}

internal fun EditorActivity.keepToolbarClear() {
    if (!toolbarReady || !dockReady) return
    val rects = edgeObstacles()
    toolbar.setBlocked(rects)
    if (selectionBarReady) selectionBar.setBlocked(rects)
    if (zoomBarReady) zoomBar.setBlocked(rects)
    if (timerReady) timer.setBlocked(rects)
    if (textEditorReady) textEditor.setBlocked(rects)
}

internal fun EditorActivity.leaveTextTool() {
    textTool = false
    if (canvasReady) canvas.placingText = false
    if (dockReady) dock.setActive(if (mode == Mode.LASER) ToolDock.Tool.LASER else null)
    // El texto es una herramienta más: se apaga también en la otra nota.
    otherShown()?.takeIf { it.textTool }?.leaveTextTool()
}

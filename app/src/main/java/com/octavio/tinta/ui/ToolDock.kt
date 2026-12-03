package com.octavio.tinta.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.RectF
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.View.OnLayoutChangeListener
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.octavio.tinta.R
import com.octavio.tinta.dp
import com.octavio.tinta.fadeNextChange
import com.octavio.tinta.tip
import kotlin.math.abs

/**
 * Barra fija pegada a un costado de la hoja con las herramientas más elaboradas, como las paletas
 * de AutoCAD: se esconde contra el borde (queda una pestañita para volver a abrirla) y se puede
 * pasar al otro costado. Si el alto no alcanza, pasa a dos columnas, scrollea o se esconde sola
 * (sin guardar eso) hasta que la ventana vuelva a entrar.
 */
@SuppressLint("ViewConstructor")
class ToolDock(context: Context) : FrameLayout(context) {

    enum class Tool(val icon: Int, val label: String, val hint: String = label) {
        PAGES(R.drawable.ic_pages, "Hojas"),
        ZOOM(R.drawable.ic_zoom, "Lupa"),
        IMAGE(R.drawable.ic_image, "Foto/video", "Agregar una imagen o un video"),
        TEXT(R.drawable.ic_text, "Texto", "Escribir con el teclado"),
        GRAPH2D(R.drawable.ic_graph, "Gráfico"),
        GRAPH3D(R.drawable.ic_surface, "Gráfico 3D"),
        SOLID(R.drawable.ic_cube, "Figura"),
        AUDIO(R.drawable.ic_mic, "Grabar"),
        LASER(R.drawable.ic_laser, "Láser"),
        STICKERS(R.drawable.ic_sticker, "Stickers"),
        TIMER(R.drawable.ic_timer, "Reloj"),
    }

    interface Callbacks {
        fun onDockTool(tool: Tool, button: View)
        fun onDockChanged(right: Boolean, collapsed: Boolean)

        /** Se cambió el orden de las herramientas (mantener apretada una y arrastrarla). */
        fun onDockOrder(order: List<Tool>)

        /** Se movió la barra para arriba o para abajo (0 arriba, 1 abajo). */
        fun onDockBias(bias: Float)
    }

    var callbacks: Callbacks? = null

    var right = true
        private set
    var collapsed = false
        private set

    /** De 0 (arriba) a 1 (abajo). */
    private var bias = 0.5f

    /** Después de acomodarla, para correr la barra de lápices si quedó encima. */
    var onPlaced: (() -> Unit)? = null

    private val panel = LinearLayout(context)
    private val header = LinearLayout(context)
    private val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }
    private val scroller = object : ScrollView(context) {
        /** 0: sin tope. Si no, el alto máximo del listado para que la barra quepa en la ventana. */
        var cap = 0
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val h = if (cap > 0) MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST) else heightMeasureSpec
            super.onMeasure(widthMeasureSpec, h)
        }
    }.apply {
        isVerticalScrollBarEnabled = true
        isScrollbarFadingEnabled = true
        isFillViewport = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(body, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
    }
    private val tab = FrameLayout(context)
    private val tabIcon = ImageView(context)
    private val buttons = HashMap<Tool, View>()
    private var columns = 1

    /** Lo que eligió la persona (se guarda). El escondido automático no. */
    private var userCollapsed = false
    private var autoCollapsed = false

    /** La abrió a mano aunque no entre: no volver a esconderla hasta que haya lugar. */
    private var pinnedOpen = false

    /** Las herramientas en el orden en que se ven. */
    private val order = ArrayList(Tool.entries)
    private val itemSlot = context.dp(ITEM_H_DP + 2f) // alto de cada una más su margen

    private val reorder = Reorder(
        items = { order.mapNotNull { buttons[it] } },
        vertical = { true },
        slot = { itemSlot },
        onMoved = { from, to ->
            order.add(to, order.removeAt(from))
            arrange()
            callbacks?.onDockOrder(order.toList())
        },
    )
    private val hide = ImageButton(context)
    private val side = ImageButton(context)

    init {
        panel.orientation = LinearLayout.VERTICAL
        panel.gravity = Gravity.CENTER_HORIZONTAL
        panel.elevation = context.dp(6f)
        val pad = context.dp(4f).toInt()
        panel.setPadding(pad, pad, pad, pad)
        header.apply {
            orientation = LinearLayout.HORIZONTAL
            contentDescription = "Mover la barra"
            tip("Arrastrá para subir o bajar la barra")
        }
        for ((b, icon, description) in listOf(
            Triple(hide, R.drawable.ic_chevron, "Esconder la barra"),
            Triple(side, R.drawable.ic_swap, "Pasar la barra al otro costado"),
        )) {
            b.setImageResource(icon)
            b.background = context.getDrawable(R.drawable.bg_tool)
            b.scaleType = ImageView.ScaleType.CENTER
            b.contentDescription = description
            b.tip(description)
            b.alpha = 0.7f
            header.addView(b, LinearLayout.LayoutParams(context.dp(DOCK_W_DP / 2f).toInt(), context.dp(HEADER_DP).toInt()))
        }
        panel.addView(header)
        panel.addView(scroller, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        dragVertically(header)
        for (t in Tool.entries) {
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = context.getDrawable(R.drawable.bg_tool)
                val p = context.dp(4f).toInt()
                setPadding(p, p, p, p)
                contentDescription = t.hint
                tip(t.hint)
                addView(ImageView(context).apply { setImageResource(t.icon) }, LinearLayout.LayoutParams(context.dp(22f).toInt(), context.dp(22f).toInt()))
                addView(TextView(context).apply {
                    text = t.label
                    textSize = 10f
                    gravity = Gravity.CENTER
                    setTextColor(context.getColor(R.color.ink))
                    maxLines = 1
                })
                setOnClickListener { callbacks?.onDockTool(t, this) }
            }
            buttons[t] = item
        }
        arrange()
        // El fondo y la flecha van aparte: girar la flecha no puede dar vuelta la forma de la pestaña.
        tabIcon.setImageResource(R.drawable.ic_chevron)
        tabIcon.scaleType = ImageView.ScaleType.CENTER
        tabIcon.contentDescription = "Mostrar las herramientas"
        tabIcon.setOnClickListener { setState(right, collapsed = false) }
        tab.setOnClickListener { setState(right, collapsed = false) }
        tab.addView(tabIcon, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        tab.elevation = context.dp(6f)
        tab.contentDescription = "Mostrar las herramientas"
        dragVertically(tab)
        hide.setOnClickListener { setState(right, collapsed = true) }
        side.setOnClickListener {
            val auto = autoCollapsed
            setState(!right, userCollapsed)
            // Cambiar de lado no guarda el escondido automático, ni lo abre si todavía no entra.
            if (auto) {
                autoCollapsed = true
                pinnedOpen = false
                collapsed = true
                apply()
            }
        }
        addView(panel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
        addView(tab, LayoutParams(context.dp(48f).toInt(), context.dp(64f).toInt(), Gravity.CENTER_VERTICAL))
        apply()
    }

    fun setBias(value: Float) {
        bias = value.coerceIn(0f, 1f)
        placeY()
    }

    /** Lo que se ve de la barra (el panel o la pestaña), en coordenadas del padre. */
    fun occupied(): RectF? {
        val child = if (collapsed) tab else panel
        if (visibility != VISIBLE || child.visibility != VISIBLE || child.width == 0) return null
        val x0 = x + child.x
        val y0 = y + child.y
        return RectF(x0, y0, x0 + child.width, y0 + child.height)
    }

    /** El color elegido para las barras de herramientas. */
    fun paint(color: Int) {
        Chrome.paint(panel, color)
        Chrome.paint(tab, color)
    }

    /** Pone las herramientas en este orden (las que falten, al final como siempre). */
    fun setOrder(saved: List<Tool>) {
        order.clear()
        order.addAll(saved.distinct())
        for (t in Tool.entries) if (t !in order) order.add(t)
        arrange()
    }

    /** El mismo ancho que los dos botones del encabezado. */
    private fun toolParams() = LinearLayout.LayoutParams(context.dp(DOCK_W_DP).toInt(), context.dp(ITEM_H_DP).toInt()).apply {
        topMargin = context.dp(2f).toInt()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun arrange() {
        for (t in order) {
            val v = buttons[t] ?: continue
            (v.parent as? ViewGroup)?.removeView(v)
        }
        body.removeAllViews()
        val items = order.mapNotNull { buttons[it] }
        if (columns == 1) {
            body.orientation = LinearLayout.VERTICAL
            for (v in items) {
                body.addView(v, toolParams())
                reorder.attach(v)
            }
            return
        }
        body.orientation = LinearLayout.HORIZONTAL
        val left = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val rightCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val half = (items.size + 1) / 2
        items.forEachIndexed { i, v ->
            v.setOnTouchListener(null)
            (if (i < half) left else rightCol).addView(v, toolParams())
        }
        body.addView(left)
        body.addView(rightCol, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(4f).toInt()
        })
    }

    /** Marca la herramienta que está activa (el láser), o ninguna. */
    fun setActive(tool: Tool?) {
        for ((t, v) in buttons) if (t != Tool.TIMER && t != Tool.ZOOM) v.isSelected = t == tool
    }

    /** Cambia el rótulo de una herramienta (por ejemplo, el tiempo que le queda al reloj); null vuelve al de siempre. */
    fun setLabel(tool: Tool, text: String?, highlighted: Boolean = false) {
        val item = buttons[tool] as? LinearLayout ?: return
        (item.getChildAt(1) as? TextView)?.text = text ?: tool.label
        item.isSelected = highlighted
    }

    fun setState(right: Boolean, collapsed: Boolean) {
        val changed = right != this.right || collapsed != userCollapsed
        if (collapsed != this.collapsed && right == this.right) fadeNextChange(this, panel, tab)
        if (autoCollapsed && !collapsed) pinnedOpen = true
        if (collapsed) pinnedOpen = false
        userCollapsed = collapsed
        autoCollapsed = false
        this.right = right
        this.collapsed = collapsed
        apply()
        if (changed) callbacks?.onDockChanged(right, collapsed)
    }

    private fun apply() {
        panel.visibility = if (collapsed) GONE else VISIBLE
        tab.visibility = if (collapsed) VISIBLE else GONE
        // Esquinas redondeadas sólo del lado de adentro. La pestaña usa el mismo fondo que las hojas.
        val bg = if (right) R.drawable.bg_dock_right else R.drawable.bg_dock_left
        panel.background = context.getDrawable(bg)
        tab.background = context.getDrawable(if (right) R.drawable.bg_edge_right else R.drawable.bg_edge_left)
        // El dibujo de la pestaña sigue de 26 dp, pegado al borde; el resto es área táctil.
        val extra = (context.dp(48f) - context.dp(26f)).toInt().coerceAtLeast(0)
        val tint = tab.backgroundTintList
        tab.background = InsetDrawable(tab.background, if (right) extra else 0, 0, if (right) 0 else extra, 0)
        if (tint != null) tab.backgroundTintList = tint
        tab.setPadding(if (right) extra else 0, 0, if (right) 0 else extra, 0)
        // La flecha apunta hacia la hoja. La forma queda plana contra el borde y redonda hacia adentro.
        hide.rotation = if (right) 0f else 180f
        tab.rotation = 0f
        tabIcon.rotation = if (right) 180f else 0f
        val side = if (right) Gravity.END else Gravity.START
        (tab.layoutParams as? LayoutParams)?.let {
            it.gravity = side or Gravity.CENTER_VERTICAL
            tab.layoutParams = it
        }
        val lp = layoutParams as? FrameLayout.LayoutParams ?: return
        val edge = context.dp(10f).toInt()
        if (collapsed) {
            // Igual que la tira de hojas: una columna del alto de la hoja, pegada al borde.
            lp.width = FrameLayout.LayoutParams.WRAP_CONTENT
            lp.height = FrameLayout.LayoutParams.MATCH_PARENT
            lp.gravity = side
            lp.setMargins(0, edge, 0, edge)
            translationY = 0f
        } else {
            lp.width = FrameLayout.LayoutParams.WRAP_CONTENT
            lp.height = FrameLayout.LayoutParams.WRAP_CONTENT
            lp.gravity = side or Gravity.TOP
            lp.setMargins(0, 0, 0, 0)
            tab.translationY = 0f
        }
        layoutParams = lp
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        fitToWindow()
        placeY()
        onPlaced?.invoke()
    }

    /**
     * Mira el alto de la ventana (también al dividirla: el padre cambia de tamaño aunque esta barra
     * no) y elige una columna, dos, scroll o la pestaña. El escondido automático no se guarda.
     */
    private fun fitToWindow() {
        val parentView = parent as? View ?: return
        val available = (parentView.height - context.dp(20f)).toInt()
        if (userCollapsed) return
        if (available <= 0) return
        val headerH = header.height.takeIf { it > 0 } ?: header.measuredHeight
        if (headerH <= 0) return
        val pad = panel.paddingTop + panel.paddingBottom
        val itemH = itemSlot.toInt().coerceAtLeast(1)
        val n = order.size.coerceAtLeast(1)
        val one = pad + headerH + n * itemH
        val two = pad + headerH + ((n + 1) / 2) * itemH
        val twoWidth = toolWidth() * 2 + context.dp(12f).toInt()
        val mode = dockFit(available, one, two, twoWidth, parentView.width, pad + headerH + itemH)
        if (!pinnedOpen && mode == DockFit.COLLAPSE) {
            if (!autoCollapsed || !collapsed) {
                autoCollapsed = true
                collapsed = true
                apply()
            }
            return
        }
        if (autoCollapsed && mode != DockFit.COLLAPSE) {
            autoCollapsed = false
            collapsed = false
            pinnedOpen = false
            apply()
        }
        if (mode == DockFit.ONE) pinnedOpen = false
        if (collapsed) return
        val cols = if (mode == DockFit.TWO) 2 else 1
        val content = if (cols == 2) two else one
        val wantCap = if (content <= available) 0 else (available - headerH - pad).coerceAtLeast(1)
        var again = false
        if (cols != columns) {
            columns = cols
            arrange()
            again = true
        }
        if (wantCap != scroller.cap) {
            scroller.cap = wantCap
            again = true
        }
        if (again) requestLayout()
    }

    private fun toolWidth(): Int {
        val w = buttons.values.firstOrNull()?.layoutParams?.width ?: 0
        return if (w > 0) w else context.dp(DOCK_W_DP).toInt()
    }

    private fun placeY() {
        if (collapsed) {
            translationY = 0f
            val travel = (height - tab.height).coerceAtLeast(0)
            tab.translationY = (bias - 0.5f) * travel
        } else {
            tab.translationY = 0f
            val parent = parent as? View ?: return
            val margin = context.dp(8f)
            val free = (parent.height - height - 2 * margin).coerceAtLeast(0f)
            translationY = margin + bias * free
        }
    }

    private fun travel(): Float {
        val parent = parent as? View ?: return 1f
        return if (collapsed) {
            (height - tab.height).coerceAtLeast(1).toFloat()
        } else {
            val margin = context.dp(8f)
            (parent.height - height - 2 * margin).coerceAtLeast(1f)
        }
    }

    /** Arrastrar el encabezado sube o baja la barra. Un toque sigue apretando el botón de abajo. */
    @SuppressLint("ClickableViewAccessibility")
    private fun dragVertically(handle: View) {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downY = 0f
        var start = 0f
        var dragging = false
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY
                    start = bias
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = e.rawY - downY
                    if (!dragging && abs(dy) > slop) dragging = true
                    if (dragging) {
                        bias = (start + dy / travel()).coerceIn(0f, 1f)
                        placeY()
                        onPlaced?.invoke()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging && e.actionMasked == MotionEvent.ACTION_UP) {
                        var clicked = false
                        if (handle is ViewGroup) {
                            for (i in 0 until handle.childCount) {
                                val c = handle.getChildAt(i)
                                if (e.x >= c.left && e.x < c.right && e.y >= c.top && e.y < c.bottom) {
                                    c.performClick()
                                    clicked = true
                                }
                            }
                        }
                        // El margen táctil de la pestaña (fuera del dibujo) también la abre.
                        if (!clicked) handle.performClick()
                    } else if (dragging) {
                        callbacks?.onDockBias(bias)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private val onParentLayout = OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitToWindow() }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        apply()
        (parent as? View)?.addOnLayoutChangeListener(onParentLayout)
    }

    override fun onDetachedFromWindow() {
        (parent as? View)?.removeOnLayoutChangeListener(onParentLayout)
        super.onDetachedFromWindow()
    }

    private companion object {
        /** Ancho de la barra (y de cada herramienta). */
        const val DOCK_W_DP = 82f

        /** Alto de cada herramienta. */
        const val ITEM_H_DP = 46f

        /** Alto del encabezado (esconder y cambiar de costado). */
        const val HEADER_DP = 41f
    }
}

package com.octavio.tinta.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import com.octavio.tinta.R
import com.octavio.tinta.model.MapGraph
import com.octavio.tinta.model.MapLayout
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * El mapa de nodos, como el grafo de Obsidian: puntos que se acomodan solos ([MapLayout]), más
 * grandes cuantos más vecinos tienen, unidos por líneas. Se mueve y se acerca con los dedos; un
 * punto se arrastra; tocarlo lo elige (se iluminan él y sus vecinos), dos toques lo abren y
 * mantenerlo apretado ofrece más cosas. Los fantasmas (palabras sin nodo) van huecos.
 */
class GraphView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    interface Listener {
        /** Se eligió un punto (-1: ninguno). */
        fun onPick(i: Int)

        /** Dos toques sobre un punto. */
        fun onOpen(i: Int)

        /** Mantener apretado un punto, en (x, y) de la vista. */
        fun onHold(i: Int, x: Float, y: Float)
    }

    var listener: Listener? = null

    var graph: MapGraph? = null
        private set
    private var layout: MapLayout? = null

    private val density = resources.displayMetrics.density

    /** px de pantalla por dp del mundo, y dónde cae el origen del mundo. */
    private var scale = density
    private var tx = 0f
    private var ty = 0f

    /** Hasta tener tamaño, la cámara no sabe dónde está el medio de la vista. */
    private var cameraSet = false

    /** El elegido y sus vecinos (para iluminarlos). */
    var selected = -1
        private set
    private val lit = HashSet<Int>()

    /** Lo que coincide con la búsqueda; null: no se está buscando. */
    private var found: Set<Int>? = null

    private var accent = context.getColor(R.color.accent)

    /** El color de los nodos y de los vínculos del elegido (el elegido en Configuración, o el de la app). */
    fun setNodeColor(color: Int) {
        if (accent == color) return
        accent = color
        invalidate()
    }
    private var ink = context.getColor(R.color.ink)
    private var muted = context.getColor(R.color.muted)
    private var back = context.getColor(R.color.chrome)

    /** Con un fondo propio (el color de la lista de notas): textos que se lean sobre él. */
    fun setBackdrop(color: Int) {
        back = color
        ink = Chrome.ink(color)
        muted = Chrome.muted(color)
        setBackgroundColor(color)
        invalidate()
    }

    /** La letra de los nombres: la de la interfaz ([Fonts]). También el contorno, para que calce. */
    fun setFont(face: Typeface) {
        if (labelPaint.typeface == face) return
        labelPaint.typeface = face
        haloPaint.typeface = face
        invalidate()
    }

    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }

    private var running = false
    private var cameraAnim: ValueAnimator? = null

    /** Se movió algo desde la última vez que se guardaron los lugares. */
    var moved = false
        private set

    // --- Datos ---

    /**
     * Pone un grafo nuevo. Los puntos que ya estaban siguen donde estaban; los que tienen un lugar
     * guardado van ahí; los demás, junto a sus vecinos. Con `fit`, la cámara muestra todo.
     */
    fun setGraph(g: MapGraph, saved: Map<String, FloatArray>, fit: Boolean) {
        val old = graph
        val oldLayout = layout
        // El elegido sigue elegido si sigue estando.
        val keepId = old?.vertices?.getOrNull(selected)?.id
        val l = MapLayout(g.size)
        l.setRadii(g.degree)
        val placed = BooleanArray(g.size)
        var fresh = 0
        for (i in 0 until g.size) {
            val id = g.vertices[i].id
            val before = old?.indexOf(id)?.takeIf { it >= 0 }
            val p = saved[id]
            when {
                before != null && oldLayout != null -> {
                    l.x[i] = oldLayout.x[before]
                    l.y[i] = oldLayout.y[before]
                    placed[i] = true
                }
                p != null -> {
                    l.x[i] = p[0]
                    l.y[i] = p[1]
                    placed[i] = true
                }
                else -> fresh++
            }
        }
        l.placeMissing(placed, seed = g.size) { g.neighbors(it) }
        val changed = old == null || old.size != g.size || old.edgeCount != g.edgeCount || fresh > 0
        l.alpha = when {
            fresh == g.size -> 1f // la primera vez: se arma desde cero
            fresh > 0 || changed -> 0.5f
            else -> 0.08f // todo en su lugar: apenas se acomoda
        }
        if (fresh == g.size && g.size > 0) {
            // Sin lugares guardados, que no explote en pantalla: se acomoda antes de mostrarlo.
            repeat(PRESETTLE) { l.step(g.edges, g.degree) }
            l.alpha = 0.2f
        }
        graph = g
        layout = l
        selected = keepId?.let { g.indexOf(it) } ?: -1
        updateLit()
        found = null
        moved = moved || fresh > 0
        if (fit) post { fit(animate = false) }
        start()
        invalidate()
    }

    /** Dónde está cada punto, por id (para guardarlo). */
    fun places(): Map<String, FloatArray> {
        val g = graph ?: return emptyMap()
        val l = layout ?: return emptyMap()
        val out = HashMap<String, FloatArray>(g.size)
        for (i in 0 until g.size) out[g.vertices[i].id] = floatArrayOf(l.x[i], l.y[i])
        return out
    }

    fun placesSaved() {
        moved = false
    }

    fun select(i: Int) {
        selected = i
        updateLit()
        invalidate()
    }

    /** Ilumina lo que coincide; null o vacío: todo normal. */
    fun highlight(matches: Set<Int>?) {
        found = matches
        invalidate()
    }

    private fun updateLit() {
        lit.clear()
        val g = graph ?: return
        if (selected !in 0 until g.size) return
        lit.add(selected)
        for (j in g.neighbors(selected)) lit.add(j)
    }

    // --- Cámara ---

    private fun sx(wx: Float) = wx * scale + tx
    private fun sy(wy: Float) = wy * scale + ty
    private fun wx(sx: Float) = (sx - tx) / scale
    private fun wy(sy: Float) = (sy - ty) / scale

    /** Muestra todo el mapa. */
    fun fit(animate: Boolean) {
        val b = layout?.bounds() ?: return
        if (width == 0 || height == 0) return
        val margin = 48 * density
        val w = max(b[2] - b[0], 1f)
        val h = max(b[3] - b[1], 1f)
        val s = min((width - 2 * margin) / w, (height - 2 * margin) / h).coerceIn(MIN_ZOOM * density, FIT_MAX_ZOOM * density)
        val cx = (b[0] + b[2]) / 2
        val cy = (b[1] + b[3]) / 2
        moveCamera(s, width / 2f - cx * s, height / 2f - cy * s, animate)
    }

    /** Lleva el punto al centro, más cerca si estaba muy lejos. */
    fun center(i: Int, animate: Boolean = true) {
        val l = layout ?: return
        if (i !in 0 until l.size) return
        val s = max(scale, FOCUS_ZOOM * density)
        moveCamera(s, width / 2f - l.x[i] * s, height / 2f - l.y[i] * s, animate)
    }

    private fun moveCamera(s: Float, x: Float, y: Float, animate: Boolean) {
        cameraAnim?.cancel()
        if (!animate) {
            scale = s
            tx = x
            ty = y
            invalidate()
            return
        }
        val s0 = scale
        val x0 = tx
        val y0 = ty
        cameraAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                val f = it.animatedValue as Float
                scale = s0 + (s - s0) * f
                tx = x0 + (x - x0) * f
                ty = y0 + (y - y0) * f
                invalidate()
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!cameraSet && w > 0 && h > 0) {
            // El centro del mundo (hacia donde se juntan los puntos) en el medio de la vista.
            cameraSet = true
            tx = w / 2f
            ty = h / 2f
        } else if (oldw > 0 && oldh > 0) {
            // Al cambiar de tamaño (girar, abrir algo al lado) sigue mirando el mismo centro.
            tx += (w - oldw) / 2f
            ty += (h - oldh) / 2f
        }
    }

    // --- Simulación ---

    private val tick = object : Runnable {
        override fun run() {
            val g = graph
            val l = layout
            if (g == null || l == null || !isAttachedToWindow) {
                running = false
                return
            }
            val t0 = System.nanoTime()
            // Con pocos puntos, dos pasos por cuadro: se acomoda más rápido sin verse a los saltos.
            val steps = if (g.size < 150) 2 else 1
            repeat(steps) { if (!l.settled) l.step(g.edges, g.degree) }
            if (System.nanoTime() - t0 > 40_000_000L) l.alpha = min(l.alpha, 0.02f) // muy grande: que pare antes
            moved = true
            invalidate()
            if (l.settled) running = false else postOnAnimation(this)
        }
    }

    private fun start() {
        if (running) return
        running = true
        postOnAnimation(tick)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (layout?.settled == false) start()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        running = false
        cameraAnim?.cancel()
        super.onDetachedFromWindow()
    }

    // --- Dibujo ---

    override fun onDraw(canvas: Canvas) {
        val g = graph ?: return
        val l = layout ?: return
        val zoom = scale / density
        val focus = selected >= 0
        val search = found
        // Con uno elegido mandan él y sus vecinos; si no, lo que coincide con la búsqueda.
        fun dim(i: Int) = if (focus) i !in lit else search != null && i !in search

        // Líneas.
        val baseWidth = max(1f, 1.3f * density * sqrt(zoom).coerceIn(0.6f, 1.6f))
        for (k in 0 until g.edgeCount) {
            val a = g.edges[2 * k]
            val b = g.edges[2 * k + 1]
            val hot = focus && (a == selected || b == selected)
            edgePaint.color = when {
                hot -> withAlpha(accent, 230)
                dim(a) || dim(b) -> withAlpha(muted, 28)
                else -> withAlpha(muted, 110)
            }
            edgePaint.strokeWidth = if (hot) baseWidth * 1.7f else baseWidth
            canvas.drawLine(sx(l.x[a]), sy(l.y[a]), sx(l.x[b]), sy(l.y[b]), edgePaint)
        }

        // Puntos.
        ringPaint.strokeWidth = max(1.2f * density, 1.6f * density * sqrt(zoom).coerceAtMost(1.4f))
        for (i in 0 until g.size) {
            val x = sx(l.x[i])
            val y = sy(l.y[i])
            val r = l.radius[i] * scale
            if (x + r < -LABEL_PAD || x - r > width + LABEL_PAD || y + r < -LABEL_PAD || y - r > height + LABEL_PAD) continue
            val faded = dim(i)
            val v = g.vertices[i]
            if (v.ghost) {
                nodePaint.color = back
                canvas.drawCircle(x, y, r, nodePaint)
                ringPaint.color = withAlpha(muted, if (faded) 60 else 200)
                canvas.drawCircle(x, y, r - ringPaint.strokeWidth / 2, ringPaint)
            } else {
                nodePaint.color = when {
                    i == selected -> accent
                    faded -> withAlpha(accent, 60)
                    else -> blend(accent, ink, 0.25f)
                }
                canvas.drawCircle(x, y, r, nodePaint)
            }
            if (i == selected) {
                ringPaint.color = withAlpha(accent, 120)
                canvas.drawCircle(x, y, r + 5 * density, ringPaint)
            }
        }

        // Nombres: de lejos sólo los grandes o los iluminados.
        val size = 13 * density * zoom.coerceIn(0.85f, 1.35f)
        labelPaint.textSize = size
        haloPaint.textSize = size
        haloPaint.strokeWidth = 3.5f * density
        haloPaint.color = back
        for (i in 0 until g.size) {
            val x = sx(l.x[i])
            val y = sy(l.y[i])
            val r = l.radius[i] * scale
            if (x < -LABEL_PAD || x > width + LABEL_PAD || y < -LABEL_PAD || y > height + LABEL_PAD) continue
            val important = i == selected || (focus && i in lit) || (search != null && i in search)
            val big = r >= 15 * density
            val a = when {
                important -> 1f
                dim(i) -> 0f
                big -> 1f
                else -> ((zoom - 0.55f) / 0.35f).coerceIn(0f, 1f)
            }
            if (a <= 0.02f) continue
            val v = g.vertices[i]
            val text = if (v.label.length > LABEL_MAX) v.label.take(LABEL_MAX - 1) + "…" else v.label
            val ty = y + r + size + 3 * density
            haloPaint.alpha = (a * 230).toInt()
            labelPaint.color = if (v.ghost) muted else ink
            labelPaint.alpha = (a * 255).toInt()
            canvas.drawText(text, x, ty, haloPaint)
            canvas.drawText(text, x, ty, labelPaint)
        }
    }

    private fun withAlpha(c: Int, a: Int) = (c and 0x00ffffff) or (a.coerceIn(0, 255) shl 24)

    private fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) * (1 - t) + Color.red(b) * t).toInt(),
        (Color.green(a) * (1 - t) + Color.green(b) * t).toInt(),
        (Color.blue(a) * (1 - t) + Color.blue(b) * t).toInt(),
    )

    // --- Toques ---

    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var downNode = -1
    private var dragging = false
    private var panning = false
    private var pinched = false
    private var grabDx = 0f
    private var grabDy = 0f
    private var lastTapNode = -1
    private var lastTapAt = 0L
    private var held = false

    private val hold = Runnable {
        if (downNode >= 0 && !dragging && !panning && !pinched) {
            held = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            listener?.onHold(downNode, downX, downY)
        }
    }

    private val scaler = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val s = (scale * d.scaleFactor).coerceIn(MIN_ZOOM * density, MAX_ZOOM * density)
                val f = s / scale
                tx = d.focusX - (d.focusX - tx) * f
                ty = d.focusY - (d.focusY - ty) * f
                scale = s
                invalidate()
                return true
            }
        },
    )

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        cameraAnim?.cancel()
        scaler.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                lastX = e.x
                lastY = e.y
                dragging = false
                panning = false
                pinched = false
                held = false
                downNode = hitAt(e.x, e.y)
                if (downNode >= 0) {
                    val l = layout!!
                    grabDx = l.x[downNode] - wx(e.x)
                    grabDy = l.y[downNode] - wy(e.y)
                    postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                pinched = true
                removeCallbacks(hold)
                releaseDrag()
                // El paneo sigue con el punto medio de los dedos.
                lastX = focusX(e)
                lastY = focusY(e)
            }
            MotionEvent.ACTION_MOVE -> {
                if (held) return true
                if (pinched) {
                    val fx = focusX(e)
                    val fy = focusY(e)
                    tx += fx - lastX
                    ty += fy - lastY
                    lastX = fx
                    lastY = fy
                    invalidate()
                    return true
                }
                if (!dragging && !panning && hypot(e.x - downX, e.y - downY) > slop) {
                    removeCallbacks(hold)
                    if (downNode >= 0) {
                        dragging = true
                        layout?.fixed?.set(downNode, true)
                        layout?.alphaTarget = 0.3f
                        layout?.reheat()
                        start()
                    } else {
                        panning = true
                    }
                }
                if (dragging) {
                    val l = layout ?: return true
                    l.x[downNode] = wx(e.x) + grabDx
                    l.y[downNode] = wy(e.y) + grabDy
                    moved = true
                    invalidate()
                } else if (panning) {
                    tx += e.x - lastX
                    ty += e.y - lastY
                    invalidate()
                }
                lastX = e.x
                lastY = e.y
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Queda un dedo: el paneo sigue desde ahí, sin saltar.
                val keep = if (e.actionIndex == 0) 1 else 0
                lastX = e.getX(keep)
                lastY = e.getY(keep)
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(hold)
                val wasTap = !dragging && !panning && !pinched && !held
                releaseDrag()
                if (wasTap) {
                    performClick()
                    tap(downNode)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold)
                releaseDrag()
            }
        }
        return true
    }

    private fun tap(i: Int) {
        val now = System.currentTimeMillis()
        if (i >= 0 && i == lastTapNode && now - lastTapAt < ViewConfiguration.getDoubleTapTimeout()) {
            lastTapNode = -1
            listener?.onOpen(i)
            return
        }
        lastTapNode = i
        lastTapAt = now
        select(i)
        listener?.onPick(i)
    }

    private fun releaseDrag() {
        if (!dragging) return
        dragging = false
        val l = layout ?: return
        if (downNode in 0 until l.size) l.fixed[downNode] = false
        l.alphaTarget = 0f
        start()
    }

    private fun hitAt(x: Float, y: Float): Int {
        val l = layout ?: return -1
        // Un poco más que el punto, para que los chicos se puedan tocar con el dedo.
        return l.hit(wx(x), wy(y), HIT_DP * density / scale)
    }

    private fun focusX(e: MotionEvent): Float {
        var s = 0f
        for (k in 0 until e.pointerCount) s += e.getX(k)
        return s / e.pointerCount
    }

    private fun focusY(e: MotionEvent): Float {
        var s = 0f
        for (k in 0 until e.pointerCount) s += e.getY(k)
        return s / e.pointerCount
    }

    /** Dónde está el punto en la vista (para poner algo al lado). */
    fun screenOf(i: Int): FloatArray? {
        val l = layout ?: return null
        if (i !in 0 until l.size) return null
        return floatArrayOf(sx(l.x[i]), sy(l.y[i]), l.radius[i] * scale)
    }

    /** El centro de lo que se ve, en el mundo (para un nodo nuevo sin vecinos). */
    fun viewCenter() = floatArrayOf(wx(width / 2f), wy(height / 2f))

    companion object {
        private const val MIN_ZOOM = 0.08f
        private const val MAX_ZOOM = 5f
        private const val FIT_MAX_ZOOM = 1.6f
        private const val FOCUS_ZOOM = 0.9f
        private const val HIT_DP = 14f
        private const val PRESETTLE = 220
        private const val LABEL_MAX = 28
        private const val LABEL_PAD = 120f
    }
}

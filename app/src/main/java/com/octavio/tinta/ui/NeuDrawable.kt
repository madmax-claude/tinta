package com.octavio.tinta.ui

import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.util.LruCache
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import com.octavio.tinta.R
import org.xmlpull.v1.XmlPullParser
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * El fondo "suave" (neumórfico) de toda la interfaz: las barras, los menús, las tarjetas y los
 * botones son del mismo color que lo de atrás y se distinguen por la luz, que viene de arriba a la
 * izquierda. Lo que sobresale tiene un brillo arriba a la izquierda y una sombra abajo a la
 * derecha; lo hundido (lo elegido, lo apretado, el buscador), al revés y por dentro.
 *
 * Se arma desde los XML de `res/drawable` (`<drawable class="com.octavio.tinta.ui.NeuDrawable">`
 * con los atributos `neu*`), así todos los `getDrawable(R.drawable.bg_…)` lo toman sin cambios.
 *
 * - Las sombras quedan dentro de los límites de la vista: la forma se achica `room` de cada lado
 *   (salvo los lados pegados al borde, `neuFlush`), porque el lienzo, la lista y los menús recortan
 *   lo que sale de cada vista.
 * - El tinte (`backgroundTintList`, que usa [Chrome.paint] con los colores de Configuración) es el
 *   color base: el brillo y la sombra salen de él.
 * - Las sombras se dibujan una vez en un Bitmap chico (compartido por todos los botones iguales) y se
 *   estiran en nueve partes: nunca se difumina nada al dibujar un cuadro.
 * - La sombra nativa de Android (elevation) queda apagada (alfa 0 en el contorno): la elevación
 *   sigue sirviendo para el orden de las barras.
 */
class NeuDrawable : Drawable() {

    /** Qué es, y cómo cambia con el estado. */
    private enum class Kind { RAISED, INSET, TOOL, TAB, BUTTON, TRACK, KNOB, FILL }

    /** Cómo se ve en este momento. */
    private enum class Look { NONE, RAISED, INSET, INSET_ACCENT, TRACK_ON, FILL }

    private var kind = Kind.RAISED
    private var color = 0xFFE6ECF3.toInt()
    private var accent = 0xFF3557A6.toInt()
    private var radius = 0f
    private var pill = false
    private var room = 0f
    private var depth = 0f
    private var blur = 0f
    private var corners = ALL_CORNERS
    private var flush = 0
    private var padding = -1

    /** Si lo que sobresale tiene brillo arriba a la izquierda (no en las barras sobre la hoja). */
    private var glow = true
    private var intrinsicW = -1
    private var intrinsicH = -1

    private var tint: ColorStateList? = null
    private var base = color
    private var look = Look.RAISED
    private var alphaValue = 255
    // Sin suavizado de bordes al pegar el dibujo: con él, cada pedazo cubre a medias el píxel del borde
    // con el siguiente y queda un hilo por donde se ve lo de atrás.
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** La forma visible, en coordenadas de la vista. */
    private val shape = RectF()
    private val src = Rect()
    private val dst = RectF()

    override fun inflate(r: Resources, parser: XmlPullParser, attrs: AttributeSet, theme: Resources.Theme?) {
        super.inflate(r, parser, attrs, theme)
        val a = theme?.obtainStyledAttributes(attrs, R.styleable.NeuDrawable, 0, 0)
            ?: r.obtainAttributes(attrs, R.styleable.NeuDrawable)
        val d = r.displayMetrics.density
        try {
            kind = Kind.entries[a.getInt(R.styleable.NeuDrawable_neuKind, 0)]
            color = a.getColor(R.styleable.NeuDrawable_neuColor, r.getColor(R.color.chrome, theme))
            accent = r.getColor(R.color.accent, theme)
            // Lo de siempre de cada tipo; los XML cambian lo que haga falta.
            val (dr, droom, ddepth, dblur) = when (kind) {
                Kind.RAISED -> listOf(18f, 7f, 2.5f, 4.5f)
                Kind.INSET -> listOf(12f, 1f, 2f, 3.5f)
                Kind.TOOL -> listOf(12f, 4f, 1.5f, 3f)
                Kind.TAB -> listOf(12f, 4f, 2f, 3f)
                Kind.BUTTON -> listOf(22f, 6f, 2.5f, 4f)
                Kind.TRACK -> listOf(15f, 2f, 1.5f, 2.5f)
                Kind.KNOB -> listOf(15f, 3f, 1.5f, 2.5f)
                Kind.FILL -> listOf(18f, 0f, 0f, 0f)
            }
            radius = a.getDimension(R.styleable.NeuDrawable_neuRadius, dr * d)
            pill = a.getBoolean(R.styleable.NeuDrawable_neuPill, kind == Kind.BUTTON || kind == Kind.TRACK || kind == Kind.KNOB)
            room = a.getDimension(R.styleable.NeuDrawable_neuRoom, droom * d)
            depth = a.getDimension(R.styleable.NeuDrawable_neuDepth, ddepth * d)
            blur = a.getDimension(R.styleable.NeuDrawable_neuBlur, dblur * d)
            corners = a.getInt(R.styleable.NeuDrawable_neuCorners, ALL_CORNERS)
            flush = a.getInt(R.styleable.NeuDrawable_neuFlush, 0)
            padding = a.getDimensionPixelSize(R.styleable.NeuDrawable_neuPadding, -1)
            glow = a.getBoolean(R.styleable.NeuDrawable_neuGlow, true)
            intrinsicW = a.getDimensionPixelSize(R.styleable.NeuDrawable_neuWidth, -1)
            intrinsicH = a.getDimensionPixelSize(R.styleable.NeuDrawable_neuHeight, -1)
        } finally {
            a.recycle()
        }
        base = color
        look = lookFor(state)
    }

    // --- Estado y color ---

    override fun isStateful() = kind == Kind.TOOL || kind == Kind.TAB || kind == Kind.BUTTON || kind == Kind.TRACK ||
        tint?.isStateful == true

    override fun onStateChange(state: IntArray): Boolean {
        val l = lookFor(state)
        val b = baseFor(state)
        if (l == look && b == base) return false
        look = l
        base = b
        return true
    }

    private fun lookFor(state: IntArray): Look {
        fun has(s: Int) = state.contains(s)
        val pressed = has(android.R.attr.state_pressed)
        val selected = has(android.R.attr.state_selected) || has(android.R.attr.state_activated)
        return when (kind) {
            Kind.RAISED -> Look.RAISED
            Kind.INSET -> Look.INSET
            Kind.FILL -> Look.FILL
            Kind.KNOB -> Look.RAISED
            Kind.TOOL -> when {
                selected -> Look.INSET_ACCENT
                pressed -> Look.INSET
                else -> Look.NONE
            }
            Kind.TAB -> when {
                selected -> Look.RAISED
                pressed -> Look.INSET
                else -> Look.NONE
            }
            Kind.BUTTON -> if (pressed) Look.INSET else Look.RAISED
            Kind.TRACK -> if (has(android.R.attr.state_checked)) Look.TRACK_ON else Look.INSET
        }
    }

    private fun baseFor(state: IntArray): Int = tint?.getColorForState(state, color) ?: color

    override fun setTintList(tint: ColorStateList?) {
        this.tint = tint
        base = baseFor(state)
        invalidateSelf()
    }

    override fun setTintMode(tintMode: PorterDuff.Mode?) = Unit

    override fun setAlpha(alpha: Int) {
        alphaValue = alpha
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun getAlpha() = alphaValue

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth() = intrinsicW

    override fun getIntrinsicHeight() = intrinsicH

    override fun getPadding(out: Rect): Boolean {
        if (padding < 0) return super.getPadding(out)
        out.set(padding, padding, padding, padding)
        return true
    }

    // --- Forma ---

    /** La forma visible para `bounds`: achicada `room`, salvo de los lados pegados al borde. */
    private fun shapeFor(b: Rect, out: RectF) {
        val ext = radius + room * 2 + depth + blur
        out.set(
            if (flush and FLUSH_LEFT != 0) b.left - ext else b.left + room,
            if (flush and FLUSH_TOP != 0) b.top - ext else b.top + room,
            if (flush and FLUSH_RIGHT != 0) b.right + ext else b.right - room,
            if (flush and FLUSH_BOTTOM != 0) b.bottom + ext else b.bottom - room,
        )
    }

    private fun radiusFor(r: RectF): Float {
        val half = min(r.width(), r.height()) / 2f
        return if (pill) half else min(radius, half)
    }

    override fun getOutline(outline: Outline) {
        val b = bounds
        if (b.isEmpty) return
        shapeFor(b, shape)
        val r = radiusFor(shape)
        // Contorno de esquinas parejas: los lados sin esquinas redondeadas se estiran para que no se vean.
        val l = if (corners and (TOP_LEFT or BOTTOM_LEFT) == 0) shape.left - r else shape.left
        val t = if (corners and (TOP_LEFT or TOP_RIGHT) == 0) shape.top - r else shape.top
        val rr = if (corners and (TOP_RIGHT or BOTTOM_RIGHT) == 0) shape.right + r else shape.right
        val bb = if (corners and (BOTTOM_LEFT or BOTTOM_RIGHT) == 0) shape.bottom + r else shape.bottom
        outline.setRoundRect(l.roundToInt(), t.roundToInt(), rr.roundToInt(), bb.roundToInt(), r)
        outline.alpha = 0f
    }

    // --- Dibujo ---

    override fun draw(canvas: Canvas) {
        if (look == Look.NONE) return
        val b = bounds
        if (b.isEmpty) return
        shapeFor(b, shape)
        if (shape.width() < 1f || shape.height() < 1f) return
        val r = radiusFor(shape)
        val fill = when (look) {
            Look.TRACK_ON -> accent
            Look.INSET_ACCENT -> mix(base, accent, if (isLight(base)) 0.16f else 0.24f)
            else -> base
        }
        val reach = ceilPx(room.coerceAtLeast(depth + blur))
        // Lo que se dibuja: la forma más su sombra alrededor (`reach`).
        // En píxeles enteros: con densidades como 2,125 los bordes entre los nueve pedazos caerían a mitad
        // de píxel y se verían líneas finas.
        dst.set(
            (shape.left - reach).roundToInt().toFloat(), (shape.top - reach).roundToInt().toFloat(),
            (shape.right + reach).roundToInt().toFloat(), (shape.bottom + reach).roundToInt().toFloat(),
        )
        val k = sliceSize(r, reach)
        val clip = flush != 0
        if (clip) {
            canvas.save()
            canvas.clipRect(b)
        }
        if (dst.width() >= 2 * k + 1 && dst.height() >= 2 * k + 1) {
            val key = Key(look, fill, base, r.roundToInt(), reach, depth.roundToInt(), blur.roundToInt(), corners, glow, 0, 0)
            val art = art(key, k)
            drawNine(canvas, art, k)
        } else {
            val w = dst.width().roundToInt()
            val h = dst.height().roundToInt()
            val key = Key(look, fill, base, r.roundToInt(), reach, depth.roundToInt(), blur.roundToInt(), corners, glow, w, h)
            val art = art(key, 0)
            canvas.drawBitmap(art, null, dst, paint)
        }
        if (clip) canvas.restore()
    }

    /** Lado de cada esquina del dibujo en nueve partes: la sombra, la curva y lo que la sombra entra. */
    private fun sliceSize(r: Float, reach: Int) = reach + ceilPx(r) + ceilPx(depth + blur) + 2

    private fun drawNine(canvas: Canvas, art: Bitmap, k: Int) {
        val s = art.width
        val xs = intArrayOf(0, k, k + 1, s)
        val ys = intArrayOf(0, k, k + 1, s)
        val dx = floatArrayOf(dst.left, dst.left + k, dst.right - k, dst.right)
        val dy = floatArrayOf(dst.top, dst.top + k, dst.bottom - k, dst.bottom)
        for (j in 0 until 3) for (i in 0 until 3) {
            if (dx[i + 1] <= dx[i] || dy[j + 1] <= dy[j]) continue
            src.set(xs[i], ys[j], xs[i + 1], ys[j + 1])
            val rf = RECT.get()
            rf.set(dx[i], dy[j], dx[i + 1], dy[j + 1])
            canvas.drawBitmap(art, src, rf, paint)
        }
    }

    private data class Key(
        val look: Look, val fill: Int, val base: Int, val radius: Int, val reach: Int,
        val depth: Int, val blur: Int, val corners: Int, val glow: Boolean, val w: Int, val h: Int,
    )

    /** El dibujo para `key`, de la caché o armado ahora (en nueve partes si `k` > 0). */
    private fun art(key: Key, k: Int): Bitmap {
        CACHE.get(key)?.let { return it }
        val w = if (k > 0) 2 * k + 1 else max(1, key.w)
        val h = if (k > 0) 2 * k + 1 else max(1, key.h)
        val bmp = createBitmap(w, h)
        val c = Canvas(bmp)
        val reach = key.reach.toFloat()
        val r = RectF(reach, reach, w - reach, h - reach)
        val path = roundPath(r, key.radius.toFloat(), key.corners)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val d = key.depth.toFloat()
        val bl = max(0.5f, key.blur.toFloat())
        val light = highlight(key.base)
        val dark = shadow(key.base)
        when (key.look) {
            Look.RAISED -> {
                p.color = key.fill
                p.setShadowLayer(bl, d, d, dark)
                c.drawPath(path, p)
                if (key.glow) {
                    p.setShadowLayer(bl, -d, -d, light)
                    c.drawPath(path, p)
                }
                p.clearShadowLayer()
                c.drawPath(path, p)
            }
            Look.INSET, Look.INSET_ACCENT, Look.TRACK_ON -> {
                p.color = if (key.look == Look.INSET) well(key.base) else key.fill
                c.drawPath(path, p)
                c.withClip(path) {
                    // Un marco alrededor de la forma, afuera del recorte: sólo su sombra cae adentro.
                    val ring = Path(path)
                    val out = RectF(r)
                    out.inset(-(d + bl * 2 + 4f), -(d + bl * 2 + 4f))
                    ring.addRect(out, Path.Direction.CW)
                    ring.fillType = Path.FillType.EVEN_ODD
                    p.color = dark
                    p.setShadowLayer(bl, d, d, dark)
                    drawPath(ring, p)
                    p.color = light
                    p.setShadowLayer(bl, -d, -d, light)
                    drawPath(ring, p)
                }
            }
            Look.FILL -> {
                p.color = key.fill
                c.drawPath(path, p)
            }
            Look.NONE -> Unit
        }
        bmp.prepareToDraw()
        CACHE.put(key, bmp)
        return bmp
    }

    companion object {
        const val TOP_LEFT = 1
        const val TOP_RIGHT = 2
        const val BOTTOM_RIGHT = 4
        const val BOTTOM_LEFT = 8
        const val ALL_CORNERS = 15
        const val FLUSH_LEFT = 1
        const val FLUSH_TOP = 2
        const val FLUSH_RIGHT = 4
        const val FLUSH_BOTTOM = 8

        /** Los dibujos de sombras, compartidos: en KB, hasta 12 MB. */
        private val CACHE = object : LruCache<Key, Bitmap>(12 * 1024) {
            override fun sizeOf(key: Key, value: Bitmap) = max(1, value.allocationByteCount / 1024)
        }

        private val RECT = ThreadLocal.withInitial { RectF() }

        private fun ceilPx(v: Float) = kotlin.math.ceil(v).toInt()

        fun roundPath(r: RectF, radius: Float, corners: Int): Path {
            fun rr(flag: Int) = if (corners and flag != 0) radius else 0f
            val tl = rr(TOP_LEFT)
            val tr = rr(TOP_RIGHT)
            val br = rr(BOTTOM_RIGHT)
            val bl = rr(BOTTOM_LEFT)
            return Path().apply { addRoundRect(r, floatArrayOf(tl, tl, tr, tr, br, br, bl, bl), Path.Direction.CW) }
        }

        /** Si el color es claro (como el gris azulado de siempre) o oscuro (el modo oscuro, una barra negra). */
        fun isLight(c: Int) = com.octavio.tinta.model.Colors.luminance(c) > 0.35

        /** El brillo de arriba a la izquierda. */
        fun highlight(base: Int): Int =
            if (isLight(base)) withAlpha(mix(base, 0xFFFFFFFF.toInt(), 0.8f), 0xF0) else withAlpha(mix(base, 0xFFFFFFFF.toInt(), 0.09f), 0xFF)

        /** La sombra de abajo a la derecha: azulada sobre lo claro, casi negra sobre lo oscuro. */
        fun shadow(base: Int): Int =
            if (isLight(base)) withAlpha(mix(base, 0xFF1B2A44.toInt(), 0.36f), 0xD8) else withAlpha(mix(base, 0xFF000000.toInt(), 0.55f), 0xF0)

        /** El fondo de lo hundido: apenas más oscuro que lo de alrededor. */
        fun well(base: Int): Int =
            if (isLight(base)) mix(base, 0xFF1B2A44.toInt(), 0.03f) else mix(base, 0xFF000000.toInt(), 0.14f)

        fun mix(a: Int, b: Int, t: Float): Int {
            fun ch(shift: Int) = (((a shr shift) and 0xFF) * (1 - t) + ((b shr shift) and 0xFF) * t).roundToInt().coerceIn(0, 255)
            return (a and 0xFF000000.toInt()) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }

        private fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)
    }
}

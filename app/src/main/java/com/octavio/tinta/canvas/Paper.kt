package com.octavio.tinta.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LightingColorFilter
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.graphics.withClip
import com.octavio.tinta.model.Background
import com.octavio.tinta.model.PageLayout
import com.octavio.tinta.model.PageSize
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Fondo del papel. Se usa igual en pantalla, en las baldosas, en las miniaturas y en el PDF; cada
 * hilo tiene su instancia. En pantalla, con mucho alejamiento se saltean líneas y textos que no se
 * verían; `vector` (el PDF, que se mira con zoom) los dibuja siempre.
 */
class Paper(vector: Boolean = false, color: Int? = null) {
    /** Color de la hoja (en modo claro): el de la nota, o el de siempre. */
    var color: Int = color ?: COLOR

    /** Cuánto de los mínimos en píxeles se exige: en el PDF, casi nada. */
    private val detail = if (vector) 0.2f else 1f

    private val linePaint = Paint()
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val fill = Paint()
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val designPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val designRect = RectF()
    private var lightFilter: LightingColorFilter? = null
    private var lightFilterColor = 0
    private var lines = FloatArray(256)
    private var count = 0

    /**
     * El diseño propio de la nota ([Background.CUSTOM]), decodificado sin GPU (también se dibuja en
     * bitmaps). Null: las hojas con ese fondo quedan lisas.
     */
    var design: Bitmap? = null

    /**
     * Pinta el fondo en el rectángulo de pantalla (0, 0, width, height) para una vista donde
     * pantalla = mundo · scale + (tx, ty). Con mucho alejamiento se saltean líneas para que la
     * cuadrícula no se vuelva una mancha. Con hojas, alrededor va el escritorio y el dibujo del
     * fondo empieza en la esquina de cada hoja; `pageCount` es cuántas hay.
     */
    fun draw(
        canvas: Canvas,
        background: Background,
        scale: Float,
        tx: Float,
        ty: Float,
        width: Float,
        height: Float,
        dark: Boolean = false,
        strong: Boolean = false,
        pages: PageLayout = PageLayout(),
        pageCount: Int = 1,
    ) {
        // `strong`: líneas más marcadas, para las muestras chicas del selector de fondo.
        contrast = if (strong) 2 else 1
        if (!pages.paged) {
            canvas.drawColor(if (dark) DARK else color)
            pattern(canvas, background, scale, tx, ty, width, height, dark, frameFor(background, pages))
            return
        }
        canvas.drawColor(if (dark) DARK_DESK else DESK)
        val worldLeft = -tx / scale
        val worldTop = -ty / scale
        val worldRight = (width - tx) / scale
        val worldBottom = (height - ty) / scale
        val first = pages.pageAt(if (pages.horizontal) worldLeft else worldTop).coerceAtLeast(0)
        val last = pages.pageAt(if (pages.horizontal) worldRight else worldBottom).coerceAtMost(pageCount - 1)
        if (first > last) return
        val shadow = max(1f, scale * 1.5f)
        for (k in first..last) {
            val l = pages.pageLeft(k) * scale + tx
            val t = pages.pageTop(k) * scale + ty
            val r = l + pages.width * scale
            val b = t + pages.height * scale
            if (r < 0f || l > width || b < 0f || t > height) continue
            fill.color = if (dark) 0x66000000 else 0x22000000
            canvas.drawRect(l + shadow * 0.5f, t + shadow, r + shadow * 0.5f, b + shadow, fill)
            fill.color = if (dark) DARK else color
            canvas.drawRect(l, t, r, b, fill)
            val save = canvas.save()
            canvas.clipRect(max(l, 0f), max(t, 0f), min(r, width), min(b, height))
            // El dibujo empieza en la esquina de esta hoja. Cada una puede tener su fondo.
            val sheet = pages.paperOf(k, background)
            pattern(canvas, sheet, scale, l, t, width, height, dark, pages.copy(left = 0f, top = 0f, horizontal = false))
            canvas.restoreToCount(save)
        }
    }

    /** Los fondos que se arman sobre la hoja necesitan hojas: en una nota infinita se repite una A4 hacia abajo. */
    private fun frameFor(background: Background, pages: PageLayout) =
        if (background.perSheet && !pages.paged) VIRTUAL_PAGE else pages

    /** Las hojas de `frame` que se ven: con hojas, la única (la de este dibujo); en una nota infinita, cada A4. */
    private fun sheetsIn(v: Area, frame: PageLayout): IntRange =
        if (frame === VIRTUAL_PAGE) frame.pageAt(v.top)..frame.pageAt(v.bottom) else 0..0

    private fun pattern(
        canvas: Canvas,
        background: Background,
        scale: Float,
        tx: Float,
        ty: Float,
        width: Float,
        height: Float,
        dark: Boolean,
        frame: PageLayout,
    ) {
        val ink = if (dark) DARK_LINE else LINE
        val lineWidth = (scale / 2f).coerceIn(1f, 2f)
        linePaint.strokeWidth = lineWidth
        linePaint.color = ink or alpha(0x40)
        val v = Area(scale, tx, ty, width, height)
        when (background) {
            Background.BLANK -> Unit
            Background.GRID_SMALL -> grid(canvas, v, STEP / 2, both = true)
            Background.GRID -> grid(canvas, v, STEP, both = true)
            Background.GRID_LARGE -> grid(canvas, v, STEP * 2, both = true)
            Background.GRAPH -> {
                val minor = STEP / 5 // 1 mm
                if (minor * scale >= 6f * detail) {
                    linePaint.color = ink or alpha(0x1C)
                    grid(canvas, v, minor, both = true)
                }
                linePaint.color = ink or alpha(0x50)
                grid(canvas, v, STEP, both = true)
            }
            Background.LINES -> grid(canvas, v, STEP, both = false)
            Background.LINES_WIDE -> grid(canvas, v, STEP * 1.5f, both = false)
            Background.DOTS_SMALL -> dots(canvas, v, STEP / 2, lineWidth * 2f, ink)
            Background.DOTS -> dots(canvas, v, STEP, lineWidth * 2.5f, ink)
            Background.ISOMETRIC -> {
                var d = STEP * SQRT3 / 2
                while (d * scale < 10f * detail) d *= 2
                for (angle in floatArrayOf(0f, 60f, 120f)) family(v, angle, d)
                flush(canvas)
            }
            Background.HEX -> hexagons(canvas, v)
            Background.MUSIC -> staves(canvas, v)
            Background.ERRORS -> errors(canvas, v, frame, ink, lineWidth)
            Background.LINES_MARGIN -> {
                grid(canvas, v, STEP, both = false)
                margin(canvas, v, lineWidth, dark)
            }
            Background.HANDWRITING -> handwriting(canvas, v, ink)
            Background.COLUMNS -> columns(canvas, v, frame, ink, lineWidth)
            Background.TODO -> checklist(canvas, v, ink, lineWidth)
            Background.CORNELL -> cornell(canvas, v, frame, ink, lineWidth)
            Background.WEEK -> week(canvas, v, frame, ink, lineWidth)
            Background.AXES -> {
                linePaint.color = ink or alpha(0x30)
                grid(canvas, v, STEP, both = true)
                axes(canvas, v, frame, ink, lineWidth)
            }
            Background.POLAR -> polar(canvas, v, frame, ink, lineWidth, dark)
            Background.SEMILOG -> logPaper(canvas, v, ink, xLog = false)
            Background.LOGLOG -> logPaper(canvas, v, ink, xLog = true)
            Background.CUSTOM -> design(canvas, v, frame, dark)
        }
    }

    /** La línea roja del margen, a [MARGIN_X] del borde izquierdo. */
    private fun margin(canvas: Canvas, v: Area, lineWidth: Float, dark: Boolean) {
        val x = MARGIN_X * v.scale + v.tx
        if (x < -lineWidth || x > v.width + lineWidth) return
        linePaint.color = (if (dark) DARK_RED else RED) or alpha(0x90)
        linePaint.strokeWidth = lineWidth
        add(x, 0f, x, v.height)
        flush(canvas)
    }

    /**
     * Caligrafía: grupos de cuatro renglones (ascendentes, mitad a rayas, base y descendentes) con
     * la banda de las minúsculas apenas sombreada. Muy de lejos quedan sólo las bases.
     */
    private fun handwriting(canvas: Canvas, v: Area, ink: Int) {
        val s = v.scale
        val u = HW_UNIT
        val first = floor(v.top / HW_PERIOD).toInt() - 1
        val last = ceil(v.bottom / HW_PERIOD).toInt()
        fun y(wy: Float) = wy * s + v.ty
        if (u * s < 3f * detail) {
            var every = 1
            while (HW_PERIOD * every * s < 8f * detail) every *= 2
            for (n in first..last) if (n % every == 0) add(0f, y(n * HW_PERIOD + 3 * u), v.width, y(n * HW_PERIOD + 3 * u))
            linePaint.color = ink or alpha(0x50)
            flush(canvas)
            return
        }
        fill.color = ink or alpha(0x0A)
        for (n in first..last) canvas.drawRect(0f, y(n * HW_PERIOD + 2 * u), v.width, y(n * HW_PERIOD + 3 * u), fill)
        for (n in first..last) {
            add(0f, y(n * HW_PERIOD + u), v.width, y(n * HW_PERIOD + u))
            add(0f, y(n * HW_PERIOD + 4 * u), v.width, y(n * HW_PERIOD + 4 * u))
        }
        linePaint.color = ink or alpha(0x2C)
        flush(canvas)
        // La mitad, a rayas fijas en el mundo (así no saltan de una baldosa a otra).
        val dash = HW_DASH * s
        for (n in first..last) {
            val wy = y(n * HW_PERIOD + 2 * u)
            if (dash < 3f) {
                add(0f, wy, v.width, wy)
                continue
            }
            var x = floor(-v.tx / (2 * dash)) * 2 * dash + v.tx
            while (x <= v.width) {
                add(x, wy, x + dash, wy)
                x += 2 * dash
            }
        }
        linePaint.color = ink or alpha(0x40)
        flush(canvas)
        for (n in first..last) add(0f, y(n * HW_PERIOD + 3 * u), v.width, y(n * HW_PERIOD + 3 * u))
        linePaint.color = ink or alpha(0x60)
        flush(canvas)
    }

    /** Rayado con una división vertical a la mitad de la hoja (en una nota infinita, cada media A4). */
    private fun columns(canvas: Canvas, v: Area, frame: PageLayout, ink: Int, lineWidth: Float) {
        grid(canvas, v, STEP, both = false)
        val col = frame.width / 2
        val range = if (frame === VIRTUAL_PAGE) floor(v.left / col).toInt()..ceil(v.right / col).toInt() else 1..1
        for (k in range) {
            val x = k * col * v.scale + v.tx
            add(x, 0f, x, v.height)
        }
        linePaint.color = ink or alpha(0x70)
        linePaint.strokeWidth = lineWidth * 1.5f
        flush(canvas)
        linePaint.strokeWidth = lineWidth
    }

    /** Renglones anchos con una casilla para tildar al principio de cada uno. */
    private fun checklist(canvas: Canvas, v: Area, ink: Int, lineWidth: Float) {
        val s = v.scale
        if (TODO_ROW * s < 8f * detail) {
            grid(canvas, v, TODO_ROW, both = false)
            return
        }
        val first = floor(v.top / TODO_ROW).toInt()
        val last = ceil(v.bottom / TODO_ROW).toInt() + 1
        for (n in first..last) add(0f, n * TODO_ROW * s + v.ty, v.width, n * TODO_ROW * s + v.ty)
        flush(canvas)
        val box = TODO_BOX * s
        val left = TODO_BOX_X * s + v.tx
        if (box < 4f || left > v.width || left + box < 0f) return
        ringPaint.color = ink or alpha(0x80)
        ringPaint.strokeWidth = lineWidth
        val r = 3f * s
        for (n in first..last) {
            // Centrada en el renglón que termina en la línea n.
            val bottom = (n * TODO_ROW - (TODO_ROW - TODO_BOX) / 2) * s + v.ty
            canvas.drawRoundRect(left, bottom - box, left + box, bottom, r, r, ringPaint)
        }
    }

    /**
     * Método Cornell: arriba el tema y la fecha; a la izquierda una columna para preguntas y
     * palabras clave; a la derecha las notas; abajo, el resumen. Todo con renglones.
     */
    private fun cornell(canvas: Canvas, v: Area, frame: PageLayout, ink: Int, lineWidth: Float) {
        val s = v.scale
        val w = frame.width
        val h = frame.height
        val head = CORNELL_HEAD
        val cue = (w * 0.3f / STEP).roundToInt() * STEP
        val summary = head + floor((h * 0.78f - head) / STEP) * STEP
        val showText = 9f * s >= 5f * detail
        for (k in sheetsIn(v, frame)) {
            val oy = frame.pageTop(k)
            fun x(wx: Float) = wx * s + v.tx
            fun y(wy: Float) = (oy + wy) * s + v.ty
            if (STEP * s >= 4f) {
                var ry = head + STEP
                while (ry < h - STEP / 2) {
                    if (ry != summary) add(x(0f), y(ry), x(w), y(ry))
                    ry += STEP
                }
                linePaint.color = ink or alpha(0x38)
                flush(canvas)
            }
            add(x(0f), y(head), x(w), y(head))
            add(x(cue), y(head), x(cue), y(summary))
            add(x(0f), y(summary), x(w), y(summary))
            if (showText) {
                add(x(64f), y(44f), x(w * 0.62f), y(44f))
                add(x(w * 0.66f + 52f), y(44f), x(w - 24f), y(44f))
            }
            linePaint.color = ink or alpha(0x70)
            linePaint.strokeWidth = lineWidth * 1.5f
            flush(canvas)
            linePaint.strokeWidth = lineWidth
            if (!showText) continue
            textPaint.color = ink or alpha(0xA0)
            textPaint.textSize = 13f * s
            canvas.drawText("Tema:", x(24f), y(40f), textPaint)
            canvas.drawText("Fecha:", x(w * 0.66f), y(40f), textPaint)
            textPaint.textSize = 11f * s
            canvas.drawText("Preguntas y palabras clave", x(12f), y(head + 21f), textPaint)
            canvas.drawText("Notas", x(cue + 12f), y(head + 21f), textPaint)
            canvas.drawText("Resumen", x(12f), y(summary + 21f), textPaint)
        }
    }

    /** Planificador de una semana: un recuadro por día y uno para notas (2 × 4, o 4 × 2 si la hoja es apaisada). */
    private fun week(canvas: Canvas, v: Area, frame: PageLayout, ink: Int, lineWidth: Float) {
        val s = v.scale
        val w = frame.width
        val h = frame.height
        val m = WEEK_MARGIN
        val top = m + WEEK_TITLE
        val cols = if (w > h) 4 else 2
        val rows = WEEK_DAYS.size / cols
        val cw = (w - 2 * m) / cols
        val rh = (h - m - top) / rows
        val showText = 9f * s >= 5f * detail
        for (k in sheetsIn(v, frame)) {
            val oy = frame.pageTop(k)
            fun x(wx: Float) = wx * s + v.tx
            fun y(wy: Float) = (oy + wy) * s + v.ty
            if (STEP * s >= 4f) {
                for (r in 0 until rows) {
                    var ry = top + r * rh + WEEK_HEAD + STEP
                    while (ry < top + (r + 1) * rh - 6f) {
                        add(x(m), y(ry), x(w - m), y(ry))
                        ry += STEP
                    }
                }
                linePaint.color = ink or alpha(0x30)
                flush(canvas)
            }
            for (r in 0 until rows) add(x(m), y(top + r * rh + WEEK_HEAD), x(w - m), y(top + r * rh + WEEK_HEAD))
            if (showText) add(x(m + 118f), y(m + 30f), x(w * 0.6f), y(m + 30f))
            linePaint.color = ink or alpha(0x50)
            flush(canvas)
            for (r in 0..rows) add(x(m), y(top + r * rh), x(w - m), y(top + r * rh))
            for (c in 0..cols) add(x(m + c * cw), y(top), x(m + c * cw), y(top + rows * rh))
            linePaint.color = ink or alpha(0x70)
            linePaint.strokeWidth = lineWidth * 1.5f
            flush(canvas)
            linePaint.strokeWidth = lineWidth
            if (!showText) continue
            textPaint.color = ink or alpha(0xA0)
            textPaint.textSize = 20f * s
            textPaint.isFakeBoldText = true
            canvas.drawText("Semana del", x(m), y(m + 26f), textPaint)
            textPaint.textSize = 13f * s
            for ((i, day) in WEEK_DAYS.withIndex()) {
                canvas.drawText(day, x(m + (i % cols) * cw + 10f), y(top + (i / cols) * rh + 21f), textPaint)
            }
            textPaint.isFakeBoldText = false
        }
    }

    /** El centro de la hoja sobre la cuadrícula: los ejes y los polares pasan por líneas de la cuadrícula. */
    private fun snap(value: Float) = (value / STEP).roundToInt() * STEP

    /** Ejes x e y por el centro de la hoja, con marcas en cada cuadrado y flechas. */
    private fun axes(canvas: Canvas, v: Area, frame: PageLayout, ink: Int, lineWidth: Float) {
        val s = v.scale
        val w = frame.width
        val h = frame.height
        val cx = snap(w / 2)
        val pad = AXIS_PAD
        val showText = 9f * s >= 5f * detail
        for (k in sheetsIn(v, frame)) {
            val oy = frame.pageTop(k)
            val cy = snap(oy + h / 2)
            fun x(wx: Float) = wx * s + v.tx
            fun y(wy: Float) = wy * s + v.ty
            val left = pad
            val right = w - pad
            val top = oy + pad
            val bottom = oy + h - pad
            add(x(left), y(cy), x(right), y(cy))
            add(x(cx), y(top), x(cx), y(bottom))
            if (STEP * s >= 6f) {
                val t = AXIS_TICK
                var tx = cx - floor((cx - left) / STEP) * STEP
                while (tx <= right - STEP / 2) {
                    if (tx != cx) add(x(tx), y(cy - t), x(tx), y(cy + t))
                    tx += STEP
                }
                var ty = cy - floor((cy - top - STEP / 2) / STEP) * STEP
                while (ty <= bottom) {
                    if (ty != cy) add(x(cx - t), y(ty), x(cx + t), y(ty))
                    ty += STEP
                }
            }
            val a = AXIS_ARROW
            add(x(right), y(cy), x(right - a), y(cy - a * 0.6f))
            add(x(right), y(cy), x(right - a), y(cy + a * 0.6f))
            add(x(cx), y(top), x(cx - a * 0.6f), y(top + a))
            add(x(cx), y(top), x(cx + a * 0.6f), y(top + a))
            linePaint.color = ink or alpha(0xA0)
            linePaint.strokeWidth = lineWidth * 1.5f
            linePaint.strokeCap = Paint.Cap.ROUND
            flush(canvas)
            linePaint.strokeCap = Paint.Cap.BUTT
            linePaint.strokeWidth = lineWidth
            if (!showText) continue
            textPaint.color = ink or alpha(0xB0)
            textPaint.textSize = 15f * s
            canvas.drawText("x", x(right - 10f), y(cy + 22f), textPaint)
            canvas.drawText("y", x(cx + 12f), y(top + 12f), textPaint)
            textPaint.textSize = 11f * s
            canvas.drawText("0", x(cx - 12f), y(cy + 16f), textPaint)
        }
    }

    /** Papel polar: círculos cada cuadrado alrededor del centro de la hoja y rayos cada 15°. */
    private fun polar(canvas: Canvas, v: Area, frame: PageLayout, ink: Int, lineWidth: Float, dark: Boolean) {
        val s = v.scale
        val w = frame.width
        val h = frame.height
        val cx = snap(w / 2)
        var ring = STEP
        while (ring * s < 8f * detail) ring *= 2
        val showText = 9f * s >= 5f * detail
        for (k in sheetsIn(v, frame)) {
            val oy = frame.pageTop(k)
            val cy = snap(oy + h / 2)
            val px = cx * s + v.tx
            val py = cy * s + v.ty
            canvas.withClip(v.tx, oy * s + v.ty, w * s + v.tx, (oy + h) * s + v.ty) {
                val reach = hypot(max(cx, w - cx), max(cy - oy, oy + h - cy))
                ringPaint.strokeWidth = lineWidth
                var n = 1
                while (n * ring <= reach) {
                    val strong = ((n * ring) / STEP).roundToInt() % 5 == 0
                    ringPaint.color = ink or alpha(if (strong) 0x60 else 0x30)
                    canvas.drawCircle(px, py, n * ring * s, ringPaint)
                    n++
                }
                for (deg in 0 until 360 step 15) {
                    if (deg % 90 == 0) continue
                    val from = if (deg % 30 == 0) 0f else 2 * STEP
                    val rad = Math.toRadians(deg.toDouble())
                    val c = cos(rad).toFloat()
                    val sn = -sin(rad).toFloat()
                    add(px + c * from * s, py + sn * from * s, px + c * reach * s, py + sn * reach * s)
                }
                linePaint.color = ink or alpha(0x38)
                flush(canvas)
                add(px - reach * s, py, px + reach * s, py)
                add(px, py - reach * s, px, py + reach * s)
                linePaint.color = ink or alpha(0x80)
                flush(canvas)
                if (showText) {
                    // Los ángulos sobre el círculo más grande que entra entero, con un poco de papel debajo.
                    val r = (floor((min(w / 2, h / 2) - 28f) / ring) * ring) * s
                    textPaint.textSize = 11f * s
                    textPaint.textAlign = Paint.Align.CENTER
                    textPaint.color = ink or alpha(0xB0)
                    fill.color = if (dark) DARK else color
                    for (deg in 0 until 360 step 30) {
                        val rad = Math.toRadians(deg.toDouble())
                        val lx = px + cos(rad).toFloat() * r
                        val ly = py - sin(rad).toFloat() * r
                        val label = "$deg°"
                        val half = textPaint.measureText(label) / 2 + 2f * s
                        canvas.drawRect(lx - half, ly - 8f * s, lx + half, ly + 8f * s, fill)
                        canvas.drawText(label, lx, ly + 4f * s, textPaint)
                    }
                    textPaint.textAlign = Paint.Align.LEFT
                }
            }
        }
    }

    /**
     * Papel logarítmico: décadas de [DECADE] dp en el eje y (de abajo hacia arriba) y, con `xLog`,
     * también en x (de izquierda a derecha); si no, x lineal cada cuadrado. Las décadas, más marcadas.
     */
    private fun logPaper(canvas: Canvas, v: Area, ink: Int, xLog: Boolean) {
        val s = v.scale
        val dec = DECADE
        val subs = when {
            dec * s * LOG_MIN_GAP >= 3f * detail -> LOG_ALL
            dec * s * 0.2f >= 6f * detail -> LOG_FEW
            else -> IntArray(0)
        }
        val j0 = floor(v.top / dec).toInt()
        val j1 = floor(v.bottom / dec).toInt()
        for (j in j0..j1) for (n in subs) {
            val y = ((j + 1) * dec - dec * log10(n.toFloat())) * s + v.ty
            add(0f, y, v.width, y)
        }
        val i0 = floor(v.left / dec).toInt()
        val i1 = floor(v.right / dec).toInt()
        if (xLog) {
            for (i in i0..i1) for (n in subs) {
                val x = (i * dec + dec * log10(n.toFloat())) * s + v.tx
                add(x, 0f, x, v.height)
            }
        } else {
            var step = STEP
            while (step * s < 12f * detail) step *= 2
            val px = step * s
            var x = ceil(-v.tx / px) * px + v.tx
            while (x <= v.width) {
                add(x, 0f, x, v.height)
                x += px
            }
        }
        linePaint.color = ink or alpha(0x30)
        flush(canvas)
        for (j in j0..j1 + 1) {
            val y = j * dec * s + v.ty
            add(0f, y, v.width, y)
        }
        if (xLog) {
            for (i in i0..i1 + 1) {
                val x = i * dec * s + v.tx
                add(x, 0f, x, v.height)
            }
        }
        linePaint.color = ink or alpha(0x70)
        flush(canvas)
    }

    /**
     * El diseño propio, entero dentro de cada hoja y centrado. Se tiñe del color de la hoja (el
     * blanco de la imagen pasa a ser el papel); en modo oscuro se invierte, para no encandilar.
     */
    private fun design(canvas: Canvas, v: Area, frame: PageLayout, dark: Boolean) {
        val bitmap = design?.takeUnless { it.isRecycled } ?: return
        val s = v.scale
        val w = frame.width
        val h = frame.height
        val fit = min(w / bitmap.width, h / bitmap.height)
        val dw = bitmap.width * fit
        val dh = bitmap.height * fit
        designPaint.colorFilter = if (dark) DARK_DESIGN else lightFilter()
        for (k in sheetsIn(v, frame)) {
            val left = (w - dw) / 2
            val top = frame.pageTop(k) + (h - dh) / 2
            designRect.set(left * s + v.tx, top * s + v.ty, (left + dw) * s + v.tx, (top + dh) * s + v.ty)
            canvas.drawBitmap(bitmap, null, designRect, designPaint)
        }
    }

    private fun lightFilter(): LightingColorFilter {
        val f = lightFilter
        if (f != null && lightFilterColor == color) return f
        lightFilterColor = color
        return LightingColorFilter(color and 0xFFFFFF, 0).also { lightFilter = it }
    }

    private var contrast = 1

    private fun alpha(a: Int) = (a * contrast).coerceAtMost(0xFF) shl 24

    private class Area(val scale: Float, val tx: Float, val ty: Float, val width: Float, val height: Float) {
        val left get() = -tx / scale
        val top get() = -ty / scale
        val right get() = (width - tx) / scale
        val bottom get() = (height - ty) / scale
    }

    /** Líneas cada `worldStep` dp: horizontales y, con `both`, también verticales. */
    private fun grid(canvas: Canvas, v: Area, worldStep: Float, both: Boolean) {
        var step = worldStep
        while (step * v.scale < 12f * detail) step *= 2
        val px = step * v.scale
        if (both) {
            var x = ceil(-v.tx / px) * px + v.tx
            while (x <= v.width) {
                add(x, 0f, x, v.height)
                x += px
            }
        }
        var y = ceil(-v.ty / px) * px + v.ty
        while (y <= v.height) {
            add(0f, y, v.width, y)
            y += px
        }
        flush(canvas)
    }

    private fun dots(canvas: Canvas, v: Area, worldStep: Float, size: Float, ink: Int) {
        var step = worldStep
        while (step * v.scale < 12f * detail) step *= 2
        val px = step * v.scale
        dotPaint.strokeWidth = size
        dotPaint.color = ink or alpha(0x80)
        val x0 = floor(-v.tx / px) * px + v.tx
        var y = ceil(-v.ty / px) * px + v.ty
        while (y <= v.height) {
            var x = x0
            while (x <= v.width) {
                add(x, y, 0f, 0f)
                x += px
            }
            y += px
        }
        // drawPoints toma pares (x, y): se reacomoda lo acumulado como puntos.
        var n = 0
        for (i in 0 until count step 4) {
            lines[n++] = lines[i]
            lines[n++] = lines[i + 1]
        }
        canvas.drawPoints(lines, 0, n, dotPaint)
        count = 0
    }

    /**
     * Una familia de rectas paralelas con dirección `angle` (grados) separadas `spacing` dp, que
     * pasa por el origen del mundo. Se calcula en pantalla: cada recta es n·p = k·D + n·t.
     */
    private fun family(v: Area, angle: Float, spacing: Float) {
        val rad = Math.toRadians(angle.toDouble())
        val nx = -sin(rad).toFloat()
        val ny = cos(rad).toFloat()
        val d = spacing * v.scale
        val o = nx * v.tx + ny * v.ty
        var lo = Float.POSITIVE_INFINITY
        var hi = Float.NEGATIVE_INFINITY
        for (cx in floatArrayOf(0f, v.width)) for (cy in floatArrayOf(0f, v.height)) {
            val p = nx * cx + ny * cy
            lo = min(lo, p)
            hi = max(hi, p)
        }
        val half = hypot(v.width, v.height)
        val mx = v.width / 2
        val my = v.height / 2
        val ux = -ny
        val uy = nx
        var k = ceil((lo - o) / d)
        while (k * d + o <= hi) {
            val c = k * d + o
            val off = c - (nx * mx + ny * my)
            val px = mx + nx * off
            val py = my + ny * off
            add(px - ux * half, py - uy * half, px + ux * half, py + uy * half)
            k++
        }
    }

    /** Hexágonos con un lado plano arriba; de cada celda se dibujan tres lados, los otros son de las vecinas. */
    private fun hexagons(canvas: Canvas, v: Area) {
        var a = STEP * 0.6f
        while (a * v.scale < 24f * detail) a *= 2
        val h = SQRT3 * a
        val colW = 1.5f * a
        val i0 = floor(v.left / colW).toInt() - 1
        val i1 = ceil(v.right / colW).toInt() + 1
        val j0 = floor(v.top / h).toInt() - 1
        val j1 = ceil(v.bottom / h).toInt() + 1
        val s = v.scale
        for (i in i0..i1) {
            val cx = i * colW
            val shift = if (i % 2 != 0) h / 2 else 0f
            for (j in j0..j1) {
                val cy = j * h + shift
                // Vértices: arriba a la derecha, arriba a la izquierda, izquierda, abajo a la izquierda.
                val x1 = (cx + a / 2) * s + v.tx
                val x2 = (cx - a / 2) * s + v.tx
                val x3 = (cx - a) * s + v.tx
                val yTop = (cy - h / 2) * s + v.ty
                val yMid = cy * s + v.ty
                val yBottom = (cy + h / 2) * s + v.ty
                add(x1, yTop, x2, yTop)
                add(x2, yTop, x3, yMid)
                add(x3, yMid, x2, yBottom)
            }
        }
        flush(canvas)
    }

    /** Pentagramas: cinco líneas cada [STAFF_GAP] dp y un pentagrama cada [STAFF_PERIOD] dp. */
    private fun staves(canvas: Canvas, v: Area) {
        if (STAFF_GAP * v.scale < 3f * detail) return
        val first = floor(v.top / STAFF_PERIOD).toInt()
        val last = ceil(v.bottom / STAFF_PERIOD).toInt()
        for (n in first..last) {
            for (line in 0 until 5) {
                val y = (n * STAFF_PERIOD + STAFF_MARGIN + line * STAFF_GAP) * v.scale + v.ty
                if (y in 0f..v.height) add(0f, y, v.width, y)
            }
        }
        flush(canvas)
    }

    /**
     * Hoja de errores: título, y una tabla con columnas para el ejercicio, el error, la corrección y
     * qué repasar. Cada fila tiene renglones finos y entre filas va una línea más marcada. Se dibuja
     * en cada hoja de `frame` (con el origen en su esquina).
     */
    private fun errors(canvas: Canvas, v: Area, frame: PageLayout, ink: Int, lineWidth: Float) {
        val s = v.scale
        val w = frame.width
        val h = frame.height
        val m = ERR_MARGIN
        val tableTop = m + ERR_TITLE
        val headerBottom = tableTop + ERR_HEADER
        val rows = ((h - m - headerBottom) / ERR_RULE).toInt()
        val tableBottom = headerBottom + rows * ERR_RULE
        // Con hojas de verdad se llama una vez por hoja; en una nota infinita, se repite.
        val repeat = frame === VIRTUAL_PAGE
        val first = if (repeat) frame.pageAt(v.top) else 0
        val last = if (repeat) frame.pageAt(v.bottom) else 0
        val showText = 9f * s >= 5f * detail
        val strong = ink or alpha(0x70)
        val faint = ink or alpha(0x30)
        for (k in first..last) {
            val oy = frame.pageTop(k)
            fun x(wx: Float) = wx * s + v.tx
            fun y(wy: Float) = (oy + wy) * s + v.ty
            // Encabezado de la tabla, apenas sombreado.
            fill.color = ink or alpha(0x14)
            canvas.drawRect(x(m), y(tableTop), x(w - m), y(headerBottom), fill)
            // Renglones.
            if (ERR_RULE * s >= 4f) {
                for (r in 1 until rows) {
                    if (r % ERR_RULES_PER_ROW == 0) continue
                    add(x(m), y(headerBottom + r * ERR_RULE), x(w - m), y(headerBottom + r * ERR_RULE))
                }
                linePaint.color = faint
                linePaint.strokeWidth = lineWidth
                flush(canvas)
            }
            // Separaciones entre filas, columnas y borde.
            for (r in 0..rows step ERR_RULES_PER_ROW) {
                add(x(m), y(headerBottom + r * ERR_RULE), x(w - m), y(headerBottom + r * ERR_RULE))
            }
            add(x(m), y(tableTop), x(w - m), y(tableTop))
            add(x(m), y(tableBottom), x(w - m), y(tableBottom))
            var cx = m
            for (c in 0..ERR_COLUMNS.size) {
                add(x(cx), y(tableTop), x(cx), y(tableBottom))
                if (c < ERR_COLUMNS.size) cx += (w - 2 * m) * ERR_COLUMNS[c].second
            }
            linePaint.color = strong
            linePaint.strokeWidth = lineWidth * 1.5f
            flush(canvas)
            linePaint.strokeWidth = lineWidth
            if (!showText) continue
            textPaint.color = ink or alpha(0xA0)
            textPaint.textSize = 22f * s
            textPaint.isFakeBoldText = true
            canvas.drawText("Hoja de errores", x(m), y(m + 26f), textPaint)
            textPaint.isFakeBoldText = false
            textPaint.textSize = 13f * s
            val dateX = w - m - 190f
            canvas.drawText("Tema:", x(dateX - 330f), y(m + 26f), textPaint)
            canvas.drawText("Fecha:", x(dateX), y(m + 26f), textPaint)
            add(x(dateX - 330f + 42f), y(m + 30f), x(dateX - 16f), y(m + 30f))
            add(x(dateX + 46f), y(m + 30f), x(w - m), y(m + 30f))
            linePaint.color = faint
            flush(canvas)
            textPaint.isFakeBoldText = true
            cx = m
            for ((label, f) in ERR_COLUMNS) {
                canvas.drawText(label, x(cx + 8f), y(tableTop + ERR_HEADER * 0.66f), textPaint)
                cx += (w - 2 * m) * f
            }
            textPaint.isFakeBoldText = false
        }
    }

    private fun add(x0: Float, y0: Float, x1: Float, y1: Float) {
        if (count + 4 > lines.size) lines = lines.copyOf(lines.size * 2)
        lines[count++] = x0
        lines[count++] = y0
        lines[count++] = x1
        lines[count++] = y1
    }

    private fun flush(canvas: Canvas) {
        if (count > 0) canvas.drawLines(lines, 0, count, linePaint)
        count = 0
    }

    companion object {
        const val COLOR = 0xFFFDFBF7.toInt()
        const val DARK = 0xFF1E1F22.toInt()

        /** Alrededor de las hojas. */
        const val DESK = 0xFFD9D6CF.toInt()
        const val DARK_DESK = 0xFF111214.toInt()
        private const val LINE = 0x607590
        private const val DARK_LINE = 0xA8B8D0
        private const val RED = 0xD9534F
        private const val DARK_RED = 0xE88A86

        /** Separación de la cuadrícula en dp del mundo (unos 5 mm en la P12). */
        const val STEP = 32f

        private const val STAFF_GAP = 10f
        private const val STAFF_MARGIN = 30f
        private const val STAFF_PERIOD = 110f
        private val SQRT3 = sqrt(3f)

        private val VIRTUAL_PAGE = PageLayout(PageSize.A4)

        /** Una A4 en dp del mundo: el tamaño de hoja de los fondos por hoja en una nota infinita. */
        val SHEET_WIDTH get() = VIRTUAL_PAGE.width
        val SHEET_HEIGHT get() = VIRTUAL_PAGE.height

        /** Rayado con margen: la línea roja, a unos 15 mm del borde. */
        private const val MARGIN_X = STEP * 3

        // Caligrafía: renglones cada HW_UNIT y un grupo cada HW_PERIOD.
        private const val HW_UNIT = 16f
        private const val HW_PERIOD = HW_UNIT * 5
        private const val HW_DASH = 6f

        // Lista de tareas.
        private const val TODO_ROW = 48f
        private const val TODO_BOX = 20f
        private const val TODO_BOX_X = 20f

        private const val CORNELL_HEAD = STEP * 3

        private const val WEEK_MARGIN = 40f
        private const val WEEK_TITLE = 52f
        private const val WEEK_HEAD = 30f
        private val WEEK_DAYS = listOf("Lunes", "Martes", "Miércoles", "Jueves", "Viernes", "Sábado", "Domingo", "Notas")

        private const val AXIS_PAD = 24f
        private const val AXIS_TICK = 4f
        private const val AXIS_ARROW = 10f

        /** Una década del papel logarítmico (unos 3 cm). */
        private const val DECADE = STEP * 6

        /** La separación más chica de una década, entre 9 y 10, como parte de la década. */
        private val LOG_MIN_GAP = log10(10f / 9f)
        private val LOG_ALL = intArrayOf(2, 3, 4, 5, 6, 7, 8, 9)
        private val LOG_FEW = intArrayOf(2, 5)

        // Hoja de errores, en dp del mundo dentro de la hoja.
        private const val ERR_MARGIN = 48f
        private const val ERR_TITLE = 52f
        private const val ERR_HEADER = 34f
        private const val ERR_RULE = 36f
        private const val ERR_RULES_PER_ROW = 4
        private val ERR_COLUMNS = listOf(
            "Ejercicio" to 0.13f,
            "Mi error" to 0.29f,
            "Corrección" to 0.29f,
            "Por qué / qué repasar" to 0.29f,
        )

        /**
         * Modo oscuro: se invierte la luz del diseño sin cambiarle el tono (c' = c − 2·luma + 1) y
         * se lleva a la gama de la hoja oscura: el blanco queda del gris de la hoja, el negro claro y
         * un azul sigue azul.
         */
        private val DARK_DESIGN = ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    *darkRow(0, 0x1E, 0xD0),
                    *darkRow(1, 0x1F, 0xD6),
                    *darkRow(2, 0x22, 0xE0),
                    0f, 0f, 0f, 1f, 0f,
                ),
            ),
        )

        /** Una fila de [DARK_DESIGN] para el canal `c`: del blanco a `dark`, del negro a `light`. */
        private fun darkRow(c: Int, dark: Int, light: Int): FloatArray {
            val k = (light - dark) / 255f
            val luma = floatArrayOf(0.299f, 0.587f, 0.114f)
            return FloatArray(5) { i ->
                when {
                    i < 3 -> k * ((if (i == c) 1f else 0f) - 2f * luma[i])
                    i == 3 -> 0f
                    else -> light.toFloat()
                }
            }
        }
    }
}

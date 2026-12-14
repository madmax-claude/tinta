package com.octavio.tinta.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import androidx.core.graphics.withClip
import com.octavio.tinta.R
import com.octavio.tinta.dp
import com.octavio.tinta.model.Appearance
import com.octavio.tinta.model.Pen
import com.octavio.tinta.model.Tool

/**
 * Botón de un lápiz de la barra, dibujado como un lápiz entero, de costado a la barra: cuerpo claro con
 * volumen, una banda del color de la tinta y la punta de la herramienta (pluma fina, marcador
 * redondo o resaltador en bisel, éste con su transparencia). El elegido sube un poco. Si traza
 * rectas o a rayas, la raya va sobre el cuerpo con su patrón. En una barra vertical apunta hacia la
 * derecha.
 */
class PenButton(context: Context, private val dark: Boolean) : View(context) {
    var pen: Pen? = null
        set(value) {
            field = value
            contentDescription = value?.let { buildString {
                append(it.tool.label)
                if (it.straight) append(", línea recta")
            } }
            // El patrón de rayas se arma acá, no al dibujar. Con punta redonda, el trazo crece medio ancho a cada lado.
            val sw = bar.strokeWidth
            dashEffect = value?.dash?.lengths(sw)?.let { l ->
                android.graphics.DashPathEffect(FloatArray(l.size) { i -> if (i % 2 == 0) (l[i] - sw).coerceAtLeast(0.01f) else l[i] + sw }, 0f)
            }
            invalidate()
        }

    private var dashEffect: android.graphics.PathEffect? = null

    /** Color de la raya de línea recta: el de los íconos de la barra (se mantiene por compatibilidad). */
    var indicator = context.getColor(R.color.ink)
        set(value) {
            field = value
            invalidate()
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dp(1f)
        color = 0x382B3A55
    }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeWidth = context.dp(2f)
    }
    private val path = Path()
    private val rect = RectF()

    /** El volumen del cuerpo, armado al cambiar de tamaño (no al dibujar). */
    private var body: android.graphics.Shader? = null

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val across = (if (w > h) h else w) / 2f
        val half = BODY_DP / 2f * resources.displayMetrics.density
        body = android.graphics.LinearGradient(across - half, 0f, across + half, 0f, BODY_LIGHT, BODY_SHADE, android.graphics.Shader.TileMode.CLAMP)
    }

    /** Cuánto sube el elegido, animado. */
    private var lift = 0f
    private var liftAnim: android.animation.ValueAnimator? = null

    override fun setSelected(selected: Boolean) {
        val was = isSelected
        super.setSelected(selected)
        if (was == selected && liftAnim == null) {
            lift = if (selected) 1f else 0f
            return
        }
        liftAnim?.cancel()
        liftAnim = android.animation.ValueAnimator.ofFloat(lift, if (selected) 1f else 0f).apply {
            duration = 160
            addUpdateListener {
                lift = it.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    liftAnim = null
                }
            })
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val p = pen ?: return
        canvas.withClip(0f, 0f, width.toFloat(), height.toFloat()) { drawPen(this, p) }
    }

    private fun drawPen(canvas: Canvas, p: Pen) {
        val d = resources.displayMetrics.density
        // Se dibuja siempre apuntando hacia arriba en un espacio de w × h.
        val sideways = width > height
        val w: Float
        val h: Float
        if (sideways) {
            canvas.translate(width.toFloat(), 0f)
            canvas.rotate(90f)
            w = height.toFloat()
            h = width.toFloat()
        } else {
            w = width.toFloat()
            h = height.toFloat()
        }
        val cx = w / 2f
        val ink = if (p.tool == Tool.HIGHLIGHTER) {
            val a = (p.opacity.coerceIn(5, 100) * 255 / 100).coerceIn(1, 255)
            (p.color and 0x00FFFFFF) or (a shl 24)
        } else {
            Appearance.ink(p.color, p.tool, dark)
        }
        val solidInk = ink or 0xFF000000.toInt()
        val bw = BODY_DP * d
        val tipY = 4f * d + (1f - lift) * 7f * d
        val nib = when (p.tool) {
            Tool.PEN -> 11f * d
            Tool.MARKER -> 8f * d
            Tool.HIGHLIGHTER -> 8f * d
        }
        val top = tipY + nib
        val left = cx - bw / 2f
        val right = cx + bw / 2f
        // El lápiz entero dentro de la barra: termina antes del borde, con la punta de atrás redonda.
        val bottom = h - 5f * d

        // Cuerpo: un cilindro claro (más oscuro hacia la derecha).
        fill.shader = body
        rect.set(left, top, right, bottom)
        canvas.drawRoundRect(rect, 2.5f * d, 2.5f * d, fill)
        canvas.drawRoundRect(rect, 2.5f * d, 2.5f * d, outline)

        // Punta.
        path.reset()
        when (p.tool) {
            Tool.PEN -> {
                // Cono que se afina; la punta, del color de la tinta.
                path.moveTo(left + 0.5f * d, top)
                path.cubicTo(left + 2f * d, top - nib * 0.45f, cx - 1.6f * d, tipY + 2.5f * d, cx, tipY)
                path.cubicTo(cx + 1.6f * d, tipY + 2.5f * d, right - 2f * d, top - nib * 0.45f, right - 0.5f * d, top)
                path.close()
                canvas.drawPath(path, fill)
                fill.shader = null
                canvas.drawPath(path, outline)
                fill.color = solidInk
                canvas.withClip(cx - bw, tipY - d, cx + bw, tipY + 4.5f * d) {
                    drawPath(path, fill)
                    drawPath(path, outline)
                }
            }
            Tool.MARKER -> {
                // Punta redonda y gruesa, toda del color.
                fill.shader = null
                fill.color = solidInk
                path.moveTo(left + 1.5f * d, top)
                path.lineTo(cx - 3.5f * d, tipY + 3.5f * d)
                path.quadTo(cx, tipY - 0.5f * d, cx + 3.5f * d, tipY + 3.5f * d)
                path.lineTo(right - 1.5f * d, top)
                path.close()
                canvas.drawPath(path, fill)
                canvas.drawPath(path, outline)
            }
            Tool.HIGHLIGHTER -> {
                // Bisel ancho, con la transparencia del resaltador.
                fill.shader = null
                fill.color = ink
                path.moveTo(left + 0.5f * d, top)
                path.lineTo(left + 1.5f * d, tipY + 3f * d)
                path.lineTo(right - 1.5f * d, tipY)
                path.lineTo(right - 0.5f * d, top)
                path.close()
                canvas.drawPath(path, fill)
                canvas.drawPath(path, outline)
            }
        }

        // Banda del color en el cuerpo.
        fill.shader = null
        fill.color = solidInk
        rect.set(left + 0.5f * d, top + 3f * d, right - 0.5f * d, top + 7.5f * d)
        canvas.drawRect(rect, fill)
        // Con borde: la tinta blanca (la negra en modo oscuro) también se ve sobre el cuerpo claro.
        canvas.drawRect(rect, outline)

        // Raya de línea recta o con su patrón, sobre el cuerpo.
        if (p.straight || p.dash != com.octavio.tinta.model.Dash.SOLID) {
            bar.color = 0xCC2B3A55.toInt()
            val y = top + 13f * d
            val half = 4.5f * d
            val sw = bar.strokeWidth
            bar.pathEffect = dashEffect
            canvas.drawLine(cx - half, y, cx + half, y, bar)
        }
    }

    companion object {
        private const val BODY_DP = 15f
        private const val BODY_LIGHT = 0xFFFBFCFE.toInt()
        private const val BODY_SHADE = 0xFFD5DCE6.toInt()

        fun iconFor(tool: Tool) = when (tool) {
            Tool.PEN -> R.drawable.ic_pen
            Tool.MARKER -> R.drawable.ic_marker
            Tool.HIGHLIGHTER -> R.drawable.ic_highlighter
        }
    }
}

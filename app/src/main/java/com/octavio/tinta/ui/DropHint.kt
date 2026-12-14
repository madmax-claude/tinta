package com.octavio.tinta.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import androidx.core.view.isGone
import com.octavio.tinta.R
import com.octavio.tinta.dp

/**
 * Lo que se ve mientras se lleva una pestaña fuera de la barra: dónde quedaría la nota al soltarla
 * (resaltado si el dedo ya está ahí), qué pasa al soltar, y el nombre de la nota bajo el dedo.
 * Todo llega en coordenadas de pantalla, así las dos mitades lo dibujan igual y se ve continuo.
 */
class DropHint(context: Context) : View(context) {
    private var zone: Rect? = null
    private var hot = false
    private var label: String? = null
    private var title: String? = null
    private var fingerX = 0f
    private var fingerY = 0f
    private val at = IntArray(2)
    private val box = RectF()
    private val chipBox = RectF()

    private val accent = context.getColor(R.color.accent)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dp(2.5f)
    }
    private val dashes = DashPathEffect(floatArrayOf(context.dp(10f), context.dp(8f)), 0f)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val pill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG)

    /** La letra de la interfaz. */
    var face: Typeface? = null

    init {
        isGone = true
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** `zone` null: no hay dónde soltarla (`label` dice por qué). */
    fun show(zone: Rect?, hot: Boolean, label: String?, title: String?, rawX: Float, rawY: Float) {
        this.zone = zone
        this.hot = hot
        this.label = label
        this.title = title
        fingerX = rawX
        fingerY = rawY
        isGone = false
        invalidate()
    }

    fun hide() {
        if (isGone) return
        zone = null
        label = null
        title = null
        isGone = true
    }

    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(at)
        val ox = at[0].toFloat()
        val oy = at[1].toFloat()
        val d = context.dp(1f)
        text.typeface = face
        zone?.let { z ->
            box.set(z.left - ox, z.top - oy, z.right - ox, z.bottom - oy)
            box.inset(10 * d, 10 * d)
            fill.color = accent
            fill.alpha = if (hot) 64 else 22
            canvas.drawRoundRect(box, 20 * d, 20 * d, fill)
            edge.color = accent
            edge.alpha = if (hot) 235 else 120
            edge.pathEffect = if (hot) null else dashes
            canvas.drawRoundRect(box, 20 * d, 20 * d, edge)
        }
        // Qué pasa al soltar: en el medio de la zona, o junto al dedo si no hay zona.
        label?.let { l ->
            text.textSize = sp(17f)
            val w = text.measureText(l) + 36 * d
            val h = 46 * d
            val cx: Float
            val cy: Float
            if (zone != null) {
                cx = box.centerX()
                // Si el dedo pasa por el medio, el cartel va abajo del dedo: si no, la nota lo tapa.
                val fy = fingerY - oy
                val near = kotlin.math.abs(fy - box.centerY()) < 90 * d && fingerX - ox in box.left..box.right
                cy = if (near) (fy + 64 * d).coerceAtMost(box.bottom - h) else box.centerY()
            } else {
                cx = fingerX - ox
                cy = fingerY - oy + 64 * d
            }
            chipBox.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
            pill.color = if (zone == null || hot) accent else 0xFF3C4043.toInt()
            pill.alpha = if (zone == null || hot) 245 else 200
            canvas.drawRoundRect(chipBox, h / 2, h / 2, pill)
            text.color = 0xFFFFFFFF.toInt()
            canvas.drawText(l, cx, cy - (text.ascent() + text.descent()) / 2, text)
        }
        // La nota que se lleva, bajo el dedo (un poco arriba, para que el dedo no la tape).
        title?.takeIf { it.isNotEmpty() }?.let { t ->
            text.textSize = sp(15f)
            val shown = if (t.length > 40) t.take(39) + "…" else t
            val w = text.measureText(shown) + 32 * d
            val h = 40 * d
            val cx = fingerX - ox
            val cy = fingerY - oy - 46 * d
            chipBox.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
            shadow.color = 0x40000000
            canvas.drawRoundRect(chipBox.left, chipBox.top + 3 * d, chipBox.right, chipBox.bottom + 3 * d, 12 * d, 12 * d, shadow)
            pill.color = context.getColor(R.color.toolbar)
            pill.alpha = 255
            canvas.drawRoundRect(chipBox, 12 * d, 12 * d, pill)
            edge.color = accent
            edge.alpha = 255
            edge.pathEffect = null
            canvas.drawRoundRect(chipBox, 12 * d, 12 * d, edge)
            text.color = context.getColor(R.color.ink)
            canvas.drawText(shown, cx, cy - (text.ascent() + text.descent()) / 2, text)
        }
    }
}

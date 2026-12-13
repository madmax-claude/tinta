package com.octavio.tinta.canvas

import android.graphics.PointF
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import com.octavio.tinta.model.Cut
import com.octavio.tinta.model.Dash
import com.octavio.tinta.model.InkStroke
import com.octavio.tinta.model.Shapes
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import com.octavio.tinta.canvas.NoteCanvasView.Companion.ERASER_HOLD_MS
import com.octavio.tinta.canvas.NoteCanvasView.Companion.HOLD_SLOP
import com.octavio.tinta.canvas.NoteCanvasView.Companion.LINE_STEP
import com.octavio.tinta.canvas.NoteCanvasView.Mode
import com.octavio.tinta.canvas.NoteCanvasView.Companion.NONE
import com.octavio.tinta.canvas.NoteCanvasView.Companion.SHAPE_HOLD_MS
import com.octavio.tinta.canvas.NoteCanvasView.Companion.SHAPE_POINT_MS
import com.octavio.tinta.canvas.NoteCanvasView.Companion.SNAP_DEGREES

// Lápiz quieto (borrador o figura), línea recta, escribir sólo en la hoja y borrador.
// Funciones de NoteCanvasView: el estado sigue en la clase.

internal fun NoteCanvasView.startHold(e: MotionEvent, i: Int) {
    trace.clear()
    pressureSum = 0f
    pressureCount = 0
    penMoved = false
    holdX = e.getX(i)
    holdY = e.getY(i)
    penX = holdX
    penY = holdY
    addTrace(holdX, holdY, e.getPressure(i))
    removeCallbacks(hold)
    eraserFromX = holdX
    eraserFromY = holdY
    removeCallbacks(eraserHold)
    if (holdToErase) postDelayed(eraserHold, ERASER_HOLD_MS)
}

internal fun NoteCanvasView.trackHold(e: MotionEvent, i: Int) {
    for (h in 0 until e.historySize) {
        sample(e.getHistoricalX(i, h), e.getHistoricalY(i, h), e.getHistoricalPressure(i, h))
    }
    sample(e.getX(i), e.getY(i), e.getPressure(i))
}

internal fun NoteCanvasView.sample(sx: Float, sy: Float, pressure: Float) {
    penX = sx
    penY = sy
    if (shape == null) addTrace(sx, sy, pressure)
    // Apenas sale del punto donde se apoyó, está escribiendo: este trazo no pasa al borrador.
    if (penMoved || hypot(sx - eraserFromX, sy - eraserFromY) > HOLD_SLOP * density) removeCallbacks(eraserHold)
    if (hypot(sx - holdX, sy - holdY) <= HOLD_SLOP * density) return
    // Se movió: el reloj de la figura vuelve a empezar desde acá. El del borrador, no.
    holdX = sx
    holdY = sy
    if (!penMoved && selection != null && mode == Mode.PEN) {
        selection = null
        listener?.onSelectionChanged()
    }
    penMoved = true
    removeCallbacks(eraserHold)
    removeCallbacks(hold)
    if (holdForShapes && shape == null && penStroke != null) postDelayed(hold, SHAPE_HOLD_MS)
}

internal fun NoteCanvasView.addTrace(sx: Float, sy: Float, pressure: Float) {
    trace.add(inX(sx), inY(sy))
    if (penInPanel) panelMaxX = max(panelMaxX, inX(sx))
    pressureSum += pressure
    pressureCount++
}

internal fun NoteCanvasView.onHold() {
    if (penPointer == NONE || erasing || mode != Mode.PEN) return
    if (!penMoved) return
    if (!holdForShapes || shape != null) return
    val strokeId = penStroke ?: return
    val found = Shapes.recognize(trace.toArray(), density / inScale) ?: return
    shapePen = strokePens.remove(strokeId) ?: pen
    activeWet().cancelStroke(strokeId)
    penStroke = null
    shape = found
    shapeFromX = inX(penX)
    shapeFromY = inY(penY)
    shapePreview = shapeStroke(found)
    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    dry.invalidate()
}

/** El trazo de una figura, con el lápiz con que se dibujó y la presión media del trazo. */
internal fun NoteCanvasView.shapeStroke(s: Shapes.Shape): InkStroke? {
    val p = shapePen ?: pen
    val step = (3f * density / inScale).coerceIn(0.5f, LINE_STEP)
    val pts = s.sample(step)
    if (pts.size < 4) return null
    val pressure = if (pressureCount > 0) (pressureSum / pressureCount).coerceIn(0.15f, 1f) else 0.5f
    val batch = MutableStrokeInputBatch()
    for (k in 0 until pts.size / 2) {
        // Puntos espaciados en el tiempo: así Ink no suaviza las esquinas.
        batch.add(InputToolType.STYLUS, pts[2 * k], pts[2 * k + 1], k * SHAPE_POINT_MS, pressure = pressure)
    }
    return runCatching { InkStroke(p.tool, Stroke(p.tool.brush(p.color, p.size, epsilon(), p.sensitivity, p.opacity), batch), p.sensitivity) }.getOrNull()
}

internal fun NoteCanvasView.commitShape() {
    val s = shapePreview
    val dash = (shapePen ?: pen).dash
    shape = null
    shapePreview = null
    shapePen = null
    if (s != null) addFresh(styled(s, dash)) else dry.invalidate()
    if (penStroke == null) endWritingClip()
}

/**
 * Trazo recto de `start` a (x, y) con el lápiz elegido. Si casi es horizontal o vertical, se
 * endereza: así se resalta un renglón sin que se tuerza.
 */
internal fun NoteCanvasView.straightLine(start: PointF, x: Float, y: Float): InkStroke? {
    var ex = x
    var ey = y
    val dx = ex - start.x
    val dy = ey - start.y
    val length = hypot(dx, dy)
    if (length < 1f) return null
    val angle = Math.toDegrees(atan2(abs(dy), abs(dx)).toDouble())
    if (angle < SNAP_DEGREES) ey = start.y
    if (angle > 90 - SNAP_DEGREES) ex = start.x
    val batch = MutableStrokeInputBatch()
    val n = (length / LINE_STEP).toInt().coerceAtLeast(1)
    for (k in 0..n) {
        val f = k.toFloat() / n
        batch.add(InputToolType.STYLUS, start.x + (ex - start.x) * f, start.y + (ey - start.y) * f, k * 8L, pressure = 0.5f)
    }
    return InkStroke(pen.tool, Stroke(pen.tool.brush(pen.color, pen.size, epsilon(), pen.sensitivity, pen.opacity), batch), pen.sensitivity)
}

internal fun NoteCanvasView.commitLine() {
    val line = linePreview
    lineStart = null
    linePreview = null
    if (line != null) addFresh(styled(line, pen.dash)) else dry.invalidate()
    endWritingClip()
}

internal fun NoteCanvasView.pageRect(k: Int): RectF {
    val l = pages.pageLeft(k)
    val t = pages.pageTop(k)
    return RectF(l, t, l + pages.width, t + pages.height)
}

internal fun NoteCanvasView.pageForWriting(x: Float, y: Float) = pageRect(pages.pageOf(x, y).coerceIn(0, (pageCount - 1).coerceAtLeast(0)))

internal fun NoteCanvasView.startWritingClip(worldX: Float, worldY: Float) {
    if (!pages.paged) {
        endWritingClip()
        return
    }
    val r = pageForWriting(worldX, worldY)
    writingClip = r
    // El trazo en curso lo dibuja la capa de Ink, en la pantalla (o en el panel de la lupa).
    val clip = android.graphics.Rect(
        floor(r.left * inScale + inTx).toInt(), floor(r.top * inScale + inTy).toInt(),
        ceil(r.right * inScale + inTx).toInt(), ceil(r.bottom * inScale + inTy).toInt(),
    )
    wetUnder.clipBounds = clip
    wetPen.clipBounds = android.graphics.Rect(clip)
}

internal fun NoteCanvasView.endWritingClip() {
    writingClip = null
    wetUnder.clipBounds = null
    wetPen.clipBounds = null
}

/** Lo que queda del trazo dentro de la hoja donde empezó (ver [writingClip]). */
internal fun NoteCanvasView.clipToPage(s: InkStroke): List<InkStroke> {
    val stroke = s.stroke ?: return listOf(s)
    val inputs = stroke.inputs
    if (inputs.size == 0) return listOf(s)
    val p = StrokeInput()
    inputs.populate(0, p)
    val page = pageForWriting(p.x, p.y)
    // La tinta entera adentro: queda como está (casi siempre).
    if (s.left >= page.left && s.right <= page.right && s.top >= page.top && s.bottom <= page.bottom) return listOf(s)
    // Medio grosor adentro del borde, para que la tinta no se asome fuera de la hoja.
    val pad = (s.size / 2).coerceAtMost(min(page.width(), page.height()) / 4)
    val points = ArrayList<Cut.Point>(inputs.size)
    for (k in 0 until inputs.size) {
        inputs.populate(k, p)
        points.add(Cut.Point(p.x, p.y, p.elapsedTimeMillis.toFloat(), p.pressure, p.tiltRadians, p.orientationRadians))
    }
    val parts = Cut.inside(points, page.left + pad, page.top + pad, page.right - pad, page.bottom - pad, (s.size / 2).coerceAtLeast(0.5f))
        ?: return listOf(s)
    return rebuild(s, stroke, parts)
}

/**
 * Un trazo de un lápiz a rayas o de puntos: se parte en los tramos con tinta (cada uno es un
 * trazo). Mientras se escribe se ve continuo; al levantar el lápiz queda con su patrón.
 */
internal fun NoteCanvasView.styled(s: InkStroke, dash: Dash): List<InkStroke> {
    val lengths = dash.lengths(s.size) ?: return listOf(s)
    val stroke = s.stroke ?: return listOf(s)
    val inputs = stroke.inputs
    if (inputs.size < 2) return listOf(s)
    val p = StrokeInput()
    val points = ArrayList<Cut.Point>(inputs.size)
    for (k in 0 until inputs.size) {
        inputs.populate(k, p)
        points.add(Cut.Point(p.x, p.y, p.elapsedTimeMillis.toFloat(), p.pressure, p.tiltRadians, p.orientationRadians))
    }
    val pieces = rebuild(s, stroke, Dash.split(points, lengths))
    if (pieces.isEmpty()) return listOf(s)
    val g = InkStroke.newGroup()
    for (piece in pieces) piece.group = g
    return pieces
}

/** Arma un trazo por cada parte (puntos de [Cut]) con el pincel del original. */
internal fun NoteCanvasView.rebuild(s: InkStroke, stroke: Stroke, parts: List<List<Cut.Point>>): List<InkStroke> {
    val inputs = stroke.inputs
    val type = inputs.getToolType()
    val unit = if (inputs.hasStrokeUnitLength()) inputs.getStrokeUnitLengthCm() else StrokeInput.NO_STROKE_UNIT_LENGTH
    return parts.mapNotNull { part ->
        runCatching {
            val batch = MutableStrokeInputBatch()
            val t0 = part[0].t
            for (q in part) batch.add(type, q.x, q.y, (q.t - t0).toLong().coerceAtLeast(0L), unit, q.pressure, q.tilt, q.orientation)
            InkStroke(s.tool, Stroke(stroke.brush, batch), s.sensitivity, s.group)
        }.getOrNull()
    }
}

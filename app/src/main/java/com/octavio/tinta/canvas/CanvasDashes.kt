package com.octavio.tinta.canvas

import android.graphics.PointF
import android.view.MotionEvent
import androidx.ink.geometry.AffineTransform
import androidx.ink.geometry.Intersection.intersects
import androidx.ink.strokes.StrokeInput
import com.octavio.tinta.model.Cut
import com.octavio.tinta.model.Dash
import com.octavio.tinta.model.History
import com.octavio.tinta.model.InkStroke
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import com.octavio.tinta.canvas.NoteCanvasView.Companion.CURSOR_SLOP_PX

// Líneas a rayas y de puntos que quedan partidas al borrar.
// Funciones de NoteCanvasView: el estado sigue en la clase.

/**
 * Cambia el número de línea de algunos trazos (un paso de deshacer): `changes` son los trazos
 * y su número nuevo. Null si no hay nada que cambiar.
 */
internal fun NoteCanvasView.regroup(changes: List<Pair<InkStroke, Long>>): History.Edit? {
    if (changes.isEmpty()) return null
    val old = changes.map { it.first to it.first.group }
    for ((st, g) in changes) st.group = g
    return History.Change({ for ((st, g) in old) st.group = g }, { for ((st, g) in changes) st.group = g })
}

/**
 * Las líneas `groups` que quedaron con un hueco más grande que el de su patrón (cortadas por el
 * borrador, o separadas al insertar una hoja) se parten: cada tramo seguido es una línea. Las
 * rayas están en la lista en el orden en que se dibujaron.
 */
internal fun NoteCanvasView.splitBrokenLines(groups: Set<Long>): History.Edit? {
    val changes = ArrayList<Pair<InkStroke, Long>>()
    for (g in groups) {
        val members = strokes.filter { it.group == g }
        if (members.size < 2) continue
        var current = g
        var last = members[0].points()
        for (k in 1 until members.size) {
            val st = members[k]
            val pts = st.points()
            if (last.size >= 2 && pts.size >= 2) {
                val gap = hypot(pts[0] - last[last.size - 2], pts[1] - last[last.size - 1])
                if (gap > maxDashGap(st.size)) current = InkStroke.newGroup()
            }
            if (current != g) changes.add(st to current)
            last = pts
        }
    }
    return regroup(changes)
}

/** El hueco más grande que puede haber entre dos rayas seguidas de una línea de grosor `size`. */
internal fun NoteCanvasView.maxDashGap(size: Float) = Dash.entries.maxOf { d -> d.lengths(size)?.filterIndexed { i, _ -> i % 2 == 1 }?.maxOrNull() ?: 0f } * 1.6f + 1f

/**
 * Al mover una parte de una línea a rayas (el lazo agarró algunas rayas), la parte movida pasa
 * a ser otra línea: borrarla no tiene que borrar lo que quedó en su lugar.
 */
internal fun NoteCanvasView.separateMoved(moved: List<InkStroke>): History.Edit? {
    val groups = moved.mapNotNullTo(HashSet()) { it.group.takeIf { g -> g != 0L } }
    if (groups.isEmpty()) return null
    val movedSet = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<InkStroke, Boolean>()).apply { addAll(moved) }
    val stayed = strokes.filter { it.group in groups && it !in movedSet }.mapTo(HashSet()) { it.group }
    if (stayed.isEmpty()) return null
    val renamed = HashMap<Long, Long>()
    return regroup(moved.filter { it.group in stayed }.map { it to renamed.getOrPut(it.group) { InkStroke.newGroup() } })
}

internal fun NoteCanvasView.startErase(sx: Float, sy: Float) {
    // Lo elegido con el lazo podría borrarse (una raya de su misma línea, por ejemplo): se suelta.
    if (selection != null) clearSelection()
    mergeFresh() // el borrador trabaja sobre la lista entera, ya en las tandas
    erasing = true
    erased.clear()
    cutEdits.clear()
    eraseX = inX(sx)
    eraseY = inY(sy)
    setCursor(sx, sy)
    eraseTo(eraseX, eraseY)
}

/**
 * Un punto del borrador (el apoyo de la punta). Un arrastre usa [eraseMove]: junta las muestras
 * y borra una sola vez. El radio está en dp de pantalla, así que borra lo mismo a cualquier zoom.
 */
internal fun NoteCanvasView.eraseTo(x: Float, y: Float) {
    eraseXs[0] = x
    eraseYs[0] = y
    eraseAlong(1)
}

/**
 * ACTION_MOVE del borrador. El recorrido es la posición anterior, después cada muestra histórica
 * (de la más vieja a la más nueva) y al final la actual. Se barre la lista de trazos una vez y,
 * si algo cambió, `strokesChanged` corre una sola vez.
 */
internal fun NoteCanvasView.eraseMove(e: MotionEvent, pointerIndex: Int) {
    val n = e.historySize + 1
    if (eraseXs.size < n) {
        var cap = eraseXs.size.coerceAtLeast(1)
        while (cap < n) cap *= 2
        eraseXs = FloatArray(cap)
        eraseYs = FloatArray(cap)
    }
    for (h in 0 until n - 1) {
        eraseXs[h] = inX(e.getHistoricalX(pointerIndex, h))
        eraseYs[h] = inY(e.getHistoricalY(pointerIndex, h))
    }
    eraseXs[n - 1] = inX(e.getX(pointerIndex))
    eraseYs[n - 1] = inY(e.getY(pointerIndex))
    eraseAlong(n)
}

/**
 * Borra a lo largo de [eraseXs]/[eraseYs] (n puntos), partiendo de [eraseX]/[eraseY]. Lo que se
 * ve es lo mismo que ir muestra por muestra: cada tramo se prueba con la caja del punto y el
 * segmento que llega hasta él, y la goma parcial corta en ese orden. Los pedazos de un corte
 * quedan en el mismo lugar o más arriba, así que este barrido hacia atrás no se saltea trazos.
 */
internal fun NoteCanvasView.eraseAlong(n: Int) {
    if (n <= 0) return
    val r = eraserRadius * density / inScale
    var left = eraseX
    var right = eraseX
    var top = eraseY
    var bottom = eraseY
    for (k in 0 until n) {
        val x = eraseXs[k]
        val y = eraseYs[k]
        if (x < left) left = x
        if (x > right) right = x
        if (y < top) top = y
        if (y > bottom) bottom = y
    }
    left -= r
    right += r
    top -= r
    bottom += r
    var changed = false
    var groups: HashSet<Long>? = null
    for (i in strokes.indices.reversed()) {
        val s = strokes[i]
        if (!s.intersects(left, top, right, bottom)) continue
        if (s.stroke == null) continue // sin malla todavía: no está a la vista
        if (partialErase) {
            if (erasePartial(i, n, r)) changed = true
        } else if (eraserHits(s, n, r)) {
            strokes.removeAt(i)
            erased.add(i to s)
            if (s.group != 0L) (groups ?: HashSet<Long>().also { groups = it }).add(s.group)
            changed = true
        }
    }
    // Una raya de una línea a rayas o de puntos: se va la línea entera.
    groups?.let { g ->
        for (j in strokes.indices.reversed()) {
            val s = strokes[j]
            if (s.group != 0L && s.group in g) {
                strokes.removeAt(j)
                erased.add(j to s)
            }
        }
    }
    eraseX = eraseXs[n - 1]
    eraseY = eraseYs[n - 1]
    if (changed) dry.strokesChanged()
}

/** Si algún tramo del recorrido toca la malla de [s]. */
internal fun NoteCanvasView.eraserHits(s: InkStroke, n: Int, r: Float): Boolean {
    var ax = eraseX
    var ay = eraseY
    for (k in 0 until n) {
        val bx = eraseXs[k]
        val by = eraseYs[k]
        if (eraserTouches(s, ax, ay, bx, by, r)) return true
        ax = bx
        ay = by
    }
    return false
}

/**
 * Goma parcial sobre el trazo que está en [index] y sobre los pedazos que lo van reemplazando.
 * Cada muestra se aplica en orden, como antes, pero sin volver a recorrer el resto de la nota
 * ni reconstruir las tandas hasta el final del evento.
 */
internal fun NoteCanvasView.erasePartial(index: Int, n: Int, r: Float): Boolean {
    var start = index
    var end = index
    var px = eraseX
    var py = eraseY
    var changed = false
    for (k in 0 until n) {
        val x = eraseXs[k]
        val y = eraseYs[k]
        var j = end
        while (j >= start) {
            val s = strokes[j]
            val pieces = if (eraserTouches(s, px, py, x, y, r)) cut(s, px, py, x, y, r) else null
            if (pieces == null) {
                j--
                continue
            }
            // Se cambia el trazo por los pedazos que quedan afuera de la goma.
            if (s.group != 0L) cutGroups.add(s.group)
            strokes.removeAt(j)
            cutEdits.add(History.Remove(strokes, listOf(j to s)))
            if (pieces.isNotEmpty()) {
                strokes.addAll(j, pieces)
                cutEdits.add(History.Insert(strokes, j, pieces))
                end += pieces.size - 1
            } else {
                end -= 1
            }
            changed = true
            // Los pedazos nuevos son de esta misma muestra: no se vuelven a cortar con ella.
            j--
        }
        px = x
        py = y
    }
    return changed
}

/**
 * La goma, de (ax, ay) a (bx, by), toca la malla. La caja es la del punto de llegada; el
 * segmento cubre el tramo desde el punto anterior. Sin movimiento no hay segmento, igual que
 * antes.
 */
internal fun NoteCanvasView.eraserTouches(s: InkStroke, ax: Float, ay: Float, bx: Float, by: Float, r: Float): Boolean {
    val left = min(ax, bx) - r
    val top = min(ay, by) - r
    val right = max(ax, bx) + r
    val bottom = max(ay, by) + r
    if (!s.intersects(left, top, right, bottom)) return false
    val shape = s.stroke?.shape ?: return false
    eraseCenter.x = bx
    eraseCenter.y = by
    eraseBox.populateFromCenterAndDimensions(eraseCenter, 2 * r, 2 * r)
    if (eraseBox.intersects(shape, AffineTransform.IDENTITY)) return true
    if (abs(bx - ax) + abs(by - ay) > 0f) {
        eraseSegment.start.x = ax
        eraseSegment.start.y = ay
        eraseSegment.end.x = bx
        eraseSegment.end.y = by
        if (eraseSegment.intersects(shape, AffineTransform.IDENTITY)) return true
    }
    return false
}

/**
 * Los pedazos de `s` que quedan fuera de la goma (que pasó de (ax, ay) a (bx, by) con radio
 * `r`), con la misma pluma; null si la goma no llega a tocar ningún punto del trazo.
 */
internal fun NoteCanvasView.cut(s: InkStroke, ax: Float, ay: Float, bx: Float, by: Float, r: Float): List<InkStroke>? {
    val stroke = s.stroke ?: return null
    val inputs = stroke.inputs
    val p = StrokeInput()
    val points = ArrayList<Cut.Point>(inputs.size)
    for (k in 0 until inputs.size) {
        inputs.populate(k, p)
        points.add(Cut.Point(p.x, p.y, p.elapsedTimeMillis.toFloat(), p.pressure, p.tiltRadians, p.orientationRadians))
    }
    // La goma "llega" hasta el borde de la tinta, no sólo hasta el centro de la línea.
    val reach = r + s.size * 0.5f
    val step = (min(r, s.size) / 2f).coerceAtLeast(0.3f)
    val parts = Cut.outside(points, ax, ay, bx, by, reach, step) ?: return null
    return rebuild(s, stroke, parts)
}

internal fun NoteCanvasView.endErase() {
    erasing = false
    if (erased.isNotEmpty()) listener?.onStrokesErased(ArrayList(erased))
    erased.clear()
    // Una línea a rayas cortada por la mitad queda en dos líneas.
    if (cutGroups.isNotEmpty()) splitBrokenLines(cutGroups)?.let(cutEdits::add)
    cutGroups.clear()
    if (cutEdits.isNotEmpty()) listener?.onEdited(History.Group(ArrayList(cutEdits)))
    cutEdits.clear()
    setCursor(hover?.takeIf { wantsEraserNow() }) // si el lápiz sigue cerca, sigue el cursor
}

internal fun NoteCanvasView.setCursor(p: PointF?) {
    if (p == null) setCursor(Float.NaN, Float.NaN) else setCursor(p.x, p.y)
}

/**
 * Mueve o esconde el círculo del borrador. No reserva un punto por evento. Si el círculo ya
 * estaba y no se movió más de [CURSOR_SLOP_PX], no se redibuja: un hover quieto no tiene que
 * volver a armar baldosas ni la foto de la tinta. Sólo se invalida la capa del círculo.
 */
internal fun NoteCanvasView.setCursor(x: Float, y: Float) {
    val show = !x.isNaN()
    val had = cursor != null
    if (!show && !had) return
    val radius = eraserRadius
    if (show && had && radius == cursorRadius && hypot(x - cursorPoint.x, y - cursorPoint.y) <= CURSOR_SLOP_PX) return
    if (show) {
        cursorPoint.set(x, y)
        cursor = cursorPoint
        cursorRadius = radius
    } else {
        cursor = null
    }
    cursorLayer.invalidate()
}

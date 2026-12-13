package com.octavio.tinta.canvas

import android.graphics.Matrix
import android.graphics.RectF
import com.octavio.tinta.model.Appearance
import com.octavio.tinta.model.History
import com.octavio.tinta.model.PageLayout
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import com.octavio.tinta.canvas.NoteCanvasView.Companion.CAPTURE_MIN_DP
import com.octavio.tinta.canvas.NoteCanvasView.Companion.FOCUS_MARGIN
import com.octavio.tinta.canvas.NoteCanvasView.Companion.FOCUS_READABLE_DP
import com.octavio.tinta.canvas.NoteCanvasView.Companion.LONG_PRESS_MS
import com.octavio.tinta.canvas.NoteCanvasView.Companion.TAP_SLOP

// Captura, lo encontrado al buscar, entrada del lápiz, lupa y láser.
// Funciones de NoteCanvasView: el estado sigue en la clase.

internal fun NoteCanvasView.startCapture(sx: Float, sy: Float) {
    captureFromX = camera.toWorldX(sx)
    captureFromY = camera.toWorldY(sy)
    captureStartX = sx
    captureStartY = sy
    captureRect = RectF(captureFromX, captureFromY, captureFromX, captureFromY)
    capturing = true
    listener?.onCaptureCleared()
    removeCallbacks(captureHold)
    postDelayed(captureHold, LONG_PRESS_MS)
    dry.invalidate()
}

internal fun NoteCanvasView.moveCapture(sx: Float, sy: Float) {
    if (hypot(sx - captureStartX, sy - captureStartY) >= TAP_SLOP * density) removeCallbacks(captureHold)
    val x = camera.toWorldX(sx)
    val y = camera.toWorldY(sy)
    captureRect?.set(min(captureFromX, x), min(captureFromY, y), max(captureFromX, x), max(captureFromY, y))
    dry.invalidate()
}

internal fun NoteCanvasView.endCapture(canceled: Boolean) {
    capturing = false
    val r = captureRect ?: return
    val min = CAPTURE_MIN_DP * density
    // Un toque o un rectángulo muy finito no es una captura.
    if (canceled || r.width() * camera.scale < min || r.height() * camera.scale < min) {
        clearCapture()
        return
    }
    dry.invalidate()
    listener?.onCaptureArea(RectF(r))
}

/**
 * Deja el rectángulo del mundo `r` a la vista, un poco arriba del centro (abajo puede estar la
 * lupa o el teclado). El zoom cambia si no entra o si se vería tan chico que no se lee; si ya
 * se ve entero y legible, la vista no se mueve.
 */
internal fun NoteCanvasView.focusOn(r: RectF) {
    moveCamera(animate = true) {
        if (width == 0 || height == 0) return
        val m = FOCUS_MARGIN * density
        val fit = min((width - 2 * m) / r.width().coerceAtLeast(1f), (height * 0.5f) / r.height().coerceAtLeast(1f)) / density
        val readable = min(FOCUS_READABLE_DP / r.height().coerceAtLeast(1f), fit)
        val visible = RectF(camera.toWorldX(m), camera.toWorldY(m), camera.toWorldX(width - m), camera.toWorldY(height * 0.6f))
        if (visible.contains(r) && camera.zoom >= readable * 0.99f) return
        var zoom = camera.zoom.coerceAtLeast(readable)
        if (zoom > fit) zoom = fit
        camera.set(0f, 0f, zoom)
        val s = camera.scale
        // Si el renglón es más ancho que la pantalla, se ve su comienzo.
        val x = if (r.width() * s > width - 2 * m) m - r.left * s else width / 2f - r.centerX() * s
        camera.set(x, height * 0.35f - r.centerY() * s, zoom)
        dry.invalidate()
        listener?.onViewportChanged()
        listener?.onSelectionChanged()
    }
}

/** Cambia las hojas y avisa; con `undoFrom`, como un paso de deshacer que vuelve a esas. */
internal fun NoteCanvasView.setPages(new: PageLayout, undoFrom: PageLayout?) {
    pages = new
    listener?.onPagesChanged(new)
    if (undoFrom != null) listener?.onEdited(History.Change({ setPages(undoFrom, null) }, { setPages(new, null) }))
}

internal fun NoteCanvasView.inX(sx: Float) = (sx - inTx) / inScale

internal fun NoteCanvasView.inY(sy: Float) = (sy - inTy) / inScale

internal fun NoteCanvasView.useMainInput() {
    inScale = camera.scale
    inTx = camera.tx
    inTy = camera.ty
}

internal fun NoteCanvasView.usePanelInput() {
    inScale = zoomScale
    inTx = zoomPanel.left - zoomBox.left * zoomScale
    inTy = zoomPanel.top - zoomBox.top * zoomScale
}

internal fun NoteCanvasView.inputToWorld(out: Matrix): Matrix = out.apply {
    setTranslate(-inTx, -inTy)
    postScale(1 / inScale, 1 / inScale)
}

/** El panel ocupa la parte de abajo; el recuadro tiene sus proporciones. */
internal fun NoteCanvasView.layoutZoom() {
    val m = 12 * density
    val h = (height * 0.36f).coerceIn(140 * density, 320 * density)
    zoomPanel.set(m, height - m - h, width - m, height - m)
    zoomScale = zoomPanel.height() / zoomHeight
    val w = zoomPanel.width() / zoomScale
    zoomBox.set(zoomBox.left, zoomBox.top, zoomBox.left + w, zoomBox.top + zoomHeight)
}

internal fun NoteCanvasView.zoomBoxOnScreen() =
    RectF(screenX(zoomBox.left), screenY(zoomBox.top), screenX(zoomBox.right), screenY(zoomBox.bottom))

/** Se movió el recuadro: se repinta, y con `follow` la hoja se corre para que se vea. */
internal fun NoteCanvasView.zoomChanged(follow: Boolean) {
    if (zoomOn && follow) {
        val b = zoomBoxOnScreen()
        val top = 8 * density
        val bottom = zoomPanel.top - 8 * density
        var dx = 0f
        var dy = 0f
        if (b.top < top || b.bottom > bottom) dy = (top + (bottom - top) * 0.35f) - b.top
        if (b.left < 0f) dx = 16 * density - b.left
        if (b.right > width) dx = width - 16 * density - b.right
        if (dx != 0f || dy != 0f) {
            camera.panZoom(dx, dy, 1f, 0f, 0f)
            listener?.onViewportChanged()
        }
    }
    dry.zoomDirty = true
    dry.invalidate()
    listener?.onZoomChanged()
}

internal fun NoteCanvasView.laserPoint(sx: Float, sy: Float, time: Long) {
    val trail = laser.lastOrNull()?.takeIf { it.upAt == Long.MAX_VALUE } ?: return
    trail.points.add(camera.toWorldX(sx), camera.toWorldY(sy))
    trail.times.add(time)
    dry.invalidate()
}

/** El color con que se ve el trazo en curso (en modo oscuro, el invertido). */
internal fun NoteCanvasView.displayColor() = Appearance.ink(pen.tool.storedColor(pen.color, pen.opacity), pen.tool, dark)

/** Precisión de la malla del trazo: medio píxel al zoom actual, nunca más de 0,1 dp. */
internal fun NoteCanvasView.epsilon() = (0.5f / max(camera.scale, inScale)).coerceAtMost(0.1f)

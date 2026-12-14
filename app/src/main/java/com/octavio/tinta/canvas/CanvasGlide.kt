package com.octavio.tinta.canvas

import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.ViewConfiguration
import androidx.ink.geometry.Intersection.intersects
import kotlin.math.abs
import kotlin.math.hypot
import com.octavio.tinta.canvas.NoteCanvasView.Companion.AXIS_LOCK
import com.octavio.tinta.canvas.NoteCanvasView.Companion.DOUBLE_TAP_NEAR
import com.octavio.tinta.canvas.NoteCanvasView.Companion.DOUBLE_TAP_SLOP_DP
import com.octavio.tinta.canvas.NoteCanvasView.Companion.FLING_OVER_DP
import com.octavio.tinta.canvas.NoteCanvasView.Glide
import com.octavio.tinta.canvas.NoteCanvasView.Companion.MIN_FLING_DP
import com.octavio.tinta.canvas.NoteCanvasView.Companion.PAGE_EDGE_DP
import com.octavio.tinta.canvas.NoteCanvasView.Companion.PAGE_FIT_PAD_DP
import com.octavio.tinta.canvas.NoteCanvasView.Companion.ZOOM_SNAP

// La vista sola: inercia al soltar, movimientos animados, doble toque e imán del zoom.
// Funciones de NoteCanvasView: el estado sigue en la clase.

/**
 * Pide las imágenes (las páginas de un PDF, las fotos) que se van a ver con la cámara en
 * (tx, ty, scale), para que ya estén leídas cuando la vista llegue ahí moviéndose sola.
 */
internal fun NoteCanvasView.prefetchImages(tx: Float, ty: Float, scale: Float) {
    if (images.isEmpty() || width == 0 || height == 0) return
    prefetchView.set(-tx / scale, -ty / scale, (width - tx) / scale, (height - ty) / scale)
    for (img in images) if (RectF.intersects(prefetchView, Elements.imageBounds(img))) ImageCache.prefetch(img.file)
}

/** Un cuadro del movimiento: se repinta y las barras de lo elegido lo siguen. */
internal fun NoteCanvasView.cameraStepped() {
    dry.invalidate()
    listener?.onViewportChanged()
    if (selection != null || captureRect != null) listener?.onSelectionChanged()
}

/** Terminó de moverse sola: ahora sí se graban las baldosas que faltan. */
internal fun NoteCanvasView.cameraSettled() {
    dry.invalidate()
    listener?.onViewportChanged()
    listener?.onSelectionChanged()
}

/** Frena la vista si se estaba moviendo sola. Devuelve true si se movía. */
internal fun NoteCanvasView.stopCameraMotion(): Boolean {
    val was = cameraMoving
    if (flinging) {
        scroller.forceFinished(true)
        flinging = false
        removeCallbacks(flingTick)
    }
    if (glide != null) {
        glide = null
        removeCallbacks(glideTick)
    }
    if (was) dry.invalidate()
    return was
}

/**
 * Mueve la cámara con `place` (que la deja donde tiene que quedar y avisa) y, con `animate`,
 * la lleva hasta ahí en [GLIDE_NS] en vez de saltar.
 */
internal inline fun NoteCanvasView.moveCamera(animate: Boolean, place: () -> Unit) {
    stopCameraMotion()
    cancelFlipAnim()
    val tx0 = camera.tx
    val ty0 = camera.ty
    val s0 = camera.scale
    place()
    if (!animate || width == 0 || height == 0 || !isAttachedToWindow) return
    val tx1 = camera.tx
    val ty1 = camera.ty
    val s1 = camera.scale
    if (abs(tx1 - tx0) < 0.5f && abs(ty1 - ty0) < 0.5f && abs(s1 - s0) < s0 * 1e-3f) return
    prefetchImages(tx1, ty1, s1)
    camera.place(tx0, ty0, s0)
    glide = Glide(tx0, ty0, s0, tx1, ty1, s1, System.nanoTime())
    postOnAnimation(glideTick)
}

/**
 * Al soltar el último dedo con velocidad, la hoja sigue deslizándose y frena sola, como una
 * lista. Sólo en el sentido en que lo escrito (o las hojas) no entra en la pantalla, y hasta
 * su borde: no se pierde en el vacío. Si ya estaba afuera, no la trae de vuelta.
 */
internal fun NoteCanvasView.startFling(id: Int) {
    velocity.computeCurrentVelocity(1000, maxFling)
    var vx = velocity.getXVelocity(id)
    var vy = velocity.getYVelocity(id)
    if (vx.isNaN() || vy.isNaN() || hypot(vx, vy) < MIN_FLING_DP * density) return
    val area = glideArea() ?: return
    val s = camera.scale
    val margin = if (pages.paged) PAGE_EDGE_DP * density else 0f
    CameraMotion.glideRange(camera.tx, area.left * s, area.right * s, width.toFloat(), if (pages.paged) margin else width * 0.5f, range)
    val minX = (range[0] - camera.tx).toInt()
    val maxX = (range[1] - camera.tx).toInt()
    CameraMotion.glideRange(camera.ty, area.top * s, area.bottom * s, height.toFloat(), if (pages.paged) margin else height * 0.5f, range)
    val minY = (range[0] - camera.ty).toInt()
    val maxY = (range[1] - camera.ty).toInt()
    // Un deslizamiento casi derecho va derecho: un poco de costado no corre la hoja.
    if (abs(vx) < abs(vy) * AXIS_LOCK) vx = 0f
    if (abs(vy) < abs(vx) * AXIS_LOCK) vy = 0f
    if ((minX == 0 && maxX == 0 || vx == 0f) && (minY == 0 && maxY == 0 || vy == 0f)) return
    val over = (FLING_OVER_DP * density).toInt()
    flingX = 0
    flingY = 0
    scroller.fling(0, 0, vx.toInt(), vy.toInt(), minX, maxX, minY, maxY, if (minX == maxX) 0 else over, if (minY == maxY) 0 else over)
    // Lo de donde va a frenar se pide primero: es lo que se va a mirar.
    prefetchImages(camera.tx + scroller.finalX, camera.ty + scroller.finalY, camera.scale)
    flinging = true
    postOnAnimation(flingTick)
}

/** Hasta dónde puede ir la vista sola, en el mundo: las hojas, o lo escrito en una nota infinita. */
internal fun NoteCanvasView.glideArea(): RectF? {
    if (pages.paged) {
        val last = (pageCount - 1).coerceAtLeast(0)
        return RectF(pages.pageLeft(0), pages.pageTop(0), pages.pageLeft(last) + pages.width, pages.pageTop(last) + pages.height)
    }
    return contentBounds()
}

/**
 * Un toque de un dedo en un lugar vacío. Si es el segundo de un doble toque, acerca alrededor
 * del dedo o vuelve al ancho de la hoja (o a 100 % en una nota infinita).
 */
internal fun NoteCanvasView.fingerTap(x: Float, y: Float, upAt: Long) {
    val double = fingerTapAt != 0L && tapAt - fingerTapAt <= ViewConfiguration.getDoubleTapTimeout() &&
        hypot(x - fingerTapX, y - fingerTapY) < DOUBLE_TAP_SLOP_DP * density
    if (double) {
        fingerTapAt = 0L
        doubleTapZoom(x, y)
    } else {
        fingerTapAt = upAt
        fingerTapX = x
        fingerTapY = y
    }
}

internal fun NoteCanvasView.doubleTapZoom(sx: Float, sy: Float) {
    val home = if (pages.paged) pageWidthZoom() else 1f
    if (home <= 0f) return
    val near = (home * DOUBLE_TAP_NEAR).coerceAtMost(Camera.MAX_ZOOM)
    val target = CameraMotion.doubleTapZoom(camera.zoom, home, near)
    moveCamera(animate = true) {
        val s0 = camera.scale
        val s1 = target.coerceIn(Camera.MIN_ZOOM, Camera.MAX_ZOOM) * density
        var tx = sx - (sx - camera.tx) * s1 / s0
        val ty = sy - (sy - camera.ty) * s1 / s0
        if (pages.paged && target == home) {
            // Al ancho: la hoja centrada, y lo que estaba bajo el dedo sigue a la misma altura.
            val k = pages.pageOf(camera.toWorldX(sx), camera.toWorldY(sy)).coerceIn(0, (pageCount - 1).coerceAtLeast(0))
            tx = (width - pages.width * s1) / 2 - pages.pageLeft(k) * s1
        }
        camera.place(tx, ty, s1)
        listener?.onViewportChanged()
    }
}

/**
 * El factor de zoom de este movimiento del pellizco, con imán: cerca de 100 % (tamaño real en la
 * P12) o del ancho de la hoja, el zoom se queda ahí, con un toquecito al llegar.
 */
internal fun NoteCanvasView.pinchFactor(factor: Float, n: Int): Float {
    var count = 0
    zoomStops[count++] = density
    val pw = pageWidthZoom()
    if (pw > 0f) zoomStops[count++] = pw * density
    if (n != pinchFingers || pinchRaw <= 0f) {
        pinchFingers = n
        pinchRaw = camera.scale
        pinchStop = CameraMotion.nearStop(pinchRaw, zoomStops, count, ZOOM_SNAP)
    }
    pinchRaw = (pinchRaw * factor).coerceIn(Camera.MIN_ZOOM * density, Camera.MAX_ZOOM * density)
    val stop = CameraMotion.nearStop(pinchRaw, zoomStops, count, ZOOM_SNAP)
    if (stop >= 0 && stop != pinchStop) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    pinchStop = stop
    val target = if (stop >= 0) zoomStops[stop] else pinchRaw
    return target / camera.scale
}

/** El zoom de la hoja al ancho de la ventana (el de [fitPage]), o 0 sin hojas. */
internal fun NoteCanvasView.pageWidthZoom(): Float =
    if (pages.paged && width > 0) ((width - 2 * PAGE_FIT_PAD_DP * density) / (pages.width * density)).coerceIn(Camera.MIN_ZOOM, Camera.MAX_ZOOM) else 0f

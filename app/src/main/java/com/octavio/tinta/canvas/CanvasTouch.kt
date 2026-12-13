package com.octavio.tinta.canvas

import android.graphics.PointF
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import androidx.ink.brush.Brush
import com.octavio.tinta.Diag
import com.octavio.tinta.input.FingerAdmit
import com.octavio.tinta.input.FingerUndoGesture
import com.octavio.tinta.model.Tool
import kotlin.math.hypot
import com.octavio.tinta.canvas.NoteCanvasView.Companion.DOUBLE_TAP_MS
import com.octavio.tinta.canvas.NoteCanvasView.Companion.HOLD_SLOP
import com.octavio.tinta.canvas.NoteCanvasView.Companion.LONG_PRESS_MS
import com.octavio.tinta.canvas.NoteCanvasView.LaserTrail
import com.octavio.tinta.canvas.NoteCanvasView.Mode
import com.octavio.tinta.canvas.NoteCanvasView.Companion.NONE
import com.octavio.tinta.canvas.NoteCanvasView.Companion.PALM_GRACE_MS
import com.octavio.tinta.canvas.NoteCanvasView.Companion.PINCH_GRACE_MS
import com.octavio.tinta.canvas.NoteCanvasView.Companion.RESIZE
import com.octavio.tinta.canvas.NoteCanvasView.Companion.STYLUS_BUTTONS
import com.octavio.tinta.canvas.NoteCanvasView.Companion.TAP_MS
import com.octavio.tinta.canvas.NoteCanvasView.Companion.TAP_SLOP
import com.octavio.tinta.canvas.NoteCanvasView.Companion.ZOOM_ADVANCE_AT
import com.octavio.tinta.canvas.NoteCanvasView.Companion.ZOOM_STEP

// Tacto: lápiz, dedos, palma, botón lateral, desplazar y pellizcar.
// Funciones de NoteCanvasView: el estado sigue en la clase.

internal fun NoteCanvasView.isPen(e: MotionEvent, i: Int) = when (e.getToolType(i)) {
    MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.TOOL_TYPE_ERASER, MotionEvent.TOOL_TYPE_MOUSE -> true
    else -> false
}

/** La goma del lápiz (si tiene) o el clic derecho del mouse borran aunque no esté elegido el borrador. */
internal fun NoteCanvasView.wantsEraser(e: MotionEvent, i: Int): Boolean =
    wantsEraserNow() ||
        e.getToolType(i) == MotionEvent.TOOL_TYPE_ERASER ||
        (e.getToolType(i) == MotionEvent.TOOL_TYPE_MOUSE && e.buttonState and MotionEvent.BUTTON_SECONDARY != 0)

internal fun NoteCanvasView.wantsEraserNow() = mode == Mode.ERASER

/**
 * Sigue los botones que informa el lápiz en sus propios eventos: los deja en el registro (para
 * ver qué manda cada tablet). Cuenta el flanco de apretar, no el de soltar.
 */
internal fun NoteCanvasView.logButtons(e: MotionEvent) {
    if (e.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) return // los botones del mouse son otra cosa
    val buttons = e.buttonState
    if (buttons == lastButtons) return
    val pressed = buttons and STYLUS_BUTTONS != 0
    val wasPressed = lastButtons and STYLUS_BUTTONS != 0
    lastButtons = buttons
    Diag.log("botones del lápiz: 0x${Integer.toHexString(buttons)} acción ${MotionEvent.actionToString(e.actionMasked)} herramienta ${e.getToolType(0)}")
    if (stylusClicks.onButtonEdge(wasPressed, pressed, e.eventTime)) listener?.onStylusButtonClick()
}

internal fun NoteCanvasView.pickEraserFromHold() {
    if (penPointer == NONE || erasing || mode != Mode.PEN || penMoved || !holdToErase) return
    if (hypot(penX - eraserFromX, penY - eraserFromY) > HOLD_SLOP * density) return
    // El punto que alcanzó a empezar no queda. No cambia la herramienta: al levantar la punta se escribe de nuevo.
    penStroke?.let {
        activeWet().cancelStroke(it)
        strokePens.remove(it)
    }
    penStroke = null
    lineStart = null
    linePreview = null
    penMoved = true
    removeCallbacks(hold)
    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    startErase(penX, penY)
}

internal fun NoteCanvasView.isPenButtonDevice(e: MotionEvent): Boolean = buttonDevices.getOrPut(e.deviceId) {
    val d = InputDevice.getDevice(e.deviceId)
    d != null && d.name.contains("pen", ignoreCase = true) && !d.supportsSource(InputDevice.SOURCE_STYLUS)
}

internal fun NoteCanvasView.penButtonDeviceEvent(e: MotionEvent) {
    Diag.log("lápiz Bluetooth: ${MotionEvent.actionToString(e.actionMasked)} botones 0x${Integer.toHexString(e.buttonState)} de ${InputDevice.getDevice(e.deviceId)?.name}")
    // El scroll del control no es un clic, y soltar tampoco: si no, un toque largo alterna dos veces.
    if (stylusClicks.onDevice(e.actionMasked, e.eventTime)) listener?.onStylusButtonClick()
}

/**
 * ¿Este dedo entra al gesto? Si había uno esperando (el lápiz está cerca y era el único),
 * lo agrega a [fingers] antes de aceptar a este.
 */
internal fun NoteCanvasView.admitFinger(e: MotionEvent, i: Int): Boolean {
    val id = e.getPointerId(i)
    val partner = fingerAdmit.waitingId
    val partnerDown = partner != FingerAdmit.NONE && e.findPointerIndex(partner) >= 0
    val near = stylusNear(e.eventTime)
    val decision = fingerAdmit.onDown(
        id = id,
        palm = FingerAdmit.isPalm(e.getTouchMajor(i), density, distToPalmTip(e, i), near),
        penNear = near,
        partnerDown = partnerDown,
        fingersEmpty = fingers.isEmpty(),
    )
    if (decision.promote && partner != FingerAdmit.NONE) {
        val w = e.findPointerIndex(partner)
        if (w >= 0) fingers[partner] = PointF(e.getX(w), e.getY(w))
    }
    return decision.accept
}

internal fun NoteCanvasView.stylusNear(time: Long) =
    penPointer != NONE || hover != null || time - lastPenSeen <= PALM_GRACE_MS

/** Distancia a la última punta vista, si el lápiz sigue cerca. */
internal fun NoteCanvasView.distToPalmTip(e: MotionEvent, i: Int): Float? {
    val h = hover
    val x = if (h != null) h.x else palmTipX
    val y = if (h != null) h.y else palmTipY
    if (x.isNaN() || !stylusNear(e.eventTime)) return null
    return hypot(e.getX(i) - x, e.getY(i) - y)
}

/** Anota los dedos que ya están en [fingers]; uno puede haber entrado un instante antes. */
internal fun NoteCanvasView.rememberFingers(time: Long) {
    for ((id, p) in fingers) fingerUndoGesture.down(id, p.x, p.y, time)
}

internal fun NoteCanvasView.pointerDown(e: MotionEvent, i: Int) {
    // Tocar frena la hoja que se deslizaba sola; ese toque no cuenta como un toque.
    val caught = stopCameraMotion()
    if (framePointer != NONE) return
    val id = e.getPointerId(i)
    val byPen = isPen(e, i)
    if (gesturePointer != NONE || zoomDragPointer != NONE) return
    // La lupa: en el panel sólo escribe (o borra) el lápiz; un dedo sobre el recuadro lo mueve.
    if (zoomOn && zoomPanel.contains(e.getX(i), e.getY(i))) {
        if (!byPen || penPointer != NONE || mode == Mode.LASSO || mode == Mode.LASER || mode == Mode.CAPTURE) return
        penInPanel = true
        usePanelInput()
    } else if (penPointer == NONE) {
        penInPanel = false
        useMainInput()
        if (zoomOn && !byPen && fingers.isEmpty() && zoomBoxOnScreen().contains(e.getX(i), e.getY(i))) {
            zoomDragPointer = id
            zoomDragX = e.getX(i)
            zoomDragY = e.getY(i)
            return
        }
    }
    if (penPointer == NONE) panelMaxX = Float.NEGATIVE_INFINITY
    if (placingText && framePointer == NONE && penPointer == NONE && fingers.isEmpty() && gesturePointer == NONE && zoomDragPointer == NONE) {
        if (byPen) lastPenSeen = e.eventTime
        startTextFrame(e.getX(i), e.getY(i), id)
        return
    }
    // Con el lazo, lo elegido se arrastra con el lápiz o con un dedo. El recuadro de un texto
    // también se cambia de tamaño con el lápiz, aunque la herramienta sea escribir.
    if (penPointer == NONE && fingers.isEmpty() && !wantsEraser(e, i) &&
        (byPen || e.eventTime - lastPenSeen > PALM_GRACE_MS) &&
        (mode == Mode.LASSO || selectedText != null)
    ) {
        val kind = selectionHit(e.getX(i), e.getY(i))
        if (kind != NONE && (mode == Mode.LASSO || kind == RESIZE)) {
            if (byPen) lastPenSeen = e.eventTime
            startGesture(kind, id, e.getX(i), e.getY(i))
            return
        }
    }
    if (!byPen) {
        // Con el lápiz en el aire o recién visto, un dedo solo no mueve la hoja; dos o más sí.
        // Con la punta apoyada escribe el lápiz y estos dedos no entran.
        if (penPointer == NONE && admitFinger(e, i)) {
            fingers[id] = PointF(e.getX(i), e.getY(i))
            pinchFingers = 0
            // Un solo dedo que no se mueve es un toque (por ejemplo, para reproducir un audio).
            removeCallbacks(fingerHold)
            if (fingers.size == 1) {
                // Un dedo corta el pase de hoja: si no, la animación y el arrastre pelean la cámara.
                cancelFlipAnim()
                tapPointer = if (caught) NONE else id
                tapX = e.getX(i)
                tapY = e.getY(i)
                tapAt = e.eventTime
                // Con el lazo, mantener el dedo quieto ofrece pegar.
                if (mode == Mode.LASSO || mode == Mode.CAPTURE) postDelayed(fingerHold, LONG_PRESS_MS)
            } else {
                tapPointer = NONE
                // Un segundo dedo corta el tirón para agregar hoja: la vista vuelve a su lugar.
                if (pull > 0f) dropPull()
                if (fingers.size == 2 && pages.paged) beginFlip()
            }
            rememberFingers(e.eventTime)
        }
        return
    }
    if (penPointer != NONE) return
    removeCallbacks(merge)
    fingers.clear() // el lápiz manda: corta cualquier desplazamiento en curso
    if (pull > 0f) finishPull(commit = false)
    fingerAdmit.clear()
    fingerUndoGesture.cancel()
    flip = null
    suppressPan = false
    cancelFlipAnim()
    removeCallbacks(fingerHold)
    tapPointer = NONE
    penPointer = id
    lastPenSeen = e.eventTime
    logButtons(e)
    if (wantsEraser(e, i)) {
        startErase(e.getX(i), e.getY(i))
        return
    }
    if (mode == Mode.LASSO) {
        startLasso(e.getX(i), e.getY(i))
        return
    }
    if (mode == Mode.CAPTURE) {
        startCapture(e.getX(i), e.getY(i))
        return
    }
    if (mode == Mode.LASER) {
        laser.add(LaserTrail())
        laserPoint(e.getX(i), e.getY(i), e.eventTime)
        return
    }
    penDownAt = e.eventTime
    startWritingClip(inX(e.getX(i)), inY(e.getY(i)))
    startHold(e, i)
    if (pen.straight) {
        lineStart = PointF(inX(e.getX(i)), inY(e.getY(i)))
        linePreview = null
        return
    }
    requestUnbufferedDispatch(e)
    predictor.record(e)
    val brush = Brush.createWithColorIntArgb(pen.tool.family(pen.sensitivity), displayColor(), pen.size, epsilon())
    val layer = if (pen.tool == Tool.HIGHLIGHTER) wetUnder else wetPen
    strokeWet = layer
    val strokeId = layer.startStroke(e, id, brush, inputToWorld(scratch))
    strokePens[strokeId] = pen
    penStroke = strokeId
}

internal fun NoteCanvasView.move(e: MotionEvent) {
    if (framePointer != NONE) {
        val i = e.findPointerIndex(framePointer)
        if (i >= 0) moveTextFrame(e.getX(i), e.getY(i))
        return
    }
    if (gesturePointer != NONE) {
        moveGesture(e)
        return
    }
    if (zoomDragPointer != NONE) {
        val i = e.findPointerIndex(zoomDragPointer)
        if (i >= 0) {
            zoomBox.offset((e.getX(i) - zoomDragX) / camera.scale, (e.getY(i) - zoomDragY) / camera.scale)
            zoomDragX = e.getX(i)
            zoomDragY = e.getY(i)
            zoomLineX = zoomBox.left
            zoomChanged(follow = false)
        }
        return
    }
    if (penPointer == NONE) {
        if (fingers.isNotEmpty()) panZoom(e)
        return
    }
    val i = e.findPointerIndex(penPointer)
    if (i < 0) return
    lastPenSeen = e.eventTime
    logButtons(e)
    if (!erasing && wantsEraser(e, i)) {
        // Apretó el botón con el lápiz apoyado: lo escrito queda y sigue borrando.
        removeCallbacks(hold)
        penStroke?.let { activeWet().finishStroke(e, penPointer, it) }
        penStroke = null
        lineStart?.let { commitLine() }
        if (shape != null) commitShape()
        if (lassoPath != null) {
            lassoPath = null
            dry.invalidate()
        }
        startErase(e.getX(i), e.getY(i))
        return
    }
    if (erasing) {
        // Todas las muestras de este evento, de una sola pasada: si no, cada punto histórico
        // recorre la nota entera y puede sincronizar las tandas.
        eraseMove(e, i)
        setCursor(e.getX(i), e.getY(i))
        return
    }
    if (lassoPath != null) {
        for (h in 0 until e.historySize) addLassoPoint(e.getHistoricalX(i, h), e.getHistoricalY(i, h))
        addLassoPoint(e.getX(i), e.getY(i))
        dry.invalidate()
        return
    }
    if (capturing) {
        moveCapture(e.getX(i), e.getY(i))
        return
    }
    if (mode == Mode.LASER) {
        for (h in 0 until e.historySize) laserPoint(e.getHistoricalX(i, h), e.getHistoricalY(i, h), e.getHistoricalEventTime(h))
        laserPoint(e.getX(i), e.getY(i), e.eventTime)
        return
    }
    trackHold(e, i)
    shape?.let { s ->
        shapePreview = shapeStroke(s.follow(shapeFromX, shapeFromY, inX(e.getX(i)), inY(e.getY(i))))
        dry.invalidate()
        return
    }
    lineStart?.let { start ->
        linePreview = straightLine(start, inX(e.getX(i)), inY(e.getY(i)))
        dry.invalidate()
        return
    }
    val strokeId = penStroke ?: return
    predictor.record(e)
    val prediction = predictor.predict()
    activeWet().addToStroke(e, penPointer, strokeId, prediction)
    prediction?.recycle()
}

internal fun NoteCanvasView.pointerUp(e: MotionEvent, i: Int) {
    val id = e.getPointerId(i)
    if (id == framePointer) {
        endTextFrame(e.flags and MotionEvent.FLAG_CANCELED != 0)
        return
    }
    if (id == gesturePointer) {
        endGesture()
        return
    }
    if (id == zoomDragPointer) {
        zoomDragPointer = NONE
        return
    }
    if (id != penPointer) {
        fingerAdmit.onUp(id)
        var tapped = false
        if (id == tapPointer) {
            removeCallbacks(fingerHold)
            tapPointer = NONE
            val still = hypot(e.getX(i) - tapX, e.getY(i) - tapY) < TAP_SLOP * density
            if (still && e.eventTime - tapAt < TAP_MS) {
                tapped = true
                val wx = camera.toWorldX(e.getX(i))
                val wy = camera.toWorldY(e.getY(i))
                val hit = if (placingText) null else textAt(wx, wy)
                if (hit != null && hit === lastTextTap && e.eventTime - lastTextTapAt < DOUBLE_TAP_MS) {
                    lastTextTap = null
                    fingerTapAt = 0L
                    listener?.onTextDoubleTap(hit)
                } else {
                    if (hit != null) {
                        lastTextTap = hit
                        lastTextTapAt = e.eventTime
                    }
                    val media = mediaAt(wx, wy)
                    if (media != null) {
                        fingerTapAt = 0L
                        listener?.onMediaTap(media)
                    } else if (hit == null) {
                        fingerTap(e.getX(i), e.getY(i), e.eventTime)
                    } else {
                        fingerTapAt = 0L
                    }
                }
            }
        }
        val wasFinger = fingers.containsKey(id)
        if (fingers.size >= 2) multiAt = e.eventTime
        pinchFingers = 0
        val turning = flip != null && fingers.size >= 2
        fingers.remove(id)
        if (turning && fingers.size < 2) {
            val locked = flip?.decided == true && flip?.pinch != true
            finishFlip()
            if (locked && fingers.isNotEmpty()) suppressPan = true
        }
        val gesture = fingerUndoGesture.up(id, e.eventTime)
        if (fingers.isEmpty()) {
            val pinned = suppressPan
            suppressPan = false
            dry.invalidate()
            if (fingerUndo && gesture != null) {
                when (gesture) {
                    FingerUndoGesture.Action.UNDO -> listener?.onFingerUndo()
                    FingerUndoGesture.Action.REDO -> listener?.onFingerRedo()
                }
            } else if (pull > 0f) {
                // Se tiró más allá de la última hoja: agrega una si se llegó, si no vuelve.
                finishPull()
            } else if (wasFinger && !tapped && !pinned && flip == null && flipAnim == null &&
                e.eventTime - multiAt > PINCH_GRACE_MS
            ) {
                startFling(id)
            }
        }
        return
    }
    lastPenSeen = e.eventTime
    removeCallbacks(hold)
    removeCallbacks(eraserHold)
    removeCallbacks(lassoHold)
    removeCallbacks(captureHold)
    val canceled = e.flags and MotionEvent.FLAG_CANCELED != 0
    laser.lastOrNull()?.let { if (it.upAt == Long.MAX_VALUE) it.upAt = e.eventTime }
    // Un toque del lápiz sobre un audio o un video lo reproduce en vez de dejar un punto.
    val tapped = if (mode == Mode.PEN && !canceled && !penMoved && e.eventTime - penDownAt < TAP_MS && shape == null) {
        mediaAt(inX(e.getX(i)), inY(e.getY(i)))
    } else {
        null
    }
    if (tapped != null) {
        penStroke?.let {
            activeWet().cancelStroke(it, e)
            strokePens.remove(it)
        }
        penStroke = null
        lineStart = null
        linePreview = null
        listener?.onMediaTap(tapped)
    }
    val textHit = textTapHit(e, i, canceled)
    if (textHit != null) {
        penStroke?.let {
            activeWet().cancelStroke(it, e)
            strokePens.remove(it)
        }
        penStroke = null
        lineStart = null
        linePreview = null
        if (textHit === lastTextTap && e.eventTime - lastTextTapAt < DOUBLE_TAP_MS) {
            lastTextTap = null
            listener?.onTextDoubleTap(textHit)
        } else {
            lastTextTap = textHit
            lastTextTapAt = e.eventTime
            select(emptyList(), emptyList(), listOf(textHit))
            listener?.onSelectionChanged()
        }
    } else {
        if (!canceled && !penMoved && e.eventTime - penDownAt < TAP_MS) lastTextTap = null
        penStroke?.let { strokeId ->
            if (canceled) {
                activeWet().cancelStroke(strokeId, e)
                strokePens.remove(strokeId)
            } else {
                activeWet().finishStroke(e, id, strokeId)
            }
        }
    }
    lineStart?.let { start ->
        linePreview = if (canceled) null else straightLine(start, inX(e.getX(i)), inY(e.getY(i)))
        commitLine()
    }
    if (shape != null) {
        if (canceled) shapePreview = null
        commitShape()
    }
    if (lassoPath != null) {
        if (!canceled) finishLasso()
        lassoPath = null
        dry.invalidate()
    }
    if (erasing) endErase()
    if (capturing) endCapture(canceled)
    penPointer = NONE
    penStroke = null
    scheduleMerge()
    // Si el trazo pausó las baldosas, este cuadro las retoma.
    dry.invalidate()
    // En la lupa, al terminar cerca del borde derecho del recuadro, el recuadro avanza.
    if (penInPanel && !canceled && panelMaxX > zoomBox.left + zoomBox.width() * ZOOM_ADVANCE_AT) zoomMove(ZOOM_STEP)
    penInPanel = false
    useMainInput()
}

internal fun NoteCanvasView.cancelAll(e: MotionEvent) {
    zoomDragPointer = NONE
    cancelTextFrame()
    penInPanel = false
    useMainInput()
    removeCallbacks(hold)
    removeCallbacks(eraserHold)
    removeCallbacks(lassoHold)
    removeCallbacks(captureHold)
    removeCallbacks(fingerHold)
    tapPointer = NONE
    penStroke?.let {
        activeWet().cancelStroke(it, e)
        strokePens.remove(it)
    }
    lineStart = null
    linePreview = null
    shape = null
    shapePreview = null
    lassoPath = null
    endWritingClip()
    if (capturing) clearCapture()
    if (gesturePointer != NONE) endGesture()
    if (erasing) endErase()
    penPointer = NONE
    penStroke = null
    fingers.clear()
    fingerAdmit.clear()
    fingerUndoGesture.cancel()
    if (pull > 0f) finishPull(commit = false)
    flip = null
    suppressPan = false
    cancelFlipAnim()
    dry.invalidate()
    scheduleMerge()
}

/** Un dedo arrastra; dos o más además hacen zoom alrededor de su centro. */
internal fun NoteCanvasView.panZoom(e: MotionEvent) {
    var n = 0
    var ox = 0f
    var oy = 0f
    var nx = 0f
    var ny = 0f
    for ((id, p) in fingers) {
        val i = e.findPointerIndex(id)
        if (i < 0) continue
        ox += p.x
        oy += p.y
        nx += e.getX(i)
        ny += e.getY(i)
        fingerUndoGesture.move(id, e.getX(i), e.getY(i))
        n++
    }
    if (n == 0) return
    ox /= n
    oy /= n
    nx /= n
    ny /= n
    var factor = 1f
    var span = 0f
    if (n >= 2) {
        var oldSpan = 0f
        for ((id, p) in fingers) {
            val i = e.findPointerIndex(id)
            if (i < 0) continue
            oldSpan += hypot(p.x - ox, p.y - oy)
            span += hypot(e.getX(i) - nx, e.getY(i) - ny)
        }
        if (oldSpan > 1f) factor = span / oldSpan
    }
    if (n >= 2 && trackFlip(n, nx, ny, span)) {
        for ((id, p) in fingers) {
            val i = e.findPointerIndex(id)
            if (i >= 0) p.set(e.getX(i), e.getY(i))
        }
        dry.invalidate()
        return
    }
    if (suppressPan) {
        for ((id, p) in fingers) {
            val i = e.findPointerIndex(id)
            if (i >= 0) p.set(e.getX(i), e.getY(i))
        }
        return
    }
    if (tapPointer != NONE) {
        val i = e.findPointerIndex(tapPointer)
        if (i < 0 || hypot(e.getX(i) - tapX, e.getY(i) - tapY) >= TAP_SLOP * density) {
            tapPointer = NONE
            removeCallbacks(fingerHold)
        }
    }
    var dx = nx - ox
    var dy = ny - oy
    // Un dedo más allá de la última hoja: cuesta, y aparece el «+» para agregar otra.
    if (n == 1 && pages.paged) {
        if (pages.horizontal) dx = pullStep(dx) else dy = pullStep(dy)
    }
    camera.panZoom(dx, dy, if (n >= 2) pinchFactor(factor, n) else factor, nx, ny)
    for ((id, p) in fingers) {
        val i = e.findPointerIndex(id)
        if (i >= 0) p.set(e.getX(i), e.getY(i))
    }
    dry.invalidate()
    listener?.onViewportChanged()
    // Las barras de lo elegido y de la captura siguen al recuadro.
    if (selection != null || captureRect != null) listener?.onSelectionChanged()
}

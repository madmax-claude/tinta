package com.octavio.tinta.canvas

import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.RenderNode
import android.view.MotionEvent
import androidx.ink.geometry.AffineTransform
import androidx.ink.geometry.ImmutableBox
import androidx.ink.geometry.ImmutableVec
import androidx.ink.geometry.Intersection.intersects
import com.octavio.tinta.model.Appearance
import com.octavio.tinta.model.History
import com.octavio.tinta.model.InkStroke
import com.octavio.tinta.model.paintInk
import com.octavio.tinta.model.Lasso
import com.octavio.tinta.model.Media
import com.octavio.tinta.model.NoteImage
import com.octavio.tinta.model.NoteText
import com.octavio.tinta.model.Tool
import com.octavio.tinta.model.Transform
import com.octavio.tinta.model.Widget
import com.octavio.tinta.model.Work
import com.octavio.tinta.storage.NoteStore
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import com.octavio.tinta.canvas.NoteCanvasView.Added
import com.octavio.tinta.canvas.NoteCanvasView.Floats
import com.octavio.tinta.canvas.NoteCanvasView.Companion.HANDLE_TOUCH
import com.octavio.tinta.canvas.NoteCanvasView.Companion.LONG_PRESS_MS
import com.octavio.tinta.canvas.NoteCanvasView.Lifted
import com.octavio.tinta.canvas.NoteCanvasView.Companion.MAX_SCALE
import com.octavio.tinta.canvas.NoteCanvasView.Companion.MIN_SELECTION
import com.octavio.tinta.canvas.NoteCanvasView.Companion.MOVE
import com.octavio.tinta.canvas.NoteCanvasView.Companion.NONE
import com.octavio.tinta.canvas.NoteCanvasView.Pending
import com.octavio.tinta.canvas.NoteCanvasView.Companion.RESIZE
import com.octavio.tinta.canvas.NoteCanvasView.Companion.ROTATE
import com.octavio.tinta.canvas.NoteCanvasView.Companion.ROTATE_OFFSET
import com.octavio.tinta.canvas.NoteCanvasView.Companion.ROTATE_SNAP
import com.octavio.tinta.canvas.NoteCanvasView.Companion.SCALE
import com.octavio.tinta.canvas.NoteCanvasView.Companion.SELECTION_PAD
import com.octavio.tinta.canvas.NoteCanvasView.Selection
import com.octavio.tinta.canvas.NoteCanvasView.Companion.TAP_SLOP
import com.octavio.tinta.canvas.NoteCanvasView.Companion.TOUCH_SLOP
import com.octavio.tinta.canvas.NoteCanvasView.Companion.selectionWork

// Lazo: elegir, mover, escalar, girar, copiar y pegar.
// Funciones de NoteCanvasView: el estado sigue en la clase.

/**
 * Las cuatro esquinas de lo elegido en la pantalla (con su margen), giradas si se está girando:
 * arriba a la izquierda, arriba a la derecha, abajo a la derecha, abajo a la izquierda.
 */
internal fun NoteCanvasView.selectionCorners(out: FloatArray): Boolean {
    val sel = selection ?: return false
    val pad = SELECTION_PAD * density / camera.scale
    val box = if (resizeText != null) resizeBox else sel.bounds
    val l = box.left - pad
    val t = box.top - pad
    val r = box.right + pad
    val b = box.bottom + pad
    val tr = lifted?.t ?: Transform()
    val xs = floatArrayOf(l, r, r, l)
    val ys = floatArrayOf(t, t, b, b)
    for (k in 0..3) {
        out[2 * k] = screenX(tr.x(xs[k], ys[k]))
        out[2 * k + 1] = screenY(tr.y(xs[k], ys[k]))
    }
    return true
}

/** Dónde va la manija para girar: arriba del borde superior, hacia afuera. */
internal fun NoteCanvasView.rotateHandle(c: FloatArray, out: PointF) {
    val mx = (c[0] + c[2]) / 2
    val my = (c[1] + c[3]) / 2
    val cx = (c[0] + c[4]) / 2
    val cy = (c[1] + c[5]) / 2
    val d = hypot(mx - cx, my - cy).takeIf { it > 0f } ?: 1f
    val off = ROTATE_OFFSET * density
    out.set(mx + (mx - cx) / d * off, my + (my - cy) / d * off)
}

internal fun NoteCanvasView.screenX(x: Float) = x * camera.scale + camera.tx

internal fun NoteCanvasView.screenY(y: Float) = y * camera.scale + camera.ty

internal fun NoteCanvasView.startLasso(sx: Float, sy: Float) {
    clearSelection()
    lassoPath = Floats().apply { add(camera.toWorldX(sx), camera.toWorldY(sy)) }
    lassoLength = 0f
    lassoX = sx
    lassoY = sy
    lassoStartX = sx
    lassoStartY = sy
    removeCallbacks(lassoHold)
    postDelayed(lassoHold, LONG_PRESS_MS)
    dry.invalidate()
}

internal fun NoteCanvasView.addLassoPoint(sx: Float, sy: Float) {
    lassoLength += hypot(sx - lassoX, sy - lassoY)
    if (lassoLength >= TAP_SLOP * density) removeCallbacks(lassoHold)
    lassoX = sx
    lassoY = sy
    lassoPath?.add(camera.toWorldX(sx), camera.toWorldY(sy))
}

internal fun NoteCanvasView.finishLasso() {
    val path = lassoPath ?: return
    mergeFresh()
    if (lassoLength < TAP_SLOP * density) {
        selectAt(camera.toWorldX(lassoX), camera.toWorldY(lassoY))
        return
    }
    val lasso = Lasso(path.toArray())
    val f = lassoFilter
    // La caja alcanza para descartar casi todo. Los puntos se miran después, fuera de este hilo.
    val candidates = ArrayList<InkStroke>()
    for (s in strokes) {
        if (f.accepts(s.tool) && !s.left.isNaN() && lasso.intersects(s.left, s.top, s.right, s.bottom)) {
            candidates.add(s)
        }
    }
    val chosenImages = if (f.images) images.filter { !it.locked && lasso.contains(it.centerX, it.centerY) } else emptyList()
    val chosenTexts = if (f.texts) texts.filter { Elements.textBounds(it).let { b -> lasso.contains(b.centerX(), b.centerY()) } } else emptyList()
    val chosenWidgets = if (f.widgets) widgets.filter { lasso.contains(it.centerX, it.centerY) } else emptyList()
    if (candidates.isEmpty()) {
        selection = Selection(emptyList(), chosenImages, chosenTexts, chosenWidgets)
        return
    }
    // Ni se decodifica un arreglo de puntos por trazo ni se hace en el hilo de la pantalla.
    // La regla sigue siendo la misma: adentro al menos la mitad de los puntos.
    val token = ++lassoPick
    selectionWork.execute {
        val chosen = ArrayList<InkStroke>(candidates.size)
        for (s in candidates) if (lasso.containsMostOf(s.encoded())) chosen.add(s)
        post {
            if (token != lassoPick) return@post
            selection = Selection(
                stillThere(chosen, strokes),
                stillThere(chosenImages, images),
                stillThere(chosenTexts, texts),
                stillThere(chosenWidgets, widgets),
            )
        }
    }
}

/** Lo elegido que sigue en la nota cuando el conteo de puntos termina. */
internal fun <T> NoteCanvasView.stillThere(picked: List<T>, live: List<T>): List<T> {
    if (picked.isEmpty()) return picked
    val have = Collections.newSetFromMap(IdentityHashMap<T, Boolean>(live.size * 2 + 1))
    have.addAll(live)
    return picked.filter { it in have }
}

/** Un toque con el lazo elige lo que está debajo: un texto, un trazo, un widget o una imagen. */
internal fun NoteCanvasView.selectAt(x: Float, y: Float) {
    val f = lassoFilter
    val r = TAP_SLOP * density / camera.scale
    if (f.texts) texts.lastOrNull { Elements.textBounds(it).contains(x, y) }?.let {
        selection = Selection(emptyList(), emptyList(), listOf(it), emptyList())
        return
    }
    val box = ImmutableBox.fromCenterAndDimensions(ImmutableVec(x, y), 2 * r, 2 * r)
    strokes.lastOrNull { s ->
        f.accepts(s.tool) && s.intersects(x - r, y - r, x + r, y + r) &&
            s.stroke?.shape?.let { box.intersects(it, AffineTransform.IDENTITY) } == true
    }?.let {
        selection = Selection(listOf(it), emptyList(), emptyList(), emptyList())
        return
    }
    if (f.widgets) widgets.lastOrNull { it.contains(x, y) }?.let {
        selection = Selection(emptyList(), emptyList(), emptyList(), listOf(it))
        return
    }
    if (f.images) images.lastOrNull { !it.locked && imageContains(it, x, y) }?.let {
        selection = Selection(emptyList(), listOf(it), emptyList(), emptyList())
        return
    }
    selection = null
}

/** Si (x, y) cae dentro de la imagen, girada o no. */
internal fun NoteCanvasView.imageContains(i: NoteImage, x: Float, y: Float): Boolean {
    val back = Transform.rotation(-Math.toRadians(i.rotation.toDouble()).toFloat(), i.centerX, i.centerY)
    val lx = back.x(x, y)
    val ly = back.y(x, y)
    return lx in i.left..i.left + i.width && ly in i.top..i.top + i.height
}

/** El audio o video en (x, y) del mundo, si hay. */
internal fun NoteCanvasView.mediaAt(x: Float, y: Float) = widgets.lastOrNull { it is Media && it.contains(x, y) } as Media?

/** Qué toca un dedo o el lápiz en (sx, sy): una manija, lo elegido o nada. */
internal fun NoteCanvasView.selectionHit(sx: Float, sy: Float): Int {
    if (pending != null || !selectionCorners(corners)) return NONE
    rotateHandle(corners, handle)
    val touch = HANDLE_TOUCH * density
    if (hypot(sx - handle.x, sy - handle.y) < touch) return ROTATE
    val edge = textResizeEdge(sx, sy)
    if (edge != 0) {
        hitEdge = edge
        return RESIZE
    }
    if (hypot(sx - corners[4], sy - corners[5]) < touch) return SCALE
    // Adentro del rectángulo (girado), con un poco de margen.
    val lasso = Lasso(corners)
    if (lasso.contains(sx, sy)) return MOVE
    val margin = SELECTION_PAD * density
    for (k in 0..3) {
        val ax = corners[2 * k]
        val ay = corners[2 * k + 1]
        val bx = corners[(2 * k + 2) % 8]
        val by = corners[(2 * k + 3) % 8]
        if (segmentDistance(sx, sy, ax, ay, bx, by) < margin) return MOVE
    }
    return NONE
}

/**
 * Si (sx, sy) cae en un borde o una esquina del recuadro de un texto elegido, qué bordes mueve
 * (1 izquierda, 2 derecha, 4 arriba, 8 abajo). 0 si no es un texto solo o no tocó un borde.
 */
internal fun NoteCanvasView.textResizeEdge(sx: Float, sy: Float): Int {
    val t = selectedText ?: return 0
    if (selection?.count != 1) return 0
    val box = if (resizeText === t) resizeBox else RectF(t.left, t.top, t.left + t.width, t.top + t.height)
    val l = screenX(box.left)
    val top = screenY(box.top)
    val r = screenX(box.right)
    val b = screenY(box.bottom)
    val touch = HANDLE_TOUCH * density
    val spots = arrayOf(
        floatArrayOf(l, top, 5f),
        floatArrayOf((l + r) / 2f, top, 4f),
        floatArrayOf(r, top, 6f),
        floatArrayOf(r, (top + b) / 2f, 2f),
        floatArrayOf(r, b, 10f),
        floatArrayOf((l + r) / 2f, b, 8f),
        floatArrayOf(l, b, 9f),
        floatArrayOf(l, (top + b) / 2f, 1f),
    )
    var best = 0
    var bestD = touch
    for (s in spots) {
        val d = hypot(sx - s[0], sy - s[1])
        if (d < bestD) {
            bestD = d
            best = s[2].toInt()
        }
    }
    return best
}

/** El texto tal como se está viendo: con el recuadro nuevo mientras se arrastra un borde. */
internal fun NoteCanvasView.shownText(t: NoteText): NoteText {
    val live = resizeText
    if (live !== t) return t
    return NoteText(resizeBox.left, resizeBox.top, resizeBox.width().coerceAtLeast(1f), resizeBox.height().coerceAtLeast(1f), t.text, t.size, t.color, t.font, t.clip)
}

internal fun NoteCanvasView.moveTextResize(sx: Float, sy: Float) {
    val t = resizeText ?: return
    if (!gestureMoved) {
        if (hypot(sx - gestureX, sy - gestureY) < TOUCH_SLOP * density) return
        gestureMoved = true
    }
    val x = camera.toWorldX(sx)
    val y = camera.toWorldY(sy)
    val minW = max(t.size * 2f, 48f)
    val minH = max(t.size * 1.3f, 28f)
    var l = t.left
    var r = t.left + t.width
    var top = t.top
    var b = t.top + t.height
    if (resizeEdge and 1 != 0) l = min(x, r - minW)
    if (resizeEdge and 2 != 0) r = max(x, l + minW)
    if (resizeEdge and 4 != 0) top = min(y, b - minH)
    if (resizeEdge and 8 != 0) b = max(y, top + minH)
    resizeBox.set(l, top, r, b)
    dry.zoomDirty = true
    dry.invalidate()
    listener?.onSelectionChanged()
}

internal fun NoteCanvasView.segmentDistance(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val dx = bx - ax
    val dy = by - ay
    val l2 = dx * dx + dy * dy
    val t = if (l2 == 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0f, 1f)
    return hypot(px - (ax + t * dx), py - (ay + t * dy))
}

internal fun NoteCanvasView.startGesture(kind: Int, id: Int, sx: Float, sy: Float) {
    removeCallbacks(merge)
    gesture = kind
    gesturePointer = id
    gestureX = sx
    gestureY = sy
    gestureMoved = false
    if (kind == RESIZE) {
        val t = selectedText ?: return
        resizeText = t
        resizeBox.set(t.left, t.top, t.left + t.width, t.top + t.height)
        resizeEdge = hitEdge
    }
}

internal fun NoteCanvasView.moveGesture(e: MotionEvent) {
    val i = e.findPointerIndex(gesturePointer)
    if (i < 0) return
    val sx = e.getX(i)
    val sy = e.getY(i)
    if (gesture == RESIZE) {
        moveTextResize(sx, sy)
        return
    }
    if (!gestureMoved) {
        if (hypot(sx - gestureX, sy - gestureY) < TOUCH_SLOP * density) return
        gestureMoved = true
        lift()
    }
    val l = lifted ?: return
    val b = l.bounds
    l.t = when (gesture) {
        MOVE -> Transform.translation((sx - gestureX) / camera.scale, (sy - gestureY) / camera.scale)
        SCALE -> {
            // Se agranda desde la esquina opuesta, sin deformar: cuenta cuánto avanzó el lápiz
            // a lo largo de la diagonal.
            val hx = b.width()
            val hy = b.height()
            val px = camera.toWorldX(sx) - b.left
            val py = camera.toWorldY(sy) - b.top
            val startX = camera.toWorldX(gestureX) - b.left
            val startY = camera.toWorldY(gestureY) - b.top
            val base = startX * hx + startY * hy
            if (base <= 0f) return
            val minA = MIN_SELECTION * density / camera.scale / max(max(hx, hy), 1f)
            Transform.scale(((px * hx + py * hy) / base).coerceIn(minA, MAX_SCALE), b.left, b.top)
        }
        else -> {
            // Gira alrededor del centro lo que giró el lápiz; cerca de un ángulo recto se pega.
            val cx = b.centerX()
            val cy = b.centerY()
            val a0 = atan2(camera.toWorldY(gestureY) - cy, camera.toWorldX(gestureX) - cx)
            val a1 = atan2(camera.toWorldY(sy) - cy, camera.toWorldX(sx) - cx)
            var angle = a1 - a0
            val quarter = (Math.PI / 2).toFloat()
            val nearest = Math.round(angle / quarter) * quarter
            if (abs(angle - nearest) < Math.toRadians(ROTATE_SNAP).toFloat()) angle = nearest
            Transform.rotation(angle, cx, cy)
        }
    }
    dry.invalidate()
    listener?.onSelectionChanged()
}

internal fun NoteCanvasView.endGesture() {
    if (gesture == RESIZE) {
        val moved = gestureMoved
        val t = resizeText
        gesturePointer = NONE
        gesture = NONE
        resizeText = null
        if (t != null && moved) {
            val w = resizeBox.width().coerceAtLeast(1f)
            val h = resizeBox.height().coerceAtLeast(1f)
            replaceSelectedText(NoteText(resizeBox.left, resizeBox.top, w, h, t.text, t.size, t.color, t.font, t.clip))
        } else {
            dry.invalidate()
        }
        return
    }
    gesturePointer = NONE
    gesture = NONE
    if (lifted != null) commitLift()
    // Un toque (sin arrastrar) sobre un audio o video elegido lo reproduce.
    if (!gestureMoved) mediaAt(camera.toWorldX(gestureX), camera.toWorldY(gestureY))?.let { listener?.onMediaTap(it) }
}

/** Saca lo elegido de la nota y lo graba aparte para arrastrarlo. */
internal fun NoteCanvasView.lift() {
    val sel = selection ?: return
    mergeFresh()
    val removed = listOfNotNull(
        removeFrom(strokes, sel.strokes), removeFrom(images, sel.images),
        removeFrom(texts, sel.texts), removeFrom(widgets, sel.widgets),
    )
    val b = RectF(sel.bounds)
    val node = RenderNode("tinta-seleccion").apply { clipToBounds = false }
    val left = floor(b.left).toInt()
    val top = floor(b.top).toInt()
    node.setPosition(left, top, ceil(b.right).toInt() + 1, ceil(b.bottom).toInt() + 1)
    val rc = node.beginRecording()
    rc.translate(-left.toFloat(), -top.toFloat())
    for (img in sel.images) ImageCache.get(img.file) {}?.let { Elements.drawImage(rc, img, it) }
    for (w in sel.widgets) dry.painter.draw(rc, w, dark) { f -> ImageCache.get(f) {} }
    val m = Matrix().apply { setScale(camera.scale, camera.scale) }
    InkDraw.use { r ->
        paintInk(sel.strokes) { s -> r.draw(rc, s.display(dark) ?: return@paintInk, m) }
    }
    for (t in sel.texts) Elements.drawText(rc, t, dry.textPaint, Appearance.ink(t.color, Tool.PEN, dark))
    node.endRecording()
    lifted = Lifted(removed, node, b)
    dry.strokesChanged()
    // También si sólo hay tinta: si no, la baldosa sigue mostrando el original hasta soltar.
    dry.damage(b)
}

/** Al soltar: si se movió, se arman las copias movidas; si no, todo vuelve a su lugar. */
internal fun NoteCanvasView.commitLift() {
    val l = lifted ?: return
    val sel = selection
    if (sel == null || l.t.isIdentity) {
        for (edit in l.removed.asReversed()) edit.undo()
        endLift()
        dry.strokesChanged()
        dry.damage(l.bounds)
        return
    }
    addTransformed(sel.strokes, sel.images, sel.texts, sel.widgets, l.t, l.removed)
}

internal fun NoteCanvasView.endLift() {
    lifted?.node?.discardDisplayList()
    lifted = null
    dry.invalidate()
}

/**
 * Agrega a la nota copias de esas cosas transformadas con `t` y las deja elegidas. `before`
 * son los cambios ya hechos que van en el mismo paso de deshacer (sacar los originales, al
 * mover). Las mallas se arman y los medios de otra nota se copian a esta en segundo plano;
 * mientras tanto, si se estaba arrastrando, se sigue viendo lo arrastrado.
 */
internal fun NoteCanvasView.addTransformed(
    source: List<InkStroke>,
    sourceImages: List<NoteImage>,
    sourceTexts: List<NoteText>,
    sourceWidgets: List<Widget>,
    t: Transform,
    before: List<History.Edit>,
    copies: Boolean = false,
) {
    val dir = mediaDir
    val task = FutureTask(Callable {
        val moved = Work.map(source) { it.transformedBuilt(t) }
        // Una copia no es la misma línea: borrar la copia no tiene que borrar el original.
        if (copies) {
            val renamed = HashMap<Long, Long>()
            for (s in moved) if (s.group != 0L) s.group = renamed.getOrPut(s.group) { InkStroke.newGroup() }
        }
        InkDraw.warmNow(moved)
        val movedImages = sourceImages.map { i -> i.transformed(t).let { if (dir != null) it.withFile(NoteStore.copyMedia(it.file, dir)) else it } }
        val movedWidgets = sourceWidgets.map { w -> w.transformed(t).let { if (dir != null) it.withFiles { f -> NoteStore.copyMedia(f, dir) } else it } }
        Added(moved, movedImages, sourceTexts.map { it.transformed(t) }, movedWidgets)
    })
    val oldBounds = lifted?.bounds
    val p = Pending(task) { a ->
        strokes.addAll(a.strokes)
        images.addAll(a.images)
        texts.addAll(a.texts)
        widgets.addAll(a.widgets)
        val edits = ArrayList(before)
        if (a.strokes.isNotEmpty()) edits.add(History.Add(strokes, a.strokes))
        if (a.images.isNotEmpty()) edits.add(History.Add(images, a.images))
        if (a.texts.isNotEmpty()) edits.add(History.Add(texts, a.texts))
        if (a.widgets.isNotEmpty()) edits.add(History.Add(widgets, a.widgets))
        if (!copies) separateMoved(a.strokes)?.let(edits::add)
        endLift()
        listener?.onEdited(History.Group(edits))
        selection = Selection(a.strokes, a.images, a.texts, a.widgets)
        dry.strokesChanged()
        selection?.let { dry.damage(it.bounds) }
        oldBounds?.let { dry.damage(it) }
    }
    pending = p
    selectionWork.execute {
        task.run()
        post { complete(p) }
    }
}

internal fun NoteCanvasView.complete(p: Pending) {
    if (pending !== p) return
    pending = null
    val added = runCatching { p.task.get() }.getOrElse {
        shifting = false
        // No debería pasar: si no se pudieron armar, lo sacado vuelve a su lugar.
        lifted?.let { l -> for (edit in l.removed.asReversed()) edit.undo() }
        endLift()
        dry.strokesChanged()
        return
    }
    p.apply(added)
}

internal fun <T> NoteCanvasView.removeFrom(list: MutableList<T>, items: List<T>): History.Remove<T>? {
    if (items.isEmpty()) return null
    val chosen = Collections.newSetFromMap(IdentityHashMap<T, Boolean>()).apply { addAll(items) }
    return History.removeAt(list, list.indices.filter { list[it] in chosen })
}

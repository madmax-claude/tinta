package com.octavio.tinta.canvas

import android.graphics.Canvas
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import com.octavio.tinta.model.History
import com.octavio.tinta.model.InkStroke
import com.octavio.tinta.model.NoteText
import com.octavio.tinta.model.Transform
import com.octavio.tinta.model.Work
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import com.octavio.tinta.canvas.NoteCanvasView.Added
import com.octavio.tinta.canvas.NoteCanvasView.Companion.FLIP_ARM_DP
import com.octavio.tinta.canvas.NoteCanvasView.Companion.FLIP_COMMIT_DP
import com.octavio.tinta.canvas.NoteCanvasView.Companion.FLIP_FOLLOW
import com.octavio.tinta.canvas.NoteCanvasView.Flip
import com.octavio.tinta.canvas.NoteCanvasView.FlipAnim
import com.octavio.tinta.canvas.NoteCanvasView.Mode
import com.octavio.tinta.canvas.NoteCanvasView.Companion.NONE
import com.octavio.tinta.canvas.NoteCanvasView.Companion.PULL_ADD_DP
import com.octavio.tinta.canvas.NoteCanvasView.Companion.PULL_RESIST
import com.octavio.tinta.canvas.NoteCanvasView.Companion.PULL_REST_DP
import com.octavio.tinta.canvas.NoteCanvasView.Pending
import com.octavio.tinta.canvas.NoteCanvasView.Companion.TAP_MS
import com.octavio.tinta.canvas.NoteCanvasView.Companion.WARM_NOW_LIMIT
import com.octavio.tinta.canvas.NoteCanvasView.Companion.selectionWork

// Hojas: pasar de hoja con dos dedos y tirar para agregar una.
// Funciones de NoteCanvasView: el estado sigue en la clase.

internal fun NoteCanvasView.cancelFlipAnim() {
    flipAnim = null
    removeCallbacks(flipTick)
}

internal fun NoteCanvasView.beginFlip() {
    if (!pages.paged || fingers.size < 2) return
    cancelFlipAnim()
    var sx = 0f
    var sy = 0f
    for (p in fingers.values) {
        sx += p.x
        sy += p.y
    }
    val n = fingers.size
    val cx = sx / n
    val cy = sy / n
    var span = 0f
    for (p in fingers.values) span += hypot(p.x - cx, p.y - cy)
    flip = Flip(currentPage(), camera.tx, camera.ty, camera.zoom, cx, cy, span.coerceAtLeast(1f))
}

/**
 * Dos dedos en el sentido de las hojas: la vista sigue el dedo y, al soltar, pasa a la de al
 * lado. Un pellizco sigue siendo zoom. Devuelve true si este movimiento ya es un pase de hoja.
 */
internal fun NoteCanvasView.trackFlip(n: Int, nx: Float, ny: Float, span: Float): Boolean {
    val f = flip ?: return false
    if (n >= 3) {
        f.pinch = true
        if (pull > 0f) resetPull()
        return false
    }
    if (f.pinch) return false
    val along = if (pages.horizontal) nx - f.x0 else ny - f.y0
    val across = if (pages.horizontal) ny - f.y0 else nx - f.x0
    val now = System.nanoTime()
    val dt = (now - f.lastNs) / 1e9f
    if (dt > 0.004f) {
        f.velocity = (along - f.along) / dt
        f.lastNs = now
    }
    f.along = along
    val ratio = span / f.span0
    val pinching = ratio > 1.07f || ratio < 0.93f
    if (!f.decided) {
        if (pinching) {
            f.pinch = true
            return false
        }
        if (abs(along) > FLIP_ARM_DP * density && abs(along) > abs(across) * 1.2f) f.decided = true
        else return false
    }
    // Hacia adelante desde la última hoja no hay a dónde pasar: cuesta, y aparece el «+».
    if (along < 0f && f.page >= pageCount - 1) {
        if (pull <= 0f) pullLimit = min(endOnScreen(f.tx, f.ty), restLimit())
        pull = -along
        updatePullArmed()
        val back = -pull * PULL_RESIST
        if (pages.horizontal) camera.set(f.tx + back, f.ty, f.zoom) else camera.set(f.tx, f.ty + back, f.zoom)
        return true
    }
    if (pull > 0f) resetPull()
    val pagePx = pages.step * camera.scale
    val follow = along.coerceIn(-pagePx * FLIP_FOLLOW, pagePx * FLIP_FOLLOW)
    if (pages.horizontal) camera.set(f.tx + follow, f.ty, f.zoom) else camera.set(f.tx, f.ty + follow, f.zoom)
    return true
}

internal fun NoteCanvasView.finishFlip() {
    val f = flip ?: return
    flip = null
    val pulled = pull > 0f
    val adding = pulled && pullArmed
    if (pulled) resetPull()
    if (!f.decided || f.pinch || !pages.paged) return
    // Se tiró hasta llenar el «+»: una hoja nueva, y se pasa a ella.
    if (adding) addBlankPage()
    val pagePx = pages.step * camera.scale
    val threshold = min(FLIP_COMMIT_DP * density, pagePx * 0.18f)
    val fling = abs(f.velocity) > 1400f
    val next = f.along < -threshold || (fling && f.velocity < -700f && f.along < 0f)
    val prev = f.along > threshold || (fling && f.velocity > 700f && f.along > 0f)
    val target = when {
        adding -> f.page + 1
        pulled -> f.page
        next -> (f.page + 1).coerceAtMost(pageCount - 1)
        prev -> (f.page - 1).coerceAtLeast(0)
        else -> f.page
    }
    if (target != f.page) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    val delta = (pages.pageStart(f.page) - pages.pageStart(target)) * (f.zoom * density)
    val x1 = if (pages.horizontal) f.tx + delta else f.tx
    val y1 = if (pages.horizontal) f.ty else f.ty + delta
    startFlipAnim(camera.tx, camera.ty, x1, y1)
}

internal fun NoteCanvasView.startFlipAnim(x0: Float, y0: Float, x1: Float, y1: Float) {
    if (x0 == x1 && y0 == y1) {
        flipAnim = null
        listener?.onViewportChanged()
        dry.invalidate()
        return
    }
    flipAnim = FlipAnim(x0, y0, x1, y1, System.nanoTime())
    postOnAnimation(flipTick)
}

/** Una franja suave en el borde por donde entra la hoja. Una sola recta por cuadro. */
internal fun NoteCanvasView.drawFlipShade(canvas: Canvas) {
    if (!pages.paged) return
    val drag = flip?.takeIf { it.decided && !it.pinch }
    val anim = flipAnim
    if (drag == null && anim == null) return
    val pagePx = (pages.step * camera.scale).coerceAtLeast(1f)
    val along = if (anim != null) {
        val axis = if (pages.horizontal) camera.tx else camera.ty
        val target = if (pages.horizontal) anim.x1 else anim.y1
        axis - target
    } else {
        drag?.along ?: 0f
    }
    val forward = if (anim != null) {
        if (pages.horizontal) anim.x1 < anim.x0 else anim.y1 < anim.y0
    } else {
        along < 0f
    }
    val mag = (abs(along) / pagePx).coerceIn(0f, FLIP_FOLLOW) / FLIP_FOLLOW
    if (mag < 0.02f) return
    val depth = 28f * density * mag
    flipShade.color = ((48 * mag).toInt().coerceIn(0, 48) shl 24)
    val next = forward
    val w = width.toFloat()
    val h = height.toFloat()
    if (pages.horizontal) {
        if (next) canvas.drawRect(w - depth, 0f, w, h, flipShade) else canvas.drawRect(0f, 0f, depth, h, flipShade)
    } else if (next) {
        canvas.drawRect(0f, h - depth, w, h, flipShade)
    } else {
        canvas.drawRect(0f, 0f, w, depth, flipShade)
    }
}

/** El final de la última hoja en pantalla (abajo, o a la derecha en un cuaderno). */
internal fun NoteCanvasView.endOnScreen(tx: Float = camera.tx, ty: Float = camera.ty): Float {
    val last = (pageCount - 1).coerceAtLeast(0)
    return if (pages.horizontal) tx + (pages.pageLeft(last) + pages.width) * camera.scale
    else ty + (pages.pageTop(last) + pages.height) * camera.scale
}

/** Dónde descansa el final de la última hoja: un poco antes del borde de la pantalla. */
internal fun NoteCanvasView.restLimit(): Float = (if (pages.horizontal) width else height) - PULL_REST_DP * density

/**
 * Un movimiento `d` de un dedo sobre el eje de las hojas: devuelve cuánto se corre la vista. Libre
 * hasta que el final de la última hoja llega a su lugar; más allá, cuesta y cuenta como tirón.
 */
internal fun NoteCanvasView.pullStep(d: Float): Float {
    val end = endOnScreen()
    if (pull <= 0f) {
        if (d >= 0f) return d
        val limit = min(restLimit(), end)
        val next = end + d
        if (next >= limit) return d
        pullLimit = limit
        pull = limit - next
        updatePullArmed()
        return (limit - pull * PULL_RESIST) - end
    }
    pull -= d
    if (pull <= 0f) {
        // Volvió: lo que sobra se mueve libre.
        val free = -pull
        resetPull()
        return pullLimit + free - end
    }
    updatePullArmed()
    return (pullLimit - pull * PULL_RESIST) - end
}

internal fun NoteCanvasView.updatePullArmed() {
    val armed = pull >= PULL_ADD_DP * density
    if (armed && !pullArmed) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    pullArmed = armed
    pullLayer.invalidate()
}

/** Deja de tirar y pone la vista enseguida donde descansa la última hoja (sin animar: empieza otro gesto). */
internal fun NoteCanvasView.dropPull() {
    val delta = pullLimit - endOnScreen()
    resetPull()
    if (pages.horizontal) camera.set(camera.tx + delta, camera.ty, camera.zoom) else camera.set(camera.tx, camera.ty + delta, camera.zoom)
    dry.invalidate()
}

/** Deja de tirar sin mover la vista. */
internal fun NoteCanvasView.resetPull() {
    pull = 0f
    pullArmed = false
    pullLayer.invalidate()
}

/** Al soltar: con el «+» lleno agrega una hoja y la muestra; si no, la vista vuelve a su lugar. */
internal fun NoteCanvasView.finishPull(commit: Boolean = pullArmed) {
    if (pull <= 0f) return
    val limit = pullLimit
    resetPull()
    if (!pages.paged) return
    val tx0 = camera.tx
    val ty0 = camera.ty
    if (!commit) {
        val delta = limit - endOnScreen()
        if (pages.horizontal) startFlipAnim(tx0, ty0, tx0 + delta, ty0) else startFlipAnim(tx0, ty0, tx0, ty0 + delta)
        return
    }
    val k = pageCount
    addBlankPage()
    // La hoja nueva a la vista, al mismo zoom: centrada si entra, si no desde su comienzo.
    val s = camera.scale
    val pad = 12 * density
    if (pages.horizontal) {
        val x1 = if (pages.width * s <= width) (width - pages.width * s) / 2 - pages.pageLeft(k) * s else pad - pages.pageLeft(k) * s
        startFlipAnim(tx0, ty0, x1, ty0)
    } else {
        val y1 = if (pages.height * s <= height) (height - pages.height * s) / 2 - pages.pageTop(k) * s else pad - pages.pageTop(k) * s
        startFlipAnim(tx0, ty0, tx0, y1)
    }
}

/** Una hoja en blanco más al final (se puede deshacer). */
internal fun NoteCanvasView.addBlankPage() {
    finishPending()
    setPages(pages.copy(minPages = pageCount + 1), pages)
    dry.invalidate()
}

/**
 * Cambia de hoja lo que está escrito: cada cosa (por la hoja donde cae su centro) va a la hoja
 * `newPage(p)`, o se borra si da null. Lo que no cambia de hoja no se toca. Con `copyFrom`, lo
 * de esas hojas se queda y además se copia a `newPage`. Las copias corridas se arman en segundo
 * plano; mientras tanto no se puede escribir.
 */
internal fun NoteCanvasView.remapPages(
    newCount: Int,
    onDone: () -> Unit,
    copyFrom: Set<Int> = emptySet(),
    fillPaper: Pair<Int, Int>? = null,
    newPage: (Int) -> Int?,
) {
    if (shifting) return
    finishPending()
    clearSelection()
    mergeFresh()
    val old = pages
    val sideways = old.horizontal
    fun shift(x: Float, y: Float): Float? {
        val p = old.pageOf(x, y)
        if (p < 0 || p in copyFrom) return 0f
        val q = newPage(p) ?: return null
        return (q - p) * old.step
    }
    fun copyOf(x: Float, y: Float): Float? {
        val p = old.pageOf(x, y)
        if (p !in copyFrom || p < 0) return null
        val q = newPage(p) ?: return null
        val d = (q - p) * old.step
        return if (d == 0f) null else d
    }
    val movedStrokes = ArrayList<Pair<InkStroke, Float>>()
    val goneStrokes = ArrayList<InkStroke>()
    val copiedStrokes = ArrayList<Pair<InkStroke, Float>>()
    for (st in strokes) {
        if (st.left.isNaN()) continue
        val midX = (st.left + st.right) / 2
        val midY = (st.top + st.bottom) / 2
        val d = shift(midX, midY)
        if (d == null) goneStrokes.add(st) else if (d != 0f) movedStrokes.add(st to d)
        copyOf(midX, midY)?.let { copiedStrokes.add(st to it) }
    }
    fun <T> split(items: List<T>, x: (T) -> Float, y: (T) -> Float): Triple<List<Pair<T, Float>>, List<T>, List<Pair<T, Float>>> {
        val moved = ArrayList<Pair<T, Float>>()
        val gone = ArrayList<T>()
        val copied = ArrayList<Pair<T, Float>>()
        for (it in items) {
            val d = shift(x(it), y(it))
            if (d == null) gone.add(it) else if (d != 0f) moved.add(it to d)
            val copy = copyOf(x(it), y(it))
            if (copy != null) copied.add(it to copy)
        }
        return Triple(moved, gone, copied)
    }
    val (movedImages, goneImages, copiedImages) = split(images, { it.centerX }, { it.centerY })
    val (movedTexts, goneTexts, copiedTexts) = split(texts, { Elements.textBounds(it).centerX() }, { Elements.textBounds(it).centerY() })
    val (movedWidgets, goneWidgets, copiedWidgets) = split(widgets, { it.centerX }, { it.centerY })
    val new = old.remapSheets(max(1, newCount), newPage, copyFrom, fillPaper)
    shifting = true
    val bulk = movedStrokes.size + copiedStrokes.size > WARM_NOW_LIMIT
    fun slide(d: Float) = Transform.translation(if (sideways) d else 0f, if (sideways) 0f else d)
    val task = FutureTask(Callable {
        val strokesCopy = Work.map(movedStrokes) { (st, d) -> st.transformedBuilt(slide(d)) }
        val strokesDup = Work.map(copiedStrokes) { (st, d) -> st.transformedBuilt(slide(d)) }
        // Una copia no es la misma línea: borrar una no tiene que borrar la otra.
        val renamed = HashMap<Long, Long>()
        for (s in strokesDup) if (s.group != 0L) s.group = renamed.getOrPut(s.group) { InkStroke.newGroup() }
        val built = strokesCopy + strokesDup
        // Muchos trazos: las mallas de Android se calientan después, de a poco.
        if (!bulk) InkDraw.warmNow(built)
        Added(
            built,
            movedImages.map { (i, d) -> i.transformed(slide(d)) } + copiedImages.map { (i, d) -> i.transformed(slide(d)) },
            movedTexts.map { (t, d) -> t.transformed(slide(d)) } + copiedTexts.map { (t, d) -> t.transformed(slide(d)) },
            movedWidgets.map { (w, d) -> w.transformed(slide(d)) } + copiedWidgets.map { (w, d) -> w.transformed(slide(d)) },
        )
    })
    val p = Pending(task) { a ->
        val edits = listOfNotNull(
            removeFrom(strokes, movedStrokes.map { it.first } + goneStrokes),
            removeFrom(images, movedImages.map { it.first } + goneImages),
            removeFrom(texts, movedTexts.map { it.first } + goneTexts),
            removeFrom(widgets, movedWidgets.map { it.first } + goneWidgets),
        ).toMutableList<History.Edit>()
        strokes.addAll(a.strokes)
        images.addAll(a.images)
        texts.addAll(a.texts)
        widgets.addAll(a.widgets)
        if (a.strokes.isNotEmpty()) edits.add(History.Add(strokes, a.strokes))
        if (a.images.isNotEmpty()) edits.add(History.Add(images, a.images))
        if (a.texts.isNotEmpty()) edits.add(History.Add(texts, a.texts))
        if (a.widgets.isNotEmpty()) edits.add(History.Add(widgets, a.widgets))
        // Una línea a rayas que cruzaba el lugar de la hoja nueva queda en dos.
        a.strokes.mapNotNullTo(HashSet()) { it.group.takeIf { g -> g != 0L } }.takeIf { it.isNotEmpty() }?.let { g ->
            splitBrokenLines(g)?.let(edits::add)
        }
        edits.add(History.Change({ setPages(old, null) }, { setPages(new, null) }))
        setPages(new, null)
        listener?.onEdited(History.Group(edits))
        shifting = false
        dry.strokesChanged()
        elementsChanged()
        if (bulk) InkDraw.warm(a.strokes) { false }
        onDone()
    }
    pending = p
    selectionWork.execute {
        task.run()
        post { complete(p) }
    }
}

internal fun NoteCanvasView.textTapHit(e: MotionEvent, i: Int, canceled: Boolean): NoteText? {
    if (canceled || placingText || mode != Mode.PEN || penMoved || shape != null) return null
    if (e.eventTime - penDownAt >= TAP_MS) return null
    return textAt(inX(e.getX(i)), inY(e.getY(i)))
}

internal fun NoteCanvasView.startTextFrame(sx: Float, sy: Float, pointer: Int) {
    framePointer = pointer
    frameFromX = camera.toWorldX(sx)
    frameFromY = camera.toWorldY(sy)
    textFrame = RectF(frameFromX, frameFromY, frameFromX, frameFromY)
    dry.invalidate()
}

internal fun NoteCanvasView.moveTextFrame(sx: Float, sy: Float) {
    val x = camera.toWorldX(sx)
    val y = camera.toWorldY(sy)
    textFrame?.set(min(frameFromX, x), min(frameFromY, y), max(frameFromX, x), max(frameFromY, y))
    dry.invalidate()
}

internal fun NoteCanvasView.endTextFrame(canceled: Boolean) {
    framePointer = NONE
    val r = textFrame
    textFrame = null
    dry.invalidate()
    if (canceled || r == null || !placingText) return
    val minWorld = 28f * density / camera.scale.coerceAtLeast(0.01f)
    val box = RectF(r)
    if (box.width() < minWorld || box.height() < minWorld) {
        val cx = box.centerX()
        val cy = box.centerY()
        box.set(cx - 110f, cy - 40f, cx + 110f, cy + 40f)
    } else {
        if (box.height() < 36f) {
            val cy = box.centerY()
            box.top = cy - 18f
            box.bottom = cy + 18f
        }
        if (box.width() < 48f) {
            val cx = box.centerX()
            box.left = cx - 24f
            box.right = cx + 24f
        }
    }
    listener?.onTextFrame(box)
}

internal fun NoteCanvasView.cancelTextFrame() {
    if (framePointer == NONE && textFrame == null) return
    framePointer = NONE
    textFrame = null
    dry.invalidate()
}

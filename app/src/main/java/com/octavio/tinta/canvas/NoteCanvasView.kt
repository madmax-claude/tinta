package com.octavio.tinta.canvas

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.Build
import android.util.AttributeSet
import android.view.FrameMetrics
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.Window
import android.widget.FrameLayout
import android.widget.OverScroller
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.brush.Brush
import androidx.ink.brush.InputToolType
import androidx.ink.geometry.AffineTransform
import androidx.ink.geometry.ImmutableBox
import androidx.ink.geometry.ImmutableSegment
import androidx.ink.geometry.ImmutableVec
import androidx.ink.geometry.MutableBox
import androidx.ink.geometry.MutableSegment
import androidx.ink.geometry.MutableVec
import androidx.ink.geometry.Intersection.intersects
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import androidx.input.motionprediction.MotionEventPredictor
import com.octavio.tinta.Diag
import com.octavio.tinta.R
import com.octavio.tinta.input.FingerAdmit
import com.octavio.tinta.input.FingerUndoGesture
import com.octavio.tinta.input.StylusButtonClicks
import com.octavio.tinta.model.Appearance
import com.octavio.tinta.model.Background
import com.octavio.tinta.storage.VistaCache
import com.octavio.tinta.model.Clipboard
import com.octavio.tinta.model.Cut
import com.octavio.tinta.model.Dash
import com.octavio.tinta.model.History
import com.octavio.tinta.model.InkStroke
import com.octavio.tinta.model.paintInk
import com.octavio.tinta.model.Figure2D
import com.octavio.tinta.model.Graph2D
import com.octavio.tinta.model.Graph3D
import com.octavio.tinta.model.Lasso
import com.octavio.tinta.model.LassoFilter
import com.octavio.tinta.model.Media
import com.octavio.tinta.model.NoteImage
import com.octavio.tinta.model.NoteText
import com.octavio.tinta.model.PageLayout
import com.octavio.tinta.model.Pen
import com.octavio.tinta.model.Shapes
import com.octavio.tinta.model.Solid
import com.octavio.tinta.model.Tool
import com.octavio.tinta.model.Transform
import com.octavio.tinta.model.Viewport
import com.octavio.tinta.model.Widget
import com.octavio.tinta.model.Work
import com.octavio.tinta.storage.NoteStore
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Lienzo infinito, o de hojas una debajo de otra. El lápiz (y el mouse, útil en el emulador)
 * escribe; los dedos mueven y hacen zoom. Los trazos en curso los dibuja [InProgressStrokesView]
 * con baja latencia. El resaltador va debajo de la pluma y del marcador: su trazo en curso está
 * entre el papel y la capa de tinta. La pluma, al terminar, queda primero como trazo fresco y,
 * cuando descansa, en su capa; el resaltador pasa directo a las baldosas.
 *
 * Con el lápiz quieto: al empezar, después de medio segundo pasa a borrar; al final de un trazo, el
 * trazo se cambia por la figura que se quiso hacer ([Shapes]), que sigue al lápiz hasta levantarlo.
 *
 * Con el lazo se rodea lo que se quiere elegir; lo elegido se mueve arrastrándolo y se agranda con
 * la manija de la esquina. Mientras se arrastra, lo elegido sale de la nota y se dibuja aparte,
 * grabado una vez en un [RenderNode]; al soltar, se arman las copias movidas en segundo plano.
 */
class NoteCanvasView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    FrameLayout(context, attrs) {

    enum class Mode { PEN, ERASER, LASSO, LASER, CAPTURE }

    interface Listener {
        fun onStrokesAdded(strokes: List<InkStroke>)

        /** Trazos que el borrador ya sacó de [strokes], con su índice en el momento de sacarlos. */
        fun onStrokesErased(removed: List<Pair<Int, InkStroke>>)

        /** Un cambio que el lienzo ya hizo en las listas de la nota (mover o borrar lo elegido). */
        fun onEdited(edit: History.Edit)

        fun onViewportChanged()

        /** Cambió lo elegido con el lazo, o su lugar en la pantalla. */
        fun onSelectionChanged() = Unit

        /** Un toque del botón lateral: al borrador, o de vuelta al primer lápiz. */
        fun onStylusButtonClick() = Unit

        /** Toque corto con dos dedos, sin moverlos: deshacer. */
        fun onFingerUndo() = Unit

        /** Toque corto con tres dedos, sin moverlos: rehacer. */
        fun onFingerRedo() = Unit

        /** Tocaron un audio o un video: hay que reproducirlo. */
        fun onMediaTap(media: Media) = Unit

        /** Cambiaron las hojas desde el lienzo (agregar o borrar una, o deshacerlo). */
        fun onPagesChanged(pages: PageLayout) = Unit

        /** Cambió cuántas hojas se muestran (se escribió en la última, se agregó una…). */
        fun onPageCountChanged(count: Int) = Unit

        /** Se prendió, apagó o movió la lupa (para ubicar sus botones). */
        fun onZoomChanged() = Unit

        /**
         * Con el lazo, se mantuvo apretado (lápiz o dedo) en un lugar vacío: (sx, sy) en la
         * pantalla del lienzo y (wx, wy) en el mundo, para ofrecer pegar ahí.
         */
        fun onLassoLongPress(sx: Float, sy: Float, wx: Float, wy: Float) = Unit

        /** Se eligió con la herramienta de captura el rectángulo `world` (del mundo). */
        fun onCaptureArea(world: RectF) = Unit

        /** Empezó otra captura o se borró la elegida: sacar sus opciones. */
        fun onCaptureCleared() = Unit

        /** Se dibujó el recuadro donde va a escribirse con el teclado. */
        fun onTextFrame(world: RectF) = Unit

        /** Dos toques sobre un texto: editarlo. */
        fun onTextDoubleTap(text: NoteText) = Unit
    }

    /** Con la herramienta de texto: el próximo trazo dibuja el recuadro, no tinta. */
    var placingText = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) cancelTextFrame()
        }

    val camera = Camera(resources.displayMetrics.density)
    var listener: Listener? = null

    /** La foto guardada no alcanza este zoom: hay que armar las mallas. */
    var onNeedMeshes: (() -> Unit)? = null

    /** La lista de la nota abierta; el borrador y el lazo la modifican directamente. */
    var strokes: MutableList<InkStroke> = mutableListOf()
        set(value) {
            field = value
            fresh.clear()
            selection = null
            dry.reset()
        }

    /** Imágenes y textos de la nota; el lazo también los mueve. */
    var images: MutableList<NoteImage> = mutableListOf()
        set(value) {
            field = value
            elementsChanged()
        }
    var texts: MutableList<NoteText> = mutableListOf()
        set(value) {
            field = value
            elementsChanged()
        }

    /** Gráficos, figuras, audios y videos de la nota. */
    var widgets: MutableList<Widget> = mutableListOf()
        set(value) {
            field = value
            elementsChanged()
        }

    /** La carpeta de medios de la nota: lo que se pega de otra nota se copia acá. */
    var mediaDir: File? = null

    var paperStyle = Background.GRID
        set(value) {
            field = value
            elementsChanged()
        }

    /**
     * El diseño propio de la nota ([Background.CUSTOM]), decodificado sin GPU: también se dibuja en
     * bitmaps. Para cambiarlo se pone otro; el anterior no se recicla (puede estar dibujándose).
     */
    var design: android.graphics.Bitmap? = null
        set(value) {
            if (field === value) return
            field = value
            dry.setDesign(value)
            elementsChanged()
        }

    /** Color de la hoja de la nota (null: el de siempre). */
    var paperColor: Int? = null
        set(value) {
            if (field == value) return
            field = value
            dry.setPaperColor(value)
            elementsChanged()
        }

    /** Hojas de la nota; sin tamaño, la nota es infinita. */
    var pages = PageLayout()
        set(value) {
            if (field == value) return
            field = value
            dry.contentChanged()
            elementsChanged()
        }

    /** Hojas que se muestran ahora: hasta la última escrita y una en blanco. */
    val pageCount get() = dry.pageCount

    var dark = false
        set(value) {
            if (field == value) return
            field = value
            dry.darkChanged()
        }

    /** Lápiz elegido en la barra. */
    var pen = Pen.DEFAULTS[0]

    /** Qué hace el lápiz: escribir, borrar o elegir con el lazo. */
    var mode = Mode.PEN
        set(value) {
            if (field == value) return
            if (field == Mode.LASSO) clearSelection()
            if (field == Mode.LASER) laser.clear()
            if (field == Mode.CAPTURE) clearCapture()
            field = value
            setCursor(hover?.takeIf { wantsEraserNow() })
        }

    /** Radio del borrador en dp de pantalla. */
    var eraserRadius = 12f

    /** El borrador saca sólo la parte del trazo que toca, en vez del trazo entero. */
    var partialErase = false

    /** Mantener la punta quieta medio segundo (500 ms) pasa a borrar hasta soltar. */
    var holdToErase = true

    /** Mantener el lápiz quieto al final de un trazo lo cambia por la figura más parecida. */
    var holdForShapes = true

    /** Toque con dos dedos deshace; con tres, rehace. */
    var fingerUndo = true

    var lassoFilter = LassoFilter()

    internal val density = resources.displayMetrics.density
    internal val dry = DryLayer(context)
    /** Resaltador en curso: debajo de la pluma ya escrita. */
    internal val wetUnder = InProgressStrokesView(context)
    /** Pluma y marcador ya terminados, encima del resaltador. */
    private val ink = InkLayer(context)
    /** Pluma o marcador en curso: encima de todo lo escrito. */
    internal val wetPen = InProgressStrokesView(context)
    /** Capa que tiene el trazo que se está haciendo ahora. */
    internal var strokeWet: InProgressStrokesView? = null
    internal val predictor = MotionEventPredictor.newInstance(this)
    internal val scratch = Matrix()
    /** Con qué lápiz se empezó cada trazo en curso (su color real, no el de pantalla). */
    internal val strokePens = HashMap<InProgressStrokeId, Pen>()

    /** Trazos terminados que todavía no están en las baldosas: siempre los últimos de [strokes]. */
    private val fresh = ArrayList<InkStroke>()
    internal val merge = Runnable { mergeFresh() }

    internal var penPointer = NONE
    internal var penDownAt = 0L

    /** El dedo que puede ser un toque, con dónde y cuándo se apoyó. */
    internal var tapPointer = NONE
    internal var tapX = 0f
    internal var tapY = 0f
    internal var tapAt = 0L
    internal var penStroke: InProgressStrokeId? = null
    internal var erasing = false
    internal val erased = ArrayList<Pair<Int, InkStroke>>()
    internal var eraseX = 0f
    internal var eraseY = 0f

    /**
     * Muestras del borrador en el evento en curso, en el mundo. Se reutilizan: un arrastre no arma
     * una lista nueva por cada punto histórico.
     */
    internal var eraseXs = FloatArray(64)
    internal var eraseYs = FloatArray(64)

    /** Caja y segmento de la goma, rellenados en cada prueba para no crear objetos por muestra. */
    internal val eraseCenter = MutableVec()
    internal val eraseBox = MutableBox()
    internal val eraseSegment = MutableSegment()

    /** Línea recta en curso (resaltador recto), en el mundo, con su vista previa. */
    internal var lineStart: PointF? = null
    internal var linePreview: InkStroke? = null

    /** Dedos apoyados que mueven la vista, con su última posición en pantalla. */
    internal val fingers = LinkedHashMap<Int, PointF>()

    /** Toque quieto de dos o tres dedos. El margen es el de un toque, así no pelea con el zoom. */
    internal val fingerUndoGesture = FingerUndoGesture(TAP_SLOP * density, TAP_MS)

    /** Última vez que se vio el lápiz apoyado o cerca de la pantalla, para rechazar la palma. */
    internal var lastPenSeen = 0L

    /** Dónde se vio esa punta, para no tomar como dedo la mano pegada al lápiz. */
    internal var palmTipX = Float.NaN
    internal var palmTipY = Float.NaN

    /** Un dedo solo, con el lápiz cerca, espera acá hasta que llegue otro. */
    internal val fingerAdmit = FingerAdmit()

    /** Dónde está el lápiz sin apoyar, o null si no está cerca. Siempre el mismo objeto. */
    private val hoverPoint = PointF()
    internal var hover: PointF? = null

    /** Posición del cursor del borrador en pantalla, o null si no se muestra. */
    internal val cursorPoint = PointF()
    internal var cursor: PointF? = null

    /** Radio (dp) con el que se pintó el círculo, para volver a pintarlo si cambia. */
    internal var cursorRadius = 0f

    /** Capa transparente: sólo el círculo. Encima de la tinta y debajo del trazo en curso. */
    internal val cursorLayer = CursorLayer(context)

    /** El «+» para agregar una hoja al tirar más allá de la última (ver [pull]). */
    internal val pullLayer = PullLayer(context)

    // --- La vista sola: sigue deslizándose al soltar los dedos, y va animada a otro lugar ---

    /** La velocidad de los dedos, para seguir deslizando al soltarlos. */
    internal val velocity: VelocityTracker = VelocityTracker.obtain()
    internal val scroller = OverScroller(context)
    internal val maxFling = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
    internal var flinging = false
    internal var flingX = 0
    internal var flingY = 0

    /** Cuándo hubo dos dedos o más por última vez: soltar justo después de un pellizco no desliza. */
    internal var multiAt = 0L

    /** Un movimiento animado de la cámara: de (tx0, ty0, s0) a (tx1, ty1, s1). */
    internal class Glide(val tx0: Float, val ty0: Float, val s0: Float, val tx1: Float, val ty1: Float, val s1: Float, val t0: Long)

    internal var glide: Glide? = null
    private val glidePose = FloatArray(3)
    internal val range = FloatArray(2)
    private val ahead = FloatArray(2)
    internal val prefetchView = RectF()

    /** La vista se mueve sola: no se graban baldosas, como con los dedos. */
    internal val cameraMoving get() = flinging || glide != null

    internal val flingTick: Runnable = Runnable {
        if (!flinging) return@Runnable
        val running = scroller.computeScrollOffset()
        val x = scroller.currX
        val y = scroller.currY
        if (x != flingX || y != flingY) {
            camera.pan((x - flingX).toFloat(), (y - flingY).toFloat())
            flingX = x
            flingY = y
            cameraStepped()
        }
        if (running && !scroller.isFinished) {
            CameraMotion.lookAhead((scroller.finalX - x).toFloat(), (scroller.finalY - y).toFloat(), scroller.currVelocity, LOOK_AHEAD_S, ahead)
            prefetchImages(camera.tx + ahead[0], camera.ty + ahead[1], camera.scale)
            postOnAnimation(flingTick)
        } else {
            flinging = false
            cameraSettled()
        }
    }

    internal val glideTick: Runnable = Runnable {
        val g = glide ?: return@Runnable
        val t = ((System.nanoTime() - g.t0) / GLIDE_NS.toFloat()).coerceIn(0f, 1f)
        CameraMotion.between(g.tx0, g.ty0, g.s0, g.tx1, g.ty1, g.s1, CameraMotion.easeOut(t), width.toFloat(), height.toFloat(), glidePose)
        if (t >= 1f) camera.place(g.tx1, g.ty1, g.s1) else camera.place(glidePose[0], glidePose[1], glidePose[2])
        cameraStepped()
        if (t < 1f) {
            postOnAnimation(glideTick)
        } else {
            glide = null
            cameraSettled()
        }
    }

    // --- Doble toque e imán del zoom ---

    /** Cuándo se levantó el dedo del último toque suelto (en un lugar vacío) y dónde, para el doble toque. */
    internal var fingerTapAt = 0L
    internal var fingerTapX = 0f
    internal var fingerTapY = 0f

    /** Escala sin imán del pellizco en curso, y con cuántos dedos empezó (0: hay que empezar de nuevo). */
    internal var pinchRaw = 0f
    internal var pinchFingers = 0
    internal var pinchStop = -1
    internal val zoomStops = FloatArray(2)

    init {
        val fill = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        addView(dry, fill)
        addView(wetUnder, LayoutParams(fill))
        addView(ink, LayoutParams(fill))
        addView(cursorLayer, LayoutParams(fill))
        addView(wetPen, LayoutParams(fill))
        addView(pullLayer, LayoutParams(fill))
        watchFinished(wetUnder)
        watchFinished(wetPen)
    }

    /** Al soltar, el trazo en curso pasa a la nota. Cada capa avisa de los suyos. */
    private fun watchFinished(view: InProgressStrokesView) {
        view.addFinishedStrokesListener(object : InProgressStrokesFinishedListener {
            override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
                val added = strokes.flatMap { (id, s) ->
                    val p = strokePens.remove(id) ?: pen
                    // En modo oscuro el trazo en curso usa el color de pantalla; se guarda el real.
                    val color = p.tool.storedColor(p.color, p.opacity)
                    styled(InkStroke(p.tool, if (s.brush.colorIntArgb == color) s else s.copy(s.brush.copyWithColorIntArgb(color)), p.sensitivity), p.dash)
                }
                addFresh(added)
                view.removeFinishedStrokes(strokes.keys)
                if (penStroke == null) {
                    strokeWet = null
                    endWritingClip()
                }
            }
        })
    }

    internal fun activeWet(): InProgressStrokesView =
        strokeWet?.takeIf { penStroke != null } ?: if (pen.tool == Tool.HIGHLIGHTER) wetUnder else wetPen

    /** Lo que tardó cada cuadro fuera del hilo principal, para ajustar cuánto pintar por cuadro. */
    private val frameMetrics = Window.OnFrameMetricsAvailableListener { _, m, _ ->
        var ns = m.getMetric(FrameMetrics.SYNC_DURATION) + m.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) +
            m.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) ns += m.getMetric(FrameMetrics.GPU_DURATION)
        dry.adapt(ns)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        wetUnder.eagerInit()
        wetPen.eagerInit()
        (context as? Activity)?.window?.addOnFrameMetricsAvailableListener(frameMetrics, handler)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(merge)
        removeCallbacks(hold)
        removeCallbacks(eraserHold)
        removeCallbacks(lassoHold)
        removeCallbacks(fingerHold)
        stopCameraMotion()
        runCatching { (context as? Activity)?.window?.removeOnFrameMetricsAvailableListener(frameMetrics) }
    }

    /**
     * Muestra la vista guardada con la nota. La vista se pudo guardar con otro ancho de ventana
     * (en media pantalla o en la pantalla entera): una hoja que entra a lo ancho se centra, y una
     * que se guardó entera a lo ancho pero ahora no entra, se ajusta al ancho.
     */
    fun restoreViewport(v: Viewport) {
        stopCameraMotion()
        camera.show(v.x, v.y, v.zoom)
        if (width > 0) recenter(v) else post { recenter(v) }
    }

    /**
     * Si la vista se guardó en una ventana de otro tamaño, se mira el mismo centro. Una hoja chica que
     * se veía entera se vuelve a ver entera (en una mitad angosta no quedaría cortada).
     */
    private fun recenter(v: Viewport) {
        val resized = v.width > 0f && v.height > 0f && (abs(v.width - width) > 1f || abs(v.height - height) > 1f)
        if (resized && pages.small && fitsWhole(v.zoom * density, v.width, v.height)) {
            wholePage(pages.pageOf(camera.toWorldX(v.width / 2f), camera.toWorldY(v.height / 2f)).coerceIn(0, pageCount - 1))
            listener?.onViewportChanged()
            return
        }
        if (v.width > 0f && v.height > 0f) {
            camera.set(camera.tx + (width - v.width) / 2f, camera.ty + (height - v.height) / 2f, camera.zoom)
        }
        fitToWindow()
        listener?.onViewportChanged()
    }

    private fun fitToWindow() {
        if (!pages.paged || width == 0) return
        val pageWidth = pages.width * camera.scale
        val anchor = sheetLeft(width / 2f, height / 2f)
        val left = anchor * camera.scale + camera.tx
        if (pageWidth <= width) {
            if (abs(left - (width - pageWidth) / 2) > 1f) camera.set((width - pageWidth) / 2 - anchor * camera.scale, camera.ty, camera.zoom)
        } else if (pageWidth <= resources.displayMetrics.widthPixels * 1.02f) {
            val top = camera.toWorldY(0f)
            val zoom = (width - 24 * density) / (pages.width * density)
            val scale = zoom.coerceIn(Camera.MIN_ZOOM, Camera.MAX_ZOOM) * density
            camera.set((width - pages.width * scale) / 2 - anchor * scale, -top * scale, zoom)
        }
        dry.invalidate()
    }

    /** Borde izquierdo de la hoja que se está mirando. En vertical todas comparten el mismo. */
    private fun sheetLeft(screenX: Float, screenY: Float): Float {
        if (!pages.horizontal) return pages.left
        val k = pages.pageOf(camera.toWorldX(screenX), camera.toWorldY(screenY)).coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        return pages.pageLeft(k)
    }

    /**
     * Cambió el tamaño (al dividir la pantalla o girar la tablet): con la hoja al ancho, se vuelve
     * a ajustar al ancho; si no, lo que estaba en el centro sigue en el centro.
     */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        stopCameraMotion()
        if (zoomOn) post {
            layoutZoom()
            zoomChanged(follow = false)
        }
        if (oldw == 0 || oldh == 0) return
        val wasPageWidth = pages.paged && abs(pages.width * camera.scale + 24 * density - oldw) < 0.02f * oldw
        // Una hoja chica que se veía entera (al correr la división de las dos mitades) se vuelve a encuadrar.
        if (pages.small && fitsWhole(camera.scale, oldw.toFloat(), oldh.toFloat())) {
            wholePage(pages.pageOf(camera.toWorldX(oldw / 2f), camera.toWorldY(oldh / 2f)).coerceIn(0, pageCount - 1))
        } else if (wasPageWidth) {
            val anchor = sheetLeft(oldw / 2f, oldh / 2f)
            val centerY = camera.toWorldY(oldh / 2f)
            val zoom = (w - 24 * density) / (pages.width * density)
            val scale = zoom.coerceIn(Camera.MIN_ZOOM, Camera.MAX_ZOOM) * density
            camera.set((w - pages.width * scale) / 2 - anchor * scale, h / 2f - centerY * scale, zoom)
        } else {
            camera.set(camera.tx + (w - oldw) / 2f, camera.ty + (h - oldh) / 2f, camera.zoom)
        }
        listener?.onViewportChanged()
        post { listener?.onSelectionChanged() }
    }

    /** Avisa que cambió la lista de trazos desde afuera (deshacer, rehacer, borrar todo). */
    fun refresh() {
        removeCallbacks(merge)
        fresh.clear()
        dry.strokesChanged()
    }

    /** Llegaron mallas armadas en segundo plano. No rearma la foto de la pluma: eso espera a que estén todas. */
    fun meshesChanged() = dry.meshesArrived()

    /** Anota con qué nota coincide la foto que se guarda al lado. */
    fun armVista(file: File, modified: Long, count: Int, dark: Boolean) = dry.armVista(file, modified, count, dark)

    /** Mientras se lee la foto: papel e imágenes, sin grabar trazos provisorios. */
    fun deferMeshes() {
        dry.vistaMode = VistaMode.WAIT
        dry.invalidate()
    }

    /** La foto cubre este zoom: se muestra ella y las mallas esperan. */
    fun holdVista() {
        dry.vistaMode = VistaMode.HOLD
        dry.invalidate()
    }

    /** Se dibuja la nota completa. */
    fun resumeLive() {
        if (dry.vistaMode == VistaMode.LIVE) return
        dry.vistaMode = VistaMode.LIVE
        dry.invalidate()
    }

    /** La foto de la nota, agrandada hasta [MAX_UPSCALE], sigue nítida a este zoom. */
    fun vistaCovers() = dry.vistaCovers()

    /** Hay foto en pantalla y este zoom ya pide las mallas. */
    fun vistaZoomNeedsMeshes() = dry.vistaZoomNeedsMeshes()

    /** Pone en la nota las franjas leídas del disco. */
    fun adoptVista(parts: List<Pair<Bitmap, RectF>>, scale: Float, source: List<InkStroke>) = dry.adoptVista(parts, scale, source)

    /** A partir de esta cantidad de trazos se guarda y se usa la foto de la nota. */
    fun crowdedNote(count: Int) = count >= CROWDED

    internal enum class VistaMode { LIVE, WAIT, HOLD }

    /** Llegaron las imágenes decodificadas, o cambió el fondo. */
    fun elementsChanged() {
        dry.contentChanged()
        dry.elementsChanged()
    }

    /** Hay que repintar esa zona del mundo (por ejemplo, llegó una imagen nueva). */
    fun damage(r: RectF) = dry.damage(r)

    /** El centro de lo que se ve, en el mundo. */
    fun visibleCenter() = PointF(camera.toWorldX(width / 2f), camera.toWorldY(height / 2f))

    /** Lo que se ve, en el mundo. */
    fun visibleWorld(out: RectF): RectF =
        out.apply { set(camera.toWorldX(0f), camera.toWorldY(0f), camera.toWorldX(width.toFloat()), camera.toWorldY(height.toFloat())) }

    /**
     * Encuadra todo lo escrito, sin acercar más de 2×; sin trazos, vuelve al origen. Con hojas,
     * ajusta al ancho de la hoja, y si ya estaba así, muestra la hoja entera.
     */
    fun fitToContent(animate: Boolean = false) {
        moveCamera(animate) {
            if (width == 0 || height == 0) return
            if (pages.small) {
                wholePage(currentPage())
            } else if (pages.paged) {
                fitPage()
            } else {
                val b = contentBounds()
                if (b == null) {
                    camera.set(0f, 0f, 1f)
                } else {
                    val pad = 24 * density
                    val zoom = min((width - 2 * pad) / (b.width() * density), (height - 2 * pad) / (b.height() * density))
                        .coerceIn(Camera.MIN_ZOOM, 2f)
                    val scale = zoom * density
                    camera.set((width - b.width() * scale) / 2 - b.left * scale, (height - b.height() * scale) / 2 - b.top * scale, zoom)
                }
            }
            dry.invalidate()
            listener?.onViewportChanged()
            listener?.onSelectionChanged()
        }
    }

    /** La primera hoja entera en pantalla (la ficha de un nodo del mapa). */
    fun fitWholePage() {
        if (width == 0 || height == 0 || !pages.paged) return
        wholePage(0)
        dry.invalidate()
        listener?.onViewportChanged()
    }

    /** Con la escala `scale` (px por unidad del mundo), una hoja entra entera en `w` × `h`. */
    private fun fitsWhole(scale: Float, w: Float, h: Float): Boolean =
        pages.paged && pages.width * scale + 24 * density <= w * 1.02f && pages.height * scale + 24 * density <= h * 1.02f

    /** La hoja `k` entera en pantalla, centrada (las hojas chicas no se ponen al ancho). */
    private fun wholePage(k: Int) {
        val pad = 12 * density
        val zoom = min((width - 2 * pad) / (pages.width * density), (height - 2 * pad) / (pages.height * density))
            .coerceIn(Camera.MIN_ZOOM, Camera.MAX_ZOOM)
        val scale = zoom * density
        camera.set((width - pages.width * scale) / 2 - pages.pageLeft(k) * scale, (height - pages.height * scale) / 2 - pages.pageTop(k) * scale, zoom)
    }

    private fun fitPage() {
        val pad = 12 * density
        val centerX = camera.toWorldX(width / 2f)
        val centerY = camera.toWorldY(height / 2f)
        val k = pages.pageOf(centerX, centerY).coerceIn(0, pageCount - 1)
        val widthZoom = (width - 2 * pad) / (pages.width * density)
        val pageZoom = min(widthZoom, (height - 2 * pad) / (pages.height * density))
        if (abs(camera.zoom / widthZoom - 1) > 0.02f || widthZoom <= pageZoom * 1.02f) {
            // Al ancho, sin mover lo que está en el medio de la pantalla.
            val scale = widthZoom.coerceIn(Camera.MIN_ZOOM, Camera.MAX_ZOOM) * density
            val empty = strokes.isEmpty() && images.isEmpty() && texts.isEmpty() && widgets.isEmpty()
            val above = camera.toWorldY(0f) < pages.top
            val y = if (empty || above) pages.top - pad / scale else centerY - height / 2f / scale
            camera.set((width - pages.width * scale) / 2 - pages.pageLeft(k) * scale, -y * scale, widthZoom)
        } else {
            val scale = pageZoom * density
            camera.set(
                (width - pages.width * scale) / 2 - pages.pageLeft(k) * scale,
                (height - pages.height * scale) / 2 - pages.pageTop(k) * scale,
                pageZoom,
            )
        }
    }

    internal fun contentBounds(): RectF? {
        var l = Float.POSITIVE_INFINITY
        var t = Float.POSITIVE_INFINITY
        var r = Float.NEGATIVE_INFINITY
        var b = Float.NEGATIVE_INFINITY
        for (s in strokes) {
            if (s.left.isNaN()) continue
            l = min(l, s.left)
            t = min(t, s.top)
            r = max(r, s.right)
            b = max(b, s.bottom)
        }
        for (box in images.map(Elements::imageBounds) + texts.map(Elements::textBounds) + widgets.map { RectF(it.left, it.top, it.right, it.bottom) }) {
            l = min(l, box.left)
            t = min(t, box.top)
            r = max(r, box.right)
            b = max(b, box.bottom)
        }
        return if (l > r) null else RectF(l, t, r, b)
    }

    // --- Trazos frescos ---

    internal fun addFresh(written: List<InkStroke>) {
        val added = if (pages.paged) written.flatMap(::clipToPage) else written
        if (added.isEmpty()) {
            dry.invalidate()
            return
        }
        listener?.onStrokesAdded(added) // los agrega al final de la lista de la nota
        if (added.first().tool == Tool.HIGHLIGHTER) {
            // Directo a las baldosas, debajo de la pluma. No queda un rato encima.
            dry.strokesChanged()
        } else {
            fresh.addAll(added)
            dry.freshChanged()
            scheduleMerge()
        }
    }

    internal fun scheduleMerge() {
        removeCallbacks(merge)
        if (penPointer != NONE) return
        postDelayed(merge, if (fresh.size >= MAX_FRESH) 0L else MERGE_DELAY_MS)
    }

    /** Pasa los trazos frescos a las baldosas. */
    internal fun mergeFresh() {
        removeCallbacks(merge)
        if (fresh.isEmpty()) return
        fresh.clear()
        dry.strokesChanged()
    }

    /** Cuántos trazos de [strokes] ya van en las baldosas. */
    private fun committedCount(): Int {
        val n = strokes.size - fresh.size
        // Si la lista no termina con los frescos (no debería pasar), van todos a las baldosas.
        if (n < 0 || fresh.indices.any { strokes[n + it] !== fresh[it] }) {
            fresh.clear()
            return strokes.size
        }
        return n
    }

    // --- Tacto ---

    // Los hijos sólo dibujan: todo el tacto lo maneja este contenedor.
    override fun onInterceptTouchEvent(ev: MotionEvent) = true

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (isPenButtonDevice(e)) {
            penButtonDeviceEvent(e)
            return true
        }
        // Mientras se corren las hojas no se escribe: lo escrito se perdería al terminar.
        if (shifting && e.actionMasked != MotionEvent.ACTION_CANCEL) return true
        if (e.actionMasked == MotionEvent.ACTION_DOWN) velocity.clear()
        velocity.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> pointerDown(e, e.actionIndex)
            MotionEvent.ACTION_MOVE -> move(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> pointerUp(e, e.actionIndex)
            MotionEvent.ACTION_CANCEL -> cancelAll(e)
        }
        return true
    }

    override fun dispatchHoverEvent(e: MotionEvent): Boolean {
        val type = e.getToolType(0)
        if (type == MotionEvent.TOOL_TYPE_STYLUS || type == MotionEvent.TOOL_TYPE_ERASER) {
            lastPenSeen = e.eventTime
            // Sólo la posición de la punta: el cursor del hover no se toca acá.
            palmTipX = e.x
            palmTipY = e.y
        }
        if (isPen(e, 0)) {
            val near = e.actionMasked != MotionEvent.ACTION_HOVER_EXIT
            if (near) {
                hoverPoint.set(e.x, e.y)
                hover = hoverPoint
            } else {
                hover = null
            }
            if (near && wantsEraser(e, 0)) setCursor(e.x, e.y) else setCursor(null)
            logButtons(e)
        }
        return super.dispatchHoverEvent(e)
    }

    internal var lastButtons = 0

    /** Un clic por toque, aunque llegue por el lápiz, por una tecla y por el control Bluetooth. */
    internal val stylusClicks = StylusButtonClicks()

    /**
     * El botón lateral cuando llega como tecla (el lápiz o su control por Bluetooth).
     * [down] en false es el soltar: no alterna, aunque la tecla se haya sostenido.
     */
    fun penButton(down: Boolean, time: Long) {
        if (stylusClicks.onKey(down, time)) listener?.onStylusButtonClick()
    }

    /** Dónde se apoyó la punta, para pasar al borrador si se queda quieta. */
    internal var eraserFromX = 0f
    internal var eraserFromY = 0f

    /** Medio segundo quieto en el mismo punto: borra hasta soltar, y al soltar sigue el lápiz. Si escribió, no. */
    internal val eraserHold = Runnable { pickEraserFromHold() }

    /**
     * Los botones del Lenovo Tab Pen Plus llegan por Bluetooth, como si fueran otro aparato (un
     * mouse y un control multimedia), no en los eventos del lápiz. Sus eventos no dibujan: un clic
     * cuenta como el botón del lápiz.
     */
    internal val buttonDevices = HashMap<Int, Boolean>()

    /** Apretar o soltar el botón lateral con el lápiz en el aire llega por acá. */
    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (isPenButtonDevice(e)) {
            penButtonDeviceEvent(e)
            return true
        }
        if (isPen(e, 0) && (e.actionMasked == MotionEvent.ACTION_BUTTON_PRESS || e.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE)) {
            logButtons(e)
            return true
        }
        return super.onGenericMotionEvent(e)
    }

    // --- Lápiz quieto: borrador al apoyarlo, o figura al final de un trazo ---

    internal val hold = Runnable { onHold() }

    /** Dónde se quedó quieto el lápiz por última vez, en pantalla. */
    internal var holdX = 0f
    internal var holdY = 0f

    /** Si el lápiz se movió desde que se apoyó. */
    internal var penMoved = false
    internal var penX = 0f
    internal var penY = 0f

    /** Los puntos del trazo en curso en el mundo, para reconocer la figura. */
    internal val trace = Floats()
    internal var pressureSum = 0f
    internal var pressureCount = 0

    /** Figura reconocida que sigue al lápiz hasta levantarlo, con su trazo de muestra. */
    internal var shape: Shapes.Shape? = null
    internal var shapePreview: InkStroke? = null
    internal var shapePen: Pen? = null
    internal var shapeFromX = 0f
    internal var shapeFromY = 0f

    // --- Línea recta ---

    // --- Escribir sólo en la hoja ---

    /**
     * En una nota con hojas (todas menos la infinita) no se escribe afuera: el trazo queda en la
     * hoja donde empezó (o la más cercana) y lo que sale de ella no se ve ni se guarda. Así el PDF
     * tiene todo lo escrito.
     */
    internal var writingClip: RectF? = null

    // --- Borrador ---

    /** Lo que hizo el borrador parcial en esta pasada, en orden, para deshacerlo de una vez. */
    internal val cutEdits = ArrayList<History.Edit>()

    /** Las líneas a rayas que el borrador parcial cortó en esta pasada. */
    internal val cutGroups = HashSet<Long>()

    // --- Líneas a rayas que quedan partidas ---

    /** Sólo el círculo del borrador. Así un hover no vuelve a grabar las baldosas ni la tinta. */
    internal inner class CursorLayer(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
        }

        override fun onDraw(canvas: Canvas) {
            val c = cursor ?: return
            paint.color = if (dark) 0x99E0E0E0.toInt() else 0x99404040.toInt()
            canvas.drawCircle(c.x, c.y, eraserRadius * density, paint)
        }
    }

    // --- Lazo ---

    /** Lo elegido: objetos que están en las listas de la nota. */
    internal class Selection(
        val strokes: List<InkStroke>,
        val images: List<NoteImage>,
        val texts: List<NoteText>,
        val widgets: List<Widget>,
    ) {
        val bounds = RectF()

        init {
            var first = true
            fun add(l: Float, t: Float, r: Float, b: Float) {
                if (l.isNaN()) return
                if (first) bounds.set(l, t, r, b) else bounds.union(l, t, r, b)
                first = false
            }
            for (s in strokes) add(s.left, s.top, s.right, s.bottom)
            for (i in images) Elements.imageBounds(i).let { add(it.left, it.top, it.right, it.bottom) }
            for (t in texts) {
                // Un texto solo se elige por su recuadro: los bordes cambian ese tamaño, no la letra.
                if (texts.size == 1 && strokes.isEmpty() && images.isEmpty() && widgets.isEmpty()) {
                    add(t.left, t.top, t.left + t.width, t.top + t.height)
                } else {
                    Elements.textBounds(t).let { add(it.left, it.top, it.right, it.bottom) }
                }
            }
            for (w in widgets) add(w.left, w.top, w.right, w.bottom)
        }

        val isEmpty get() = strokes.isEmpty() && images.isEmpty() && texts.isEmpty() && widgets.isEmpty()
        val count get() = strokes.size + images.size + texts.size + widgets.size
    }

    /** Lo elegido mientras se arrastra: fuera de la nota, con la transformación `t`. */
    internal class Lifted(val removed: List<History.Edit>, val node: RenderNode, val bounds: RectF) {
        var t = Transform()
    }

    /** Lo que se agrega a la nota cuando terminan de armarse las mallas y de copiarse los medios. */
    internal class Added(val strokes: List<InkStroke>, val images: List<NoteImage>, val texts: List<NoteText>, val widgets: List<Widget>)

    /** Copias que se arman en segundo plano; al terminar se agregan con [apply]. */
    internal class Pending(val task: FutureTask<Added>, val apply: (Added) -> Unit)

    /**
     * Cierre de lazo que todavía está contando puntos. Cada cambio de selección lo deja viejo, así
     * un resultado que llega tarde no pisa lo que el usuario eligió después.
     */
    internal var lassoPick = 0

    internal var selection: Selection? = null
        set(value) {
            lassoPick++
            field = value?.takeUnless { it.isEmpty }
            dry.invalidate()
            listener?.onSelectionChanged()
        }
    internal var lifted: Lifted? = null
    internal var pending: Pending? = null
    internal var lassoPath: Floats? = null
    internal var lassoLength = 0f
    internal var lassoX = 0f
    internal var lassoY = 0f

    internal var gesture = NONE
    internal var gesturePointer = NONE
    internal var gestureX = 0f
    internal var gestureY = 0f
    internal var gestureMoved = false

    /** Borde del recuadro de texto que se está arrastrando: 1 izquierda, 2 derecha, 4 arriba, 8 abajo. */
    internal var hitEdge = 0
    internal var resizeEdge = 0
    internal var resizeText: NoteText? = null
    internal val resizeBox = RectF()

    val hasSelection get() = selection != null

    /** Lo elegido tiene algo a lo que se le puede cambiar el color. */
    val selectionHasInk
        get() = selection?.let { s -> s.strokes.isNotEmpty() || s.texts.isNotEmpty() || s.widgets.any { it !is Media } } == true

    /** Si lo elegido es una sola imagen, para recortarla. */
    val selectedImage get() = selection?.takeIf { it.count == 1 }?.images?.firstOrNull()

    /** Si lo elegido es un solo widget, para editarlo o reproducirlo. */
    val selectedWidget get() = selection?.takeIf { it.count == 1 }?.widgets?.firstOrNull()

    /** Si lo elegido es un solo texto, para cambiar lo escrito. */
    val selectedText get() = selection?.takeIf { it.count == 1 }?.texts?.firstOrNull()

    /** Se está moviendo lo elegido: lo que está en las listas de la nota no está completo. */
    val busy get() = lifted != null || pending != null

    internal val corners = FloatArray(8)

    internal val handle = PointF()

    /** El rectángulo de lo elegido en la pantalla, con su margen y la manija de girar. */
    fun selectionScreenBounds(out: RectF): Boolean {
        if (!selectionCorners(corners)) return false
        rotateHandle(corners, handle)
        out.set(handle.x, handle.y, handle.x, handle.y)
        for (k in 0..3) out.union(corners[2 * k], corners[2 * k + 1])
        return true
    }

    fun clearSelection() {
        if (gesture == RESIZE) {
            gesturePointer = NONE
            gesture = NONE
            resizeText = null
        }
        finishPending()
        if (selection != null) selection = null else lassoPick++
    }

    /** Elige estas cosas, que tienen que estar en la nota (por ejemplo, una imagen recién puesta). */
    fun select(strokes: List<InkStroke>, images: List<NoteImage>, texts: List<NoteText>, widgets: List<Widget> = emptyList()) {
        finishPending()
        selection = Selection(strokes, images, texts, widgets)
    }

    /** Agrega imágenes, widgets o textos a la nota (un paso de deshacer) y los deja elegidos. */
    fun insert(newImages: List<NoteImage>, newWidgets: List<Widget>, newTexts: List<NoteText> = emptyList()) {
        finishPending()
        mergeFresh()
        val edits = ArrayList<History.Edit>()
        if (newImages.isNotEmpty()) {
            images.addAll(newImages)
            edits.add(History.Add(images, newImages))
        }
        if (newWidgets.isNotEmpty()) {
            widgets.addAll(newWidgets)
            edits.add(History.Add(widgets, newWidgets))
        }
        if (newTexts.isNotEmpty()) {
            texts.addAll(newTexts)
            edits.add(History.Add(texts, newTexts))
        }
        if (edits.isEmpty()) return
        listener?.onEdited(History.Group(edits))
        val s = Selection(emptyList(), newImages, newTexts, newWidgets)
        selection = s
        dry.contentChanged()
        dry.damage(s.bounds)
    }

    /** Cambia el texto elegido por otro (un paso de deshacer) y lo deja elegido. */
    fun replaceSelectedText(updated: NoteText) {
        finishPending()
        val sel = selection ?: return
        if (sel.texts.isEmpty()) return
        val edits = ArrayList<History.Edit>()
        removeFrom(texts, sel.texts)?.let(edits::add)
        texts.add(updated)
        edits.add(History.Add(texts, listOf(updated)))
        listener?.onEdited(History.Group(edits))
        val s = Selection(emptyList(), emptyList(), listOf(updated), emptyList())
        dry.damage(sel.bounds)
        dry.damage(s.bounds)
        dry.contentChanged()
        selection = s
    }

    /** Cambia la imagen o el widget elegido por otro (recortado, editado), en un paso de deshacer. */
    fun replaceSelected(newImage: NoteImage?, newWidget: Widget?) {
        finishPending()
        val sel = selection ?: return
        val edits = ArrayList<History.Edit>()
        if (newImage != null) {
            removeFrom(images, sel.images)?.let(edits::add)
            images.add(newImage)
            edits.add(History.Add(images, listOf(newImage)))
        }
        if (newWidget != null) {
            removeFrom(widgets, sel.widgets)?.let(edits::add)
            widgets.add(newWidget)
            edits.add(History.Add(widgets, listOf(newWidget)))
        }
        if (edits.isEmpty()) return
        listener?.onEdited(History.Group(edits))
        val s = Selection(emptyList(), listOfNotNull(newImage), emptyList(), listOfNotNull(newWidget))
        dry.damage(sel.bounds)
        dry.damage(s.bounds)
        dry.contentChanged()
        selection = s
    }

    /**
     * Termina lo que esté a medias con lo elegido (arrastrarlo, armar las copias) para que la nota
     * quede completa. Antes de guardar al salir.
     */
    fun finishPending() {
        if (lifted != null && pending == null) {
            gesturePointer = NONE
            gesture = NONE
            commitLift()
        }
        val p = pending ?: return
        runCatching { p.task.get() }
        complete(p)
    }

    fun deleteSelection() {
        finishPending()
        val sel = selection ?: return
        mergeFresh()
        val edits = listOfNotNull(
            removeFrom(strokes, sel.strokes), removeFrom(images, sel.images),
            removeFrom(texts, sel.texts), removeFrom(widgets, sel.widgets),
        )
        selection = null
        if (edits.isNotEmpty()) listener?.onEdited(History.Group(edits))
        dry.strokesChanged()
        dry.damage(sel.bounds)
    }

    /** Cambia el color de los trazos, textos, gráficos y figuras elegidos (`color` como se guarda). */
    fun recolorSelection(color: Int) {
        finishPending()
        val sel = selection ?: return
        mergeFresh()
        val recolored = sel.strokes.map { it.recolored(it.tool.storedColor(color)) }
        val newTexts = sel.texts.map { it.transformed(Transform(), color) }
        val newWidgets = sel.widgets.map { w ->
            when (w) {
                is Graph2D -> w.copy(color = color)
                is Graph3D -> w.copy(color = color)
                is Solid -> w.copy(color = color)
                is Figure2D -> w.copy(color = color)
                is Media -> w
            }
        }
        val edits = ArrayList<History.Edit>()
        removeFrom(strokes, sel.strokes)?.let(edits::add)
        removeFrom(texts, sel.texts)?.let(edits::add)
        removeFrom(widgets, sel.widgets)?.let(edits::add)
        strokes.addAll(recolored)
        texts.addAll(newTexts)
        widgets.addAll(newWidgets)
        if (recolored.isNotEmpty()) edits.add(History.Add(strokes, recolored))
        if (newTexts.isNotEmpty()) edits.add(History.Add(texts, newTexts))
        if (newWidgets.isNotEmpty()) edits.add(History.Add(widgets, newWidgets))
        if (edits.isEmpty()) return
        listener?.onEdited(History.Group(edits))
        selection = Selection(recolored, sel.images, newTexts, newWidgets)
        dry.strokesChanged()
        dry.damage(sel.bounds)
    }

    /** Lo elegido, para copiarlo o guardarlo como sticker. */
    fun selectionClip(): Clipboard.Clip? {
        val sel = selection ?: return null
        return Clipboard.Clip(sel.strokes, sel.images, sel.texts, sel.widgets, RectF(sel.bounds))
    }

    fun copySelection(): Boolean {
        Clipboard.clip = selectionClip() ?: return false
        return true
    }

    /** Una copia de lo elegido, un poco corrida, que pasa a ser lo elegido. */
    fun duplicateSelection() {
        finishPending()
        val sel = selection ?: return
        val off = DUPLICATE_OFFSET * density / camera.scale
        addTransformed(sel.strokes, sel.images, sel.texts, sel.widgets, Transform.translation(off, off), emptyList(), copies = true)
    }

    /** Pega lo copiado (o un sticker) centrado en (x, y) del mundo, o en el centro de la pantalla, y lo deja elegido. */
    fun paste(clip: Clipboard.Clip, x: Float? = null, y: Float? = null) {
        finishPending()
        val c = visibleCenter()
        addTransformed(
            clip.strokes, clip.images, clip.texts, clip.widgets,
            Transform.translation((x ?: c.x) - clip.bounds.centerX(), (y ?: c.y) - clip.bounds.centerY()), emptyList(), copies = true,
        )
    }

    internal var lassoStartX = 0f
    internal var lassoStartY = 0f

    /** El lápiz quieto con el lazo: no es un lazo, es para pegar. */
    internal val lassoHold = Runnable {
        if (lassoPath == null || lassoLength >= TAP_SLOP * density) return@Runnable
        lassoPath = null
        dry.invalidate()
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        listener?.onLassoLongPress(lassoStartX, lassoStartY, camera.toWorldX(lassoStartX), camera.toWorldY(lassoStartY))
    }

    /** Lo mismo con un dedo. */
    internal val fingerHold = Runnable {
        if (tapPointer == NONE || (mode != Mode.LASSO && mode != Mode.CAPTURE) || fingers.size != 1) return@Runnable
        tapPointer = NONE
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        listener?.onLassoLongPress(tapX, tapY, camera.toWorldX(tapX), camera.toWorldY(tapY))
    }

    // --- Pasar de hoja con dos dedos ---

    /** Gesto de dos dedos que puede terminar en un pase de hoja. */
    internal class Flip(
        val page: Int,
        val tx: Float,
        val ty: Float,
        val zoom: Float,
        val x0: Float,
        val y0: Float,
        val span0: Float,
        var along: Float = 0f,
        var decided: Boolean = false,
        var pinch: Boolean = false,
        var lastNs: Long = System.nanoTime(),
        var velocity: Float = 0f,
    )

    internal class FlipAnim(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val t0: Long)

    internal var flip: Flip? = null
    internal var flipAnim: FlipAnim? = null

    /** Quedó un dedo después de pasar la hoja: no arrastra la vista hasta que se levanta. */
    internal var suppressPan = false

    internal val flipShade = Paint().apply { color = 0x28000000 }

    internal val flipTick: Runnable = Runnable {
        val a = flipAnim ?: return@Runnable
        val t = ((System.nanoTime() - a.t0) / FLIP_NS.toFloat()).coerceIn(0f, 1f)
        val e = 1f - (1f - t) * (1f - t)
        camera.set(a.x0 + (a.x1 - a.x0) * e, a.y0 + (a.y1 - a.y0) * e, camera.zoom)
        dry.invalidate()
        if (t < 1f) {
            postOnAnimation(flipTick)
        } else {
            flipAnim = null
            listener?.onViewportChanged()
            listener?.onSelectionChanged()
        }
    }

    // --- Hojas ---

    /** Se están corriendo las hojas (en segundo plano). */
    internal var shifting = false

    /** La hoja que está en el medio de la pantalla. */
    fun currentPage(): Int = pages.pageOf(camera.toWorldX(width / 2f), camera.toWorldY(height / 2f)).coerceIn(0, pageCount - 1)

    // --- Tirar para agregar una hoja ---

    /**
     * Cuánto se tiró más allá de la última hoja, en px de dedo (0: no se está tirando). La vista
     * se corre sólo [PULL_RESIST] de eso: cuesta, para no agregar hojas sin querer. Al llegar a
     * [PULL_ADD_DP] el «+» se llena; al soltar ahí se agrega una hoja.
     */
    internal var pull = 0f

    /** Hasta dónde llega libre el final de la última hoja, en pantalla, sobre el eje de las hojas. */
    internal var pullLimit = 0f
    internal var pullArmed = false

    /** El «+» que aparece al tirar más allá de la última hoja, con un aro que se llena. */
    internal inner class PullLayer(context: Context) : View(context) {
        private val accent = context.getColor(R.color.accent)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val arc = RectF()
        private val ready = context.getString(R.string.pull_add_ready)
        private val more = context.getString(R.string.pull_add_more)

        override fun onDraw(canvas: Canvas) {
            if (pull <= 0f || !pages.paged) return
            val progress = (pull / (PULL_ADD_DP * density)).coerceIn(0f, 1f)
            val alpha = (progress * 4f).coerceAtMost(1f)
            val r = 24 * density
            val end = endOnScreen()
            val cx: Float
            val cy: Float
            if (pages.horizontal) {
                cx = (end + PULL_GAP_DP * density + r).coerceAtMost(width - r - 12 * density)
                cy = (camera.ty + (pages.top + pages.height / 2) * camera.scale).coerceIn(r + 40 * density, height - r - 40 * density)
            } else {
                cx = (camera.tx + (pages.left + pages.width / 2) * camera.scale).coerceIn(r + 12 * density, width - r - 12 * density)
                cy = (end + PULL_GAP_DP * density + r).coerceAtMost(height - r - 36 * density)
            }
            val ink = if (dark) 0xFFE8EAED.toInt() else 0xFF3C4043.toInt()
            fill.color = if (pullArmed) accent else if (dark) 0xFF2A2E35.toInt() else 0xFFFFFFFF.toInt()
            fill.alpha = (alpha * 255).toInt()
            canvas.drawCircle(cx, cy, r, fill)
            ring.strokeWidth = 3 * density
            ring.color = accent
            ring.alpha = (alpha * 90).toInt()
            canvas.drawCircle(cx, cy, r, ring)
            ring.alpha = (alpha * 255).toInt()
            arc.set(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(arc, -90f, 360f * progress, false, ring)
            // El «+».
            ring.color = if (pullArmed) 0xFFFFFFFF.toInt() else accent
            ring.alpha = (alpha * 255).toInt()
            val a = r * 0.42f
            canvas.drawLine(cx - a, cy, cx + a, cy, ring)
            canvas.drawLine(cx, cy - a, cx, cy + a, ring)
            text.textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics)
            text.color = ink
            text.alpha = (alpha * 230).toInt()
            text.typeface = labelFace
            canvas.drawText(if (pullArmed) ready else more, cx, cy + r + 20 * density, text)
        }
    }

    /** La letra de los textos de la hoja (el «+» para agregar una), la de la interfaz. */
    var labelFace: android.graphics.Typeface? = null

    /** Agrega una hoja en blanco al final y la muestra. */
    fun addPageAtEnd() {
        if (!pages.paged) return
        finishPending()
        val k = pageCount
        stopCameraMotion()
        setPages(pages.copy(minPages = k + 1), pages)
        // Que se vea la hoja nueva, al mismo zoom.
        val pad = 12 * density
        if (pages.horizontal) camera.set(-pages.pageLeft(k) * camera.scale + pad, camera.ty, camera.zoom)
        else camera.set(camera.tx, -pages.pageTop(k) * camera.scale + pad, camera.zoom)
        dry.invalidate()
        listener?.onViewportChanged()
    }

    /**
     * Pasa las hojas a una debajo de la otra o de costado. Lo escrito se queda en la misma hoja.
     * `onDone` se llama al terminar, en el hilo de la pantalla.
     */
    fun setDirection(horizontal: Boolean, onDone: () -> Unit = {}) {
        if (!pages.paged || shifting || pages.horizontal == horizontal) {
            onDone()
            return
        }
        finishPending()
        clearSelection()
        mergeFresh()
        cancelFlipAnim()
        flip = null
        val old = pages
        val next = old.copy(horizontal = horizontal)
        val here = currentPage()
        fun delta(x: Float, y: Float): Pair<Float, Float> {
            val p = old.pageOf(x, y).coerceAtLeast(0)
            return (next.pageLeft(p) - old.pageLeft(p)) to (next.pageTop(p) - old.pageTop(p))
        }
        val movedStrokes = ArrayList<Triple<InkStroke, Float, Float>>()
        for (st in strokes) {
            if (st.left.isNaN()) continue
            val (dx, dy) = delta((st.left + st.right) / 2, (st.top + st.bottom) / 2)
            if (dx != 0f || dy != 0f) movedStrokes.add(Triple(st, dx, dy))
        }
        fun <T> moved(items: List<T>, x: (T) -> Float, y: (T) -> Float): List<Triple<T, Float, Float>> {
            val out = ArrayList<Triple<T, Float, Float>>()
            for (it in items) {
                val (dx, dy) = delta(x(it), y(it))
                if (dx != 0f || dy != 0f) out.add(Triple(it, dx, dy))
            }
            return out
        }
        val movedImages = moved(images, { it.centerX }, { it.centerY })
        val movedTexts = moved(texts, { Elements.textBounds(it).centerX() }, { Elements.textBounds(it).centerY() })
        val movedWidgets = moved(widgets, { it.centerX }, { it.centerY })
        if (movedStrokes.isEmpty() && movedImages.isEmpty() && movedTexts.isEmpty() && movedWidgets.isEmpty()) {
            setPages(next, old)
            scrollToPage(here)
            onDone()
            return
        }
        shifting = true
        val bulk = movedStrokes.size > WARM_NOW_LIMIT
        val task = FutureTask(Callable {
            val strokesCopy = Work.map(movedStrokes) { (st, dx, dy) -> st.transformedBuilt(Transform.translation(dx, dy)) }
            if (!bulk) InkDraw.warmNow(strokesCopy)
            Added(
                strokesCopy,
                movedImages.map { (i, dx, dy) -> i.transformed(Transform.translation(dx, dy)) },
                movedTexts.map { (t, dx, dy) -> t.transformed(Transform.translation(dx, dy)) },
                movedWidgets.map { (w, dx, dy) -> w.transformed(Transform.translation(dx, dy)) },
            )
        })
        val p = Pending(task) { a ->
            val edits = listOfNotNull(
                removeFrom(strokes, movedStrokes.map { it.first }),
                removeFrom(images, movedImages.map { it.first }),
                removeFrom(texts, movedTexts.map { it.first }),
                removeFrom(widgets, movedWidgets.map { it.first }),
            ).toMutableList<History.Edit>()
            strokes.addAll(a.strokes)
            images.addAll(a.images)
            texts.addAll(a.texts)
            widgets.addAll(a.widgets)
            if (a.strokes.isNotEmpty()) edits.add(History.Add(strokes, a.strokes))
            if (a.images.isNotEmpty()) edits.add(History.Add(images, a.images))
            if (a.texts.isNotEmpty()) edits.add(History.Add(texts, a.texts))
            if (a.widgets.isNotEmpty()) edits.add(History.Add(widgets, a.widgets))
            edits.add(History.Change({ setPages(old, null) }, { setPages(next, null) }))
            setPages(next, null)
            listener?.onEdited(History.Group(edits))
            shifting = false
            dry.strokesChanged()
            elementsChanged()
            scrollToPage(here)
            if (bulk) InkDraw.warm(a.strokes) { false }
            onDone()
        }
        pending = p
        selectionWork.execute {
            task.run()
            post { complete(p) }
        }
    }

    /**
     * Inserta una hoja en blanco en el lugar `k` (lo que estaba de la hoja `k` para abajo baja una
     * hoja), o con `delete` borra la hoja `k` con lo que tiene y sube lo de abajo. Es un solo paso
     * de deshacer. `onDone` se llama al terminar, en el hilo de la pantalla.
     */
    fun shiftPages(k: Int, delete: Boolean, onDone: () -> Unit) {
        if (!pages.paged) return
        val count = pageCount
        if (delete) {
            remapPages(max(1, count - 1), onDone) { p -> if (p < k) p else if (p == k) null else p - 1 }
        } else {
            remapPages(count + 1, onDone) { p -> if (p < k) p else p + 1 }
        }
    }

    /**
     * Inserta en `at` una hoja con el fondo `paper` (el de la nota si es el mismo). Lo que estaba
     * ahí y más abajo baja una hoja. Un paso de deshacer.
     */
    fun insertSheet(at: Int, paper: Background, onDone: () -> Unit) {
        if (!pages.paged || shifting) {
            onDone()
            return
        }
        val index = at.coerceIn(0, pageCount)
        val id = if (paper == paperStyle) -1 else paper.id
        remapPages(pageCount + 1, onDone, fillPaper = index to id) { p -> if (p < index) p else p + 1 }
    }

    /** Una copia de la hoja `k` justo después, con su fondo y su nombre. Un paso de deshacer. */
    fun duplicatePage(k: Int, onDone: () -> Unit) {
        if (!pages.paged || shifting || k !in 0 until pageCount) {
            onDone()
            return
        }
        remapPages(pageCount + 1, onDone, copyFrom = setOf(k)) { p -> if (p < k) p else p + 1 }
    }

    /** Le pone nombre a la hoja `k` (vacío se lo saca). Un paso de deshacer. */
    fun renamePage(k: Int, name: String) {
        if (!pages.paged || k < 0) return
        val next = pages.withName(k, name)
        if (next == pages) return
        setPages(next, pages)
    }

    /** El fondo de la hoja `k`. Si es el de la nota, la hoja vuelve a seguirlo. */
    fun setPagePaper(k: Int, paper: Background) {
        if (!pages.paged || k !in 0 until pageCount) return
        val next = pages.withPaper(k, if (paper == paperStyle) null else paper)
        if (next == pages) return
        setPages(next, pages)
    }

    /** Lleva la hoja `from` al lugar `to`; las del medio se corren una. Un paso de deshacer. */
    fun movePage(from: Int, to: Int, onDone: () -> Unit) {
        if (!pages.paged || from == to) return
        remapPages(pageCount, onDone) { p ->
            when {
                p == from -> to
                from < to && p in (from + 1)..to -> p - 1
                to < from && p in to until from -> p + 1
                else -> p
            }
        }
    }

    /** Lleva la vista a la hoja `k`, con su borde de arriba (o de la izquierda) al borde, y el mismo zoom. */
    fun scrollToPage(k: Int, animate: Boolean = false) {
        if (!pages.paged) return
        moveCamera(animate) {
            val i = k.coerceIn(0, pageCount - 1)
            val pad = 8 * density
            if (pages.horizontal) camera.set(-pages.pageLeft(i) * camera.scale + pad, camera.ty, camera.zoom)
            else camera.set(camera.tx, -pages.pageTop(i) * camera.scale + pad, camera.zoom)
            dry.invalidate()
            listener?.onViewportChanged()
            listener?.onSelectionChanged()
        }
    }

    /** Pasa un rectángulo del mundo a la pantalla del lienzo. */
    fun mapToScreen(world: RectF, out: RectF) {
        camera.worldToScreen(Matrix()).mapRect(out, world)
    }

    fun textAt(x: Float, y: Float): NoteText? = texts.lastOrNull { Elements.textBounds(it).contains(x, y) }

    internal var framePointer = NONE
    internal var textFrame: RectF? = null
    internal var frameFromX = 0f
    internal var frameFromY = 0f
    internal var lastTextTap: NoteText? = null
    internal var lastTextTapAt = 0L

    // --- Captura ---

    /** El rectángulo de la captura (del mundo): mientras se arrastra y mientras se eligen las opciones. */
    internal var captureRect: RectF? = null
    internal var capturing = false
    internal var captureFromX = 0f
    internal var captureFromY = 0f

    val hasCapture get() = captureRect != null && !capturing

    internal var captureStartX = 0f
    internal var captureStartY = 0f

    /** El lápiz quieto con la captura, como con el lazo: no es un recuadro, es para pegar. */
    internal val captureHold = Runnable {
        if (!capturing) return@Runnable
        capturing = false
        captureRect = null
        dry.invalidate()
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        listener?.onLassoLongPress(captureStartX, captureStartY, camera.toWorldX(captureStartX), camera.toWorldY(captureStartY))
    }

    fun clearCapture() {
        if (captureRect == null && !capturing) return
        captureRect = null
        capturing = false
        dry.invalidate()
        listener?.onCaptureCleared()
    }

    /** Elige como captura todo lo que se ve. */
    fun captureVisible() {
        val r = visibleWorld(RectF())
        captureRect = r
        capturing = false
        dry.invalidate()
        listener?.onCaptureArea(RectF(r))
    }

    /** Dónde está la captura en la pantalla (para ubicar sus opciones); false si no hay. */
    fun captureOnScreen(out: RectF): Boolean {
        val r = captureRect ?: return false
        camera.worldToScreen(Matrix()).mapRect(out, r)
        return true
    }

    // --- Lo encontrado al buscar ---

    /** Renglones encontrados (cajas del mundo), resaltados; [foundCurrent] es el elegido. */
    private val found = ArrayList<RectF>()
    private var foundCurrent = -1

    /** Resalta lo encontrado y lleva la vista hasta `current` (si es -1, no se mueve). */
    fun showFound(boxes: List<RectF>, current: Int) {
        found.clear()
        found.addAll(boxes)
        foundCurrent = current
        boxes.getOrNull(current)?.let(::focusOn)
        dry.invalidate()
    }

    fun clearFound() {
        if (found.isEmpty()) return
        found.clear()
        foundCurrent = -1
        dry.invalidate()
    }

    // --- Entrada del lápiz: la hoja o el panel de la lupa ---

    /** Cómo pasar de la pantalla al mundo para el trazo en curso (la cámara o la lupa). */
    internal var inScale = 1f
    internal var inTx = 0f
    internal var inTy = 0f

    // --- Lupa ---

    /** La lupa: un recuadro de la hoja que se ve aumentado en un panel abajo, para escribir ahí. */
    var zoomOn = false
        private set

    /** El recuadro, en el mundo. */
    internal val zoomBox = RectF()

    /** El panel, en la pantalla. */
    internal val zoomPanel = RectF()

    /** Dónde empieza el renglón: ahí vuelve el recuadro con "renglón nuevo". */
    internal var zoomLineX = 0f

    /** Alto del recuadro en el mundo: cuanto más chico, más aumento. */
    internal var zoomHeight = ZOOM_HEIGHT

    /** px del panel por dp del mundo. */
    internal var zoomScale = 1f
    internal var penInPanel = false
    internal var panelMaxX = Float.NEGATIVE_INFINITY
    internal var zoomDragPointer = NONE
    internal var zoomDragX = 0f
    internal var zoomDragY = 0f

    /** Prende o apaga la lupa. Al prenderla, el recuadro empieza en lo que se está mirando. */
    fun setZoom(on: Boolean) {
        if (zoomOn == on) return
        finishPending()
        zoomOn = on
        if (on) {
            layoutZoom()
            val view = visibleWorld(RectF())
            val bottom = camera.toWorldY(zoomPanel.top)
            var left = view.left + view.width() * 0.08f
            if (pages.paged) {
                val k = pages.pageOf(left, view.top).coerceAtLeast(0)
                left = max(left, pages.pageLeft(k) + PageLayout.MARGIN)
            }
            zoomBox.offsetTo(left, view.top + (bottom - view.top) * 0.35f)
            zoomLineX = zoomBox.left
        }
        zoomChanged(follow = on)
    }

    /** Corre el recuadro `fraction` de su ancho (negativo: para atrás). Al pasar el borde de la hoja, renglón nuevo. */
    fun zoomMove(fraction: Float) {
        if (!zoomOn) return
        zoomBox.offset(zoomBox.width() * fraction, 0f)
        if (pages.paged) {
            val k = pages.pageOf(zoomBox.left, zoomBox.top).coerceIn(0, (pageCount - 1).coerceAtLeast(0))
            val edge = pages.pageLeft(k) + pages.width
            if (zoomBox.left > edge - zoomBox.width() * 0.4f) {
                zoomNewLine()
                return
            }
        }
        zoomChanged(follow = true)
    }

    /** El recuadro vuelve al principio del renglón y baja uno. */
    fun zoomNewLine() {
        if (!zoomOn) return
        zoomBox.offsetTo(zoomLineX, zoomBox.top + zoomBox.height())
        zoomChanged(follow = true)
    }

    /** Más (factor < 1) o menos (> 1) aumento. */
    fun zoomResize(factor: Float) {
        if (!zoomOn) return
        zoomHeight = (zoomHeight * factor).coerceIn(ZOOM_MIN_HEIGHT, ZOOM_MAX_HEIGHT)
        layoutZoom()
        zoomChanged(follow = true)
    }

    /** El panel de la lupa en la pantalla, para poner los botones arriba. */
    fun zoomPanelRect(out: RectF): Boolean {
        if (!zoomOn) return false
        out.set(zoomPanel)
        return true
    }

    // --- Láser ---

    /** Un trazo del puntero láser: puntos del mundo con su hora, y cuándo se levantó el lápiz. */
    internal class LaserTrail {
        val points = Floats()
        val times = ArrayList<Long>()
        var upAt = Long.MAX_VALUE
    }

    internal val laser = ArrayList<LaserTrail>()

    internal inner class DryLayer(context: Context) : View(context), Tiles.Content {
        private val chunks = StrokeChunks()
        private val tiles = Tiles(density)
        private var stale = true
        private var version = 0
        private val overview = Overview { post { invalidate() } }.also { ov ->
            ov.onSnapshot = { scale, _, wasDark, modified, count, bands -> persistVista(scale, wasDark, modified, count, bands) }
        }

        /** Foto al lado de la nota. La escribe el hilo que arma la imagen, si el pedido sigue vigente. */
        @Volatile var vistaFile: File? = null
        @Volatile var vistaModified = Long.MIN_VALUE
        @Volatile var vistaCount = -1
        @Volatile var vistaDark = false

        var vistaMode = VistaMode.LIVE

        /** Pluma, marcador y texto en una sola textura. El resaltador sigue en las baldosas. */
        private val inkNode = RenderNode("tinta-tinta").apply {
            clipToBounds = true
            setUseCompositingLayer(true, null)
        }
        private val inkWorld = RectF()
        private val inkQuery = RectF()
        private val inkMatrix = Matrix()
        private var inkScale = 0f
        private var inkSharp = 0f
        private var inkKeyOver = -1
        private var inkKeyRev = -1
        private var inkRev = 0
        private var inkResizeTracked: NoteText? = null
        private var inkBakeArmed = false
        private var inkWantFrame = false
        private var overviewAskedAt = 0L
        private var usableVersion = -1
        private var usableStamp: Any? = null
        private var usable = false

        /** [Overview.shows], revisado una vez por versión de la nota y por imagen. */
        private fun overviewUsable(): Boolean {
            val stamp = overview.stamp
            if (usableVersion != version || usableStamp !== stamp) {
                usable = overview.shows(strokes)
                usableVersion = version
                usableStamp = stamp
            }
            return usable
        }

        /**
         * Con la vista quieta, arma de antemano la imagen de toda la nota si es grande y la que
         * hay quedó vieja; como mucho cada [OVERVIEW_EVERY_MS], para no gastar mientras se escribe.
         */
        private fun prepareOverview() {
            if (strokes.size < CROWDED || overview.isCurrent(version)) return
            val now = android.os.SystemClock.uptimeMillis()
            if (overview.hasImage && now - overviewAskedAt < OVERVIEW_EVERY_MS) return
            overviewAskedAt = now
            overview.request(strokes.toList(), version, dark, vistaModified, vistaCount)
        }
        private val paper = Paper()

        fun setPaperColor(c: Int?) {
            paper.color = c ?: Paper.COLOR
            zoomDirty = true
        }

        fun setDesign(b: android.graphics.Bitmap?) {
            paper.design = b
            zoomDirty = true
        }
        val painter = WidgetPainter()
        val textPaint = Elements.newTextPaint()
        private val worldToScreen = Matrix()
        private val view = RectF()
        private val needed = RectF()
        private val damaged = ArrayList<RectF>()
        private val accent = context.getColor(R.color.accent)
        private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
            color = accent
            pathEffect = DashPathEffect(floatArrayOf(6 * density, 4 * density), 0f)
        }
        private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
        private val handleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2 * density
            color = 0xFFFFFFFF.toInt()
        }
        private val lassoScreen = Path()
        private val outlinePath = Path()
        private val laserGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 9 * density
        }
        private val laserCore = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 3 * density
        }
        private val angleText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 13 * density
            textAlign = Paint.Align.CENTER
        }

        /** Las hojas dependen de dónde termina lo escrito: se recalcula cuando cambia. */
        private var contentStale = true
        var pageCount = 1
            private set

        /** El contenido del panel de la lupa hay que volver a grabarlo. */
        var zoomDirty = true

        /**
         * Una tanda de mallas terminó de armarse. Los trazos son los mismos: no se sincroniza la
         * lista ni se invalida la foto de la nota. Las tandas que seguían en trazo provisorio se
         * vuelven a grabar, y la lupa sólo si alguna de ellas cae en su recuadro.
         */
        fun meshesArrived() {
            if (chunks.noteMeshes(if (zoomOn) zoomBox else null)) zoomDirty = true
            invalidate()
        }

        fun strokesChanged() {
            inkRev++
            stale = true
            contentStale = true
            version++
            zoomDirty = true
            invalidate()
        }

        fun contentChanged() {
            inkRev++
            contentStale = true
            invalidate()
        }

        fun freshChanged() {
            inkRev++
            contentStale = true
            invalidate()
        }

        fun adapt(renderNanos: Long) = tiles.adapt(renderNanos)

        fun elementsChanged() {
            tiles.invalidateAll()
            zoomDirty = true
            invalidate()
        }

        fun damage(r: RectF) {
            damaged.add(RectF(r))
            zoomDirty = true
            invalidate()
        }

        fun darkChanged() {
            inkRev++
            zoomDirty = true
            version++
            overview.clear()
            chunks.dark = dark
            tiles.invalidateAll()
            invalidate()
        }

        fun reset() {
            chunks.clear()
            tiles.clear()
            overview.clear()
            inkNode.discardDisplayList()
            inkScale = 0f
            inkBakeArmed = false
            vistaMode = VistaMode.LIVE
            strokesChanged()
        }

        fun armVista(file: File, modified: Long, count: Int, dark: Boolean) {
            vistaFile = file
            vistaModified = modified
            vistaCount = count
            vistaDark = dark
        }

        fun vistaCovers(): Boolean {
            val s = overview.scale
            return s > 0f && camera.scale <= s * MAX_UPSCALE
        }

        fun vistaZoomNeedsMeshes() = vistaMode == VistaMode.HOLD && overview.scale > 0f && !vistaCovers()

        fun adoptVista(parts: List<Pair<Bitmap, RectF>>, scale: Float, source: List<InkStroke>) {
            overview.adopt(parts, scale, source, version)
            invalidate()
        }

        private fun persistVista(scale: Float, wasDark: Boolean, modified: Long, count: Int, bands: List<Overview.SavedBand>) {
            val file = vistaFile ?: return
            if (count < CROWDED || count != vistaCount || modified != vistaModified || wasDark != vistaDark) return
            val saved = bands.map { VistaCache.Band(it.left, it.top, it.right, it.bottom, it.png) }
            runCatching { VistaCache.write(file, modified, count, wasDark, scale, saved) }
        }

        /** Dedos, pase de hoja o la animación: se estira lo pintado y no se graba. */
        private fun pageMoving() = fingers.isNotEmpty() || flipAnim != null || flip?.decided == true || cameraMoving

        /** Grabar baldosas o tandas le sacaría el cuadro al trazo o al gesto. Borrar sí graba. */
        private fun bakeFrozen() = penStroke != null || (pageMoving() && !erasing)

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            tiles.shown = false
            overview.shutdown()
        }

        /** Con la ventana a la vista (o al dejar de verse) cambia cuántas baldosas le tocan. */
        override fun onVisibilityAggregated(isVisible: Boolean) {
            super.onVisibilityAggregated(isVisible)
            tiles.shown = isVisible
        }

        private fun updatePageCount() {
            contentStale = false
            if (!pages.paged) {
                pageCount = 1
                return
            }
            var edge = Float.NEGATIVE_INFINITY
            fun take(right: Float, bottom: Float) {
                if (right.isNaN() || bottom.isNaN()) return
                val v = pages.endOf(right, bottom)
                if (v > edge) edge = v
            }
            for (st in strokes) take(st.right, st.bottom)
            for (i in images) Elements.imageBounds(i).let { take(it.right, it.bottom) }
            for (t in texts) Elements.textBounds(t).let { take(it.right, it.bottom) }
            for (wd in widgets) take(wd.right, wd.bottom)
            lifted?.let {
                val b = it.t.box(it.bounds.left, it.bounds.top, it.bounds.right, it.bounds.bottom)
                take(b[2], b[3])
            }
            if (edge == Float.NEGATIVE_INFINITY) edge = Float.NaN
            val count = pages.count(edge)
            if (count != pageCount) {
                // Apareció o se fue una hoja: se repinta desde la más baja de las dos.
                val lo = min(count, pageCount) - 1
                val hi = max(count, pageCount)
                val area = if (pages.horizontal) {
                    RectF(pages.pageLeft(lo) - BIG, pages.top - BIG, pages.pageLeft(hi) + pages.width + BIG, pages.top + pages.height + BIG)
                } else {
                    RectF(pages.left - BIG, pages.pageTop(lo), pages.right + BIG, pages.pageTop(hi) + BIG)
                }
                tiles.invalidate(area, urgent = true)
                pageCount = count
                post { listener?.onPageCountChanged(count) }
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            // Al volver de otra app Android ya borró lo grabado en los nodos: se vuelve a grabar.
            if (chunks.recoverLost()) zoomDirty = true
            if (!zoomNode.hasDisplayList()) zoomDirty = true
            if (contentStale) updatePageCount()
            if (stale) {
                chunks.sync(strokes.subList(0, committedCount()))
                stale = false
            }
            view.set(camera.toWorldX(0f), camera.toWorldY(0f), camera.toWorldX(w), camera.toWorldY(h))
            // La foto alcanza sólo hasta un zoom, y sólo si sigue siendo esta nota.
            val held = vistaMode == VistaMode.HOLD && overview.hasImage
            if (held && (!overviewUsable() || camera.scale > overview.scale * MAX_UPSCALE)) {
                vistaMode = VistaMode.LIVE
                onNeedMeshes?.invoke()
            }
            camera.worldToScreen(worldToScreen)
            if (vistaMode != VistaMode.LIVE) {
                // Todavía no hay baldosas: el papel, las imágenes y la foto de la nota.
                paper.draw(canvas, paperStyle, camera.scale, camera.tx, camera.ty, w, h, dark, pages = pages, pageCount = pageCount)
                val save = canvas.save()
                canvas.concat(worldToScreen)
                drawLoose(canvas)
                if (vistaMode == VistaMode.HOLD && overview.hasImage && overviewUsable()) overview.draw(canvas)
                canvas.restoreToCount(save)
                basePending = false
                settledNow = !pageMoving()
                recordScaleNow = camera.scale
            } else {
                // Con el trazo en curso, o mientras se mueve la hoja, no se graba: se estira lo que ya está.
                val frozen = bakeFrozen()
                val still = !pageMoving() && penStroke == null
                val recordScale = tiles.recordScale(camera.scale, still)
                val ahead = if (pages.paged) pages.step else 0f
                val side = pages.horizontal
                tiles.neededArea(
                    view, needed,
                    padLeft = if (side) ahead * 0.35f else 0f,
                    padTop = if (side) 0f else ahead * 0.35f,
                    padRight = if (side) ahead else 0f,
                    padBottom = if (side) 0f else ahead,
                )
                val deadline = if (frozen) 0L else System.nanoTime() + CHUNK_BUDGET_NS
                var pending = chunks.update(needed.left, needed.top, needed.right, needed.bottom, recordScale, !frozen, deadline)
                for (r in chunks.urgentDamage) tiles.invalidate(r, urgent = true)
                for (r in chunks.damage) tiles.invalidate(r, urgent = false)
                for (r in damaged) tiles.invalidate(r, urgent = true)
                chunks.urgentDamage.clear()
                chunks.damage.clear()
                damaged.clear()
                // El papel ya está en las baldosas. Se pinta aparte sólo si falta una, aparece, o hay un hueco de goma.
                if (tiles.needsUnderlay(view)) {
                    paper.draw(canvas, paperStyle, camera.scale, camera.tx, camera.ty, w, h, dark, pages = pages, pageCount = pageCount)
                }
                for (img in images) if (RectF.intersects(needed, Elements.imageBounds(img))) ImageCache.touch(img.file)
                for (wd in widgets) if (wd is Media && wd.thumb != null && wd.right >= needed.left && wd.left <= needed.right &&
                    wd.bottom >= needed.top && wd.top <= needed.bottom
                ) ImageCache.touch(wd.thumb)

                val save = canvas.save()
                canvas.concat(worldToScreen)
                chunks.keepAlive(canvas) // antes que las baldosas
                // Mientras faltan baldosas (o están apareciendo) se ve debajo la imagen de toda la
                // nota, en vez del papel vacío. Se arma sólo en notas con muchos trazos a la vista,
                // que son las que tardan más de un cuadro; aunque esté vieja (después de escribir),
                // sirve igual hasta que llegan las baldosas.
                if (tiles.needsBackdrop(view)) {
                    drawImagesUnder(canvas)
                    val crowded = chunks.count(view.left, view.top, view.right, view.bottom) > CROWDED
                    if (crowded && !overview.hasImage && !overview.isCurrent(version)) {
                        overview.request(strokes.toList(), version, dark, vistaModified, vistaCount)
                    }
                    if (overview.hasImage && camera.scale <= overview.scale * MAX_UPSCALE && overviewUsable()) overview.draw(canvas)
                }
                canvas.restoreToCount(save)

                pending = tiles.draw(
                    canvas, view, camera.scale, camera.tx, camera.ty, !frozen, this,
                    padLeft = if (side) ahead * 0.35f else 0f,
                    padTop = if (side) 0f else ahead * 0.35f,
                    padRight = if (side) ahead else 0f,
                    padBottom = if (side) 0f else ahead,
                    record = !frozen,
                ) || pending
                basePending = pending
                settledNow = !pageMoving()
                recordScaleNow = recordScale
            }

            // El resaltador en curso (y su vista previa) queda debajo de la pluma, que se dibuja en [InkLayer].
            if (linePreview?.tool == Tool.HIGHLIGHTER || shapePreview?.tool == Tool.HIGHLIGHTER) {
                val preview = canvas.save()
                canvas.concat(worldToScreen)
                InkDraw.use { r -> drawPreviews(canvas, r, worldToScreen, under = true) }
                canvas.restoreToCount(preview)
            }
        }

        private var basePending = false
        private var settledNow = true
        private var recordScaleNow = 1f

        /** Pluma, marcador, texto y el cromo, encima del resaltador en curso. */
        fun drawInk(canvas: Canvas) {
            // Al empezar y al terminar de estirar un texto se rearma la foto una vez, no en cada movimiento.
            if (resizeText !== inkResizeTracked) {
                inkRev++
                inkResizeTracked = resizeText
            }
            inkWantFrame = false
            val save = canvas.save()
            canvas.concat(worldToScreen)
            if (vistaMode != VistaMode.LIVE) {
                drawVisibleTexts(canvas)
                drawInkExtras(canvas)
            } else {
                val frozen = bakeFrozen()
                val keyOk = inkNode.hasDisplayList() && inkKeyOver == chunks.overGen && inkKeyRev == inkRev
                val scaleOk = inkScale > 0f && abs(camera.scale - inkScale) <= inkScale * INK_SCALE_SLACK
                val covers = inkCovers()
                inkCover(inkQuery)
                val stable = !erasing && !frozen && view.width() > 1f &&
                    chunks.overStable(inkQuery.left, inkQuery.top, inkQuery.right, inkQuery.bottom)
                when {
                    !erasing && keyOk && covers && (scaleOk || frozen) -> drawFromPicture(canvas)
                    stable && inkBakeArmed -> {
                        recordInkPicture()
                        drawFromPicture(canvas)
                        inkBakeArmed = false
                    }
                    stable -> {
                        inkBakeArmed = true
                        drawLiveInk(canvas)
                        inkWantFrame = true
                    }
                    else -> {
                        inkBakeArmed = false
                        drawLiveInk(canvas)
                    }
                }
            }
            canvas.restoreToCount(save)
            if (found.isNotEmpty()) drawFound(canvas, worldToScreen)
            if (zoomOn) drawZoom(canvas, worldToScreen)
            drawLasso(canvas)
            drawSelection(canvas)
            captureRect?.let { drawCapture(canvas, it, worldToScreen) }
            textFrame?.let { drawTextFrame(canvas, it, worldToScreen) }
            var pending = drawLaser(canvas)
            drawFlipShade(canvas)
            if (flipAnim != null || flip?.decided == true) pending = true
            if (vistaMode == VistaMode.LIVE && !pending && !inkWantFrame && settledNow && penPointer == NONE && fresh.isEmpty() && !bakeFrozen()) {
                prepareOverview()
                pending = chunks.prewarm(recordScaleNow, System.nanoTime() + PREWARM_NS)
            }
            // Mientras se escribe o se mueve la hoja no se pide otro cuadro para terminar baldosas.
            val moreTiles = vistaMode == VistaMode.LIVE && !bakeFrozen() && (basePending || inkWantFrame)
            if (pending || moreTiles) {
                postInvalidateOnAnimation()
                ink.postInvalidateOnAnimation()
            }
        }

        /** Imágenes y gráficos, sin baldosas: mientras la nota se muestra con la foto guardada. */
        /**
         * Las imágenes a la vista (las hojas de un PDF importado, las fotos), debajo de las
         * baldosas: mientras la hoja se mueve no se graban baldosas nuevas, y sin esto las
         * páginas aparecían recién al frenar. Dibujar una imagen ya decodificada es una textura
         * en la GPU; donde la baldosa ya está, la tapa con lo mismo.
         */
        private fun drawImagesUnder(canvas: Canvas) {
            for (img in images) {
                val bounds = Elements.imageBounds(img)
                if (!RectF.intersects(view, bounds)) continue
                val bitmap = ImageCache.get(img.file) { damage(bounds) } ?: continue
                Elements.drawImage(canvas, img, bitmap)
            }
        }

        private fun drawLoose(canvas: Canvas) {
            val l = view.left - view.width()
            val t = view.top - view.height()
            val r = view.right + view.width()
            val b = view.bottom + view.height()
            for (img in images) {
                val bounds = Elements.imageBounds(img)
                if (bounds.right < l || bounds.left > r || bounds.bottom < t || bounds.top > b) continue
                val bitmap = ImageCache.get(img.file) { damage(bounds) } ?: continue
                Elements.drawImage(canvas, img, bitmap)
                ImageCache.touch(img.file)
            }
            for (wd in widgets) {
                if (wd.right < l || wd.left > r || wd.bottom < t || wd.top > b) continue
                val area = RectF(wd.left, wd.top, wd.right, wd.bottom)
                painter.draw(canvas, wd, dark) { f -> ImageCache.get(f) { damage(area) } }
                if (wd is Media && wd.thumb != null) ImageCache.touch(wd.thumb)
            }
        }

        private fun drawVisibleTexts(canvas: Canvas) {
            for (txt in texts) {
                val shown = shownText(txt)
                if (!RectF.intersects(view, Elements.textBounds(shown))) continue
                Elements.drawText(canvas, shown, textPaint, Appearance.ink(shown.color, Tool.PEN, dark))
            }
        }

        /** Vistas previas y lo que se está moviendo: nunca entran en la foto. */
        private fun drawInkExtras(canvas: Canvas) {
            val over = linePreview?.tool == Tool.PEN || linePreview?.tool == Tool.MARKER ||
                shapePreview?.tool == Tool.PEN || shapePreview?.tool == Tool.MARKER
            if (over) InkDraw.use { r -> drawPreviews(canvas, r, worldToScreen, under = false) }
            drawLifted(canvas)
        }

        private fun drawLifted(canvas: Canvas) {
            lifted?.let { l ->
                val inner = canvas.save()
                canvas.translate(l.t.dx, l.t.dy)
                canvas.rotate(l.t.degrees)
                canvas.scale(l.t.a, l.t.a)
                canvas.drawRenderNode(l.node)
                canvas.restoreToCount(inner)
            }
        }

        /** Cada tanda de pluma y cada texto, como venía. */
        private fun drawLiveInk(canvas: Canvas) {
            chunks.forEachNode(view.left, view.top, view.right, view.bottom, under = false) { canvas.drawRenderNode(it) }
            chunks.drawUnrecordedOver(canvas, view.left, view.top, view.right, view.bottom)
            if (fresh.isNotEmpty() || linePreview != null || shapePreview != null) {
                InkDraw.use { r ->
                    for (s in fresh) {
                        val mesh = s.display(dark) ?: continue
                        r.draw(canvas, mesh, worldToScreen)
                    }
                    drawPreviews(canvas, r, worldToScreen, under = false)
                }
            }
            drawVisibleTexts(canvas)
            drawLifted(canvas)
        }

        private fun drawFromPicture(canvas: Canvas) {
            val layer = canvas.save()
            canvas.translate(inkWorld.left, inkWorld.top)
            canvas.scale(1f / inkSharp, 1f / inkSharp)
            canvas.drawRenderNode(inkNode)
            canvas.restoreToCount(layer)
            resizeText?.let { txt ->
                val shown = shownText(txt)
                if (RectF.intersects(view, Elements.textBounds(shown))) {
                    Elements.drawText(canvas, shown, textPaint, Appearance.ink(shown.color, Tool.PEN, dark))
                }
            }
            drawInkExtras(canvas)
        }

        private fun inkCover(out: RectF) {
            out.set(
                view.left - view.width() * INK_PAD,
                view.top - view.height() * INK_PAD,
                view.right + view.width() * INK_PAD,
                view.bottom + view.height() * INK_PAD,
            )
        }

        private fun inkCovers(): Boolean {
            if (!inkNode.hasDisplayList() || inkSharp <= 0f) return false
            return view.left >= inkWorld.left - 0.5f && view.top >= inkWorld.top - 0.5f &&
                view.right <= inkWorld.right + 0.5f && view.bottom <= inkWorld.bottom + 0.5f
        }

        /** Graba la pluma, el marcador y el texto en una textura del tamaño de la pantalla. */
        private fun recordInkPicture() {
            if (view.width() < 1f || view.height() < 1f) return
            inkCover(inkWorld)
            val wantW = ceil(inkWorld.width() * camera.scale).toInt().coerceAtLeast(1)
            val wantH = ceil(inkWorld.height() * camera.scale).toInt().coerceAtLeast(1)
            val longSide = max(wantW, wantH)
            val fit = if (longSide > INK_MAX_PX) INK_MAX_PX.toFloat() / longSide else 1f
            val pw = (wantW * fit).toInt().coerceAtLeast(1)
            val ph = (wantH * fit).toInt().coerceAtLeast(1)
            inkSharp = pw / inkWorld.width().coerceAtLeast(1f)
            inkScale = camera.scale
            inkNode.setPosition(0, 0, pw, ph)
            val rc = inkNode.beginRecording()
            inkMatrix.setScale(inkSharp, inkSharp)
            inkMatrix.postTranslate(-inkWorld.left * inkSharp, -inkWorld.top * inkSharp)
            rc.concat(inkMatrix)
            val l = inkWorld.left
            val t = inkWorld.top
            val rgt = inkWorld.right
            val b = inkWorld.bottom
            chunks.forEachNode(l, t, rgt, b, under = false) { rc.drawRenderNode(it) }
            if (fresh.isNotEmpty()) {
                InkDraw.use { renderer ->
                    for (s in fresh) {
                        if (!s.intersects(l, t, rgt, b)) continue
                        val mesh = s.display(dark) ?: continue
                        renderer.draw(rc, mesh, inkMatrix)
                    }
                }
            }
            val skip = resizeText
            for (txt in texts) {
                if (txt === skip) continue
                if (!RectF.intersects(inkWorld, Elements.textBounds(txt))) continue
                Elements.drawText(rc, txt, textPaint, Appearance.ink(txt.color, Tool.PEN, dark))
            }
            inkNode.endRecording()
            inkKeyOver = chunks.overGen
            inkKeyRev = inkRev
        }

        override fun invalidate() {
            super.invalidate()
            ink.invalidate()
        }

        private val zoomNode = RenderNode("tinta-lupa").apply { clipToBounds = true }
        private val zoomMatrix = Matrix()
        private val zoomFrame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2 * density
            color = accent
        }
        private val zoomShade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent and 0x00FFFFFF or 0x1A000000 }
        private val zoomShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 }
        private val zoomClip = Path()

        /** El recuadro en la hoja y, abajo, el panel con lo que hay en él aumentado. */
        private fun drawZoom(canvas: Canvas, worldToScreen: Matrix) {
            val b = zoomBoxOnScreen()
            canvas.drawRect(b, zoomShade)
            canvas.drawRect(b, zoomFrame)
            val p = zoomPanel
            val r = 14 * density
            canvas.drawRoundRect(p.left, p.top + 2 * density, p.right, p.bottom + 3 * density, r, r, zoomShadow)
            if (zoomDirty) recordZoom()
            val save = canvas.save()
            zoomClip.rewind()
            zoomClip.addRoundRect(p, r, r, Path.Direction.CW)
            canvas.clipPath(zoomClip)
            canvas.drawRenderNode(zoomNode)
            // Lo recién escrito (todavía fuera de las tandas) y las vistas previas, encima.
            zoomMatrix.setScale(zoomScale, zoomScale)
            zoomMatrix.postTranslate(p.left - zoomBox.left * zoomScale, p.top - zoomBox.top * zoomScale)
            canvas.concat(zoomMatrix)
            InkDraw.use { rd ->
                for (st in fresh) if (st.intersects(zoomBox.left, zoomBox.top, zoomBox.right, zoomBox.bottom)) {
                    rd.draw(canvas, st.display(dark) ?: continue, zoomMatrix)
                }
                drawPreviews(canvas, rd, zoomMatrix, under = true)
                drawPreviews(canvas, rd, zoomMatrix, under = false)
            }
            canvas.restoreToCount(save)
            canvas.drawRoundRect(p, r, r, zoomFrame)
        }

        /** Graba lo que hay dentro del recuadro, al aumento del panel. */
        private fun recordZoom() {
            zoomDirty = false
            val p = zoomPanel
            zoomNode.setPosition(p.left.toInt(), p.top.toInt(), p.right.toInt(), p.bottom.toInt())
            val rc = zoomNode.beginRecording()
            val w = p.width()
            val h = p.height()
            val ox = p.left - p.left.toInt()
            val oy = p.top - p.top.toInt()
            paper.draw(rc, paperStyle, zoomScale, ox - zoomBox.left * zoomScale, oy - zoomBox.top * zoomScale, w + 2, h + 2, dark, pages = pages, pageCount = pageCount)
            rc.translate(ox, oy)
            rc.scale(zoomScale, zoomScale)
            rc.translate(-zoomBox.left, -zoomBox.top)
            val box = RectF(zoomBox)
            for (img in images) {
                val bounds = Elements.imageBounds(img)
                if (!RectF.intersects(box, bounds)) continue
                ImageCache.get(img.file) { damage(bounds) }?.let { Elements.drawImage(rc, img, it) }
            }
            for (wd in widgets) {
                if (wd.right < box.left || wd.left > box.right || wd.bottom < box.top || wd.top > box.bottom) continue
                val area = RectF(wd.left, wd.top, wd.right, wd.bottom)
                painter.draw(rc, wd, dark) { f -> ImageCache.get(f) { damage(area) } }
            }
            val m = Matrix().apply { setScale(zoomScale, zoomScale) }
            val committed = strokes.subList(0, committedCount())
            InkDraw.use { rd ->
                paintInk(committed) { st ->
                    if (st.intersects(box.left, box.top, box.right, box.bottom)) rd.draw(rc, st.display(dark) ?: return@paintInk, m)
                }
            }
            for (txt in texts) {
                val shown = shownText(txt)
                if (!RectF.intersects(box, Elements.textBounds(shown))) continue
                Elements.drawText(rc, shown, textPaint, Appearance.ink(shown.color, Tool.PEN, dark))
            }
            zoomNode.endRecording()
        }

        private fun drawLasso(canvas: Canvas) {
            val path = lassoPath ?: return
            val pts = path.data
            lassoScreen.rewind()
            for (k in 0 until path.size / 2) {
                val x = screenX(pts[2 * k])
                val y = screenY(pts[2 * k + 1])
                if (k == 0) lassoScreen.moveTo(x, y) else lassoScreen.lineTo(x, y)
            }
            canvas.drawPath(lassoScreen, outline)
        }

        /** El borde de lo elegido (girado si se está girando), la manija de escala y la de giro. */
        private fun drawSelection(canvas: Canvas) {
            if (!selectionCorners(corners)) return
            outlinePath.rewind()
            outlinePath.moveTo(corners[0], corners[1])
            for (k in 1..3) outlinePath.lineTo(corners[2 * k], corners[2 * k + 1])
            outlinePath.close()
            canvas.drawPath(outlinePath, outline)
            if (pending != null) return
            val r = HANDLE_RADIUS * density
            val textBox = selectedText != null && selection?.count == 1
            if (!textBox) {
                canvas.drawCircle(corners[4], corners[5], r, handleFill)
                canvas.drawCircle(corners[4], corners[5], r, handleRing)
            }
            rotateHandle(corners, handle)
            val mx = (corners[0] + corners[2]) / 2
            val my = (corners[1] + corners[3]) / 2
            handleRing.color = accent
            canvas.drawLine(mx, my, handle.x, handle.y, handleRing)
            handleRing.color = 0xFFFFFFFF.toInt()
            canvas.drawCircle(handle.x, handle.y, r, handleFill)
            canvas.drawCircle(handle.x, handle.y, r * 0.45f, handleRing)
            lifted?.takeIf { gesture == ROTATE }?.let { l ->
                angleText.color = accent
                val deg = ((Math.round(l.t.degrees) % 360) + 360) % 360
                canvas.drawText("$deg°", handle.x, handle.y - r * 1.8f, angleText)
            }
            if (textBox) drawTextHandles(canvas)
        }

        /** Manijas en los bordes y las esquinas del recuadro, para cambiarle el tamaño sin la letra. */
        private fun drawTextHandles(canvas: Canvas) {
            val t = selectedText ?: return
            val box = if (resizeText === t) resizeBox else RectF(t.left, t.top, t.left + t.width, t.top + t.height)
            val pts = floatArrayOf(
                box.left, box.top, box.centerX(), box.top, box.right, box.top,
                box.right, box.centerY(), box.right, box.bottom, box.centerX(), box.bottom,
                box.left, box.bottom, box.left, box.centerY(),
            )
            val radius = HANDLE_RADIUS * density * 0.75f
            for (i in pts.indices step 2) {
                val x = screenX(pts[i])
                val y = screenY(pts[i + 1])
                canvas.drawCircle(x, y, radius, handleFill)
                canvas.drawCircle(x, y, radius, handleRing)
            }
        }

        /** La línea recta y la figura en curso; en una nota con hojas, sólo lo que cae en la hoja. */
        private fun drawPreviews(canvas: Canvas, r: androidx.ink.rendering.android.canvas.CanvasStrokeRenderer, m: Matrix, under: Boolean) {
            val line = linePreview?.takeIf { (it.tool == Tool.HIGHLIGHTER) == under }
            val shape = shapePreview?.takeIf { (it.tool == Tool.HIGHLIGHTER) == under }
            if (line == null && shape == null) return
            val save = canvas.save()
            writingClip?.let { canvas.clipRect(it) }
            line?.display(dark)?.let { r.draw(canvas, it, m) }
            shape?.display(dark)?.let { r.draw(canvas, it, m) }
            canvas.restoreToCount(save)
        }

        private val captureShade = Paint().apply { color = 0x59000000 }
        private val captureEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2 * density
            color = accent
        }
        private val captureCorner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4 * density
            strokeCap = Paint.Cap.ROUND
            color = accent
        }
        private val captureScreen = RectF()

        private val textFrameFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent and 0x00FFFFFF or 0x22000000 }
        private val textFrameEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2 * density
            color = accent
        }

        /** El recuadro del texto, mientras se arrastra. */
        private fun drawTextFrame(canvas: Canvas, world: RectF, worldToScreen: Matrix) {
            val r = RectF(world)
            worldToScreen.mapRect(r)
            canvas.drawRect(r, textFrameFill)
            canvas.drawRect(r, textFrameEdge)
            val c = min(12 * density, min(r.width(), r.height()) / 3f)
            if (c <= 0f) return
            for ((x, dx) in listOf(r.left to c, r.right to -c)) {
                for ((y, dy) in listOf(r.top to c, r.bottom to -c)) {
                    canvas.drawLine(x, y, x + dx, y, textFrameEdge)
                    canvas.drawLine(x, y, x, y + dy, textFrameEdge)
                }
            }
        }

        /** La captura: afuera oscurecido, el borde y las esquinas marcadas. */
        private fun drawCapture(canvas: Canvas, world: RectF, worldToScreen: Matrix) {
            val r = captureScreen
            worldToScreen.mapRect(r, world)
            val w = width.toFloat()
            val h = height.toFloat()
            canvas.drawRect(0f, 0f, w, r.top, captureShade)
            canvas.drawRect(0f, r.bottom, w, h, captureShade)
            canvas.drawRect(0f, r.top, r.left, r.bottom, captureShade)
            canvas.drawRect(r.right, r.top, w, r.bottom, captureShade)
            canvas.drawRect(r, captureEdge)
            val c = min(14 * density, min(r.width(), r.height()) / 3)
            for ((x, dx) in listOf(r.left to c, r.right to -c)) {
                for ((y, dy) in listOf(r.top to c, r.bottom to -c)) {
                    canvas.drawLine(x, y, x + dx, y, captureCorner)
                    canvas.drawLine(x, y, x, y + dy, captureCorner)
                }
            }
        }

        private val foundFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x38FFB300 }
        private val foundCurrentFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66FFB300 }
        private val foundEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2 * density
            color = 0xFFF29900.toInt()
        }
        private val foundRect = RectF()

        /** Lo encontrado, como resaltado: más fuerte y con borde el elegido. */
        private fun drawFound(canvas: Canvas, worldToScreen: Matrix) {
            val pad = 4 * density
            val r = 6 * density
            for ((k, box) in found.withIndex()) {
                worldToScreen.mapRect(foundRect, box)
                foundRect.inset(-pad, -pad)
                if (foundRect.right < 0 || foundRect.left > width || foundRect.bottom < 0 || foundRect.top > height) continue
                canvas.drawRoundRect(foundRect, r, r, if (k == foundCurrent) foundCurrentFill else foundFill)
                if (k == foundCurrent) canvas.drawRoundRect(foundRect, r, r, foundEdge)
            }
        }

        /** La estela del láser: se borra sola. Devuelve true si todavía queda algo. */
        private fun drawLaser(canvas: Canvas): Boolean {
            if (laser.isEmpty()) return false
            val now = android.os.SystemClock.uptimeMillis()
            laser.removeAll { now - it.upAt > LASER_FADE_MS }
            for (trail in laser) {
                val pts = trail.points.data
                for (k in 1 until trail.times.size) {
                    val age = now - trail.times[k]
                    val tail = (1f - (age - LASER_TAIL_MS).coerceAtLeast(0L) / LASER_FADE_MS.toFloat()).coerceIn(0f, 1f)
                    val after = if (trail.upAt == Long.MAX_VALUE) 1f else (1f - (now - trail.upAt) / LASER_FADE_MS.toFloat()).coerceIn(0f, 1f)
                    val a = min(tail, after)
                    if (a <= 0f) continue
                    val x0 = screenX(pts[2 * k - 2])
                    val y0 = screenY(pts[2 * k - 1])
                    val x1 = screenX(pts[2 * k])
                    val y1 = screenY(pts[2 * k + 1])
                    laserGlow.color = (((0x60 * a).toInt()) shl 24) or 0xFF1A1A
                    laserCore.color = (((0xFF * a).toInt()) shl 24) or 0xFF4A3A
                    canvas.drawLine(x0, y0, x1, y1, laserGlow)
                    canvas.drawLine(x0, y0, x1, y1, laserCore)
                }
            }
            return laser.isNotEmpty()
        }

        // --- Contenido de cada baldosa ---

        override fun record(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, scale: Float) {
            val px = Tiles.SIZE.toFloat()
            paper.draw(canvas, paperStyle, scale, -left * scale, -top * scale, px, px, dark, pages = pages, pageCount = pageCount)
            val save = canvas.save()
            canvas.scale(scale, scale)
            canvas.translate(-left, -top)
            val box = RectF(left, top, right, bottom)
            for (img in images) {
                val bounds = Elements.imageBounds(img)
                if (!RectF.intersects(box, bounds)) continue
                // Si todavía no está decodificada, se pide y se repinta cuando llegue.
                val bitmap = ImageCache.get(img.file) { damage(bounds) } ?: continue
                Elements.drawImage(canvas, img, bitmap)
            }
            // Gráficos y figuras debajo de la tinta, para poder anotarlos.
            for (wd in widgets) {
                if (wd.right < left || wd.left > right || wd.bottom < top || wd.top > bottom) continue
                val area = RectF(wd.left, wd.top, wd.right, wd.bottom)
                painter.draw(canvas, wd, dark) { f -> ImageCache.get(f) { damage(area) } }
            }
            // Sólo el resaltador. La pluma y el texto van en [InkLayer], encima del trazo en curso.
            chunks.forEachNode(left, top, right, bottom, under = true) { canvas.drawRenderNode(it) }
            canvas.restoreToCount(save)
        }

        override fun cost(left: Float, top: Float, right: Float, bottom: Float) = chunks.count(left, top, right, bottom, under = true)
    }

    /** La pluma, el marcador y el texto, encima del resaltador. */
    private inner class InkLayer(context: Context) : View(context) {
        init {
            setWillNotDraw(false)
        }

        override fun onDraw(canvas: Canvas) = dry.drawInk(canvas)
    }

    /** Lista de floats que crece, sin cajas. */
    internal class Floats {
        var data = FloatArray(512)
            private set
        var size = 0
            private set

        fun add(x: Float, y: Float) {
            if (size + 2 > data.size) data = data.copyOf(data.size * 2)
            data[size++] = x
            data[size++] = y
        }

        fun clear() {
            size = 0
        }

        fun toArray(): FloatArray = data.copyOf(size)
    }

    internal companion object {
        const val NONE = -1
        internal const val DOUBLE_TAP_MS = 320L

        // Gestos sobre lo elegido.
        const val MOVE = 1
        const val SCALE = 2
        const val ROTATE = 3

        /** Arrastrar un borde del recuadro de texto. */
        const val RESIZE = 4

        /** La manija de girar, a esta distancia (dp) del borde de arriba. */
        const val ROTATE_OFFSET = 30f

        /** A menos de estos grados de un ángulo recto, el giro se pega. */
        const val ROTATE_SNAP = 4.0

        // Láser: la cola se apaga después de LASER_TAIL_MS, y todo se va en LASER_FADE_MS.
        const val LASER_TAIL_MS = 900L
        const val LASER_FADE_MS = 700L

        /** Un toque dura menos que esto. */
        const val TAP_MS = 350L

        /** Mantener apretado con el lazo para pegar. */
        const val LONG_PRESS_MS = 500L

        /** Lado mínimo (dp en pantalla) de una captura; menos es un toque. */
        const val CAPTURE_MIN_DP = 16f

        /** Margen (dp) que se deja alrededor de lo encontrado al llevar la vista hasta ahí. */
        const val FOCUS_MARGIN = 48f

        /** Alto mínimo (dp en pantalla) con que se muestra un renglón encontrado. */
        const val FOCUS_READABLE_DP = 26f

        // Lupa: alto del recuadro en dp del mundo (unos 2 renglones), y cuánto avanza.
        const val ZOOM_HEIGHT = 80f
        const val ZOOM_MIN_HEIGHT = 30f
        const val ZOOM_MAX_HEIGHT = 240f
        const val ZOOM_STEP = 0.5f
        const val ZOOM_ADVANCE_AT = 0.72f

        /** Hasta estos trazos corridos, las mallas de Android se arman antes de mostrarlos. */
        const val WARM_NOW_LIMIT = 1500

        /** Trazos a la vista a partir de los cuales conviene la imagen de toda la nota. */
        const val CROWDED = 1500

        /** La foto de la pluma cubre la vista y este margen, para poder desplazar sin rehacerla. */
        private const val INK_PAD = 0.35f

        /** Lado mayor de esa foto. Más grande no entra en la GPU de la tablet. */
        private const val INK_MAX_PX = 4096

        /** Con el zoom quieto, se rehace la foto si la escala cambió más que esto. */
        private const val INK_SCALE_SLACK = 0.02f

        /** Cuánto se puede agrandar esa imagen (borrosa, pero mejor que el papel vacío). */
        const val MAX_UPSCALE = 4f

        /** Cada cuánto, como mucho, se rehace esa imagen de antemano. */
        const val OVERVIEW_EVERY_MS = 20_000L
        const val PALM_GRACE_MS = 400L

        /** Por debajo de esto el círculo del borrador no se vuelve a pintar. */
        const val CURSOR_SLOP_PX = 0.5f

        /** La punta quieta, en el mismo punto, este tiempo elige el borrador sin soltar. */
        const val ERASER_HOLD_MS = 500L

        /** Tiempo por cuadro para grabar tandas de trazos que no corren prisa. */
        const val CHUNK_BUDGET_NS = 6_000_000L

        /** Tiempo por cuadro para grabar tandas lejanas con la vista quieta. */
        const val PREWARM_NS = 4_000_000L

        /** El pase de hoja: un desliz corto no cuenta, y la hoja sigue al dedo hasta esta fracción. */
        const val FLIP_ARM_DP = 32f
        const val FLIP_COMMIT_DP = 72f
        const val FLIP_FOLLOW = 0.42f

        /** Lugar que queda después de la última hoja antes de que empiece a costar, en dp. */
        const val PULL_REST_DP = 56f

        /** Cuánto hay que tirar (de dedo) para que se agregue una hoja, en dp. */
        const val PULL_ADD_DP = 150f

        /** Cuánto se corre la vista por cada dp de dedo al tirar. */
        const val PULL_RESIST = 0.4f

        /** Del final de la hoja al «+», en dp. */
        const val PULL_GAP_DP = 14f
        const val FLIP_NS = 170_000_000L

        /** Lo que tarda la vista en ir sola a otro lugar (una hoja, lo encontrado, ajustar, doble toque). */
        const val GLIDE_NS = 300_000_000L

        /** Velocidad mínima (dp/s) al soltar para que la hoja siga deslizándose: más lento, se queda. */
        const val MIN_FLING_DP = 350f

        /** Con hojas, cuánto puede pasar el borde de la primera o la última al deslizar. */
        const val PAGE_EDGE_DP = 16f

        /** Mientras la vista se desliza sola, se piden las imágenes que van a aparecer en este tiempo (s). */
        const val LOOK_AHEAD_S = 0.3f

        /** Rebote al llegar al borde deslizando. */
        const val FLING_OVER_DP = 40f

        /** Si un eje va a menos de esta parte del otro, el deslizamiento va derecho por el otro. */
        const val AXIS_LOCK = 0.35f

        /** Soltar el último dedo antes de esto después de un pellizco no desliza. */
        const val PINCH_GRACE_MS = 150L

        /** Margen de la hoja al ancho de la ventana, a cada lado. */
        const val PAGE_FIT_PAD_DP = 12f

        /** Cuánto se puede alejar el segundo toque del primero en un doble toque. */
        const val DOUBLE_TAP_SLOP_DP = 40f

        /** El doble toque acerca a este múltiplo del ancho de la hoja (o de 100 %). */
        const val DOUBLE_TAP_NEAR = 2f

        /** Imán del zoom al pellizcar: a menos de esta proporción de 100 % o del ancho de hoja, se queda ahí. */
        const val ZOOM_SNAP = 0.03f

        /** Los trazos frescos pasan a las baldosas cuando el lápiz descansa este tiempo... */
        const val MERGE_DELAY_MS = 700L

        /** ...o cuando se juntan estos. */
        const val MAX_FRESH = 48

        /** Separación (dp) de los puntos de una línea recta. */
        const val LINE_STEP = 4f
        const val SNAP_DEGREES = 4.0
        const val STYLUS_BUTTONS = MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY

        /** Lápiz quieto al final de un trazo: figura. */
        const val SHAPE_HOLD_MS = 600L

        /** Cuánto (dp de pantalla) puede temblar el lápiz y seguir contando como quieto. */
        const val HOLD_SLOP = 4f
        const val SHAPE_POINT_MS = 40L

        // Lazo, en dp de pantalla.
        const val TAP_SLOP = 10f
        const val TOUCH_SLOP = 6f
        const val SELECTION_PAD = 8f
        const val HANDLE_RADIUS = 9f
        const val HANDLE_TOUCH = 28f
        const val MIN_SELECTION = 12f
        const val DUPLICATE_OFFSET = 24f
        const val MAX_SCALE = 20f

        /** Margen de sobra al repintar las hojas, en dp del mundo. */
        const val BIG = 4000f

        /** Arma las copias movidas: un hilo para que nunca haya dos a la vez. */
        val selectionWork = Executors.newSingleThreadExecutor { Thread(it, "tinta-seleccion") }
    }
}

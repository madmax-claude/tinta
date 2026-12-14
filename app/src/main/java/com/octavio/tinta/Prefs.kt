package com.octavio.tinta

import android.content.Context
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.core.content.edit
import com.octavio.tinta.canvas.NoteCanvasView
import com.octavio.tinta.model.Background
import com.octavio.tinta.model.LassoFilter
import com.octavio.tinta.model.PageLayout
import com.octavio.tinta.model.PageSize
import com.octavio.tinta.model.Pen
import com.octavio.tinta.model.SmallSheet
import com.octavio.tinta.storage.Designs
import java.io.File

/** Preferencias de la app: modo oscuro, lápices de la barra, colores guardados, lazo, hojas nuevas. */
class Prefs(context: Context) {
    private val p = context.getSharedPreferences("tinta", Context.MODE_PRIVATE)
    private val dir by lazy { context.filesDir }

    var dark: Boolean
        get() = p.getBoolean("dark", false)
        set(v) = p.edit { putBoolean("dark", v) }

    var pens: List<Pen>
        get() = Pen.listFromJson(p.getString("pens", null))
        set(v) = p.edit { putString("pens", Pen.listToJson(v)) }

    var selectedPen: Int
        get() = p.getInt("pen", 0)
        set(v) = p.edit { putInt("pen", v) }

    /** Lo elegido en la barra: lápiz, borrador o lazo. */
    var mode: NoteCanvasView.Mode
        get() = NoteCanvasView.Mode.entries.getOrNull(p.getInt("mode", -1))
            ?: if (p.getBoolean("eraser", false)) NoteCanvasView.Mode.ERASER else NoteCanvasView.Mode.PEN
        set(v) = p.edit { putInt("mode", v.ordinal) }

    /** El orden de las herramientas de la barra lateral (las que no estén, al final). */
    var dockOrder: List<com.octavio.tinta.ui.ToolDock.Tool>
        get() = p.getString("dockOrder", null)?.split(',')?.mapNotNull { n ->
            // Video quedó dentro de Imagen; ese lugar lo ocupa Texto.
            val name = if (n == "VIDEO") "TEXT" else n
            com.octavio.tinta.ui.ToolDock.Tool.entries.firstOrNull { it.name == name }
        }?.distinct().orEmpty()
        set(v) = p.edit { putString("dockOrder", v.joinToString(",") { it.name }) }

    /** Color de hoja para las notas nuevas (el último elegido), o null para el de siempre. */
    var newPaperColor: Int?
        get() = p.getInt("newPaperColor", 0).takeIf { it != 0 }
        set(v) = p.edit { putInt("newPaperColor", v ?: 0) }

    /** Colores de la interfaz elegidos en Configuración (null: los de siempre). */
    var topBarColor: Int?
        get() = p.getInt("topBarColor", 0).takeIf { it != 0 }
        set(v) = p.edit { putInt("topBarColor", v ?: 0) }
    var toolsColor: Int?
        get() = p.getInt("toolsColor", 0).takeIf { it != 0 }
        set(v) = p.edit { putInt("toolsColor", v ?: 0) }
    var tabColor: Int?
        get() = p.getInt("tabColor", 0).takeIf { it != 0 }
        set(v) = p.edit { putInt("tabColor", v ?: 0) }

    /** Menú principal: la barra de carpetas y el fondo de la lista de notas. */
    var menuColor: Int?
        get() = p.getInt("menuColor", 0).takeIf { it != 0 }
        set(v) = p.edit { putInt("menuColor", v ?: 0) }
    var listColor: Int?
        get() = p.getInt("listColor", 0).takeIf { it != 0 }
        set(v) = p.edit { putInt("listColor", v ?: 0) }

    /** Fondo del mapa de nodos; null: el de la lista de notas. */
    var mapColor: Int?
        get() = p.getInt("mapColor", 0).takeIf { it != 0 }
        set(v) = p.edit { putInt("mapColor", v ?: 0) }

    /** Color de los nodos del mapa (y de sus vínculos al elegir uno); null: el de la app. */
    var nodeColor: Int?
        get() = p.getInt("nodeColor", 0).takeIf { it != 0 }
        set(v) = p.edit { putInt("nodeColor", v ?: 0) }

    /**
     * Imagen de la barra de carpetas y del fondo de la lista. El número es 0 si no hay imagen;
     * cambia al elegir otra, para que la pantalla se vuelva a armar. La opacidad va de 0 a 100.
     */
    var menuImage: Long
        get() = p.getLong("menuImage", 0L)
        set(v) = p.edit { putLong("menuImage", v) }
    var menuImageAlpha: Int
        get() = p.getInt("menuImageAlpha", DEFAULT_IMAGE_ALPHA).coerceIn(0, 100)
        set(v) = p.edit { putInt("menuImageAlpha", v.coerceIn(0, 100)) }
    var listImage: Long
        get() = p.getLong("listImage", 0L)
        set(v) = p.edit { putLong("listImage", v) }
    var listImageAlpha: Int
        get() = p.getInt("listImageAlpha", DEFAULT_IMAGE_ALPHA).coerceIn(0, 100)
        set(v) = p.edit { putInt("listImageAlpha", v.coerceIn(0, 100)) }

    fun menuWallpaper(): File? = wallpaper(MENU_WALL, menuImage)
    fun listWallpaper(): File? = wallpaper(LIST_WALL, listImage)
    fun menuWallpaperFile(): File = File(dir, MENU_WALL)
    fun listWallpaperFile(): File = File(dir, LIST_WALL)

    private fun wallpaper(name: String, stamp: Long): File? =
        File(dir, name).takeIf { stamp != 0L && it.isFile }

    /** Letra de las herramientas, las hojas y el menú. Ver [com.octavio.tinta.ui.Fonts]. */
    var font: String
        get() = p.getString("font", "sans") ?: "sans"
        set(v) = p.edit { putString("font", v) }

    /** Todo lo de Configuración que cambia cómo se arma la pantalla (si cambia, se vuelve a armar). */
    val look: String
        get() = "$helpMessages/$topBarColor/$toolsColor/$tabColor/$menuColor/$listColor/" +
            "$menuImage/$menuImageAlpha/$listImage/$listImageAlpha/$font/$mapColor/$nodeColor"

    /** Mostrar los mensajes de ayuda ([Help]). */
    var helpMessages: Boolean
        get() = p.getBoolean("helpMessages", true)
        set(v) = p.edit { putBoolean("helpMessages", v) }

    /** Ya se explicó cómo se usa la captura. */
    var captureHintShown: Boolean
        get() = p.getBoolean("captureHint", false)
        set(v) = p.edit { putBoolean("captureHint", v) }

    /**
     * La imagen del portapapeles del sistema (Imágenes/Tinta, un solo archivo que se reescribe).
     * Así otra app puede pegar la captura; el de la nota es [com.octavio.tinta.model.Clipboard].
     */
    var clipboardImage: String?
        get() = p.getString("clipboardImage", null)
        set(v) = p.edit { if (v == null) remove("clipboardImage") else putString("clipboardImage", v) }

    /** El borrador saca sólo la parte que toca. */
    var eraserPartial: Boolean
        get() = p.getBoolean("eraserPartial", false)
        set(v) = p.edit { putBoolean("eraserPartial", v) }

    var holdToErase: Boolean
        get() = p.getBoolean("holdToErase", true)
        set(v) = p.edit { putBoolean("holdToErase", v) }

    var holdForShapes: Boolean
        get() = p.getBoolean("holdForShapes", true)
        set(v) = p.edit { putBoolean("holdForShapes", v) }

    /** Toque con dos dedos deshace; con tres, rehace. */
    var fingerUndo: Boolean
        get() = p.getBoolean("fingerUndo", true)
        set(v) = p.edit { putBoolean("fingerUndo", v) }

    var lassoFilter: LassoFilter
        get() = LassoFilter(
            p.getBoolean("lassoPens", true),
            p.getBoolean("lassoHighlighters", true),
            p.getBoolean("lassoImages", true),
            p.getBoolean("lassoTexts", true),
            p.getBoolean("lassoWidgets", true),
        )
        set(v) = p.edit {
            putBoolean("lassoPens", v.pens)
            putBoolean("lassoHighlighters", v.highlighters)
            putBoolean("lassoImages", v.images)
            putBoolean("lassoTexts", v.texts)
            putBoolean("lassoWidgets", v.widgets)
        }

    /** Dónde quedó la división entre dos mitades del par `tag` (ver [SideBySide]): la parte de la primera. */
    fun splitRatio(tag: String): Float = p.getFloat("division_$tag", 0.5f)

    fun setSplitRatio(tag: String, ratio: Float) {
        if (p.getFloat("division_$tag", 0.5f) != ratio) p.edit { putFloat("division_$tag", ratio) }
    }

    /**
     * Hoja de las notas nuevas: la última que se eligió (sólo tamaño y orientación). Una a medida va
     * en claves aparte ("pageCustom"), así una versión vieja sigue con el último tamaño común.
     */
    var newPages: PageLayout
        get() = readPages("page", "pageSize", "landscape") ?: PageLayout()
        set(v) = writePages("page", "pageSize", "landscape", v)

    /** Hoja de los nodos nuevos del mapa: la última que se eligió en un nodo; si no, A6 apaisada. */
    var nodePages: PageLayout
        get() = readPages("node", "nodePageSize", "nodeLandscape") ?: SmallSheet.A6.layout(landscape = true)
        set(v) = writePages("node", "nodePageSize", "nodeLandscape", v)

    private fun readPages(prefix: String, sizeKey: String, turnKey: String): PageLayout? {
        if (!p.contains(sizeKey) && !p.getBoolean("${prefix}Custom", false)) return null
        val landscape = p.getBoolean(turnKey, false)
        if (p.getBoolean("${prefix}Custom", false)) {
            val w = p.getFloat("${prefix}CustomW", 0f)
            val h = p.getFloat("${prefix}CustomH", 0f)
            if (w >= PageLayout.CUSTOM_MIN && h >= PageLayout.CUSTOM_MIN) {
                return PageLayout(PageSize.CUSTOM, landscape, customWidth = w, customHeight = h)
            }
        }
        val size = PageSize.fromId(p.getInt(sizeKey, PageSize.INFINITE.id))
        // Una A6 vieja o un "a medida" sin medida no se dan para una hoja nueva.
        return when (size) {
            PageSize.A6 -> SmallSheet.A6.layout(landscape)
            PageSize.CUSTOM -> null
            else -> PageLayout(size, landscape)
        }
    }

    private fun writePages(prefix: String, sizeKey: String, turnKey: String, v: PageLayout) = p.edit {
        putBoolean(turnKey, v.landscape)
        if (v.size == PageSize.CUSTOM) {
            putBoolean("${prefix}Custom", true)
            putFloat("${prefix}CustomW", v.customWidth)
            putFloat("${prefix}CustomH", v.customHeight)
        } else {
            putBoolean("${prefix}Custom", false)
            putInt(sizeKey, v.size.id)
        }
    }

    var newBackground: Background
        get() = Background.fromId(p.getInt("background", Background.GRID.id))
        set(v) = p.edit { putInt("background", v.id) }

    /** Con [newBackground] en diseño propio: el archivo de «Mis diseños» que llevan las notas nuevas. */
    var newDesign: String?
        get() = p.getString("new_design", null)
        set(v) = p.edit { putString("new_design", v) }

    /** «Mis diseños»: las imágenes que se pueden usar de fondo. */
    val designsDir: File get() = File(dir, Designs.DIR)

    /** Radio del borrador en dp de pantalla. */
    var eraserRadius: Float
        get() = p.getFloat("eraserRadius", 12f)
        set(v) = p.edit { putFloat("eraserRadius", v) }

    /** Colores que eligió con el selector y guardó, del más nuevo al más viejo. */
    var savedColors: List<Int>
        get() = p.getString("colors", "").orEmpty().split(',').mapNotNull { it.toLongOrNull()?.toInt() }
        set(v) = p.edit { putString("colors", v.joinToString(",") { (it.toLong() and 0xFFFFFFFFL).toString() }) }

    /** Posición de la barra flotante como fracción del espacio libre (0 a 1 en cada eje). */
    var toolbarX: Float
        get() = p.getFloat("toolbarX", 0.5f)
        set(v) = p.edit { putFloat("toolbarX", v) }

    var toolbarY: Float
        get() = p.getFloat("toolbarY", 0f)
        set(v) = p.edit { putFloat("toolbarY", v) }

    var toolbarVertical: Boolean
        get() = p.getBoolean("toolbarVertical", false)
        set(v) = p.edit { putBoolean("toolbarVertical", v) }

    /** Letra y tamaño (dp del mundo) del último texto escrito con el teclado. 0: según el recuadro. */
    var textFont: String
        get() = p.getString("textFont", "sans") ?: "sans"
        set(v) = p.edit { putString("textFont", v) }

    var textSize: Float
        get() = p.getFloat("textSize", 0f)
        set(v) = p.edit { putFloat("textSize", v) }

    /** Pestañas abiertas en la ventana `slot` (ver [Tabs]). */
    fun tabs(slot: Int): List<String> = p.getString("tabs$slot", "").orEmpty().split(',').filter { it.isNotBlank() }

    fun setTabs(slot: Int, ids: List<String>) = p.edit { putString("tabs$slot", ids.joinToString(",")) }

    /** Pantalla completa: sin barras del sistema ni barra de arriba. */
    var fullscreen: Boolean
        get() = p.getBoolean("fullscreen", false)
        set(v) = p.edit { putBoolean("fullscreen", v) }

    /** El temporizador: si se ve y dónde (fracción del espacio libre). */
    var timerVisible: Boolean
        get() = p.getBoolean("timerVisible", false)
        set(v) = p.edit { putBoolean("timerVisible", v) }

    var timerX: Float
        get() = p.getFloat("timerX", 0.5f)
        set(v) = p.edit { putFloat("timerX", v) }

    var timerY: Float
        get() = p.getFloat("timerY", 0.02f)
        set(v) = p.edit { putFloat("timerY", v) }

    /** La tira de miniaturas de las hojas está escondida. */
    var pageStripCollapsed: Boolean
        get() = p.getBoolean("pageStripCollapsed", false)
        set(v) = p.edit { putBoolean("pageStripCollapsed", v) }

    /** La barra lateral: de qué lado y si está escondida. */
    var dockRight: Boolean
        get() = p.getBoolean("dockRight", true)
        set(v) = p.edit { putBoolean("dockRight", v) }

    var dockCollapsed: Boolean
        get() = p.getBoolean("dockCollapsed", false)
        set(v) = p.edit { putBoolean("dockCollapsed", v) }

    /** Altura de la barra de herramientas, de 0 (arriba) a 1 (abajo). */
    var dockBias: Float
        get() = p.getFloat("dockBias", 0.5f)
        set(v) = p.edit { putFloat("dockBias", v.coerceIn(0f, 1f)) }

    /** Altura de la tira de hojas, de 0 (arriba) a 1 (abajo). */
    var pageStripBias: Float
        get() = p.getFloat("pageStripBias", 0.5f)
        set(v) = p.edit { putFloat("pageStripBias", v.coerceIn(0f, 1f)) }

    /** Carpeta abierta en la lista de notas; null para todas. */
    var folder: String?
        get() = p.getString("folder", null)
        set(v) = p.edit { putString("folder", v) }

    private companion object {
        const val MENU_WALL = "menu-sidebar.jpg"
        const val LIST_WALL = "menu-list.jpg"
        const val DEFAULT_IMAGE_ALPHA = 40
    }
}

/**
 * Base de las pantallas: aplica el modo oscuro elegido en la app, que puede no coincidir con el del
 * sistema, cambiando sólo el modo noche de la configuración (así se usan los recursos de
 * values-night). La escala de letra, el idioma y la densidad siguen siendo los del sistema.
 */
open class TintaActivity : ComponentActivity() {
    /** Cómo estaban los mensajes de ayuda al armar esta pantalla (si cambian, se vuelve a armar). */
    var helpShown = true
        private set

    /** Cómo estaba [Prefs.look] al armar esta pantalla. */
    var lookShown = ""
        private set

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        com.octavio.tinta.ui.Fonts.init(newBase)
        Help.on = Prefs(newBase).helpMessages
        helpShown = Help.on
        lookShown = Prefs(newBase).look
        val night = if (Prefs(newBase).dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        // Una Configuration vacía deja la escala de letra, el idioma o la densidad en el valor por
        // defecto. Se copia la del sistema y sólo se pisa el modo noche.
        val override = Configuration(newBase.resources.configuration)
        override.uiMode = (override.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        applyOverrideConfiguration(override)
    }

    val isDark get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
}

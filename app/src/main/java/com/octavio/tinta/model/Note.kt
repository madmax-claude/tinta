package com.octavio.tinta.model

import java.io.File

/** Fondo de la hoja. `id` es el valor que se guarda en el archivo; no cambiarlo. */
enum class Background(val id: Int, val label: String) {
    BLANK(3, "Liso"),
    GRID_SMALL(4, "Cuadrícula chica"),
    GRID(0, "Cuadrícula"),
    GRID_LARGE(5, "Cuadrícula grande"),
    GRAPH(6, "Milimetrado"),
    AXES(19, "Ejes cartesianos"),
    POLAR(20, "Polar"),
    SEMILOG(21, "Semilogarítmico"),
    LOGLOG(22, "Log-log"),
    LINES(1, "Rayado"),
    LINES_WIDE(7, "Rayado ancho"),
    LINES_MARGIN(13, "Rayado con margen"),
    HANDWRITING(14, "Caligrafía"),
    COLUMNS(16, "Dos columnas"),
    DOTS_SMALL(10, "Puntos chicos"),
    DOTS(2, "Puntos"),
    ISOMETRIC(8, "Isométrica"),
    HEX(11, "Hexágonos"),
    TODO(15, "Lista de tareas"),
    CORNELL(17, "Cornell"),
    WEEK(18, "Semana"),
    MUSIC(9, "Pentagrama"),
    ERRORS(12, "Hoja de errores"),

    /**
     * Una imagen elegida por el usuario: la de la carpeta de medios de la nota
     * ([com.octavio.tinta.storage.NoteStore.DESIGN]). Una por nota.
     */
    CUSTOM(30, "Diseño propio");

    /** Se arma sobre la hoja entera (títulos, columnas, un centro): en una nota infinita se repite una A4. */
    val perSheet: Boolean
        get() = this == ERRORS || this == CORNELL || this == WEEK || this == AXES || this == POLAR ||
            this == COLUMNS || this == CUSTOM

    companion object {
        /** `id` es lo que se guarda en el archivo y en las hojas: no cambiarlo ni reusarlo. */
        fun fromId(id: Int): Background = entries.firstOrNull { it.id == id } ?: GRID

        /** Los que se dibujan solos, para los selectores (el diseño propio va aparte). */
        val patterns: List<Background> get() = entries.filter { it != CUSTOM }
    }
}

/**
 * Vista guardada con la nota: punto del mundo en la esquina superior izquierda, zoom y el tamaño
 * de la ventana en px (0 si no se sabe), para abrirla en otra ventana mirando el mismo centro.
 */
data class Viewport(val x: Float = 0f, val y: Float = 0f, val zoom: Float = 1f, val width: Float = 0f, val height: Float = 0f)

class Note(
    val id: String,
    var title: String,
    var background: Background = Background.GRID,
    val created: Long = System.currentTimeMillis(),
    var modified: Long = created,
    var viewport: Viewport = Viewport(),
    var pages: PageLayout = PageLayout(),
    val strokes: MutableList<InkStroke> = mutableListOf(),
    val images: MutableList<NoteImage> = mutableListOf(),
    val texts: MutableList<NoteText> = mutableListOf(),
    /** Gráficos, figuras 3D, notas de voz y videos. */
    val widgets: MutableList<Widget> = mutableListOf(),
    /** Color de la hoja (ARGB), o null para el de siempre. En modo oscuro se ve oscura igual. */
    var paperColor: Int? = null,
    /**
     * JSON (los bytes del archivo) de widgets que esta versión no puede representar. Se vuelven a
     * escribir tal cual: si no, el próximo guardado los borra.
     */
    val preservedWidgets: MutableList<ByteArray> = mutableListOf(),
)

/**
 * Imagen pegada (desde la galería, desde Jnotes o una página de un PDF). Caja en el mundo y giro en
 * grados alrededor del centro; el PNG/JPG está en `file`, en la carpeta de medios de la nota, así
 * guardar la nota no reescribe las imágenes. Se dibuja debajo de la tinta. `locked`: la página de
 * un PDF, que es parte de la hoja y no se elige con el lazo.
 */
class NoteImage(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val rotation: Float,
    val file: File,
    val locked: Boolean = false,
) {
    val centerX get() = left + width / 2
    val centerY get() = top + height / 2

    /** La misma imagen con p' = a·R(θ)·p + d: el centro se mueve, el tamaño se escala y el giro se suma. */
    fun transformed(t: Transform): NoteImage {
        val cx = t.x(centerX, centerY)
        val cy = t.y(centerX, centerY)
        val w = width * t.a
        val h = height * t.a
        return NoteImage(cx - w / 2, cy - h / 2, w, h, (rotation + t.degrees) % 360f, file, locked)
    }

    fun withFile(f: File) = NoteImage(left, top, width, height, rotation, f, locked)
}

/**
 * Cuadro de texto. Se dibuja encima de la tinta y no gira. `font` es el id de la letra (sans, serif…).
 * Con `clip`, lo que no entra en el recuadro no se dibuja: el recuadro es el límite.
 */
class NoteText(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val text: String,
    val size: Float,
    val color: Int,
    val font: String = DEFAULT_FONT,
    val clip: Boolean = false,
) {
    fun transformed(t: Transform, color: Int = this.color): NoteText {
        val r = Transform.upright(t, left, top, width, height)
        return NoteText(r[0], r[1], r[2], r[3], text, size * t.a, color, font, clip)
    }

    companion object {
        const val DEFAULT_FONT = "sans"
    }
}

/**
 * Lo que muestra la lista de notas sin decodificar los trazos. Con [damaged], la cabecera no se
 * pudo leer: el archivo sigue en disco, pero la nota no se abre ni se edita como una sana.
 */
data class NoteInfo(
    val id: String,
    val title: String,
    val modified: Long,
    val strokeCount: Int,
    val folder: String? = null,
    val damaged: Boolean = false,
)

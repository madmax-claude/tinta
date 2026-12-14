package com.octavio.tinta.ui

import android.content.Context
import android.content.res.Resources
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.TypefaceSpan
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.iterator
import com.octavio.tinta.R
import java.util.concurrent.ConcurrentHashMap

/**
 * Letras de la interfaz (herramientas, hojas, menú) y de los cuadros de texto. Las del sistema van
 * por nombre; las incluidas en la app (`res/font`, todas con licencia OFL en `assets/fuentes`) por
 * recurso, con `family` como reemplazo si no cargan. El id se guarda en las notas: no cambiarlo.
 */
object Fonts {
    enum class Family(
        val id: String,
        val label: String,
        val family: String,
        val res: Int = 0,
        /** No trae negrita: se engrosa a mano para los títulos. */
        val fakeBold: Boolean = false,
    ) {
        SANS("sans", "Sans", "sans-serif"),
        MEDIUM("medium", "Mediana", "sans-serif-medium"),
        CONDENSED("condensed", "Condensada", "sans-serif-condensed"),
        SERIF("serif", "Serif", "serif"),
        MONO("mono", "Monoespacio", "monospace"),
        CURSIVE("cursive", "Cursiva", "cursive"),
        CASUAL("casual", "Informal", "casual", fakeBold = true),
        INTER("inter", "Inter", "sans-serif", R.font.inter),
        NUNITO("nunito", "Nunito", "sans-serif", R.font.nunito),
        QUICKSAND("quicksand", "Quicksand", "sans-serif", R.font.quicksand),
        COMFORTAA("comfortaa", "Comfortaa", "sans-serif", R.font.comfortaa),
        POPPINS("poppins", "Poppins", "sans-serif", R.font.poppins),
        ATKINSON("atkinson", "Atkinson", "sans-serif", R.font.atkinson),
        LORA("lora", "Lora", "serif", R.font.lora),
        PLAYFAIR("playfair", "Playfair", "serif", R.font.playfair),
        JETBRAINS("jetbrainsmono", "JetBrains Mono", "monospace", R.font.jetbrainsmono),
        CAVEAT("caveat", "Caveat", "cursive", R.font.caveat),
        PATRICK("patrickhand", "Patrick Hand", "casual", R.font.patrickhand, fakeBold = true),
        INDIE("indieflower", "Indie Flower", "casual", R.font.indieflower, fakeBold = true),
    }

    fun fromId(id: String?) = Family.entries.firstOrNull { it.id == id } ?: Family.SANS

    /** Para cargar las letras incluidas en la app (se llama al abrir cualquier pantalla). */
    fun init(context: Context) {
        res = context.applicationContext.resources
    }

    /** Sólo los recursos de la app (no una pantalla): no retiene nada que se cierre. */
    @Volatile
    private var res: Resources? = null

    /** Las incluidas en la app, ya cargadas (se usan también desde otros hilos, al exportar). */
    private val loaded = ConcurrentHashMap<Family, Typeface>()

    fun typeface(id: String?): Typeface {
        val f = fromId(id)
        if (f.res == 0) return Typeface.create(f.family, Typeface.NORMAL)
        loaded[f]?.let { return it }
        val r = res ?: return Typeface.create(f.family, Typeface.NORMAL)
        val face = runCatching { r.getFont(f.res) }.getOrNull() ?: Typeface.create(f.family, Typeface.NORMAL)
        loaded[f] = face
        return face
    }

    fun apply(view: View, id: String?) {
        walk(view, typeface(id), fromId(id))
    }

    /**
     * Pone la letra `id` en los textos de un menú: un PopupMenu no toma la de la interfaz (los
     * nombres de los nodos en los menús del mapa tienen que verse con la misma letra).
     */
    fun apply(menu: Menu, id: String?) {
        val face = typeface(id)
        for (item in menu.iterator()) {
            val title = item.title ?: continue
            item.title = SpannableString(title).apply { setSpan(TypefaceSpan(face), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        }
    }

    /** Pone la letra `id` en negrita (los títulos de las tarjetas). */
    fun bold(view: TextView, id: String?) = set(view, typeface(id), fromId(id), Typeface.BOLD)

    /**
     * Pone la letra conservando el estilo. Las que no traen negrita (la informal, las de mano) no las
     * imita Android: se engrosan a mano, así los títulos se distinguen también con ellas.
     */
    private fun set(view: TextView, face: Typeface, family: Family, style: Int) {
        view.setTypeface(face, style)
        // Con paintFlags (no paint.isFakeBoldText) el texto se vuelve a armar: la negrita se fija al armarlo.
        if (style and Typeface.BOLD != 0 && family.fakeBold) view.paintFlags = view.paintFlags or android.graphics.Paint.FAKE_BOLD_TEXT_FLAG
    }

    private fun walk(view: View, face: Typeface, family: Family) {
        when (view) {
            // El lápiz se dibuja solo. El recuadro de texto elige su letra: no es la de la interfaz.
            is PenButton, is TextBoxEditor -> Unit
            is TextView -> {
                // Conserva la negrita (los títulos) y la cursiva de cada texto.
                set(view, face, family, view.typeface?.style ?: Typeface.NORMAL)
                if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i), face, family)
            }
            is ViewGroup -> for (i in 0 until view.childCount) walk(view.getChildAt(i), face, family)
        }
    }
}

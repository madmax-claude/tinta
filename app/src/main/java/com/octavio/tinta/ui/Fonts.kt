package com.octavio.tinta.ui

import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/** Letras de la interfaz (herramientas, hojas, menú). No cambia lo escrito en la nota. */
object Fonts {
    enum class Family(val id: String, val label: String, val family: String) {
        SANS("sans", "Sans", "sans-serif"),
        MEDIUM("medium", "Mediana", "sans-serif-medium"),
        CONDENSED("condensed", "Condensada", "sans-serif-condensed"),
        SERIF("serif", "Serif", "serif"),
        MONO("mono", "Monoespacio", "monospace"),
        CURSIVE("cursive", "Cursiva", "cursive"),
        CASUAL("casual", "Informal", "casual"),
    }

    fun fromId(id: String?) = Family.entries.firstOrNull { it.id == id } ?: Family.SANS

    fun typeface(id: String?): Typeface = Typeface.create(fromId(id).family, Typeface.NORMAL)

    fun apply(view: View, id: String?) {
        walk(view, typeface(id), fromId(id))
    }

    /** Pone la letra `id` en negrita (los títulos de las tarjetas). */
    fun bold(view: TextView, id: String?) = set(view, typeface(id), fromId(id), Typeface.BOLD)

    /**
     * Pone la letra conservando el estilo. La informal no trae negrita y Android no la imita: se
     * engrosa a mano, así los títulos se distinguen también con ella.
     */
    private fun set(view: TextView, face: Typeface, family: Family, style: Int) {
        view.setTypeface(face, style)
        // Con paintFlags (no paint.isFakeBoldText) el texto se vuelve a armar: la negrita se fija al armarlo.
        if (style and Typeface.BOLD != 0 && family == Family.CASUAL) view.paintFlags = view.paintFlags or android.graphics.Paint.FAKE_BOLD_TEXT_FLAG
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

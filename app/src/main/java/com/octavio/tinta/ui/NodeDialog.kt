package com.octavio.tinta.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isNotEmpty
import androidx.core.widget.doAfterTextChanged
import com.octavio.tinta.Prefs
import com.octavio.tinta.R
import com.octavio.tinta.dp
import com.octavio.tinta.model.Keywords

/**
 * Crear o cambiar un nodo del mapa: el título y, abajo, las palabras clave separadas por guion o
 * barra. Mientras se escriben se ve cómo quedan separadas y cuáles ya tienen nodo (●) o van a
 * aparecer como fantasma (○). Debajo, nombres que ya están en el mapa para completar la palabra
 * que se está escribiendo, así se escriben igual y se juntan.
 *
 * `names` son los títulos de los nodos y las palabras que ya se usan; `isNode` dice si una clave
 * ([Keywords.key]) es el título de algún nodo.
 */
object NodeDialog {
    fun show(
        activity: Activity,
        heading: String,
        title: String,
        keywords: String,
        names: List<String>,
        isNode: (String) -> Boolean,
        action: String,
        onOk: (title: String, keywords: String) -> Unit,
    ) {
        val c = activity
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            val pad = c.dp(22f).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }
        fun caption(text: String) = TextView(c).apply {
            this.text = text
            textSize = 13f
            setTextColor(c.getColor(R.color.muted))
        }
        val titleField = EditText(c).apply {
            setText(title)
            hint = "Calor"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = true
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            imeOptions = EditorInfo.IME_ACTION_NEXT
        }
        val keyField = EditText(c).apply {
            setText(keywords)
            hint = "energía - temperatura / termodinámica"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 1
            maxLines = 4
            textSize = 16f
            gravity = Gravity.TOP or Gravity.START
        }
        val parsed = TextView(c).apply {
            textSize = 14f
            setLineSpacing(0f, 1.25f)
            setPadding(0, c.dp(6f).toInt(), 0, 0)
        }
        val suggestRow = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        val suggest = HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(suggestRow)
            visibility = View.GONE
        }
        val warning = caption("").apply { visibility = View.GONE }

        box.addView(caption("Título"))
        box.addView(titleField)
        box.addView(warning)
        box.addView(caption("Palabras clave (separadas por guion o barra)"), margin(c, 10f))
        box.addView(keyField)
        box.addView(suggest, margin(c, 4f))
        box.addView(parsed)

        val accent = c.getColor(R.color.accent)
        val muted = c.getColor(R.color.muted)
        val ownKeys = HashSet<String>()

        /** La palabra que se está escribiendo: desde el último separador hasta el cursor. */
        fun currentWord(): Pair<Int, String> {
            val text = keyField.text.toString()
            val end = keyField.selectionEnd.coerceIn(0, text.length)
            var start = end
            while (start > 0 && text[start - 1] !in "/,;|-–—\n") start--
            return start to text.substring(start, end).trim()
        }

        fun refresh() {
            val words = Keywords.split(keyField.text.toString())
            val own = Keywords.key(titleField.text.toString())
            val out = SpannableStringBuilder()
            for (w in words) {
                val k = Keywords.key(w)
                if (k == own) continue
                if (out.isNotEmpty()) out.append("    ")
                val linked = isNode(k)
                val start = out.length
                out.append(if (linked) "● " else "○ ").append(w)
                out.setSpan(ForegroundColorSpan(if (linked) accent else muted), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (linked) out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            parsed.text = if (out.isEmpty()) c.getString(R.string.node_loose) else out
            parsed.setTextColor(muted)

            // Sugerencias para la palabra que se está escribiendo.
            suggestRow.removeAllViews()
            val (_, word) = currentWord()
            val wk = Keywords.key(word)
            ownKeys.clear()
            words.forEach { ownKeys.add(Keywords.key(it)) }
            if (wk.isNotEmpty()) {
                val seen = HashSet<String>()
                val hits = names.filter { n ->
                    val nk = Keywords.key(n)
                    nk != wk && nk.contains(wk) && nk != own && nk !in ownKeys && seen.add(nk)
                }.sortedBy { if (Keywords.key(it).startsWith(wk)) 0 else 1 }.take(8)
                for (h in hits) suggestRow.addView(
                    Button(c, null, 0, android.R.style.Widget_DeviceDefault_Button_Borderless_Colored).apply {
                        text = h
                        isAllCaps = false
                        textSize = 14f
                        background = ContextCompat.getDrawable(c, R.drawable.bg_tool)
                        setOnClickListener { complete(keyField, h) }
                    },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, c.dp(40f).toInt()).apply {
                        marginEnd = c.dp(6f).toInt()
                    },
                )
            }
            suggest.visibility = if (suggestRow.isNotEmpty()) View.VISIBLE else View.GONE

            // Otro nodo con el mismo título: se puede, pero se avisa.
            val t = Keywords.key(titleField.text.toString())
            val repeated = t.isNotEmpty() && t != Keywords.key(title) && isNode(t)
            warning.setText(R.string.node_repeated)
            warning.visibility = if (repeated) View.VISIBLE else View.GONE
        }
        titleField.doAfterTextChanged { refresh() }
        keyField.doAfterTextChanged { refresh() }
        keyField.setOnClickListener { refresh() }
        refresh()

        Fonts.apply(box, Prefs(c).font)
        val dialog = AlertDialog.Builder(c)
            .setTitle(heading)
            .setView(box)
            .setPositiveButton(action, null)
            .setNegativeButton(R.string.cancel, null)
            .show()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        // Sin título no se cierra.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val t = titleField.text.toString().trim().replace(Regex("\\s+"), " ")
            if (Keywords.key(t).isEmpty()) {
                titleField.error = "Ponele un título"
                titleField.requestFocus()
                return@setOnClickListener
            }
            dialog.dismiss()
            onOk(t.take(TITLE_MAX), keyField.text.toString().trim())
        }
        titleField.setOnEditorActionListener { _, _, _ ->
            keyField.requestFocus()
            true
        }
        if (title.isEmpty()) titleField.requestFocus() else keyField.apply {
            requestFocus()
            setSelection(text.length)
        }
    }

    /** Cambia la palabra que se está escribiendo por `name` y deja listo un separador para la siguiente. */
    @SuppressLint("SetTextI18n") // es lo que escribe el usuario, no un texto de la app
    private fun complete(field: EditText, name: String) {
        val text = field.text.toString()
        val end = field.selectionEnd.coerceIn(0, text.length)
        var start = end
        while (start > 0 && text[start - 1] !in "/,;|-–—\n") start--
        // Si después del separador había un espacio, se conserva.
        val lead = if (start > 0) " " else ""
        var after = end
        while (after < text.length && text[after] !in "/,;|-–—\n") after++
        val rest = text.substring(after)
        val next = text.substring(0, start).trimEnd() + lead + name + " - "
        field.setText(next + rest.trimStart('-', ' '))
        field.setSelection(next.length.coerceAtMost(field.text.length))
    }

    private fun margin(c: Activity, top: Float) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = c.dp(top).toInt() }

    const val TITLE_MAX = 80
}

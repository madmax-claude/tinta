package com.octavio.tinta.ui

import android.content.Context
import android.graphics.RectF
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.octavio.tinta.R
import com.octavio.tinta.dp
import com.octavio.tinta.tip

/**
 * Escritura adentro del recuadro que se dibujó en la hoja: el campo ocupa ese recuadro y arriba
 * se elige la letra y el tamaño. No es un cuadro de diálogo.
 */
class TextBoxEditor(context: Context) : FrameLayout(context) {
    private val field = EditText(context)
    private val bar = LinearLayout(context)
    private val fonts = LinearLayout(context)

    /** La letra elegida; al tocarla se despliega [fontList] con todas. */
    private val fontButton = TextView(context)
    private val fontList = ScrollView(context)
    private val sizeLabel = TextView(context)
    private val blocked = ArrayList<RectF>()
    private val target = RectF()
    private var worldSize = 22f
    private var pxPerWorld = 1f
    private var fontId = Fonts.Family.SANS.id
    private var imeBottom = 0
    private var onDone: ((String, Float, String) -> Unit)? = null
    private var onCancel: (() -> Unit)? = null

    init {
        visibility = GONE
        isClickable = true
        setOnClickListener { if (!closeFontList()) finish(commit = field.text?.isNotBlank() == true) }
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        field.gravity = Gravity.TOP or Gravity.START
        field.setTextColor(context.getColor(R.color.ink))
        field.setHintTextColor(context.getColor(R.color.muted))
        field.hint = "Escribí acá"
        field.background = context.getDrawable(R.drawable.bg_field)
        val pad = context.dp(8f).toInt()
        field.setPadding(pad, pad, pad, pad)
        field.setOnClickListener { } // el toque en el campo no cierra
        addView(field, LayoutParams(0, 0))

        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.background = context.getDrawable(R.drawable.bg_toolbar)
        bar.elevation = context.dp(8f)
        val bpad = context.dp(4f).toInt()
        bar.setPadding(bpad, bpad, bpad, bpad)
        bar.setOnClickListener { }
        // Todas las letras en una lista corta que se despliega desde el botón (no a lo ancho de la hoja).
        fonts.orientation = LinearLayout.VERTICAL
        val lpad = context.dp(4f).toInt()
        fonts.setPadding(lpad, lpad, lpad, lpad)
        for (family in Fonts.Family.entries) {
            fonts.addView(TextView(context).apply {
                text = family.label
                textSize = 15f
                typeface = Fonts.typeface(family.id)
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                setTextColor(context.getColor(R.color.ink))
                background = context.getDrawable(R.drawable.bg_tool)
                setPadding(context.dp(12f).toInt(), 0, context.dp(12f).toInt(), 0)
                contentDescription = family.label
                setOnClickListener {
                    fontId = family.id
                    field.typeface = Fonts.typeface(fontId)
                    markFont()
                    closeFontList()
                }
            }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, context.dp(40f).toInt()))
        }
        fontList.addView(fonts)
        fontList.isVerticalScrollBarEnabled = true
        fontList.background = context.getDrawable(R.drawable.bg_popup)
        fontList.elevation = context.dp(10f)
        fontList.visibility = GONE
        fontList.setOnClickListener { }
        fontButton.textSize = 14f
        fontButton.gravity = Gravity.CENTER_VERTICAL
        fontButton.maxLines = 1
        fontButton.setTextColor(context.getColor(R.color.ink))
        fontButton.background = context.getDrawable(R.drawable.bg_tool)
        fontButton.setPadding(context.dp(10f).toInt(), 0, context.dp(10f).toInt(), 0)
        fontButton.contentDescription = "Letra"
        fontButton.tip("Elegir la letra")
        fontButton.setOnClickListener {
            if (fontList.visibility == VISIBLE) {
                closeFontList()
            } else {
                fontList.visibility = VISIBLE
                place()
                // Que se vea la elegida.
                val i = Fonts.Family.entries.indexOfFirst { it.id == fontId }
                fontList.post { fonts.getChildAt(i)?.let { fontList.scrollTo(0, (it.top - fontList.height / 3).coerceAtLeast(0)) } }
            }
        }
        bar.addView(fontButton, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(32f).toInt()))
        sizeLabel.textSize = 13f
        sizeLabel.setTextColor(context.getColor(R.color.ink))
        sizeLabel.gravity = Gravity.CENTER
        bar.addView(sizeLabel, LinearLayout.LayoutParams(context.dp(36f).toInt(), LayoutParams.WRAP_CONTENT))
        bar.addView(step("Más chica", "−") { changeSize(-2f) })
        bar.addView(step("Más grande", "+") { changeSize(2f) })
        bar.addView(step("Listo", "Listo") { finish(commit = true) })
        addView(bar, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(fontList, LayoutParams(context.dp(FONT_LIST_W_DP).toInt(), context.dp(FONT_LIST_H_DP).toInt()))

        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            if (visibility == VISIBLE) place()
            insets
        }
    }

    fun setBlocked(rects: List<RectF>) {
        blocked.clear()
        for (r in rects) blocked.add(RectF(r))
        if (visibility == VISIBLE) place()
    }

    fun open(
        screen: RectF,
        initial: String,
        size: Float,
        font: String,
        color: Int,
        pxPerWorld: Float,
        obstacles: List<RectF>,
        onDone: (String, Float, String) -> Unit,
        onCancel: () -> Unit,
    ) {
        target.set(screen)
        worldSize = size.coerceIn(MIN_SIZE, MAX_SIZE)
        this.pxPerWorld = pxPerWorld.coerceAtLeast(0.2f)
        fontId = Fonts.fromId(font).id
        this.onDone = onDone
        this.onCancel = onCancel
        setBlocked(obstacles)
        field.setText(initial)
        field.setSelection(initial.length)
        field.setTextColor(color)
        field.typeface = Fonts.typeface(fontId)
        applySize()
        markFont()
        visibility = VISIBLE
        onOpenChanged?.invoke(true)
        place()
        field.requestFocus()
        post {
            ViewCompat.requestApplyInsets(this)
            val imm = context.getSystemService(InputMethodManager::class.java)
            imm?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun step(description: String, label: String, onClick: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(context.getColor(R.color.ink))
        background = context.getDrawable(R.drawable.bg_tool)
        contentDescription = description
        tip(description)
        setOnClickListener { onClick() }
    }.also {
        // El layout se pone al agregar.
    }.let { view ->
        // addView espera el view; se arma el LayoutParams en el caller... se devuelve el view
        // y addView usa el tamaño de abajo.
        view.layoutParams = LinearLayout.LayoutParams(context.dp(if (label.length > 2) 64f else 36f).toInt(), context.dp(32f).toInt()).apply {
            marginStart = context.dp(4f).toInt()
        }
        view
    }

    private fun changeSize(delta: Float) {
        worldSize = (worldSize + delta).coerceIn(MIN_SIZE, MAX_SIZE)
        applySize()
    }

    private fun applySize() {
        sizeLabel.text = worldSize.toInt().toString()
        field.setTextSize(TypedValue.COMPLEX_UNIT_PX, worldSize * pxPerWorld)
    }

    private fun markFont() {
        for (i in 0 until fonts.childCount) {
            val chip = fonts.getChildAt(i)
            val family = Fonts.Family.entries.getOrNull(i) ?: continue
            chip.isSelected = family.id == fontId
        }
        val f = Fonts.fromId(fontId)
        fontButton.text = "${f.label}  ▾"
        fontButton.typeface = Fonts.typeface(f.id)
    }

    /** Cierra la lista de letras; true si estaba abierta. */
    private fun closeFontList(): Boolean {
        if (fontList.visibility != VISIBLE) return false
        fontList.visibility = GONE
        return true
    }

    private fun place() {
        ViewCompat.getRootWindowInsets(this)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom?.let { imeBottom = it }
        val w = target.width().toInt().coerceAtLeast(context.dp(48f).toInt())
        val h = target.height().toInt().coerceAtLeast(context.dp(36f).toInt())
        val lp = field.layoutParams
        if (lp.width != w || lp.height != h) {
            lp.width = w
            lp.height = h
            field.layoutParams = lp
        }
        field.x = target.left
        field.y = target.top
        val barW = bar.width.takeIf { it > 0 } ?: context.dp(360f).toInt()
        val barH = bar.height.takeIf { it > 0 } ?: context.dp(40f).toInt()
        var bx = target.left
        var by = target.top - barH - context.dp(8f)
        if (by < context.dp(8f)) by = target.bottom + context.dp(8f)
        val pushed = Clearance.push(bx, by, barW.toFloat(), barH.toFloat(), width.toFloat(), height.toFloat(), blocked)
        bar.x = pushed.first
        bar.y = pushed.second
        val cover = imeBottom.toFloat()
        if (cover > 0f && field.y + h > height - cover) {
            val shift = field.y + h - (height - cover) + context.dp(8f)
            field.y -= shift
            bar.y -= shift
        }
        if (fontList.visibility == VISIBLE) placeFontList()
        if (bar.width == 0 || width == 0) post { if (visibility == VISIBLE) place() }
    }

    /**
     * Debajo del botón de la letra, o arriba de la barra si ahí hay más lugar (con el teclado abierto);
     * se acorta para no tapar la barra.
     */
    private fun placeFontList() {
        val full = context.dp(FONT_LIST_H_DP)
        val gap = context.dp(4f)
        val margin = context.dp(8f)
        val barH = bar.height.takeIf { it > 0 }?.toFloat() ?: context.dp(40f)
        val below = height - imeBottom - margin - (bar.y + barH + gap)
        val above = bar.y - gap - margin
        val down = below >= full || below >= above
        val listH = minOf(full, maxOf(if (down) below else above, context.dp(120f))).toInt()
        val lp = fontList.layoutParams
        if (lp.height != listH) {
            lp.height = listH
            fontList.layoutParams = lp
        }
        fontList.y = if (down) bar.y + barH + gap else bar.y - gap - listH
        val maxX = (width - context.dp(FONT_LIST_W_DP) - margin).coerceAtLeast(margin)
        fontList.x = (bar.x + fontButton.left).coerceIn(margin, maxX)
    }

    private fun finish(commit: Boolean) {
        val done = onDone
        val cancel = onCancel
        val value = field.text?.toString().orEmpty()
        val size = worldSize
        val font = fontId
        close()
        if (commit && value.isNotBlank()) done?.invoke(value, size, font) else cancel?.invoke()
    }

    /** Avisa cuando se abre o se cierra (para que "atrás" lo cierre a él y no a la nota). */
    var onOpenChanged: ((Boolean) -> Unit)? = null

    /** Lo mismo que tocar afuera: guarda si hay algo escrito, si no cancela. */
    fun dismiss() {
        if (visibility != VISIBLE || closeFontList()) return
        finish(commit = field.text?.isNotBlank() == true)
    }

    private fun close() {
        onDone = null
        onCancel = null
        visibility = GONE
        fontList.visibility = GONE
        onOpenChanged?.invoke(false)
        field.clearFocus()
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
    }

    private companion object {
        const val FONT_LIST_W_DP = 200f
        const val FONT_LIST_H_DP = 300f
        const val MIN_SIZE = 8f
        const val MAX_SIZE = 96f
    }
}

package com.octavio.tinta

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.text.InputType
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.Gravity
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.octavio.tinta.ui.Fonts
import java.io.File

fun Context.dp(v: Float): Float = v * resources.displayMetrics.density

fun Context.toast(text: CharSequence, long: Boolean = false) =
    Toast.makeText(this, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

/**
 * Los mensajes de ayuda: las etiquetas de los botones (al pasar el lápiz por encima o al
 * mantenerlos apretados) y los avisos que explican algo o confirman que salió bien. Se apagan en
 * Configuración, en la pantalla principal. Los errores se muestran siempre.
 */
object Help {
    @Volatile var on = true
}

/** La etiqueta de un botón, si los mensajes de ayuda están prendidos. */
fun View.tip(text: CharSequence?) {
    tooltipText = if (Help.on) text else null
}

/** Un aviso de ayuda o de confirmación: con la ayuda apagada no se muestra (para errores, [toast]). */
fun Context.hint(text: CharSequence, long: Boolean = false) {
    if (Help.on) toast(text, long)
}

/**
 * Con edge-to-edge las barras del sistema quedan encima: se compensa con padding. Con `fullscreen`
 * en true no se deja lugar: en la Lenovo (ZUI) la barra de estado escondida igual sigue pidiendo
 * sus 83 px (para el "•••" de arriba), y quedaba una franja.
 */
fun View.padForSystemBars(fullscreen: () -> Boolean = { false }) {
    ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
        val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val full = fullscreen()
        if (full) v.setPadding(0, 0, 0, 0) else v.setPadding(b.left, b.top, b.right, b.bottom)
        // Sólo cuando cambia, para no llenar el registro.
        val note = "insets: pantalla completa=$full barras=$b visibles=${insets.isVisible(WindowInsetsCompat.Type.statusBars())}"
        if (v.getTag(R.id.root) != note) {
            v.setTag(R.id.root, note)
            Diag.log(note)
        }
        // Las barras ya se compensaron acá. El teclado sigue: el recuadro de texto tiene que subir.
        WindowInsetsCompat.Builder(insets)
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE)
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.NONE)
            .build()
    }
}

/**
 * Muestra la vista fundiéndose y creciendo un poco, si estaba escondida o se estaba yendo. Si ya
 * se ve, no hace nada: se puede llamar en cada cuadro mientras sigue a algo.
 */
fun View.showSoftly() {
    val leaving = getTag(R.id.hiding) == true
    if (visibility == View.VISIBLE && !leaving) return
    animate().cancel()
    setTag(R.id.hiding, null)
    if (visibility != View.VISIBLE) {
        alpha = 0f
        scaleX = SOFT_SCALE
        scaleY = SOFT_SCALE
        visibility = View.VISIBLE
    }
    animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(SOFT_IN_MS).setInterpolator(DecelerateInterpolator(1.5f)).start()
}

/** Esconde la vista fundiéndose (rápido, para no estorbar). Al terminar queda GONE. */
fun View.hideSoftly() {
    if (visibility != View.VISIBLE || getTag(R.id.hiding) == true) return
    if (!isAttachedToWindow || !isLaidOut) {
        visibility = View.GONE
        return
    }
    setTag(R.id.hiding, true)
    animate().cancel()
    animate().alpha(0f).setDuration(SOFT_OUT_MS).setInterpolator(AccelerateInterpolator()).withEndAction {
        visibility = View.GONE
        alpha = 1f
        scaleX = 1f
        scaleY = 1f
        setTag(R.id.hiding, null)
    }.start()
}

/**
 * En el próximo cambio de visibilidad, `views` (hijas de `owner`) aparecen o se van con un fundido
 * corto en vez de saltar. Sólo si `owner` ya está en pantalla: al armarla no anima.
 */
fun fadeNextChange(owner: View, vararg views: View) {
    val parent = owner.parent as? android.view.ViewGroup ?: return
    if (!owner.isLaidOut || !owner.isAttachedToWindow) return
    val fade = android.transition.Fade().setDuration(SOFT_SWAP_MS)
    for (v in views) fade.addTarget(v)
    android.transition.TransitionManager.beginDelayedTransition(parent, fade)
}

private const val SOFT_SWAP_MS = 150L
private const val SOFT_SCALE = 0.94f
private const val SOFT_IN_MS = 140L
private const val SOFT_OUT_MS = 90L

fun Activity.askText(title: CharSequence, initial: String, multiline: Boolean = false, onOk: (String) -> Unit) {
    val input = EditText(this).apply {
        setText(initial)
        if (multiline) {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4
            gravity = Gravity.TOP
        } else {
            setSelectAllOnFocus(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = true
        }
    }
    val box = FrameLayout(this).apply {
        val pad = dp(20f).toInt()
        setPadding(pad, pad / 2, pad, 0)
        addView(input)
    }
    Fonts.apply(box, Prefs(this).font)
    val dialog = AlertDialog.Builder(this)
        .setTitle(title)
        .setView(box)
        .setPositiveButton(R.string.ok) { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onOk) }
        .setNegativeButton(R.string.cancel, null)
        .show()
    if (multiline) {
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    } else {
        // "Listo" en el teclado equivale a Aceptar.
        input.imeOptions = EditorInfo.IME_ACTION_DONE
        input.setOnEditorActionListener { _, _, _ ->
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            true
        }
    }
    input.requestFocus()
}

fun Activity.confirm(message: CharSequence, action: CharSequence, onOk: () -> Unit) {
    AlertDialog.Builder(this)
        .setMessage(message)
        .setPositiveButton(action) { _, _ -> onOk() }
        .setNegativeButton(R.string.cancel, null)
        .show()
}

/** Círculo de color o de tamaño en la barra; con anillo si está elegido. */
class DotView(context: Context, var color: Int, var radius: Float) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dp(2f)
        color = context.getColor(R.color.accent)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        fill.color = color
        canvas.drawCircle(cx, cy, radius, fill)
        if (isSelected) canvas.drawCircle(cx, cy, maxOf(radius, context.dp(9f)) + context.dp(4f), ring)
    }
}

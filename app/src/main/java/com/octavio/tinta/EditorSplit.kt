package com.octavio.tinta

import android.view.MotionEvent
import android.view.View
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.window.layout.WindowMetricsCalculator
import com.octavio.tinta.model.Tool
import com.octavio.tinta.ui.TopBarFit
import com.octavio.tinta.ui.ToolDock

// Dos notas a la vista: una sola barra, cuadros lentos y cerrar una mitad.
// Funciones de EditorActivity: el estado sigue en la clase.

/** La otra mitad, si está a la vista. */
internal fun EditorActivity.otherShown(): EditorActivity? = Tabs.windows[1 - slot]?.takeIf {
    it !== this && !it.isFinishing && it.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
}

/** Si esta mitad lleva las barras: sola, o la del lado elegido. */
internal fun EditorActivity.holdsBars(): Boolean {
    val other = otherShown() ?: return true
    val mine = screenBounds()
    val theirs = other.screenBounds()
    return when {
        mine.left != theirs.left -> (mine.left > theirs.left) == prefs.dockRight
        mine.top != theirs.top -> (mine.top > theirs.top) == (prefs.toolbarY >= 0.5f)
        else -> slot == 0
    }
}

/**
 * Dónde está esta ventana en la pantalla. Recién dividida, lo que informa el sistema puede ser
 * todavía la ventana entera; por eso se mira la vista ya ubicada y se vuelve a decidir con cada
 * cambio de tamaño (ver `onCreate`).
 */
internal fun EditorActivity.screenBounds(): android.graphics.Rect {
    val decor = window.decorView
    if (decor.width > 0 && decor.height > 0) {
        decor.getLocationOnScreen(location)
        return android.graphics.Rect(location[0], location[1], location[0] + decor.width, location[1] + decor.height)
    }
    return WindowMetricsCalculator.getOrCreate().computeCurrentWindowMetrics(this).bounds
}

/** La mitad que muestra las barras (esta, si está sola). */
internal fun EditorActivity.barsWindow(): EditorActivity =
    if (dock.isVisible) this else otherShown()?.takeIf { it.dock.isVisible } ?: this

/** Si esta es la nota que se está usando (o está sola). */
internal fun EditorActivity.isActive() = Tabs.activeSlot == slot || otherShown() == null

/** La nota que se está usando: la última que se tocó. */
internal fun EditorActivity.target(): EditorActivity = if (isActive()) this else otherShown() ?: this

/** Si el toque cae en los botones de arriba (no en las pestañas): actúan sobre la nota en uso, no la cambian. */
internal fun EditorActivity.onTopButtons(ev: MotionEvent): Boolean {
    if (!tabsReady) return false
    val bar = findViewById<View>(R.id.topbar)
    if (!bar.isShown) return false
    bar.getLocationInWindow(location)
    val x = ev.x - location[0]
    val y = ev.y - location[1]
    return y >= 0 && y < bar.height && x >= tabs.right && x < bar.width
}

/** Si el toque cae en la barra lateral o en la de lápices. */
internal fun EditorActivity.onBars(ev: MotionEvent): Boolean {
    if (!dockReady || !dock.isVisible) return false
    val box = dock.parent as? View ?: return false
    box.getLocationInWindow(location)
    val x = ev.x - location[0]
    val y = ev.y - location[1]
    if (dock.occupied()?.contains(x, y) == true) return true
    return x >= toolbar.x && x < toolbar.x + toolbar.width && y >= toolbar.y && y < toolbar.y + toolbar.height
}

internal fun EditorActivity.becomeActive() {
    if (Tabs.activeSlot == slot || !dockReady) return
    Tabs.activeSlot = slot
    if (otherShown() != null) Diag.log("nota en uso: ventana $slot")
    showActiveState()
    showFocus()
}

/** La pestaña elegida de la nota que no se usa se ve apagada. */
internal fun EditorActivity.showFocus() {
    if (!tabsReady) return
    tabs.focused = isActive()
    otherShown()?.let { it.tabs.focused = it.isActive() }
}

/**
 * Las dos barras de arriba forman una franja: a un costado la flecha, al otro los botones; las
 * pestañas, sobre cada nota. Una arriba de la otra, la de arriba lleva todo y la de abajo sólo
 * sus pestañas.
 */
internal fun EditorActivity.applyTopRole() {
    val other = otherShown()
    var back = true
    var buttons = true
    if (other != null) {
        val mine = screenBounds()
        val theirs = other.screenBounds()
        when {
            mine.left != theirs.left -> {
                back = mine.left < theirs.left
                buttons = !back
            }
            mine.top != theirs.top -> {
                back = mine.top < theirs.top
                buttons = back
            }
        }
    }
    topBack = back
    topButtons = buttons
    TopBarFit.setRole(findViewById(R.id.topbar), back, buttons)
    if (exitFullscreenReady) exitFullscreen.visibility = if (prefs.fullscreen && back) View.VISIBLE else View.GONE
}

/** Dónde abrir la ventanita de un botón de arriba: junto al botón, o en esta mitad si el botón está en la otra. */
internal fun EditorActivity.popupAnchor(button: View, bar: EditorActivity): View =
    if (bar === this) shownAnchor(button) else findViewById(R.id.top_anchor)

internal fun EditorActivity.toggleSearch() {
    if (searchPanel.isOpen) closeSearch() else openSearch()
}

/** La flecha: vuelve a la lista. Con dos notas a la vista (una sola franja arriba), se cierran las dos. */
internal fun EditorActivity.leaveEditor() {
    otherShown()?.finish()
    finish()
}

/** Lo que muestran las barras de la nota que se usa: si se puede deshacer, y la lupa. */
internal fun EditorActivity.showActiveState() {
    if (!dockReady) return
    updateUndo()
    if (isActive()) barsWindow().dock.setLabel(ToolDock.Tool.ZOOM, null, highlighted = canvas.zoomOn)
}

internal fun EditorActivity.setBarsShown(shown: Boolean) {
    if (dock.isVisible == shown && toolbar.isVisible == shown) return
    if (splitShown) Diag.log("barras ${if (shown) "en" else "fuera de"} la ventana $slot")
    dock.isVisible = shown
    toolbar.isVisible = shown
    timer.isVisible = shown && prefs.timerVisible
    if (shown) {
        // Como estaban en la otra mitad: de qué lado, plegada, el orden, dónde iba la de lápices.
        dock.setOrder(prefs.dockOrder)
        dock.setState(prefs.dockRight, prefs.dockCollapsed)
        dock.setBias(prefs.dockBias)
        toolbar.vertical = prefs.toolbarVertical
        toolbar.placeAt(prefs.toolbarX, prefs.toolbarY)
    }
    keepToolbarClear()
}

/** Las herramientas son las mismas en las dos notas: toma las que se eligieron en la otra. */
internal fun EditorActivity.followTools(from: EditorActivity) {
    pens = from.pens
    selected = from.selected
    mode = from.mode
    previousMode = from.previousMode
    if (textTool != from.textTool) {
        textTool = from.textTool
        canvas.placingText = textTool
    }
    canvas.eraserRadius = from.canvas.eraserRadius
    canvas.partialErase = from.canvas.partialErase
    canvas.lassoFilter = from.canvas.lassoFilter
    applyTool(push = false)
}

/** Las pestañas de esta mitad pasan a la que quedó a la vista, y esta pantalla se cierra. */
internal fun EditorActivity.mergeIntoOther() {
    if (isFinishing || lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
    val other = Tabs.windows[1 - slot] ?: return
    if (other === this || other.isFinishing || !other.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
    leaveCurrent()
    Tabs.moveAll(prefs, slot, 1 - slot)
    other.tabsChanged()
    finish()
}

/** Abre otra pantalla (selector, compartir) sin que esta mitad crea que la cerraron. */
internal fun EditorActivity.launching(action: () -> Unit) {
    childOpen = true
    action()
}

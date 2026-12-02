package com.octavio.tinta.canvas

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Las cuentas de la vista cuando se mueve sola: el camino de una animación (ir a una hoja, a un
 * resultado de la búsqueda, ajustar, el doble toque), hasta dónde puede seguir deslizándose al
 * soltar los dedos, y el imán del zoom. Sin Android, para poder probarlas.
 *
 * La cámara es la de [Camera]: pantalla = mundo · scale + (tx, ty).
 */
object CameraMotion {

    /**
     * La cámara en la fracción `e` (0..1, ya suavizada) del camino de (tx0, ty0, s0) a (tx1, ty1, s1),
     * en `out` = [tx, ty, scale]. El zoom cambia en proporción (cada cuadro multiplica por lo mismo).
     *
     * Si cambia el zoom y hay un punto de la pantalla que queda en el mismo lugar del mundo al
     * principio y al final, y está cerca de la vista, se acerca o aleja alrededor de él: se ve como
     * un pellizco quieto. Si no (o si sólo se corre), el centro de la pantalla va derecho.
     */
    fun between(
        tx0: Float, ty0: Float, s0: Float,
        tx1: Float, ty1: Float, s1: Float,
        e: Float, width: Float, height: Float, out: FloatArray,
    ) {
        val s = if (abs(s1 - s0) <= s0 * 1e-4f) s0 + (s1 - s0) * e else s0 * (s1 / s0).pow(e)
        out[2] = s
        if (abs(s1 - s0) > s0 * 0.01f) {
            // El punto fijo: (p - t0) / s0 = (p - t1) / s1.
            val px = (tx0 * s1 - tx1 * s0) / (s1 - s0)
            val py = (ty0 * s1 - ty1 * s0) / (s1 - s0)
            if (px >= -width && px <= 2 * width && py >= -height && py <= 2 * height) {
                val k = s / s0
                out[0] = px - (px - tx0) * k
                out[1] = py - (py - ty0) * k
                return
            }
        }
        val cx0 = (width / 2 - tx0) / s0
        val cy0 = (height / 2 - ty0) / s0
        val cx1 = (width / 2 - tx1) / s1
        val cy1 = (height / 2 - ty1) / s1
        out[0] = width / 2 - (cx0 + (cx1 - cx0) * e) * s
        out[1] = height / 2 - (cy0 + (cy1 - cy0) * e) * s
    }

    /** Arranca rápido y frena al llegar. */
    fun easeOut(t: Float): Float {
        val u = 1f - t.coerceIn(0f, 1f)
        return 1f - u * u * u
    }

    /**
     * En un eje, entre qué valores de la traslación (tx o ty) puede deslizarse la vista sola.
     * `lo..hi` es lo que hay (en px de pantalla con la traslación en 0) y `size` el largo de la
     * pantalla. Si lo que hay entra en la pantalla, no se desliza en ese eje; si no, puede llegar
     * hasta que su borde quede a `margin` del borde de la pantalla. Siempre incluye `t`: deslizar
     * nunca tira para atrás. Devuelve el par en `out` = [desde, hasta].
     */
    fun glideRange(t: Float, lo: Float, hi: Float, size: Float, margin: Float, out: FloatArray) {
        if (hi - lo <= size) {
            out[0] = t
            out[1] = t
            return
        }
        out[0] = min(t, size - margin - hi)
        out[1] = max(t, margin - lo)
    }

    /**
     * El imán del zoom: cuál de las primeras `count` paradas (`stops`) está a menos de `tolerance`
     * (en proporción) de `raw`, o -1 si ninguna. Mientras el pellizco está cerca, el zoom se queda
     * en la parada.
     */
    fun nearStop(raw: Float, stops: FloatArray, count: Int, tolerance: Float): Int {
        for (i in 0 until count) {
            val s = stops[i]
            if (s > 0f && abs(raw / s - 1f) <= tolerance) return i
        }
        return -1
    }

    /**
     * El zoom al que lleva un doble toque: si ya está en `home` (el ancho de la hoja, o 100 % en
     * una nota infinita), acerca a `near`; si no, vuelve a `home`.
     */
    fun doubleTapZoom(current: Float, home: Float, near: Float): Float =
        if (abs(current / home - 1f) < HOME_TOLERANCE) near else home

    /**
     * Dónde va a estar la vista dentro de `lead` segundos mientras se desliza sola: el corrimiento
     * (px de pantalla, en `out` = [dx, dy]) desde donde está ahora, en la dirección de lo que le
     * falta (`remX`, `remY`) y a la velocidad que lleva (`speed`, px/s), sin pasarse de donde frena.
     * Sirve para pedir antes las imágenes que van a aparecer.
     */
    fun lookAhead(remX: Float, remY: Float, speed: Float, lead: Float, out: FloatArray) {
        val rem = kotlin.math.hypot(remX, remY)
        if (rem < 1f) {
            out[0] = 0f
            out[1] = 0f
            return
        }
        val d = min(rem, max(0f, speed) * lead)
        out[0] = remX / rem * d
        out[1] = remY / rem * d
    }

    /** Cuánto se puede alejar el zoom de `home` y seguir contando como que está ahí. */
    const val HOME_TOLERANCE = 0.05f
}

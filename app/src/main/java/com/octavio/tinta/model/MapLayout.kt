package com.octavio.tinta.model

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Dónde va cada punto del mapa, en dp del mundo, con fuerzas como en el grafo de Obsidian (las de
 * d3-force): los vinculados se atraen como resortes, todos se empujan un poco, nadie se pisa y un
 * tirón suave hacia el centro junta lo suelto. [alpha] es la "temperatura": baja sola en cada paso
 * y con ella se calma el movimiento; arrastrar un punto la sube de nuevo.
 *
 * Sin Android: se prueba en la JVM.
 */
class MapLayout(val size: Int) {
    val x = FloatArray(size)
    val y = FloatArray(size)
    private val vx = FloatArray(size)
    private val vy = FloatArray(size)

    /** Radio de cada punto (dp): crece con los vecinos. */
    val radius = FloatArray(size)

    /** Los que tiene agarrados el dedo: no se mueven solos. */
    val fixed = BooleanArray(size)

    var alpha = 1f
    var alphaTarget = 0f

    /** Ya no se mueve nada que se note. */
    val settled get() = alpha < ALPHA_MIN && alphaTarget == 0f

    fun setRadii(degree: IntArray) {
        for (i in 0 until size) radius[i] = radiusFor(degree[i])
    }

    /**
     * Lugar para los que no tienen uno guardado: junto a los vecinos que sí lo tienen (así el nodo
     * nuevo aparece al lado de los que nombra), o en una espiral alrededor del centro.
     */
    fun placeMissing(placed: BooleanArray, seed: Int = 1, neighbors: (Int) -> IntArray) {
        var rnd = seed.toLong() * 6364136223846793005L + 1442695040888963407L
        fun next(): Float {
            rnd = rnd * 6364136223846793005L + 1442695040888963407L
            return ((rnd ushr 33).toInt() and 0xffff) / 65535f
        }
        val done = placed.copyOf()
        // Varias vueltas: un nodo nuevo cuyo vecino también es nuevo se ubica cuando aquel ya tiene lugar.
        repeat(3) {
            for (i in 0 until size) {
                if (done[i]) continue
                var sx = 0f
                var sy = 0f
                var n = 0
                for (j in neighbors(i)) if (done[j]) {
                    sx += x[j]
                    sy += y[j]
                    n++
                }
                if (n == 0) continue
                val a = next() * 2 * PI.toFloat()
                val d = LINK * (0.6f + 0.6f * next())
                x[i] = sx / n + cos(a) * d
                y[i] = sy / n + sin(a) * d
                done[i] = true
            }
        }
        var k = 0
        for (i in 0 until size) {
            if (done[i]) continue
            val r = SPIRAL * sqrt(0.5f + k)
            val a = k * GOLDEN
            x[i] = r * cos(a)
            y[i] = r * sin(a)
            k++
        }
    }

    /** Un paso de la simulación. */
    fun step(edges: IntArray, degree: IntArray) {
        val a = alpha
        // Resortes entre vecinos: cada uno tira hacia la distancia justa, el de menos vecinos se mueve más.
        for (k in 0 until edges.size / 2) {
            val s = edges[2 * k]
            val t = edges[2 * k + 1]
            var dx = x[t] + vx[t] - x[s] - vx[s]
            var dy = y[t] + vy[t] - y[s] - vy[s]
            if (dx == 0f && dy == 0f) dx = jiggle(k)
            val l = sqrt(dx * dx + dy * dy)
            val rest = LINK + radius[s] + radius[t]
            val strength = 1f / min(degree[s], degree[t]).coerceAtLeast(1)
            val f = (l - rest) / l * a * strength
            dx *= f
            dy *= f
            val ds = degree[s].coerceAtLeast(1).toFloat()
            val dt = degree[t].coerceAtLeast(1).toFloat()
            val b = ds / (ds + dt)
            vx[t] -= dx * b
            vy[t] -= dy * b
            vx[s] += dx * (1 - b)
            vy[s] += dy * (1 - b)
        }
        // Todos se empujan (más fuerte de cerca) y no se pisan.
        for (i in 0 until size) {
            for (j in i + 1 until size) {
                var dx = x[j] - x[i]
                var dy = y[j] - y[i]
                if (dx == 0f && dy == 0f) {
                    dx = jiggle(i + j)
                    dy = jiggle(i * 31 + j)
                }
                var l2 = dx * dx + dy * dy
                if (l2 > FAR * FAR) continue
                val touch = radius[i] + radius[j] + PAD
                if (l2 < touch * touch) {
                    // Se pisan: se separan lo que falta, mitad cada uno.
                    val l = sqrt(l2)
                    val push = (touch - l) / l * COLLIDE * 0.5f
                    val px = dx * push
                    val py = dy * push
                    if (!fixed[i]) {
                        vx[i] -= px
                        vy[i] -= py
                    }
                    if (!fixed[j]) {
                        vx[j] += px
                        vy[j] += py
                    }
                }
                if (l2 < NEAR * NEAR) l2 = NEAR * NEAR
                val w = CHARGE * a / l2
                vx[i] += dx * w
                vy[i] += dy * w
                vx[j] -= dx * w
                vy[j] -= dy * w
            }
        }
        for (i in 0 until size) {
            if (fixed[i]) {
                vx[i] = 0f
                vy[i] = 0f
                continue
            }
            // Hacia el centro, despacio: lo que no tiene vínculos no se va lejos.
            vx[i] -= x[i] * GRAVITY * a
            vy[i] -= y[i] * GRAVITY * a
            vx[i] *= 1 - FRICTION
            vy[i] *= 1 - FRICTION
            x[i] += vx[i]
            y[i] += vy[i]
        }
        alpha += (alphaTarget - alpha) * ALPHA_DECAY
    }

    /** Despierta la simulación (arrastrar un punto, algo nuevo en el mapa). */
    fun reheat(to: Float = REHEAT) {
        if (alpha < to) alpha = to
    }

    /** El punto que está bajo (wx, wy), con `slop` dp de tolerancia; el más cercano si hay varios. */
    fun hit(wx: Float, wy: Float, slop: Float, visible: (Int) -> Boolean = { true }): Int {
        var best = -1
        var bestD = Float.MAX_VALUE
        for (i in 0 until size) {
            if (!visible(i)) continue
            val dx = x[i] - wx
            val dy = y[i] - wy
            val d = sqrt(dx * dx + dy * dy) - radius[i]
            if (d <= slop && d < bestD) {
                best = i
                bestD = d
            }
        }
        return best
    }

    /** Caja de todos los puntos con su radio: izquierda, arriba, derecha, abajo. Null si no hay. */
    fun bounds(): FloatArray? {
        if (size == 0) return null
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (i in 0 until size) {
            l = min(l, x[i] - radius[i])
            t = min(t, y[i] - radius[i])
            r = maxOf(r, x[i] + radius[i])
            b = maxOf(b, y[i] + radius[i])
        }
        return floatArrayOf(l, t, r, b)
    }

    private fun jiggle(k: Int) = ((k * 2654435761L).toInt() and 0xff) / 255f * 1e-3f + 1e-4f

    companion object {
        /** Distancia de un resorte, entre los bordes de los dos puntos (dp). */
        const val LINK = 70f

        /** Empuje entre dos puntos cualesquiera (negativo: se alejan). */
        const val CHARGE = -260f

        /** Más lejos que esto no se empujan: los racimos sueltos los junta el centro. */
        const val FAR = 900f

        /** Más cerca que esto el empuje no crece más (no explota). */
        const val NEAR = 12f

        /** Espacio mínimo entre los bordes de dos puntos. */
        const val PAD = 6f
        const val COLLIDE = 0.7f
        const val GRAVITY = 0.035f
        const val FRICTION = 0.4f
        const val ALPHA_MIN = 0.004f

        /** Llega a [ALPHA_MIN] en unos 300 pasos (5 s a 60 cuadros). */
        val ALPHA_DECAY = 1f - Math.pow(ALPHA_MIN.toDouble(), 1.0 / 300).toFloat()
        const val REHEAT = 0.3f
        private const val SPIRAL = 40f
        private val GOLDEN = (PI * (3 - sqrt(5.0))).toFloat()

        /** Punto sin vecinos: 7 dp; con 1: 11; con 4: 15; con 16: 23; tope 42. */
        fun radiusFor(degree: Int): Float = min(7f + 4f * sqrt(degree.toFloat()), 42f)
    }
}

package com.octavio.tinta

import com.octavio.tinta.canvas.Tiles
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TilesRingTest {

    private fun fit(cols: Int, rows: Int, l: Int, t: Int, r: Int, b: Int, cap: Int) =
        Tiles.fitRing(cols, rows, l, t, r, b, cap, IntArray(6))

    private fun count(cols: Int, rows: Int, o: IntArray) =
        (cols + 2 * o[0] + o[2] + o[4]) * (rows + 2 * o[1] + o[3] + o[5])

    @Test
    fun conLugarNoCambiaNada() {
        // Una nota sola, hojas hacia abajo: 6 × 4 a la vista, 2 atrás y 6 adelante.
        val o = fit(6, 4, 0, 2, 0, 6, 192)
        assertArrayEquals(intArrayOf(1, 2, 0, 2, 0, 6), o)
        assertEquals(8 * 16, count(6, 4, o))
    }

    @Test
    fun primeroSeVaLoDeAtras() {
        // 8 × 16 = 128 no entra en 120: alcanza con sacar una fila de atrás (8 × 15).
        val o = fit(6, 4, 0, 2, 0, 6, 120)
        assertArrayEquals(intArrayOf(1, 2, 0, 1, 0, 6), o)
    }

    @Test
    fun dosNotasSeQuedanEnSuParte() {
        // Dos ventanas: 96 cada una. La grande (5 × 5 a la vista) guarda menos alrededor.
        val o = fit(5, 5, 0, 3, 0, 8, Tiles.TOTAL_TILES / 2)
        assertTrue(count(5, 5, o) <= Tiles.TOTAL_TILES / 2)
        assertEquals("lo de atrás se va antes que lo de adelante", 0, o[3])
        assertTrue("queda algo adelante", o[5] > 0)
    }

    @Test
    fun loVisibleQuedaSiempre() {
        // Más de lo que entra sólo con lo visible: se saca todo lo de alrededor y nada más.
        val o = fit(12, 10, 2, 2, 8, 8, 50)
        assertArrayEquals(intArrayOf(0, 0, 0, 0, 0, 0), o)
        assertEquals(120, count(12, 10, o))
    }
}

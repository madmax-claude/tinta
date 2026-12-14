package com.octavio.tinta

import com.octavio.tinta.canvas.CameraMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraMotionTest {

    private val out = FloatArray(3)

    @Test
    fun pathStartsAndEndsWhereAsked() {
        CameraMotion.between(10f, 20f, 2f, -300f, 50f, 6f, 0f, 1000f, 800f, out)
        assertEquals(10f, out[0], 1e-3f)
        assertEquals(20f, out[1], 1e-3f)
        assertEquals(2f, out[2], 1e-4f)
        CameraMotion.between(10f, 20f, 2f, -300f, 50f, 6f, 1f, 1000f, 800f, out)
        assertEquals(-300f, out[0], 1e-2f)
        assertEquals(50f, out[1], 1e-2f)
        assertEquals(6f, out[2], 1e-4f)
    }

    @Test
    fun zoomAroundAPointKeepsItStillAllTheWay() {
        // Acercar al doble alrededor del punto de pantalla (400, 300).
        val s0 = 2f
        val s1 = 4f
        val tx0 = 100f
        val ty0 = -50f
        val tx1 = 400f - (400f - tx0) * s1 / s0
        val ty1 = 300f - (300f - ty0) * s1 / s0
        val wx = (400f - tx0) / s0
        val wy = (300f - ty0) / s0
        for (e in listOf(0.1f, 0.33f, 0.5f, 0.9f)) {
            CameraMotion.between(tx0, ty0, s0, tx1, ty1, s1, e, 1000f, 800f, out)
            assertEquals(wx, (400f - out[0]) / out[2], 1e-3f)
            assertEquals(wy, (300f - out[1]) / out[2], 1e-3f)
        }
    }

    @Test
    fun zoomChangesInProportion() {
        CameraMotion.between(0f, 0f, 1f, 0f, 0f, 4f, 0.5f, 1000f, 800f, out)
        assertEquals(2f, out[2], 1e-4f)
    }

    @Test
    fun plainScrollMovesStraight() {
        CameraMotion.between(0f, 0f, 2f, 0f, -5000f, 2f, 0.5f, 1000f, 800f, out)
        assertEquals(0f, out[0], 1e-3f)
        assertEquals(-2500f, out[1], 1e-2f)
        assertEquals(2f, out[2], 1e-5f)
    }

    @Test
    fun farJumpWithZoomGoesThroughTheCenters() {
        // Punto fijo muy lejos de la vista: el centro va derecho, sin dar la vuelta.
        CameraMotion.between(0f, 0f, 2f, 0f, -100000f, 2.2f, 0.5f, 1000f, 800f, out)
        val cy0 = 400f / 2f
        val cy1 = (400f + 100000f) / 2.2f
        assertEquals((cy0 + cy1) / 2, (400f - out[1]) / out[2], 0.5f)
    }

    @Test
    fun easeOutIsMonotonicAndBounded() {
        assertEquals(0f, CameraMotion.easeOut(0f), 0f)
        assertEquals(1f, CameraMotion.easeOut(1f), 0f)
        assertEquals(1f, CameraMotion.easeOut(2f), 0f)
        var last = 0f
        for (i in 1..20) {
            val v = CameraMotion.easeOut(i / 20f)
            assertTrue(v >= last)
            last = v
        }
        assertTrue(CameraMotion.easeOut(0.5f) > 0.5f)
    }

    @Test
    fun noGlideWhenContentFits() {
        val r = FloatArray(2)
        CameraMotion.glideRange(30f, 0f, 900f, 1000f, 16f, r)
        assertEquals(30f, r[0], 0f)
        assertEquals(30f, r[1], 0f)
    }

    @Test
    fun glideStopsAtTheEdges() {
        val r = FloatArray(2)
        // Contenido de 0 a 5000 px, pantalla de 1000: de -4016 (se ve el final) a 16 (se ve el principio).
        CameraMotion.glideRange(-1000f, 0f, 5000f, 1000f, 16f, r)
        assertEquals(-4016f, r[0], 1e-3f)
        assertEquals(16f, r[1], 1e-3f)
    }

    @Test
    fun glideNeverPullsBack() {
        val r = FloatArray(2)
        // Ya está más allá del principio: puede quedarse donde está.
        CameraMotion.glideRange(300f, 0f, 5000f, 1000f, 16f, r)
        assertEquals(300f, r[1], 1e-3f)
        CameraMotion.glideRange(-6000f, 0f, 5000f, 1000f, 16f, r)
        assertEquals(-6000f, r[0], 1e-3f)
    }

    @Test
    fun snapFindsTheNearStop() {
        val stops = floatArrayOf(2f, 3.1f)
        assertEquals(0, CameraMotion.nearStop(2.05f, stops, 2, 0.03f))
        assertEquals(1, CameraMotion.nearStop(3.05f, stops, 2, 0.03f))
        assertEquals(-1, CameraMotion.nearStop(2.5f, stops, 2, 0.03f))
        // Sólo cuenta las primeras `count`.
        assertEquals(-1, CameraMotion.nearStop(3.1f, stops, 1, 0.03f))
    }

    @Test
    fun doubleTapTogglesBetweenHomeAndNear() {
        assertEquals(2f, CameraMotion.doubleTapZoom(1f, 1f, 2f), 0f)
        assertEquals(2f, CameraMotion.doubleTapZoom(1.02f, 1f, 2f), 0f)
        assertEquals(1f, CameraMotion.doubleTapZoom(2f, 1f, 2f), 0f)
        assertEquals(1f, CameraMotion.doubleTapZoom(0.4f, 1f, 2f), 0f)
    }

    @Test
    fun lookAheadFollowsTheSpeedTowardsTheEnd() {
        val d = FloatArray(2)
        // 3000 px/s durante 0,3 s: 900 px, en la dirección de lo que falta.
        CameraMotion.lookAhead(0f, -5000f, 3000f, 0.3f, d)
        assertEquals(0f, d[0], 1e-3f)
        assertEquals(-900f, d[1], 1e-3f)
        CameraMotion.lookAhead(3000f, 4000f, 1000f, 0.5f, d)
        assertEquals(300f, d[0], 1e-3f)
        assertEquals(400f, d[1], 1e-3f)
    }

    @Test
    fun lookAheadStopsWhereTheGlideStops() {
        val d = FloatArray(2)
        CameraMotion.lookAhead(200f, 0f, 8000f, 0.3f, d)
        assertEquals(200f, d[0], 1e-3f)
        assertEquals(0f, d[1], 1e-3f)
        // Ya llegó: nada que mirar adelante.
        CameraMotion.lookAhead(0.2f, 0.3f, 8000f, 0.3f, d)
        assertEquals(0f, d[0], 0f)
        assertEquals(0f, d[1], 0f)
    }
}

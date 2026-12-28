package com.rassul.pdfreader.core.v11

import com.rassul.pdfreader.core.geometry.ImageGeometry
import com.rassul.pdfreader.core.pdf.PageGeometry
import com.rassul.pdfreader.core.pdf.PhotoPdfGeometry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Контрольные примеры docs/math-review-v11.md: «Перевод в PDF, Matrix фото F, /Rect», «Восстановление», «Сплющивание». */
class PhotoPdfGeometryTest {
    private val box = doubleArrayOf(10.0, 20.0, 610.0, 820.0)
    private fun geo(r: Int) = PageGeometry(box, r)

    private class Case(val rot: Int, val th: Double, val corners: DoubleArray, val f: DoubleArray, val rectB: DoubleArray, val rectA: DoubleArray)

    private val cases = listOf(
        Case(0, 0.0, d(210, 645, 410, 645, 410, 495, 210, 495), d(200, 0, 0, 150, 210, 495), d(210, 495, 410, 645), d(210, 495, 410, 645)),
        Case(0, 30.0, d(260.8975, 684.9519, 434.1025, 584.9519, 359.1025, 455.0481, 185.8975, 555.0481), d(173.2051, -100, 75, 129.9038, 185.8975, 555.0481), d(185, 455, 435, 685), d(185.8975, 455.0481, 434.1026, 684.9519)),
        Case(90, 0.0, d(185, 220, 185, 420, 335, 420, 335, 220), d(0, 200, -150, 0, 335, 220), d(185, 220, 335, 420), d(185, 220, 335, 420)),
        Case(90, 30.0, d(145.0481, 270.8975, 245.0481, 444.1025, 374.9519, 369.1025, 274.9519, 195.8975), d(100, 173.2051, -129.9038, 75, 274.9519, 195.8975), d(145, 195, 375, 445), d(145.0481, 195.8975, 374.9519, 444.1026)),
        Case(180, 0.0, d(410, 195, 210, 195, 210, 345, 410, 345), d(-200, 0, 0, -150, 410, 345), d(210, 195, 410, 345), d(210, 195, 410, 345)),
        Case(180, 30.0, d(359.1025, 155.0481, 185.8975, 255.0481, 260.8975, 384.9519, 434.1025, 284.9519), d(-173.2051, 100, -75, -129.9038, 434.1025, 284.9519), d(185, 155, 435, 385), d(185.8974, 155.0481, 434.1025, 384.9519)),
        Case(270, 0.0, d(435, 620, 435, 420, 285, 420, 285, 620), d(0, -200, 150, 0, 285, 620), d(285, 420, 435, 620), d(285, 420, 435, 620)),
        Case(270, 30.0, d(474.9519, 569.1025, 374.9519, 395.8975, 245.0481, 470.8975, 345.0481, 644.1025), d(-100, -173.2051, 129.9038, -75, 345.0481, 644.1025), d(245, 395, 475, 645), d(245.0481, 395.8974, 474.9519, 644.1025)),
    )

    @Test fun cornersMatrixRect() {
        for (c in cases) {
            val g = geo(c.rot)
            val pts = ImageGeometry.corners(300.0, 250.0, 200.0, 150.0, c.th).map { g.toPdf(it[0], it[1]) }
            for (i in 0 until 4) {
                assertEquals("R${c.rot} θ${c.th} угол $i x", c.corners[2 * i], pts[i][0], 1e-3)
                assertEquals("R${c.rot} θ${c.th} угол $i y", c.corners[2 * i + 1], pts[i][1], 1e-3)
            }
            val f = PhotoPdfGeometry.photoMatrix(300.0, 250.0, 200.0, 150.0, c.th, g)
            assertArrayEquals("F R${c.rot} θ${c.th}", c.f, f, 1e-3)
            assertEquals("det F = w·h, без зеркаливания", 30000.0, f[0] * f[3] - f[1] * f[2], 0.05) // F округлена до 1e-4
            assertArrayEquals("Rect B R${c.rot} θ${c.th}", c.rectB, PhotoPdfGeometry.photoRect(f), 0.0)
            assertArrayEquals("Rect A", c.rectA, PhotoPdfGeometry.transformedBox(doubleArrayOf(0.0, 0.0, 1.0, 1.0), f), 1e-3)
            // вариант B: BBox = Rect, Matrix = I ⇒ A = I
            val rb = PhotoPdfGeometry.photoRect(f)
            assertArrayEquals(PhotoPdfGeometry.IDENTITY, PhotoPdfGeometry.appearanceA(rb, PhotoPdfGeometry.IDENTITY, rb), 1e-12)
        }
    }

    @Test fun restoreAllCases() {
        for (c in cases) {
            val g = geo(c.rot)
            // вариант B: AA = F·(Matrix·A) = F
            val rb = PhotoPdfGeometry.photoRect(c.f)
            val aaB = PhotoPdfGeometry.mul(c.f, PhotoPdfGeometry.mul(PhotoPdfGeometry.IDENTITY, PhotoPdfGeometry.appearanceA(rb, PhotoPdfGeometry.IDENTITY, rb)!!))
            // вариант A с точным /Rect: AA = Matrix·A, BBox [0 0 1 1], Matrix = F
            val aaA = PhotoPdfGeometry.mul(c.f, PhotoPdfGeometry.appearanceA(doubleArrayOf(0.0, 0.0, 1.0, 1.0), c.f, c.rectA)!!)
            for (aa in listOf(aaB, aaA)) {
                val p = PhotoPdfGeometry.restore(aa, g)
                assertTrue(p.isRect)
                assertEquals(300.0, p.cx, 0.01); assertEquals(250.0, p.cy, 0.01)
                assertEquals(200.0, p.w, 0.01); assertEquals(150.0, p.h, 0.01)
                assertEquals("θ R${c.rot}", c.th, p.thetaDeg, 0.01)
            }
        }
    }

    /** П1: ошибочный вариант A с целым /Rect — искажение, «не прямоугольник». */
    @Test fun wrongVariantA() {
        val f = d(173.2051, -100, 75, 129.9038, 185.8975, 555.0481)
        val a = PhotoPdfGeometry.appearanceA(doubleArrayOf(0.0, 0.0, 1.0, 1.0), f, d(185, 455, 435, 685))!!
        assertArrayEquals(d(1.007232, 0, 0, 1.000418, -2.241821, -0.238508), a, 2e-6)
        val aa = PhotoPdfGeometry.mul(f, a)
        assertArrayEquals(d(174.4576, -100.0418, 75.5424, 129.9582, 185, 555.0418), aa, 2e-4)
        val p = PhotoPdfGeometry.restore(aa, geo(0))
        assertEquals(300.0, p.cx, 0.01); assertEquals(250.0, p.cy, 0.01)
        assertEquals(201.11, p.w, 0.01); assertEquals(150.32, p.h, 0.01); assertEquals(29.83, p.thetaDeg, 0.01)
        assertEquals(0.0059, p.cosUV, 1e-4)
        assertFalse(p.isRect)
    }

    /** П5: Acrobat двигает только /Rect — истина по AA. */
    @Test fun acrobatShift() {
        val f = d(200, 0, 0, 150, 210, 495)
        val aa = PhotoPdfGeometry.mul(f, PhotoPdfGeometry.appearanceA(doubleArrayOf(0.0, 0.0, 1.0, 1.0), f, d(220, 500, 420, 650))!!)
        val p = PhotoPdfGeometry.restore(aa, geo(0))
        assertEquals(310.0, p.cx, 0.01); assertEquals(245.0, p.cy, 0.01); assertEquals(200.0, p.w, 0.01); assertEquals(150.0, p.h, 0.01); assertEquals(0.0, p.thetaDeg, 0.01)

        val f90 = d(0, 200, -150, 0, 335, 220)
        val rect = d(185, 220, 335, 420)
        val shifted = d(195, 225, 345, 425)
        // сдвинуты и Rect, и BBox → A = I
        val a1 = PhotoPdfGeometry.appearanceA(shifted, PhotoPdfGeometry.IDENTITY, shifted)!!
        assertArrayEquals(PhotoPdfGeometry.IDENTITY, a1, 1e-12)
        val p1 = PhotoPdfGeometry.restore(PhotoPdfGeometry.mul(f90, a1), geo(90))
        assertEquals(300.0, p1.cx, 0.01); assertEquals(250.0, p1.cy, 0.01)
        // сдвинут только Rect → A = [1 0 0 1 10 5] → (305, 260)
        val a2 = PhotoPdfGeometry.appearanceA(rect, PhotoPdfGeometry.IDENTITY, shifted)!!
        assertArrayEquals(d(1, 0, 0, 1, 10, 5), a2, 1e-12)
        val p2 = PhotoPdfGeometry.restore(PhotoPdfGeometry.mul(f90, a2), geo(90))
        assertEquals(305.0, p2.cx, 0.01); assertEquals(260.0, p2.cy, 0.01); assertEquals(200.0, p2.w, 0.01); assertEquals(150.0, p2.h, 0.01); assertEquals(0.0, p2.thetaDeg, 0.01)
    }

    @Test fun mirroredIsRejected() {
        val f = d(-200, 0, 0, 150, 410, 495) // зеркало по X
        assertFalse(PhotoPdfGeometry.restore(f, geo(0)).isRect)
    }

    /** Таблица «Сплющивание» (№7, №15, П4). */
    @Test fun flattenMatrices() {
        val i = PhotoPdfGeometry.IDENTITY
        assertArrayEquals(d(1, 0, 0, 1, 200, 300), PhotoPdfGeometry.appearanceA(d(0, 0, 100, 50), i, d(200, 300, 300, 350)), 1e-12)
        assertArrayEquals(d(0.5, 0, 0, 2, 200, 300), PhotoPdfGeometry.appearanceA(d(0, 0, 100, 50), i, d(200, 300, 250, 400)), 1e-12)
        val m = d(0, 1, -1, 0, 0, 0)
        assertArrayEquals(d(-20, 0, 0, 20), PhotoPdfGeometry.transformedBox(d(0, 0, 20, 20), m), 1e-12)
        val a = PhotoPdfGeometry.appearanceA(d(0, 0, 20, 20), m, d(60, 120, 80, 140))!!
        assertArrayEquals(d(1, 0, 0, 1, 80, 120), a, 1e-12)
        assertArrayEquals(d(0, 1, -1, 0, 80, 120), PhotoPdfGeometry.mul(m, a), 1e-12)
        // вырожденный BBox по Y: sy = 1, только сдвиг
        val dg = PhotoPdfGeometry.appearanceA(d(0, 0, 100, 0), i, d(10, 10, 110, 12))!!
        assertArrayEquals(d(1, 0, 0, 1, 10, 10), dg, 1e-12)
        assertNull(PhotoPdfGeometry.appearanceA(d(5, 5, 5, 5), i, d(10, 10, 110, 12)))
    }

    @Test fun inverseIsExact() {
        for (r in V11.ROTATIONS) {
            val g = geo(r)
            for ((x, y) in listOf(0.0 to 0.0, 123.4 to 56.7, 599.0 to 799.0)) {
                val u = g.toPdf(x, y); val p = g.toPage(u[0], u[1])
                assertEquals(x, p[0], 1e-9); assertEquals(y, p[1], 1e-9)
            }
        }
        assertArrayEquals(d(800, 600), geo(90).visibleSize(), 0.0)
    }

    companion object {
        fun d(vararg v: Number) = DoubleArray(v.size) { v[it].toDouble() }
    }
}

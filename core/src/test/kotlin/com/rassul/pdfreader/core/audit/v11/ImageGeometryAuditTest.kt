package com.rassul.pdfreader.core.audit.v11

import com.rassul.pdfreader.core.annot.ImageAnnotation
import com.rassul.pdfreader.core.annot.PtPoint
import com.rassul.pdfreader.core.geometry.ImageGeometry
import com.rassul.pdfreader.core.v11.V11
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Аудит v1.1 ImageGeometry: граничные случаи формул №2, №11–14 (docs/math-review-v11.md)
 * и функций, которыми теперь пользуется :app (PdfReaderView, PhotoPrep) вместо своих копий.
 */
class ImageGeometryAuditTest {
    private val img = V11.jpegImage(64, 48)
    private fun photo(th: Float = 0f) = ImageAnnotation(0, 300f, 250f, 200f, 150f, th, img)

    @Test fun normDeltaRange() {
        // (−180°, 180°]
        assertEquals(180.0, ImageGeometry.normDelta(180.0), 0.0)
        assertEquals(180.0, ImageGeometry.normDelta(-180.0), 0.0)
        assertEquals(180.0, ImageGeometry.normDelta(540.0), 0.0)
        assertEquals(-170.0, ImageGeometry.normDelta(190.0), 1e-12)
        assertEquals(20.0, ImageGeometry.rotationDelta(170f, -170f).toDouble(), 1e-4)
        assertEquals(-20.0, ImageGeometry.rotationDelta(-170f, 170f).toDouble(), 1e-4)
        assertEquals(0.0, ImageGeometry.normDelta(720.0), 0.0)
    }

    @Test fun snapEdges() {
        val cases = mapOf(85f to 90f, 84.99f to 84.99f, -5f to 0f, -5.01f to 354.99f, 265f to 270f, 359.996f to 0f, 360f to 0f, 725f to 0f, -90f to 270f, 45f to 45f)
        for ((i, o) in cases) assertEquals("snap($i)", o, ImageGeometry.snapRotation(i), 1e-3f)
        for (d in doubleArrayOf(-0.001, 359.9951, 720.0, -360.0)) {
            val r = ImageGeometry.norm360(d)
            assertTrue("norm360($d) = $r ∈ [0,360)", r >= 0.0 && r < 360.0)
        }
    }

    /** Маркер поворота стоит над верхней стороной: палец ровно на маркере ⇒ θ не прыгает (№14). */
    @Test fun handleRotationContinuousAtHandle() {
        for (th in floatArrayOf(0f, 30f, 89f, 90f, 179f, 181f, 270f, 359f)) {
            val a = photo(th)
            val off = a.heightPt / 2f + 20f
            // как PdfReaderView.photoHandleAt: rot(0, −h/2 − off, θ)
            val t = Math.toRadians(th.toDouble())
            val hx = (a.centerX + off * Math.sin(t)).toFloat(); val hy = (a.centerY - off * Math.cos(t)).toFloat()
            val got = ImageGeometry.handleRotation(a.centerX, a.centerY, PtPoint(hx, hy))
            assertEquals("θ=$th", 0.0, ImageGeometry.normDelta((got - th).toDouble()), 1e-3)
        }
    }

    /** hits согласован с corners: чуть внутри каждого угла — да, чуть снаружи — нет. */
    @Test fun hitsAgreesWithCorners() {
        for (th in floatArrayOf(0f, 30f, 123.4f, 271.25f)) {
            val a = photo(th)
            for (k in ImageGeometry.corners(a)) {
                val dx = k.x - a.centerX; val dy = k.y - a.centerY
                assertTrue(ImageGeometry.hits(a, a.centerX + dx * 0.99f, a.centerY + dy * 0.99f, 0f))
                assertFalse(ImageGeometry.hits(a, a.centerX + dx * 1.02f, a.centerY + dy * 1.02f, 0f))
                assertTrue("допуск", ImageGeometry.hits(a, a.centerX + dx * 1.02f, a.centerY + dy * 1.02f, 5f))
            }
        }
    }

    @Test fun gestureGuards() {
        assertEquals(1f, ImageGeometry.pinchScale(0f, 50f), 0f)
        assertEquals(1f, ImageGeometry.cornerScale(300f, 250f, PtPoint(300f, 250f), PtPoint(10f, 10f)), 0f)
        // resized: нижняя граница — длинная сторона 24 pt, пропорции из пикселей изображения
        val r = ImageGeometry.resized(photo(), -3f)
        assertEquals(24f, r.widthPt, 1e-4f); assertEquals(18f, r.heightPt, 1e-4f)
        val big = ImageGeometry.resized(photo().copy(heightPt = 151f), 2f) // «плывущие» пропорции чинятся
        assertEquals(400f, big.widthPt, 1e-4f); assertEquals(300f, big.heightPt, 1e-4f)
        // палец за центром на диагонали — s < 0 → s_min, без переворота (№12)
        val s = ImageGeometry.cornerScale(300f, 250f, PtPoint(400f, 325f), PtPoint(250f, 212.5f))
        assertEquals(-0.5f, s, 1e-5f)
        assertEquals(24f, ImageGeometry.resized(photo(), s).widthPt, 1e-4f)
    }

    @Test fun fitLongSideEdges() {
        assertEquals(1 to 2048, ImageGeometry.fitLongSide(1, 5000))
        assertEquals(2048 to 1, ImageGeometry.fitLongSide(5000, 1))
        assertEquals(2048 to 1536, ImageGeometry.fitLongSide(4000, 3000))
        assertEquals(1536 to 2048, ImageGeometry.fitLongSide(3000, 4000))
        assertEquals(2048 to 2048, ImageGeometry.fitLongSide(3000, 3000))
        assertEquals(2048 to 10, ImageGeometry.fitLongSide(2048, 10))
        assertEquals(100 to 50, ImageGeometry.fitLongSide(100, 50)) // не увеличивает
        assertEquals(2048 to 1365, ImageGeometry.fitLongSide(3000, 2000)) // round(1365.33)
    }

    @Test fun insertSizeAndCenter() {
        // A4 595×842: портретное фото 3000×4000 — ширина 50 %
        val (w1, h1) = ImageGeometry.insertSize(595f, 842f, 3000, 4000)
        assertEquals(297.5f, w1, 1e-3f); assertEquals(396.6667f, h1, 1e-3f)
        // узкое 1000×4000 — ограничивает высота 50 %
        val (w2, h2) = ImageGeometry.insertSize(595f, 842f, 1000, 4000)
        assertEquals(421f, h2, 1e-3f); assertEquals(105.25f, w2, 1e-3f)
        // центр видимой части у края — сдвиг внутрь, фото целиком на странице
        val c = ImageGeometry.insertCenter(10f, 830f, w1, h1, 595f, 842f)
        assertEquals(148.75f, c.x, 1e-3f); assertEquals(842f - h1 / 2, c.y, 1e-3f)
        val mid = ImageGeometry.insertCenter(300f, 400f, w1, h1, 595f, 842f)
        assertEquals(300f, mid.x, 0f); assertEquals(400f, mid.y, 0f)
        // clampCenter
        val cl = ImageGeometry.clampCenter(photo().copy(centerX = -5f, centerY = 900f), 595f, 842f)
        assertEquals(0f, cl.centerX, 0f); assertEquals(842f, cl.centerY, 0f)
    }
}

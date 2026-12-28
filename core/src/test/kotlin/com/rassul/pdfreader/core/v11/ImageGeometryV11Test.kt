package com.rassul.pdfreader.core.v11

import com.rassul.pdfreader.core.annot.EmbeddedImage
import com.rassul.pdfreader.core.annot.ImageAnnotation
import com.rassul.pdfreader.core.annot.PtPoint
import com.rassul.pdfreader.core.geometry.ImageGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Контрольные примеры docs/math-review-v11.md: углы, прилипание, жесты (№1, №2, №11–14). */
class ImageGeometryV11Test {
    private val img43 = EmbeddedImage(4, 3, rgb = ByteArray(36))
    private fun photo(th: Float, w: Float = 200f, h: Float = 150f) = ImageAnnotation(0, 300f, 250f, w, h, th, img43, nm = "rpr-t")

    private fun pt(p: PtPoint, x: Double, y: Double, tol: Double = 1e-3) {
        assertEquals(x, p.x.toDouble(), tol); assertEquals(y, p.y.toDouble(), tol)
    }

    @Test fun cornersTheta0() {
        val c = ImageGeometry.corners(photo(0f))
        pt(c[0], 200.0, 175.0); pt(c[1], 400.0, 175.0); pt(c[2], 400.0, 325.0); pt(c[3], 200.0, 325.0)
    }

    @Test fun cornersTheta30() {
        val c = ImageGeometry.corners(photo(30f))
        pt(c[0], 250.8975, 135.0481); pt(c[1], 424.1025, 235.0481); pt(c[2], 349.1025, 364.9519); pt(c[3], 175.8975, 264.9519)
    }

    @Test fun boundsAndHits() {
        val b = ImageGeometry.bounds(photo(30f))
        assertEquals(175.8975, b.left.toDouble(), 1e-3); assertEquals(135.0481, b.top.toDouble(), 1e-3)
        assertEquals(424.1025, b.right.toDouble(), 1e-3); assertEquals(364.9519, b.bottom.toDouble(), 1e-3)
        val p = photo(30f)
        assertTrue(ImageGeometry.hits(p, 300f, 250f, 0f))
        // угол оболочки — вне повёрнутого фото
        assertFalse(ImageGeometry.hits(p, 180f, 140f, 0f))
        // чуть за верхним левым углом — попадание только с допуском
        assertFalse(ImageGeometry.hits(p, 250.8975f - 2f, 135.0481f - 1f, 0f))
        assertTrue(ImageGeometry.hits(p, 250.8975f - 2f, 135.0481f - 1f, 3f))
        assertEquals(p.bounds, ImageGeometry.bounds(p))
    }

    @Test fun snap() {
        val cases = listOf(88f to 90f, 95f to 90f, 95.01f to 95.01f, -4f to 0f, 356f to 0f, 184.9f to 180f, 30f to 30f, 270f to 270f, -95f to 270f, 725f to 0f, 733f to 13f)
        for ((i, o) in cases) assertEquals("snap($i)", o, ImageGeometry.snapRotation(i), 1e-3f)
        assertEquals(93f, ImageGeometry.snapRotation(93f, 2f), 1e-4f)
    }

    @Test fun pinch() {
        val r = ImageGeometry.resized(photo(0f), ImageGeometry.pinchScale(100f, 150f))
        assertEquals(300f, r.widthPt, 1e-3f); assertEquals(225f, r.heightPt, 1e-3f)
        assertEquals(300f, r.centerX, 0f); assertEquals(250f, r.centerY, 0f)
        val s = ImageGeometry.resized(photo(0f), ImageGeometry.pinchScale(100f, 5f))
        assertEquals(0.12f, ImageGeometry.minScale(200f, 150f), 1e-6f)
        assertEquals(24f, s.widthPt, 1e-3f); assertEquals(18f, s.heightPt, 1e-3f)
    }

    @Test fun aspectKeptFromImage() {
        // FR-54: отклонение соотношения ≤ 0,5 % — h всегда из w и пропорций изображения
        val odd = ImageAnnotation(0, 300f, 250f, 200f, 151f, 0f, img43, nm = "rpr-t")
        val r = ImageGeometry.resized(odd, 1.37f)
        assertEquals(3.0 / 4.0, r.heightPt.toDouble() / r.widthPt, 1e-6)
    }

    @Test fun cornerHandle() {
        val s = ImageGeometry.cornerScale(300f, 250f, PtPoint(400f, 325f), PtPoint(450f, 362.5f))
        assertEquals(1.5f, s, 1e-5f)
        val r = ImageGeometry.resized(photo(0f), s)
        assertEquals(300f, r.widthPt, 1e-3f); assertEquals(225f, r.heightPt, 1e-3f)
        val neg = ImageGeometry.cornerScale(300f, 250f, PtPoint(400f, 325f), PtPoint(250f, 212.5f))
        assertEquals(-0.5f, neg, 1e-5f)
        val rn = ImageGeometry.resized(photo(0f), neg)
        assertEquals(24f, rn.widthPt, 1e-3f); assertEquals(18f, rn.heightPt, 1e-3f)
    }

    @Test fun twoFingerRotation() {
        val a0 = ImageGeometry.fingerAngle(PtPoint(0f, 0f), PtPoint(100f, 0f))
        val a1 = ImageGeometry.fingerAngle(PtPoint(0f, 0f), PtPoint(0f, 100f))
        assertEquals(90f, ImageGeometry.rotationDelta(a0, a1), 1e-4f) // по часовой (Y вниз)
        assertEquals(20f, ImageGeometry.rotationDelta(170f, -170f), 1e-4f)
        assertEquals(-20f, ImageGeometry.rotationDelta(-170f, 170f), 1e-4f)
        var raw = 0f
        val seq = floatArrayOf(0f, 60f, 120f, 180f)
        for (k in 1 until seq.size) raw += ImageGeometry.rotationDelta(seq[k - 1], seq[k])
        assertEquals(180f, raw, 1e-4f)
    }

    @Test fun rotationHandle() {
        assertEquals(90f, ImageGeometry.handleRotation(300f, 250f, PtPoint(400f, 250f)), 1e-4f)
        assertEquals(0f, ImageGeometry.handleRotation(300f, 250f, PtPoint(300f, 100f)), 1e-4f)
        assertEquals(270f, ImageGeometry.handleRotation(300f, 250f, PtPoint(200f, 250f)), 1e-4f)
    }

    @Test fun insertAndLimits() {
        val (w, h) = ImageGeometry.insertSize(600f, 800f, 4000, 3000)
        assertEquals(300f, w, 1e-3f); assertEquals(225f, h, 1e-3f)
        val (w2, h2) = ImageGeometry.insertSize(600f, 800f, 1000, 4000) // высокое: ограничивает высота
        assertEquals(400f, h2, 1e-3f); assertEquals(100f, w2, 1e-3f)
        val c = ImageGeometry.insertCenter(590f, 10f, 300f, 225f, 600f, 800f)
        assertEquals(450f, c.x, 1e-3f); assertEquals(112.5f, c.y, 1e-3f)
        val cl = ImageGeometry.clampCenter(photo(0f).copy(centerX = -5f, centerY = 900f), 600f, 800f)
        assertEquals(0f, cl.centerX, 0f); assertEquals(800f, cl.centerY, 0f)
        assertEquals(2048 to 1536, ImageGeometry.fitLongSide(4000, 3000))
        assertEquals(1536 to 2048, ImageGeometry.fitLongSide(3000, 4000))
        assertEquals(800 to 600, ImageGeometry.fitLongSide(800, 600))
    }
}

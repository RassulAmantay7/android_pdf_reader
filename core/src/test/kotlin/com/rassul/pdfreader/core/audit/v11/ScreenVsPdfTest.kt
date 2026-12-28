package com.rassul.pdfreader.core.audit.v11

import com.rassul.pdfreader.core.annot.EmbeddedImage
import com.rassul.pdfreader.core.annot.ImageAnnotation
import com.rassul.pdfreader.core.geometry.ImageGeometry
import com.rassul.pdfreader.core.pdf.PageGeometry
import com.rassul.pdfreader.core.pdf.PdfAnnotationSync
import com.rassul.pdfreader.core.pdf.PdfDict
import com.rassul.pdfreader.core.pdf.PdfDocument
import com.rassul.pdfreader.core.pdf.PdfFilters
import com.rassul.pdfreader.core.pdf.PdfFlattener
import com.rassul.pdfreader.core.pdf.PdfOwnAnnotations
import com.rassul.pdfreader.core.pdf.PdfStream
import com.rassul.pdfreader.core.pdf.PhotoPdfGeometry
import com.rassul.pdfreader.core.v11.V11
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Аудит v1.1: фото на экране (app, OverlayPainter.drawImage) и в файле (core, /Stamp вариант B)
 * в одном месте и в одной ориентации при всех /Rotate (docs/math-review-v11.md №1, №3–6, №9).
 *
 * Модель экрана повторяет OverlayPainter.drawImage дословно: холст в координатах страницы,
 * translate(cx, cy) · rotate(θ) · setRectToRect([0,W]×[0,H] → [−w/2,w/2]×[−h/2,h/2], FILL).
 * android.graphics.Matrix.setRotate(θ): x' = x·cosθ − y·sinθ, y' = x·sinθ + y·cosθ (Y вниз ⇒ по часовой).
 * Модель PDF: пиксель (px, py) изображения → единичный квадрат (px/W, 1 − py/H) (ISO 32000-1 §8.9.4,
 * строка 0 — у y = 1) → F (cm из /AP) → PDF → страница (PageGeometry.toPage, №4).
 */
class ScreenVsPdfTest {
    private val geoms: List<PageGeometry> = PdfDocument(V11.base()).pages().map { PageGeometry.of(it) }
    private val thetas = doubleArrayOf(0.0, 30.0, 95.5, 200.0, 271.25, -45.0)

    private fun screen(cx: Double, cy: Double, w: Double, h: Double, th: Double, bw: Int, bh: Int, px: Double, py: Double): DoubleArray {
        val lx = -w / 2 + px * w / bw; val ly = -h / 2 + py * h / bh
        val t = Math.toRadians(th); val c = Math.cos(t); val s = Math.sin(t)
        return doubleArrayOf(cx + lx * c - ly * s, cy + lx * s + ly * c)
    }

    private fun file(f: DoubleArray, g: PageGeometry, bw: Int, bh: Int, px: Double, py: Double): DoubleArray {
        val p = PhotoPdfGeometry.apply(f, px / bw, 1.0 - py / bh)
        return g.toPage(p[0], p[1])
    }

    @Test fun canvasModelEqualsPhotoMatrixAllRotations() {
        val bw = 64; val bh = 48
        val probes = listOf(0.0 to 0.0, bw.toDouble() to 0.0, bw.toDouble() to bh.toDouble(), 0.0 to bh.toDouble(), bw / 4.0 to bh / 3.0, 50.0 to 7.0)
        for ((ri, g) in geoms.withIndex()) for (th in thetas) {
            val f = PhotoPdfGeometry.photoMatrix(300.0, 250.0, 200.0, 150.0, th, g)
            assertEquals("det F = w·h > 0 (без зеркала), R${V11.ROTATIONS[ri]} θ$th", 30000.0, f[0] * f[3] - f[1] * f[2], 0.05)
            for ((px, py) in probes) {
                val a = screen(300.0, 250.0, 200.0, 150.0, th, bw, bh, px, py)
                val b = file(f, g, bw, bh, px, py)
                assertEquals("R${V11.ROTATIONS[ri]} θ$th ($px,$py) x", a[0], b[0], 1e-3)
                assertEquals("R${V11.ROTATIONS[ri]} θ$th ($px,$py) y", a[1], b[1], 1e-3)
            }
            // углы растра на экране = ImageGeometry.corners (ЛВ, ПВ, ПН, ЛН)
            val k = ImageGeometry.corners(300.0, 250.0, 200.0, 150.0, th)
            val pix = listOf(0.0 to 0.0, bw.toDouble() to 0.0, bw.toDouble() to bh.toDouble(), 0.0 to bh.toDouble())
            for (i in 0 until 4) {
                val s = screen(300.0, 250.0, 200.0, 150.0, th, bw, bh, pix[i].first, pix[i].second)
                assertEquals(k[i][0], s[0], 1e-9); assertEquals(k[i][1], s[1], 1e-9)
            }
        }
    }

    /** Матрица в записанном файле — та самая F, /Rect = /BBox, /Matrix = I ⇒ A = I (№9); read∘sync возвращает модель. */
    @Test fun writtenStreamUsesSameMatrix() {
        for (th in floatArrayOf(0f, 30f, 271.25f)) {
            val list = V11.ROTATIONS.indices.map { ImageAnnotation(it, 300f, 250f, 200f, 150f, th, V11.jpegImage(), nm = "rpr-sv-$it") }
            val out = PdfAnnotationSync.sync(V11.base(), list)
            val d = PdfDocument(out)
            for (p in V11.ROTATIONS.indices) {
                val st = V11.annots(out, p).single { V11.nm(out, it) == "rpr-sv-$p" }
                val n = d.resolve((d.resolve(st["AP"]) as PdfDict)["N"]) as PdfStream
                val txt = String(PdfFilters.decode(n, d::resolve), Charsets.ISO_8859_1)
                val cm = Regex("([-0-9.]+) ([-0-9.]+) ([-0-9.]+) ([-0-9.]+) ([-0-9.]+) ([-0-9.]+) cm").find(txt)!!.groupValues.drop(1).map { it.toDouble() }
                val f = PhotoPdfGeometry.photoMatrix(300.0, 250.0, 200.0, 150.0, th.toDouble(), geoms[p])
                for (i in 0 until 6) assertEquals("R${V11.ROTATIONS[p]} θ$th F[$i]", f[i], cm[i], 1e-9)
                val a = PhotoPdfGeometry.appearanceA(d.box(n.dict["BBox"])!!, PhotoPdfGeometry.IDENTITY, d.box(st["Rect"])!!)!!
                for (i in 0 until 6) assertEquals("A = I", PhotoPdfGeometry.IDENTITY[i], a[i], 1e-12)
            }
            val back = PdfOwnAnnotations.read(out).filterIsInstance<ImageAnnotation>().associateBy { it.nm }
            for (a in list) {
                val b = back[a.nm]!!
                assertEquals(a.centerX, b.centerX, 0.01f); assertEquals(a.centerY, b.centerY, 0.01f)
                assertEquals(a.widthPt, b.widthPt, 0.01f); assertEquals(a.heightPt, b.heightPt, 0.01f)
                assertEquals(a.rotationDeg, b.rotationDeg, 0.01f)
            }
        }
    }

    /** 4×4 растр из четырёх цветных блоков 2×2: ЛВ красный, ПВ зелёный, ЛН синий, ПН жёлтый. */
    private fun quadrants(): EmbeddedImage {
        val rgb = ByteArray(4 * 4 * 3)
        for (y in 0 until 4) for (x in 0 until 4) {
            val c = when { y < 2 && x < 2 -> 0xFF0000; y < 2 -> 0x00FF00; x < 2 -> 0x0000FF; else -> 0xFFFF00 }
            val i = 3 * (y * 4 + x)
            rgb[i] = (c shr 16).toByte(); rgb[i + 1] = (c shr 8).toByte(); rgb[i + 2] = c.toByte()
        }
        return EmbeddedImage(4, 4, rgb = rgb)
    }

    private fun assertColor(msg: String, want: Int, px: IntArray) {
        val w = intArrayOf((want shr 16) and 0xFF, (want shr 8) and 0xFF, want and 0xFF)
        for (i in 0 until 3) assertEquals("$msg: ${px.joinToString()}", w[i].toDouble(), px[i].toDouble(), 40.0)
    }

    /**
     * Сквозная проверка рендером MuPDF (через scripts/v11_tools.py, Assume): цвет каждого блока фото
     * в файле — там, где его рисует экранная модель, при /Rotate 0/90/180/270 и θ = 30°; и после сплющивания.
     */
    @Test fun renderedColorsWhereScreenDrawsThem() {
        val img = quadrants()
        val th = 30.0
        val list = V11.ROTATIONS.indices.map { ImageAnnotation(it, 300f, 250f, 200f, 150f, th.toFloat(), img, nm = "rpr-q-$it") }
        val out = PdfAnnotationSync.sync(V11.base(), list)
        val flat = PdfFlattener.flatten(out)
        val blocks = listOf(Triple(1.0, 1.0, 0xFF0000), Triple(3.0, 1.0, 0x00FF00), Triple(1.0, 3.0, 0x0000FF), Triple(3.0, 3.0, 0xFFFF00))
        for (p in V11.ROTATIONS.indices) for ((bx, by, col) in blocks) {
            val s = screen(300.0, 250.0, 200.0, 150.0, th, 4, 4, bx, by)
            assertColor("R${V11.ROTATIONS[p]} блок ($bx,$by) Stamp", col, V11.pixel(out, p, s[0], s[1]))
            assertColor("R${V11.ROTATIONS[p]} блок ($bx,$by) сплющено", col, V11.pixel(flat, p, s[0], s[1]))
        }
        assertTrue(true)
    }
}

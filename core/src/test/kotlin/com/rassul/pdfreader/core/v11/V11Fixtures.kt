package com.rassul.pdfreader.core.v11

import com.rassul.pdfreader.core.annot.EmbeddedImage
import com.rassul.pdfreader.core.pdf.PdfArray
import com.rassul.pdfreader.core.pdf.PdfDict
import com.rassul.pdfreader.core.pdf.PdfDocument
import com.rassul.pdfreader.core.pdf.PdfGen
import com.rassul.pdfreader.core.pdf.PdfStream
import com.rassul.pdfreader.core.pdf.PdfString
import com.rassul.pdfreader.core.pdf.PdfText
import com.rassul.pdfreader.core.pdf.asName
import org.junit.Assume
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

/** Общие данные тестов v1.1 (docs/math-review-v11.md: MediaBox [0 0 612 842], CropBox [10 20 610 820]). */
object V11 {
    val ROTATIONS = intArrayOf(0, 90, 180, 270)

    /**
     * 4 страницы с /Rotate 0/90/180/270, MediaBox [0 0 612 842], CropBox [10 20 610 820] (наследуется).
     * На стр. 1: чужой /Square с /AP, /Link, чужой /Text с /NM «other-1». Содержимое — текст и
     * голубой прямоугольник (PDF 50..250 × 100..200), в стороне от фото (центр страницы (300, 250)).
     */
    fun gen(): PdfGen = PdfGen().apply {
        obj(1, "<< /Type /Catalog /Pages 2 0 R /Outlines 20 0 R >>")
        obj(2, "<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R 6 0 R] /Count 4 /MediaBox [0 0 612 842] /CropBox [10 20 610 820] /Resources << /Font << /F1 7 0 R >> >> >>")
        obj(3, "<< /Type /Page /Parent 2 0 R /Contents 10 0 R /Annots [30 0 R 31 0 R 32 0 R] >>")
        obj(4, "<< /Type /Page /Parent 2 0 R /Contents 11 0 R /Rotate 90 >>")
        obj(5, "<< /Type /Page /Parent 2 0 R /Contents 12 0 R /Rotate 180 >>")
        obj(6, "<< /Type /Page /Parent 2 0 R /Contents 13 0 R /Rotate 270 >>")
        obj(7, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
        for (i in 0 until 4) {
            val c = "BT /F1 24 Tf 60 750 Td (Page ${i + 1}) Tj ET\n0.6 0.8 1 rg 50 100 200 100 re f\n"
            stream(10 + i, "", c.toByteArray())
        }
        obj(20, "<< /Type /Outlines /First 21 0 R /Last 21 0 R /Count 1 >>")
        obj(21, "<< /Title (Start) /Parent 20 0 R /Dest [3 0 R /Fit] >>")
        // чужой квадрат с внешним видом (зелёная рамка), PDF [60 300 160 360]
        stream(33, "/Type /XObject /Subtype /Form /BBox [0 0 100 60]", "0 0.6 0 RG 4 w 2 2 96 56 re S\n".toByteArray())
        obj(30, "<< /Type /Annot /Subtype /Square /Rect [60 300 160 360] /F 4 /C [0 0.6 0] /NM (other-sq) /AP << /N 33 0 R >> >>")
        obj(31, "<< /Type /Annot /Subtype /Link /Rect [60 740 200 780] /Border [0 0 0] /Dest [4 0 R /Fit] >>")
        obj(32, "<< /Type /Annot /Subtype /Text /Rect [500 700 520 720] /NM (other-1) /Contents (foreign) /Name /Comment >>")
    }

    fun base(mode: PdfGen.Mode = PdfGen.Mode.CLASSIC): ByteArray =
        gen().build(mode, if (mode == PdfGen.Mode.CLASSIC) emptySet() else setOf(1, 2, 3, 4, 5, 6, 7, 20, 21, 30, 31, 32))

    /** JPEG сплошного цвета; [marker] — уникальная строка в сегменте COM (для поиска в байтах файла). */
    fun jpeg(w: Int, h: Int, rgb: Int, marker: String? = null, gray: Boolean = false): ByteArray {
        val img = java.awt.image.BufferedImage(w, h, if (gray) java.awt.image.BufferedImage.TYPE_BYTE_GRAY else java.awt.image.BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics(); g.color = java.awt.Color(rgb); g.fillRect(0, 0, w, h); g.dispose()
        val o = ByteArrayOutputStream()
        check(javax.imageio.ImageIO.write(img, "jpg", o))
        val b = o.toByteArray()
        if (marker == null) return b
        val m = marker.toByteArray(Charsets.ISO_8859_1)
        val seg = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), ((m.size + 2) shr 8).toByte(), (m.size + 2).toByte()) + m
        return b.copyOfRange(0, 2) + seg + b.copyOfRange(2, b.size)
    }

    fun jpegImage(w: Int = 64, h: Int = 48, rgb: Int = 0xFF0000, marker: String? = null) = EmbeddedImage(w, h, jpeg = jpeg(w, h, rgb, marker))

    /** RGB + альфа: левая половина — синяя непрозрачная, правая — прозрачная (alpha 0). */
    fun pngLikeImage(w: Int = 40, h: Int = 30): EmbeddedImage {
        val rgb = ByteArray(w * h * 3); val a = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            rgb[3 * i] = 0; rgb[3 * i + 1] = 0; rgb[3 * i + 2] = 0xFF.toByte()
            a[i] = if (x < w / 2) 0xFF.toByte() else 0
        }
        return EmbeddedImage(w, h, rgb = rgb, alpha = a)
    }

    fun count(hay: ByteArray, needle: String): Int {
        val n = needle.toByteArray(Charsets.ISO_8859_1)
        var c = 0; var i = 0
        outer@ while (i <= hay.size - n.size) {
            for (k in n.indices) if (hay[i + k] != n[k]) { i++; continue@outer }
            c++; i += n.size
        }
        return c
    }

    /** Аннотации страницы (словари) последней ревизии. */
    fun annots(pdf: ByteArray, page: Int): List<PdfDict> {
        val d = PdfDocument(pdf)
        return (d.resolve(d.pages()[page].dict["Annots"]) as? PdfArray)?.items?.map { d.resolve(it) as PdfDict } ?: emptyList()
    }

    fun nm(pdf: ByteArray, a: PdfDict): String? = (PdfDocument(pdf).resolve(a["NM"]) as? PdfString)?.let { PdfText.decode(it.bytes) }

    /** Число объектов /XObject /Image, на которые есть записи в xref последней ревизии. */
    fun imageObjects(pdf: ByteArray): Int {
        val d = PdfDocument(pdf)
        return d.entries.keys.count { (d.getObject(it) as? PdfStream)?.dict?.get("Subtype").asName() == "Image" }
    }

    // ------------------------------------------------------------ внешние инструменты

    class Run(val code: Int, val out: String)

    fun tools(vararg args: String): Run {
        val script = File("scripts/v11_tools.py")
        Assume.assumeTrue("нет scripts/v11_tools.py (тест запущен не из корня проекта)", script.exists())
        val p = try {
            ProcessBuilder(listOf("python3", script.path) + args).redirectErrorStream(true).start()
        } catch (e: java.io.IOException) { Assume.assumeNoException("нет python3", e); throw e }
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
        p.waitFor(120, TimeUnit.SECONDS)
        Assume.assumeFalse("нет модулей Python: $out", p.exitValue() == 2 || out.contains("NOMODULE"))
        return Run(p.exitValue(), out)
    }

    fun tmp(pdf: ByteArray, name: String): String {
        val f = File.createTempFile("v11-$name-", ".pdf"); f.deleteOnExit(); f.writeBytes(pdf); return f.path
    }

    /** pikepdf + pypdf(strict) + qpdf --check: без ошибок. */
    fun externalCheck(pdf: ByteArray, name: String) {
        val r = tools("check", tmp(pdf, name))
        org.junit.Assert.assertEquals("внешняя проверка $name:\n${r.out}", 0, r.code)
    }

    /** Попиксельное сравнение рендеров PyMuPDF: число отличающихся (> 48) пикселей по страницам. */
    fun renderDiff(a: ByteArray, b: ByteArray, zoom: Double = 1.0): List<Pair<Int, Int>> {
        val r = tools("diff", tmp(a, "a"), tmp(b, "b"), zoom.toString())
        org.junit.Assert.assertEquals(r.out, 0, r.code)
        return r.out.lines().filter { it.startsWith("page") }.map { l ->
            val t = l.split(" "); t[3].toInt() to t[5].toInt()
        }
    }

    fun pixel(pdf: ByteArray, page: Int, x: Double, y: Double, zoom: Double = 2.0): IntArray {
        val r = tools("pixel", tmp(pdf, "px"), page.toString(), x.toString(), y.toString(), zoom.toString())
        org.junit.Assert.assertEquals(r.out, 0, r.code)
        return r.out.trim().lines().last().split(" ").map { it.toInt() }.toIntArray()
    }
}

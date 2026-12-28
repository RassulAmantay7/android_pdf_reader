package com.rassul.pdfreader.core.audit.v11

import com.rassul.pdfreader.core.annot.ImageAnnotation
import com.rassul.pdfreader.core.annot.InkAnnotation
import com.rassul.pdfreader.core.annot.PtPoint
import com.rassul.pdfreader.core.pdf.PdfAnnotationSync
import com.rassul.pdfreader.core.pdf.PdfArray
import com.rassul.pdfreader.core.pdf.PdfDict
import com.rassul.pdfreader.core.pdf.PdfDocument
import com.rassul.pdfreader.core.pdf.PdfFilters
import com.rassul.pdfreader.core.pdf.PdfFlattener
import com.rassul.pdfreader.core.pdf.PdfGen
import com.rassul.pdfreader.core.pdf.PdfNum
import com.rassul.pdfreader.core.pdf.PdfOwnAnnotations
import com.rassul.pdfreader.core.pdf.PdfRef
import com.rassul.pdfreader.core.pdf.PdfRewriter
import com.rassul.pdfreader.core.pdf.PdfStream
import com.rassul.pdfreader.core.pdf.PdfString
import com.rassul.pdfreader.core.pdf.PhotoPdfGeometry
import com.rassul.pdfreader.core.pdf.asName
import com.rassul.pdfreader.core.v11.V11
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Аудит v1.1 записи: сплющивание (`A cm`, q/Q, /CA), /ID при чистой перезаписи, чужие аннотации, /RprGeom. */
class WriterAuditTest {

    private fun streams(d: PdfDocument, page: Int): List<String> {
        val c = d.resolve(d.pages()[page].dict["Contents"]) as PdfArray
        return c.items.map { String(PdfFilters.decode(d.resolve(it) as PdfStream, d::resolve), Charsets.ISO_8859_1) }
    }

    /**
     * /Square с /Matrix поворота: эталон «/Text v1» — BBox [0 0 20 20], Matrix [0 1 −1 0 0 0], Rect [60 120 80 140]
     * ⇒ A = [1 0 0 1 80 120] (не AA = [0 1 −1 0 80 120], П2). /Contents — косвенный массив (§7.7.3.3).
     */
    private fun rotatedForm(ca: String = "", id: String = "/ID [<0102030405> <0A0B0C0D0E>]"): ByteArray {
        val g = PdfGen()
        g.obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        g.obj(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
        g.obj(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 400 400] /Contents 8 0 R /Annots [10 0 R] >>")
        g.obj(8, "[4 0 R 9 0 R]")
        g.stream(4, "", "1 0 0 1 300 300 cm\n".toByteArray()) // «оставленный» cm — без обёртки q/Q сдвинул бы пометку
        g.stream(9, "", "0 0 1 rg 0 0 10 10 re f\n".toByteArray())
        // треугольная отметка в форме: левая нижняя половина BBox — красная (видно направление поворота)
        g.stream(5, "/Type /XObject /Subtype /Form /BBox [0 0 20 20] /Matrix [0 1 -1 0 0 0]", "1 0 0 rg 0 0 m 20 0 l 0 20 l h f\n".toByteArray())
        g.obj(10, "<< /Type /Annot /Subtype /Square /Rect [60 120 80 140] $ca /AP << /N 5 0 R >> >>")
        return g.build(PdfGen.Mode.CLASSIC, trailerExtra = id)
    }

    @Test fun flattenWritesAnotAA() {
        val src = rotatedForm()
        val f = PdfFlattener.flatten(src)
        val d = PdfDocument(f)
        val s = streams(d, 0)
        // [«q», 4, 9, «Q», пометки] — старые потоки из косвенного массива целиком внутри q…Q (П6а)
        assertEquals(5, s.size)
        assertEquals("q\n", s[0]); assertEquals("1 0 0 1 300 300 cm\n", s[1]); assertEquals("\nQ\n", s[3])
        assertEquals("q 1 0 0 1 80 120 cm /Fx0 Do Q\n", s[4])
        // эталон №7: A и AA
        val a = PhotoPdfGeometry.appearanceA(doubleArrayOf(0.0, 0.0, 20.0, 20.0), doubleArrayOf(0.0, 1.0, -1.0, 0.0, 0.0, 0.0), doubleArrayOf(60.0, 120.0, 80.0, 140.0))!!
        assertArrayEquals(doubleArrayOf(1.0, 0.0, 0.0, 1.0, 80.0, 120.0), a, 1e-12)
        assertArrayEquals(doubleArrayOf(0.0, 1.0, -1.0, 0.0, 80.0, 120.0), PhotoPdfGeometry.mul(doubleArrayOf(0.0, 1.0, -1.0, 0.0, 0.0, 0.0), a), 1e-12)
        // /ID сохранён и при сплющивании (тоже чистая перезапись)
        assertId(src, f)
        // рендер (MuPDF): исходник с аннотацией и сплющенный совпадают; красный — у правого нижнего угла /Rect
        val diff = V11.renderDiff(src, f, 2.0)
        assertTrue("$diff", diff.single().second <= 40)
        val px = V11.pixel(f, 0, 77.0, 400.0 - 123.0, 4.0)
        assertTrue(px.joinToString(), px[0] > 200 && px[1] < 60)
        val white = V11.pixel(f, 0, 63.0, 400.0 - 137.0, 4.0)
        assertTrue(white.joinToString(), white.all { it > 200 })
    }

    @Test fun flattenOpacityGroup() {
        val f = PdfFlattener.flatten(rotatedForm("/CA 0.5"))
        val d = PdfDocument(f)
        val s = streams(d, 0)
        assertEquals("q /GSf0 gs /Fx0 Do Q\n", s.last())
        val res = d.resolve(d.pages()[0].dict["Resources"]) as PdfDict
        val gs = d.resolve((d.resolve(res["ExtGState"]) as PdfDict)["GSf0"]) as PdfDict
        assertEquals(0.5, (gs["CA"] as PdfNum).value, 0.0); assertEquals(0.5, (gs["ca"] as PdfNum).value, 0.0)
        val wrap = d.resolve((d.resolve(res["XObject"]) as PdfDict)["Fx0"]) as PdfStream
        val grp = d.resolve(wrap.dict["Group"]) as PdfDict
        assertEquals("Transparency", grp["S"].asName())
        assertTrue("группа неизолированная", grp["I"] == null)
        assertEquals("q 1 0 0 1 80 120 cm /Fx0 Do Q\n", String(PdfFilters.decode(wrap, d::resolve), Charsets.ISO_8859_1))
        V11.externalCheck(f, "audit-flatten-ca")
    }

    private fun idOf(pdf: ByteArray): List<List<Byte>> = PdfDocument(pdf).let { d -> (d.resolve(d.trailer["ID"]) as PdfArray).items.map { (it as PdfString).bytes.toList() } }

    private fun assertId(src: ByteArray, out: ByteArray) {
        val a = PdfDocument(src); val b = PdfDocument(out)
        val ia = (a.resolve(a.trailer["ID"]) as PdfArray).items.map { (it as PdfString).bytes.toList() }
        val ib = (b.resolve(b.trailer["ID"]) as PdfArray).items.map { (it as PdfString).bytes.toList() }
        assertEquals(ia, ib)
    }

    @Test fun cleanKeepsIdAfterIncrementalUpdates() {
        val src = rotatedForm()
        val s1 = PdfAnnotationSync.sync(src, listOf(InkAnnotation(0, listOf(listOf(PtPoint(10f, 10f), PtPoint(50f, 60f))), 0xFF0000FF.toInt(), 2f, nm = "rpr-i")))
        val c = PdfRewriter.clean(s1)
        assertId(s1, c) // /ID последней ревизии (вторая часть обновляется при инкрементальной записи, §14.4)
        assertEquals(idOf(src)[0], idOf(c)[0]) // постоянная часть — исходная
        assertEquals(1, V11.count(c, "%%EOF"))
        assertEquals(listOf("rpr-i"), PdfOwnAnnotations.read(c).map { it.nm })
    }

    /** sync/strip: чужие элементы /Annots — те же объекты и в том же порядке. */
    @Test fun foreignAnnotsUntouched() {
        val base = V11.base()
        fun foreign(pdf: ByteArray) = (PdfDocument(pdf).let { d -> (d.resolve(d.pages()[0].dict["Annots"]) as PdfArray).items })
            .filterIsInstance<PdfRef>().map { it.num }.filter { it in setOf(30, 31, 32) }
        val photo = ImageAnnotation(0, 300f, 250f, 200f, 150f, 30f, V11.jpegImage(), nm = "rpr-f1")
        val s1 = PdfAnnotationSync.sync(base, listOf(photo))
        val s2 = PdfAnnotationSync.sync(s1, listOf(photo.copy(centerX = 200f)))
        val s3 = PdfAnnotationSync.sync(s2, emptyList())
        val st = PdfOwnAnnotations.strip(s2)
        val d0 = PdfDocument(base)
        for (out in listOf(s1, s2, s3, st)) {
            assertEquals(listOf(30, 31, 32), foreign(out))
            val d = PdfDocument(out)
            for (n in listOf(30, 31, 32, 33)) assertEquals("объект $n не переписан", d0.entries[n], d.entries[n])
        }
        assertTrue(PdfOwnAnnotations.read(s3).isEmpty())
    }

    /** /RprGeom: числа с 4 знаками; подсказка берётся только в пределах ±0,5 pt от AA (FR-56, П5). */
    @Test fun geomKeyTolerance() {
        val a = ImageAnnotation(0, 300.12345f, 250f, 200f, 150f, 0f, V11.jpegImage(), nm = "rpr-k")
        val s1 = PdfAnnotationSync.sync(V11.base(), listOf(a))
        val st = V11.annots(s1, 0).single { V11.nm(s1, it) == "rpr-k" }
        val key = (st["RprGeom"] as PdfArray).items.map { (it as PdfNum).value }
        assertEquals(PhotoPdfGeometry.round4(300.12345f.toDouble()), key[0], 0.0)
        val rect = PdfDocument(s1).box(st["Rect"])!!
        val txt = String(s1, Charsets.ISO_8859_1)
        fun shifted(dx: Double): ImageAnnotation {
            val from = "/Rect [${fmt(rect[0])} ${fmt(rect[1])} ${fmt(rect[2])} ${fmt(rect[3])}]"
            val to = "/Rect [${fmt(rect[0] + dx)} ${fmt(rect[1])} ${fmt(rect[2] + dx)} ${fmt(rect[3])}]"
            val at = txt.lastIndexOf("/RprGeom")
            val objStart = txt.lastIndexOf(" obj", at)
            val p = txt.substring(0, objStart) + txt.substring(objStart).replaceFirst(from, to)
            assertTrue("замена $from", p != txt)
            return PdfOwnAnnotations.read(p.toByteArray(Charsets.ISO_8859_1)).single() as ImageAnnotation
        }
        assertEquals("0,3 pt — ключ", key[0].toFloat(), shifted(0.3).centerX, 1e-4f)
        assertEquals("0,6 pt — AA", (key[0] + 0.6).toFloat(), shifted(0.6).centerX, 0.01f)
    }

    private fun fmt(v: Double): String = if (v == Math.rint(v)) v.toLong().toString() else v.toString()
}

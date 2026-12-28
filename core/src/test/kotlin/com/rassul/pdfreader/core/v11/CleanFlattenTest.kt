package com.rassul.pdfreader.core.v11

import com.rassul.pdfreader.core.annot.Annotation
import com.rassul.pdfreader.core.annot.HighlightAnnotation
import com.rassul.pdfreader.core.annot.ImageAnnotation
import com.rassul.pdfreader.core.annot.InkAnnotation
import com.rassul.pdfreader.core.annot.NoteAnnotation
import com.rassul.pdfreader.core.annot.PtPoint
import com.rassul.pdfreader.core.annot.PtRect
import com.rassul.pdfreader.core.pdf.PdfAnnotationSync
import com.rassul.pdfreader.core.pdf.PdfArray
import com.rassul.pdfreader.core.pdf.PdfDocument
import com.rassul.pdfreader.core.pdf.PdfFilters
import com.rassul.pdfreader.core.pdf.PdfFlattener
import com.rassul.pdfreader.core.pdf.PdfFormatException
import com.rassul.pdfreader.core.pdf.PdfGen
import com.rassul.pdfreader.core.pdf.PdfOutlineReader
import com.rassul.pdfreader.core.pdf.PdfOwnAnnotations
import com.rassul.pdfreader.core.pdf.PdfRewriter
import com.rassul.pdfreader.core.pdf.PdfStream
import com.rassul.pdfreader.core.pdf.PdfString
import com.rassul.pdfreader.core.pdf.asName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** FR-62 (сплющивание) и FR-63 (чистая перезапись). */
class CleanFlattenTest {
    private val blue = 0xFF2040FF.toInt()
    private val yellow = 0xFFFFEB3B.toInt()

    private fun marks(page: Int): List<Annotation> = listOf(
        InkAnnotation(page, listOf(listOf(PtPoint(80f, 300f), PtPoint(180f, 360f), PtPoint(260f, 320f))), blue, 4f, nm = "rpr-i$page"),
        HighlightAnnotation(page, listOf(PtRect(40f, 420f, 200f, 440f)), yellow, nm = "rpr-h$page"),
        NoteAnnotation(page, PtPoint(450f, 80f), "заметка", yellow, nm = "rpr-n$page"),
        ImageAnnotation(page, 300f, 250f, 200f, 150f, 30f, V11.jpegImage(), nm = "rpr-j$page"),
        ImageAnnotation(page, 420f, 470f, 120f, 90f, 0f, V11.pngLikeImage(), nm = "rpr-p$page"),
    )

    private fun annotated() = PdfAnnotationSync.sync(V11.base(), V11.ROTATIONS.indices.flatMap { marks(it) })

    // ------------------------------------------------------------------ clean

    @Test fun cleanFromXrefStreamsAndObjStm() {
        for (mode in PdfGen.Mode.values()) {
            val src = PdfGen.sample().build(mode, if (mode == PdfGen.Mode.CLASSIC) emptySet() else PdfGen.COMPRESSIBLE)
            val out = PdfRewriter.clean(src)
            val s = String(out, Charsets.ISO_8859_1)
            assertEquals(1, V11.count(out, "\nxref\n")); assertEquals(1, V11.count(out, "%%EOF"))
            assertFalse(s.contains("/ObjStm")); assertFalse(s.contains("/XRef")); assertFalse(s.substringAfterLast("trailer").contains("/Prev"))
            val d = PdfDocument(out)
            assertFalse("xref читается без восстановления", d.repaired)
            assertEquals(PdfDocument(src).pages().size, d.pages().size)
            assertEquals(PdfOutlineReader.read(src), PdfOutlineReader.read(out))
            // /ID сохранён
            val id = d.resolve(d.trailer["ID"]) as PdfArray
            assertEquals("00112233445566778899AABBCCDDEEFF", (id.items[0] as PdfString).bytes.joinToString("") { String.format("%02X", it) })
            // наследуемые атрибуты и /Rotate те же
            assertEquals(PdfDocument(src).pages().map { it.rotate }, d.pages().map { it.rotate })
            // в образце нарочно есть цикл в оглавлении (qpdf предупреждает) — внешние проверки на файле без него
            V11.externalCheck(PdfRewriter.clean(V11.base(mode)), "clean-$mode")
        }
    }

    /** FR-63: удалённое фото (маркер в байтах JPEG) после чистой перезаписи не извлекается. */
    @Test fun cleanDropsOldRevisions() {
        val base = V11.base(PdfGen.Mode.XREF_STREAM)
        val photo = ImageAnnotation(0, 300f, 250f, 200f, 150f, 0f, V11.jpegImage(200, 150, 0x00FF00, marker = "SECRET-PHOTO-42"), nm = "rpr-del")
        val keep = InkAnnotation(1, listOf(listOf(PtPoint(10f, 10f), PtPoint(90f, 90f))), blue, 2f, nm = "rpr-keep")
        val s1 = PdfAnnotationSync.sync(base, listOf(photo, keep))
        val s2 = PdfAnnotationSync.sync(s1, listOf(keep))
        assertEquals(1, V11.count(s2, "SECRET-PHOTO-42"))
        val c = PdfRewriter.clean(s2)
        assertEquals(0, V11.count(c, "SECRET-PHOTO-42"))
        assertTrue("меньше: ${c.size} < ${s2.size}", c.size < s2.size)
        assertEquals(listOf("rpr-keep"), PdfOwnAnnotations.read(c).map { it.nm })
        assertEquals(4, PdfDocument(c).pages().size)
        assertEquals(1, PdfOutlineReader.read(c).size)
        // чистая перезапись идемпотентна по содержимому
        assertEquals(c.size, PdfRewriter.clean(c).size)
        V11.externalCheck(c, "clean-del")
    }

    @Test fun encryptedIsRefused() {
        val enc = V11.gen().build(PdfGen.Mode.CLASSIC, trailerExtra = "/Encrypt << /Filter /Standard >>")
        try { PdfRewriter.clean(enc); fail() } catch (e: PdfFormatException) { assertTrue(e.message!!, e.message!!.contains("паролем")) }
        try { PdfFlattener.flatten(enc); fail() } catch (e: PdfFormatException) { assertTrue(e.message!!, e.message!!.contains("Сплющить файл с паролем нельзя")) }
    }

    // ------------------------------------------------------------------ flatten

    @Test fun flattenStructure() {
        val src = annotated()
        val r = PdfFlattener.flattenWithReport(src)
        val f = r.bytes
        assertEquals(0, r.keptNoAp); assertFalse(r.formKept)
        val d = PdfDocument(f)
        for (p in 0 until 4) {
            val types = V11.annots(f, p).map { it["Subtype"].asName() }
            for (t in listOf("Ink", "Highlight", "Stamp", "Square")) assertFalse("стр. $p: $t", t in types)
            assertEquals("стр. $p: /Text наша осталась", 1, V11.annots(f, p).count { V11.nm(f, it) == "rpr-n$p" })
            val page = d.pages()[p]
            val contents = d.resolve(page.dict["Contents"]) as PdfArray
            val streams = contents.items.map { String(PdfFilters.decode(d.resolve(it) as PdfStream, d::resolve), Charsets.ISO_8859_1) }
            assertEquals("q\n", streams.first()); assertEquals("\nQ\n", streams[streams.size - 2])
            assertTrue(streams.last(), Regex("q [-0-9. ]+ cm /Fx\\d+ Do Q").containsMatchIn(streams.last()))
            // ресурсы скопированы в страницу (раньше были унаследованы) и шрифт не потерян
            val res = d.resolve(page.dict["Resources"]) as com.rassul.pdfreader.core.pdf.PdfDict
            assertTrue(res["Font"] != null); assertTrue(res["XObject"] != null)
        }
        assertEquals("Link на месте", 1, V11.annots(f, 0).count { it["Subtype"].asName() == "Link" })
        assertEquals("чужой /Text на месте", 1, V11.annots(f, 0).count { V11.nm(f, it) == "other-1" })
        assertEquals(1, V11.count(f, "\nxref\n"))
        V11.externalCheck(f, "flatten")
    }

    /** Сплющенная страница выглядит как исходная с аннотациями (PyMuPDF). */
    @Test fun flattenRendersSame() {
        val src = annotated()
        val f = PdfFlattener.flatten(src)
        val diff = V11.renderDiff(src, f, 1.0)
        assertEquals(4, diff.size)
        for ((i, dd) in diff.withIndex()) {
            val (max, count) = dd
            // 600×800 = 480 000 пикселей; допускаем сглаживание краёв (≤ 0,2 %)
            assertTrue("стр. $i: отличающихся пикселей $count (max $max)", count <= 960)
        }
        // фото есть и там, и там: центр JPEG — красный
        val px = V11.pixel(f, 1, 300.0, 250.0)
        assertTrue(px.joinToString(), px[0] > 230 && px[1] < 30 && px[2] < 30)
    }

    /** JPEG и PNG с альфой видны после записи (рендер PyMuPDF). */
    @Test fun photosAreVisible() {
        val s = annotated()
        for (p in 0 until 4) {
            val red = V11.pixel(s, p, 300.0, 250.0)
            assertTrue("стр. $p JPEG: ${red.joinToString()}", red[0] > 230 && red[1] < 30 && red[2] < 30)
            val opaque = V11.pixel(s, p, 420.0 - 30.0, 470.0)
            assertTrue("стр. $p PNG непрозрачная половина: ${opaque.joinToString()}", opaque[0] < 30 && opaque[1] < 30 && opaque[2] > 230)
            val clear = V11.pixel(s, p, 420.0 + 30.0, 470.0)
            assertTrue("стр. $p PNG прозрачная половина: ${clear.joinToString()}", clear.all { it > 240 })
        }
    }

    private fun custom(annots: String, extra: Map<Int, String> = emptyMap(), catalogExtra: String = ""): ByteArray {
        val g = PdfGen()
        g.obj(1, "<< /Type /Catalog /Pages 2 0 R $catalogExtra >>")
        g.obj(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
        g.obj(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 400 400] /Contents 4 0 R /Annots [$annots] >>")
        g.stream(4, "", "0.9 0.9 0.9 rg 0 0 50 50 re f\n".toByteArray())
        g.stream(5, "/Type /XObject /Subtype /Form /BBox [0 0 100 100]", "1 0 0 rg 0 0 100 100 re f\n".toByteArray())
        g.stream(6, "/Type /XObject /Subtype /Form /BBox [0 0 1 1]", ByteArray(0))
        g.stream(7, "/Type /XObject /Subtype /Form /BBox [0 0 100 0]", "0 0 1 RG 0 0 m 100 0 l S\n".toByteArray())
        for ((n, b) in extra) g.obj(n, b)
        return g.build(PdfGen.Mode.CLASSIC)
    }

    /** /CA 0.5, красный штамп на белом → (255, 128, 128) ±2 (math-review-v11, «Сплющивание»). */
    @Test fun flattenOpacityAndFlags() {
        val src = custom("10 0 R 11 0 R 12 0 R 13 0 R 14 0 R", mapOf(
            10 to "<< /Type /Annot /Subtype /Stamp /Rect [100 100 200 200] /CA 0.5 /AP << /N 5 0 R >> /Popup 14 0 R >>",
            11 to "<< /Type /Annot /Subtype /Square /Rect [250 250 300 300] /F 2 /AP << /N 5 0 R >> >>",
            12 to "<< /Type /Annot /Subtype /Square /Rect [250 100 300 150] /F 32 /AP << /N 5 0 R >> >>",
            13 to "<< /Type /Annot /Subtype /Square /Rect [10 300 60 350] /F 24 /AP << /N 5 0 R >> >>",
            14 to "<< /Type /Annot /Subtype /Popup /Rect [300 300 390 390] /Parent 10 0 R >>",
        ))
        val r = PdfFlattener.flattenWithReport(src)
        val left = V11.annots(r.bytes, 0)
        assertEquals("остался только NoZoom|NoRotate", listOf(24), left.map { (it["F"] as com.rassul.pdfreader.core.pdf.PdfNum).int })
        assertEquals(1, r.keptNoAp)
        val px = V11.pixel(r.bytes, 0, 150.0, 400.0 - 150.0)
        assertEquals(255, px[0]); assertEquals(128.0, px[1].toDouble(), 2.0); assertEquals(128.0, px[2].toDouble(), 2.0)
        // скрытые не нарисованы
        assertTrue(V11.pixel(r.bytes, 0, 275.0, 400.0 - 275.0).all { it > 250 })
        assertTrue(V11.pixel(r.bytes, 0, 275.0, 400.0 - 125.0).all { it > 250 })
        V11.externalCheck(r.bytes, "flatten-ca")
    }

    @Test fun flattenStatesNoApAndDegenerate() {
        val src = custom("10 0 R 11 0 R 12 0 R 13 0 R", mapOf(
            // словарь состояний: рисуется N[/AS]
            10 to "<< /Type /Annot /Subtype /Square /Rect [100 100 200 200] /AS /On /AP << /N << /On 5 0 R /Off 6 0 R >> >> >>",
            11 to "<< /Type /Annot /Subtype /Circle /Rect [250 250 300 300] >>", // без /AP — остаётся
            12 to "<< /Type /Annot /Subtype /Square /Rect [250 100 300 150] /AP << /N << /On 5 0 R >> >> >>", // нет /AS — остаётся
            13 to "<< /Type /Annot /Subtype /Line /Rect [10 300 110 302] /AP << /N 7 0 R >> >>",
        ))
        val r = PdfFlattener.flattenWithReport(src)
        assertEquals(listOf("Circle", "Square"), V11.annots(r.bytes, 0).map { it["Subtype"].asName() })
        assertEquals(2, r.keptNoAp)
        val px = V11.pixel(r.bytes, 0, 150.0, 250.0)
        assertTrue(px.joinToString(), px[0] > 250 && px[1] < 5)
        V11.externalCheck(r.bytes, "flatten-states")
    }

    @Test fun flattenForms() {
        // у всех виджетов есть /AP → форма сплющивается, /AcroForm удаляется
        val ok = custom("10 0 R", mapOf(
            10 to "<< /Type /Annot /Subtype /Widget /FT /Btn /T (cb) /Rect [100 100 200 200] /AS /Yes /AP << /N << /Yes 5 0 R >> >> >>",
            20 to "<< /Fields [10 0 R] >>",
        ), "/AcroForm 20 0 R")
        val r1 = PdfFlattener.flattenWithReport(ok)
        assertFalse(r1.formKept)
        assertTrue(V11.annots(r1.bytes, 0).isEmpty())
        assertTrue(PdfDocument(r1.bytes).catalog!!["AcroForm"] == null)
        // текстовое поле без /AP → форма целиком остаётся полями
        val bad = custom("10 0 R 11 0 R", mapOf(
            10 to "<< /Type /Annot /Subtype /Widget /FT /Btn /T (cb) /Rect [100 100 200 200] /AS /Yes /AP << /N << /Yes 5 0 R >> >> >>",
            11 to "<< /Type /Annot /Subtype /Widget /FT /Tx /T (t) /Rect [10 300 200 320] >>",
            20 to "<< /Fields [10 0 R 11 0 R] >>",
        ), "/AcroForm 20 0 R")
        val r2 = PdfFlattener.flattenWithReport(bad)
        assertTrue(r2.formKept)
        assertEquals(2, V11.annots(r2.bytes, 0).size)
        assertTrue(PdfDocument(r2.bytes).catalog!!["AcroForm"] != null)
        // поле подписи → форма остаётся
        val sig = custom("10 0 R", mapOf(
            10 to "<< /Type /Annot /Subtype /Widget /FT /Sig /T (s) /Rect [100 100 200 200] /AP << /N 5 0 R >> >>",
            20 to "<< /Fields [10 0 R] >>",
        ), "/AcroForm 20 0 R")
        assertTrue(PdfFlattener.flattenWithReport(sig).formKept)
    }

    /** Без пометок: страницы не трогаются, но результат — всё равно чистая перезапись. */
    @Test fun flattenWithoutAnnotsIsClean() {
        val base = V11.base(PdfGen.Mode.HYBRID)
        val f = PdfFlattener.flatten(base)
        assertEquals(1, V11.count(f, "%%EOF"))
        assertEquals(V11.annots(base, 0).size - 1, V11.annots(f, 0).size) // чужой /Square с /AP сплющен
        V11.externalCheck(f, "flatten-plain")
    }
}

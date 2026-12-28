package com.rassul.pdfreader.core.v11

import com.rassul.pdfreader.core.annot.Annotation
import com.rassul.pdfreader.core.annot.HighlightAnnotation
import com.rassul.pdfreader.core.annot.ImageAnnotation
import com.rassul.pdfreader.core.annot.InkAnnotation
import com.rassul.pdfreader.core.annot.NoteAnnotation
import com.rassul.pdfreader.core.annot.PtPoint
import com.rassul.pdfreader.core.annot.PtRect
import com.rassul.pdfreader.core.pdf.PdfAnnotationSync
import com.rassul.pdfreader.core.pdf.PdfAnnotationWriter
import com.rassul.pdfreader.core.pdf.PdfArray
import com.rassul.pdfreader.core.pdf.PdfDocument
import com.rassul.pdfreader.core.pdf.PdfFormatException
import com.rassul.pdfreader.core.pdf.PdfGen
import com.rassul.pdfreader.core.pdf.PdfOwnAnnotations
import com.rassul.pdfreader.core.pdf.PdfRef
import com.rassul.pdfreader.core.pdf.PdfStream
import com.rassul.pdfreader.core.pdf.asName
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** FR-43/45/55/56: запись /NM и /Stamp, read∘sync, замена/удаление по /NM, переиспользование изображения. */
class SyncReadTest {
    private val blue = 0xFF2040FF.toInt()
    private val yellow = 0xFFFFEB3B.toInt()
    private val halfRed = 0x80E53935.toInt()

    private fun session(page: Int, theta: Float, tag: String): List<Annotation> = listOf(
        InkAnnotation(page, listOf(listOf(PtPoint(100f, 100f), PtPoint(150.25f, 120.5f), PtPoint(200f, 90f)), listOf(PtPoint(300f, 300f))), blue, 3f, 0.5f, nm = "rpr-ink-$tag"),
        HighlightAnnotation(page, listOf(PtRect(100f, 50f, 300f, 62f), PtRect(100f, 70f, 250.5f, 82f)), yellow, "Текст", nm = "rpr-hl-$tag"),
        HighlightAnnotation(page, listOf(PtRect(10f, 500f, 90f, 512f)), halfRed, nm = "rpr-hl2-$tag"),
        NoteAnnotation(page, PtPoint(400f, 200f), "Заметка ✓", halfRed, nm = "rpr-note-$tag"),
        ImageAnnotation(page, 300f, 250f, 200f, 150f, theta, V11.jpegImage(), nm = "rpr-jpg-$tag"),
        ImageAnnotation(page, 250f, 400f, 80f, 60f, (theta + 95.5f) % 360f, V11.pngLikeImage(), opacity = 0.75f, nm = "rpr-png-$tag"),
    )

    private fun near(msg: String, a: Float, b: Float, tol: Float = 0.01f) = assertEquals(msg, a, b, tol)

    /** Сверка модели с прочитанной (допуски math-review-v11: ±0,01 pt, ±0,01°). */
    private fun assertSameModel(want: Annotation, have: Annotation) {
        assertEquals(want.nm, have.nm); assertEquals(want.pageIndex, have.pageIndex)
        when (want) {
            is InkAnnotation -> {
                have as InkAnnotation
                assertEquals(want.strokes.size, have.strokes.size)
                for (i in want.strokes.indices) for (j in want.strokes[i].indices) {
                    near("ink x", want.strokes[i][j].x, have.strokes[i][j].x); near("ink y", want.strokes[i][j].y, have.strokes[i][j].y)
                }
                near("w", want.widthPt, have.widthPt); assertEquals(want.color, have.color); near("op", want.opacity, have.opacity, 1e-3f)
            }
            is HighlightAnnotation -> {
                have as HighlightAnnotation
                assertEquals(want.rects.size, have.rects.size)
                for (i in want.rects.indices) {
                    val a = want.rects[i]; val b = have.rects[i]
                    near("l", a.left, b.left); near("t", a.top, b.top); near("r", a.right, b.right); near("b", a.bottom, b.bottom)
                }
                assertEquals(Integer.toHexString(want.color), Integer.toHexString(have.color)); assertEquals(want.text, have.text)
            }
            is NoteAnnotation -> {
                have as NoteAnnotation
                near("x", want.at.x, have.at.x); near("y", want.at.y, have.at.y); assertEquals(want.text, have.text)
                assertEquals(Integer.toHexString(want.color), Integer.toHexString(have.color))
            }
            is ImageAnnotation -> {
                have as ImageAnnotation
                near("cx", want.centerX, have.centerX); near("cy", want.centerY, have.centerY)
                near("w", want.widthPt, have.widthPt); near("h", want.heightPt, have.heightPt)
                near("θ", want.rotationDeg, have.rotationDeg); near("op", want.opacity, have.opacity, 1e-3f)
                assertEquals(want.image.widthPx, have.image.widthPx); assertEquals(want.image.heightPx, have.image.heightPx)
                if (want.image.jpeg != null) assertArrayEquals(want.image.jpeg, have.image.jpeg)
                else { assertArrayEquals(want.image.rgb, have.image.rgb); assertArrayEquals(want.image.alpha, have.image.alpha) }
                assertNotNull(have.image.sourceObj)
            }
        }
    }

    @Test fun roundTripAllTypesAllRotations() {
        for (mode in PdfGen.Mode.values()) {
            val base = V11.base(mode)
            for (th in floatArrayOf(0f, 30f, 271.25f)) {
                val list = V11.ROTATIONS.indices.flatMap { session(it, th, "$it") }
                val out = PdfAnnotationSync.sync(base, list)
                val back = PdfOwnAnnotations.read(out).associateBy { it.nm }
                assertEquals("$mode θ$th", list.size, back.size)
                for (a in list) assertSameModel(a, back[a.nm] ?: error("нет ${a.nm}"))
                // и через v1-путь append — те же /NM
                val viaAppend = PdfOwnAnnotations.read(PdfAnnotationWriter.append(base, list)).associateBy { it.nm }
                for (a in list) assertSameModel(a, viaAppend[a.nm]!!)
            }
        }
    }

    @Test fun stampStructure() {
        val a = ImageAnnotation(1, 300f, 250f, 200f, 150f, 30f, V11.jpegImage(), nm = "rpr-s1")
        val out = PdfAnnotationSync.sync(V11.base(), listOf(a))
        val d = PdfDocument(out)
        val st = V11.annots(out, 1).single()
        assertEquals("Stamp", st["Subtype"].asName())
        assertEquals("RprPhoto", st["Name"].asName())
        assertEquals("rpr-s1", V11.nm(out, st))
        assertEquals(4, (st["F"] as com.rassul.pdfreader.core.pdf.PdfNum).int)
        assertArrayEquals(PhotoPdfGeometryTest.d(145, 195, 375, 445), d.box(st["Rect"]), 0.0) // R90 θ30, вариант B
        val n = d.resolve((d.resolve(st["AP"]) as com.rassul.pdfreader.core.pdf.PdfDict)["N"]) as PdfStream
        assertArrayEquals(d.box(st["Rect"]), d.box(n.dict["BBox"]), 0.0)
        val m = (n.dict["Matrix"] as PdfArray).items.map { (it as com.rassul.pdfreader.core.pdf.PdfNum).value }
        assertEquals(listOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0), m)
        assertEquals("q\n100 173.2051 -129.9038 75 274.9519 195.8975 cm\n/Im0 Do\nQ\n", String(n.rawBytes(), Charsets.ISO_8859_1))
        val img = d.resolve(((d.resolve(n.dict["Resources"]) as com.rassul.pdfreader.core.pdf.PdfDict)["XObject"] as com.rassul.pdfreader.core.pdf.PdfDict)["Im0"]) as PdfStream
        assertEquals("DCTDecode", img.dict["Filter"].asName()); assertEquals("DeviceRGB", img.dict["ColorSpace"].asName())
        assertArrayEquals(a.image.jpeg, img.rawBytes())
        // PNG с альфой: Flate + /SMask DeviceGray
        val p = PdfAnnotationSync.sync(V11.base(), listOf(a.copy(image = V11.pngLikeImage(), nm = "rpr-s2", opacity = 0.5f)))
        val dp = PdfDocument(p)
        val sp = V11.annots(p, 1).single()
        val np = dp.resolve((dp.resolve(sp["AP"]) as com.rassul.pdfreader.core.pdf.PdfDict)["N"]) as PdfStream
        assertTrue(String(np.rawBytes(), Charsets.ISO_8859_1).startsWith("q\n/GS0 gs\n"))
        val res = dp.resolve(np.dict["Resources"]) as com.rassul.pdfreader.core.pdf.PdfDict
        val ip = dp.resolve((res["XObject"] as com.rassul.pdfreader.core.pdf.PdfDict)["Im0"]) as PdfStream
        assertEquals("FlateDecode", ip.dict["Filter"].asName())
        val sm = dp.resolve(ip.dict["SMask"]) as PdfStream
        assertEquals("DeviceGray", sm.dict["ColorSpace"].asName()); assertEquals("FlateDecode", sm.dict["Filter"].asName())
        assertTrue("в фото нет /CA аннотации (П7)", sp["CA"] == null)
    }

    @Test fun grayAndCmykJpeg() {
        val g = com.rassul.pdfreader.core.annot.EmbeddedImage(16, 8, jpeg = V11.jpeg(16, 8, 0x808080, gray = true))
        val out = PdfAnnotationSync.sync(V11.base(), listOf(ImageAnnotation(0, 300f, 250f, 160f, 80f, 0f, g, nm = "rpr-g")))
        val d = PdfDocument(out)
        val img = d.entries.keys.map { d.getObject(it) }.filterIsInstance<PdfStream>().single { it.dict["Subtype"].asName() == "Image" }
        assertEquals("DeviceGray", img.dict["ColorSpace"].asName())
        // CMYK Adobe: SOF с 4 компонентами + APP14 → /DeviceCMYK + /Decode
        val cmyk = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xEE.toByte(), 0, 14) + "Adobe".toByteArray() + ByteArray(7) +
            byteArrayOf(0xFF.toByte(), 0xC0.toByte(), 0, 20, 8, 0, 4, 0, 4, 4) + ByteArray(12) + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        val info = com.rassul.pdfreader.core.pdf.PdfImages.jpegInfo(cmyk)!!
        assertEquals(4, info.components); assertTrue(info.adobe)
        val b = com.rassul.pdfreader.core.pdf.PdfImages.build(com.rassul.pdfreader.core.annot.EmbeddedImage(4, 4, jpeg = cmyk))
        assertEquals("DeviceCMYK", b.image.dict["ColorSpace"].asName()); assertNotNull(b.image.dict["Decode"])
        try {
            PdfAnnotationSync.sync(V11.base(), listOf(ImageAnnotation(0, 300f, 250f, 10f, 10f, 0f, com.rassul.pdfreader.core.annot.EmbeddedImage(1, 1, jpeg = byteArrayOf(1, 2, 3)), nm = "rpr-bad")))
            fail("битый JPEG должен дать понятную ошибку")
        } catch (e: PdfFormatException) { assertTrue(e.message!!.contains("фото")) }
    }

    @Test fun unchangedReturnsSameArray() {
        val base = V11.base()
        assertSame(base, PdfAnnotationSync.sync(base, emptyList()))
        val s1 = PdfAnnotationSync.sync(base, V11.ROTATIONS.indices.flatMap { session(it, 30f, "$it") })
        val back = PdfOwnAnnotations.read(s1)
        assertSame("модель, прочитанная из файла, — без изменений", s1, PdfAnnotationSync.sync(s1, back))
        assertSame(s1, PdfAnnotationSync.sync(s1, back.reversed()))
        // пустой штрих не записывается и не порождает ревизию
        assertSame(s1, PdfAnnotationSync.sync(s1, back + InkAnnotation(0, listOf(emptyList()), blue, 2f, nm = "rpr-empty")))
    }

    /** D1: каждый раз «снимок + одно обновление» — размер не растёт; в обновлении одна ревизия. */
    @Test fun repeatedSyncDoesNotGrow() {
        val base = V11.base()
        val img = V11.jpegImage(320, 240, 0x00FF00, marker = "MARK-GROW")
        var list = listOf<Annotation>(ImageAnnotation(0, 300f, 250f, 200f, 150f, 0f, img, nm = "rpr-g1"),
            InkAnnotation(0, listOf(listOf(PtPoint(10f, 10f), PtPoint(50f, 50f))), blue, 2f, nm = "rpr-g2"))
        val s1 = PdfAnnotationSync.sync(base, list)
        list = list.map { if (it is ImageAnnotation) it.copy(centerX = 310f, rotationDeg = 15f) else it }
        val s2 = PdfAnnotationSync.sync(base, list)
        val s3 = PdfAnnotationSync.sync(base, list)
        assertTrue("|s2−s1| ≤ 1 КБ: ${s1.size} ${s2.size}", Math.abs(s2.size - s1.size) <= 1024)
        assertEquals(s2.size, s3.size)
        for (s in listOf(s1, s2, s3)) {
            assertEquals(1, V11.count(s, "MARK-GROW"))
            assertEquals("одна ревизия поверх снимка", V11.count(base, "%%EOF") + 1, V11.count(s, "%%EOF"))
        }
    }

    /** FR-45: запись A, затем A' с тем же /NM → ровно одна аннотация, и это A'; чужие на месте. */
    @Test fun replaceAndDeleteByNm() {
        val base = V11.base()
        val a = InkAnnotation(0, listOf(listOf(PtPoint(100f, 100f), PtPoint(200f, 200f))), blue, 2f, nm = "rpr-A")
        val b = NoteAnnotation(0, PtPoint(50f, 50f), "b", yellow, nm = "rpr-B")
        val s1 = PdfAnnotationSync.sync(base, listOf(a, b))
        val a2 = a.copy(strokes = listOf(listOf(PtPoint(110f, 100f), PtPoint(210f, 220f))))
        val s2 = PdfAnnotationSync.sync(s1, listOf(a2, b))
        val ann = V11.annots(s2, 0)
        assertEquals(1, ann.count { V11.nm(s2, it) == "rpr-A" })
        val readA = PdfOwnAnnotations.read(s2).single { it.nm == "rpr-A" } as InkAnnotation
        assertEquals(110f, readA.strokes[0][0].x, 0.01f)
        assertTrue("чужие на месте", ann.map { V11.nm(s2, it) }.containsAll(listOf("other-sq", "other-1")))
        assertEquals("Link остался", 1, ann.count { it["Subtype"].asName() == "Link" })
        // неизменённая b осталась тем же объектом
        val refB1 = (PdfDocument(s1).let { d -> (d.resolve(d.pages()[0].dict["Annots"]) as PdfArray).items }).first { V11.nm(s1, PdfDocument(s1).resolve(it) as com.rassul.pdfreader.core.pdf.PdfDict) == "rpr-B" }
        val refB2 = (PdfDocument(s2).let { d -> (d.resolve(d.pages()[0].dict["Annots"]) as PdfArray).items }).first { V11.nm(s2, PdfDocument(s2).resolve(it) as com.rassul.pdfreader.core.pdf.PdfDict) == "rpr-B" }
        assertEquals(refB1, refB2)
        // удаление
        val s3 = PdfAnnotationSync.sync(s2, listOf(b))
        assertEquals(listOf("rpr-B"), PdfOwnAnnotations.read(s3).map { it.nm })
        assertEquals(4, V11.annots(s3, 0).size) // other-sq, link, other-1, B
        // перенос на другую страницу по тому же /NM
        val s4 = PdfAnnotationSync.sync(s3, listOf(b.copy(pageIndex = 2)))
        assertEquals(listOf(2), PdfOwnAnnotations.read(s4).map { it.pageIndex })
        assertEquals(3, V11.annots(s4, 0).size)
    }

    /** FR-55: при перемещении изображение не пишется повторно (sourceObj), один объект /Image на файл. */
    @Test fun imageReused() {
        val base = V11.base()
        val img = V11.jpegImage(128, 96, 0xFF0000, marker = "MARK-REUSE")
        val s1 = PdfAnnotationSync.sync(base, listOf(ImageAnnotation(0, 300f, 250f, 200f, 150f, 0f, img, nm = "rpr-r1")))
        assertEquals(1, V11.imageObjects(s1))
        val read = PdfOwnAnnotations.read(s1).single() as ImageAnnotation
        val src = read.image.sourceObj!!
        val moved = read.copy(centerX = 200f, rotationDeg = 45f, widthPt = 100f, heightPt = 75f)
        val copy2 = read.copy(nm = "rpr-r2", pageIndex = 1) // то же изображение на другой странице
        val s2 = PdfAnnotationSync.sync(s1, listOf(moved, copy2))
        assertEquals(1, V11.count(s2, "MARK-REUSE"))
        assertEquals(1, V11.imageObjects(s2))
        val back = PdfOwnAnnotations.read(s2).associateBy { it.nm }
        assertEquals(src, (back["rpr-r2"] as ImageAnnotation).image.sourceObj)
        assertEquals(45f, (back["rpr-r1"] as ImageAnnotation).rotationDeg, 0.01f)
        // одно и то же новое изображение у двух фото в одном вызове — записывается один раз
        val one = V11.pngLikeImage()
        val s3 = PdfAnnotationSync.sync(base, listOf(ImageAnnotation(0, 100f, 100f, 40f, 30f, 0f, one, nm = "rpr-x1"), ImageAnnotation(1, 100f, 100f, 40f, 30f, 0f, one, nm = "rpr-x2")))
        assertEquals(2, V11.imageObjects(s3)) // изображение + его /SMask
        // чистая перезапись: тоже один раз
        assertEquals(1, V11.count(com.rassul.pdfreader.core.pdf.PdfRewriter.clean(s2), "MARK-REUSE"))
    }

    @Test fun stripOnlyOwn() {
        val base = V11.base()
        assertSame(base, PdfOwnAnnotations.strip(base))
        val s1 = PdfAnnotationSync.sync(base, V11.ROTATIONS.indices.flatMap { session(it, 0f, "$it") })
        val st = PdfOwnAnnotations.strip(s1)
        assertTrue(PdfOwnAnnotations.read(st).isEmpty())
        assertEquals(listOf("other-sq", null, "other-1"), V11.annots(st, 0).map { V11.nm(st, it) })
        for (p in 1..3) assertTrue(V11.annots(st, p).isEmpty())
        assertSame(st, PdfOwnAnnotations.strip(st))
    }

    /** Отредактированное в Acrobat фото: сдвинут только /Rect → читаем по AA (П5), ключ /RprGeom игнорируется. */
    @Test fun movedByOtherViewer() {
        val s1 = PdfAnnotationSync.sync(V11.base(), listOf(ImageAnnotation(0, 300f, 250f, 200f, 150f, 0f, V11.jpegImage(), nm = "rpr-m")))
        val d = PdfDocument(s1)
        val ref = (d.resolve(d.pages()[0].dict["Annots"]) as PdfArray).items.last() as PdfRef
        val txt = String(s1, Charsets.ISO_8859_1)
        val objAt = txt.lastIndexOf("${ref.num} 0 obj")
        val patched = txt.substring(0, objAt) + txt.substring(objAt).replaceFirst("/Rect [210 495 410 645]", "/Rect [220 500 420 650]")
        assertTrue(patched != txt)
        val back = PdfOwnAnnotations.read(patched.toByteArray(Charsets.ISO_8859_1)).single() as ImageAnnotation
        assertEquals(310f, back.centerX, 0.01f); assertEquals(245f, back.centerY, 0.01f)
    }

    @Test fun badPageAndEncrypted() {
        try { PdfAnnotationSync.sync(V11.base(), listOf(NoteAnnotation(9, PtPoint(1f, 1f), "x", yellow))); fail() } catch (e: PdfFormatException) { assertTrue(e.message!!.contains("Страница 10")) }
        val enc = V11.gen().build(PdfGen.Mode.CLASSIC, trailerExtra = "/Encrypt << /Filter /Standard >>")
        try { PdfAnnotationSync.sync(enc, listOf(NoteAnnotation(0, PtPoint(1f, 1f), "x", yellow))); fail() } catch (e: PdfFormatException) { assertTrue(e.message!!.contains("пароле")) }
    }

    @Test fun externalParsersAcceptSync() {
        val s1 = PdfAnnotationSync.sync(V11.base(PdfGen.Mode.XREF_STREAM), V11.ROTATIONS.indices.flatMap { session(it, 30f, "$it") })
        V11.externalCheck(s1, "sync")
        V11.externalCheck(PdfOwnAnnotations.strip(s1), "strip")
    }
}

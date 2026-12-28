package com.rassul.pdfreader.core.pdf

import com.rassul.pdfreader.core.annot.AnnotNames
import com.rassul.pdfreader.core.annot.Annotation
import com.rassul.pdfreader.core.annot.Argb
import com.rassul.pdfreader.core.annot.HighlightAnnotation
import com.rassul.pdfreader.core.annot.ImageAnnotation
import com.rassul.pdfreader.core.annot.InkAnnotation
import com.rassul.pdfreader.core.annot.NoteAnnotation
import com.rassul.pdfreader.core.annot.PtPoint
import com.rassul.pdfreader.core.annot.PtRect

/**
 * v1.1: чтение, удаление и синхронизация НАШИХ аннотаций (/NM с префиксом AnnotNames.PREFIX),
 * FR-43/45/56. Обратное преобразование PDF → страница — PageGeometry.toPage (math-review-v11 №4).
 */
internal object OwnAnnotationsImpl {

    /** Допуск «то же содержимое» для координат, pt: пишем 4 знака (ошибка ≤ 5e-5), запас на float. */
    private const val EPS_PT = 0.01
    private const val EPS_DEG = 0.01
    private const val EPS_K = 1e-3

    /** Наша аннотация в /Annots страницы. [item] — элемент массива (обычно ссылка). */
    class Own(val pageIndex: Int, val item: PdfObj, val dict: PdfDict, val nm: String)

    fun nmOf(doc: PdfDocument, d: PdfDict): String? = (doc.resolve(d["NM"]) as? PdfString)?.let { PdfText.decode(it.bytes) }

    fun annotItems(doc: PdfDocument, page: PageInfo): List<PdfObj> = (doc.resolve(page.dict["Annots"]) as? PdfArray)?.items ?: emptyList()

    fun ownOnPage(doc: PdfDocument, page: PageInfo): List<Own> = annotItems(doc, page).mapNotNull { item ->
        val d = doc.resolve(item) as? PdfDict ?: return@mapNotNull null
        val nm = nmOf(doc, d) ?: return@mapNotNull null
        if (AnnotNames.isOwn(nm)) Own(page.index, item, d, nm) else null
    }

    private fun open(pdf: ByteArray, what: String): PdfDocument {
        val doc = openDocument(pdf)
        if (doc.isEncrypted) throw PdfFormatException("Файл защищён паролем: $what нельзя")
        return doc
    }

    // =========================================================== read

    fun read(pdf: ByteArray): List<Annotation> {
        val doc = open(pdf, "прочитать пометки")
        val out = ArrayList<Annotation>()
        for (page in doc.pages()) {
            val g = PageGeometry.of(page)
            val seen = HashSet<String>()
            for (o in ownOnPage(doc, page)) {
                if (!seen.add(o.nm)) continue // дубликат /NM — берём первую
                val a = try { toModel(doc, o, g) } catch (e: RuntimeException) { null } catch (e: PdfFormatException) { null }
                if (a != null) out.add(a)
            }
        }
        return out
    }

    fun toModel(doc: PdfDocument, o: Own, g: PageGeometry): Annotation? {
        val d = o.dict
        return when (doc.resolve(d["Subtype"]).asName()) {
            "Ink" -> ink(doc, o, g)
            "Highlight" -> highlight(doc, o, g)
            "Text" -> note(doc, o, g)
            "Stamp" -> photo(doc, o, g)
            else -> null
        }
    }

    private fun num(doc: PdfDocument, o: PdfObj?): Double? = doc.resolve(o).asNum()

    /** /C (§12.5.2 табл. 164): 1 — серый, 3 — RGB; иное → чёрный. Альфа задаётся отдельно. */
    private fun color(doc: PdfDocument, d: PdfDict, alpha: Int): Argb {
        val c = (doc.resolve(d["C"]) as? PdfArray)?.items?.map { num(doc, it) ?: 0.0 } ?: emptyList()
        fun ch(v: Double) = Math.round(v.coerceIn(0.0, 1.0) * 255).toInt()
        val (r, gg, b) = when (c.size) {
            1 -> Triple(ch(c[0]), ch(c[0]), ch(c[0]))
            3 -> Triple(ch(c[0]), ch(c[1]), ch(c[2]))
            else -> Triple(0, 0, 0)
        }
        return ((alpha and 0xFF) shl 24) or (r shl 16) or (gg shl 8) or b
    }

    private fun ca(doc: PdfDocument, d: PdfDict): Double = (num(doc, d["CA"]) ?: 1.0).coerceIn(0.0, 1.0)

    private fun pt(g: PageGeometry, x: Double, y: Double): PtPoint = g.toPage(x, y).let { PtPoint(it[0].toFloat(), it[1].toFloat()) }

    /** Прямоугольник PDF → страница (через противоположные углы, нормализация). */
    private fun rectToPage(g: PageGeometry, x0: Double, y0: Double, x1: Double, y1: Double): PtRect {
        val a = g.toPage(x0, y0); val b = g.toPage(x1, y1)
        return PtRect(minOf(a[0], b[0]).toFloat(), minOf(a[1], b[1]).toFloat(), maxOf(a[0], b[0]).toFloat(), maxOf(a[1], b[1]).toFloat())
    }

    /** /Ink (§12.5.6.13 табл. 182): /InkList, /BS /W (§12.5.4 табл. 166, по умолчанию 1), /C, /CA. */
    private fun ink(doc: PdfDocument, o: Own, g: PageGeometry): InkAnnotation? {
        val d = o.dict
        val list = doc.resolve(d["InkList"]) as? PdfArray ?: return null
        val strokes = list.items.mapNotNull { s ->
            val arr = (doc.resolve(s) as? PdfArray)?.items ?: return@mapNotNull null
            val v = arr.map { num(doc, it) ?: return null }
            if (v.size < 2) return@mapNotNull null
            (0 until v.size / 2).map { pt(g, v[2 * it], v[2 * it + 1]) }
        }
        if (strokes.isEmpty()) return null
        val w = num(doc, doc.resolve(d["BS"]).asDict()?.get("W")) ?: 1.0
        return InkAnnotation(o.pageIndex, strokes, color(doc, d, 0xFF), w.toFloat(), ca(doc, d).toFloat(), o.nm)
    }

    /** Альфа цвета маркера по /CA (обращение записи: 0.35 = «непрозрачный цвет», AnnotationWriterImpl). */
    private fun highlightAlpha(ca: Double): Int =
        if (Math.abs(ca - AnnotationWriterImpl.DEFAULT_HIGHLIGHT_CA) < 5e-4 || ca >= 1.0) 0xFF else Math.round(ca * 255).toInt().coerceIn(1, 254)

    /** /Highlight (§12.5.6.10 табл. 179): прямоугольник строки = оболочка 4 точек каждой группы /QuadPoints. */
    private fun highlight(doc: PdfDocument, o: Own, g: PageGeometry): HighlightAnnotation? {
        val d = o.dict
        val q = (doc.resolve(d["QuadPoints"]) as? PdfArray)?.items?.map { num(doc, it) ?: return null } ?: return null
        if (q.size < 8) return null
        val rects = (0 until q.size / 8).map { k ->
            val xs = (0 until 4).map { q[8 * k + 2 * it] }; val ys = (0 until 4).map { q[8 * k + 2 * it + 1] }
            rectToPage(g, xs.min(), ys.min(), xs.max(), ys.max())
        }
        val text = (doc.resolve(d["Contents"]) as? PdfString)?.let { PdfText.decode(it.bytes) } ?: ""
        return HighlightAnnotation(o.pageIndex, rects, color(doc, d, highlightAlpha(ca(doc, d))), text, o.nm)
    }

    /** /Text (§12.5.6.4 табл. 172): положение — левый верхний угол /Rect на странице, /Contents, /C + /CA. */
    private fun note(doc: PdfDocument, o: Own, g: PageGeometry): NoteAnnotation? {
        val d = o.dict
        val r = doc.box(d["Rect"]) ?: return null
        val pr = rectToPage(g, r[0], r[1], r[2], r[3])
        val text = (doc.resolve(d["Contents"]) as? PdfString)?.let { PdfText.decode(it.bytes) } ?: ""
        val ca = ca(doc, d)
        val alpha = if (ca >= 1.0) 0xFF else Math.round(ca * 255).toInt().coerceIn(1, 255)
        return NoteAnnotation(o.pageIndex, PtPoint(pr.left, pr.top), text, color(doc, d, alpha), o.nm)
    }

    /** Что нашлось в /AP фото: номер объекта изображения, итоговая матрица изображения AA, непрозрачность. */
    class PhotoAp(val imageNum: Int, val image: PdfStream, val aa: DoubleArray, val opacity: Double)

    /**
     * Разбор /AP /N фото: форма с /Resources /XObject; в её потоке ровно один «Do» изображения.
     * CTM изображения в пространстве формы = произведение операторов cm (с учётом q/Q, §8.4.2);
     * итог AA = CTM·Matrix·A (A — §12.5.5 по /BBox, /Matrix, /Rect; math-review-v11 №10, П5).
     */
    fun photoAp(doc: PdfDocument, d: PdfDict): PhotoAp? {
        val ap = doc.resolve(d["AP"]).asDict() ?: return null
        val form = doc.resolve(ap["N"]) as? PdfStream ?: return null // словарь состояний у фото не бывает
        val fd = form.dict
        val bbox = doc.box(fd["BBox"]) ?: return null
        val matrix = matrixOf(doc, fd["Matrix"]) ?: PhotoPdfGeometry.IDENTITY
        val rect = doc.box(d["Rect"]) ?: return null
        val a = PhotoPdfGeometry.appearanceA(bbox, matrix, rect) ?: return null
        val res = doc.resolve(fd["Resources"]).asDict() ?: return null
        val xobj = doc.resolve(res["XObject"]).asDict() ?: return null
        val gsDict = doc.resolve(res["ExtGState"]).asDict()
        val content = try { PdfFilters.decode(form, doc::resolve) } catch (e: PdfFormatException) { return null }

        var ctm = PhotoPdfGeometry.IDENTITY
        val stack = ArrayList<Pair<DoubleArray, Double>>()
        var opacity = 1.0
        var found: PhotoAp? = null
        val ops = ArrayList<PdfObj>()
        val p = PdfParser(content)
        while (true) {
            p.skipWs()
            if (p.atEnd) break
            val t = p.parseObject()
            if (t !is PdfKeyword) { ops.add(t); continue }
            when (t.word) {
                "q" -> stack.add(ctm to opacity)
                "Q" -> stack.removeLastOrNull()?.let { ctm = it.first; opacity = it.second }
                "cm" -> {
                    if (ops.size < 6) return null
                    val m = DoubleArray(6) { ops[ops.size - 6 + it].asNum() ?: return null }
                    ctm = PhotoPdfGeometry.mul(m, ctm)
                }
                "gs" -> {
                    val g = doc.resolve(gsDict?.get(ops.lastOrNull().asName() ?: "")).asDict()
                    val v = num(doc, g?.get("ca")) ?: num(doc, g?.get("CA"))
                    if (v != null) opacity *= v.coerceIn(0.0, 1.0)
                }
                "Do" -> {
                    val name = ops.lastOrNull().asName() ?: return null
                    val ref = xobj[name] as? PdfRef ?: return null
                    val st = doc.resolve(ref) as? PdfStream ?: return null
                    if (doc.resolve(st.dict["Subtype"]).asName() != "Image") return null
                    if (found != null) return null // два изображения — не наше фото
                    found = PhotoAp(ref.num, st, PhotoPdfGeometry.mul(ctm, PhotoPdfGeometry.mul(matrix, a)), opacity)
                }
                "BI", "ID" -> return null // встроенные изображения — не наш формат
            }
            ops.clear()
        }
        return found
    }

    private fun matrixOf(doc: PdfDocument, o: PdfObj?): DoubleArray? {
        val arr = doc.resolve(o) as? PdfArray ?: return null
        if (arr.size != 6) return null
        return DoubleArray(6) { num(doc, arr[it]) ?: return null }
    }

    /**
     * Stamp-фото (FR-56). Источник истины — AA из /AP (math-review-v11 П5); собственный ключ /RprGeom
     * используется, только если совпадает с AA в пределах допуска FR-56 (±0,5 pt, ±0,5°), — тогда
     * возвращаются точные значения ключа. Непрямоугольное (№10) или неизвестное изображение → null.
     */
    private fun photo(doc: PdfDocument, o: Own, g: PageGeometry): ImageAnnotation? {
        val ap = photoAp(doc, o.dict) ?: return null
        val pl = PhotoPdfGeometry.restore(ap.aa, g)
        if (!pl.isRect) return null
        val img = PdfImages.extract(ap.imageNum, ap.image, doc::resolve) ?: return null
        var cx = pl.cx; var cy = pl.cy; var w = pl.w; var h = pl.h; var th = pl.thetaDeg
        val key = (doc.resolve(o.dict[AnnotationWriterImpl.GEOM_KEY]) as? PdfArray)?.items?.map { num(doc, it) }
        if (key != null && key.size == 5 && key.all { it != null }) {
            val k = key.map { it!! }
            val dTh = Math.abs(com.rassul.pdfreader.core.geometry.ImageGeometry.normDelta(k[4] - th))
            if (Math.abs(k[0] - cx) <= 0.5 && Math.abs(k[1] - cy) <= 0.5 && Math.abs(k[2] - w) <= 0.5 && Math.abs(k[3] - h) <= 0.5 && dTh <= 0.5) {
                cx = k[0]; cy = k[1]; w = k[2]; h = k[3]; th = k[4]
            }
        }
        return ImageAnnotation(o.pageIndex, cx.toFloat(), cy.toFloat(), w.toFloat(), h.toFloat(), th.toFloat(), img, ap.opacity.toFloat(), o.nm)
    }

    // =========================================================== сравнение «то же содержимое»

    private fun near(a: Float, b: Float, eps: Double = EPS_PT) = Math.abs(a.toDouble() - b.toDouble()) <= eps
    private fun rgbOf(c: Argb) = c and 0xFFFFFF
    private fun alphaK(c: Argb): Double { val a = (c ushr 24) and 0xFF; return if (a == 0) 1.0 else a / 255.0 }
    private fun hlCa(c: Argb): Double { val a = (c ushr 24) and 0xFF; return if (a in 1..254) a / 255.0 else AnnotationWriterImpl.DEFAULT_HIGHLIGHT_CA }

    /**
     * Совпадает ли желаемая пометка [want] с прочитанной из файла [have] (той же /NM) с точностью записи.
     * Сравниваются эффективные величины, которые реально попадают в PDF (цвет RGB, итоговая /CA и т.п.).
     */
    fun same(want: Annotation, have: Annotation, haveImageNum: Int?): Boolean {
        if (want.pageIndex != have.pageIndex || want.nm != have.nm) return false
        return when (want) {
            is InkAnnotation -> {
                if (have !is InkAnnotation) return false
                val ws = want.strokes.filter { it.isNotEmpty() }
                ws.size == have.strokes.size && ws.indices.all { i ->
                    ws[i].size == have.strokes[i].size && ws[i].indices.all { j -> near(ws[i][j].x, have.strokes[i][j].x) && near(ws[i][j].y, have.strokes[i][j].y) }
                } && near(want.widthPt.coerceAtLeast(0.1f), have.widthPt, EPS_K) && rgbOf(want.color) == rgbOf(have.color) &&
                    Math.abs((want.opacity * alphaK(want.color)).coerceIn(0.0, 1.0) - have.opacity * alphaK(have.color)) <= EPS_K
            }
            is HighlightAnnotation -> {
                if (have !is HighlightAnnotation) return false
                want.rects.size == have.rects.size && want.rects.indices.all { i ->
                    val a = want.rects[i]; val b = have.rects[i]
                    near(a.left, b.left) && near(a.top, b.top) && near(a.right, b.right) && near(a.bottom, b.bottom)
                } && rgbOf(want.color) == rgbOf(have.color) && Math.abs(hlCa(want.color) - hlCa(have.color)) <= EPS_K && want.text == have.text
            }
            is NoteAnnotation -> have is NoteAnnotation && near(want.at.x, have.at.x) && near(want.at.y, have.at.y) &&
                want.text == have.text && rgbOf(want.color) == rgbOf(have.color) && Math.abs(alphaK(want.color) - alphaK(have.color)) <= 0.005
            is ImageAnnotation -> have is ImageAnnotation && want.image.sourceObj != null && want.image.sourceObj == haveImageNum &&
                near(want.centerX, have.centerX) && near(want.centerY, have.centerY) && near(want.widthPt, have.widthPt) && near(want.heightPt, have.heightPt) &&
                Math.abs(com.rassul.pdfreader.core.geometry.ImageGeometry.normDelta((want.rotationDeg - have.rotationDeg).toDouble())) <= EPS_DEG &&
                Math.abs(want.opacity.coerceIn(0f, 1f) - have.opacity) <= EPS_K
        }
    }

    // =========================================================== strip / sync

    fun strip(pdf: ByteArray): ByteArray {
        val doc = open(pdf, "убрать пометки")
        val pages = doc.pages()
        val w = AnnotationWriterImpl.Writer(doc, pdf)
        for (page in pages) {
            val own = ownOnPage(doc, page)
            if (own.isEmpty()) continue
            val ref = page.ref ?: throw PdfFormatException("Страница ${page.index + 1} записана нестандартно; изменить её пометки нельзя")
            val drop = own.mapTo(HashSet()) { it.item }
            w.replaceAnnots(page, ref, annotItems(doc, page).filter { it !in drop })
        }
        return if (w.newObjs.isEmpty()) pdf else w.serialize()
    }

    fun sync(pdf: ByteArray, annotations: List<Annotation>): ByteArray {
        val doc = open(pdf, "сохранить в него пометки и фото")
        val pages = doc.pages()
        for (a in annotations) if (a.pageIndex !in pages.indices) {
            throw PdfFormatException("Страница ${a.pageIndex + 1} отсутствует в документе (всего страниц: ${pages.size})")
        }
        val want = LinkedHashMap<String, Annotation>()
        for (a in annotations) want[a.nm] = a // при повторе /NM побеждает последняя
        val satisfied = HashSet<String>()
        val removeByPage = HashMap<Int, HashSet<PdfObj>>()
        for (page in pages) {
            val g = PageGeometry.of(page)
            for (o in ownOnPage(doc, page)) {
                val w = want[o.nm]
                val keep = w != null && o.nm !in satisfied && w.pageIndex == page.index && run {
                    val have = try { toModel(doc, o, g) } catch (e: RuntimeException) { null } catch (e: PdfFormatException) { null }
                    val imgNum = if (have is ImageAnnotation) have.image.sourceObj else null
                    have != null && same(w, have, imgNum)
                }
                if (keep) satisfied.add(o.nm) else removeByPage.getOrPut(page.index) { HashSet() }.add(o.item)
            }
        }
        val toAdd = want.values.filter { it.nm !in satisfied }
        if (removeByPage.isEmpty() && toAdd.isEmpty()) return pdf
        val writer = AnnotationWriterImpl.Writer(doc, pdf)
        try {
            val addByPage = toAdd.groupBy { it.pageIndex }
            for (pi in (removeByPage.keys + addByPage.keys).sorted()) {
                val page = pages[pi]
                val ref = page.ref ?: throw PdfFormatException("Страница ${pi + 1} записана нестандартно; пометки на неё добавить нельзя")
                val g = PageGeometry.of(page)
                val drop = removeByPage[pi] ?: emptySet()
                val items = ArrayList(annotItems(doc, page).filter { it !in drop })
                var added = 0
                addByPage[pi]?.forEach { a -> writer.build(a, g, ref)?.let { items.add(it); added++ } }
                // пустые пометки (writer.build → null) ничего не меняют — страницу не переписываем
                if (drop.isNotEmpty() || added > 0) writer.replaceAnnots(page, ref, items)
            }
        } catch (e: PdfFormatException) { throw e } catch (e: RuntimeException) {
            throw PdfFormatException("Не удалось сохранить пометки: структура PDF не поддерживается", e)
        }
        return if (writer.newObjs.isEmpty()) pdf else writer.serialize()
    }
}

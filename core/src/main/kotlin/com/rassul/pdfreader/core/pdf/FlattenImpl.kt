package com.rassul.pdfreader.core.pdf

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Сплющивание (FR-62) по docs/math-review-v11.md №15, П2, П4, П6–П8:
 *  - в /Resources страницы добавляется форма внешнего вида /AP /N (для словаря состояний — N[/AS]);
 *  - в /Contents: [«q», …старые…, «Q», «q A cm /FxN Do Q …»], A — матрица §12.5.5 (НЕ AA: /Matrix
 *    формы применяет сам Do, §8.10.1);
 *  - /CA < 1 → ExtGState /CA /ca + обёртка-форма с /Group /Transparency (Табл. 170, §11.6.6);
 *  - Hidden (2) / NoView (32) — удалить без отрисовки; NoZoom (8) / NoRotate (16) — оставить (§12.5.3);
 *  - /Text, /Link, /Popup живых аннотаций остаются; формы — только целиком (FR-62е).
 * Результат — чистая перезапись (FR-63).
 */
internal object FlattenImpl {

    /** Типы, которые сплющиваются, если есть /AP /N (FR-62а). */
    private val MARKUP = setOf(
        "Ink", "Highlight", "Underline", "StrikeOut", "Squiggly", "Square", "Circle", "Line",
        "Polygon", "PolyLine", "FreeText", "Stamp", "Caret",
    )
    private const val F_HIDDEN = 2
    private const val F_NOZOOM = 8
    private const val F_NOROTATE = 16
    private const val F_NOVIEW = 32

    private class Draw(val form: PdfRef, val a: DoubleArray, val ca: Double, val rect: DoubleArray)

    fun flatten(pdf: ByteArray): FlattenReport {
        val doc = openDocument(pdf)
        if (doc.isEncrypted) throw PdfFormatException("Сплющить файл с паролем нельзя — сначала сохраните копию без пароля")
        return try { run(doc, pdf) } catch (e: PdfFormatException) { throw e } catch (e: RuntimeException) {
            throw PdfFormatException("Не удалось сплющить PDF: структура файла не поддерживается", e)
        }
    }

    private fun run(doc: PdfDocument, pdf: ByteArray): FlattenReport {
        val store = ObjectStore(doc)
        val pages = doc.pages()
        val (hasWidgets, formOk) = formDecision(doc, pages)
        val flattenForm = hasWidgets && formOk
        var keptNoAp = 0

        for (page in pages) {
            val pageRef = page.ref ?: continue
            val items = (doc.resolve(page.dict["Annots"]) as? PdfArray)?.items ?: continue
            val removed = HashSet<Int>() // номера объектов удалённых аннотаций
            val removedItems = HashSet<PdfObj>()
            val draws = ArrayList<Draw>()
            for (item in items) {
                val d = doc.resolve(item) as? PdfDict ?: continue
                val sub = doc.resolve(d["Subtype"]).asName()
                val flags = doc.resolve(d["F"]).asInt() ?: 0
                val isMarkup = sub in MARKUP
                val isWidget = sub == "Widget" && flattenForm
                if (!isMarkup && !isWidget) continue
                fun drop() { removedItems.add(item); (item as? PdfRef)?.let { removed.add(it.num) } }
                if (flags and (F_HIDDEN or F_NOVIEW) != 0) { drop(); continue }
                if (isMarkup && flags and (F_NOZOOM or F_NOROTATE) != 0) { keptNoAp++; continue }
                val form = normalAppearance(doc, d)
                val rect = doc.box(d["Rect"])
                val draw = if (form != null && rect != null) {
                    val fs = doc.resolve(form) as PdfStream
                    val bbox = doc.box(fs.dict["BBox"])
                    val m = matrixOf(doc, fs.dict["Matrix"]) ?: PhotoPdfGeometry.IDENTITY
                    val a = bbox?.let { PhotoPdfGeometry.appearanceA(it, m, rect) }
                    if (a == null) null else {
                        ensureFormType(store, form, fs)
                        val ca = (doc.resolve(d["CA"]).asNum() ?: 1.0).coerceIn(0.0, 1.0)
                        Draw(form, a, ca, rect)
                    }
                } else null
                if (draw == null) { if (isMarkup) keptNoAp++; continue }
                draws.add(draw); drop()
            }
            // /Popup удалённых аннотаций (§12.5.6.14): по ссылке /Popup и по /Parent.
            for (item in items) {
                val d = doc.resolve(item) as? PdfDict ?: continue
                if (item in removedItems) {
                    (d["Popup"] as? PdfRef)?.let { pr -> items.filter { (it as? PdfRef)?.num == pr.num }.forEach { removedItems.add(it) } }
                } else if (doc.resolve(d["Subtype"]).asName() == "Popup") {
                    val parent = d["Parent"] as? PdfRef
                    if (parent != null && parent.num in removed) removedItems.add(item)
                }
            }
            if (removedItems.isEmpty()) continue

            val pd = page.dict.copy()
            val left = items.filter { it !in removedItems }
            if (left.isEmpty()) pd.map.remove("Annots") else pd["Annots"] = PdfArray(ArrayList(left))
            if (draws.isNotEmpty()) addDraws(doc, store, page, pd, draws)
            store.set(pageRef.num, pd)
        }
        if (flattenForm) {
            val rootRef = doc.trailer["Root"] as? PdfRef
            val cat = doc.catalog
            if (rootRef != null && cat != null) { val c = cat.copy(); c.map.remove("AcroForm"); store.set(rootRef.num, c) }
        }
        val bytes = CleanWriterImpl.write(store, pdf, "1.4")
        return FlattenReport(bytes, keptNoAp, hasWidgets && !formOk)
    }

    /** /AP /N: поток или словарь состояний → N[/AS] (§12.5.5); иначе null. Возвращает ссылку на поток. */
    private fun normalAppearance(doc: PdfDocument, d: PdfDict): PdfRef? {
        val ap = doc.resolve(d["AP"]).asDict() ?: return null
        var n = ap["N"]
        while (n is PdfRef) {
            val r = doc.resolve(n)
            if (r is PdfStream) return n
            if (r !is PdfDict) return null
            n = r
        }
        if (n is PdfDict) {
            val st = doc.resolve(d["AS"]).asName() ?: return null
            val s = n[st] as? PdfRef ?: return null
            return if (doc.resolve(s) is PdfStream) s else null
        }
        return null
    }

    private fun matrixOf(doc: PdfDocument, o: PdfObj?): DoubleArray? {
        val arr = doc.resolve(o) as? PdfArray ?: return null
        if (arr.size != 6) return null
        return DoubleArray(6) { doc.resolve(arr[it]).asNum() ?: return null }
    }

    /** У внешнего вида иногда нет /Subtype /Form (таблица 95 требует) — для Do он обязателен. */
    private fun ensureFormType(store: ObjectStore, ref: PdfRef, fs: PdfStream) {
        val d = fs.dict
        if (d["Subtype"].asName() == "Form" && d["Type"].let { it == null || it.asName() == "XObject" }) return
        val c = d.copy(); c["Type"] = PdfName("XObject"); c["Subtype"] = PdfName("Form")
        store.set(ref.num, PdfStream(c, fs.src, fs.off, fs.len))
    }

    private fun f6(v: Double): String {
        if (v.isNaN() || v.isInfinite()) return "0"
        val s = BigDecimal(v).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        return if (s == "-0") "0" else s
    }

    private fun mat(m: DoubleArray) = m.joinToString(" ") { f6(it) }

    private fun freeName(used: Set<String>, prefix: String): String {
        var k = 0
        while ("$prefix$k" in used) k++
        return "$prefix$k"
    }

    private fun addDraws(doc: PdfDocument, store: ObjectStore, page: PageInfo, pd: PdfDict, draws: List<Draw>) {
        // П6б: /Resources (возможно унаследованный от /Parent) копируется в саму страницу.
        val res = (doc.resolve(page.resources).asDict())?.copy() ?: PdfDict()
        val xo = doc.resolve(res["XObject"]).asDict()?.copy() ?: PdfDict()
        var gsd: PdfDict? = null
        val sb = StringBuilder()
        for (dr in draws) {
            val name = freeName(xo.map.keys, "Fx")
            if (dr.ca >= 1.0) {
                xo[name] = dr.form
                sb.append("q ").append(mat(dr.a)).append(" cm /").append(name).append(" Do Q\n")
            } else {
                // П7: /CA — ко всей аннотации: неизолированная группа прозрачности + ExtGState.
                val inner = pdfDictOf("Fx0" to dr.form)
                val content = "q ${mat(dr.a)} cm /Fx0 Do Q\n".toByteArray(Charsets.ISO_8859_1)
                val wrap = PdfStream(
                    pdfDictOf(
                        "Type" to PdfName("XObject"), "Subtype" to PdfName("Form"), "FormType" to PdfNum(1),
                        "BBox" to pdfNums(*dr.rect), "Matrix" to pdfNums(*PhotoPdfGeometry.IDENTITY),
                        "Resources" to pdfDictOf("XObject" to inner),
                        "Group" to pdfDictOf("Type" to PdfName("Group"), "S" to PdfName("Transparency")),
                    ),
                    content,
                )
                xo[name] = store.add(wrap)
                val g = gsd ?: (doc.resolve(res["ExtGState"]).asDict()?.copy() ?: PdfDict()).also { gsd = it }
                val gname = freeName(g.map.keys, "GSf")
                g[gname] = pdfDictOf("Type" to PdfName("ExtGState"), "CA" to PdfNum(dr.ca, false), "ca" to PdfNum(dr.ca, false))
                sb.append("q /").append(gname).append(" gs /").append(name).append(" Do Q\n")
            }
        }
        res["XObject"] = xo
        gsd?.let { res["ExtGState"] = it }
        pd["Resources"] = res

        // П6а: [«q», …старые…, «Q», пометки].
        val old: List<PdfObj> = when (val c = pd["Contents"]) {
            is PdfArray -> c.items
            is PdfRef -> when (val r = doc.resolve(c)) {
                is PdfArray -> r.items
                is PdfStream -> listOf(c)
                else -> emptyList()
            }
            else -> emptyList()
        }
        fun stream(s: String) = store.add(PdfStream(PdfDict(), s.toByteArray(Charsets.ISO_8859_1)))
        val list = ArrayList<PdfObj>()
        if (old.isNotEmpty()) { list.add(stream("q\n")); list.addAll(old); list.add(stream("\nQ\n")) }
        list.add(stream(sb.toString()))
        pd["Contents"] = PdfArray(list)
    }

    /** Имеет ли документ виджеты и можно ли сплющить форму целиком (FR-62е). */
    private fun formDecision(doc: PdfDocument, pages: List<PageInfo>): Pair<Boolean, Boolean> {
        var has = false
        var ok = true
        val acro = doc.resolve(doc.catalog?.get("AcroForm")).asDict()
        if (acro != null && doc.resolve(acro["NeedAppearances"]).let { it is PdfBool && it.value }) ok = false
        fun ft(d0: PdfDict): String? {
            var d: PdfDict? = d0; var n = 0
            while (d != null && n++ < 32) { doc.resolve(d["FT"]).asName()?.let { return it }; d = doc.resolve(d["Parent"]).asDict() }
            return null
        }
        // поля подписи в дереве /Fields
        val seen = HashSet<Int>()
        fun walk(o: PdfObj?, depth: Int) {
            if (depth > 32) return
            if (o is PdfRef && !seen.add(o.num)) return
            val d = doc.resolve(o).asDict() ?: return
            if (doc.resolve(d["FT"]).asName() == "Sig") ok = false
            (doc.resolve(d["Kids"]) as? PdfArray)?.items?.forEach { walk(it, depth + 1) }
        }
        (doc.resolve(acro?.get("Fields")) as? PdfArray)?.items?.forEach { walk(it, 0) }
        for (page in pages) {
            for (item in (doc.resolve(page.dict["Annots"]) as? PdfArray)?.items ?: emptyList()) {
                val d = doc.resolve(item) as? PdfDict ?: continue
                if (doc.resolve(d["Subtype"]).asName() != "Widget") continue
                has = true
                if (ft(d) == "Sig") ok = false
                val flags = doc.resolve(d["F"]).asInt() ?: 0
                if (flags and (F_HIDDEN or F_NOVIEW) != 0) continue
                if (normalAppearance(doc, d) == null) ok = false
            }
        }
        return has to ok
    }
}

package com.rassul.pdfreader.core.pdf

import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * Объекты документа + правки поверх них (для сплющивания): номер → объект. Новые объекты
 * получают номера начиная с doc.size. Поколения игнорируются (на выходе всё равно 0).
 */
internal class ObjectStore(val doc: PdfDocument) {
    val overrides = HashMap<Int, PdfObj>()
    private var next = doc.size

    fun get(num: Int): PdfObj = overrides[num] ?: doc.getObject(num)

    fun resolve(o: PdfObj?): PdfObj? {
        var cur = o
        var n = 0
        while (cur is PdfRef && n++ < 16) cur = get(cur.num)
        return if (cur is PdfRef) PdfNull else cur
    }

    fun add(o: PdfObj): PdfRef { val n = next++; overrides[n] = o; return PdfRef(n, 0) }
    fun set(num: Int, o: PdfObj) { overrides[num] = o }
}

/**
 * Чистая перезапись (FR-63): только объекты, достижимые из /Root и /Info трейлера (ISO 32000-1 §7.5.5),
 * перенумерация 1…N в порядке обхода, одна классическая таблица xref (§7.5.4), без /Prev.
 * Потоки не перекодируются: данные копируются как есть, /Length — прямым числом (§7.3.8.2).
 * Объектные потоки и потоки xref на входе разворачиваются в обычные объекты (§7.5.7, §7.5.8).
 * /ID трейлера сохраняется (§14.4), при отсутствии — создаётся.
 */
internal object CleanWriterImpl {

    fun clean(pdf: ByteArray): ByteArray {
        val doc = openDocument(pdf)
        if (doc.isEncrypted) throw PdfFormatException("Файл защищён паролем: переписать его нельзя — сначала сохраните копию без пароля")
        return try { write(ObjectStore(doc), pdf) } catch (e: PdfFormatException) { throw e } catch (e: RuntimeException) {
            throw PdfFormatException("Не удалось переписать PDF: структура файла не поддерживается", e)
        }
    }

    /** Версия из заголовка «%PDF-x.y» (§7.5.2), не ниже [minVersion]. */
    fun headerVersion(pdf: ByteArray, minVersion: String = "1.0"): String {
        val head = String(pdf, 0, minOf(pdf.size, 1024), Charsets.ISO_8859_1)
        val m = Regex("%PDF-(\\d\\.\\d)").find(head)?.groupValues?.get(1) ?: "1.7"
        return if (m.toDouble() < minVersion.toDouble()) minVersion else m
    }

    fun write(store: ObjectStore, pdf: ByteArray, minVersion: String = "1.0"): ByteArray {
        val doc = store.doc
        val trailer = doc.trailer
        val rootRef = trailer["Root"] as? PdfRef ?: throw PdfFormatException("Не удалось переписать PDF: нет каталога документа")
        if (store.resolve(rootRef).asDict() == null) throw PdfFormatException("Не удалось переписать PDF: нет каталога документа")

        // 1. Обход в ширину от /Root и /Info (ключ /Length у потоков пропускаем — пишем его прямым числом).
        val order = ArrayList<Int>()
        val newNum = HashMap<Int, Int>()
        val queue = ArrayDeque<Int>()
        fun visitRef(r: PdfRef) {
            if (r.num in newNum) return
            val o = store.get(r.num)
            if (o === PdfNull || o is PdfKeyword) return // несуществующий объект → ссылки на него станут null
            newNum[r.num] = order.size + 1
            order.add(r.num)
            queue.addLast(r.num)
        }
        fun scan(o: PdfObj?, isStreamDict: Boolean = false) {
            when (o) {
                is PdfRef -> visitRef(o)
                is PdfArray -> o.items.forEach { scan(it) }
                is PdfDict -> for ((k, v) in o.map) if (!(isStreamDict && k == "Length")) scan(v)
                is PdfStream -> scan(o.dict, true)
                else -> {}
            }
        }
        visitRef(rootRef)
        val info = trailer["Info"]
        if (info is PdfRef) visitRef(info)
        while (queue.isNotEmpty()) scan(store.get(queue.removeFirst()))

        // 2. Запись.
        fun remap(o: PdfObj, isStreamDict: Boolean = false): PdfObj = when (o) {
            is PdfRef -> newNum[o.num]?.let { PdfRef(it, 0) } ?: PdfNull
            is PdfArray -> PdfArray(o.items.mapTo(ArrayList()) { remap(it) })
            is PdfDict -> PdfDict(LinkedHashMap<String, PdfObj>().also { m ->
                for ((k, v) in o.map) if (!(isStreamDict && k == "Length")) m[k] = remap(v)
            })
            is PdfStream -> PdfStream(remap(o.dict, true) as PdfDict, o.src, o.off, o.len)
            is PdfKeyword -> PdfNull
            else -> o
        }
        val out = ByteArrayOutputStream(pdf.size + 1024)
        out.ascii("%PDF-${headerVersion(pdf, minVersion)}\n")
        out.write(byteArrayOf('%'.code.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), '\n'.code.toByte())) // §7.5.2: двоичный файл
        val offsets = IntArray(order.size + 1)
        for ((i, num) in order.withIndex()) {
            offsets[i + 1] = out.size()
            out.ascii("${i + 1} 0 obj\n")
            PdfSerializer.write(remap(store.get(num)), out)
            out.ascii("\nendobj\n")
        }
        val xref = out.size()
        out.ascii("xref\n0 ${order.size + 1}\n0000000000 65535 f\r\n")
        for (i in 1..order.size) out.ascii(String.format(java.util.Locale.ROOT, "%010d %05d n\r\n", offsets[i], 0))
        val tr = PdfDict()
        tr["Size"] = PdfNum(order.size + 1)
        tr["Root"] = PdfRef(newNum[rootRef.num]!!, 0)
        when (info) {
            is PdfRef -> newNum[info.num]?.let { tr["Info"] = PdfRef(it, 0) }
            is PdfDict -> tr["Info"] = remap(info)
            else -> {}
        }
        val oldId = doc.resolve(trailer["ID"]) as? PdfArray
        tr["ID"] = if (oldId != null && oldId.size == 2 && oldId.items.all { doc.resolve(it) is PdfString }) {
            PdfArray(oldId.items.mapTo(ArrayList()) { doc.resolve(it)!! })
        } else {
            val md = MessageDigest.getInstance("MD5"); md.update(out.toByteArray())
            val id = PdfString(md.digest(), hex = true)
            pdfArrayOf(id, id)
        }
        out.ascii("trailer\n")
        PdfSerializer.write(tr, out)
        out.ascii("\nstartxref\n$xref\n%%EOF\n")
        return out.toByteArray()
    }
}

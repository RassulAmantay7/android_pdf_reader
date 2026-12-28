package com.rassul.pdfreader.reader.screen

import android.content.Context
import com.rassul.pdfreader.core.annot.AnnotNames
import com.rassul.pdfreader.core.annot.Annotation
import com.rassul.pdfreader.core.annot.EmbeddedImage
import com.rassul.pdfreader.core.annot.ImageAnnotation
import com.rassul.pdfreader.core.annot.HighlightAnnotation
import com.rassul.pdfreader.core.annot.InkAnnotation
import com.rassul.pdfreader.core.annot.NoteAnnotation
import com.rassul.pdfreader.core.annot.PtPoint
import com.rassul.pdfreader.core.annot.PtRect
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.IdentityHashMap

/**
 * Черновик несохранённых изменений (FR-39, v1.1 FR-49): JSON во внутреннем хранилище
 * (filesDir/drafts/<sha1(docKey)>.json) + байты фото рядом (<sha1>-img-N.jpg / .rgb / .a).
 * v2: ПОЛНОЕ состояние сеанса (включая пометки, прочитанные из файла) с /NM — восстановленный
 * черновик заменяет содержимое сеанса. Пишется до фоновой записи в файл и в onPause, удаляется после
 * успешной записи или «Выйти без сохранения». Вызывать с фонового потока (методы синхронизированы).
 */
internal class DraftStore(context: Context) {
    private val dir = File(context.filesDir, "drafts")
    /** Уже записанные изображения (объекты неизменяемы): identity → базовое имя файла. */
    private val written = IdentityHashMap<EmbeddedImage, String>()

    private fun hash(docKey: String): String =
        MessageDigest.getInstance("SHA-1").digest(docKey.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun file(docKey: String): File = File(dir, "${hash(docKey)}.json")

    @Synchronized
    fun save(docKey: String, items: List<Annotation>) {
        dir.mkdirs()
        val h = hash(docKey)
        val arr = JSONArray()
        val used = HashSet<String>()
        for (a in items) {
            val o = encode(a) ?: continue
            if (a is ImageAnnotation) {
                val name = written[a.image]?.takeIf { File(dir, "$it.meta").exists() } ?: writeImage(h, a.image)
                used += name
                o.put("img", name)
            }
            arr.put(o)
        }
        val root = JSONObject().put("v", 2).put("key", docKey).put("items", arr)
        val f = file(docKey)
        val tmp = File(dir, f.name + ".tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        // изображения, на которые черновик больше не ссылается
        dir.listFiles()?.forEach { x ->
            if (x.name.startsWith("$h-img-") && x.name.substringBeforeLast('.') !in used) x.delete()
        }
        written.entries.removeAll { it.value.startsWith("$h-img-") && it.value !in used }
    }

    private fun writeImage(h: String, img: EmbeddedImage): String {
        val name = "$h-img-${System.nanoTime()}"
        img.jpeg?.let { File(dir, "$name.jpg").writeBytes(it) }
        img.rgb?.let { File(dir, "$name.rgb").writeBytes(it) }
        img.alpha?.let { File(dir, "$name.a").writeBytes(it) }
        // .meta пишется последним: признак того, что изображение записано целиком
        File(dir, "$name.meta").writeText(JSONObject().put("w", img.widthPx).put("h", img.heightPx).toString())
        written[img] = name
        return name
    }

    private fun readImage(name: String): EmbeddedImage? = try {
        val meta = JSONObject(File(dir, "$name.meta").readText())
        val w = meta.getInt("w"); val hh = meta.getInt("h")
        val j = File(dir, "$name.jpg").takeIf { it.exists() }?.readBytes()
        val rgb = File(dir, "$name.rgb").takeIf { it.exists() }?.readBytes()
        val a = File(dir, "$name.a").takeIf { it.exists() }?.readBytes()
        // sourceObj не сохраняем: номер объекта мог устареть — ядро запишет изображение заново.
        EmbeddedImage(w, hh, jpeg = j, rgb = if (j == null) rgb else null, alpha = if (j == null) a else null).also { written[it] = name }
    } catch (_: Throwable) { null }

    @Synchronized
    fun load(docKey: String): List<Annotation> {
        val f = file(docKey)
        if (!f.exists()) return emptyList()
        return try {
            val root = JSONObject(f.readText())
            if (root.optString("key") != docKey) return emptyList()
            val arr = root.getJSONArray("items")
            (0 until arr.length()).mapNotNull { decode(arr.getJSONObject(it)) }
        } catch (_: Exception) { emptyList() }
    }

    /** Есть ли черновик (v2 хранит и пустой список — «всё удалено»). */
    @Synchronized
    fun exists(docKey: String): Boolean = file(docKey).exists()

    @Synchronized
    fun delete(docKey: String) {
        val h = hash(docKey)
        file(docKey).delete()
        dir.listFiles()?.forEach { if (it.name.startsWith("$h-img-")) it.delete() }
        written.entries.removeAll { it.value.startsWith("$h-img-") }
    }

    private fun pts(list: List<PtPoint>): JSONArray {
        val a = JSONArray()
        for (p in list) { a.put(p.x.toDouble()); a.put(p.y.toDouble()) }
        return a
    }

    private fun encode(a: Annotation): JSONObject? = when (a) {
        is InkAnnotation -> JSONObject().put("t", "ink").put("p", a.pageIndex).put("c", a.color)
            .put("w", a.widthPt.toDouble()).put("o", a.opacity.toDouble())
            .put("s", JSONArray().also { s -> a.strokes.forEach { s.put(pts(it)) } })
        is HighlightAnnotation -> JSONObject().put("t", "hl").put("p", a.pageIndex).put("c", a.color).put("text", a.text)
            .put("r", JSONArray().also { r ->
                a.rects.forEach { r.put(JSONArray().put(it.left.toDouble()).put(it.top.toDouble()).put(it.right.toDouble()).put(it.bottom.toDouble())) }
            })
        is NoteAnnotation -> JSONObject().put("t", "note").put("p", a.pageIndex).put("c", a.color).put("text", a.text)
            .put("x", a.at.x.toDouble()).put("y", a.at.y.toDouble())
        is ImageAnnotation -> JSONObject().put("t", "img").put("p", a.pageIndex).put("c", 0)
            .put("cx", a.centerX.toDouble()).put("cy", a.centerY.toDouble())
            .put("w", a.widthPt.toDouble()).put("h", a.heightPt.toDouble())
            .put("r", a.rotationDeg.toDouble()).put("o", a.opacity.toDouble())
    }?.put("nm", a.nm)

    private fun decode(o: JSONObject): Annotation? = try {
        val page = o.getInt("p")
        val color = o.getInt("c")
        // v1 без /NM — новое имя
        val nm = o.optString("nm", "").ifEmpty { AnnotNames.next() }
        when (o.getString("t")) {
            "ink" -> {
                val s = o.getJSONArray("s")
                val strokes = (0 until s.length()).map { i ->
                    val arr = s.getJSONArray(i)
                    (0 until arr.length() / 2).map { k -> PtPoint(arr.getDouble(2 * k).toFloat(), arr.getDouble(2 * k + 1).toFloat()) }
                }
                InkAnnotation(page, strokes, color, o.getDouble("w").toFloat(), o.optDouble("o", 1.0).toFloat(), nm)
            }
            "hl" -> {
                val r = o.getJSONArray("r")
                val rects = (0 until r.length()).map { i ->
                    val q = r.getJSONArray(i)
                    PtRect(q.getDouble(0).toFloat(), q.getDouble(1).toFloat(), q.getDouble(2).toFloat(), q.getDouble(3).toFloat())
                }
                HighlightAnnotation(page, rects, color, o.optString("text", ""), nm)
            }
            "note" -> NoteAnnotation(page, PtPoint(o.getDouble("x").toFloat(), o.getDouble("y").toFloat()), o.optString("text", ""), color, nm)
            "img" -> readImage(o.getString("img"))?.let { img ->
                ImageAnnotation(page, o.getDouble("cx").toFloat(), o.getDouble("cy").toFloat(), o.getDouble("w").toFloat(),
                    o.getDouble("h").toFloat(), o.getDouble("r").toFloat(), img, o.optDouble("o", 1.0).toFloat(), nm)
            }
            else -> null
        }
    } catch (_: Exception) { null }
}

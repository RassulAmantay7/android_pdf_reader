package com.rassul.pdfreader.core.pdf

import com.rassul.pdfreader.core.annot.EmbeddedImage

/**
 * Image XObject (ISO 32000-1 §8.9.5, таблица 89) для фото v1.1 (FR-52, FR-55):
 *  - JPEG пишется как есть с /DCTDecode (§7.4.8); цветовое пространство — по числу компонент в SOF;
 *  - RGB 8 бит — /FlateDecode; альфа — /SMask (§11.6.5.3), /DeviceGray 8 бит, /FlateDecode.
 */
object PdfImages {

    /** Параметры JPEG из маркера SOF (ITU-T T.81 §B.2.2) и APP14 «Adobe» (Adobe TN 5116). */
    class JpegInfo(val width: Int, val height: Int, val components: Int, val bits: Int, val adobe: Boolean)

    /**
     * Разбор заголовка JPEG: SOI (FFD8), затем сегменты FFxx + длина (2 байта, big-endian) до SOFn
     * (C0–CF, кроме C4 DHT, C8 JPG, CC DAC). null — не JPEG или битый.
     */
    fun jpegInfo(b: ByteArray): JpegInfo? {
        if (b.size < 4 || (b[0].toInt() and 0xFF) != 0xFF || (b[1].toInt() and 0xFF) != 0xD8) return null
        var p = 2
        var adobe = false
        while (p + 4 <= b.size) {
            if ((b[p].toInt() and 0xFF) != 0xFF) return null
            var m = b[p + 1].toInt() and 0xFF
            while (m == 0xFF && p + 2 < b.size) { p++; m = b[p + 1].toInt() and 0xFF } // заполняющие FF
            if (m == 0xD8 || m in 0xD0..0xD7 || m == 0x01) { p += 2; continue } // без длины
            if (m == 0xD9 || m == 0xDA) return null // SOS/EOI раньше SOF
            if (p + 4 > b.size) return null
            val len = ((b[p + 2].toInt() and 0xFF) shl 8) or (b[p + 3].toInt() and 0xFF)
            if (len < 2 || p + 2 + len > b.size) return null
            val s = p + 4
            if (m == 0xEE && len >= 7 && String(b, s, 5, Charsets.ISO_8859_1) == "Adobe") adobe = true
            if (m in 0xC0..0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC) {
                if (len < 8) return null
                val bits = b[s].toInt() and 0xFF
                val h = ((b[s + 1].toInt() and 0xFF) shl 8) or (b[s + 2].toInt() and 0xFF)
                val w = ((b[s + 3].toInt() and 0xFF) shl 8) or (b[s + 4].toInt() and 0xFF)
                val n = b[s + 5].toInt() and 0xFF
                // APP14 обычно до SOF, но на всякий случай досмотрим заголовок до SOS.
                if (!adobe) adobe = scanAdobe(b, p + 2 + len)
                return if (w > 0 && h > 0) JpegInfo(w, h, n, bits, adobe) else null
            }
            p += 2 + len
        }
        return null
    }

    private fun scanAdobe(b: ByteArray, from: Int): Boolean {
        var p = from
        while (p + 4 <= b.size && (b[p].toInt() and 0xFF) == 0xFF) {
            val m = b[p + 1].toInt() and 0xFF
            if (m == 0xDA || m == 0xD9) return false
            val len = ((b[p + 2].toInt() and 0xFF) shl 8) or (b[p + 3].toInt() and 0xFF)
            if (len < 2 || p + 2 + len > b.size) return false
            if (m == 0xEE && len >= 7 && String(b, p + 4, 5, Charsets.ISO_8859_1) == "Adobe") return true
            p += 2 + len
        }
        return false
    }

    /**
     * Объекты изображения: основной поток и (если есть альфа) поток маски — его нужно записать
     * отдельным объектом и сослаться из /SMask (вызывающий подставляет ссылку через [link]).
     */
    class Built(val image: PdfStream, val smask: PdfStream?) {
        fun link(smaskRef: PdfRef) { image.dict["SMask"] = smaskRef }
    }

    @Throws(PdfFormatException::class)
    fun build(img: EmbeddedImage): Built {
        val jpeg = img.jpeg
        if (jpeg != null) {
            val info = jpegInfo(jpeg) ?: throw PdfFormatException("Не удалось записать фото: изображение повреждено (не JPEG)")
            if (info.bits != 8) throw PdfFormatException("Не удалось записать фото: JPEG с глубиной ${info.bits} бит не поддерживается")
            val d = pdfDictOf(
                "Type" to PdfName("XObject"), "Subtype" to PdfName("Image"),
                "Width" to PdfNum(info.width), "Height" to PdfNum(info.height),
                "BitsPerComponent" to PdfNum(8),
            )
            when (info.components) {
                1 -> d["ColorSpace"] = PdfName("DeviceGray")
                3 -> d["ColorSpace"] = PdfName("DeviceRGB")
                4 -> {
                    d["ColorSpace"] = PdfName("DeviceCMYK")
                    // JPEG от Adobe (APP14) хранит CMYK инвертированным: /Decode [1 0 …] (§8.9.5.2, табл. 90;
                    // так же поступают pdfium/img2pdf).
                    if (info.adobe) d["Decode"] = pdfNums(1.0, 0.0, 1.0, 0.0, 1.0, 0.0, 1.0, 0.0)
                }
                else -> throw PdfFormatException("Не удалось записать фото: неподдерживаемый формат JPEG (${info.components} компонент)")
            }
            d["Filter"] = PdfName("DCTDecode")
            return Built(PdfStream(d, jpeg), null)
        }
        val rgb = img.rgb!!
        val d = pdfDictOf(
            "Type" to PdfName("XObject"), "Subtype" to PdfName("Image"),
            "Width" to PdfNum(img.widthPx), "Height" to PdfNum(img.heightPx),
            "ColorSpace" to PdfName("DeviceRGB"), "BitsPerComponent" to PdfNum(8),
            "Filter" to PdfName("FlateDecode"),
        )
        val mask = img.alpha?.let { a ->
            PdfStream(
                pdfDictOf(
                    "Type" to PdfName("XObject"), "Subtype" to PdfName("Image"),
                    "Width" to PdfNum(img.widthPx), "Height" to PdfNum(img.heightPx),
                    "ColorSpace" to PdfName("DeviceGray"), "BitsPerComponent" to PdfNum(8),
                    "Filter" to PdfName("FlateDecode"),
                ),
                PdfFilters.deflate(a),
            )
        }
        return Built(PdfStream(d, PdfFilters.deflate(rgb)), mask)
    }

    /** Список фильтров потока (имя или массив имён, §7.3.8.2). */
    fun filters(d: PdfDict, resolve: (PdfObj?) -> PdfObj?): List<String> = when (val f = resolve(d["Filter"])) {
        is PdfName -> listOf(f.name)
        is PdfArray -> f.items.mapNotNull { resolve(it).asName() }
        else -> emptyList()
    }

    /**
     * Обратно в модель (FR-56): /DCTDecode → jpeg как есть; /FlateDecode + /DeviceRGB 8 бит → rgb,
     * /SMask (/DeviceGray 8 бит того же размера) → alpha. Иное → null (фото пропускается).
     */
    fun extract(num: Int, st: PdfStream, resolve: (PdfObj?) -> PdfObj?): EmbeddedImage? {
        val d = st.dict
        if (resolve(d["Subtype"]).asName() != "Image") return null
        val w = resolve(d["Width"]).asInt() ?: return null
        val h = resolve(d["Height"]).asInt() ?: return null
        if (w <= 0 || h <= 0 || w.toLong() * h > 64L * 1024 * 1024) return null
        val fl = filters(d, resolve)
        if (fl == listOf("DCTDecode") || fl == listOf("DCT")) {
            val bytes = st.rawBytes()
            val info = jpegInfo(bytes) ?: return null
            return EmbeddedImage(info.width, info.height, jpeg = bytes, sourceObj = num)
        }
        if (resolve(d["ColorSpace"]).asName() != "DeviceRGB" || (resolve(d["BitsPerComponent"]).asInt() ?: 0) != 8) return null
        if (d["Decode"] != null) return null
        val rgb = try { PdfFilters.decode(st, resolve) } catch (e: PdfFormatException) { return null }
        if (rgb.size < w * h * 3) return null
        var alpha: ByteArray? = null
        val sm = resolve(d["SMask"])
        if (sm is PdfStream) {
            val md = sm.dict
            if ((resolve(md["Width"]).asInt() != w) || resolve(md["Height"]).asInt() != h ||
                resolve(md["ColorSpace"]).asName() != "DeviceGray" || (resolve(md["BitsPerComponent"]).asInt() ?: 0) != 8 ||
                md["Matte"] != null || md["Decode"] != null
            ) return null
            val a = try { PdfFilters.decode(sm, resolve) } catch (e: PdfFormatException) { return null }
            if (a.size < w * h) return null
            alpha = if (a.size == w * h) a else a.copyOf(w * h)
        } else if (sm != null && sm != PdfNull) return null
        return EmbeddedImage(w, h, rgb = if (rgb.size == w * h * 3) rgb else rgb.copyOf(w * h * 3), alpha = alpha, sourceObj = num)
    }
}

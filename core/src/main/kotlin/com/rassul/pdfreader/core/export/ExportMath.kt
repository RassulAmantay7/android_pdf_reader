package com.rassul.pdfreader.core.export

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.math.sqrt

/*
 * Чистые функции экспорта (без Android), FR-61; перенесены из :app (аудит v1.1, NFR-27).
 * Формулы растра — docs/math-review-v11.md №16–18.
 */

/** Разбор диапазона страниц «1-3, 5, 8-10» (FR-61). Номера 1…M; результат — индексы с 0, по возрастанию, без повторов. null — ошибка. */
object PageRanges {
    fun parse(text: String, pageCount: Int): List<Int>? {
        if (pageCount <= 0) return null
        val t = text.replace('–', '-').replace('—', '-').replace(';', ',').trim()
        if (t.isEmpty()) return null
        val out = sortedSetOf<Int>()
        for (raw in t.split(',')) {
            val part = raw.trim()
            if (part.isEmpty()) return null
            val m = Regex("^(\\d{1,7})\\s*(?:-\\s*(\\d{1,7}))?$").matchEntire(part) ?: return null
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[2].takeIf { it.isNotEmpty() }?.toInt() ?: a
            if (a < 1 || b < 1 || a > pageCount || b > pageCount || b < a) return null
            for (p in a..b) out.add(p - 1)
        }
        return out.toList()
    }

    fun errorText(pageCount: Int): String =
        if (pageCount == 1) "В документе одна страница — укажите 1"
        else "Укажите страницы от 1 до $pageCount, например: 1-${minOf(3, pageCount)}${if (pageCount >= 5) ", 5" else ""}"
}

/** Размер растра страницы (docs/math-review-v11.md №16–18). */
data class RasterSize(val widthPx: Int, val heightPx: Int, val reduced: Boolean, val effectiveDpi: Double)

object RasterMath {
    /** Лимит пикселей: 16 Мпикс (FR-61). */
    const val MAX_PIXELS = 16_000_000L

    /** N_max = min(16·10⁶, maxMemory/4 / 4 байт) — №18 (байт на пиксель ARGB_8888 = 4, №17). */
    fun maxPixels(maxMemory: Long): Long = minOf(MAX_PIXELS, maxMemory / 4 / 4)

    /**
     * px = round(сторона_pt / 72 · dpi) по каждой стороне (№16, FR-61: round, не ceil).
     * Если N = W·H > N_max: k = √(N_max/N), W' = floor(W·k), H' = floor(H·k), dpi_eff = dpi·k (№18).
     */
    fun size(widthPt: Double, heightPt: Double, dpi: Int, maxPixels: Long): RasterSize {
        val w = max(1L, (widthPt / 72.0 * dpi).roundToLong())
        val h = max(1L, (heightPt / 72.0 * dpi).roundToLong())
        val n = w * h
        if (n <= maxPixels) return RasterSize(w.toInt(), h.toInt(), false, dpi.toDouble())
        val k = sqrt(maxPixels.toDouble() / n)
        val w2 = max(1L, floor(w * k).toLong()); val h2 = max(1L, floor(h * k).toLong())
        return RasterSize(w2.toInt(), h2.toInt(), true, dpi * k)
    }

    /** Имя файла картинки: «<имя>_стр-007.png», номер дополняется нулями до числа цифр в M (FR-61). */
    fun fileName(base: String, pageIndex: Int, pageCount: Int, ext: String): String {
        val digits = pageCount.toString().length
        return "${base}_стр-${(pageIndex + 1).toString().padStart(digits, '0')}.$ext"
    }

    /** Склонение: 1 изображение, 2 изображения, 5 изображений. */
    fun images(n: Int): String {
        val m10 = n % 10; val m100 = n % 100
        val w = when {
            m10 == 1 && m100 != 11 -> "изображение"
            m10 in 2..4 && m100 !in 12..14 -> "изображения"
            else -> "изображений"
        }
        return "$n $w"
    }
}

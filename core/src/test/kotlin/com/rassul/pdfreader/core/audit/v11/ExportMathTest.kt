package com.rassul.pdfreader.core.audit.v11

import com.rassul.pdfreader.core.export.PageRanges
import com.rassul.pdfreader.core.export.RasterMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FR-61: разбор диапазона страниц и размер растра (docs/math-review-v11.md №16–19, «Растр»). */
class ExportMathTest {

    @Test fun rangesValid() {
        assertEquals(listOf(0, 1, 2, 4, 7, 8, 9), PageRanges.parse("1-3, 5, 8-10", 10))
        assertEquals(listOf(1, 2), PageRanges.parse("2-3", 5))
        assertEquals(listOf(0, 1, 2), PageRanges.parse(" 3 , 1-2, 2 ", 3)) // сортировка, без повторов
        assertEquals(listOf(0, 1, 2), PageRanges.parse("1–3", 3)) // en dash
        assertEquals(listOf(0, 1), PageRanges.parse("1 - 2; 2", 3))
        assertEquals(listOf(4), PageRanges.parse("5-5", 5))
    }

    @Test fun rangesInvalid() {
        for (t in listOf("", " ", "0-2", "0", "6", "1-6", "3-1", "1,,2", "1-3,", "a", "1-2-3", "-2", "1.5", "１", "99999999"))
            assertNull("«$t»", PageRanges.parse(t, 5))
        assertNull(PageRanges.parse("1", 0))
        assertEquals("Укажите страницы от 1 до 12, например: 1-3, 5", PageRanges.errorText(12))
        assertEquals("В документе одна страница — укажите 1", PageRanges.errorText(1))
        assertFalse(PageRanges.errorText(2).contains(", 5")) // пример не выходит за M
    }

    @Test fun rasterTable() {
        val nmax = RasterMath.MAX_PIXELS
        fun s(w: Double, h: Double, dpi: Int) = RasterMath.size(w, h, dpi, nmax).let { it.widthPx to it.heightPx }
        assertEquals(595 to 842, s(595.2756, 841.8898, 72))
        assertEquals(1240 to 1754, s(595.2756, 841.8898, 150))
        assertEquals(2480 to 3508, s(595.2756, 841.8898, 300))
        assertEquals(2479 to 3508, s(595.0, 842.0, 300))
        assertEquals(1275 to 1650, s(612.0, 792.0, 150))
        assertEquals(2550 to 3300, s(612.0, 792.0, 300))
        // память ARGB_8888: A4 300 dpi = 34,80 МБ (№17)
        assertEquals(34.80, 2480.0 * 3508 * 4 / 1e6, 0.005)
    }

    @Test fun rasterReduction() {
        val r = RasterMath.size(841.8898, 1190.5512, 300, RasterMath.MAX_PIXELS)
        assertTrue(r.reduced)
        assertEquals(3363, r.widthPx); assertEquals(4756, r.heightPx)
        assertTrue(r.widthPx.toLong() * r.heightPx <= RasterMath.MAX_PIXELS) // floor гарантирует N' ≤ N_max
        assertEquals(300 * 0.958839, r.effectiveDpi, 1e-3)
        assertFalse(RasterMath.size(595.2756, 841.8898, 300, RasterMath.MAX_PIXELS).reduced)
        // N_max = min(16·10⁶, maxMemory/4/4)
        assertEquals(16_000_000L, RasterMath.maxPixels(512L shl 20))
        assertEquals(8_388_608L, RasterMath.maxPixels(128L shl 20))
        // матрица render(): setScale(Wpx/W_pt, Hpx/H_pt) для A4 150 dpi (№19)
        assertEquals(2.083069, 1240 / 595.2756, 1e-6) // в эталоне опечатка 2.083071; assertEquals(2.083389, 1754 / 841.8898, 1e-6)
        // крошечная страница — не меньше 1 px
        assertEquals(1, RasterMath.size(0.1, 0.1, 72, RasterMath.MAX_PIXELS).widthPx)
    }

    @Test fun names() {
        assertEquals("doc_стр-007.png", RasterMath.fileName("doc", 6, 120, "png"))
        assertEquals("doc_стр-7.jpg", RasterMath.fileName("doc", 6, 9, "jpg"))
        assertEquals("doc_стр-10.png", RasterMath.fileName("doc", 9, 10, "png"))
        assertEquals("1 изображение", RasterMath.images(1)); assertEquals("3 изображения", RasterMath.images(3))
        assertEquals("11 изображений", RasterMath.images(11)); assertEquals("21 изображение", RasterMath.images(21))
        assertEquals("112 изображений", RasterMath.images(112))
    }
}

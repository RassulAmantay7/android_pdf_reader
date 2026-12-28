package com.rassul.pdfreader.photo

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max

/*
 * Математика жестов фото — чистые функции (без Android). Формулы и контрольные примеры —
 * docs/math-review-v11.md, таблица «Проверенные формулы» №11–14 и раздел «Прилипание и жесты».
 * Все длины — в пунктах страницы (жесты в px экрана делятся на масштаб px/pt, П10), углы — градусы,
 * по часовой на экране (Y вниз).
 * TODO(T5): если ядро получит такие функции (PhotoGeometry), перейти на них.
 */
object PhotoGestures {
    /** Минимальная длинная сторона фото, pt (FR-54). */
    const val MIN_LONG_SIDE_PT = 24f

    /** Нижняя граница масштаба s_min = 24 / max(w0, h0) (№11). */
    fun minScale(w0: Float, h0: Float): Float = MIN_LONG_SIDE_PT / max(w0, h0)

    /** Щипок: s = |p1−p2| / |p1⁰−p2⁰| — от начала жеста, не перемножением по кадрам (№11). */
    fun pinchScale(d0: Float, d1: Float, w0: Float, h0: Float): Float {
        if (d0 <= 0f) return 1f
        return max(d1 / d0, minScale(w0, h0))
    }

    /**
     * Угловой маркер: s = ((P−C)·(K0−C)) / |K0−C|², K0 — угол в начале жеста (№12).
     * s ≤ s_min (в т. ч. палец за центром, s < 0) → s_min: фото не переворачивается.
     */
    fun cornerScale(cx: Float, cy: Float, k0x: Float, k0y: Float, px: Float, py: Float, w0: Float, h0: Float): Float {
        val kx = k0x - cx; val ky = k0y - cy
        val k2 = kx * kx + ky * ky
        if (k2 <= 1e-6f) return 1f
        val s = ((px - cx) * kx + (py - cy) * ky) / k2
        return max(s, minScale(w0, h0))
    }

    /** Высота всегда из ширины и пропорций изображения (№11): отклонение пропорций = 0. */
    fun heightFor(w: Float, imgW: Int, imgH: Int): Float = w * imgH / imgW.toFloat()

    /** Угол прямой через два пальца φ = atan2(y2−y1, x2−x1), градусы (№13). */
    fun fingerAngle(x1: Float, y1: Float, x2: Float, y2: Float): Float =
        Math.toDegrees(atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())).toFloat()

    /** Приращение угла, приведённое к (−180°, 180°] (№13): 170° → −170° даёт +20°. */
    fun angleDelta(prev: Float, cur: Float): Float {
        var d = (cur - prev) % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }

    /** Маркер поворота над рамкой: θ = atan2(Py−Cy, Px−Cx) + 90° (№14). */
    fun handleAngle(cx: Float, cy: Float, px: Float, py: Float): Float =
        Math.toDegrees(atan2((py - cy).toDouble(), (px - cx).toDouble())).toFloat() + 90f

    /** Угол в [0, 360). */
    fun norm(deg: Float): Float { var d = deg % 360f; if (d < 0f) d += 360f; return if (d >= 360f) 0f else d }

    /** Прилипание к k·90° в пределах ±snap (№2); применяется к показываемому значению, «сырой» угол — отдельно. */
    fun snap(deg: Float, snapDeg: Float = 5f): Float {
        val k = Math.round(deg / 90f)
        return if (abs(deg - 90f * k) <= snapDeg) norm(90f * k) else norm(deg)
    }

    /** Центр фото не выходит за пределы страницы (FR-54). */
    fun clampCenter(x: Float, y: Float, pageW: Float, pageH: Float): Pair<Float, Float> =
        x.coerceIn(0f, pageW) to y.coerceIn(0f, pageH)

    /**
     * Размер при вставке (FR-53): ширина = 50 % ширины страницы; если высота при этом > 50 % высоты
     * страницы — ограничивается высота. Пропорции сохраняются.
     */
    fun insertSize(imgW: Int, imgH: Int, pageW: Float, pageH: Float, fraction: Float = 0.5f): Pair<Float, Float> {
        var w = pageW * fraction
        var h = heightFor(w, imgW, imgH)
        if (h > pageH * fraction) { h = pageH * fraction; w = h * imgW / imgH.toFloat() }
        // длинная сторона не меньше минимума
        val m = max(w, h)
        if (m < MIN_LONG_SIDE_PT) { val k = MIN_LONG_SIDE_PT / m; w *= k; h *= k }
        return w to h
    }

    /**
     * Центр вставки: центр видимой части страницы, сдвинутый так, чтобы фото без поворота целиком
     * помещалось на страницу (FR-53).
     */
    fun insertCenter(visCx: Float, visCy: Float, w: Float, h: Float, pageW: Float, pageH: Float): Pair<Float, Float> {
        val x = if (w >= pageW) pageW / 2 else visCx.coerceIn(w / 2, pageW - w / 2)
        val y = if (h >= pageH) pageH / 2 else visCy.coerceIn(h / 2, pageH - h / 2)
        return x to y
    }

    /** Расстояние между пальцами. */
    fun dist(x1: Float, y1: Float, x2: Float, y2: Float): Float = hypot(x2 - x1, y2 - y1)
}

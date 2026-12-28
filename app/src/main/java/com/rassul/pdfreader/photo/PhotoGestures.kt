package com.rassul.pdfreader.photo

import com.rassul.pdfreader.core.annot.PtPoint
import com.rassul.pdfreader.core.geometry.ImageGeometry
import kotlin.math.hypot
import kotlin.math.max

/*
 * Жесты фото — обёртка над :core ImageGeometry (формулы и контрольные примеры —
 * docs/math-review-v11.md №2, №11–14, раздел «Прилипание и жесты»; тесты — в :core).
 * Своей математики здесь нет: только перестановка аргументов под вызовы из PdfReaderView
 * (аудит v1.1: раньше формулы дублировались в :app).
 * Все длины — в пунктах страницы (жесты в px экрана делятся на масштаб px/pt, П10), углы — градусы,
 * по часовой на экране (Y вниз).
 */
object PhotoGestures {
    /** Минимальная длинная сторона фото, pt (FR-54). */
    const val MIN_LONG_SIDE_PT = ImageGeometry.MIN_LONG_SIDE_PT

    /** s_min = 24 / max(w0, h0) (№11). */
    fun minScale(w0: Float, h0: Float): Float = ImageGeometry.minScale(w0, h0)

    /** Щипок: s = |p1−p2| / |p1⁰−p2⁰| от начала жеста (№11), прижатый снизу к s_min. */
    fun pinchScale(d0: Float, d1: Float, w0: Float, h0: Float): Float =
        max(ImageGeometry.pinchScale(d0, d1), minScale(w0, h0))

    /** Угловой маркер: s = ((P−C)·(K0−C)) / |K0−C|² (№12); s ≤ s_min (в т. ч. s < 0) → s_min. */
    fun cornerScale(cx: Float, cy: Float, k0x: Float, k0y: Float, px: Float, py: Float, w0: Float, h0: Float): Float =
        max(ImageGeometry.cornerScale(cx, cy, PtPoint(k0x, k0y), PtPoint(px, py)), minScale(w0, h0))

    /** Высота из ширины и пропорций изображения (№11, как ImageGeometry.resized): отклонение пропорций 0. */
    fun heightFor(w: Float, imgW: Int, imgH: Int): Float = w * imgH / imgW

    /** φ = atan2(y2−y1, x2−x1), градусы (№13). */
    fun fingerAngle(x1: Float, y1: Float, x2: Float, y2: Float): Float =
        ImageGeometry.fingerAngle(PtPoint(x1, y1), PtPoint(x2, y2))

    /** Δ = φ_k − φ_{k−1}, приведённое к (−180°, 180°] (№13). */
    fun angleDelta(prev: Float, cur: Float): Float = ImageGeometry.rotationDelta(prev, cur)

    /** Маркер поворота: θ = atan2(Py−Cy, Px−Cx) + 90°, в [0, 360) (№14). */
    fun handleAngle(cx: Float, cy: Float, px: Float, py: Float): Float =
        ImageGeometry.handleRotation(cx, cy, PtPoint(px, py))

    /** Прилипание к k·90° в пределах ±snap (№2). */
    fun snap(deg: Float, snapDeg: Float = 5f): Float = ImageGeometry.snapRotation(deg, snapDeg)

    /** Центр фото в пределах страницы [0, W]×[0, H] (FR-54; то же, что ImageGeometry.clampCenter). */
    fun clampCenter(x: Float, y: Float, pageW: Float, pageH: Float): Pair<Float, Float> =
        x.coerceIn(0f, pageW) to y.coerceIn(0f, pageH)

    /**
     * Размер при вставке (FR-53) — ImageGeometry.insertSize; дополнительно длинная сторона не меньше
     * 24 pt (FR-54; срабатывает только на страницах меньше 48 pt).
     */
    fun insertSize(imgW: Int, imgH: Int, pageW: Float, pageH: Float): Pair<Float, Float> {
        var (w, h) = ImageGeometry.insertSize(pageW, pageH, imgW, imgH)
        val m = max(w, h)
        if (m < MIN_LONG_SIDE_PT) { val k = MIN_LONG_SIDE_PT / m; w *= k; h *= k }
        return w to h
    }

    /** Центр вставки (FR-53) — ImageGeometry.insertCenter. */
    fun insertCenter(visCx: Float, visCy: Float, w: Float, h: Float, pageW: Float, pageH: Float): Pair<Float, Float> =
        ImageGeometry.insertCenter(visCx, visCy, w, h, pageW, pageH).let { it.x to it.y }

    /** Расстояние между пальцами. */
    fun dist(x1: Float, y1: Float, x2: Float, y2: Float): Float = hypot(x2 - x1, y2 - y1)
}

package com.rassul.pdfreader.core.geometry

import com.rassul.pdfreader.core.annot.ImageAnnotation
import com.rassul.pdfreader.core.annot.PtPoint
import com.rassul.pdfreader.core.annot.PtRect

/*
 * КОНТРАКТ v1.1 (реализация — агент CORE, формулы — docs/math-review-v11.md).
 *
 * Все величины — в «координатах страницы» (пункты PDF, начало в левом верхнем углу видимой
 * страницы, ось Y вниз); углы на входе/выходе — в градусах, по часовой стрелке на экране
 * (в системе с Y вниз рост угла = поворот по часовой; math-review-v11 №1, №13).
 * Радианы — только внутри sin/cos/atan2.
 */
object ImageGeometry {
    /** Минимальная длинная сторона фото, pt (FR-54). */
    const val MIN_LONG_SIDE_PT = 24f

    /** Не обновлять угол двух пальцев, если они ближе этого (dp → вызывающий переводит сам), math-review-v11 №13. */
    const val MIN_FINGER_DIST_DP = 8f

    /**
     * 4 угла фото в координатах страницы: верх-лево, верх-право, низ-право, низ-лево (до поворота), по часовой.
     * math-review-v11 №1: P = C + (u·cosθ − v·sinθ, u·sinθ + v·cosθ),
     * (u,v): ЛВ(−w/2,−h/2), ПВ(w/2,−h/2), ПН(w/2,h/2), ЛН(−w/2,h/2).
     */
    fun corners(a: ImageAnnotation): List<PtPoint> =
        corners(a.centerX.toDouble(), a.centerY.toDouble(), a.widthPt.toDouble(), a.heightPt.toDouble(), a.rotationDeg.toDouble())
            .map { PtPoint(it[0].toFloat(), it[1].toFloat()) }

    /** То же в double: [ЛВ, ПВ, ПН, ЛН], каждый — (x, y). */
    fun corners(cx: Double, cy: Double, w: Double, h: Double, thetaDeg: Double): List<DoubleArray> {
        val t = Math.toRadians(thetaDeg)
        val c = Math.cos(t); val s = Math.sin(t)
        val uv = arrayOf(doubleArrayOf(-w / 2, -h / 2), doubleArrayOf(w / 2, -h / 2), doubleArrayOf(w / 2, h / 2), doubleArrayOf(-w / 2, h / 2))
        return uv.map { (u, v) -> doubleArrayOf(cx + u * c - v * s, cy + u * s + v * c) }
    }

    /** Оболочка углов. */
    fun bounds(a: ImageAnnotation): PtRect {
        val p = corners(a)
        return PtRect(p.minOf { it.x }, p.minOf { it.y }, p.maxOf { it.x }, p.maxOf { it.y })
    }

    /**
     * Попадание точки (координаты страницы) внутрь повёрнутого прямоугольника фото с допуском tolPt.
     * Обратный поворот (обращение №1): u = dx·cosθ + dy·sinθ, v = −dx·sinθ + dy·cosθ.
     */
    fun hits(a: ImageAnnotation, x: Float, y: Float, tolPt: Float): Boolean {
        val t = Math.toRadians(a.rotationDeg.toDouble())
        val c = Math.cos(t); val s = Math.sin(t)
        val dx = (x - a.centerX).toDouble(); val dy = (y - a.centerY).toDouble()
        val u = dx * c + dy * s
        val v = -dx * s + dy * c
        return Math.abs(u) <= a.widthPt / 2.0 + tolPt && Math.abs(v) <= a.heightPt / 2.0 + tolPt
    }

    /**
     * Прилипание угла к k·90° при отклонении ≤ snapDeg (FR-53/FR-54, math-review-v11 №2):
     * k = round(θ/90); |θ − 90k| ≤ snap → 90k mod 360; иначе θ mod 360 ∈ [0, 360).
     * Применять к показываемому/записываемому значению; «сырое» θ жеста хранить отдельно.
     */
    fun snapRotation(deg: Float, snapDeg: Float = 5f): Float {
        val d = deg.toDouble()
        val k = Math.rint(d / 90.0)
        val r = if (Math.abs(d - 90.0 * k) <= snapDeg + 1e-6) 90.0 * k else d
        return norm360(r).toFloat()
    }

    /** Угол в [0, 360); значения, отличающиеся от 360 меньше чем на 0,005°, → 0 (math-review-v11 П9). */
    fun norm360(deg: Double): Double {
        var r = deg % 360.0
        if (r < 0) r += 360.0
        if (r >= 360.0 - 0.005) r = 0.0
        return r
    }

    /** Приведение разности углов к (−180°, 180°] (math-review-v11 №13). */
    fun normDelta(deg: Double): Double {
        var r = deg % 360.0
        if (r <= -180.0) r += 360.0
        if (r > 180.0) r -= 360.0
        return r
    }

    // ---------------------------------------------------------------- жесты (math-review-v11 №11–14)

    /** s_min = 24 / max(w0, h0) (FR-54, №11). */
    fun minScale(w0: Float, h0: Float): Float = MIN_LONG_SIDE_PT / maxOf(w0, h0)

    /**
     * Новый размер при масштабе s от размеров начала жеста: s прижимается снизу к s_min,
     * w = w0·s, h = w · H_px / W_px (пропорции изображения, отклонение 0) — №11.
     */
    fun resized(start: ImageAnnotation, s: Float): ImageAnnotation {
        val k = maxOf(s, minScale(start.widthPt, start.heightPt))
        val w = start.widthPt * k
        val h = w * start.image.heightPx / start.image.widthPx
        return start.copy(widthPt = w, heightPt = h)
    }

    /** Щипок: s = |p1−p2| / |p1⁰−p2⁰| — отношение к расстоянию в начале жеста (№11). Единицы d0/d1 любые одинаковые. */
    fun pinchScale(d0: Float, d1: Float): Float = if (d0 <= 0f) 1f else d1 / d0

    /** Угловой маркер: s = ((P−C)·(K0−C)) / |K0−C|², K0 — угол в начале жеста (№12). Может быть ≤ 0 — прижмёт [resized]. */
    fun cornerScale(cx: Float, cy: Float, k0: PtPoint, p: PtPoint): Float {
        val kx = (k0.x - cx).toDouble(); val ky = (k0.y - cy).toDouble()
        val n2 = kx * kx + ky * ky
        if (n2 <= 0.0) return 1f
        return (((p.x - cx) * kx + (p.y - cy) * ky) / n2).toFloat()
    }

    /** Угол прямой через два пальца, градусы: φ = atan2(y2−y1, x2−x1) (экран, Y вниз ⇒ рост = по часовой), №13. */
    fun fingerAngle(p1: PtPoint, p2: PtPoint): Float =
        Math.toDegrees(Math.atan2((p2.y - p1.y).toDouble(), (p2.x - p1.x).toDouble())).toFloat()

    /** Приращение «сырого» угла: Δ = φ_k − φ_{k−1}, приведённое к (−180°, 180°] (№13). */
    fun rotationDelta(prevDeg: Float, curDeg: Float): Float = normDelta((curDeg - prevDeg).toDouble()).toFloat()

    /** Маркер поворота над рамкой: θ = atan2(Py−Cy, Px−Cx) + 90°, в [0, 360) (№14). */
    fun handleRotation(cx: Float, cy: Float, p: PtPoint): Float =
        norm360(Math.toDegrees(Math.atan2((p.y - cy).toDouble(), (p.x - cx).toDouble())) + 90.0).toFloat()

    /** Центр фото не выходит за страницу (FR-54): прижать к [0, W]×[0, H]. */
    fun clampCenter(a: ImageAnnotation, pageW: Float, pageH: Float): ImageAnnotation =
        a.copy(centerX = a.centerX.coerceIn(0f, pageW), centerY = a.centerY.coerceIn(0f, pageH))

    /**
     * Размер фото при вставке (FR-53): ширина = 50 % ширины страницы; если высота при этом больше 50 %
     * высоты страницы — ограничивается высота. Пропорции изображения сохраняются. Возвращает (w, h) в pt.
     */
    fun insertSize(pageW: Float, pageH: Float, imgWpx: Int, imgHpx: Int): Pair<Float, Float> {
        var w = pageW * 0.5f
        var h = w * imgHpx / imgWpx
        if (h > pageH * 0.5f) { h = pageH * 0.5f; w = h * imgWpx / imgHpx }
        return w to h
    }

    /**
     * Центр при вставке: центр видимой части страницы, сдвинутый так, чтобы фото (w×h, угол 0)
     * целиком помещалось на странице (FR-53).
     */
    fun insertCenter(visibleCx: Float, visibleCy: Float, w: Float, h: Float, pageW: Float, pageH: Float): PtPoint {
        fun fit(c: Float, half: Float, size: Float) = if (2 * half >= size) size / 2 else c.coerceIn(half, size - half)
        return PtPoint(fit(visibleCx, w / 2, pageW), fit(visibleCy, h / 2, pageH))
    }

    /**
     * Уменьшение изображения до длинной стороны ≤ maxSide px с сохранением пропорций (FR-52 п.3);
     * меньшие не увеличиваются. Короткая сторона — round(short·max/long), не меньше 1.
     */
    fun fitLongSide(wPx: Int, hPx: Int, maxSide: Int = 2048): Pair<Int, Int> {
        val long = maxOf(wPx, hPx)
        if (long <= maxSide) return wPx to hPx
        val k = maxSide.toDouble() / long
        val w = if (wPx >= hPx) maxSide else maxOf(1, Math.round(wPx * k).toInt())
        val h = if (hPx > wPx) maxSide else maxOf(1, Math.round(hPx * k).toInt())
        return w to h
    }
}

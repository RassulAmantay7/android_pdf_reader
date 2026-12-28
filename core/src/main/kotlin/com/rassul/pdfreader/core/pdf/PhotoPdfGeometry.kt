package com.rassul.pdfreader.core.pdf

import com.rassul.pdfreader.core.geometry.ImageGeometry

/**
 * Геометрия фото-Stamp и внешнего вида аннотаций в пространстве PDF (docs/math-review-v11.md).
 *
 * Матрица PDF [a b c d e f] действует на вектор-строку: [x' y' 1] = [x y 1]·M (ISO 32000-1 §8.3.4);
 * [mul] (m, n) = «сначала m, потом n».
 */
object PhotoPdfGeometry {

    val IDENTITY = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

    /** Произведение m·n (ISO 32000-1 §8.3.4: сначала m, затем n). */
    fun mul(m: DoubleArray, n: DoubleArray): DoubleArray = doubleArrayOf(
        m[0] * n[0] + m[1] * n[2],
        m[0] * n[1] + m[1] * n[3],
        m[2] * n[0] + m[3] * n[2],
        m[2] * n[1] + m[3] * n[3],
        m[4] * n[0] + m[5] * n[2] + n[4],
        m[4] * n[1] + m[5] * n[3] + n[5],
    )

    /** Образ точки: x' = a·x + c·y + e, y' = b·x + d·y + f (§8.3.4). */
    fun apply(m: DoubleArray, x: Double, y: Double): DoubleArray =
        doubleArrayOf(m[0] * x + m[2] * y + m[4], m[1] * x + m[3] * y + m[5])

    /** Оболочка [x0 y0 x1 y1] прямоугольника [bx0 by0 bx1 by1] под матрицей m (§12.5.5 шаг a). */
    fun transformedBox(box: DoubleArray, m: DoubleArray): DoubleArray {
        val pts = listOf(apply(m, box[0], box[1]), apply(m, box[2], box[1]), apply(m, box[2], box[3]), apply(m, box[0], box[3]))
        return doubleArrayOf(pts.minOf { it[0] }, pts.minOf { it[1] }, pts.maxOf { it[0] }, pts.maxOf { it[1] })
    }

    /**
     * Матрица A алгоритма ISO 32000-1 §12.5.5 (шаг b): отображает оболочку BBox·Matrix на /Rect.
     * A = [sx 0 0 sy Rx0−sx·x0 Ry0−sy·y0], sx = (Rx1−Rx0)/(x1−x0), sy = (Ry1−Ry0)/(y1−y0).
     * Вырожденная по оси оболочка (< 1e-6) → по этой оси s = 1 и только сдвиг (math-review-v11 П4,
     * как pdfium CFX_Matrix::MatchRect). Обе оси вырождены → null (не рисовать, FR-62в).
     * Итоговая матрица формы AA = Matrix·A (§12.5.5 шаг c); при Do формы /Matrix применяет сам Do (§8.10.1),
     * поэтому в поток страницы пишется A, а не AA (math-review-v11 П2).
     */
    fun appearanceA(bbox: DoubleArray, matrix: DoubleArray, rect: DoubleArray): DoubleArray? {
        val b = transformedBox(bbox, matrix)
        val dx = b[2] - b[0]; val dy = b[3] - b[1]
        val degX = dx < 1e-6; val degY = dy < 1e-6
        if (degX && degY) return null
        val sx = if (degX) 1.0 else (rect[2] - rect[0]) / dx
        val sy = if (degY) 1.0 else (rect[3] - rect[1]) / dy
        return doubleArrayOf(sx, 0.0, 0.0, sy, rect[0] - sx * b[0], rect[1] - sy * b[1])
    }

    /**
     * Матрица фото F (единичный квадрат изображения → пространство PDF), math-review-v11 №5–6:
     * изображение рисуется в единичный квадрат, строка 0 — у y = 1 (ISO 32000-1 §8.9.4, §8.3.2), поэтому
     * (a,b) = ПВ_pdf − ЛВ_pdf; (c,d) = ЛВ_pdf − ЛН_pdf; (e,f) = ЛН_pdf. Коэффициенты округлены до 1e-4
     * (как пишутся в поток, П9) — /Rect считается уже от округлённой F.
     */
    fun photoMatrix(cx: Double, cy: Double, w: Double, h: Double, thetaDeg: Double, g: PageGeometry): DoubleArray {
        val c = ImageGeometry.corners(cx, cy, w, h, thetaDeg).map { g.toPdf(it[0], it[1]) }
        val tl = c[0]; val tr = c[1]; val bl = c[3]
        val f = doubleArrayOf(tr[0] - tl[0], tr[1] - tl[1], tl[0] - bl[0], tl[1] - bl[1], bl[0], bl[1])
        return DoubleArray(6) { round4(f[it]) }
    }

    /** /Rect фото, вариант B (math-review-v11 №9): оболочка F·[0 0 1 1], округлённая наружу до целых. */
    fun photoRect(f: DoubleArray): DoubleArray {
        val b = transformedBox(doubleArrayOf(0.0, 0.0, 1.0, 1.0), f)
        // 1e-9: оболочка, совпадающая с целым числом с ошибкой округления, не расширяется на 1 pt.
        return doubleArrayOf(Math.floor(b[0] + 1e-9), Math.floor(b[1] + 1e-9), Math.ceil(b[2] - 1e-9), Math.ceil(b[3] - 1e-9))
    }

    /** Результат восстановления (FR-56) в координатах страницы. */
    class Placement(
        val cx: Double, val cy: Double, val w: Double, val h: Double, val thetaDeg: Double,
        /** |cos(U,V)| = |U·V|/(w·h): 0 для прямоугольника. */
        val cosUV: Double,
        /** U_x·V_y − U_y·V_x (координаты страницы, Y вниз): > 0 — без зеркаливания. */
        val cross: Double,
    ) {
        /** Проверка «это прямоугольник без зеркаливания» (math-review-v11 №10). */
        val isRect: Boolean get() = w > 0 && h > 0 && cosUV <= 1e-3 && cross > 0
    }

    /**
     * Восстановление по итоговой матрице изображения AA (единичный квадрат → PDF), math-review-v11 №10:
     * ЛН=(e,f), ПН=(e+a,f+b), ЛВ=(e+c,f+d), ПВ=(e+a+c,f+b+d) → в страницу (№4);
     * U = ПВ−ЛВ, V = ЛН−ЛВ; w = |U|, h = |V|, θ = atan2(U_y,U_x) mod 360 (round 2 знака); центр = (ЛВ+ПН)/2.
     */
    fun restore(aa: DoubleArray, g: PageGeometry): Placement {
        val (a, b, c, d, e) = aa
        val f = aa[5]
        val bl = g.toPage(e, f)
        val br = g.toPage(e + a, f + b)
        val tl = g.toPage(e + c, f + d)
        val tr = g.toPage(e + a + c, f + b + d)
        val ux = tr[0] - tl[0]; val uy = tr[1] - tl[1]
        val vx = bl[0] - tl[0]; val vy = bl[1] - tl[1]
        val w = Math.hypot(ux, uy); val h = Math.hypot(vx, vy)
        val cos = if (w > 0 && h > 0) Math.abs(ux * vx + uy * vy) / (w * h) else 1.0
        val theta = ImageGeometry.norm360(Math.round(Math.toDegrees(Math.atan2(uy, ux)) * 100.0) / 100.0)
        return Placement((tl[0] + br[0]) / 2, (tl[1] + br[1]) / 2, w, h, theta, cos, ux * vy - uy * vx)
    }

    fun round4(v: Double): Double = Math.round(v * 10000.0) / 10000.0
}

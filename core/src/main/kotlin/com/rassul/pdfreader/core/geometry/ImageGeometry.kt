package com.rassul.pdfreader.core.geometry

import com.rassul.pdfreader.core.annot.ImageAnnotation
import com.rassul.pdfreader.core.annot.PtPoint
import com.rassul.pdfreader.core.annot.PtRect

/* КОНТРАКТ v1.1 (реализация — агент CORE, формулы — docs/math-review-v11.md). */
object ImageGeometry {
    /** 4 угла фото в координатах страницы: верх-лево, верх-право, низ-право, низ-лево (до поворота), по часовой. */
    fun corners(a: ImageAnnotation): List<PtPoint> = TODO("CORE")
    /** Оболочка углов. */
    fun bounds(a: ImageAnnotation): PtRect = TODO("CORE")
    /** Попадание точки (координаты страницы) внутрь повёрнутого прямоугольника фото с допуском tolPt. */
    fun hits(a: ImageAnnotation, x: Float, y: Float, tolPt: Float): Boolean = TODO("CORE")
    /** Прилипание угла к k·90° при отклонении ≤ snapDeg (FR-53). */
    fun snapRotation(deg: Float, snapDeg: Float = 5f): Float = TODO("CORE")
}

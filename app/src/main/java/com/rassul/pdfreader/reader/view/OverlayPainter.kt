package com.rassul.pdfreader.reader.view

import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.rassul.pdfreader.core.annot.Annotation
import com.rassul.pdfreader.core.annot.HighlightAnnotation
import com.rassul.pdfreader.core.annot.ImageAnnotation
import android.graphics.Bitmap
import com.rassul.pdfreader.core.annot.InkAnnotation
import com.rassul.pdfreader.core.annot.NoteAnnotation
import com.rassul.pdfreader.core.annot.PtPoint
import com.rassul.pdfreader.core.geometry.AnnotationGeometry
import java.util.IdentityHashMap

/**
 * Рисование оверлеев страницы. Холст уже переведён в координаты страницы (пункты):
 * translate(левый верх страницы на экране) + scale(px на pt). Поэтому толщины задаются в пунктах
 * и масштабируются вместе с zoom (w_pt = w_px / s).
 * Цвета оверлеев — свои константы (Ui.* пока не готов).
 */
internal class OverlayPainter {
    companion object {
        const val SEARCH_FILL = 0x55FFD54F
        const val SEARCH_CURRENT_FILL = 0x88FF9800.toInt()
        const val SEARCH_CURRENT_STROKE = 0xFFE65100.toInt()
        const val SELECTION_FILL = 0x553D8BFF
        const val HANDLE_COLOR = 0xFF2F6FEB.toInt()
        const val NOTE_COLOR_DEFAULT = 0xFFFFC107.toInt()
        /** Непрозрачность заливки HighlightAnnotation на экране. */
        const val HIGHLIGHT_ALPHA = 0.40f
    }

    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val notePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pathCache = IdentityHashMap<InkAnnotation, Path>()
    private val tmpRect = RectF()

    /** Путь из точек со сглаживанием квадратичными кривыми (AnnotationGeometry.smooth). */
    fun buildPath(points: List<PtPoint>, into: Path = Path()): Path {
        val sm = AnnotationGeometry.smooth(points) ?: return into
        into.moveTo(sm.first.x, sm.first.y)
        for (s in sm.second) into.quadTo(s.cx, s.cy, s.x, s.y)
        return into
    }

    private fun inkPath(a: InkAnnotation): Path = pathCache.getOrPut(a) {
        val p = Path(); for (s in a.strokes) buildPath(s, p); p
    }

    /** Убрать из кэша путей пометки, которых больше нет в сеансе. */
    fun retain(alive: Collection<Annotation>) {
        if (pathCache.isEmpty()) return
        val set = java.util.Collections.newSetFromMap(IdentityHashMap<Annotation, Boolean>()).apply { addAll(alive) }
        pathCache.keys.retainAll { it in set }
    }

    fun drawInk(c: Canvas, color: Int, widthPt: Float, opacity: Float, path: Path) {
        inkPaint.color = color
        inkPaint.alpha = (Color.alpha(color) * opacity.coerceIn(0f, 1f)).toInt()
        inkPaint.strokeWidth = widthPt
        c.drawPath(path, inkPaint)
    }

    /**
     * Пометки страницы. noteSizePt — размер значка заметки в пунктах (не меньше ICON_SIZE_PT,
     * на экране — не меньше ~28dp, чтобы попасть пальцем). multiply — режим «маркер умножением»
     * (днём текст под маркером остаётся тёмным).
     */
    fun drawAnnotations(c: Canvas, list: List<Annotation>, noteSizePt: Float, multiply: Boolean) {
        for (a in list) when (a) {
            is InkAnnotation -> drawInk(c, a.color, a.widthPt, a.opacity, inkPath(a))
            is HighlightAnnotation -> {
                fillPaint.color = a.color
                fillPaint.alpha = (255 * HIGHLIGHT_ALPHA).toInt()
                fillPaint.blendMode = if (multiply) BlendMode.MULTIPLY else null
                for (r in a.rects) { tmpRect.set(r.left, r.top, r.right, r.bottom); c.drawRect(tmpRect, fillPaint) }
                fillPaint.blendMode = null
            }
            is NoteAnnotation -> drawNoteIcon(c, a.at.x, a.at.y, noteSizePt, a.color)
            is ImageAnnotation -> Unit // фото рисуются отдельным проходом drawImage (без ночного фильтра)
        }
    }

    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val imgMatrix = android.graphics.Matrix()

    /**
     * Фото (v1.1). Холст в координатах страницы. Геометрия — docs/math-review-v11.md №1:
     * центр (cx, cy), размеры w×h, поворот θ по часовой (Y вниз) — это ровно Canvas.rotate(θ)
     * вокруг центра. Растр растягивается в прямоугольник [−w/2, w/2]×[−h/2, h/2] (ЛВ растра → ЛВ фото, №5–6).
     * bitmap == null — растр ещё декодируется: серая заглушка.
     */
    fun drawImage(c: Canvas, a: ImageAnnotation, bitmap: Bitmap?) {
        val save = c.save()
        c.translate(a.centerX, a.centerY)
        c.rotate(a.rotationDeg)
        tmpRect.set(-a.widthPt / 2f, -a.heightPt / 2f, a.widthPt / 2f, a.heightPt / 2f)
        if (bitmap != null && !bitmap.isRecycled) {
            imgMatrix.setRectToRect(RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat()), tmpRect, android.graphics.Matrix.ScaleToFit.FILL)
            imagePaint.alpha = (255 * a.opacity.coerceIn(0f, 1f)).toInt()
            c.drawBitmap(bitmap, imgMatrix, imagePaint)
        } else {
            fillPaint.color = 0x33808080
            fillPaint.blendMode = null
            c.drawRect(tmpRect, fillPaint)
        }
        c.restoreToCount(save)
    }

    /**
     * Рамка выделенного фото с маркерами (координаты страницы; размеры маркеров — в пунктах,
     * пересчитанных из dp вызывающим). Маркеры: 4 угла + круг поворота над верхней стороной.
     */
    fun drawImageSelection(c: Canvas, a: ImageAnnotation, strokePt: Float, handlePt: Float, rotateOffsetPt: Float) {
        val save = c.save()
        c.translate(a.centerX, a.centerY)
        c.rotate(a.rotationDeg)
        val hw = a.widthPt / 2f; val hh = a.heightPt / 2f
        framePaint.color = HANDLE_COLOR
        framePaint.strokeWidth = strokePt
        c.drawRect(-hw, -hh, hw, hh, framePaint)
        c.drawLine(0f, -hh, 0f, -hh - rotateOffsetPt, framePaint)
        fillPaint.blendMode = null
        for ((x, y) in listOf(-hw to -hh, hw to -hh, hw to hh, -hw to hh)) {
            fillPaint.color = 0xFFFFFFFF.toInt(); c.drawCircle(x, y, handlePt, fillPaint)
            c.drawCircle(x, y, handlePt, framePaint)
        }
        fillPaint.color = HANDLE_COLOR
        c.drawCircle(0f, -hh - rotateOffsetPt, handlePt * 1.1f, fillPaint)
        framePaint.color = 0xFFFFFFFF.toInt()
        framePaint.strokeWidth = strokePt * 0.8f
        c.drawCircle(0f, -hh - rotateOffsetPt, handlePt * 0.55f, framePaint)
        c.restoreToCount(save)
    }

    /** Значок-стикер: квадрат со скруглением, загнутый уголок и три «строки». */
    fun drawNoteIcon(c: Canvas, x: Float, y: Float, size: Float, color: Int) {
        val r = size * 0.18f
        notePaint.style = Paint.Style.FILL
        notePaint.color = 0x55000000
        tmpRect.set(x + size * 0.06f, y + size * 0.08f, x + size * 1.06f, y + size * 1.08f)
        c.drawRoundRect(tmpRect, r, r, notePaint) // тень
        notePaint.color = color
        tmpRect.set(x, y, x + size, y + size)
        c.drawRoundRect(tmpRect, r, r, notePaint)
        notePaint.color = 0xCC5D4037.toInt()
        notePaint.strokeWidth = size * 0.07f
        notePaint.style = Paint.Style.STROKE
        notePaint.strokeCap = Paint.Cap.ROUND
        for (i in 1..3) {
            val ly = y + size * (0.22f + 0.2f * i)
            c.drawLine(x + size * 0.22f, ly, x + size * (if (i == 3) 0.6f else 0.78f), ly, notePaint)
        }
    }

    fun drawRects(c: Canvas, rects: List<RectF>, fill: Int, stroke: Int?, strokeWidthPt: Float) {
        fillPaint.color = fill
        for (r in rects) c.drawRect(r, fillPaint)
        if (stroke != null) {
            strokePaint.color = stroke; strokePaint.strokeWidth = strokeWidthPt
            for (r in rects) c.drawRect(r, strokePaint)
        }
    }

    /** Ручка выделения (экранные координаты): «капля» под точкой (x, y). */
    fun drawHandle(c: Canvas, x: Float, y: Float, radius: Float, left: Boolean) {
        fillPaint.color = HANDLE_COLOR
        // Как у системных ручек: круг смещён наружу, острый угол указывает на край выделения.
        if (left) {
            c.drawCircle(x - radius, y + radius, radius, fillPaint)
            c.drawRect(x - radius, y, x, y + radius, fillPaint)
        } else {
            c.drawCircle(x + radius, y + radius, radius, fillPaint)
            c.drawRect(x, y, x + radius, y + radius, fillPaint)
        }
    }
}

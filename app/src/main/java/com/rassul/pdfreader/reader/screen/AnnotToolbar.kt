package com.rassul.pdfreader.reader.screen

import android.app.Dialog
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import com.rassul.pdfreader.core.annot.ImageAnnotation
import com.rassul.pdfreader.reader.ReaderActivity
import com.rassul.pdfreader.reader.Tool
import com.rassul.pdfreader.ui.Icon
import com.rassul.pdfreader.ui.ToggleIcon
import com.rassul.pdfreader.ui.Ui

/**
 * Нижняя плавающая панель режима пометок: Перо, Маркер, Ластик, Заметка, цвет/толщина,
 * Отменить/Повторить, Готово.
 */
internal class AnnotToolbar(private val a: ReaderActivity) {
    companion object {
        val PEN_COLORS = listOf(
            0xFF212121.toInt(), // чёрный
            0xFF2962FF.toInt(), // синий
            0xFFD50000.toInt(), // красный
            0xFF00C853.toInt(), // зелёный
            0xFFFF6D00.toInt(), // оранжевый
            0xFFAA00FF.toInt(), // фиолетовый
        )
        val MARKER_COLORS = listOf(
            0xFFFFEB3B.toInt(), // жёлтый
            0xFF76FF03.toInt(), // салатовый
            0xFFFF4081.toInt(), // розовый
            0xFF40C4FF.toInt(), // голубой
            0xFFFFAB40.toInt(), // оранжевый
            0xFFE040FB.toInt(), // сиреневый
        )
        val PEN_WIDTHS = listOf("Тонкая" to 1f, "Средняя" to 2.5f, "Толстая" to 5f)
    }

    val view: View
    private val tools = ArrayList<Pair<Tool, ToggleIcon>>()
    private val colorDot: ColorDotView
    private val undoBtn: View
    private val redoBtn: View
    private val photoRow: View
    private val photoDelete: View
    private val photoFront: View
    private val photoRotate: View
    private val photoBigger: View
    private val photoSmaller: View
    private val photoHint: View
    private var updating = false

    init {
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(a, 6), Ui.dp(a, 4), Ui.dp(a, 6), Ui.dp(a, 4))
        }
        fun tool(t: Tool, icon: Icon, desc: String) {
            val ti = Ui.toggleIconButton(a, icon, desc) { checked ->
                if (!updating) {
                    select(if (checked) t else Tool.NONE)
                    // «Фото»: сразу выбор источника; отмена оставляет инструмент — можно править имеющиеся фото
                    if (checked && t == Tool.PHOTO && a.view.annotations.all.none { it is ImageAnnotation }) a.showPhotoSourceSheet()
                }
            }
            tools += t to ti
            row.addView(ti.view)
        }
        tool(Tool.PEN, Icon.PEN, "Перо")
        tool(Tool.HIGHLIGHTER, Icon.HIGHLIGHTER, "Маркер")
        tool(Tool.ERASER, Icon.ERASER, "Ластик")
        tool(Tool.NOTE, Icon.NOTE, "Заметка")
        tool(Tool.PHOTO, Icon.IMAGE, "Фото")
        colorDot = ColorDotView(a, Ui.dp(a, 48), Ui.colors.outline).apply {
            contentDescription = "Цвет и толщина"
            isClickable = true
            isFocusable = true
            setOnClickListener { showColorSheet() }
        }
        row.addView(colorDot)
        row.addView(divider())
        undoBtn = Ui.iconButton(a, Icon.UNDO, "Отменить") { a.view.undo(); a.onAnnotationsEdited() }
        redoBtn = Ui.iconButton(a, Icon.REDO, "Повторить") { a.view.redo(); a.onAnnotationsEdited() }
        row.addView(undoBtn)
        row.addView(redoBtn)
        row.addView(divider())
        row.addView(Ui.iconButton(a, Icon.CHECK, "Готово") { a.setEditMode(false) })

        val scroll = HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false
            background = Ui.panelBackground(a, 28f)
            elevation = Ui.dp(a, 6).toFloat()
            addView(row)
        }
        // v1.1: ряд действий с фото (виден с инструментом «Фото»), над основной панелью
        val prow = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(a, 6), Ui.dp(a, 2), Ui.dp(a, 6), Ui.dp(a, 2))
        }
        prow.addView(Ui.iconButton(a, Icon.ADD, "Добавить фото") { a.showPhotoSourceSheet() })
        prow.addView(divider())
        photoDelete = Ui.iconButton(a, Icon.DELETE, "Удалить фото") { if (a.view.deleteSelectedImage()) a.onAnnotationsEdited() }
        photoFront = Ui.iconButton(a, Icon.LAYER_UP, "На передний план") { if (a.view.bringSelectedImageToFront()) a.onAnnotationsEdited() }
        photoRotate = Ui.iconButton(a, Icon.ROTATE, "Повернуть на 90°") { if (a.view.rotateSelectedImage90()) a.onAnnotationsEdited() }
        photoBigger = Ui.iconButton(a, Icon.ZOOM_IN, "Увеличить фото") { if (a.view.scaleSelectedImage(1.1f)) a.onAnnotationsEdited() }
        photoSmaller = Ui.iconButton(a, Icon.ZOOM_OUT, "Уменьшить фото") { if (a.view.scaleSelectedImage(1f / 1.1f)) a.onAnnotationsEdited() }
        for (b in listOf(photoDelete, photoFront, photoRotate, photoBigger, photoSmaller)) prow.addView(b)
        photoHint = Ui.label(a, "Коснитесь фото, чтобы выделить").apply { setPadding(Ui.dp(a, 8), 0, Ui.dp(a, 8), 0) }
        prow.addView(photoHint)
        photoRow = HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false
            background = Ui.panelBackground(a, 28f)
            elevation = Ui.dp(a, 6).toFloat()
            addView(prow)
            visibility = View.GONE
        }
        // центрируем панели по горизонтали
        view = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(photoRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = Ui.dp(a, 8); gravity = Gravity.CENTER_HORIZONTAL
            })
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            visibility = View.GONE
        }
        refresh()
    }

    private fun divider(): View = View(a).apply {
        setBackgroundColor(Ui.colors.outline)
        layoutParams = LinearLayout.LayoutParams(Ui.dp(a, 1), Ui.dp(a, 28)).apply {
            marginStart = Ui.dp(a, 4); marginEnd = Ui.dp(a, 4)
        }
    }

    fun select(t: Tool) {
        a.view.tool = t
        a.view.clearSelection()
        refresh()
    }

    fun refresh() {
        val t = a.view.tool
        updating = true
        try { for ((tt, ti) in tools) if (ti.checked != (tt == t)) ti.checked = (tt == t) } finally { updating = false }
        colorDot.color = if (t == Tool.HIGHLIGHTER) a.view.highlighterColor else a.view.penColor
        val ann = a.view.annotations
        setEnabled(undoBtn, ann.canUndo)
        setEnabled(redoBtn, ann.canRedo)
        photoRow.visibility = if (t == Tool.PHOTO) View.VISIBLE else View.GONE
        onImageSelection(a.view.selectedImage)
    }

    /** Выделение фото изменилось: включить/выключить кнопки действий. */
    fun onImageSelection(sel: ImageAnnotation?) {
        val on = sel != null
        for (b in listOf(photoDelete, photoFront, photoRotate, photoBigger, photoSmaller)) b.visibility = if (on) View.VISIBLE else View.GONE
        photoHint.visibility = if (on) View.GONE else View.VISIBLE
        val ann = a.view.annotations
        setEnabled(undoBtn, ann.canUndo)
        setEnabled(redoBtn, ann.canRedo)
    }

    private fun setEnabled(v: View, on: Boolean) {
        v.isEnabled = on
        v.alpha = if (on) 1f else 0.38f
    }

    private fun showColorSheet() {
        val marker = a.view.tool == Tool.HIGHLIGHTER
        val content = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(a, 16), Ui.dp(a, 4), Ui.dp(a, 16), Ui.dp(a, 16))
        }
        var dlg: Dialog? = null
        content.addView(Ui.body(a, if (marker) "Цвет маркера" else "Цвет пера", secondary = true))
        val colors = if (marker) MARKER_COLORS else PEN_COLORS
        val selected = if (marker) a.view.highlighterColor else a.view.penColor
        content.addView(Ui.colorRow(a, colors, selected) { argb ->
            if (marker) a.view.highlighterColor = argb else a.view.penColor = argb
            refresh()
            if (marker) dlg?.dismiss()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(a, 8); bottomMargin = Ui.dp(a, 16)
        })
        if (!marker) {
            content.addView(Ui.body(a, "Толщина пера", secondary = true))
            val row = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, Ui.dp(a, 8), 0, 0)
            }
            for ((label, w) in PEN_WIDTHS) {
                val sel = kotlin.math.abs(a.view.penWidthPt - w) < 0.01f
                row.addView(Ui.button(a, label, primary = sel) {
                    a.view.penWidthPt = w
                    if (a.view.tool != Tool.PEN) select(Tool.PEN)
                    dlg?.dismiss()
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = Ui.dp(a, 8)
                })
            }
            content.addView(row)
        }
        dlg = Ui.showSheet(a, if (marker) "Маркер" else "Перо", content)
    }
}

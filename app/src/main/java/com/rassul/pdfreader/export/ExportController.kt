package com.rassul.pdfreader.export

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.RenderParams
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.rassul.pdfreader.core.annot.Annotation
import com.rassul.pdfreader.core.annot.ImageAnnotation
import com.rassul.pdfreader.core.export.PageRanges
import com.rassul.pdfreader.core.export.RasterMath
import com.rassul.pdfreader.core.pdf.PdfFlattener
import com.rassul.pdfreader.core.pdf.PdfFormatException
import com.rassul.pdfreader.core.pdf.PdfRewriter
import com.rassul.pdfreader.photo.PhotoPrep
import com.rassul.pdfreader.provider.FilesProvider
import com.rassul.pdfreader.reader.PdfDoc
import com.rassul.pdfreader.reader.ReaderActivity
import com.rassul.pdfreader.reader.screen.FileIo
import com.rassul.pdfreader.reader.screen.SaveController
import com.rassul.pdfreader.reader.screen.TooLargeException
import com.rassul.pdfreader.reader.screen.UserMessageException
import com.rassul.pdfreader.reader.screen.unwrap
import com.rassul.pdfreader.reader.view.OverlayPainter
import com.rassul.pdfreader.ui.Icon
import com.rassul.pdfreader.ui.SheetItem
import com.rassul.pdfreader.ui.Tokens
import com.rassul.pdfreader.ui.Ui
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.IdentityHashMap
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Меню «Экспорт» (FR-58…FR-62): «Поделиться PDF», «Страницы как картинки», «Сплющенный PDF».
 * Экспорт отражает текущее состояние (в т. ч. несохранённое) и собирается во временных файлах
 * той же цепочкой, что и сохранение (SaveController.build); исходный файл не меняется.
 * Длинная работа — в своём потоке; всё, что трогает PdfRenderer, — через doc.worker (PDFium не
 * потокобезопасен). Прогресс «Страница N из K» и «Отмена» (отмена удаляет недоделанные файлы).
 */
internal class ExportController(private val a: ReaderActivity) {
    companion object {
        const val REQ_CREATE_FLAT = 4102
        private const val SHARE_WARN_COUNT = 50
        private const val PREFS = "export"
    }

    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "export").apply { isDaemon = true } }
    private val prefs by lazy { a.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private var cancel: AtomicBoolean? = null
    private var pendingFlat: File? = null
    @Volatile private var flatNote = ""
    val busy: Boolean get() = cancel != null

    fun shutdown() { cancel?.set(true); exec.shutdownNow() }

    fun showMenu() {
        val d = a.doc ?: return
        var dlg: Dialog? = null
        fun item(t: String, icon: Icon, sub: String, f: () -> Unit) = SheetItem(t, icon = icon, secondary = sub) { dlg?.dismiss(); f() }
        dlg = Ui.showListSheet(a, "Экспорт", listOf(
            item("Поделиться PDF", Icon.SHARE, "Отправить файл с пометками и фото") { sharePdf(d) },
            item("Страницы как картинки", Icon.IMAGE, "PNG или JPG в галерею или «Поделиться»") { showImagesDialog(d) },
            item("Сплющенный PDF", Icon.COPY, "Пометки и фото станут частью страниц") { flatMenu(d) },
        ))
    }

    private fun baseName(d: PdfDoc) = d.displayName.replace(Regex("\\.pdf$", RegexOption.IGNORE_CASE), "").ifBlank { "Документ" }

    /** Имя файла без символов, недопустимых в путях. */
    private fun safe(name: String) = name.replace(Regex("[/\\\\:*?\"<>|\\u0000]"), "_").take(120)

    // ------------------------------------------------------------------ общий запуск

    private fun run(title: String, job: (AtomicBoolean, (String) -> Unit) -> Unit) {
        if (cancel != null) { Ui.toast(a, "Экспорт уже идёт"); return }
        val c = AtomicBoolean(false)
        cancel = c
        a.showProgress(title) { c.set(true); a.setProgressText("Отменяем…") }
        try {
            exec.execute {
                try {
                    job(c) { text -> a.bg.ui { if (cancel === c) a.setProgressText(text) } }
                } catch (e: Throwable) {
                    val u = unwrap(e)
                    if (!c.get()) {
                        val msg = messageFor(u)
                        a.bg.ui { Ui.showChoice(a, "Не удалось выполнить экспорт", msg, listOf("OK" to {})) }
                    }
                } finally {
                    a.bg.ui { if (cancel === c) { cancel = null; a.hideBusy() } }
                }
            }
        } catch (_: Exception) { cancel = null; a.hideBusy() }
    }

    private fun messageFor(e: Throwable): String = when (e) {
        is UserMessageException -> e.message ?: "Ошибка экспорта"
        is TooLargeException, is OutOfMemoryError -> "Файл слишком большой для экспорта"
        is PdfFormatException -> e.message ?: "Не удалось разобрать PDF"
        is NotImplementedError -> "Эта функция ещё не готова в этой сборке"
        is SecurityException -> "Нет доступа к файлу"
        else -> "Не удалось выполнить экспорт"
    }

    /** PDF текущего состояния во временном файле (FR-58). Звать с фонового потока. */
    private fun buildCurrent(d: PdfDoc, st: SaveController.State): File {
        val pin = d.acquireSnapshot()
        try { return a.saver.build(d, pin, st, removePassword = false) } finally { d.releaseSnapshot() }
    }

    private fun state(d: PdfDoc) = SaveController.State(a.view.annotations.all, d.formEdits)

    // ------------------------------------------------------------------ «Поделиться PDF» (FR-60)

    private fun sharePdf(d: PdfDoc) {
        val dirty = a.saver.isDirty(d)
        if (d.encrypted && dirty) {
            Ui.showChoice(a, "Поделиться PDF", "Чтобы поделиться файлом с паролем вместе с изменениями, сначала сохраните копию без пароля.", listOf("OK" to {}))
            return
        }
        val st = state(d)
        val name = safe(d.displayName.let { if (it.endsWith(".pdf", true)) it else "$it.pdf" })
        run("Готовим файл…") { c, _ ->
            val dir = FilesProvider.newShareDir(a)
            val out = File(dir, name)
            try {
                if (d.encrypted) {
                    // без изменений — исходные байты как есть
                    FileIo.copyUriToFile(a.applicationContext, d.uri, out)
                } else {
                    val tmp = buildCurrent(d, st)
                    try {
                        if (c.get()) return@run
                        if (tmp.length() > Runtime.getRuntime().maxMemory() / 3) throw TooLargeException()
                        val clean = PdfRewriter.clean(tmp.readBytes()) // FR-63: без прежних ревизий
                        FileOutputStream(out).use { it.write(clean) }
                    } finally { tmp.delete() }
                }
                if (c.get()) { out.delete(); dir.delete(); return@run }
                val uri = FilesProvider.uriFor(a, out)
                a.bg.ui { startShare(listOf(uri), "application/pdf", "Поделиться PDF") }
            } catch (e: Throwable) { out.delete(); dir.delete(); throw e }
        }
    }

    private fun startShare(uris: List<Uri>, mime: String, title: String) {
        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
                else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        i.type = mime
        val clip = ClipData.newRawUri("", uris[0])
        for (u in uris.drop(1)) clip.addItem(ClipData.Item(u))
        i.clipData = clip
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(i, title).apply {
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try { a.startSystemUi(chooser) } catch (_: ActivityNotFoundException) { Ui.toast(a, "Нет приложений, чтобы поделиться") }
    }

    // ------------------------------------------------------------------ «Сплющенный PDF» (FR-62)

    private fun flatMenu(d: PdfDoc) {
        if (d.encrypted) {
            Ui.showChoice(a, "Сплющенный PDF", "Сплющить файл с паролем нельзя. Сначала сохраните копию без пароля и откройте её.", listOf("OK" to {}))
            return
        }
        var dlg: Dialog? = null
        dlg = Ui.showListSheet(a, "Сплющенный PDF", listOf(
            SheetItem("Сохранить копию…", icon = Icon.SAVE, secondary = "«${baseName(d)} (сплющенный).pdf»") { dlg?.dismiss(); flatten(d, share = false) },
            SheetItem("Поделиться", icon = Icon.SHARE) { dlg?.dismiss(); flatten(d, share = true) },
        ))
    }

    /**
     * Сплющенный PDF во временный файл (FR-62; результат ядра — уже чистая перезапись).
     * Возвращает пояснение для итогового сообщения (FR-62в/е) или "".
     */
    private fun buildFlat(d: PdfDoc, st: SaveController.State, dst: File): String {
        val tmp = buildCurrent(d, st)
        try {
            if (tmp.length() > Runtime.getRuntime().maxMemory() / 3) throw TooLargeException()
            val rep = PdfFlattener.flattenWithReport(tmp.readBytes())
            FileOutputStream(dst).use { it.write(rep.bytes) }
            val notes = ArrayList<String>()
            if (rep.keptNoAp > 0) notes += "${rep.keptNoAp} ${marks(rep.keptNoAp)} оставлены как пометки: у них нет готового вида."
            if (rep.formKept) notes += "Поля формы оставлены редактируемыми."
            return notes.joinToString(" ")
        } finally { tmp.delete() }
    }

    private fun marks(n: Int): String {
        val m10 = n % 10; val m100 = n % 100
        return when { m10 == 1 && m100 != 11 -> "пометка"; m10 in 2..4 && m100 !in 12..14 -> "пометки"; else -> "пометок" }
    }

    private fun flatten(d: PdfDoc, share: Boolean) {
        val st = state(d)
        val name = safe("${baseName(d)} (сплющенный).pdf")
        run("Сплющиваем…") { c, _ ->
            if (share) {
                val dir = FilesProvider.newShareDir(a)
                val out = File(dir, name)
                val note = try { buildFlat(d, st, out) } catch (e: Throwable) { out.delete(); dir.delete(); throw e }
                if (c.get()) { out.delete(); dir.delete(); return@run }
                val uri = FilesProvider.uriFor(a, out)
                a.bg.ui { if (note.isNotEmpty()) Ui.toast(a, note); startShare(listOf(uri), "application/pdf", "Поделиться сплющенным PDF") }
            } else {
                val out = File(a.cacheDir, "flat-${System.nanoTime()}.pdf")
                val note = try { buildFlat(d, st, out) } catch (e: Throwable) { out.delete(); throw e }
                if (c.get()) { out.delete(); return@run }
                a.bg.ui { flatNote = note; launchCreateFlat(out, name) }
            }
        }
    }

    private fun launchCreateFlat(f: File, name: String) {
        pendingFlat?.delete()
        pendingFlat = f
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/pdf").putExtra(Intent.EXTRA_TITLE, name)
        try { a.startSystemUiForResult(i, REQ_CREATE_FLAT) }
        catch (_: ActivityNotFoundException) { f.delete(); pendingFlat = null; Ui.toast(a, "Не найдено приложение для выбора места сохранения") }
    }

    /** Результат ACTION_CREATE_DOCUMENT для сплющенной копии. Текущим документом копия не становится. */
    fun onFlatTarget(target: Uri?) {
        val f = pendingFlat ?: return
        pendingFlat = null
        if (target == null) { f.delete(); return }
        run("Сохраняем копию…") { _, _ ->
            try {
                FileIo.writeFileToUri(a.applicationContext, f, target)
                val note = flatNote; flatNote = ""
                a.bg.ui { Ui.toast(a, if (note.isEmpty()) "Сплющенная копия сохранена" else "Сплющенная копия сохранена. $note") }
            } finally { f.delete() }
        }
    }

    // ------------------------------------------------------------------ «Страницы как картинки» (FR-61)

    private class ImgParams(val pages: List<Int>, val png: Boolean, val quality: Int, val dpi: Int, val gallery: Boolean)

    private fun showImagesDialog(d: PdfDoc) {
        val ctx: Context = a
        val p = Ui.colors
        val n = d.pageCount
        val cur = a.view.currentPage
        var pagesMode = prefs.getInt("pages", 1).coerceIn(0, 2)
        var png = prefs.getBoolean("png", true)
        var quality = prefs.getInt("q", 90).coerceIn(50, 100)
        val dpis = listOf(72, 150, 300)
        var dpiIdx = dpis.indexOf(prefs.getInt("dpi", 150)).let { if (it < 0) 1 else it }
        var gallery = prefs.getBoolean("gallery", true)

        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 4), Ui.dp(ctx, 16), Ui.dp(ctx, 16))
        }
        fun label(t: String) = Ui.body(ctx, t, secondary = true).apply { setPadding(0, Ui.dp(ctx, 12), 0, Ui.dp(ctx, 6)) }
        val lp = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) }

        // страницы
        box.addView(label("Страницы"))
        val range = EditText(ctx).apply {
            setText(prefs.getString("range", "1-${minOf(3, n)}"))
            hint = "Например: 1-3, 5"
            inputType = InputType.TYPE_CLASS_TEXT
            isSingleLine = true
            setTextColor(p.text)
            setHintTextColor(Tokens.withAlpha(p.textSecondary, 0.8f))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, Tokens.TEXT_SUBTITLE)
            minHeight = Ui.dp(ctx, 52)
            setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 12), Ui.dp(ctx, 16), Ui.dp(ctx, 12))
            background = Ui.roundRect(ctx, if (p.isDark) p.bg else p.surface, Tokens.RADIUS_M, p.outline, 1f)
            contentDescription = "Диапазон страниц"
        }
        val rangeErr = TextView(ctx).apply {
            setTextColor(p.danger)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, Tokens.TEXT_LABEL)
            setPadding(Ui.dp(ctx, 4), Ui.dp(ctx, 6), Ui.dp(ctx, 4), 0)
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
        }
        fun showRange() { val on = pagesMode == 2; range.visibility = if (on) View.VISIBLE else View.GONE; if (!on) rangeErr.visibility = View.GONE }
        box.addView(Ui.segmented(ctx, listOf("Все ($n)", "Текущая (${cur + 1})", "Диапазон"), pagesMode) { pagesMode = it; showRange() }, lp())
        box.addView(range, lp().apply { topMargin = Ui.dp(ctx, 8) })
        box.addView(rangeErr)
        range.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                rangeErr.visibility = View.GONE
                range.background = Ui.roundRect(ctx, if (p.isDark) p.bg else p.surface, Tokens.RADIUS_M, p.outline, 1f)
            }
        })
        showRange()

        // формат и качество
        box.addView(label("Формат"))
        val qLabel = Ui.body(ctx, "").apply { setPadding(0, Ui.dp(ctx, 12), 0, 0) }
        val qSeek = SeekBar(ctx).apply {
            max = 10 // 50…100 с шагом 5
            progress = (quality - 50) / 5
            contentDescription = "Качество JPG"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, v: Int, fromUser: Boolean) { quality = 50 + v * 5; qLabel.text = "Качество JPG: $quality" }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
        }
        qLabel.text = "Качество JPG: $quality"
        fun showQ() { val v = if (png) View.GONE else View.VISIBLE; qLabel.visibility = v; qSeek.visibility = v }
        box.addView(Ui.segmented(ctx, listOf("PNG", "JPG"), if (png) 0 else 1) { png = it == 0; showQ() }, lp())
        box.addView(qLabel)
        box.addView(qSeek, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(ctx, 48)))
        showQ()

        // разрешение
        box.addView(label("Разрешение"))
        val sizeLabel = Ui.label(ctx, "").apply { setPadding(Ui.dp(ctx, 4), Ui.dp(ctx, 6), 0, 0) }
        val (pw, ph) = a.view.pageSizePt(cur)
        val maxPx = RasterMath.maxPixels(Runtime.getRuntime().maxMemory())
        fun showSize() {
            val r = RasterMath.size(pw.toDouble(), ph.toDouble(), dpis[dpiIdx], maxPx)
            sizeLabel.text = "Текущая страница: ${r.widthPx} × ${r.heightPx} пикс." + if (r.reduced) " (уменьшена до 16 Мпикс)" else ""
        }
        box.addView(Ui.segmented(ctx, dpis.map { "$it dpi" }, dpiIdx) { dpiIdx = it; showSize() }, lp())
        box.addView(sizeLabel)
        showSize()

        // куда
        box.addView(label("Куда"))
        box.addView(Ui.segmented(ctx, listOf("В галерею", "Поделиться"), if (gallery) 0 else 1) { gallery = it == 0 }, lp())

        var dlg: Dialog? = null
        box.addView(Ui.button(ctx, "Экспортировать", primary = true) {
            val pages: List<Int> = when (pagesMode) {
                0 -> (0 until n).toList()
                1 -> listOf(cur.coerceIn(0, n - 1))
                else -> PageRanges.parse(range.text.toString(), n) ?: run {
                    rangeErr.text = PageRanges.errorText(n)
                    rangeErr.visibility = View.VISIBLE
                    range.background = Ui.roundRect(ctx, if (p.isDark) p.bg else p.surface, Tokens.RADIUS_M, p.danger, 2f)
                    return@button
                }
            }
            prefs.edit().putInt("pages", pagesMode).putString("range", range.text.toString()).putBoolean("png", png)
                .putInt("q", quality).putInt("dpi", dpis[dpiIdx]).putBoolean("gallery", gallery).apply()
            dlg?.dismiss()
            val params = ImgParams(pages, png, quality, dpis[dpiIdx], gallery)
            if (!gallery && pages.size > SHARE_WARN_COUNT) {
                val r = RasterMath.size(pw.toDouble(), ph.toDouble(), params.dpi, maxPx)
                // грубая оценка размера: PNG ≈ 0,5 байт/пикс, JPG ≈ 0,2 байт/пикс (страницы с текстом)
                val mb = pages.size * r.widthPx.toLong() * r.heightPx * (if (png) 0.5 else 0.2) / (1024 * 1024)
                Ui.showChoice(a, "Поделиться картинками?", "Будет отправлено ${RasterMath.images(pages.size)} (≈ ${"%.0f".format(mb.coerceAtLeast(1.0))} МБ). Продолжить?",
                    listOf("Отмена" to {}, "Продолжить" to { exportImages(d, params) }))
            } else exportImages(d, params)
        }, lp().apply { topMargin = Ui.dp(ctx, 20) })

        val scroll = android.widget.ScrollView(ctx).apply { addView(box) }
        dlg = Ui.showSheet(a, "Страницы как картинки", scroll)
    }

    private fun exportImages(d: PdfDoc, prm: ImgParams) {
        val st = state(d)
        val base = safe(baseName(d))
        val total = prm.pages.size
        run("Готовим страницы…") { c, progress ->
            // D3: рендер из временной сплющенной копии (наши фото там — обычное содержимое страницы).
            val flat = File(a.cacheDir, "export-flat-${System.nanoTime()}.pdf")
            var renderer: PdfRenderer? = null
            var fallback = false
            try {
                try {
                    buildFlat(d, st, flat)
                    renderer = d.worker.submit(Callable {
                        PdfRenderer(ParcelFileDescriptor.open(flat, ParcelFileDescriptor.MODE_READ_ONLY))
                    }).get()
                    if (renderer.pageCount != d.pageCount) { d.worker.submit { renderer?.close() }.get(); renderer = null; fallback = true }
                } catch (e: Throwable) {
                    if (unwrap(e) is TooLargeException) throw e
                    // Сплющить не удалось (файл с паролем, ошибка ядра): рисуем страницу из текущего
                    // документа и поверх — пометки и фото сеанса (то же, что на экране, без ночного режима).
                    fallback = true
                }
                if (c.get()) return@run
                val created = ArrayList<Uri>()
                val files = ArrayList<File>()
                val shareDir = if (prm.gallery) null else FilesProvider.newShareDir(a)
                var reduced = false
                var minDpi = prm.dpi.toDouble()
                val maxPx = RasterMath.maxPixels(Runtime.getRuntime().maxMemory())
                var bmp: Bitmap? = null
                val overlay = OverlayPainter()
                val photoBitmaps = IdentityHashMap<com.rassul.pdfreader.core.annot.EmbeddedImage, Bitmap?>()
                try {
                    for ((k, page) in prm.pages.withIndex()) {
                        if (c.get()) break
                        progress("Страница ${k + 1} из $total")
                        val r = renderer
                        // Размер страницы (pt, с учётом /Rotate, как на экране) и растра (№16, №18)
                        val (wPt, hPt) = d.worker.submit(Callable {
                            if (r != null) r.openPage(page).use { it.width to it.height }
                            else d.runOnPage(page) { it.width to it.height }
                        }).get()
                        val size = RasterMath.size(wPt.toDouble(), hPt.toDouble(), prm.dpi, maxPx)
                        if (size.reduced) { reduced = true; minDpi = minOf(minDpi, size.effectiveDpi) }
                        // один растр на все страницы одного размера (Р14)
                        val b = bmp?.takeIf { it.width == size.widthPx && it.height == size.heightPx } ?: run {
                            bmp?.recycle(); bmp = null
                            Bitmap.createBitmap(size.widthPx, size.heightPx, Bitmap.Config.ARGB_8888).also { bmp = it }
                        }
                        b.eraseColor(Color.WHITE) // фон белый (FR-61): PdfRenderer сам фон не заливает
                        // №19: Matrix().setScale(Wpx/W_pt, Hpx/H_pt), destClip = null
                        val sx = size.widthPx.toFloat() / wPt; val sy = size.heightPx.toFloat() / hPt
                        val m = Matrix().apply { setScale(sx, sy) }
                        val params = RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
                            .setRenderFlags(RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS or RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS).build()
                        d.worker.submit(Callable {
                            if (r != null) r.openPage(page).use { it.render(b, null, m, params) }
                            else d.runOnPage(page) { it.render(b, null, m, params) }
                        }).get()
                        if (fallback) drawSession(b, page, sx, sy, st.annots, overlay, photoBitmaps)
                        if (c.get()) break
                        val ext = if (prm.png) "png" else "jpg"
                        val name = RasterMath.fileName(base, page, d.pageCount, ext)
                        val mime = if (prm.png) "image/png" else "image/jpeg"
                        if (prm.gallery) created += saveToGallery(b, name, mime, prm)
                        else {
                            val f = File(shareDir, name)
                            files += f
                            FileOutputStream(f).use { compress(b, prm, it) }
                        }
                    }
                } catch (e: Throwable) {
                    cleanupOutputs(created, files, shareDir); throw e
                } finally {
                    bmp?.recycle()
                    photoBitmaps.values.forEach { it?.recycle() }
                }
                if (c.get()) { cleanupOutputs(created, files, shareDir); return@run }
                val note = if (reduced) " Крупные страницы уменьшены до 16 Мпикс (≈ ${minDpi.toInt()} dpi)." else ""
                if (prm.gallery) {
                    a.bg.ui { Ui.toast(a, "Сохранено ${RasterMath.images(created.size)} в «Изображения/PDF Ридер».$note") }
                } else {
                    val uris = files.map { FilesProvider.uriFor(a, it) }
                    a.bg.ui {
                        if (reduced) Ui.toast(a, note.trim())
                        startShare(uris, if (prm.png) "image/png" else "image/jpeg", "Поделиться картинками")
                    }
                }
            } finally {
                renderer?.let { rr -> try { d.worker.submit { rr.close() }.get() } catch (_: Throwable) { try { rr.close() } catch (_: Throwable) { } } }
                flat.delete()
            }
        }
    }

    private fun compress(b: Bitmap, prm: ImgParams, out: OutputStream) {
        val ok = if (prm.png) b.compress(Bitmap.CompressFormat.PNG, 100, out) else b.compress(Bitmap.CompressFormat.JPEG, prm.quality, out)
        if (!ok) throw UserMessageException("Не удалось сохранить изображение")
    }

    /** MediaStore.Images, Pictures/PDF Ридер, IS_PENDING на время записи — без разрешений (FR-61). */
    private fun saveToGallery(b: Bitmap, name: String, mime: String, prm: ImgParams): Uri {
        val cr = a.contentResolver
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/PDF Ридер")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v)
            ?: throw UserMessageException("Не удалось сохранить изображение в галерею")
        try {
            (cr.openOutputStream(uri) ?: throw UserMessageException("Не удалось сохранить изображение в галерею")).use { compress(b, prm, it) }
            v.clear(); v.put(MediaStore.MediaColumns.IS_PENDING, 0)
            cr.update(uri, v, null, null)
        } catch (e: Throwable) {
            try { cr.delete(uri, null, null) } catch (_: Throwable) { }
            throw e // уже созданные раньше удалит вызывающий (cleanupOutputs)
        }
        return uri
    }

    private fun cleanupOutputs(created: List<Uri>, files: List<File>, dir: File?) {
        for (u in created) try { a.contentResolver.delete(u, null, null) } catch (_: Throwable) { }
        for (f in files) f.delete()
        dir?.delete()
    }

    /** Запасной путь (не удалось сплющить): пометки и фото сеанса поверх страницы. */
    private fun drawSession(b: Bitmap, page: Int, sx: Float, sy: Float, annots: List<Annotation>, overlay: OverlayPainter,
                            photos: IdentityHashMap<com.rassul.pdfreader.core.annot.EmbeddedImage, Bitmap?>) {
        val list = annots.filter { it.pageIndex == page }
        if (list.isEmpty()) return
        val c = Canvas(b)
        c.scale(sx, sy)
        for (x in list) if (x is ImageAnnotation) {
            val bm = photos.getOrPut(x.image) { try { PhotoPrep.decodeForDisplay(x.image) } catch (_: Throwable) { null } }
            if (bm != null) overlay.drawImage(c, x, bm)
        }
        overlay.drawAnnotations(c, list.filter { it !is ImageAnnotation }, com.rassul.pdfreader.core.annot.NoteAnnotation.ICON_SIZE_PT, multiply = true)
    }
}

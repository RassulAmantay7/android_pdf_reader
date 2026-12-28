package com.rassul.pdfreader.reader

import android.content.Context
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.SizeF
import com.rassul.pdfreader.core.annot.Annotation
import com.rassul.pdfreader.core.pdf.PdfOwnAnnotations
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/*
 * КОНТРАКТ (владелец реализации — агент «reader-view»). Сигнатуры не менять.
 * Обёртка над android.graphics.pdf.PdfRenderer (API 35). PdfRenderer НЕ потокобезопасен и
 * допускает только одну открытую страницу — весь доступ идёт через runOnPage под замком.
 */

/** Документ защищён паролем (или пароль неверный). */
class PasswordRequiredException(val wrongPassword: Boolean) : Exception()

class PdfDoc private constructor(
    private val renderer: PdfRenderer,
    private val tempFile: File?,
    private val docUri: Uri,
    private val name: String,
) : Closeable {
    companion object {
        /** Сколько страниц измерять за одну задачу фонового измерения (остальные задачи — рендер — идут между ними). */
        private const val MEASURE_CHUNK = 24

        /**
         * Открыть документ. Блокирующий вызов — звать НЕ из UI-потока.
         * @throws PasswordRequiredException если нужен пароль / пароль неверный
         * @throws java.io.IOException при ошибке чтения или повреждённом файле
         */
        fun open(context: Context, uri: Uri, password: String?): PdfDoc {
            val cr = context.contentResolver
            val name = queryDisplayName(context, uri)
            // D1 (docs/plan.md §9.1): снимок файла при открытии. PdfRenderer и запись работают со
            // снимком, а не с дескриптором оригинала — перезапись оригинала не мешает отрисовке.
            val dir = File(context.cacheDir, "session").apply { mkdirs() }
            cleanupOld(dir)
            val id = "${System.currentTimeMillis()}-${Integer.toHexString(System.identityHashCode(uri) xor (Math.random() * 1e9).toInt())}"
            val snap = File(dir, "$id.pdf")
            try {
                val input = try { cr.openInputStream(uri) } catch (e: SecurityException) {
                    throw IOException("Нет доступа к файлу", e)
                } catch (e: IllegalArgumentException) {
                    throw IOException("Неверный адрес файла", e)
                } ?: throw IOException("Не удалось открыть файл")
                input.use { inp -> FileOutputStream(snap).use { out -> inp.copyTo(out, 1 shl 16) } }
            } catch (e: Throwable) { snap.delete(); throw e }
            val origSize = snap.length()

            // D2: наши пометки (в т. ч. фото прошлых сеансов) читаем в сеанс, а PdfRenderer показывает
            // снимок без них (strip) — их рисует наш слой, и их можно править. Если разобрать файл
            // не удалось (зашифрован, слишком большой, ошибка ядра) — показываем снимок как есть,
            // и запись идёт по пути v1 (только добавление новых пометок), чтобы не потерять чужое.
            var initial: List<Annotation> = emptyList()
            var shownFile = snap
            var stripped = false
            if (password == null && origSize in 1..(Runtime.getRuntime().maxMemory() / 4)) {
                try {
                    val bytes = snap.readBytes()
                    val own = PdfOwnAnnotations.read(bytes)
                    val view = if (own.isEmpty()) bytes else PdfOwnAnnotations.strip(bytes)
                    if (view !== bytes) {
                        val vf = File(dir, "$id-view.pdf")
                        vf.writeBytes(view)
                        shownFile = vf
                    }
                    initial = own
                    stripped = true
                } catch (_: Throwable) {
                    // NotImplementedError на заглушках ядра, PdfFormatException, OOM — работаем как v1.
                    initial = emptyList(); stripped = false
                    if (shownFile !== snap) { shownFile.delete(); shownFile = snap }
                }
            }

            val pfd = try { ParcelFileDescriptor.open(shownFile, ParcelFileDescriptor.MODE_READ_ONLY) }
                catch (e: Exception) { snap.delete(); if (shownFile !== snap) shownFile.delete(); throw IOException("Не удалось открыть файл", e) }
            val renderer = try {
                if (password == null) PdfRenderer(pfd)
                else PdfRenderer(pfd, LoadParams.Builder().setPassword(password).build())
            } catch (e: SecurityException) {
                // Документация PdfRenderer: «SecurityException — if the file requires a password
                // or the security scheme is not supported».
                closeQuietly(pfd); snap.delete(); if (shownFile !== snap) shownFile.delete()
                throw PasswordRequiredException(wrongPassword = password != null)
            } catch (e: IOException) {
                closeQuietly(pfd); snap.delete(); if (shownFile !== snap) shownFile.delete(); throw e
            } catch (e: Exception) {
                closeQuietly(pfd); snap.delete(); if (shownFile !== snap) shownFile.delete()
                throw IOException("Файл повреждён или не является PDF", e)
            }
            // С этого момента pfd принадлежит renderer: «This class takes ownership of the passed
            // in file descriptor and is responsible for closing it when the renderer is closed.»
            val doc = PdfDoc(renderer, if (shownFile !== snap) shownFile else null, uri, name)
            doc.snapshot = snap
            doc.initialAnnotations = initial
            doc.ownStripped = stripped
            doc.encrypted = password != null
            try {
                doc.init()
            } catch (e: Exception) {
                doc.close()
                throw if (e is IOException) e else IOException("Файл повреждён или не является PDF", e)
            }
            return doc
        }

        /** Удалить забытые снимки прошлых запусков (старше суток). */
        private fun cleanupOld(dir: File) {
            val limit = System.currentTimeMillis() - 24L * 3600 * 1000
            try { dir.listFiles()?.forEach { if (it.lastModified() < limit) it.delete() } } catch (_: Exception) { }
        }

        private fun queryDisplayName(context: Context, uri: Uri): String {
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (i >= 0) c.getString(i)?.takeIf { it.isNotBlank() }?.let { return it }
                    }
                }
            } catch (_: Exception) { /* провайдер может не поддерживать query — берём из пути */ }
            return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "document.pdf"
        }

        private fun closeQuietly(c: Closeable?) { try { c?.close() } catch (_: Exception) {} }
    }

    private val lock = Any()
    @Volatile private var closed = false
    private val main = Handler(Looper.getMainLooper())
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pdf-worker").apply { isDaemon = true; priority = Thread.NORM_PRIORITY }
    }

    private var count = 0
    /** Размеры страниц (pt). Массив заменяется целиком (copy-on-write), поэтому чтение из UI безопасно. */
    @Volatile private var sizes: Array<SizeF> = emptyArray()
    @Volatile private var measured = 0

    val uri: Uri get() = docUri
    /** Имя файла для показа (из OpenableColumns.DISPLAY_NAME). */
    val displayName: String get() = name
    val pageCount: Int get() = count

    /** Тип формы (PdfRenderer.PDF_FORM_TYPE_*): NONE, ACRO_FORM, XFA_FULL, XFA_FOREGROUND. */
    var formType: Int = PdfRenderer.PDF_FORM_TYPE_NONE
        private set
    val hasForms: Boolean get() = formType != PdfRenderer.PDF_FORM_TYPE_NONE

    /** true, когда размеры всех страниц измерены (до этого непромеренные = размеру первой страницы). */
    val pageSizesComplete: Boolean get() = measured >= count

    /**
     * Вызывается в UI-потоке, когда фоновое измерение уточнило размеры страниц (порциями).
     * Для документа с одинаковыми страницами размеры не меняются и вызов не происходит.
     */
    @Volatile var onPageSizesChanged: (() -> Unit)? = null

    /**
     * Размер видимой страницы в пунктах (уже с учётом поворота). Кэшируется при открытии.
     * Page.getWidth/getHeight — «in points (1/72")» (документация PdfRenderer.Page).
     * Чтобы первая страница большого файла показалась быстро (NFR-12), при открытии синхронно
     * измеряется только первая страница; остальные — в фоне на worker порциями.
     */
    fun pageSize(index: Int): SizeF {
        val s = sizes
        return if (index in s.indices) s[index] else s.firstOrNull() ?: SizeF(612f, 792f)
    }

    /** Однопоточный исполнитель для всей работы с PdfRenderer (рендер, поиск, формы). */
    val worker: ExecutorService get() = executor

    private fun init() {
        count = renderer.pageCount
        formType = try { renderer.pdfFormType } catch (_: Exception) { PdfRenderer.PDF_FORM_TYPE_NONE }
        if (count <= 0) throw IOException("В документе нет страниц")
        val first = runOnPage(0) { SizeF(it.width.toFloat(), it.height.toFloat()) }
        sizes = Array(count) { first }
        measured = 1
        if (count > 1) executor.execute { measureChunk(1) }
    }

    private fun measureChunk(from: Int) {
        if (closed) return
        val to = minOf(count, from + MEASURE_CHUNK)
        val copy = sizes.copyOf()
        var changed = false
        try {
            for (i in from until to) {
                val s = runOnPage(i) { SizeF(it.width.toFloat(), it.height.toFloat()) }
                if (s != copy[i]) changed = true
                copy[i] = s
            }
        } catch (_: Exception) {
            return // документ закрыт или страница битая — оставляем оценку
        }
        // Непромеренные страницы предполагаем такими же, как последняя промеренная —
        // это ближе к истине для документов, где меняется формат с какого-то места.
        val last = copy[to - 1]
        for (i in to until count) if (copy[i] != last) { copy[i] = last; changed = true }
        sizes = copy
        measured = to
        if (changed) main.post { if (!closed) onPageSizesChanged?.invoke() }
        if (to < count && !closed) {
            try { executor.execute { measureChunk(to) } } catch (_: Exception) {}
        }
    }

    /** Выполнить block с открытой страницей. Блокирующий, потокобезопасный; звать с worker-потока. */
    fun <T> runOnPage(index: Int, block: (PdfRenderer.Page) -> T): T {
        synchronized(lock) {
            check(!closed) { "Документ закрыт" }
            require(index in 0 until count) { "Нет страницы $index" }
            val page = renderer.openPage(index)
            try {
                return block(page)
            } finally {
                page.close()
            }
        }
    }

    /** Число правок форм через applyEdit за сеанс и число на момент последнего сохранения. */
    @Volatile var formEdits: Int = 0
        private set
    @Volatile private var savedFormEdits: Int = 0

    /**
     * true, если через applyEdit были изменения форм, ещё не сохранённые.
     * Присваивание true регистрирует новую правку (так это делает FormController).
     */
    var formsModified: Boolean
        get() = formEdits != savedFormEdits
        set(v) { if (v) formEdits++ else savedFormEdits = formEdits }

    /** Формы правились за сеанс (тогда база для записи — PdfRenderer.write, а не снимок). */
    val formsEverModified: Boolean get() = formEdits > 0

    /** Отметить, что правки форм до номера [edits] записаны в файл. */
    fun markFormsSaved(edits: Int) { savedFormEdits = edits }

    // ---------------------------------------------------------------- v1.1: снимок (D1/D2)

    /** Снимок исходного файла при открытии (cacheDir/session). База для записи изменений. */
    lateinit var snapshot: File
        private set
    /** Наши пометки, прочитанные из файла при открытии (PdfOwnAnnotations.read). */
    var initialAnnotations: List<Annotation> = emptyList()
        private set
    /**
     * true — PdfRenderer показывает снимок без наших пометок (strip), они в сеансе; запись — через
     * PdfAnnotationSync.sync. false — разобрать не удалось: показываем как есть, пишем по-старому (append).
     */
    var ownStripped: Boolean = false
        private set
    /** Открыт с паролем. */
    var encrypted: Boolean = false
        private set

    private var snapshotPins = 0

    /** Не удалять снимок до releaseSnapshot (фоновая запись/экспорт могут пережить close). */
    fun acquireSnapshot(): File = synchronized(pinLock) { snapshotPins++; snapshot }

    fun releaseSnapshot() {
        synchronized(pinLock) {
            snapshotPins--
            if (snapshotPins <= 0 && closed) snapshot.delete()
        }
    }

    private val pinLock = Any()

    /** Записать текущее состояние документа (включая правки форм) в pfd через PdfRenderer.write. Звать с worker. */
    fun writeTo(pfd: ParcelFileDescriptor) = writeTo(pfd, false)

    /** То же; removePassword=true — копия без пароля (FR-47.1). */
    fun writeTo(pfd: ParcelFileDescriptor, removePassword: Boolean) {
        synchronized(lock) {
            check(!closed) { "Документ закрыт" }
            renderer.write(pfd, removePassword)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        onPageSizesChanged = null
        // Задачи из очереди, не успевшие начаться, отменяем: иначе Future.get() у тех, кто ждёт
        // результата (обложка, сохранение), не вернётся никогда и повесит их поток.
        for (r in executor.shutdownNow()) (r as? java.util.concurrent.Future<*>)?.cancel(false)
        // Ждём окончания текущей операции с PdfRenderer (замок), затем закрываем (renderer закрывает и pfd).
        synchronized(lock) {
            try { renderer.close() } catch (_: Exception) {}
        }
        tempFile?.delete()
        synchronized(pinLock) { if (snapshotPins <= 0 && ::snapshot.isInitialized) snapshot.delete() }
    }
}

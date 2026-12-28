package com.rassul.pdfreader.reader.screen

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import com.rassul.pdfreader.core.annot.Annotation
import com.rassul.pdfreader.core.annot.EmbeddedImage
import com.rassul.pdfreader.core.annot.ImageAnnotation
import com.rassul.pdfreader.core.pdf.PdfAnnotationSync
import com.rassul.pdfreader.core.pdf.PdfAnnotationWriter
import com.rassul.pdfreader.core.pdf.PdfFormatException
import com.rassul.pdfreader.reader.PdfDoc
import com.rassul.pdfreader.reader.ReaderActivity
import com.rassul.pdfreader.ui.Ui
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.concurrent.Callable

/**
 * Автосохранение v1.1 (FR-43…FR-49) вместо диалога «Перезаписать / Копия» v1.
 *
 * Цепочка записи (FR-48, D1):
 *  1) база: снимок файла при открытии; если за сеанс правились формы — PdfRenderer.write (копия
 *     с текущими значениями полей; номера объектов в ней другие, поэтому EmbeddedImage.sourceObj
 *     не передаётся — ядро запишет изображение заново);
 *  2) пометки: PdfAnnotationSync.sync(база, все пометки сеанса) — НАШИ аннотации файла становятся
 *     ровно списком сеанса (замена по /NM, FR-45). Если наши пометки при открытии прочитать не
 *     удалось (doc.ownStripped = false) — путь v1: PdfAnnotationWriter.append новых пометок;
 *  3) проверка: результат открывается PdfRenderer, число страниц совпадает;
 *  4) резервная копия оригинала — один раз за сеанс открытия, перед первой записью (хранить 5);
 *  5) запись в оригинал ("wt" → "rwt" → "w" + усечение), откат из копии при сбое.
 * Каждое сохранение начинается со снимка, поэтому файл прирастает один раз за сеанс (Р13).
 */
internal class SaveController(private val a: ReaderActivity) {
    companion object {
        const val REQ_CREATE_COPY = 4101
        private const val KEEP_BACKUPS = 5
        private const val BUSY_DELAY_MS = 300L

        /** Резервные копии: filesDir/backups/<время>-<hash8(uri)>-<имя> (hash — для FR-50). */
        fun backupDir(ctx: Context) = File(ctx.filesDir, "backups")
        fun uriTag(uri: Uri): String =
            MessageDigest.getInstance("SHA-1").digest(uri.toString().toByteArray()).take(4).joinToString("") { "%02x".format(it) }
    }

    /** Снимок состояния сеанса для одной записи (берётся в UI-потоке). */
    class State(val annots: List<Annotation>, val formEdits: Int)

    var busy = false
        private set
    private var pendingCopy: File? = null
    private var pendingFinish = false
    private var queued: (() -> Unit)? = null

    // --- состояние текущего документа (сбрасывается в reset)
    private var docRef: PdfDoc? = null
    /** Пометки, которые сейчас записаны в файле (по identity). */
    private var saved: List<Annotation> = emptyList()
    private var backupDone = false
    /** Размер и дата изменения файла при открытии / после нашей записи (FR-47.2). -1 — неизвестно. */
    @Volatile private var knownSize = -1L
    @Volatile private var knownModified = -1L
    /** Ошибка фоновой записи — показать при возвращении (FR-44). */
    var pendingBackgroundError: String? = null

    /** Новый документ открыт. Звать из UI-потока. */
    fun reset(d: PdfDoc) {
        docRef = d
        saved = d.initialAnnotations
        backupDone = false
        knownSize = -1L; knownModified = -1L
        val uri = d.uri
        a.bg.runIo { val (s, m) = stat(uri); if (docRef === d) { knownSize = s; knownModified = m } }
    }

    // ------------------------------------------------------------------ «есть ли изменения»

    /** Пометки сеанса отличаются от записанных в файл (сравнение по identity и порядку). */
    fun annotsDirty(): Boolean {
        val cur = a.view.annotations.all
        if (cur.size != saved.size) return true
        for (i in cur.indices) if (cur[i] !== saved[i]) return true
        return false
    }

    fun isDirty(d: PdfDoc): Boolean = annotsDirty() || d.formsModified

    private fun capture(d: PdfDoc) = State(a.view.annotations.all, d.formEdits)

    // ------------------------------------------------------------------ сценарии

    /**
     * «Сохранить» и выход (finishAfter=true): записать сейчас, без вопроса (FR-43, FR-46).
     * Файл только для чтения / с паролем / изменён другой программой — диалоги FR-47, FR-47.1, FR-47.2.
     */
    fun start(finishAfter: Boolean) {
        val d = a.doc ?: return
        if (busy) { queued = { start(finishAfter) }; if (finishAfter) a.showBusy("Сохраняем…"); return }
        if (!isDirty(d)) { if (finishAfter) a.finishAfterSave(null) else Ui.toast(a, "Нет несохранённых изменений"); return }
        when {
            !a.canWrite -> readOnlyDialog(d, finishAfter)
            d.encrypted && annotsDirty() -> passwordDialog(d, finishAfter)
            else -> a.bg.runIo {
                val conflict = changedElsewhere(d.uri)
                a.bg.ui {
                    if (a.doc !== d) return@ui
                    if (conflict) conflictDialog(d, finishAfter) else saveNow(d, finishAfter, force = false)
                }
            }
        }
    }

    /**
     * Уход в фон (onStop, FR-44): черновик, затем тихая запись в оригинал. Для файла только для
     * чтения и для пометок в файле с паролем — только черновик (FR-47в). Ошибка — при возвращении.
     */
    fun background() {
        val d = a.doc ?: return
        if (!isDirty(d)) return
        val st = capture(d)
        val key = d.uri.toString()
        a.saveDraftNow(st.annots)
        if (busy) return // текущая запись закончится, следующая — при выходе или следующем уходе в фон
        if (!a.canWrite || (d.encrypted && annotsDirty())) return
        busy = true
        val pin = d.acquireSnapshot()
        a.bg.runIo {
            try {
                if (changedElsewhere(d.uri)) {
                    throw UserMessageException("Файл «${d.displayName}» изменила другая программа, поэтому изменения не записаны. Они сохранены как черновик — при выходе можно выбрать, как их сохранить.")
                }
                val tmp = build(d, pin, st, removePassword = false)
                try {
                    verify(d, tmp, d.pageCount, a.password)
                    overwrite(d, tmp)
                } finally { tmp.delete() }
                a.drafts.delete(key)
                a.bg.ui { busy = false; onWritten(d, st); runQueued() }
            } catch (e: Throwable) {
                val msg = messageFor(unwrap(e))
                a.bg.ui { busy = false; pendingBackgroundError = msg; runQueued() }
            } finally {
                d.releaseSnapshot()
            }
        }
    }

    private fun runQueued() { val q = queued; queued = null; q?.invoke() }

    private fun saveNow(d: PdfDoc, finishAfter: Boolean, force: Boolean) {
        if (busy) { queued = { start(finishAfter) }; return }
        val st = capture(d)
        busy = true
        // «Сохраняем…» — только если запись дольше 300 мс (FR-43); экран закрывается после записи.
        val showBusy = Runnable { if (busy) a.showBusy("Сохраняем…") }
        a.bg.main.postDelayed(showBusy, BUSY_DELAY_MS)
        val pin = d.acquireSnapshot()
        a.bg.runIo {
            try {
                if (!force && changedElsewhere(d.uri)) throw ConflictException()
                val tmp = build(d, pin, st, removePassword = false)
                try {
                    verify(d, tmp, d.pageCount, a.password)
                    overwrite(d, tmp)
                } finally { tmp.delete() }
                a.drafts.delete(d.uri.toString())
                a.bg.ui {
                    a.bg.main.removeCallbacks(showBusy)
                    busy = false; a.hideBusy()
                    onWritten(d, st)
                    if (finishAfter) a.finishAfterSave("Изменения сохранены в «${d.displayName}»")
                    else { Ui.toast(a, "Сохранено"); runQueued() }
                }
            } catch (e: Throwable) {
                val u = unwrap(e)
                a.bg.ui {
                    a.bg.main.removeCallbacks(showBusy)
                    busy = false; a.hideBusy()
                    if (u is ConflictException) conflictDialog(d, finishAfter) else failedDialog(d, finishAfter, messageFor(u))
                }
            } finally {
                d.releaseSnapshot()
            }
        }
    }

    /** Успешная запись состояния st: оно теперь «сохранённое». */
    private fun onWritten(d: PdfDoc, st: State) {
        if (a.doc !== d) return
        saved = st.annots
        d.markFormsSaved(st.formEdits)
        a.updateDirty()
    }

    // ------------------------------------------------------------------ диалоги

    private fun readOnlyDialog(d: PdfDoc, finishAfter: Boolean) {
        val text = "Файл «${d.displayName}» открыт только для чтения (например, из мессенджера), поэтому изменения нельзя записать в него."
        Ui.showChoice(a, "Сохранить копию?", text,
            if (finishAfter) listOf(
                "Остаться" to {},
                "Выйти без сохранения" to { a.discardChangesAndFinish() },
                "Сохранить копию…" to { prepareCopy(d, finishAfter = true, removePassword = false) },
            ) else listOf(
                "Отмена" to {},
                "Сохранить копию…" to { prepareCopy(d, finishAfter = false, removePassword = false) },
            ))
    }

    /** FR-47.1: пометки и фото в файл с паролем не пишутся — копия без пароля. */
    private fun passwordDialog(d: PdfDoc, finishAfter: Boolean) {
        val text = "В файл с паролем нельзя записать пометки и фото. Можно сохранить копию без пароля."
        Ui.showChoice(a, "Сохранить копию без пароля?", text,
            if (finishAfter) listOf(
                "Остаться" to {},
                "Выйти без сохранения" to { a.discardChangesAndFinish() },
                "Сохранить копию без пароля…" to { prepareCopy(d, finishAfter = true, removePassword = true) },
            ) else listOf(
                "Отмена" to {},
                "Сохранить копию без пароля…" to { prepareCopy(d, finishAfter = false, removePassword = true) },
            ))
    }

    /** FR-47.2. */
    private fun conflictDialog(d: PdfDoc, finishAfter: Boolean) {
        Ui.showChoice(a, "Файл изменён другой программой",
            "После открытия файл «${d.displayName}» изменила другая программа. Если перезаписать его, эти изменения пропадут.",
            listOf(
                "Остаться" to {},
                "Перезаписать" to { saveNow(d, finishAfter, force = true) },
                "Сохранить копию…" to { prepareCopy(d, finishAfter, removePassword = false) },
            ))
    }

    /** FR-48: ошибка записи. */
    private fun failedDialog(d: PdfDoc, finishAfter: Boolean, reason: String) {
        val msg = if (reason.contains("Оригинал не изменён") || reason.contains("Резервная копия")) reason else "$reason. Оригинал не изменён."
        Ui.showChoice(a, "Не удалось сохранить изменения", msg,
            if (finishAfter) listOf(
                "Остаться" to {},
                "Выйти без сохранения" to { a.discardChangesAndFinish() },
                "Сохранить копию…" to { prepareCopy(d, finishAfter = true, removePassword = false) },
            ) else listOf(
                "OK" to {},
                "Сохранить копию…" to { prepareCopy(d, finishAfter = false, removePassword = false) },
            ))
    }

    // ------------------------------------------------------------------ копия (FR-47б/д, FR-47.1)

    private fun prepareCopy(d: PdfDoc, finishAfter: Boolean, removePassword: Boolean) {
        if (busy) return
        val st = capture(d)
        busy = true
        a.showBusy("Готовим копию…")
        val pin = d.acquireSnapshot()
        a.bg.runIo {
            try {
                val tmp = build(d, pin, st, removePassword)
                try { verify(d, tmp, d.pageCount, if (removePassword) null else a.password) }
                catch (e: Throwable) { tmp.delete(); throw e }
                a.bg.ui { launchCreate(d, tmp, finishAfter) }
            } catch (e: Throwable) {
                val msg = messageFor(unwrap(e))
                a.bg.ui { busy = false; a.hideBusy(); Ui.showChoice(a, "Не удалось сохранить копию", msg, listOf("OK" to {})) }
            } finally {
                d.releaseSnapshot()
            }
        }
    }

    private fun launchCreate(d: PdfDoc, tmp: File, finishAfter: Boolean) {
        val base = d.displayName.replace(Regex("\\.pdf$", RegexOption.IGNORE_CASE), "").ifBlank { "Документ" }
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_TITLE, "$base (с пометками).pdf")
        pendingCopy = tmp
        pendingFinish = finishAfter
        a.hideBusy()
        try {
            a.startSystemUiForResult(i, REQ_CREATE_COPY)
        } catch (e: ActivityNotFoundException) {
            tmp.delete(); pendingCopy = null; busy = false
            Ui.showChoice(a, "Не удалось сохранить копию", "Не найдено приложение для выбора места сохранения", listOf("OK" to {}))
        }
    }

    /** Результат ACTION_CREATE_DOCUMENT. */
    fun onCopyTarget(target: Uri?, flags: Int) {
        val tmp = pendingCopy ?: run { busy = false; return }
        pendingCopy = null
        val d = a.doc
        if (target == null || d == null) { tmp.delete(); busy = false; return }
        a.showBusy("Сохраняем копию…")
        val finishAfter = pendingFinish
        a.bg.runIo {
            try {
                FileIo.writeFileToUri(a.applicationContext, tmp, target)
                try {
                    val f = flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    a.contentResolver.takePersistableUriPermission(target, if (f != 0) f else Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) { }
                a.drafts.delete(d.uri.toString())
                a.bg.ui {
                    busy = false; a.hideBusy()
                    // FR-47д: копия становится текущим документом (переоткрытие), дальше — автосохранение в неё.
                    a.onSaved(d, target, finishAfter)
                    if (finishAfter) a.finishAfterSave("Копия сохранена") else Ui.toast(a, "Копия сохранена")
                }
            } catch (e: Throwable) {
                val u = unwrap(e)
                val msg = if (u is SecurityException || u is FileNotFoundException) "Нет доступа к выбранному месту сохранения"
                          else "Не удалось сохранить копию"
                a.bg.ui { busy = false; a.hideBusy(); Ui.showChoice(a, "Не удалось сохранить копию", msg, listOf("OK" to {})) }
            } finally {
                tmp.delete()
            }
        }
    }

    // ------------------------------------------------------------------ цепочка записи (фоновый поток)

    /**
     * Собрать PDF текущего состояния во временный файл cacheDir (общая цепочка для сохранения и
     * экспорта, FR-58). Звать с фонового потока; snapshot должен быть закреплён (acquireSnapshot).
     */
    fun build(d: PdfDoc, snapshot: File, st: State, removePassword: Boolean): File {
        val limit = Runtime.getRuntime().maxMemory() / 3
        val t = File(a.cacheDir, "save-${System.nanoTime()}.pdf")
        try {
            val fromRenderer = d.formsEverModified || removePassword
            if (fromRenderer) {
                d.worker.submit(Callable {
                    ParcelFileDescriptor.open(t, ParcelFileDescriptor.MODE_READ_WRITE or
                        ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE).use { d.writeTo(it, removePassword) }
                }).get()
            }
            val baseFile = if (fromRenderer) t else snapshot
            val annots = if (fromRenderer) st.annots.map { withoutSourceObj(it) } else st.annots
            val needWriter = if (d.ownStripped) true else annots.isNotEmpty()
            if (!needWriter) {
                if (!fromRenderer) snapshot.copyTo(t, overwrite = true)
                return t
            }
            // Писатель работает с массивом байтов: файл + результат ≈ 2× размера в куче.
            if (baseFile.length() > limit) throw TooLargeException()
            val base = baseFile.readBytes()
            val out = if (d.ownStripped) PdfAnnotationSync.sync(base, annots) else PdfAnnotationWriter.append(base, annots)
            t.writeBytes(out)
            return t
        } catch (e: Throwable) { t.delete(); throw e }
    }

    /** Копия пометки без ссылки на объект изображения исходного файла (база — не снимок). */
    private fun withoutSourceObj(x: Annotation): Annotation {
        if (x !is ImageAnnotation || x.image.sourceObj == null) return x
        val i = x.image
        return x.copy(image = EmbeddedImage(i.widthPx, i.heightPx, i.jpeg, i.rgb, i.alpha, null))
    }

    fun verify(d: PdfDoc, f: File, expectedPages: Int, password: String?) {
        val pages = try {
            d.worker.submit(Callable {
                ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    val r = if (password != null) PdfRenderer(pfd, LoadParams.Builder().setPassword(password).build())
                            else PdfRenderer(pfd)
                    try { r.pageCount } finally { r.close() }
                }
            }).get()
        } catch (e: Throwable) {
            throw UserMessageException("Проверка сохранённого файла не прошла. Оригинал не изменён.", e)
        }
        if (pages != expectedPages) throw UserMessageException("Проверка сохранённого файла не прошла. Оригинал не изменён.")
    }

    private fun overwrite(d: PdfDoc, src: File) {
        val ctx = a.applicationContext
        val backup = try { makeBackupOnce(d) } catch (e: Throwable) {
            val u = unwrap(e)
            if (u is SecurityException || u is FileNotFoundException) throw UserMessageException("Нет доступа к файлу. Оригинал не изменён.", e)
            throw UserMessageException("Не удалось сделать резервную копию. Оригинал не изменён.", e)
        }
        val opened = BooleanArray(1)
        try {
            FileIo.writeFileToUri(ctx, src, d.uri, opened)
        } catch (e: Throwable) {
            val noPerm = e is SecurityException || e is FileNotFoundException
            if (!opened[0]) {
                throw UserMessageException(
                    if (noPerm) "Нет права на запись в этот файл — сохраните копию. Оригинал не изменён." else "Не удалось записать файл. Оригинал не изменён.", e)
            }
            // Оригинал мог измениться: восстанавливаем из резервной копии.
            // Копия «до открытия» сделана в начале сеанса; если файл уже автосохранялся в этом
            // сеансе, после отката в нём будет состояние «до открытия», а изменения сеанса — в черновике.
            val restored = backup != null && try { FileIo.writeFileToUri(ctx, backup, d.uri); true } catch (_: Throwable) { false }
            throw UserMessageException(when {
                restored && noPerm -> "Нет права на запись в этот файл — сохраните копию. Оригинал не изменён."
                restored -> "Не удалось записать файл. Оригинал не изменён."
                else -> "Не удалось записать файл. Резервная копия оригинала сохранена во внутренней памяти приложения."
            }, e)
        }
        val (s, m) = stat(d.uri)
        knownSize = s; knownModified = m
    }

    /** FR-48: резервная копия один раз за сеанс открытия — состояние «до открытия» (= снимок). */
    private fun makeBackupOnce(d: PdfDoc): File? {
        val dir = backupDir(a).apply { mkdirs() }
        if (backupDone) return dir.listFiles()?.filter { it.name.contains("-${uriTag(d.uri)}-") }?.maxByOrNull { it.lastModified() }
        val safe = d.displayName.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").take(80).ifBlank { "document.pdf" }
        val f = File(dir, "${System.currentTimeMillis()}-${uriTag(d.uri)}-$safe")
        try {
            // Снимок = файл в момент открытия (D1); если его нет — копируем текущий оригинал.
            val snap = d.snapshot
            if (snap.exists()) snap.copyTo(f, overwrite = true) else FileIo.copyUriToFile(a.applicationContext, d.uri, f)
        } catch (e: Throwable) { f.delete(); throw e }
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP_BACKUPS)?.forEach { it.delete() }
        backupDone = true
        return f
    }

    // ------------------------------------------------------------------ FR-47.2: изменён ли файл снаружи

    private fun stat(uri: Uri): Pair<Long, Long> {
        if (uri.scheme == "file") return uri.path?.let { File(it) }?.let { it.length() to it.lastModified() } ?: (-1L to -1L)
        var size = FileIo.querySize(a, uri)
        var mod = -1L
        try {
            a.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) mod = c.getLong(0)
            }
        } catch (_: Exception) { }
        if (size == 0L) size = -1L
        return size to mod
    }

    /** true, если размер или дата изменения отличаются от известных (при неизвестных — false). */
    private fun changedElsewhere(uri: Uri): Boolean {
        val ks = knownSize; val km = knownModified
        if (ks < 0 && km < 0) return false
        val (s, m) = stat(uri)
        return (ks >= 0 && s >= 0 && s != ks) || (km > 0 && m > 0 && m != km)
    }

    private class ConflictException : Exception()

    private fun messageFor(e: Throwable): String = when (e) {
        is UserMessageException -> e.message ?: "Не удалось сохранить файл. Оригинал не изменён."
        is TooLargeException -> "Файл слишком большой для записи пометок. Оригинал не изменён."
        is PdfFormatException -> (e.message ?: "Не удалось разобрать PDF") + ". Оригинал не изменён."
        is OutOfMemoryError -> "Недостаточно памяти для записи пометок. Оригинал не изменён."
        is SecurityException, is FileNotFoundException -> "Нет доступа к файлу. Оригинал не изменён."
        is NotImplementedError -> "Эта функция ещё не готова в этой сборке. Оригинал не изменён."
        else -> "Не удалось сохранить файл. Оригинал не изменён."
    }
}

package com.rassul.pdfreader.core.pdf

import com.rassul.pdfreader.core.annot.Annotation

/*
 * КОНТРАКТ (владелец реализации — агент «core-pdf»). Сигнатуры менять нельзя без согласования.
 * Чистый Kotlin/JVM, без Android.
 */

/** Ошибка разбора/записи PDF, сообщение — на русском, для показа пользователю. */
class PdfFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Пункт оглавления. pageIndex — 0-based, null если цель не удалось определить. */
data class OutlineItem(
    val title: String,
    val pageIndex: Int?,
    val level: Int,
    val children: List<OutlineItem>,
)

object PdfOutlineReader {
    /** Оглавление (/Outlines) документа. Пустой список, если его нет. Не бросает на битых закладках — пропускает их. */
    @Throws(PdfFormatException::class)
    fun read(pdf: ByteArray): List<OutlineItem> = OutlineReaderImpl.read(pdf)
}

object PdfAnnotationWriter {
    /**
     * Возвращает новый PDF = исходные байты без изменений + инкрементальное обновление
     * (ISO 32000-1 §7.5.6), добавляющее пометки на страницы как стандартные аннотации
     * /Ink, /Highlight, /Text (с потоками внешнего вида /AP, чтобы их видели все ридеры).
     * Координаты в аннотациях — «координаты страницы» (см. Annotations.kt), писатель сам
     * переводит их с учётом /MediaBox, /CropBox и /Rotate.
     */
    @Throws(PdfFormatException::class)
    fun append(pdf: ByteArray, annotations: List<Annotation>): ByteArray = AnnotationWriterImpl.append(pdf, annotations)
}

/* ------------------------------------------------------------------ v1.1 (КОНТРАКТ, реализация — агент CORE) */

object PdfOwnAnnotations {
    /**
     * Прочитать НАШИ аннотации (/NM с префиксом AnnotNames.PREFIX) обратно в модель — Ink, Highlight,
     * Text и Stamp-фото (ImageAnnotation с EmbeddedImage: jpeg для /DCTDecode, rgb(+alpha) для Flate,
     * sourceObj = номер объекта изображения). Чужие аннотации не возвращаются. Битые — пропускаются.
     */
    @Throws(PdfFormatException::class)
    fun read(pdf: ByteArray): List<Annotation> = OwnAnnotationsImpl.read(pdf)

    /**
     * Инкрементальное обновление: убрать наши аннотации из /Annots всех страниц (для показа:
     * PdfRenderer рисует «чистую» страницу, а пометки сеанса рисует наш слой поверх и их можно править).
     * Если наших нет — вернуть исходный массив как есть.
     */
    @Throws(PdfFormatException::class)
    fun strip(pdf: ByteArray): ByteArray = OwnAnnotationsImpl.strip(pdf)
}

object PdfAnnotationSync {
    /**
     * Инкрементальное обновление, после которого НАШИ аннотации файла = ровно [annotations]
     * (FR-43/45/56): неизменённые (тот же nm и равное содержимое) остаются как есть, изменённые —
     * переписываются (объект изображения переиспользуется по EmbeddedImage.sourceObj), удалённые —
     * убираются из /Annots, новые — добавляются. Чужие аннотации не трогаются.
     * Если менять нечего — вернуть исходный массив как есть (без новой ревизии).
     */
    @Throws(PdfFormatException::class)
    fun sync(pdf: ByteArray, annotations: List<Annotation>): ByteArray = OwnAnnotationsImpl.sync(pdf, annotations)
}

object PdfFlattener {
    /**
     * «Сплющенный» PDF (FR-62): пометки с /AP (кроме /Text, /Link, /Popup и форм без готового вида)
     * переносятся в содержимое страниц; результат — чистая перезапись (FR-63).
     */
    @Throws(PdfFormatException::class)
    fun flatten(pdf: ByteArray): ByteArray = FlattenImpl.flatten(pdf).bytes

    /**
     * То же, что [flatten], плюс сведения для итогового сообщения (FR-62в, FR-62е):
     * сколько пометок осталось аннотациями (нет готового вида, NoZoom/NoRotate) и оставлены ли поля формы.
     */
    @Throws(PdfFormatException::class)
    fun flattenWithReport(pdf: ByteArray): FlattenReport = FlattenImpl.flatten(pdf)
}

object PdfRewriter {
    /** Чистая перезапись (FR-63): только достижимые объекты последней ревизии, одна таблица xref, без истории. */
    @Throws(PdfFormatException::class)
    fun clean(pdf: ByteArray): ByteArray = CleanWriterImpl.clean(pdf)
}

/** Итог сплющивания: [keptNoAp] — пометок оставлено аннотациями; [formKept] — поля формы оставлены редактируемыми. */
class FlattenReport(val bytes: ByteArray, val keptNoAp: Int, val formKept: Boolean)

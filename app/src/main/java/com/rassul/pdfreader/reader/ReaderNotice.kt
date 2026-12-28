package com.rassul.pdfreader.reader

/**
 * Сообщение для главного экрана после выхода из документа (FR-43: «Изменения сохранены в «<имя>»»).
 * ReaderActivity кладёт, MainActivity забирает в onResume.
 */
object ReaderNotice {
    @Volatile private var pending: String? = null
    fun post(message: String) { pending = message }
    fun take(): String? { val m = pending; pending = null; return m }
}

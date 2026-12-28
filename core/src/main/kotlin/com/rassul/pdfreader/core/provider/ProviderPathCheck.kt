package com.rassul.pdfreader.core.provider

import java.io.File

/**
 * Проверка путей провайдера — чистые функции (без Android). FR-59.
 */
object ProviderPathCheck {
    /**
     * Файл base/segs, если после канонизации (раскрытие «..», символических ссылок) он лежит строго
     * внутри base; иначе null. Сегменты «.», «..», пустые и с «/» или «\u0000» отклоняются сразу.
     */
    fun resolve(base: File, segs: List<String>): File? {
        if (segs.isEmpty()) return null
        for (s in segs) if (s.isEmpty() || s == "." || s == ".." || s.contains('/') || s.contains('\\') || s.contains('\u0000')) return null
        return try {
            val b = base.canonicalFile
            var f = b
            for (s in segs) f = File(f, s)
            val c = f.canonicalFile
            if (c.path.startsWith(b.path + File.separator)) c else null
        } catch (_: Exception) { null }
    }

    fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "pdf" -> "application/pdf"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        else -> "application/octet-stream"
    }
}

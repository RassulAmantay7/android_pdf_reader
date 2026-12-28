package com.rassul.pdfreader.provider

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Свой ContentProvider вместо androidx FileProvider (FR-59).
 * authority = "<applicationId>.files", exported=false, grantUriPermissions=true (манифест).
 * Адреса: content://<authority>/share/<путь>  — только чтение (cacheDir/share);
 *         content://<authority>/camera/<имя>  — чтение/запись снимка камеры (cacheDir/camera).
 * Путь проверяется по каноническому виду (ProviderPathCheck): «..», ссылки и выход из папки — отказ.
 */
class FilesProvider : ContentProvider() {
    companion object {
        const val ROOT_SHARE = "share"
        const val ROOT_CAMERA = "camera"
        private const val SHARE_TTL_MS = 24L * 3600 * 1000

        fun authority(ctx: Context) = ctx.packageName + ".files"

        /** Папка cacheDir/share/<случайная> для одного экспорта (имена файлов сохраняются как есть). */
        fun newShareDir(ctx: Context): File {
            val d = File(File(ctx.cacheDir, ROOT_SHARE), "${System.currentTimeMillis()}-${(Math.random() * 1e6).toInt()}")
            d.mkdirs()
            return d
        }

        fun cameraDir(ctx: Context): File = File(ctx.cacheDir, ROOT_CAMERA).apply { mkdirs() }

        /** content:// для файла внутри cacheDir/share или cacheDir/camera. */
        fun uriFor(ctx: Context, f: File): Uri {
            val cache = ctx.cacheDir.canonicalFile
            val c = f.canonicalFile
            val rel = c.path.removePrefix(cache.path).trimStart('/')
            require(rel.startsWith("$ROOT_SHARE/") || rel.startsWith("$ROOT_CAMERA/")) { "Файл вне share/camera" }
            val b = Uri.Builder().scheme("content").authority(authority(ctx))
            for (seg in rel.split('/')) b.appendPath(seg)
            return b.build()
        }

        /** Уборка cacheDir/share: файлы старше 24 ч (FR-59). Звать с фонового потока. */
        fun cleanupShare(ctx: Context) {
            val limit = System.currentTimeMillis() - SHARE_TTL_MS
            fun walk(d: File) {
                d.listFiles()?.forEach { f ->
                    if (f.isDirectory) { walk(f); if (f.list()?.isEmpty() == true && f.lastModified() < limit) f.delete() }
                    else if (f.lastModified() < limit) f.delete()
                }
            }
            try { walk(File(ctx.cacheDir, ROOT_SHARE)) } catch (_: Exception) { }
            try { File(ctx.cacheDir, ROOT_CAMERA).listFiles()?.forEach { if (it.lastModified() < limit) it.delete() } } catch (_: Exception) { }
        }
    }

    override fun onCreate(): Boolean {
        val ctx = context ?: return true
        Thread({ cleanupShare(ctx) }, "share-cleanup").apply { isDaemon = true }.start()
        return true
    }

    /** Файл по адресу или FileNotFoundException. write=true — только для camera/. */
    private fun resolve(uri: Uri, write: Boolean): File {
        val ctx = context ?: throw FileNotFoundException("нет контекста")
        if (uri.authority != authority(ctx)) throw FileNotFoundException("чужой адрес")
        val segs = uri.pathSegments ?: emptyList()
        if (segs.size < 2) throw FileNotFoundException("неполный путь")
        val root = segs[0]
        if (root != ROOT_SHARE && root != ROOT_CAMERA) throw FileNotFoundException("нет такой папки")
        if (write && root != ROOT_CAMERA) throw SecurityException("Запись разрешена только для снимка камеры")
        val base = File(ctx.cacheDir, root)
        return ProviderPathCheck.resolve(base, segs.drop(1)) ?: throw FileNotFoundException("недопустимый путь")
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val write = mode.contains('w') || mode.contains('a')
        val f = resolve(uri, write)
        if (!write && !f.isFile) throw FileNotFoundException("нет файла")
        if (write && !f.exists()) throw FileNotFoundException("снимок не ожидается") // создаём только сами
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode))
    }

    override fun getType(uri: Uri): String = ProviderPathCheck.mimeOf(uri.lastPathSegment ?: "")

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val f = resolve(uri, false)
        val cols = (projection?.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
            ?: listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).toTypedArray()
        val c = MatrixCursor(cols, 1)
        c.addRow(cols.map { if (it == OpenableColumns.DISPLAY_NAME) f.name else f.length() }.toTypedArray())
        return c
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("insert")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

/**
 * Проверка путей провайдера — чистые функции (без Android). FR-59.
 * TODO(T5): при появлении ProviderPaths в :core — перейти на него.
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

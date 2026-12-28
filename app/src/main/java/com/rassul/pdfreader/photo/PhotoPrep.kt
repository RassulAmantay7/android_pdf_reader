package com.rassul.pdfreader.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.rassul.pdfreader.core.annot.EmbeddedImage
import java.io.ByteArrayOutputStream
import kotlin.math.max

/** Подготовленное фото: данные для PDF и готовый растр для показа (тот же размер). */
class PreparedPhoto(val image: EmbeddedImage, val bitmap: Bitmap)

/** Ошибка подготовки с текстом для пользователя. */
class PhotoException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Подготовка изображения для вставки (FR-52). Блокирующий вызов — звать с фонового потока.
 *  1) декодирование ImageDecoder (JPEG/PNG/WebP/HEIF/GIF — первый кадр); EXIF-ориентацию он
 *     применяет сам; запасной путь — BitmapFactory + inSampleSize + ExifInterface;
 *  2) длинная сторона ≤ 2048 px с сохранением пропорций, меньшие не увеличиваются;
 *  3) sRGB, 8 бит на канал (ARGB_8888, программный растр);
 *  4) без прозрачности → JPEG 85 (Bitmap.compress не пишет EXIF/GPS); с прозрачностью → RGB + альфа.
 */
object PhotoPrep {
    const val MAX_SIDE = 2048
    const val JPEG_QUALITY = 85

    /** Целевой размер: длинная сторона ≤ maxSide, пропорции сохраняются (FR-52 п. 3) — расчёт в :core. */
    fun fitLongSide(w: Int, h: Int, maxSide: Int = MAX_SIDE): Pair<Int, Int> =
        com.rassul.pdfreader.core.geometry.ImageGeometry.fitLongSide(w, h, maxSide)

    fun prepare(ctx: Context, uri: Uri): PreparedPhoto {
        val bmp = try { decodeWithImageDecoder(ctx, uri) } catch (_: Throwable) { null }
            ?: try { decodeWithBitmapFactory(ctx, uri) } catch (e: OutOfMemoryError) {
                throw PhotoException("Изображение слишком большое", e)
            } catch (e: Throwable) { throw PhotoException("Не удалось открыть изображение", e) }
        return try { encode(bmp) } catch (e: OutOfMemoryError) {
            bmp.recycle(); throw PhotoException("Недостаточно памяти для изображения", e)
        }
    }

    private fun decodeWithImageDecoder(ctx: Context, uri: Uri): Bitmap {
        val src = ImageDecoder.createSource(ctx.contentResolver, uri)
        return ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            val (tw, th) = fitLongSide(info.size.width, info.size.height)
            if (tw != info.size.width || th != info.size.height) decoder.setTargetSize(tw, th)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_DEFAULT
        }.let { ensureArgb(it) }
    }

    private fun decodeWithBitmapFactory(ctx: Context, uri: Uri): Bitmap {
        val cr = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: throw PhotoException("Не удалось открыть изображение")
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw PhotoException("Не удалось открыть изображение")
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: throw PhotoException("Не удалось открыть изображение")
        val orientation = try {
            cr.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        } catch (_: Exception) { null } ?: ExifInterface.ORIENTATION_NORMAL
        val m = exifMatrix(orientation)
        val (tw, th) = fitLongSide(bmp.width, bmp.height)
        // Масштаб в системе исходного растра (preScale = сначала масштаб, потом EXIF-поворот).
        // Проверять обе стороны: у узких картинок (1×5000 → 1×2048) ширина не меняется.
        if (tw != bmp.width || th != bmp.height) m.preScale(tw.toFloat() / bmp.width, th.toFloat() / bmp.height)
        if (!m.isIdentity) {
            val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (r !== bmp) bmp.recycle()
            bmp = r
        }
        return ensureArgb(bmp)
    }

    /** Матрица для EXIF Orientation 1–8 (TIFF 6.0 / Exif 2.3, тег 0x0112). */
    private fun exifMatrix(o: Int): Matrix = Matrix().apply {
        when (o) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
            else -> {}
        }
    }

    private fun ensureArgb(b: Bitmap): Bitmap {
        if (b.config == Bitmap.Config.ARGB_8888) {
            val cs = b.colorSpace
            if (cs == null || cs.isSrgb) return b
        }
        val c = b.copy(Bitmap.Config.ARGB_8888, false) ?: throw PhotoException("Не удалось открыть изображение")
        if (c !== b) b.recycle()
        return c
    }

    /** Растр → EmbeddedImage (JPEG 85 или RGB + альфа, FR-52 п. 5). */
    fun encode(bmp: Bitmap): PreparedPhoto {
        val w = bmp.width; val h = bmp.height
        val row = IntArray(w)
        var transparent = false
        if (bmp.hasAlpha()) {
            loop@ for (y in 0 until h) {
                bmp.getPixels(row, 0, w, 0, y, w, 1)
                for (p in row) if ((p ushr 24) != 0xFF) { transparent = true; break@loop }
            }
        }
        if (!transparent) {
            val out = ByteArrayOutputStream(w * h / 4)
            if (!bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) throw PhotoException("Не удалось подготовить изображение")
            return PreparedPhoto(EmbeddedImage(w, h, jpeg = out.toByteArray()), bmp)
        }
        // getPixels возвращает НЕпредумноженные ARGB (документация Bitmap.getPixels) — то, что нужно
        // для /SMask: цвет и альфа хранятся раздельно (ISO 32000-1 §11.6.5.3).
        val rgb = ByteArray(w * h * 3)
        val alpha = ByteArray(w * h)
        var i3 = 0; var i1 = 0
        for (y in 0 until h) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            for (p in row) {
                rgb[i3++] = (p shr 16).toByte(); rgb[i3++] = (p shr 8).toByte(); rgb[i3++] = p.toByte()
                alpha[i1++] = (p ushr 24).toByte()
            }
        }
        return PreparedPhoto(EmbeddedImage(w, h, rgb = rgb, alpha = alpha), bmp)
    }

    /** Растр для показа из EmbeddedImage (фото, прочитанное из файла или черновика). */
    fun decodeForDisplay(img: EmbeddedImage): Bitmap? {
        img.jpeg?.let { j ->
            val o = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
            }
            return BitmapFactory.decodeByteArray(j, 0, j.size, o)
        }
        val rgb = img.rgb ?: return null
        val w = img.widthPx; val h = img.heightPx
        val a = img.alpha
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        var i3 = 0; var i1 = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                val r = rgb[i3++].toInt() and 0xFF; val g = rgb[i3++].toInt() and 0xFF; val b = rgb[i3++].toInt() and 0xFF
                val al = if (a != null) a[i1++].toInt() and 0xFF else 0xFF
                row[x] = (al shl 24) or (r shl 16) or (g shl 8) or b
            }
            bmp.setPixels(row, 0, w, 0, y, w, 1) // setPixels принимает непредумноженные цвета
        }
        return bmp
    }
}

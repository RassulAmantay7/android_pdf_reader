package com.rassul.pdfreader.reader.view

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import com.rassul.pdfreader.core.annot.EmbeddedImage
import com.rassul.pdfreader.photo.PhotoPrep
import java.util.IdentityHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Растры фото для показа. Ключ — объект EmbeddedImage (по identity): при перемещении/повороте
 * ImageAnnotation.copy() сохраняет тот же объект изображения, поэтому растр не декодируется заново.
 * Декодирование — в своём фоновом потоке (не на doc.worker, чтобы не задерживать рендер страниц).
 * Методы — из UI-потока.
 */
internal class ImageBitmapCache(private val maxBytes: Long, private val onReady: () -> Unit) {
    private val identity = IdentityHashMap<EmbeddedImage, Bitmap>()
    private val pending = java.util.Collections.newSetFromMap(IdentityHashMap<EmbeddedImage, Boolean>())
    private val failed = java.util.Collections.newSetFromMap(IdentityHashMap<EmbeddedImage, Boolean>())
    private val main = Handler(Looper.getMainLooper())
    private var bytes = 0L
    private var exec: ExecutorService? = null
    @Volatile private var gen = 0

    /** Растр или null (тогда начато декодирование, по готовности будет onReady). */
    fun get(img: EmbeddedImage): Bitmap? {
        identity[img]?.let { if (!it.isRecycled) return it }
        if (img in pending || img in failed) return null
        pending.add(img)
        val g = gen
        val e = exec ?: Executors.newSingleThreadExecutor { r -> Thread(r, "photo-decode").apply { isDaemon = true } }.also { exec = it }
        try {
            e.execute {
                val b = try { PhotoPrep.decodeForDisplay(img) } catch (_: Throwable) { null }
                main.post {
                    if (g != gen) { b?.recycle(); return@post }
                    pending.remove(img)
                    if (b == null) failed.add(img) else put(img, b)
                    onReady()
                }
            }
        } catch (_: Exception) { pending.remove(img) }
        return null
    }

    /** Положить готовый растр (после подготовки фото — без повторного декодирования). */
    fun put(img: EmbeddedImage, b: Bitmap) {
        identity.remove(img)?.let { bytes -= it.allocationByteCount }
        identity[img] = b
        bytes += b.allocationByteCount
        trim(img)
    }

    /** Оставить только растры изображений, которые ещё используются. */
    fun retain(alive: Collection<EmbeddedImage>) {
        val set = java.util.Collections.newSetFromMap(IdentityHashMap<EmbeddedImage, Boolean>()).apply { addAll(alive) }
        val it = identity.entries.iterator()
        while (it.hasNext()) { val e = it.next(); if (e.key !in set) { bytes -= e.value.allocationByteCount; it.remove() } }
        failed.retainAll { it in set }
    }

    private fun trim(keep: EmbeddedImage) {
        if (bytes <= maxBytes) return
        val it = identity.entries.iterator()
        while (bytes > maxBytes && it.hasNext()) {
            val e = it.next()
            if (e.key === keep) continue
            bytes -= e.value.allocationByteCount; it.remove()
        }
    }

    fun clear() {
        gen++
        identity.clear(); pending.clear(); failed.clear(); bytes = 0
    }

    fun shutdown() { clear(); exec?.shutdownNow(); exec = null }
}

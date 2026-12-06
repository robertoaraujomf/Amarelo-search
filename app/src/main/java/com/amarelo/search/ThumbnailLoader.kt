package com.amarelo.search

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.util.concurrent.Executors

/**
 * Small, bounded thumbnail loader. Image files are decoded directly from their real paths;
 * the optimized tree never creates or caches a second copy of the picture on storage.
 */
object ThumbnailLoader {
    private val executor = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024L / 8L).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun load(path: String, targetPx: Int, callback: (Bitmap?) -> Unit) {
        val key = "$path@$targetPx"
        cache.get(key)?.let { bitmap ->
            mainHandler.post { callback(bitmap) }
            return
        }
        executor.execute {
            val bitmap = try {
                decode(path, targetPx)
            } catch (_: Throwable) {
                null
            }
            if (bitmap != null) cache.put(key, bitmap)
            mainHandler.post { callback(bitmap) }
        }
    }

    private fun decode(path: String, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetPx &&
            bounds.outHeight / (sample * 2) >= targetPx
        ) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeFile(path, options)
    }
}

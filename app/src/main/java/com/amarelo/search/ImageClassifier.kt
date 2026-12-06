package com.amarelo.search

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.os.Build
import java.io.File
import java.util.Locale

/**
 * Detects images that are probably not regular photos of people or landscapes
 * (screenshots, memes, stickers, documents, charts, logos, wallpapers, icons...).
 *
 * The decision combines file/path hints with a lightweight pixel analysis. It runs
 * fully on-device, needs no network and never modifies the files.
 */
object ImageClassifier {

    private val nameMarkers = listOf(
        "screenshot", "screen-shot", "screen_shot", "screencap", "captura de tela",
        "captura_tela", "captura", "meme", "sticker", "figurinha", "emoji",
        "icon", "icone", "ícone", "logo", "logotipo", "banner", "wallpaper",
        "papel de parede", "background", "chart", "grafico", "gráfico",
        "diagram", "diagrama", "infografico", "infográfico", "scan", "digitaliz",
        "documento", "receipt", "recibo", "boleto", "nota fiscal", "qrcode",
        "qr-code", "qr_code", "barcode", "codigo de barras", "código de barras",
        "mockup", "vector", "drawing", "desenho", "ilustracao", "ilustração"
    )

    private val pathMarkers = listOf(
        "/screenshot/", "/screenshots/", "/capturas/", "/captura de tela/",
        "/screen recordings/", "/stickers/", "/emoji/", "/wallpapers/",
        "/papel de parede/"
    )

    private val cameraRawExtensions = setOf(
        "dng", "raw", "cr2", "nef", "arw", "orf", "rw2", "heic", "heif"
    )

    fun isNonPhoto(file: IndexedFile): Boolean {
        val name = file.name.lowercase(Locale.ROOT)
        val path = file.path.lowercase(Locale.ROOT).replace('\\', '/')

        if (nameMarkers.any { name.contains(it) }) return true
        if (pathMarkers.any { path.contains(it) }) return true

        // Camera files are almost certainly real photos.
        if (FileTypes.extensionOf(file.name) in cameraRawExtensions) return false
        if (path.contains("/dcim/camera/") || path.contains("/100andro/")) return false
        if (hasCameraExif(file.path)) return false

        // Names shared by WhatsApp (IMG-...) are not trusted: many stickers and memes
        // use them, so the pixel analysis decides.
        val bitmap = decodeSample(file.path, 96) ?: return false
        return try {
            isGraphic(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun hasCameraExif(path: String): Boolean {
        return try {
            val exif = ExifInterface(path)
            val make = exif.getAttribute(ExifInterface.TAG_MAKE)
            val model = exif.getAttribute(ExifInterface.TAG_MODEL)
            !make.isNullOrBlank() || !model.isNullOrBlank()
        } catch (_: Throwable) {
            false
        }
    }

    private fun isGraphic(bitmap: Bitmap): Boolean {
        val width = bitmap.width
        val height = bitmap.height
        if (width < 8 || height < 8) return true
        val total = width * height
        if (total == 0) return false

        val pixels = IntArray(total)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val colors = HashSet<Int>(minOf(total, 8192))
        val previousRow = IntArray(width)
        var flatPairs = 0
        var pairs = 0
        var previous = -1
        var transparentPixels = 0

        for (y in 0 until height) {
            for (x in 0 until width) {
                val pixel = pixels[y * width + x]
                if (((pixel ushr 24) and 0xFF) < 250) transparentPixels++
                val quantized = quantize(pixel)
                colors.add(quantized)
                if (x > 0) {
                    pairs++
                    if (quantized == previous) flatPairs++
                }
                if (y > 0) {
                    pairs++
                    if (quantized == previousRow[x]) flatPairs++
                }
                previous = quantized
                previousRow[x] = quantized
            }
        }

        val uniqueRatio = colors.size.toFloat() / total
        val flatRatio = if (pairs == 0) 0f else flatPairs.toFloat() / pairs

        // Few colors or large flat areas are strong indicators of drawings, documents,
        // screenshots, logos and other computer-generated images. The thresholds are
        // conservative so regular photos (including skies and plain walls) stay photos.
        if (uniqueRatio < 0.05f) return true
        if (flatRatio > 0.80f) return true
        if (uniqueRatio < 0.10f && flatRatio > 0.55f) return true
        if (uniqueRatio < 0.20f && flatRatio > 0.68f) return true
        if (transparentPixels > total / 100 && uniqueRatio < 0.40f) return true
        return false
    }

    private fun quantize(pixel: Int): Int {
        val red = (pixel ushr 16) and 0xFF
        val green = (pixel ushr 8) and 0xFF
        val blue = pixel and 0xFF
        val alpha = (pixel ushr 24) and 0xFF
        val alphaBucket = if (alpha < 16) 0 else 1
        return (alphaBucket shl 15) or
            ((red shr 3) shl 10) or
            ((green shr 3) shl 5) or
            (blue shr 3)
    }

    private fun decodeSample(path: String, maxPx: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val source = ImageDecoder.createSource(File(path))
                return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val width = info.size.width
                    val height = info.size.height
                    if (width > 0 && height > 0) {
                        val scale = maxOf(
                            1f,
                            minOf(width.toFloat() / maxPx, height.toFloat() / maxPx)
                        )
                        decoder.setTargetSize(
                            (width / scale).toInt().coerceAtLeast(1),
                            (height / scale).toInt().coerceAtLeast(1)
                        )
                    }
                }
            } catch (_: Throwable) {
                // Fall through to BitmapFactory.
            }
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxPx &&
            bounds.outHeight / (sample * 2) >= maxPx
        ) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(path, options)
    }
}

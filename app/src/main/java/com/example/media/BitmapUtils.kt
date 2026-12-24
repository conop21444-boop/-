package com.example.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min

object BitmapUtils {

    fun downscale(source: Bitmap, maxEdge: Int = 1440): Bitmap {
        val longest = max(source.width, source.height)
        if (longest <= maxEdge || source.width <= 0 || source.height <= 0) {
            return source
        }
        val scale = maxEdge.toFloat() / longest.toFloat()
        val newWidth = max(1, (source.width * scale).toInt())
        val newHeight = max(1, (source.height * scale).toInt())
        return Bitmap.createScaledBitmap(source, newWidth, newHeight, true)
    }

    /**
     * Detects black/blank frames produced by DRM or FLAG_SECURE apps so we never
     * send empty black images or hallucinate results from them.
     */
    fun isLikelyBlackOrProtected(bitmap: Bitmap): Boolean {
        if (bitmap.width < 8 || bitmap.height < 8) return true
        val stepX = max(1, bitmap.width / 12)
        val stepY = max(1, bitmap.height / 16)
        var samples = 0
        var sumLuma = 0.0
        var maxLuma = 0
        for (y in stepY / 2 until bitmap.height step stepY) {
            for (x in stepX / 2 until bitmap.width step stepX) {
                val pixel = bitmap.getPixel(x, y)
                val luma = (Color.red(pixel) * 299 + Color.green(pixel) * 587 + Color.blue(pixel) * 114) / 1000
                sumLuma += luma
                if (luma > maxLuma) maxLuma = luma
                samples++
            }
        }
        if (samples == 0) return true
        val avg = sumLuma / samples
        return avg < 4.0 && maxLuma < 12
    }

    /**
     * Compares a small grid of pixels to detect nearly identical consecutive burst frames
     * so we avoid wasting bandwidth/tokens on duplicate frames while keeping frames where text changed.
     */
    fun isNearlyIdentical(a: Bitmap, b: Bitmap, threshold: Double = 2.5): Boolean {
        if (a.width != b.width || a.height != b.height) return false
        val stepX = max(1, a.width / 16)
        val stepY = max(1, a.height / 24)
        var diffSum = 0.0
        var count = 0
        for (y in stepY / 2 until a.height step stepY) {
            for (x in stepX / 2 until a.width step stepX) {
                val p1 = a.getPixel(x, y)
                val p2 = b.getPixel(x, y)
                val dr = kotlin.math.abs(Color.red(p1) - Color.red(p2))
                val dg = kotlin.math.abs(Color.green(p1) - Color.green(p2))
                val db = kotlin.math.abs(Color.blue(p1) - Color.blue(p2))
                diffSum += (dr + dg + db) / 3.0
                count++
            }
        }
        return count > 0 && (diffSum / count) <= threshold
    }

    suspend fun saveThumbnail(context: Context, bitmap: Bitmap): String? = withContext(Dispatchers.IO) {
        try {
            val dir = File(context.filesDir, "hunts").apply { mkdirs() }
            val file = File(dir, "hunt_${System.currentTimeMillis()}.jpg")
            val scaled = downscale(bitmap, maxEdge = 800)
            FileOutputStream(file).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
            if (scaled !== bitmap) {
                scaled.recycle()
            }
            file.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    suspend fun decodeFromUri(context: Context, uri: Uri, maxEdge: Int = 1440): Bitmap? =
        withContext(Dispatchers.IO) {
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, bounds)
                }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

                var sampleSize = 1
                while (max(bounds.outWidth / sampleSize, bounds.outHeight / sampleSize) > maxEdge * 2) {
                    sampleSize *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, opts)
                } ?: return@withContext null

                val scaled = downscale(decoded, maxEdge)
                if (scaled !== decoded) decoded.recycle()
                scaled
            } catch (_: Exception) {
                null
            }
        }

    fun pickBestBurstFrame(frames: List<Bitmap>): Bitmap? {
        return frames.firstOrNull { !isLikelyBlackOrProtected(it) } ?: frames.firstOrNull()
    }

    /** Compute simple pixel variance score to pick sharper frame when burst captures multiple. */
    fun cropAreaLabel(bitmap: Bitmap): String = "${min(bitmap.width, bitmap.height)}px"
}

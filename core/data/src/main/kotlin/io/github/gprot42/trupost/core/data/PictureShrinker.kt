package io.github.gprot42.trupost.core.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import io.github.gprot42.trupost.core.common.MailLog
import java.io.IOException
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pictures put into the text of a message: made small enough for email (a phone photo is several MB and 4000
 * pixels wide; 1600 is plenty on any screen) and saved as JPEG. Android's decoder turns the photo the right way up.
 */
internal object PictureShrinker {
    private const val TAG = "Pictures"
    private const val MAX_SIDE = 1600
    private const val QUALITY = 85

    fun decode(context: Context, uri: Uri): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val (w, h) = fit(info.size.width, info.size.height)
                decoder.setTargetSize(w, h)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            decodeOld(context, uri)
        }
    } catch (e: IOException) {
        MailLog.w(TAG, "couldn't read the picture", e)
        null
    }

    /** Android 8: no ImageDecoder; read the size first, then a scaled-down copy. */
    private fun decodeOld(context: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val bitmap = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val (w, h) = fit(bitmap.width, bitmap.height)
        return if (w == bitmap.width) bitmap else Bitmap.createScaledBitmap(bitmap, w, h, true).also { bitmap.recycle() }
    }

    fun writeJpeg(bitmap: Bitmap, out: OutputStream) {
        bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
    }

    /** [width] × [height] shrunk so the longer side is at most [MAX_SIDE]; never enlarged. */
    internal fun fit(width: Int, height: Int): Pair<Int, Int> {
        val longest = max(width, height)
        if (longest <= MAX_SIDE) return width to height
        val scale = MAX_SIDE.toFloat() / longest
        return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
    }
}

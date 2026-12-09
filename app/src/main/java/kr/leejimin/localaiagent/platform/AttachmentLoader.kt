package kr.leejimin.localaiagent.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import kr.leejimin.localaiagent.core.Attachment
import kr.leejimin.localaiagent.core.Attachments
import java.io.ByteArrayOutputStream

/**
 * Turns picked content uris into chat attachments: images are downscaled to 1280px JPEG and
 * base64-encoded for OpenAI-compatible vision payloads, text files are read and clipped.
 */
object AttachmentLoader {

    const val MAX_IMAGE_DIMENSION = 1280
    const val JPEG_QUALITY = 85

    fun displayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) return cursor.getString(0) ?: ""
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "attachment"
    }

    fun sizeOf(context: Context, uri: Uri, fallback: Long = 0L): Long = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getLong(0)
        }
        fallback
    }.getOrDefault(fallback)

    fun loadImage(context: Context, uri: Uri): Attachment {
        val name = displayName(context, uri).ifBlank { "image.jpg" }
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (longest / sample > MAX_IMAGE_DIMENSION * 2) sample *= 2

        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IllegalStateException("이미지를 읽지 못했어요.")
        val scaled = scaleDown(decoded, MAX_IMAGE_DIMENSION)
        val buffer = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, buffer)
        if (scaled !== decoded) decoded.recycle()
        scaled.recycle()
        val bytes = buffer.toByteArray()
        return Attachments.image(
            mimeType = "image/jpeg",
            name = name.substringBeforeLast('.') + ".jpg",
            base64 = Base64.encodeToString(bytes, Base64.NO_WRAP),
            sizeBytes = bytes.size.toLong(),
        )
    }

    private fun scaleDown(source: Bitmap, maxDimension: Int): Bitmap {
        val longest = maxOf(source.width, source.height)
        if (longest <= maxDimension) return source
        val ratio = maxDimension.toFloat() / longest
        val matrix = Matrix().apply { postScale(ratio, ratio) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    fun loadTextFile(context: Context, uri: Uri): Attachment {
        val name = displayName(context, uri).ifBlank { "file.txt" }
        val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            ?: throw IllegalStateException("파일을 읽지 못했어요.")
        return Attachments.file(name = name, text = raw, sizeBytes = raw.toByteArray().size.toLong())
    }

    fun looksLikeImage(context: Context, uri: Uri): Boolean {
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        return Attachments.isImageMime(mime, displayName(context, uri))
    }
}

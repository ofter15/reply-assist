package com.replyassist.generation

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import com.replyassist.reply.ReplyImage
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.roundToInt

internal class ChatImage(val preview: Bitmap, val requestImage: ReplyImage)

internal fun loadChatImage(resolver: ContentResolver, uri: Uri): ChatImage {
    val bitmap = if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            val (width, height) = scaledSize(info.size.width, info.size.height, UPLOAD_EDGE)
            decoder.setTargetSize(width, height)
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
        }
    } else {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        require(options.outWidth > 0 && options.outHeight > 0)
        val longestEdge = maxOf(options.outWidth, options.outHeight)
        options.inSampleSize = Integer.highestOneBit(maxOf(1, longestEdge / UPLOAD_EDGE))
        options.inJustDecodeBounds = false
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IOException("Unreadable image")
    }

    val (width, height) = scaledSize(bitmap.width, bitmap.height, UPLOAD_EDGE)
    val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
    val opaque = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        val canvas = Canvas(this)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(scaled, 0f, 0f, null)
    }
    val jpeg = ByteArrayOutputStream().use { output ->
        check(opaque.compress(Bitmap.CompressFormat.JPEG, 88, output))
        output.toByteArray()
    }
    val (previewWidth, previewHeight) = scaledSize(width, height, 420)
    return ChatImage(Bitmap.createScaledBitmap(opaque, previewWidth, previewHeight, true), ReplyImage(jpeg))
}

private fun scaledSize(width: Int, height: Int, limit: Int): Pair<Int, Int> {
    val scale = minOf(1.0, limit.toDouble() / maxOf(width, height))
    return maxOf(1, (width * scale).roundToInt()) to maxOf(1, (height * scale).roundToInt())
}

private const val UPLOAD_EDGE = 2_800

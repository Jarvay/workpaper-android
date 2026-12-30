package jarvay.workpaper.others

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.HardwareRenderer
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.annotation.IntRange
import androidx.annotation.RequiresApi
import com.blankj.utilcode.util.LogUtils
import jarvay.workpaper.JNIWrapper
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min


fun Bitmap.scaleFixedRatio(targetWidth: Int, targetHeight: Int, useMin: Boolean = true): Bitmap {
    val scaleWidth = (targetWidth.toFloat()) / width
    val scaleHeight = (targetHeight.toFloat()) / height

    val scaleRatio = if (useMin) {
        min(scaleHeight.toDouble(), scaleWidth.toDouble()).toFloat()
    } else {
        max(scaleHeight.toDouble(), scaleWidth.toDouble()).toFloat()
    }
    val matrix = Matrix()
    matrix.postScale(scaleRatio, scaleRatio)
    return Bitmap.createBitmap(this, 0, 0, width, height, matrix, true)
}

fun Bitmap.centerCrop(targetWidth: Int, targetHeight: Int): Bitmap {
    val srcRate = width.toFloat() / height.toFloat()
    val desRate: Float = targetWidth.toFloat() / targetHeight.toFloat()
    var dx = 0
    var dy = 0
    if (srcRate == desRate) {
        return this
    } else if (srcRate > desRate) {
        dx = (width - targetWidth) / 2
    } else {
        dy = (height - targetHeight) / 2
    }

    return Bitmap.createBitmap(this, dx, dy, targetWidth, targetHeight)
}

fun coverBitmapFromContentUri(contentUri: Uri, context: Context): Bitmap? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, contentUri)
        retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
    } finally {
        retriever.release()
    }
}

private fun calculateInSampleSize(
    srcWidth: Int,
    srcHeight: Int,
    maxWidth: Int,
    maxHeight: Int
): Int {
    if (srcWidth <= 0 || srcHeight <= 0 || maxWidth <= 0 || maxHeight <= 0) return 1
    var sampleSize = 1
    while (srcWidth / sampleSize > maxWidth || srcHeight / sampleSize > maxHeight) {
        if (sampleSize >= 64) break
        sampleSize *= 2
    }
    return sampleSize
}

/**
 * Samples the image so the decoded result is at least the requested pixel
 * size (ratio-based instead of a power-of-two multiple), so the subsequent
 * scaleFixedRatio only performs a tiny scale and quality is preserved.
 * Uses reflection because SampledDecoder is not present in every compile SDK.
 */
private fun applyExactSampleSize(
    decoder: Any,
    srcWidth: Int,
    srcHeight: Int,
    maxWidth: Int,
    maxHeight: Int
) {
    val sampleWidth = ceil(srcWidth.toDouble() / maxWidth).toInt()
    val sampleHeight = ceil(srcHeight.toDouble() / maxHeight).toInt()
    val sampleSize = maxOf(sampleWidth, sampleHeight).coerceAtLeast(1)
    runCatching {
        decoder.javaClass
            .getMethod("setSampleSize", Int::class.javaPrimitiveType)
            .invoke(decoder, sampleSize)
    }
}

fun bitmapFromContentUri(
    contentUri: Uri,
    context: Context,
    options: BitmapFactory.Options = BitmapFactory.Options(),
    maxWidth: Int = 0,
    maxHeight: Int = 0
): Bitmap? {
    fun fromStream(): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(contentUri)?.use { inputStream ->
                BitmapFactory.decodeStream(inputStream, null, bounds)
            }
            context.contentResolver.openInputStream(contentUri)?.use { inputStream ->
                BitmapFactory.decodeStream(inputStream, null, options.apply {
                    if (maxWidth > 0 && maxHeight > 0) {
                        inSampleSize = calculateInSampleSize(
                            bounds.outWidth, bounds.outHeight, maxWidth, maxHeight
                        )
                    }
                    inMutable = true
                })
            }
        } catch (e: Exception) {
            LogUtils.w("bitmapFromContentUri", "Load bitmap failed", e.toString())
            e.printStackTrace()
            null
        }
    }

    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        try {
            val source =
                ImageDecoder.createSource(context.contentResolver, contentUri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.isMutableRequired = true
                if (maxWidth > 0 && maxHeight > 0 &&
                    info.size.width > maxWidth && info.size.height > maxHeight
                ) {
                    applyExactSampleSize(
                        decoder, info.size.width, info.size.height, maxWidth, maxHeight
                    )
                }
            }
        } catch (_: Exception) {
            fromStream()
        }
    } else {
        fromStream()
    }
}

fun Bitmap.blur(@IntRange(1, 25) radius: Int): Bitmap {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        try {
            blurHardwareBuffer(radius)
        } catch (e: Exception) {
            LogUtils.w(
                "Bitmap.blur",
                "HardwareBuffer blur failed, falling back to JNI",
                e.toString()
            )
            JNIWrapper.blur(this, radius)
        }
    } else {
        JNIWrapper.blur(this, radius)
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private fun Bitmap.blurHardwareBuffer(radius: Int): Bitmap {
    var imageReader: ImageReader? = null
    var hardwareRenderer: HardwareRenderer? = null
    var renderNode: RenderNode? = null
    var image: Image? = null
    var hardwareBitmap: Bitmap? = null

    try {
        imageReader = ImageReader.newInstance(
            width, height,
            PixelFormat.RGBA_8888, 2,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT
        )

        renderNode = RenderNode("BlurEffect")
        hardwareRenderer = HardwareRenderer()

        hardwareRenderer.setSurface(imageReader.surface)
        hardwareRenderer.setContentRoot(renderNode)
        renderNode.setPosition(0, 0, imageReader.width, imageReader.height)

        renderNode.setRenderEffect(
            RenderEffect.createBlurEffect(
                radius.toFloat(), radius.toFloat(),
                Shader.TileMode.MIRROR
            )
        )

        val renderCanvas = renderNode.beginRecording()
        renderCanvas.drawBitmap(this, 0f, 0f, null)
        renderNode.endRecording()

        hardwareRenderer.createRenderRequest()
            .setWaitForPresent(true)
            .syncAndDraw()

        image = imageReader.acquireNextImage()
            ?: throw RuntimeException("Blur failed: ImageReader.acquireNextImage() returned null")
        val hardwareBuffer =
            image.hardwareBuffer ?: throw RuntimeException("Blur failed: Image.hardwareBuffer is null")

        hardwareBitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, null)
            ?: throw RuntimeException("Blur failed: Bitmap.wrapHardwareBuffer() returned null")
        return hardwareBitmap.copy(Bitmap.Config.ARGB_8888, true)
    } finally {
        hardwareBitmap?.recycle()
        renderNode?.setRenderEffect(null)
        hardwareRenderer?.setContentRoot(null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            hardwareRenderer?.destroy()
        }
        image?.close()
        imageReader?.close()
    }
}

fun Bitmap.noise(@IntRange(1, 100) percent: Int): Bitmap {
    return JNIWrapper.noise(this, percent)
}

fun Bitmap.effect(
    brightness: Int,
    contrast: Int,
    saturation: Int,
): Bitmap {
    val b = (brightness - 50) * 50 / 150
    val c = (contrast - 50) * 50 / 150
    val s = (saturation - 50) * 50 / 150

    if (b == 0 && c == 0 && s == 0) {
        return this
    }

    return JNIWrapper.effect(this, b, c, s)
}


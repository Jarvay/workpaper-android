package jarvay.workpaper.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.blankj.utilcode.util.LogUtils
import dagger.hilt.android.qualifiers.ApplicationContext
import jarvay.workpaper.others.bitmapFromContentUri
import jarvay.workpaper.request.RetrofitClient
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Depth map generation and cache management.
 *
 * The model file must be placed at filesDir/models/depth_anything_v2.tflite
 * (Qualcomm QAI Hub Depth Anything V2 Small TFLite, input 518x518).
 * Generated depth maps are cached to filesDir/depth/ keyed by the hash of contentUri,
 * keeping only the most recent ACTIVE_CACHE_SIZE entries to avoid unbounded growth.
 */
@Singleton
class DepthMapManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val retrofitClient: RetrofitClient
) {
    companion object {
        private const val TAG = "DepthMapManager"
        private const val MODEL_DIR = "models"
        private const val MODEL_NAME = "depth_anything_v2.tflite"
        private const val DEPTH_DIR = "depth"
        const val ACTIVE_CACHE_SIZE = 3
        private const val SMOOTH_ITERATIONS = 1
        private const val CACHE_VERSION = "v2"

        const val MODEL_DOWNLOAD_URL =
            "https://qaihub-public-assets.s3.us-west-2.amazonaws.com/qai-hub-models/models/depth_anything_v2/releases/v0.68.0/depth_anything_v2-tflite-float.zip"
    }

    private var interpreter: Interpreter? = null

    private val modelFile: File
        get() = File(context.filesDir, "$MODEL_DIR/$MODEL_NAME")

    private val depthDir: File
        get() = File(context.filesDir, DEPTH_DIR).apply { if (!exists()) mkdirs() }

    fun isModelAvailable(): Boolean = modelFile.exists()

    /**
     * Downloads and extracts the model file. Caller must run this on an IO thread.
     * Downloads the zip to a temp file, extracts the .tflite, then atomically writes it to the target path.
     * @param onProgress progress callback (bytesRead, totalBytes)
     * @return true on success, false on failure
     */
    suspend fun downloadModel(onProgress: (Long, Long) -> Unit = { _, _ -> }): Boolean {
        val modelDir = File(context.filesDir, MODEL_DIR).apply { if (!exists()) mkdirs() }
        val zipTemp = File(context.cacheDir, "depth_model_download.zip")
        try {
            LogUtils.i(TAG, "Downloading model from $MODEL_DOWNLOAD_URL")
            // Suspending request: non-2xx throws HttpException, handled by the catch below
            val body = retrofitClient.modelDownloadService.download(MODEL_DOWNLOAD_URL)
            val total = body.contentLength()
            var downloaded = 0L
            val buffer = ByteArray(64 * 1024)
            FileOutputStream(zipTemp).use { out ->
                body.byteStream().use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                        downloaded += read
                        onProgress(downloaded, total)
                    }
                }
            }
            LogUtils.i(TAG, "Download complete: $downloaded bytes")

            // Extract the .tflite entry
            val finalTemp = File(modelDir, "$MODEL_NAME.tmp")
            var found = false
            ZipInputStream(FileInputStream(zipTemp)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && entry.name.endsWith(".tflite", ignoreCase = true)) {
                        FileOutputStream(finalTemp).use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val read = zis.read(buf)
                                if (read == -1) break
                                out.write(buf, 0, read)
                            }
                        }
                        found = true
                        LogUtils.i(TAG, "Extracted ${entry.name}")
                        zis.closeEntry()
                        break
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            if (!found || finalTemp.length() == 0L) {
                finalTemp.delete()
                LogUtils.e(TAG, "No .tflite found in zip")
                return false
            }

            if (modelFile.exists()) modelFile.delete()
            if (!finalTemp.renameTo(modelFile)) {
                LogUtils.e(TAG, "Failed to rename temp model file")
                return false
            }
            LogUtils.i(TAG, "Model ready at ${modelFile.absolutePath}")
            return true
        } catch (e: Exception) {
            LogUtils.e(TAG, "Failed to download model", e)
            return false
        } finally {
            if (zipTemp.exists()) zipTemp.delete()
        }
    }

    private fun getOrCreateInterpreter(): Interpreter? {
        interpreter?.let { return it }
        if (!modelFile.exists()) {
            LogUtils.w(TAG, "Model file not found: ${modelFile.absolutePath}")
            return null
        }
        return try {
            val mapped = FileInputStream(modelFile).use { fis ->
                fis.channel.map(FileChannel.MapMode.READ_ONLY, 0, modelFile.length())
            }
            interpreter = Interpreter(mapped).also {
                LogUtils.i(
                    TAG,
                    "Interpreter created, input=${it.getInputTensor(0).shape().contentToString()}"
                )
            }
            interpreter
        } catch (e: Exception) {
            LogUtils.e(TAG, "Failed to create interpreter", e)
            null
        }
    }

    // Cache version: bump after preprocessing/layout changes to discard stale (possibly invalid) depth maps
    fun keyOf(contentUri: String): String =
        Integer.toHexString("$CACHE_VERSION|$contentUri".hashCode())

    private fun cacheFile(key: String): File = File(depthDir, "$key.png")

    fun getCached(contentUri: String): File? {
        val file = cacheFile(keyOf(contentUri))
        return if (file.exists()) file else null
    }

    fun shouldGenerate(isParallaxEnabled: Boolean, isLive: Boolean, isImage: Boolean): Boolean {
        return isParallaxEnabled && isLive && isImage && isModelAvailable()
    }

    /**
     * Generates a depth map for the wallpaper. Synchronous; caller must run this on an IO thread.
     * @return the generated cache file, or null on failure
     */
    fun generate(contentUri: String): File? {
        val interp = getOrCreateInterpreter() ?: return null
        val uri = try {
            Uri.parse(contentUri)
        } catch (e: Exception) {
            LogUtils.e(TAG, "Invalid uri", e)
            return null
        }

        // ImageDecoder requires API 28+; bitmapFromContentUri already branches by SDK version (BitmapFactory on older versions)
        val sourceBitmap = bitmapFromContentUri(uri, context)
        if (sourceBitmap == null) {
            LogUtils.e(TAG, "Failed to decode bitmap: $contentUri")
            return null
        }

        val outW = sourceBitmap.width
        val outH = sourceBitmap.height

        return try {
            val inputShape = interp.getInputTensor(0).shape()
            val inputBuffer = preprocess(inputShape, sourceBitmap)

            val outputTensor = interp.getOutputTensor(0)
            val outShape = outputTensor.shape()
            val (modelH, modelW) = resolveOutputHw(outShape)
            val outSize = modelH * modelW
            LogUtils.i(
                TAG,
                "Output shape=${outShape.contentToString()} -> H=$modelH W=$modelW dtype=${outputTensor.dataType()}"
            )
            val outputBuffer = ByteBuffer.allocateDirect(outSize * 4).order(ByteOrder.nativeOrder())

            interp.run(inputBuffer, outputBuffer)
            outputBuffer.rewind()
            val depth = FloatArray(outSize) { outputBuffer.float }

            val depthBitmap = postprocess(depth, modelW, modelH, outW, outH)

            val key = keyOf(contentUri)
            val finalFile = cacheFile(key)
            val tempFile = File(depthDir, "$key.tmp")
            tempFile.outputStream().use { out ->
                depthBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            if (finalFile.exists()) finalFile.delete()
            tempFile.renameTo(finalFile)
            depthBitmap.recycle()

            trimCache()
            LogUtils.i(TAG, "Depth map generated: $contentUri -> ${finalFile.name}")
            finalFile
        } catch (e: Exception) {
            LogUtils.e(TAG, "Failed to generate depth map", e)
            null
        } finally {
            sourceBitmap.recycle()
        }
    }

    /** Preprocess: resize + normalize, written into a direct ByteBuffer (auto-adapts to NHWC / NCHW) */
    private fun preprocess(inputShape: IntArray, bitmap: Bitmap): ByteBuffer {
        val isNhwc = inputShape.size == 4 && inputShape[3] == 3
        val h: Int
        val w: Int
        if (isNhwc) {
            h = inputShape[1]
            w = inputShape[2]
        } else if (inputShape.size == 4 && inputShape[1] == 3) {
            h = inputShape[2]
            w = inputShape[3]
        } else {
            h = inputShape[1]
            w = inputShape[2]
        }
        LogUtils.i(TAG, "Input shape=${inputShape.contentToString()} nhwc=$isNhwc h=$h w=$w")
        val buffer = ByteBuffer.allocateDirect(1 * w * h * 3 * 4).order(ByteOrder.nativeOrder())

        val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (isNhwc || inputShape.size != 4) {
            for (i in 0 until w * h) {
                val c = pixels[i]
                buffer.putFloat(Color.red(c) / 255f)
                buffer.putFloat(Color.green(c) / 255f)
                buffer.putFloat(Color.blue(c) / 255f)
            }
        } else {
            // NCHW: write channel by channel (planar)
            for (ch in 0 until 3) {
                for (i in 0 until w * h) {
                    val c = pixels[i]
                    val value = when (ch) {
                        0 -> Color.red(c)
                        1 -> Color.green(c)
                        else -> Color.blue(c)
                    } / 255f
                    buffer.putFloat(value)
                }
            }
        }
        scaled.recycle()
        buffer.rewind()
        return buffer
    }

    /** Parses (H, W) from the output shape; supports [1,H,W], [1,H,W,1] and [1,1,H,W] */
    private fun resolveOutputHw(shape: IntArray): Pair<Int, Int> {
        return when {
            shape.size == 3 -> shape[1] to shape[2]
            shape.size == 4 && shape[3] == 1 -> shape[1] to shape[2]
            shape.size == 4 && shape[1] == 1 -> shape[2] to shape[3]
            else -> shape[1] to shape[2]
        }
    }

    /** Postprocess: min-max normalization + smoothing + upscale to the original image size */
    private fun postprocess(
        depth: FloatArray,
        modelW: Int,
        modelH: Int,
        outW: Int,
        outH: Int
    ): Bitmap {
        var minV = Float.MAX_VALUE
        var maxV = -Float.MAX_VALUE
        for (v in depth) {
            if (v < minV) minV = v
            if (v > maxV) maxV = v
        }
        val range = maxV - minV
        var sum = 0.0
        var sumSq = 0.0
        for (v in depth) {
            sum += v
            sumSq += v.toDouble() * v
        }
        val mean = (sum / depth.size).toFloat()
        val variance = sumSq / depth.size - mean.toDouble() * mean
        val std = kotlin.math.sqrt(kotlin.math.max(variance, 0.0)).toFloat()
        LogUtils.i(
            TAG,
            "Depth range: min=$minV max=$maxV range=$range mean=$mean std=$std"
        )

        val pixels = IntArray(modelW * modelH)
        if (range > 1e-6f) {
            for (i in depth.indices) {
                // Shader convention: bright = near. The QAI TFLite output is inverted
                // (far = high value), so the polarity is flipped here to make subjects/faces near.
                val normalized = (depth[i] - minV) / range
                val near = 1f - normalized
                val v = (near * 255f).toInt().coerceIn(0, 255)
                pixels[i] = (0xFF000000.toInt()) or (v shl 16) or (v shl 8) or v
            }
        } else {
            pixels.fill((0xFF000000.toInt()) or (128 shl 16) or (128 shl 8) or 128)
        }

        val small = Bitmap.createBitmap(modelW, modelH, Bitmap.Config.ARGB_8888)
        small.setPixels(pixels, 0, modelW, 0, 0, modelW, modelH)
        // Repeated smoothing: depth noise / edge jumps are the main cause of parallax warping;
        // iterative smoothing keeps the displacement field continuous
        var smoothed = small
        repeat(SMOOTH_ITERATIONS) {
            val next = smooth3x3(smoothed)
            if (smoothed !== small) smoothed.recycle()
            smoothed = next
        }
        val result = Bitmap.createScaledBitmap(smoothed, outW, outH, true)
        smoothed.recycle()
        return result
    }

    /** 3x3 max filter: dilates the foreground, keeps surfaces continuous and prevents ray marching from tunneling through */
    private fun smooth3x3(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        val temp = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var maxV = 0
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= h) continue
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx < 0 || nx >= w) continue
                        val v = pixels[ny * w + nx] and 0xFF
                        if (v > maxV) maxV = v
                    }
                }
                temp[y * w + x] = maxV
            }
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val outPixels = IntArray(w * h) { i ->
            val v = temp[i]
            (0xFF000000.toInt()) or (v shl 16) or (v shl 8) or v
        }
        out.setPixels(outPixels, 0, w, 0, 0, w, h)
        return out
    }

    /** Keeps only the most recent ACTIVE_CACHE_SIZE depth maps */
    private fun trimCache() {
        val files = depthDir.listFiles { f -> f.extension == "png" }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        for (f in files.drop(ACTIVE_CACHE_SIZE)) {
            if (f.delete()) LogUtils.d(TAG, "Trimmed old depth cache: ${f.name}")
        }
    }

    fun clearCache() {
        depthDir.listFiles()?.forEach { it.delete() }
    }

    fun release() {
        interpreter?.close()
        interpreter = null
    }
}
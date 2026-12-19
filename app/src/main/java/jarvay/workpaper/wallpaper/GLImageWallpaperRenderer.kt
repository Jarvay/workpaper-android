package jarvay.workpaper.wallpaper

import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class GLImageWallpaperRenderer : GLSurfaceView.Renderer, GLWallpaperRenderer() {
    private val textureHandles = IntArray(2)
    private val depthTextureHandles = IntArray(2)
    private var currentTextureIndex = 0
    private var transitionAlpha = 0f
    private var shouldSwapAfterTransition = false

    private var parallaxEnabled = false
    private var parallaxOffsetX = 0f
    private var parallaxOffsetY = 0f

    // Ray-marched parallax camera tuning
    // spread ~1 keeps rays parallel, so layers translate rigidly instead of stretching;
    // higher relief + strength make the viewpoint change clearly visible
    private var parallaxStrength = 0.90f
    private var parallaxHeight = 0.45f
    private var parallaxSteady = 0.05f
    private var parallaxIsometric = 0.95f

    private val vertices = floatArrayOf(
        -1.0f, 1.0f, 0.0f, 0.0f, 0.0f,
        -1.0f, -1.0f, 0.0f, 0.0f, 1.0f,
        1.0f, -1.0f, 0.0f, 1.0f, 1.0f,
        1.0f, 1.0f, 0.0f, 1.0f, 0.0f,
    )

    private val vertexBuffer = ByteBuffer
        .allocateDirect(vertices.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(vertices)
            position(0)
        }

    private val pendingBitmaps = arrayOfNulls<Bitmap?>(2)
    private val textureUploaded = booleanArrayOf(false, false)
    private val pendingDepthBitmaps = arrayOfNulls<Bitmap?>(2)
    private val depthTextureUploaded = booleanArrayOf(false, false)

    private var textureWidthRatio = 1.0f
    private var currentOffset = 0f
    private var screenWidth = 0
    private var screenHeight = 0

    override fun onSurfaceCreated(p0: GL10?, p1: EGLConfig?) {
        GLES20.glClearColor(0.0f, 0.0f, 0.0f, 1.0f)
        initProgram()
        GLES20.glGenTextures(2, textureHandles, 0)
        GLES20.glGenTextures(2, depthTextureHandles, 0)

        for (i in 0 until 2) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureHandles[i])
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MIN_FILTER,
                GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MAG_FILTER,
                GLES20.GL_LINEAR
            )
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTextureHandles[i])
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MIN_FILTER,
                GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_MAG_FILTER,
                GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_WRAP_S,
                GLES20.GL_CLAMP_TO_EDGE
            )
            GLES20.glTexParameteri(
                GLES20.GL_TEXTURE_2D,
                GLES20.GL_TEXTURE_WRAP_T,
                GLES20.GL_CLAMP_TO_EDGE
            )
        }
    }

    override fun onSurfaceChanged(gl10: GL10?, width: Int, height: Int) {
        screenWidth = width
        screenHeight = height
        GLES20.glViewport(0, 0, width, height)
        updateTextureCoordinates()
    }

    override fun onDrawFrame(p0: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        for (i in 0 until 2) {
            if (pendingBitmaps[i] != null && !textureUploaded[i]) {
                uploadTexture(i, pendingBitmaps[i]!!)
                pendingBitmaps[i] = null
                textureUploaded[i] = true
            }
            if (pendingDepthBitmaps[i] != null && !depthTextureUploaded[i]) {
                uploadDepthTexture(i, pendingDepthBitmaps[i]!!)
                pendingDepthBitmaps[i] = null
                depthTextureUploaded[i] = true
            }
        }

        GLES20.glUseProgram(program)

        vertexBuffer.position(0)
        GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, 20, vertexBuffer)
        GLES20.glEnableVertexAttribArray(0)

        vertexBuffer.position(3)
        GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 20, vertexBuffer)
        GLES20.glEnableVertexAttribArray(1)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureHandles[currentTextureIndex])
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "texture1"), 0)

        if (transitionAlpha > 0f) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(
                GLES20.GL_TEXTURE_2D,
                textureHandles[(currentTextureIndex + 1) % 2]
            )
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "texture2"), 1)
        }

        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTextureHandles[currentTextureIndex])
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "depthTexture1"), 2)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
        GLES20.glBindTexture(
            GLES20.GL_TEXTURE_2D,
            depthTextureHandles[(currentTextureIndex + 1) % 2]
        )
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "depthTexture2"), 3)

        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "alpha"), transitionAlpha)
        val hasDepth1 = parallaxEnabled && depthTextureUploaded[currentTextureIndex]
        val hasDepth2 = parallaxEnabled && depthTextureUploaded[(currentTextureIndex + 1) % 2]
        GLES20.glUniform1f(
            GLES20.glGetUniformLocation(program, "u_parallax1"),
            if (hasDepth1) 1f else 0f
        )
        GLES20.glUniform1f(
            GLES20.glGetUniformLocation(program, "u_parallax2"),
            if (hasDepth2) 1f else 0f
        )
        // Aspect correction: one gluv unit spans W/2 pixels horizontally but H/2
        // vertically, so equal gluv offsets move the camera unevenly in screen space.
        // Scale y by W/H so both axes produce the same physical (pixel) displacement,
        // matching a rigid camera translation (cf. GPU Gems 3 POM perspective handling)
        val aspect = if (screenHeight > 0) screenWidth.toFloat() / screenHeight.toFloat() else 1f
        GLES20.glUniform2f(
            GLES20.glGetUniformLocation(program, "u_offset"),
            parallaxOffsetX * parallaxStrength,
            parallaxOffsetY * parallaxStrength * aspect
        )
        GLES20.glUniform1f(
            GLES20.glGetUniformLocation(program, "u_relief"),
            parallaxHeight
        )
        GLES20.glUniform1f(
            GLES20.glGetUniformLocation(program, "u_pin"),
            parallaxSteady
        )
        GLES20.glUniform1f(
            GLES20.glGetUniformLocation(program, "u_spread"),
            parallaxIsometric
        )

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_FAN, 0, 4)

        GLES20.glDisableVertexAttribArray(0)
        GLES20.glDisableVertexAttribArray(1)

        if (transitionAlpha >= 1f && shouldSwapAfterTransition) {
            swapTextures()
            transitionAlpha = 0f
            shouldSwapAfterTransition = false
        }
    }

    fun setBitmap(bitmap: Bitmap, isNext: Boolean = false) {
        val textureIndex = if (isNext) (currentTextureIndex + 1) % 2 else currentTextureIndex

        pendingBitmaps[textureIndex]?.recycle()
        pendingBitmaps[textureIndex] = bitmap
        textureUploaded[textureIndex] = false

        val scaleX = 1.0f
        val scaleY = 1.0f
        val verticesData = floatArrayOf(
            -scaleX, scaleY, 0.0f, 0.0f, 0.0f,
            -scaleX, -scaleY, 0.0f, 0.0f, 1.0f,
            scaleX, -scaleY, 0.0f, 1.0f, 1.0f,
            scaleX, scaleY, 0.0f, 1.0f, 0.0f,
        )
        vertexBuffer.clear()
        vertexBuffer.put(verticesData).position(0)

        val ratio = bitmap.width.toFloat() / screenWidth
        setTextureRatio(ratio)
    }

    fun setDepthBitmap(bitmap: Bitmap, isNext: Boolean = false) {
        val textureIndex = if (isNext) (currentTextureIndex + 1) % 2 else currentTextureIndex
        pendingDepthBitmaps[textureIndex]?.recycle()
        pendingDepthBitmaps[textureIndex] = bitmap
        depthTextureUploaded[textureIndex] = false
    }

    fun setParallaxEnabled(enabled: Boolean) {
        if (!enabled) {
            // Reset to the neutral view when parallax is disabled, so the frame does not stay at the last tilt position
            parallaxOffsetX = 0f
            parallaxOffsetY = 0f
        }
        parallaxEnabled = enabled
    }

    /** Gyroscope-driven view offset, roughly in the range [-1, 1] */
    fun setParallaxOffset(x: Float, y: Float) {
        parallaxOffsetX = x.coerceIn(-1f, 1f)
        parallaxOffsetY = y.coerceIn(-1f, 1f)
    }

    fun setParallaxStrength(strength: Float) {
        parallaxStrength = strength.coerceIn(0f, 1.5f)
    }

    fun setTextureRatio(widthRatio: Float) {
        textureWidthRatio = widthRatio
        updateTextureCoordinates()
    }

    fun updateOffset(offset: Float) {
        currentOffset = offset
        updateTextureCoordinates()
    }

    private fun updateTextureCoordinates() {
        val left: Float
        val right: Float

        if (textureWidthRatio > 1.0f) {
            val scrollableWidth = textureWidthRatio - 1.0f
            left = currentOffset * scrollableWidth / textureWidthRatio
            right = left + 1.0f / textureWidthRatio
        } else {
            left = 0f
            right = 1f
        }

        vertices[3] = left
        vertices[4] = 0f

        vertices[8] = left
        vertices[9] = 1f

        vertices[13] = right
        vertices[14] = 1f

        vertices[18] = right
        vertices[19] = 0f

        vertexBuffer.clear()
        vertexBuffer.put(vertices).position(0)
    }

    private fun uploadTexture(index: Int, bitmap: Bitmap) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureHandles[index])
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
    }

    private fun uploadDepthTexture(index: Int, bitmap: Bitmap) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTextureHandles[index])
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
    }


    fun startTransition() {
        transitionAlpha = 0f
        shouldSwapAfterTransition = true
    }

    fun updateTransitionAlpha(alpha: Float) {
        transitionAlpha = alpha.coerceIn(0f, 1f)
    }

    fun onDestroy() {
        for (i in 0 until 2) {
            pendingBitmaps[i]?.recycle()
            pendingBitmaps[i] = null
            pendingDepthBitmaps[i]?.recycle()
            pendingDepthBitmaps[i] = null
        }
        GLES20.glDeleteTextures(2, textureHandles, 0)
        GLES20.glDeleteTextures(2, depthTextureHandles, 0)
    }

    private fun swapTextures() {
        currentTextureIndex = (currentTextureIndex + 1) % 2
    }

    override fun getFragmentShaderCode(): String {
        return FRAGMENT_SHADER_CODE
    }

    override fun getVertexShaderCode(): String {
        return VERTEX_SHADER_CODE
    }

    companion object {
        private const val VERTEX_SHADER_CODE: String =
            "attribute vec4 vPosition;" +
                    "attribute vec2 vTexCoord;" +
                    "varying vec2 outTexCoord;" +
                    "void main() {" +
                    "  gl_Position = vPosition;" +
                    "  outTexCoord = vTexCoord;" +
                    "}"

        private const val FRAGMENT_SHADER_CODE: String =
            "#ifdef GL_FRAGMENT_PRECISION_HIGH\n" +
                    "precision highp float;\n" +
                    "#else\n" +
                    "precision mediump float;\n" +
                    "#endif\n" +
                    "uniform sampler2D texture1;" +
                    "uniform sampler2D texture2;" +
                    "uniform sampler2D depthTexture1;" +
                    "uniform sampler2D depthTexture2;" +
                    "uniform float alpha;" +
                    "uniform float u_parallax1;" +
                    "uniform float u_parallax2;" +
                    "uniform vec2 u_offset;" +
                    "uniform float u_relief;" +
                    "uniform float u_pin;" +
                    "uniform float u_spread;" +
                    "varying vec2 outTexCoord;" +
                    "const int SCAN_STEPS = 40;" +
                    "const int SOLVE_STEPS = 8;" +
                    // Fold a coordinate back into [0,1] by reflecting at the borders, so
                    // lookups that leave the frame stay plausible instead of smearing
                    "float wrapUnit(float v) {" +
                    "  float m = mod(v, 2.0);" +
                    "  return m > 1.0 ? 2.0 - m : m;" +
                    "}" +
                    // gluv[-1,1] -> stuv[0,1], with the border reflection above
                    "vec4 fetchImage(sampler2D tex, vec2 gluv) {" +
                    "  vec2 st = vec2(wrapUnit((gluv.x + 1.0) * 0.5), wrapUnit((gluv.y + 1.0) * 0.5));" +
                    "  return texture2D(tex, st);" +
                    "}" +
                    // Height-field ray cast, the standard way of resolving parallax against a
                    // depth map: each pixel walks along its own ray and stops where the sampled
                    // relief rises above the ray, then the crossing is solved between the last
                    // two samples. What makes the result layered instead of a plain pan is that
                    // the ray entry points fan out (u_spread) and the shift is damped so that
                    // one chosen depth stays fixed (u_pin).
                    "vec2 resolveSurface(vec2 gluv, vec2 shift, sampler2D depthTex) {" +
                    // Damping: a linear ramp through the pinned depth, i.e. no motion there,
                    // the most motion at the nearest layer and a slight counter-motion behind it
                    "  float pinSlope = (u_pin * u_relief) / (1.0 - u_pin * u_relief);" +
                    "  vec2 entry = shift + u_spread * gluv;" +
                    "  vec2 exitPt = gluv - shift * pinSlope;" +
                    // Relief can never reach the ray before this depth, so the scan starts here
                    "  float firstT = 1.0 - u_relief;" +
                    "  float prevT = firstT;" +
                    "  float currT = 1.0;" +
                    "  float prevRes = 1.0;" +
                    "  float currRes = 0.0;" +
                    "  for (int i = 1; i <= SCAN_STEPS; i++) {" +
                    "    float t = firstT + (1.0 - firstT) * (float(i) / float(SCAN_STEPS));" +
                    "    vec2 p = mix(entry, exitPt, t);" +
                    // Positive means the ray is still above the relief at this point
                    "    float res = (1.0 - t) - u_relief * fetchImage(depthTex, p).r;" +
                    "    if (res < 0.0) {" +
                    "      currT = t;" +
                    "      currRes = res;" +
                    "      break;" +
                    "    }" +
                    "    prevT = t;" +
                    "    prevRes = res;" +
                    "  }" +
                    // Solve the crossing by interpolating on the residual ratio instead of
                    // halving the bracket. The halving of the stale side's residual keeps a
                    // one-sided bracket from stalling, so it still lands on the surface
                    "  float lo = prevT;" +
                    "  float hi = currT;" +
                    "  float resLo = prevRes;" +
                    "  float resHi = currRes;" +
                    "  for (int i = 0; i < SOLVE_STEPS; i++) {" +
                    "    float span = resLo - resHi;" +
                    "    float t = lo + (hi - lo) * (span > 1e-5 ? resLo / span : 0.5);" +
                    "    vec2 p = mix(entry, exitPt, t);" +
                    "    float res = (1.0 - t) - u_relief * fetchImage(depthTex, p).r;" +
                    "    if (res < 0.0) {" +
                    "      hi = t;" +
                    "      resHi = res;" +
                    "      resLo = resLo * 0.5;" +
                    "    } else {" +
                    "      lo = t;" +
                    "      resLo = res;" +
                    "      resHi = resHi * 0.5;" +
                    "    }" +
                    "  }" +
                    "  return mix(entry, exitPt, lo);" +
                    "}" +
                    "vec4 parallaxSample(sampler2D tex, sampler2D depthTex, vec2 st) {" +
                    "  vec2 gluv = st*2.0 - 1.0;" +
                    "  vec2 hit = resolveSurface(gluv, u_offset, depthTex);" +
                    "  return fetchImage(tex, hit);" +
                    "}" +
                    "void main() {" +
                    "  vec4 color1;" +
                    "  if (u_parallax1 > 0.5) {" +
                    "    color1 = parallaxSample(texture1, depthTexture1, outTexCoord);" +
                    "  } else {" +
                    "    color1 = texture2D(texture1, outTexCoord);" +
                    "  }" +
                    "  vec4 color2 = color1;" +
                    "  if (alpha > 0.0) {" +
                    "    if (u_parallax2 > 0.5) {" +
                    "      color2 = parallaxSample(texture2, depthTexture2, outTexCoord);" +
                    "    } else {" +
                    "      color2 = texture2D(texture2, outTexCoord);" +
                    "    }" +
                    "  }" +
                    "  gl_FragColor = mix(color1, color2, alpha);" +
                    "}"
    }
}
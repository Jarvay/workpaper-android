package jarvay.workpaper.wallpaper

import android.opengl.GLES20
import com.blankj.utilcode.util.LogUtils

abstract class GLWallpaperRenderer {
    protected var program = 0

    protected abstract fun getFragmentShaderCode(): String
    protected abstract fun getVertexShaderCode(): String

    protected fun initProgram() {
        val vertexShader = loadShader(GLES20.GL_VERTEX_SHADER, getVertexShaderCode())
        val fragmentShader = loadShader(GLES20.GL_FRAGMENT_SHADER, getFragmentShaderCode())

        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertexShader)
        GLES20.glAttachShader(program, fragmentShader)
        GLES20.glLinkProgram(program)

        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == GLES20.GL_FALSE) {
            LogUtils.e("GLWallpaperRenderer", "Program link failed: ${GLES20.glGetProgramInfoLog(program)}")
        }
    }

    private fun loadShader(type: Int, shaderCode: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, shaderCode)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == GLES20.GL_FALSE) {
            val kind = if (type == GLES20.GL_VERTEX_SHADER) "vertex" else "fragment"
            LogUtils.e("GLWallpaperRenderer", "$kind shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}")
        }
        return shader
    }
}
package jarvay.workpaper.wallpaper

import android.opengl.GLES20

abstract class GLWallpaperRenderer {
    protected var program = 0

    protected abstract fun getFragmentShaderCode(): String
    protected abstract fun getVertexShaderCode(): String

    protected fun initProgram() {
        val vertexShader = loadShader(GLES20.GL_VERTEX_SHADER, getVertexShaderCode())
        val fragmentShader = loadShader(GLES20.GL_FRAGMENT_SHADER, getFragmentShaderCode())
        try {
            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vertexShader)
            GLES20.glAttachShader(program, fragmentShader)
            GLES20.glLinkProgram(program)
            val status = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
            if (status[0] != GLES20.GL_TRUE) {
                val log = GLES20.glGetProgramInfoLog(program)
                deleteProgram()
                throw RuntimeException("Failed to link GL program: $log")
            }
        } finally {
            GLES20.glDeleteShader(vertexShader)
            GLES20.glDeleteShader(fragmentShader)
        }
    }

    private fun loadShader(type: Int, shaderCode: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, shaderCode)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw RuntimeException("Failed to compile GL shader: $log")
        }
        return shader
    }

    fun deleteProgram() {
        if (program != 0) {
            GLES20.glDeleteProgram(program)
            program = 0
        }
    }
}
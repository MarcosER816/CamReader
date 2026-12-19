package com.motionscout.motion.gpu

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES31
import java.nio.ByteBuffer

/**
 * [Gl] on the phone: an OpenGL ES 3.1 context on a 1×1 pbuffer (compute only, nothing is drawn). Create it on the
 * thread that will use it ([GlThread]). Throws if the device has no ES 3.1 context.
 */
class AndroidGl : Gl {
    private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val surface: EGLSurface
    private val context: EGLContext

    init {
        check(display != EGL14.EGL_NO_DISPLAY) { "eglGetDisplay failed" }
        val ver = IntArray(2)
        check(EGL14.eglInitialize(display, ver, 0, ver, 1)) { "eglInitialize failed: 0x%x".format(EGL14.eglGetError()) }
        val attribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, n, 0) && n[0] > 0) { "no ES 3 EGL config" }
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed: 0x%x".format(EGL14.eglGetError()) }
        surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(surface != EGL14.EGL_NO_SURFACE) { "eglCreatePbufferSurface failed: 0x%x".format(EGL14.eglGetError()) }
        check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "eglMakeCurrent failed: 0x%x".format(EGL14.eglGetError()) }
        val major = IntArray(1); val minor = IntArray(1)
        GLES31.glGetIntegerv(GLES31.GL_MAJOR_VERSION, major, 0); GLES31.glGetIntegerv(GLES31.GL_MINOR_VERSION, minor, 0)
        check(major[0] > 3 || (major[0] == 3 && minor[0] >= 1)) { "OpenGL ES ${major[0]}.${minor[0]} < 3.1" }
    }

    override fun computeProgram(source: String): Int {
        val sh = GLES31.glCreateShader(GLES31.GL_COMPUTE_SHADER)
        GLES31.glShaderSource(sh, source); GLES31.glCompileShader(sh)
        val ok = IntArray(1); GLES31.glGetShaderiv(sh, GLES31.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) { val log = GLES31.glGetShaderInfoLog(sh); GLES31.glDeleteShader(sh); throw IllegalStateException("compute shader: $log") }
        val p = GLES31.glCreateProgram()
        GLES31.glAttachShader(p, sh); GLES31.glLinkProgram(p); GLES31.glDeleteShader(sh)
        GLES31.glGetProgramiv(p, GLES31.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) { val log = GLES31.glGetProgramInfoLog(p); GLES31.glDeleteProgram(p); throw IllegalStateException("link: $log") }
        return p
    }

    override fun useProgram(program: Int) = GLES31.glUseProgram(program)
    override fun uniformLocation(program: Int, name: String) = GLES31.glGetUniformLocation(program, name)
    override fun uniform1i(location: Int, v: Int) = GLES31.glUniform1i(location, v)
    override fun uniform1iv(location: Int, v: IntArray) = GLES31.glUniform1iv(location, v.size, v, 0)
    override fun uniform1fv(location: Int, v: FloatArray) = GLES31.glUniform1fv(location, v.size, v, 0)

    override fun storageBuffer(bytes: Int): Int {
        val b = IntArray(1); GLES31.glGenBuffers(1, b, 0)
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, b[0])
        GLES31.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, bytes, null, GLES31.GL_DYNAMIC_COPY)
        checkError("storageBuffer($bytes)")
        return b[0]
    }

    override fun upload(buffer: Int, offsetBytes: Int, data: ByteBuffer) {
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, buffer)
        GLES31.glBufferSubData(GLES31.GL_SHADER_STORAGE_BUFFER, offsetBytes, data.remaining(), data)
    }

    override fun bindStorage(index: Int, buffer: Int) = GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, index, buffer)
    override fun dispatch(x: Int, y: Int, z: Int) = GLES31.glDispatchCompute(x, y, z)
    override fun barrierStorage() = GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
    override fun barrierForRead() = GLES31.glMemoryBarrier(GLES31.GL_BUFFER_UPDATE_BARRIER_BIT)

    override fun read(buffer: Int, offsetBytes: Int, into: ByteBuffer) {
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, buffer)
        val n = into.remaining()
        val mapped = GLES31.glMapBufferRange(GLES31.GL_SHADER_STORAGE_BUFFER, offsetBytes, n, GLES31.GL_MAP_READ_BIT) as ByteBuffer?
            ?: error("glMapBufferRange failed: 0x%x".format(GLES31.glGetError()))
        into.put(mapped.order(into.order())); into.flip()
        GLES31.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER)
    }

    override fun textureArrayR8ui(width: Int, height: Int, layers: Int): Int {
        val t = IntArray(1); GLES31.glGenTextures(1, t, 0)
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D_ARRAY, t[0])
        GLES31.glTexStorage3D(GLES31.GL_TEXTURE_2D_ARRAY, 1, GLES31.GL_R8UI, width, height, layers)
        for ((p, v) in listOf(GLES31.GL_TEXTURE_MIN_FILTER to GLES31.GL_NEAREST, GLES31.GL_TEXTURE_MAG_FILTER to GLES31.GL_NEAREST,
            GLES31.GL_TEXTURE_WRAP_S to GLES31.GL_CLAMP_TO_EDGE, GLES31.GL_TEXTURE_WRAP_T to GLES31.GL_CLAMP_TO_EDGE)) GLES31.glTexParameteri(GLES31.GL_TEXTURE_2D_ARRAY, p, v)
        checkError("textureArrayR8ui(${width}x$height x $layers)")
        return t[0]
    }

    override fun copyBufferToLayer(texture: Int, buffer: Int, offsetBytes: Int, width: Int, height: Int, layer: Int) {
        GLES31.glBindBuffer(GLES31.GL_PIXEL_UNPACK_BUFFER, buffer)
        GLES31.glPixelStorei(GLES31.GL_UNPACK_ALIGNMENT, 4)
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D_ARRAY, texture)
        GLES31.glTexSubImage3D(GLES31.GL_TEXTURE_2D_ARRAY, 0, 0, 0, layer, width, height, 1, GLES31.GL_RED_INTEGER, GLES31.GL_UNSIGNED_BYTE, offsetBytes)
        GLES31.glBindBuffer(GLES31.GL_PIXEL_UNPACK_BUFFER, 0)
    }

    override fun bindTextureArray(unit: Int, texture: Int) { GLES31.glActiveTexture(GLES31.GL_TEXTURE0 + unit); GLES31.glBindTexture(GLES31.GL_TEXTURE_2D_ARRAY, texture) }
    override fun barrierForCopy() = GLES31.glMemoryBarrier(GLES31.GL_PIXEL_BUFFER_BARRIER_BIT)
    override fun deleteTexture(texture: Int) = GLES31.glDeleteTextures(1, intArrayOf(texture), 0)
    override fun finish() = GLES31.glFinish()
    override fun deleteBuffer(buffer: Int) = GLES31.glDeleteBuffers(1, intArrayOf(buffer), 0)
    override fun deleteProgram(program: Int) = GLES31.glDeleteProgram(program)

    override fun limits(): GlLimits {
        fun i(p: Int) = IntArray(1).also { GLES31.glGetIntegerv(p, it, 0) }[0]
        return GlLimits(i(GLES31.GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS), i(GLES31.GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS),
            i(GLES31.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS), i(GLES31.GL_MAX_COMPUTE_SHARED_MEMORY_SIZE))
    }

    override fun describe(): String = "${GLES31.glGetString(GLES31.GL_RENDERER)} | ${GLES31.glGetString(GLES31.GL_VERSION)}"

    override fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, surface); EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }

    private fun checkError(what: String) { val e = GLES31.glGetError(); check(e == GLES31.GL_NO_ERROR) { "$what: GL error 0x%x".format(e) } }
}

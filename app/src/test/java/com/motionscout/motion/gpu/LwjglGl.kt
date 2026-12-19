package com.motionscout.motion.gpu

import org.lwjgl.egl.EGL
import org.lwjgl.egl.EGL10
import org.lwjgl.egl.EGL14
import org.lwjgl.egl.EGL15
import org.lwjgl.opengles.GLES
import org.lwjgl.opengles.GLES20
import org.lwjgl.opengles.GLES30
import org.lwjgl.opengles.GLES31
import org.lwjgl.system.MemoryStack
import java.nio.ByteBuffer

/**
 * [Gl] for the JVM tests: an OpenGL ES 3.1 context from Mesa (software rasteriser llvmpipe) on the surfaceless EGL
 * platform, through LWJGL. Same shaders as on the phone; only the driver differs (D-037).
 */
class LwjglGl : Gl {
    private val display: Long
    private val context: Long

    init {
        EGL.getCapabilities() // loads libEGL and its client functions (needed before eglGetPlatformDisplay)
        // Mesa's surfaceless platform: no X or Wayland needed (CI runners have none).
        // LWJGL's eglGetPlatformDisplay rejects native_display 0, which the surfaceless platform requires: call it directly.
        display = MemoryStack.stackPush().use { st ->
            org.lwjgl.system.JNI.callPPP(EGL_PLATFORM_SURFACELESS_MESA, EGL14.EGL_DEFAULT_DISPLAY, org.lwjgl.system.MemoryUtil.memAddress(st.pointers(EGL10.EGL_NONE.toLong())), EGL.getCapabilities().eglGetPlatformDisplay)
        }
        check(display != EGL10.EGL_NO_DISPLAY) { "no surfaceless EGL display" }
        MemoryStack.stackPush().use { st ->
            val maj = st.mallocInt(1); val min = st.mallocInt(1)
            check(EGL10.eglInitialize(display, maj, min)) { "eglInitialize failed: 0x%x".format(EGL10.eglGetError()) }
            EGL.createDisplayCapabilities(display, maj[0], min[0])
            check(EGL14.eglBindAPI(EGL14.EGL_OPENGL_ES_API))
            val cfgs = st.mallocPointer(1); val n = st.mallocInt(1)
            val attr = st.ints(org.lwjgl.egl.EGL12.EGL_RENDERABLE_TYPE, EGL15.EGL_OPENGL_ES3_BIT, EGL10.EGL_SURFACE_TYPE, EGL10.EGL_PBUFFER_BIT, EGL10.EGL_NONE)
            check(EGL10.eglChooseConfig(display, attr, cfgs, n) && n[0] > 0) { "no ES 3 EGL config" }
            context = EGL10.eglCreateContext(display, cfgs[0], EGL10.EGL_NO_CONTEXT,
                st.ints(EGL15.EGL_CONTEXT_MAJOR_VERSION, 3, EGL15.EGL_CONTEXT_MINOR_VERSION, 1, EGL10.EGL_NONE))
            check(context != EGL10.EGL_NO_CONTEXT) { "eglCreateContext failed: 0x%x".format(EGL10.eglGetError()) }
            check(EGL10.eglMakeCurrent(display, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_SURFACE, context)) { "eglMakeCurrent failed: 0x%x".format(EGL10.eglGetError()) }
        }
        GLES.createCapabilities()
    }

    override fun computeProgram(source: String): Int {
        val sh = GLES20.glCreateShader(GLES31.GL_COMPUTE_SHADER)
        GLES20.glShaderSource(sh, source); GLES20.glCompileShader(sh)
        if (GLES20.glGetShaderi(sh, GLES20.GL_COMPILE_STATUS) == 0) { val log = GLES20.glGetShaderInfoLog(sh); GLES20.glDeleteShader(sh); throw IllegalStateException("compute shader: $log") }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, sh); GLES20.glLinkProgram(p); GLES20.glDeleteShader(sh)
        if (GLES20.glGetProgrami(p, GLES20.GL_LINK_STATUS) == 0) { val log = GLES20.glGetProgramInfoLog(p); GLES20.glDeleteProgram(p); throw IllegalStateException("link: $log") }
        return p
    }

    override fun useProgram(program: Int) = GLES20.glUseProgram(program)
    override fun uniformLocation(program: Int, name: String) = GLES20.glGetUniformLocation(program, name)
    override fun uniform1i(location: Int, v: Int) = GLES20.glUniform1i(location, v)
    override fun uniform1iv(location: Int, v: IntArray) = GLES20.glUniform1iv(location, v)
    override fun uniform1fv(location: Int, v: FloatArray) = GLES20.glUniform1fv(location, v)

    override fun storageBuffer(bytes: Int): Int {
        val b = GLES20.glGenBuffers()
        GLES20.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, b)
        GLES20.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, bytes.toLong(), GLES30.GL_DYNAMIC_COPY)
        val e = GLES20.glGetError(); check(e == 0) { "storageBuffer($bytes): GL error 0x%x".format(e) }
        return b
    }

    override fun upload(buffer: Int, offsetBytes: Int, data: ByteBuffer) {
        GLES20.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, buffer)
        GLES20.glBufferSubData(GLES31.GL_SHADER_STORAGE_BUFFER, offsetBytes.toLong(), data)
    }

    override fun bindStorage(index: Int, buffer: Int) = GLES30.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, index, buffer)
    override fun dispatch(x: Int, y: Int, z: Int) = GLES31.glDispatchCompute(x, y, z)
    override fun barrierStorage() = GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
    override fun barrierForRead() = GLES31.glMemoryBarrier(GLES31.GL_BUFFER_UPDATE_BARRIER_BIT)

    override fun read(buffer: Int, offsetBytes: Int, into: ByteBuffer) {
        GLES20.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, buffer)
        val mapped = GLES30.glMapBufferRange(GLES31.GL_SHADER_STORAGE_BUFFER, offsetBytes.toLong(), into.remaining().toLong(), GLES30.GL_MAP_READ_BIT)
            ?: error("glMapBufferRange failed: 0x%x".format(GLES20.glGetError()))
        into.put(mapped.order(into.order())); into.flip()
        GLES30.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER)
    }

    override fun textureArrayR8ui(width: Int, height: Int, layers: Int): Int {
        val t = GLES20.glGenTextures()
        GLES20.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, t)
        GLES30.glTexStorage3D(GLES30.GL_TEXTURE_2D_ARRAY, 1, GLES30.GL_R8UI, width, height, layers)
        for ((p, v) in listOf(GLES20.GL_TEXTURE_MIN_FILTER to GLES20.GL_NEAREST, GLES20.GL_TEXTURE_MAG_FILTER to GLES20.GL_NEAREST,
            GLES20.GL_TEXTURE_WRAP_S to GLES20.GL_CLAMP_TO_EDGE, GLES20.GL_TEXTURE_WRAP_T to GLES20.GL_CLAMP_TO_EDGE)) GLES20.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, p, v)
        val e = GLES20.glGetError(); check(e == 0) { "textureArrayR8ui: GL error 0x%x".format(e) }
        return t
    }

    override fun copyBufferToLayer(texture: Int, buffer: Int, offsetBytes: Int, width: Int, height: Int, layer: Int) {
        GLES20.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, buffer)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
        GLES20.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, texture)
        GLES30.glTexSubImage3D(GLES30.GL_TEXTURE_2D_ARRAY, 0, 0, 0, layer, width, height, 1, GLES30.GL_RED_INTEGER, GLES20.GL_UNSIGNED_BYTE, offsetBytes.toLong())
        GLES20.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, 0)
    }

    override fun bindTextureArray(unit: Int, texture: Int) { GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit); GLES20.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, texture) }
    override fun barrierForCopy() = GLES31.glMemoryBarrier(GLES31.GL_PIXEL_BUFFER_BARRIER_BIT)
    override fun deleteTexture(texture: Int) = GLES20.glDeleteTextures(texture)
    override fun finish() = GLES20.glFinish()
    override fun deleteBuffer(buffer: Int) = GLES20.glDeleteBuffers(buffer)
    override fun deleteProgram(program: Int) = GLES20.glDeleteProgram(program)
    override fun limits() = GlLimits(GLES20.glGetInteger(GLES31.GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS), GLES20.glGetInteger(GLES31.GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS),
        GLES20.glGetInteger(GLES31.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS), GLES20.glGetInteger(GLES31.GL_MAX_COMPUTE_SHARED_MEMORY_SIZE))

    override fun describe(): String = "${GLES20.glGetString(GLES20.GL_RENDERER)} | ${GLES20.glGetString(GLES20.GL_VERSION)}"

    override fun release() {
        EGL10.eglMakeCurrent(display, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_CONTEXT)
        EGL10.eglDestroyContext(display, context)
        EGL10.eglTerminate(display)
    }

    companion object {
        const val EGL_PLATFORM_SURFACELESS_MESA = 0x31DD

        /** A GL thread with this context, or null (with the reason) if the machine has no usable EGL/GLES 3.1. */
        fun tryThread(name: String = "test-gpu"): Pair<GlThread?, String?> =
            try { GlThread(name) { LwjglGl() } to null } catch (e: Throwable) { null to "${e.javaClass.simpleName}: ${e.message}" }
    }
}

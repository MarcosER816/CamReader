package com.motionscout.motion.gpu

import java.nio.ByteBuffer
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The few OpenGL ES 3.1 compute calls the GPU change detector needs (D-037). Two implementations run the same shaders:
 * [AndroidGl] (android.opengl.GLES31 on the phone) and, in the JVM tests, LWJGL on Mesa's software GPU, so CI checks the
 * GPU path against the CPU path.
 *
 * Every call must be made on the thread that owns the context: use [GlThread.run].
 */
interface Gl {
    /** Compiles and links one compute shader; throws [IllegalStateException] with the driver's log on failure. */
    fun computeProgram(source: String): Int
    fun useProgram(program: Int)
    fun uniformLocation(program: Int, name: String): Int
    fun uniform1i(location: Int, v: Int)
    fun uniform1iv(location: Int, v: IntArray)
    fun uniform1fv(location: Int, v: FloatArray)
    /** A shader storage buffer of [bytes] bytes, contents undefined. */
    fun storageBuffer(bytes: Int): Int
    /** Writes [data] (position to limit) at [offsetBytes]. */
    fun upload(buffer: Int, offsetBytes: Int, data: ByteBuffer)
    fun bindStorage(index: Int, buffer: Int)
    fun dispatch(x: Int, y: Int, z: Int)
    /** Makes shader writes visible to later shaders and to [read]. */
    fun barrier()
    /** Copies [into].remaining() bytes from [offsetBytes] of the buffer into [into]. Waits for the GPU. */
    fun read(buffer: Int, offsetBytes: Int, into: ByteBuffer)
    fun deleteBuffer(buffer: Int)
    fun deleteProgram(program: Int)
    /** Renderer and version strings, for the diagnostics. */
    fun describe(): String
    /** Destroys the context. */
    fun release()
}

/** One thread that owns a GL context; [run] executes a block there and waits for it. */
class GlThread(name: String, create: () -> Gl) : AutoCloseable {
    private val exec: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, name).apply { isDaemon = true; priority = Thread.NORM_PRIORITY + 1 } }
    val gl: Gl = try { exec.submit(Callable { create() }).get() } catch (e: java.util.concurrent.ExecutionException) { exec.shutdownNow(); throw e.cause ?: e }

    fun <T> run(block: Gl.() -> T): T = try { exec.submit(Callable { gl.block() }).get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }

    override fun close() { runCatching { run { release() } }; exec.shutdownNow() }
}

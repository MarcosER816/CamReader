package com.motionscout.motion.gpu

import com.motionscout.core.ignoreFailure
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
    /** Makes shader writes to storage buffers visible to later shaders (SHADER_STORAGE_BARRIER_BIT). */
    fun barrierStorage()
    /** Makes shader writes visible to [read] (BUFFER_UPDATE_BARRIER_BIT, which covers mapping, ES 3.1 §7.11.2). */
    fun barrierForRead()
    /** Copies [into].remaining() bytes from [offsetBytes] of the buffer into [into]. Waits for the GPU. */
    fun read(buffer: Int, offsetBytes: Int, into: ByteBuffer)
    /** An immutable 2-D array texture, R8UI (one byte per texel), NEAREST, clamped to the edge. */
    fun textureArrayR8ui(width: Int, height: Int, layers: Int): Int
    /** Copies [width]×[height] bytes from [buffer] at [offsetBytes] into [layer] of [texture], on the GPU (pixel unpack). */
    fun copyBufferToLayer(texture: Int, buffer: Int, offsetBytes: Int, width: Int, height: Int, layer: Int)
    /** Binds [texture] (2-D array) to texture unit [unit]. */
    fun bindTextureArray(unit: Int, texture: Int)
    /** Makes shader writes visible to pixel unpack from a buffer (PIXEL_BUFFER_BARRIER_BIT), before [copyBufferToLayer]. */
    fun barrierForCopy()
    fun deleteTexture(texture: Int)
    /** Waits until the GPU has finished all work (only for profiling). */
    fun finish()
    fun deleteBuffer(buffer: Int)
    fun deleteProgram(program: Int)
    /** Renderer and version strings, for the diagnostics. */
    fun describe(): String
    fun limits(): GlLimits
    /** Destroys the context. */
    fun release()
}

/**
 * Compute limits of the context. ES 3.1 guarantees only 128 invocations per workgroup, 4 storage blocks per compute
 * shader, 4 storage-buffer bindings and 32 KB of shared memory (spec tables 20.45–20.47); the shaders stay inside those.
 */
@kotlinx.serialization.Serializable
data class GlLimits(val workGroupInvocations: Int, val computeStorageBlocks: Int, val storageBufferBindings: Int, val sharedMemoryBytes: Int) {
    fun meetsEs31Minimum() = workGroupInvocations >= 128 && computeStorageBlocks >= 4 && storageBufferBindings >= 4 && sharedMemoryBytes >= 32768
}

/** One thread that owns a GL context; [run] executes a block there and waits for it. */
class GlThread(name: String, create: () -> Gl) : AutoCloseable {
    private val exec: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, name).apply { isDaemon = true; priority = Thread.NORM_PRIORITY + 1 } }
    val gl: Gl = try { exec.submit(Callable { create() }).get() } catch (e: java.util.concurrent.ExecutionException) { exec.shutdownNow(); throw e.cause ?: e }

    fun <T> run(block: Gl.() -> T): T = try { exec.submit(Callable { gl.block() }).get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }

    override fun close() { ignoreFailure { run { release() } }; exec.shutdownNow() }
}

package com.motionscout.pipeline

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Fan-out of frames to subscribers, synchronously on the publishing (single analysis) thread.
 * A subscriber that throws is isolated: the error is counted and the other subscribers still run.
 * Later modules (motion, detection, tracking) subscribe here; live camera and replay both publish here.
 */
class FrameBus {
    class Subscription internal constructor(val name: String, internal val onFrame: (Frame) -> Unit) {
        @Volatile var frames: Long = 0; internal set
        @Volatile var errors: Long = 0; internal set
        @Volatile var lastError: Throwable? = null; internal set
        @Volatile var lastDurationNs: Long = 0; internal set
    }

    private val subs = CopyOnWriteArrayList<Subscription>()

    fun subscribe(name: String, onFrame: (Frame) -> Unit): Subscription =
        Subscription(name, onFrame).also { subs += it }

    fun unsubscribe(s: Subscription) { subs -= s }

    val subscriptions: List<Subscription> get() = subs.toList()

    fun publish(frame: Frame) {
        for (s in subs) {
            val t0 = System.nanoTime()
            try {
                s.onFrame(frame)
                s.frames++
            } catch (e: Throwable) {
                s.errors++
                s.lastError = e
            }
            s.lastDurationNs = System.nanoTime() - t0
        }
    }
}

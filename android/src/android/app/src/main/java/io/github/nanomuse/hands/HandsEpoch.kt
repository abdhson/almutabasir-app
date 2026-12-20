package io.github.nanomuse.hands

import java.util.concurrent.atomic.AtomicLong

/**
 * Monotonic generation for voice-driven screen work. Every accepted voice command or stop
 * bumps it; anything captured under an older value (a plan, a queued action, a pending tap
 * or a typed message) is stale and must not reach the screen.
 */
internal object HandsEpoch {
    private val epoch = AtomicLong(0L)
    fun current(): Long = epoch.get()
    fun next(): Long = epoch.incrementAndGet()
    fun isCurrent(value: Long): Boolean = epoch.get() == value
}

/** Step 1 is the first observation of every task epoch; retries keep the current number. */
internal object HandsStepNumber {
    fun reset(): Int = 0
    fun next(previous: Int): Int = if (previous <= 0) 1 else previous + 1
}

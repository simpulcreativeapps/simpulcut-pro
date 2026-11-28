package io.github.artcraftandroid.capcraft.engine

import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the app is loading or working on anything, however small: every engine command and
 * thumbnail job counts, and code can mark its own work with [track] or [begin]/[end]. The editor's
 * preview-quality chip animates its gauge while this is true.
 */
object Busy {
    private val count = AtomicInteger(0)
    private val _state = MutableStateFlow(false)
    val state: StateFlow<Boolean> = _state.asStateFlow()

    fun begin() {
        if (count.incrementAndGet() > 0) _state.value = true
    }

    fun end() {
        val left = count.decrementAndGet()
        if (left <= 0) {
            count.compareAndSet(left, 0)
            _state.value = false
        }
    }

    /** Marks [block] as work in progress. */
    inline fun <T> track(block: () -> T): T {
        begin()
        try {
            return block()
        } finally {
            end()
        }
    }

    /** A dispatcher like [inner] whose every task counts as work in progress. */
    fun counting(inner: CoroutineDispatcher): CoroutineDispatcher = Counting(inner)

    private class Counting(private val inner: CoroutineDispatcher) : CoroutineDispatcher() {
        override fun isDispatchNeeded(context: CoroutineContext): Boolean = inner.isDispatchNeeded(context)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            begin()
            try {
                inner.dispatch(context, Runnable {
                    try {
                        block.run()
                    } finally {
                        end()
                    }
                })
            } catch (error: Throwable) {
                end()
                throw error
            }
        }

        override fun toString(): String = "Busy($inner)"
    }
}

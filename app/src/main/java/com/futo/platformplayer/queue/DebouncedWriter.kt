package com.futo.platformplayer.queue

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Runs [write] at most once per [delayMs] after changes were [request]ed, on its own thread: independent of any
 * coroutine scope (an activity's or a background worker's scope ends, and whatever is launched in it after that is
 * silently dropped). [flush] writes a pending change right away, on the caller's thread.
 *
 * - Changes requested while a write is waiting are covered by that write (it writes what is current when it runs).
 * - A change requested while a write runs gets a write of its own afterwards.
 * - A failing write is reported to [onError]; later changes are written as usual.
 */
class DebouncedWriter(
    private val delayMs: Long,
    private val write: () -> Unit,
    private val onError: (Throwable) -> Unit = {},
    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "queue-writer").apply { isDaemon = true }
    }
) {
    private val lock = Object()
    private val writeLock = Object()
    private var dirty = false
    private var scheduled: ScheduledFuture<*>? = null

    /** Whether a change waits to be written. */
    val isPending: Boolean get() = synchronized(lock) { dirty }

    fun request() {
        synchronized(lock) {
            dirty = true
            if (scheduled == null)
                scheduled = executor.schedule({ writePending() }, delayMs, TimeUnit.MILLISECONDS)
        }
    }

    /** Writes a pending change now (blocking); nothing when there is none. */
    fun flush() {
        writePending()
    }

    private fun writePending() {
        synchronized(writeLock) {
            synchronized(lock) {
                scheduled?.cancel(false)
                scheduled = null
                if (!dirty)
                    return
                dirty = false
            }
            try {
                write()
            } catch (e: Throwable) {
                onError(e)
            }
        }
    }
}

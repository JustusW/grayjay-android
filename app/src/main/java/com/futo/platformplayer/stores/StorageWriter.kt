package com.futo.platformplayer.stores

import com.futo.platformplayer.logging.Logger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

//fork: store-scope
/**
 * Writes the app's stores in the background on threads of their own, for the whole life of the process.
 *
 * FragmentedStorageFile.save() used to launch its write into the coroutine scope StateApp had when the file was first
 * loaded, and ManagedStore.saveAsync into the one it had at the call. When that was a background worker's (the subfeed
 * worker, Grayjay's subscription worker: StateApp.startBackground) or an activity's that has ended since, every later
 * save in that process was silently dropped: settings, enabled sources, Watch Later's order, sync data, ...
 *
 * - [save]: a FragmentedStorageFile is written once per request burst, with what it holds when the write runs (the
 *   latest state wins); a request made while it is being written gets a write of its own afterwards. One thread, so
 *   the writes of a file never overtake each other.
 * - [launch]: other background writes (ManagedStore.saveAsync), in the order they were asked for, on a thread of their
 *   own so a long batch of them doesn't hold up the files.
 * - [flush]: writes every pending file now on the caller's thread and waits (bounded) for what is being written.
 */
object StorageWriter {
    private const val TAG = "StorageWriter"

    private val _files: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "storage-writer").apply { isDaemon = true }
    }
    private val _items: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "store-item-writer").apply { isDaemon = true }
    }
    private val _pending: MutableSet<FragmentedStorageFile> = ConcurrentHashMap.newKeySet()

    /** Files waiting to be written. */
    val pendingCount: Int get() = _pending.size

    fun save(file: FragmentedStorageFile) {
        if (_pending.add(file))
            _files.execute { write(file) }
    }

    fun launch(task: () -> Unit) {
        _items.execute {
            try {
                task()
            } catch (e: Throwable) {
                Logger.e(TAG, "Failed to save.", e)
            }
        }
    }

    private fun write(file: FragmentedStorageFile) {
        if (!_pending.remove(file))
            return
        try {
            file.saveBlocking()
        } catch (e: Throwable) {
            Logger.e(TAG, "Failed to save ${file.getUnderlyingFile()?.name}.", e)
        }
    }

    /** Writes what waits to be written now (blocking), then waits up to [timeoutMs] for writes already running. */
    fun flush(timeoutMs: Long = 1000) {
        for (file in _pending.toList())
            write(file)
        val until = System.currentTimeMillis() + timeoutMs
        for (executor in listOf(_files, _items)) {
            try {
                executor.submit { }.get((until - System.currentTimeMillis()).coerceAtLeast(1), TimeUnit.MILLISECONDS)
            } catch (e: Throwable) {
                Logger.w(TAG, "Pending writes not finished within ${timeoutMs}ms: ${e.message}")
            }
        }
    }
}

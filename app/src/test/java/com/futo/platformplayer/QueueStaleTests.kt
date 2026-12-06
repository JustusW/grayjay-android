package com.futo.platformplayer

import com.futo.platformplayer.api.media.PlatformID
import com.futo.platformplayer.api.media.models.PlatformAuthorLink
import com.futo.platformplayer.api.media.models.Thumbnail
import com.futo.platformplayer.api.media.models.Thumbnails
import com.futo.platformplayer.api.media.models.contents.ContentType
import com.futo.platformplayer.api.media.models.video.IPlatformVideo
import com.futo.platformplayer.api.media.models.video.SerializedPlatformVideo
import com.futo.platformplayer.constructs.BackgroundTaskHandler
import com.futo.platformplayer.queue.DebouncedWriter
import com.futo.platformplayer.queue.PlayQueue
import com.futo.platformplayer.queue.QueueSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 418046 kept giving back the same old queue: its saves went through FragmentedStorageFile.save(), which launches
 * into the coroutine scope current when the file was first loaded. Loaded by the subfeed background worker (or an
 * activity that has ended since), every later save was dropped. These tests pin the cause and every saving path.
 */
class QueueStaleTests {
    private fun video(n: Int) = SerializedPlatformVideo(
        ContentType.MEDIA,
        PlatformID("YouTube", "vid$n", "plugin-yt"),
        "Video $n",
        Thumbnails(arrayOf(Thumbnail("https://i.ytimg.com/vi/vid$n/hq.jpg", 1))),
        PlatformAuthorLink(PlatformID("YouTube", "ch$n"), "Channel $n", "https://www.youtube.com/channel/ch$n", null, 10),
        OffsetDateTime.of(2026, 11, 30, 12, n, 0, 0, ZoneOffset.UTC),
        "https://www.youtube.com/watch?v=vid$n",
        "https://youtu.be/vid$n",
        3600L + n,
        1000L * n
    )

    private fun url(n: Int) = video(n).url
    private val lastQueueId = "a70a3287-45dd-4227-832c-6ecde7fb1bf6"

    //region The cause
    @Test
    fun aSaveLaunchedIntoAFinishedWorkerScopeNeverRuns() = runBlocking {
        //What FragmentedStorageFile does: the handler keeps the scope current when the file was loaded
        val ran = AtomicInteger()
        lateinit var handler: BackgroundTaskHandler
        withContext(Dispatchers.IO) {
            //the subfeed worker: StateApp.startBackground hands this scope to setGlobalContext
            handler = BackgroundTaskHandler(this, { ran.incrementAndGet() })
            handler.run()
        }
        assertEquals("a save while the worker runs is written", 1, ran.get())
        //the worker is done; the app is opened in the same process and the queue changes
        handler.run()
        Thread.sleep(300)
        assertEquals("a save after the worker ended is dropped", 1, ran.get())
    }

    @Test
    fun aSaveLaunchedIntoAnEndedActivityScopeNeverRuns() {
        val activityScope = CoroutineScope(Job() + Dispatchers.IO)
        val ran = AtomicInteger()
        val handler = BackgroundTaskHandler(activityScope, { ran.incrementAndGet() })
        activityScope.coroutineContext[Job]!!.cancel()   //onDestroy: lifecycleScope is cancelled
        handler.run()
        Thread.sleep(300)
        assertEquals(0, ran.get())
    }

    @Test
    fun theQueueWriterNeedsNoScope() {
        //Created and used after the worker scope above would have ended: it has its own thread
        val written = CountDownLatch(1)
        val writer = DebouncedWriter(10, { written.countDown() })
        writer.request()
        assertTrue(written.await(2, TimeUnit.SECONDS))
    }
    //endregion

    //region DebouncedWriter
    @Test
    fun changesInQuickSuccessionAreWrittenOnceAndTheLatestStateWins() {
        var state = 0
        val writes = mutableListOf<Int>()
        val done = CountDownLatch(1)
        val writer = DebouncedWriter(150, { synchronized(writes) { writes.add(state) }; done.countDown() })
        for (i in 1..20) {
            state = i
            writer.request()
        }
        assertTrue(done.await(2, TimeUnit.SECONDS))
        Thread.sleep(300)
        assertEquals(listOf(20), synchronized(writes) { writes.toList() })
        assertFalse(writer.isPending)
    }

    @Test
    fun flushWritesAtOnceOnTheCallersThread() {
        val writes = AtomicInteger()
        var thread: Thread? = null
        val writer = DebouncedWriter(60_000, { writes.incrementAndGet(); thread = Thread.currentThread() })
        writer.request()
        assertTrue(writer.isPending)
        writer.flush()
        assertEquals(1, writes.get())
        assertEquals(Thread.currentThread(), thread)
        writer.flush()
        assertEquals("nothing pending, nothing written", 1, writes.get())
    }

    @Test
    fun aChangeDuringAWriteGetsAWriteOfItsOwn() {
        val writes = AtomicInteger()
        val inWrite = CountDownLatch(1)
        val release = CountDownLatch(1)
        lateinit var writer: DebouncedWriter
        writer = DebouncedWriter(0, {
            if (writes.incrementAndGet() == 1) {
                inWrite.countDown()
                release.await(2, TimeUnit.SECONDS)
            }
        })
        writer.request()
        assertTrue(inWrite.await(2, TimeUnit.SECONDS))
        writer.request()                //changed while the first write runs
        release.countDown()
        val deadline = System.currentTimeMillis() + 2000
        while (writes.get() < 2 && System.currentTimeMillis() < deadline)
            Thread.sleep(10)
        assertEquals(2, writes.get())
    }

    @Test
    fun aFailedWriteDoesNotStopLaterOnes() {
        val writes = AtomicInteger()
        val errors = AtomicInteger()
        val writer = DebouncedWriter(0, { if (writes.incrementAndGet() == 1) throw IllegalStateException("disk full") }, { errors.incrementAndGet() })
        writer.request(); writer.flush()
        writer.request(); writer.flush()
        assertEquals(2, writes.get())
        assertEquals(1, errors.get())
    }
    //endregion

    //region Every change of the queue is reported (StatePlayer saves on it, whichever path changes the queue)
    private fun counted(vararg n: Int, startAt: Int = 0): Pair<PlayQueue<IPlatformVideo>, AtomicInteger> {
        val q = PlayQueue<IPlatformVideo>({ it.url })
        q.set(n.map { video(it) }, startAt)
        val changes = AtomicInteger()
        q.onChanged = { changes.incrementAndGet() }
        return q to changes
    }

    private fun assertReports(what: String, change: (PlayQueue<IPlatformVideo>) -> Unit) {
        val (q, changes) = counted(1, 2, 3, 4, startAt = 1)
        change(q)
        assertTrue("$what is reported", changes.get() > 0)
    }

    @Test fun startingAQueueIsReported() = assertReports("set (play all, a playlist, Watch Later, a feed queue)") { it.set(listOf(video(7), video(8)), 1) }
    @Test fun clearingIsReported() = assertReports("clear (swipe away, Clear)") { it.clear() }
    @Test fun nextIsReported() = assertReports("advance (next, a video ending)") { it.advance() }
    @Test fun previousIsReported() = assertReports("goBack (previous)") { it.goBack() }
    @Test fun jumpingIsReported() = assertReports("jumpTo (tapping a queued video)") { it.jumpTo(video(4)) }
    @Test fun addingIsReported() = assertReports("addLast (Add to queue)") { it.addLast(video(9)) }
    @Test fun playNextIsReported() = assertReports("addNext (Play next)") { it.addNext(video(9)) }
    @Test fun playNowIsReported() = assertReports("playNow (tapping a video while a queue exists)") { it.playNow(video(9)) }
    @Test fun replacingAPlaceholderIsReported() {
        val (q, changes) = counted(1, 2)
        assertTrue(q.replace(q.items[1], video(5)))
        assertTrue(changes.get() > 0)
    }
    @Test fun movingToFirstIsReported() = assertReports("moveToFirst") { it.moveToFirst(video(4)) }
    @Test fun movingToLastIsReported() = assertReports("moveToLast") { it.moveToLast(video(1)) }
    @Test fun reorderingIsReported() = assertReports("reorder (drag and drop)") { it.reorder(listOf(video(4), video(3), video(2), video(1))) }
    @Test fun insertingAtIsReported() = assertReports("insertAt (Ciel's add)") { it.insertAt(video(9), 0) }
    @Test fun movingToIsReported() = assertReports("moveTo (Ciel's move)") { it.moveTo(video(4), 0) }
    @Test fun replacingAllIsReported() = assertReports("replaceAll (Ciel's clear-and-set)") { it.replaceAll(listOf(video(5), video(6))) }
    @Test fun removingIsReported() = assertReports("remove") { it.remove(video(3)) }
    @Test fun removingThePlayingVideoIsReported() = assertReports("remove of the playing video") { it.remove(video(2)) }
    @Test fun shuffleIsReported() = assertReports("shuffle") { it.setShuffle(true) }
    @Test fun repeatIsReported() = assertReports("repeat (not saved by 418046)") { it.repeat = true }

    @Test
    fun aChangeThatReturnsEarlyIsStillReported() {
        //jumpTo returns from inside the change; the report must still happen (try/finally)
        val (q, changes) = counted(1, 2, 3)
        q.jumpTo(video(3))
        assertEquals(video(3).url, q.current!!.url)
        assertTrue(changes.get() > 0)
    }
    //endregion

    //region What the player shows outside the queue
    private fun roundTrip(q: PlayQueue<IPlatformVideo>, playing: IPlatformVideo?): Triple<QueueSnapshot, PlayQueue<IPlatformVideo>, IPlatformVideo?> {
        val text = QueueSnapshot.capture(q, { SerializedPlatformVideo.fromVideo(it) }, "Queue", null, null, playing, { it.url }).encode()
        val snapshot = QueueSnapshot.decode(text)!!
        val restored = PlayQueue<IPlatformVideo>({ it.url })
        val queueCurrent = snapshot.restoreInto(restored) { it }
        return Triple(snapshot, restored, snapshot.playing ?: queueCurrent ?: snapshot.unlistedCurrent)
    }

    @Test
    fun aSingleVideoWithoutAQueueComesBack() {
        //418046 saved nothing for it: the mini-player's video was gone after a restart
        val (snapshot, restored, shown) = roundTrip(PlayQueue({ it.url }), video(5))
        assertFalse(snapshot.isEmpty)
        assertTrue(restored.isEmpty)
        assertEquals(url(5), shown!!.url)
    }

    @Test
    fun aVideoPlayedOutsideTheQueueComesBackWithTheQueueUnchanged() {
        val q = PlayQueue<IPlatformVideo>({ it.url }).apply { set(listOf(video(1), video(2), video(3)), 2) }
        val (_, restored, shown) = roundTrip(q, video(9))
        assertEquals(listOf(url(1), url(2), url(3)), restored.items.map { it.url })
        assertEquals(url(3), restored.current!!.url)
        assertEquals(url(9), shown!!.url)
    }

    @Test
    fun theQueuesOwnCurrentVideoIsNotSavedTwice() {
        val q = PlayQueue<IPlatformVideo>({ it.url }).apply { set(listOf(video(1), video(2)), 1) }
        val (snapshot, _, shown) = roundTrip(q, video(2))
        assertNull(snapshot.playing)
        assertEquals(url(2), shown!!.url)
    }

    @Test
    fun theOnlyQueuedVideoRemovedWhilePlayingComesBackInThePlayer() {
        val q = PlayQueue<IPlatformVideo>({ it.url }).apply { set(listOf(video(1)), 0) }
        q.remove(video(1))
        val (snapshot, restored, shown) = roundTrip(q, video(1))
        assertFalse(snapshot.isEmpty)
        assertTrue(restored.isEmpty)
        assertEquals(url(1), shown!!.url)
    }

    @Test
    fun anEndedQueueSavesAsEmpty() {
        val q = PlayQueue<IPlatformVideo>({ it.url }).apply { set(listOf(video(1), video(2)), 0) }
        q.clear()
        val (snapshot, _, shown) = roundTrip(q, null)
        assertTrue(snapshot.isEmpty)
        assertNull(shown)
    }

    @Test
    fun aVideoThatCannotBeSavedIsLeftOutInsteadOfKeepingTheOldSnapshot() {
        val q = PlayQueue<IPlatformVideo>({ it.url }).apply { set(listOf(video(1), video(2), video(3)), 2) }
        val snapshot = QueueSnapshot.capture(q, { if (it.url == url(2)) throw IllegalStateException("broken") else SerializedPlatformVideo.fromVideo(it) },
            "Queue", null, null, null, { it.url })
        assertEquals(listOf(url(1), url(3)), snapshot.videos.map { it.url })
        assertEquals(1, snapshot.index)
    }
    //endregion

    //region The first start of 418047 over a snapshot of 418046
    private fun old(vararg n: Int, playlistId: String? = null) = QueueSnapshot(n.map { video(it) }, 0, playlistId = playlistId)

    @Test
    fun snapshotsOf418046ReadAsWriterZero() {
        val text = """{"videos":[],"index":-1}"""
        assertEquals(0, QueueSnapshot.decode(text)!!.writer)
        assertEquals(QueueSnapshot.WRITER, QueueSnapshot.decode(QueueSnapshot.capture(PlayQueue<IPlatformVideo>({ it.url }), { SerializedPlatformVideo.fromVideo(it) }, null, null, null).encode())!!.writer)
    }

    @Test
    fun an418046SnapshotThatIsTheParkedQueueWasEndedSince() {
        assertTrue(old(1, 2, 3).endedAfterwards(listOf(url(1), url(2), url(3)), lastQueueId))
    }

    @Test
    fun an418046SnapshotThatDiffersFromTheParkedQueueStaysOnce() {
        assertFalse(old(1, 2, 3).endedAfterwards(listOf(url(1), url(2)), lastQueueId))
        assertFalse(old(1, 2, 3).endedAfterwards(listOf(url(3), url(2), url(1)), lastQueueId))
        assertFalse(old(1, 2, 3).endedAfterwards(null, lastQueueId))
    }

    @Test
    fun aResumedLastQueueIsNotMistakenForAnEndedOne() {
        assertFalse(old(1, 2, 3, playlistId = lastQueueId).endedAfterwards(listOf(url(1), url(2), url(3)), lastQueueId))
    }

    @Test
    fun snapshotsOf418047AreNeverSecondGuessed() {
        val current = old(1, 2, 3).copy(writer = QueueSnapshot.WRITER)
        assertFalse(current.endedAfterwards(listOf(url(1), url(2), url(3)), lastQueueId))
    }
    //endregion

    //region The reproduction, as StatePlayer wires it: every step's state is what a restart brings back
    /** StatePlayer's persistence in miniature: restore without writing, then save every change (debounced). */
    private class Player(private var disk: String?) {
        val queue = PlayQueue<IPlatformVideo>({ it.url })
        var playing: IPlatformVideo? = null
            set(value) { val changed = field?.url != value?.url; field = value; if (changed && !restoring) writer.request() }
        var writes = 0
        private var restoring = false
        val writer = DebouncedWriter(50, {
            disk = synchronized(queue) { QueueSnapshot.capture(queue, { SerializedPlatformVideo.fromVideo(it) }, "Queue", null, null, playing, { it.url }) }.encode()
            writes++
        })

        init {
            restoring = true
            QueueSnapshot.decode(disk)?.takeIf { !it.isEmpty }?.let { s ->
                val queueCurrent = s.restoreInto(queue) { it }
                playing = s.playing ?: queueCurrent ?: s.unlistedCurrent
            }
            restoring = false
            queue.onChanged = { writer.request() }
        }

        /** Force-stop: only what reached the disk survives (a pause flushes first, as MainActivity.onPause does). */
        fun killAfterPause(): String? { writer.flush(); return disk }
        fun killWithoutPause(): String? { Thread.sleep(300); return disk }
        fun seen() = Pair(queue.items.map { it.url }, playing?.url)
    }

    @Test
    fun everyStepOfRealUseComesBackAsItWasSeen() {
        var p = Player(null)
        fun restartAndCheck(): Player {
            val seen = p.seen()
            val next = Player(p.killAfterPause())
            assertEquals(seen, next.seen())
            assertEquals("restoring writes nothing", 0, next.writes)
            return next
        }
        //start a queue and play
        p.queue.set(listOf(video(1), video(2), video(3)), 0); p.playing = video(1)
        p = restartAndCheck()
        //add and remove in the UI
        p.queue.addLast(video(4)); p.queue.remove(video(2))
        p = restartAndCheck()
        //next
        p.queue.advance(); p.playing = p.queue.current
        p = restartAndCheck()
        //a video played directly, not from the queue (tapping slots it in, as the feed does with a queue)
        p.queue.playNow(video(8)); p.playing = video(8)
        p = restartAndCheck()
        //a playlist played: a new queue
        p.queue.set(listOf(video(10), video(11)), 1); p.playing = video(11)
        p = restartAndCheck()
        //swiped away: the queue ended, nothing comes back
        p.playing = null; p.queue.clear()
        p = restartAndCheck()
        assertEquals(Pair(listOf<String>(), null), p.seen())
        //a single video without a queue
        p.playing = video(20)
        p = restartAndCheck()
        assertEquals(url(20), p.seen().second)
    }

    @Test
    fun aChangeIsOnDiskWithinTheDebounceEvenWithoutAPause() {
        val p = Player(null)
        p.queue.set(listOf(video(1), video(2)), 0); p.playing = video(1)
        p.queue.addLast(video(3))
        val again = Player(p.killWithoutPause())
        assertEquals(p.seen(), again.seen())
    }
    //endregion
}

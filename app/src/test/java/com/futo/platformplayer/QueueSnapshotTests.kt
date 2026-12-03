package com.futo.platformplayer

import com.futo.platformplayer.api.media.PlatformID
import com.futo.platformplayer.api.media.models.PlatformAuthorLink
import com.futo.platformplayer.api.media.models.Thumbnail
import com.futo.platformplayer.api.media.models.Thumbnails
import com.futo.platformplayer.api.media.models.contents.ContentType
import com.futo.platformplayer.api.media.models.video.IPlatformVideo
import com.futo.platformplayer.api.media.models.video.SerializedPlatformVideo
import com.futo.platformplayer.queue.PlayQueue
import com.futo.platformplayer.queue.QueuePosition
import com.futo.platformplayer.queue.QueueSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** The play queue survives the app being killed / updated: what is saved, and that whatever is read back is safe. */
class QueueSnapshotTests {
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

    private fun newQueue() = PlayQueue<IPlatformVideo>({ it.url })
    private fun urls(q: PlayQueue<IPlatformVideo>) = q.items.map { it.url }
    private fun queueOf(vararg n: Int, startAt: Int = 0) = newQueue().apply { set(n.map { video(it) }, startAt) }

    /** Saved, written out as text, read back and restored into a fresh queue (the app killed in between). */
    private fun roundTrip(q: PlayQueue<IPlatformVideo>, type: String? = "Queue", name: String? = null, playlistId: String? = null): Pair<QueueSnapshot, PlayQueue<IPlatformVideo>> {
        val text = QueueSnapshot.capture(q, { SerializedPlatformVideo.fromVideo(it) }, type, name, playlistId).encode()
        val snapshot = QueueSnapshot.decode(text)!!
        val restored = newQueue()
        snapshot.restoreInto(restored) { it }
        return snapshot to restored
    }

    @Test
    fun itemsOrderAndCurrentSurvive() {
        val q = queueOf(1, 2, 3, 4, startAt = 2)
        val (snapshot, restored) = roundTrip(q)
        assertEquals(urls(q), urls(restored))
        assertEquals(2, restored.currentIndex)
        assertEquals(video(3).url, restored.current!!.url)
        assertEquals(2, snapshot.index)
    }

    @Test
    fun theVideosComeBackComplete() {
        val (_, restored) = roundTrip(queueOf(1, 2))
        val v = restored.items[1]
        val original = video(2)
        assertEquals(original.name, v.name)
        assertEquals(original.id, v.id)
        assertEquals(original.author.name, v.author.name)
        assertEquals(original.author.url, v.author.url)
        assertEquals(original.duration, v.duration)
        assertEquals(original.datetime, v.datetime)
        assertEquals(original.thumbnails.getHQThumbnail(), v.thumbnails.getHQThumbnail())
        assertEquals(original.shareUrl, v.shareUrl)
    }

    @Test
    fun aChangedOrderIsWhatComesBack() {
        val q = queueOf(1, 2, 3, 4, startAt = 1)
        q.moveToFirst(video(4))
        q.moveTo(video(1), 3)
        val (_, restored) = roundTrip(q)
        assertEquals(listOf(4, 2, 3, 1).map { video(it).url }, urls(restored))
        assertEquals(video(2).url, restored.current!!.url)
        assertEquals(1, restored.currentIndex)
    }

    @Test
    fun typeNamePlaylistAndRepeatSurvive() {
        val q = queueOf(1, 2).apply { repeat = true }
        val (snapshot, restored) = roundTrip(q, "Watch Later", "Watch Later", "pl-1")
        assertEquals("Watch Later", snapshot.type)
        assertEquals("Watch Later", snapshot.name)
        assertEquals("pl-1", snapshot.playlistId)
        assertTrue(restored.repeat)
    }

    @Test
    fun thePlayingVideoRemovedFromTheQueueComesBackUnlistedInFrontOfItsSuccessor() {
        val q = queueOf(1, 2, 3, startAt = 1)
        q.remove(video(2))
        val (snapshot, restored) = roundTrip(q)
        assertEquals(-1, snapshot.index)
        assertEquals(listOf(1, 3).map { video(it).url }, urls(restored))
        assertEquals(video(2).url, restored.current!!.url)
        assertEquals(-1, restored.currentIndex)
        assertEquals(video(3).url, restored.peekNext()!!.url)
    }

    @Test
    fun theLastVideoRemovedWhilePlayingStaysLastAndCurrent() {
        val q = queueOf(1, 2, 3, startAt = 2)
        q.remove(video(3))
        val (_, restored) = roundTrip(q)
        assertEquals(listOf(1, 2).map { video(it).url }, urls(restored))
        assertEquals(video(3).url, restored.current!!.url)
        assertNull(restored.peekNext(false))
    }

    @Test
    fun anEmptyQueueRestoresEmpty() {
        val (snapshot, restored) = roundTrip(newQueue())
        assertTrue(snapshot.isEmpty)
        assertTrue(restored.isEmpty)
        assertNull(restored.current)
    }

    @Test
    fun restoringReplacesWhateverTheQueueHeld() {
        val restored = queueOf(7, 8)
        assertNull(QueueSnapshot().restoreInto(restored) { it })
        assertTrue(restored.isEmpty)
    }

    @Test
    fun corruptDataIsNoSnapshot() {
        for (text in listOf("", "   ", "{", "not json", "[]", "null", "{\"videos\": 5}", "{\"videos\": [{\"name\": 1}]}",
                QueueSnapshot.capture(queueOf(1, 2), { SerializedPlatformVideo.fromVideo(it) }, null, null, null).encode().dropLast(7)))
            assertNull("'$text'", QueueSnapshot.decode(text))
        assertNull(QueueSnapshot.decode(null))
    }

    @Test
    fun anIndexOutOfRangeStartsAtTheFirstVideoInsteadOfFailing() {
        for (index in listOf(-5, 4, 99)) {
            val restored = newQueue()
            QueueSnapshot(listOf(video(1), video(2)), index).restoreInto(restored) { it }
            assertEquals(listOf(1, 2).map { video(it).url }, urls(restored))
            assertEquals(video(1).url, restored.current!!.url)
        }
    }

    @Test
    fun duplicatesInSavedDataAreDropped() {
        val restored = newQueue()
        QueueSnapshot(listOf(video(1), video(2), video(1)), 1).restoreInto(restored) { it }
        assertEquals(listOf(1, 2).map { video(it).url }, urls(restored))
        assertEquals(video(2).url, restored.current!!.url)
    }

    @Test
    fun unknownFieldsFromANewerVersionAreIgnored() {
        val text = QueueSnapshot(listOf(video(1)), 0).encode().replaceFirst("{", "{\"shuffle\":true,")
        assertEquals(video(1).url, QueueSnapshot.decode(text)!!.videos.single().url)
    }

    @Test
    fun theFormatOf418045StaysReadable() {
        //What QueueStorage held as liveVideos/liveIndex in 418045 is taken over as a snapshot of the same videos
        val restored = newQueue()
        QueueSnapshot(listOf(video(1), video(2), video(3)), 2).restoreInto(restored) { it }
        assertEquals(video(3).url, restored.current!!.url)
    }

    //The position within the playing video
    @Test
    fun positionSurvivesForItsVideo() {
        val position = QueuePosition.decode(QueuePosition(video(3).url, 754_321).encode())!!
        assertEquals(754_321, position.positionFor(video(3).url))
    }

    @Test
    fun positionOfAnotherVideoIsNotApplied() {
        val position = QueuePosition(video(3).url, 754_321)
        assertEquals(0, position.positionFor(video(4).url))
        assertEquals(0, position.positionFor(null))
        assertEquals(0, QueuePosition().positionFor(video(3).url))
    }

    @Test
    fun aNegativePositionIsZero() {
        assertEquals(0, QueuePosition(video(1).url, -20).positionFor(video(1).url))
    }

    @Test
    fun corruptPositionIsNoPosition() {
        for (text in listOf("", "{", "garbage", "{\"positionMs\": \"soon\"}x", "[1]"))
            assertNull("'$text'", QueuePosition.decode(text))
    }
}

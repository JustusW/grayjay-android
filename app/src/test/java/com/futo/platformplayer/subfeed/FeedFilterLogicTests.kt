package com.futo.platformplayer.subfeed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** No Shorts in his feeds; Home and Subscriptions hide what is in his play queue. */
class FeedFilterLogicTests {
    private data class Item(val url: String?, val short: Boolean = false)

    private fun run(items: List<Item>, queue: Set<String>?) =
        FeedFilterLogic.filter(items, { FeedFilterLogic.isShort(it.short, it.url) }, { it.url }, queue)

    @Test
    fun shortsAreDroppedByFlagAndByShortsUrlNormalVideosAreKept() {
        val flagged = Item("https://www.youtube.com/watch?v=aaaaaaaaaaa", short = true)
        val shortsUrl = Item("https://www.youtube.com/shorts/bbbbbbbbbbb")
        val shortsUrlMobile = Item("https://m.youtube.com/shorts/ccccccccccc?feature=share")
        val normal = Item("https://www.youtube.com/watch?v=ddddddddddd")
        val nebula = Item("https://nebula.tv/videos/some-video")
        val r = run(listOf(flagged, shortsUrl, shortsUrlMobile, normal, nebula), null)
        assertEquals(listOf(normal, nebula), r.kept)
        assertEquals(3, r.shorts)
        assertEquals(0, r.queued)
    }

    @Test
    fun aShortsWordElsewhereIsNotAShort() {
        assertFalse(FeedFilterLogic.isShortUrl("https://www.youtube.com/watch?v=ddddddddddd&list=shorts"))
        assertFalse(FeedFilterLogic.isShortUrl("https://example.com/myshorts/1"))
        assertFalse(FeedFilterLogic.isShortUrl("https://www.youtube.com/@shortsguy"))
        assertFalse(FeedFilterLogic.isShortUrl(null))
        assertTrue(FeedFilterLogic.isShortUrl("youtube.com/shorts/bbbbbbbbbbb"))
    }

    @Test
    fun theVideoKeyIsTheSameAcrossYoutubeUrlForms() {
        val id = "dQw4w9WgXcQ"
        val forms = listOf(
            "https://www.youtube.com/watch?v=$id",
            "https://youtube.com/watch?feature=share&v=$id&t=42",
            "http://m.youtube.com/watch?v=$id",
            "https://youtu.be/$id?si=abc",
            "https://www.youtube.com/shorts/$id",
            "https://www.youtube.com/live/$id",
            "https://www.youtube.com/embed/$id",
            "https://music.youtube.com/watch?v=$id")
        for (f in forms)
            assertEquals(f, "yt:$id", FeedFilterLogic.videoKey(f))
        assertNull(FeedFilterLogic.videoKey(""))
    }

    @Test
    fun otherUrlsAreMatchedNormalized() {
        assertEquals(FeedFilterLogic.videoKey("https://nebula.tv/videos/x/"), FeedFilterLogic.videoKey("http://www.Nebula.tv/videos/x"))
        assertFalse(FeedFilterLogic.videoKey("https://nebula.tv/videos/x") == FeedFilterLogic.videoKey("https://nebula.tv/videos/y"))
        //A YouTube channel page is no video id: normalized, never "yt:"
        assertFalse(FeedFilterLogic.videoKey("https://www.youtube.com/@someone")!!.startsWith("yt:"))
    }

    @Test
    fun queuedVideosAreHiddenAcrossUrlFormsAndComeBackWhenTheyLeaveTheQueue() {
        val a = Item("https://www.youtube.com/watch?v=aaaaaaaaaaa")
        val b = Item("https://www.youtube.com/watch?v=bbbbbbbbbbb")
        val n = Item("https://nebula.tv/videos/x")
        //The queue holds a as youtu.be and n with a trailing slash
        val queue = setOf("https://youtu.be/aaaaaaaaaaa", "https://nebula.tv/videos/x/").mapNotNull { FeedFilterLogic.videoKey(it) }.toSet()
        val r = run(listOf(a, b, n), queue)
        assertEquals(listOf(b), r.kept)
        assertEquals(2, r.queued)
        //Out of the queue: shown again
        assertEquals(listOf(a, b, n), run(listOf(a, b, n), setOf()).kept)
        //Without the queue rule (channel lists, search): nothing hidden for being queued
        assertEquals(listOf(a, b, n), run(listOf(a, b, n), null).kept)
    }
}

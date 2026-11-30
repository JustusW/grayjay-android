package com.futo.platformplayer.subfeed

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * How a command's entries become videos (Ciel's clear-and-set of 101 videos took minutes: every one was looked up
 * through the YouTube plugin, one after the other). An entry the server described is built at once; only entries
 * without a title are looked up, several at a time, each for a limited time, falling back to the bare link.
 */
class EntryResolverTests {
    private val y = "https://www.youtube.com/watch?v="
    private fun id(n: Int) = "v" + n.toString().padStart(10, '0')
    private fun url(n: Int) = y + id(n)
    private fun entry(n: Int, title: String? = null) = JsonObject(buildMap {
        put("url", JsonPrimitive(url(n)))
        if (title != null) put("title", JsonPrimitive(title))
    })

    private data class V(val url: String, val from: String)

    private fun resolver(
        lookup: suspend (String) -> V?,
        known: (String) -> V? = { null },
        concurrency: Int = EntryResolver.LOOKUP_CONCURRENCY,
        timeoutMs: Long = EntryResolver.LOOKUP_TIMEOUT_MS
    ) = EntryResolver(
        whole = { V(SubfeedJson.str(it, "url")!!, "whole") },
        known = known,
        described = { V(SubfeedJson.str(it, "url")!!, "server:" + SubfeedJson.str(it, "title")) },
        lookup = lookup,
        bare = { V(SubfeedJson.str(it, "url")!!, "bare") },
        concurrency = concurrency,
        timeoutMs = timeoutMs
    )

    @Test
    fun aHundredDescribedEntriesAreBuiltAtOnceWithoutALookup() = runBlocking {
        val lookups = AtomicInteger()
        val r = resolver(lookup = { lookups.incrementAndGet(); delay(15_000); null })
        val started = System.nanoTime()
        val videos = r.resolve((1..100).map { entry(it, "Title $it") })
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals(0, lookups.get())
        assertEquals((1..100).map { V(url(it), "server:Title $it") }, videos)
        assertTrue("took $ms ms", ms < 1000)
    }

    @Test
    fun onlyEntriesWithoutATitleAreLookedUpAndTheOrderIsKept() = runBlocking {
        val looked = mutableListOf<String>()
        val r = resolver(lookup = { u -> synchronized(looked) { looked.add(u) }; V(u, "plugin") },
            known = { u -> if (u == url(2)) V(u, "library") else null })
        val withVideo = JsonObject(entry(4) + mapOf("video" to JsonObject(mapOf())))
        val videos = r.resolve(listOf(entry(1, "One"), entry(2), entry(3), withVideo))
        assertEquals(listOf(V(url(1), "server:One"), V(url(2), "library"), V(url(3), "plugin"), V(url(4), "whole")), videos)
        assertEquals(listOf(url(3)), looked)
    }

    @Test
    fun lookupsRunSeveralAtATimeButNoMoreThanTheLimit() = runBlocking {
        val running = AtomicInteger()
        val most = AtomicInteger()
        val r = resolver(concurrency = 6, lookup = { u ->
            val now = running.incrementAndGet()
            most.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            delay(100)
            running.decrementAndGet()
            V(u, "plugin")
        })
        val started = System.nanoTime()
        val videos = r.resolve((1..30).map { entry(it) })
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals(6, most.get())
        assertEquals((1..30).map { V(url(it), "plugin") }, videos)
        //30 lookups of 100 ms, 6 at a time: about 500 ms, not 3 s
        assertTrue("took $ms ms", ms < 2000)
    }

    @Test
    fun aLookupThatFailsOrTakesTooLongFallsBackToTheBareLink() = runBlocking {
        val failed = mutableListOf<String>()
        val r = EntryResolver(
            whole = { null }, known = { null }, described = { null },
            lookup = { u -> when (u) { url(1) -> { delay(10_000); V(u, "plugin") }; url(2) -> throw IllegalStateException("no"); else -> null } },
            bare = { V(SubfeedJson.str(it, "url")!!, "bare") },
            timeoutMs = 100,
            onLookupFailed = { u, _ -> synchronized(failed) { failed.add(u) } })
        val started = System.nanoTime()
        val videos = r.resolve(listOf(entry(1), entry(2), entry(3)))
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals(listOf(V(url(1), "bare"), V(url(2), "bare"), V(url(3), "bare")), videos)
        assertEquals(setOf(url(1), url(2)), failed.toSet())
        assertTrue("took $ms ms", ms < 2000)
    }

    @Test
    fun anEntryWithoutUrlFails() {
        val r = resolver(lookup = { null })
        val e = runCatching { runBlocking { r.resolve(listOf(JsonObject(mapOf("title" to JsonPrimitive("x"))))) } }.exceptionOrNull()
        assertTrue(e is CommandFailure)
        assertEquals("an entry without url", e!!.message)
    }

    @Test
    fun youTubeThumbnailsAreDerivedFromTheId() {
        assertEquals("https://i.ytimg.com/vi/${id(1)}/mqdefault.jpg", SubfeedUrls.thumbnail(url(1)))
        assertEquals("https://i.ytimg.com/vi/${id(1)}/mqdefault.jpg", SubfeedUrls.thumbnail("https://youtu.be/${id(1)}"))
        assertEquals(null, SubfeedUrls.thumbnail("https://example.com/video/01"))
    }
}

package com.futo.platformplayer.subfeed

import android.util.Log
import com.futo.platformplayer.api.media.models.contents.IPlatformContent
import com.futo.platformplayer.api.media.models.video.IPlatformVideo
import com.futo.platformplayer.states.StatePlayer

/**
 * The feed rules of the fork, without Android (unit tested).
 *
 *  - No Shorts anywhere in his feeds (Justus: "I don't want shortform content in my feed"): an item is a short when
 *    its isShort flag is set or its URL has a /shorts/ path segment.
 *  - Home and Subscriptions hide every video that is in his play queue (Justus: "filters anything that is already in
 *    my queue"). Matched by video key: the YouTube id (watch?v=, youtu.be/, /shorts/, /live/, /embed/, /v/), else the
 *    normalized URL (no scheme, no www./m., no trailing slash, lower-case host).
 */
object FeedFilterLogic {
    private val YT_HOSTS = setOf("youtube.com", "m.youtube.com", "music.youtube.com", "youtube-nocookie.com", "youtu.be")
    private val ID = Regex("^[A-Za-z0-9_-]{11}$")

    /** Whether the URL has a /shorts/ path segment (youtube.com/shorts/<id>). */
    fun isShortUrl(url: String?): Boolean {
        val path = pathOf(url ?: return false) ?: return false
        return path.split('/').any { it.equals("shorts", ignoreCase = true) }
    }

    fun isShort(isShortFlag: Boolean, url: String?): Boolean = isShortFlag || isShortUrl(url)

    /** "yt:<id>" for a YouTube video URL in any of its forms, else the normalized URL; null for a blank one. */
    fun videoKey(url: String?): String? {
        if (url.isNullOrBlank())
            return null
        val trimmed = url.trim()
        val host = hostOf(trimmed)
        if (host != null && host in YT_HOSTS) {
            val path = pathOf(trimmed) ?: ""
            val segments = path.split('/').filter { it.isNotEmpty() }
            val id = when {
                host == "youtu.be" -> segments.firstOrNull()
                segments.firstOrNull() == "watch" -> queryParam(trimmed, "v")
                segments.size >= 2 && segments[0] in setOf("shorts", "live", "embed", "v") -> segments[1]
                else -> null
            }
            if (id != null && ID.matches(id))
                return "yt:$id"
        }
        return normalize(trimmed)
    }

    /** The items to keep: no shorts; with [queueKeys], nothing whose key is in the queue. */
    fun <T> filter(items: List<T>, isShortOf: (T) -> Boolean, urlOf: (T) -> String?, queueKeys: Set<String>?): Result<T> {
        var shorts = 0
        var queued = 0
        val kept = items.filter {
            if (isShortOf(it)) {
                shorts++
                return@filter false
            }
            if (queueKeys != null && queueKeys.isNotEmpty()) {
                val key = videoKey(urlOf(it))
                if (key != null && key in queueKeys) {
                    queued++
                    return@filter false
                }
            }
            true
        }
        return Result(kept, shorts, queued)
    }

    data class Result<T>(val kept: List<T>, val shorts: Int, val queued: Int)

    private fun schemeless(url: String): String = url.substringAfter("://", url)

    private fun hostOf(url: String): String? {
        val host = schemeless(url).substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':').lowercase()
        if (host.isEmpty())
            return null
        return host.removePrefix("www.")
    }

    private fun pathOf(url: String): String? {
        val rest = schemeless(url)
        val slash = rest.indexOf('/')
        if (slash < 0)
            return null
        return rest.substring(slash).substringBefore('?').substringBefore('#')
    }

    private fun queryParam(url: String, name: String): String? =
        url.substringAfter('?', "").substringBefore('#').split('&')
            .firstOrNull { it.substringBefore('=') == name }?.substringAfter('=', "")?.ifEmpty { null }

    private fun normalize(url: String): String {
        val host = hostOf(url)?.removePrefix("m.") ?: ""
        val rest = schemeless(url)
        val tail = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) "" else rest.substring(it) }
        return (host + tail).trimEnd('/')
    }
}

/** The fork's feed filter, applied where every feed list passes through (FeedView, ChannelContentsFragment). */
object SubfeedFeedFilter {
    private const val TAG = SubfeedPluginInstaller.TAG

    /** The keys of every video in the play queue now (empty if the player is not ready). */
    fun queueKeys(): Set<String> = try {
        StatePlayer.instance.getQueue().toList().mapNotNull { FeedFilterLogic.videoKey(it.url) }.toSet()
    } catch (e: Throwable) {
        setOf()
    }

    /** Drops shorts, and with [hideQueued] every video in the play queue. Non-content items are kept. */
    fun <T> apply(items: List<T>, hideQueued: Boolean, where: String): List<T> {
        if (items.isEmpty())
            return items
        return try {
            val queue = if (hideQueued) queueKeys() else null
            val r = FeedFilterLogic.filter(items,
                { it is IPlatformVideo && FeedFilterLogic.isShort(it.isShort, it.url) || it is IPlatformContent && it !is IPlatformVideo && FeedFilterLogic.isShortUrl(it.url) },
                { (it as? IPlatformContent)?.url },
                queue)
            if (r.shorts > 0 || r.queued > 0)
                try { Log.d(TAG, "feed ($where): dropped ${r.shorts} short(s), ${r.queued} queued of ${items.size}") } catch (_: Throwable) { }
            r.kept
        } catch (e: Throwable) {
            try { Log.w(TAG, "feed ($where): filter failed, showing the page unfiltered", e) } catch (_: Throwable) { }
            items
        }
    }
}

package com.futo.platformplayer.queue

import com.futo.platformplayer.api.media.models.video.SerializedPlatformVideo
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * The play queue as it is kept on disk, so it survives the app being killed, the phone restarting and app updates.
 *
 * - [videos] is the queue in play order (the shuffled order while shuffled; it comes back unshuffled in that order).
 * - [index] is the playing video's place in [videos], -1 when none is listed.
 * - [unlistedCurrent] is the playing video when it was removed from the queue while playing: it comes back as the
 *   current video, unlisted, in front of what followed it ([unlistedBefore], the index of that video in [videos]).
 * - [playing] is the video in the player when it isn't the queue's current one: a single video played without a
 *   queue, or one played outside the queue (e.g. autoplay after its end). It comes back in the player, the queue as is.
 * - [writer] is [WRITER] for snapshots written since 418047; 0 for those of 418046, which could lose its saves.
 */
@Serializable
data class QueueSnapshot(
    val videos: List<SerializedPlatformVideo> = listOf(),
    val index: Int = -1,
    val unlistedCurrent: SerializedPlatformVideo? = null,
    val unlistedBefore: Int = 0,
    val type: String? = null,
    val name: String? = null,
    val playlistId: String? = null,
    val repeat: Boolean = false,
    val playing: SerializedPlatformVideo? = null,
    val writer: Int = 0
) {
    /** Nothing to bring back: no queue and nothing in the player. */
    val isEmpty: Boolean get() = videos.isEmpty() && unlistedCurrent == null && playing == null

    /** The video to show in the player after [restoreInto] returned [queueCurrent] (null: none). */
    fun shownVideo(queueCurrent: SerializedPlatformVideo?): SerializedPlatformVideo? = playing ?: queueCurrent ?: unlistedCurrent

    /**
     * A snapshot of 418046 that describes a queue which was ended (closed, cleared or replaced) after it was written:
     * ending parks the queue as "Last Queue" (that save always reached the disk) and saves the queue as empty, which
     * 418046 could lose. So when its items are exactly the parked ones, the queue was parked after this was written.
     * A resumed "Last Queue" ([playlistId] [lastQueueId]) is its own copy and stays. Snapshots of 418047 are never
     * second-guessed: their saves reach the disk.
     */
    fun endedAfterwards(parkedUrls: List<String>?, lastQueueId: String): Boolean =
        writer < WRITER && videos.isNotEmpty() && playlistId != lastQueueId && parkedUrls != null &&
            parkedUrls == videos.map { it.url }

    fun encode(): String = json.encodeToString(this)

    /**
     * Makes [queue] what this snapshot holds (an empty snapshot empties it) and returns the current item, or null when
     * the queue is empty. Out of range indexes and duplicates are tolerated: whatever was saved never breaks the queue.
     */
    fun <T : Any> restoreInto(queue: PlayQueue<T>, convert: (SerializedPlatformVideo) -> T): T? {
        queue.clear()
        if (videos.isEmpty())
            return null
        val items = videos.map(convert)
        queue.set(items, if (index in items.indices) index else 0)
        val unlisted = unlistedCurrent?.let(convert)
        if (unlisted != null && !queue.contains(unlisted)) {
            //Back in front of what followed it, playing but not listed (PlayQueue.remove of the playing item)
            val at = unlistedBefore.coerceIn(0, items.size)
            queue.set(items.take(at) + unlisted + items.drop(at), at)
            queue.remove(unlisted)
        }
        queue.repeat = repeat
        return queue.current
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

        /** Written by 418047 and later (their saves don't get lost); see [endedAfterwards]. */
        const val WRITER = 2

        /**
         * The queue and what the player shows ([playing], when it isn't the queue's current item). A video that can't
         * be saved is left out rather than keeping an older snapshot.
         */
        fun <T : Any> capture(queue: PlayQueue<T>, toSerialized: (T) -> SerializedPlatformVideo,
                              type: String?, name: String?, playlistId: String?, playing: T? = null,
                              keyOf: (T) -> String = { toSerialized(it).url }): QueueSnapshot {
            fun safe(item: T): SerializedPlatformVideo? = try { toSerialized(item) } catch (e: Throwable) { null }
            val saved = queue.items.mapNotNull { item -> safe(item)?.let { item to it } }
            val items = saved.map { it.first }
            val current = queue.current
            val index = if (queue.currentIndex >= 0 && current != null) items.indexOfFirst { keyOf(it) == keyOf(current) } else -1
            val unlisted = current != null && queue.currentIndex < 0
            val successor = if (unlisted) queue.peekNext(false) else null
            return QueueSnapshot(
                videos = saved.map { it.second },
                index = index,
                unlistedCurrent = if (unlisted) safe(current!!) else null,
                unlistedBefore = if (successor != null) items.indexOf(successor).let { if (it < 0) items.size else it } else items.size,
                type = type,
                name = name,
                playlistId = playlistId,
                repeat = queue.repeat,
                playing = playing?.takeIf { p -> current == null || keyOf(p) != keyOf(current) }?.let { safe(it) },
                writer = WRITER
            )
        }

        /** The snapshot in [text]; null when it is unreadable (corrupt, truncated, not a snapshot). */
        fun decode(text: String?): QueueSnapshot? {
            if (text.isNullOrBlank())
                return null
            return try {
                json.decodeFromString<QueueSnapshot>(text)
            } catch (e: Throwable) {
                null
            }
        }
    }
}

/** Where the playing video was, so a restored queue continues there. Only meaningful for the video at [url]. */
@Serializable
data class QueuePosition(val url: String? = null, val positionMs: Long = 0) {
    /** The saved position for the video at [url], 0 when the saved one belongs to another video. */
    fun positionFor(url: String?): Long = if (url != null && url == this.url) positionMs.coerceAtLeast(0) else 0

    fun encode(): String = json.encodeToString(this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

        fun decode(text: String?): QueuePosition? {
            if (text.isNullOrBlank())
                return null
            return try {
                json.decodeFromString<QueuePosition>(text)
            } catch (e: Throwable) {
                null
            }
        }
    }
}

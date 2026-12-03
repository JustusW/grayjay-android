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
    val repeat: Boolean = false
) {
    val isEmpty: Boolean get() = videos.isEmpty()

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

        fun <T : Any> capture(queue: PlayQueue<T>, toSerialized: (T) -> SerializedPlatformVideo,
                              type: String?, name: String?, playlistId: String?): QueueSnapshot {
            val items = queue.items
            val index = queue.currentIndex
            val current = queue.current
            val unlisted = current != null && index < 0
            val successor = if (unlisted) queue.peekNext(false) else null
            return QueueSnapshot(
                videos = items.map(toSerialized),
                index = index,
                unlistedCurrent = if (unlisted) toSerialized(current!!) else null,
                unlistedBefore = if (successor != null) items.indexOf(successor).let { if (it < 0) items.size else it } else items.size,
                type = type,
                name = name,
                playlistId = playlistId,
                repeat = queue.repeat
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

package com.futo.platformplayer.stores

import com.futo.platformplayer.api.media.models.video.SerializedPlatformVideo
import com.futo.platformplayer.queue.QueuePosition
import com.futo.platformplayer.queue.QueueSnapshot
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Persistence for the parked play queue.
 * - [parkedIndex]: which video was playing when the queue was parked into the "Last Queue" playlist.
 * - [liveVideos]/[liveIndex]: where 418045 and older kept the live queue; read once to take it over
 *   ([QueueSnapshotStorage] keeps it since), then emptied.
 */
@kotlinx.serialization.Serializable
class QueueStorage : FragmentedStorageFileJson() {
    var liveVideos: List<SerializedPlatformVideo> = listOf()
    var liveIndex: Int = -1
    var parkedIndex: Int = 0

    override fun encode(): String {
        return Json.encodeToString(this)
    }
}

/**
 * The live play queue (app data, so it survives the app being killed, a reboot and app updates). Written on every
 * queue change. An unreadable file falls back to its .bak copy, then to an empty queue (FragmentedStorage.loadFile).
 */
class QueueSnapshotStorage : FragmentedStorageFileString() {
    var snapshot: QueueSnapshot = QueueSnapshot()

    override fun encode(): String = snapshot.encode()

    override fun decode(str: String) {
        snapshot = if (str.isBlank()) QueueSnapshot() else QueueSnapshot.decode(str)
            ?: throw IllegalStateException("The saved queue is unreadable")
    }
}

/** Where the playing video was; a tiny file of its own, so saving it during playback doesn't rewrite the queue. */
class QueuePositionStorage : FragmentedStorageFileString() {
    var position: QueuePosition = QueuePosition()

    override fun encode(): String = position.encode()

    override fun decode(str: String) {
        position = if (str.isBlank()) QueuePosition() else QueuePosition.decode(str)
            ?: throw IllegalStateException("The saved queue position is unreadable")
    }
}

package com.futo.platformplayer.states

import android.content.Context
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.exoplayer.upstream.DefaultAllocator
import com.futo.platformplayer.R
import com.futo.platformplayer.Settings
import com.futo.platformplayer.UIDialogs
import com.futo.platformplayer.api.media.models.video.IPlatformVideo
import com.futo.platformplayer.api.media.models.video.IPlatformVideoDetails
import com.futo.platformplayer.api.media.models.video.PlatformVideoPlaceholder
import com.futo.platformplayer.api.media.models.video.SerializedPlatformVideo
import com.futo.platformplayer.constructs.Event0
import com.futo.platformplayer.constructs.Event1
import com.futo.platformplayer.logging.Logger
import com.futo.platformplayer.models.Playlist
import com.futo.platformplayer.models.RestoredQueueVideo
import com.futo.platformplayer.queue.BlockStep
import com.futo.platformplayer.queue.BlockTarget
import com.futo.platformplayer.queue.DebouncedWriter
import com.futo.platformplayer.queue.PlayQueue
import com.futo.platformplayer.queue.QueuePosition
import com.futo.platformplayer.queue.QueueSnapshot
import com.futo.platformplayer.services.MediaPlaybackService
import com.futo.platformplayer.stores.FragmentedStorage
import com.futo.platformplayer.stores.QueuePositionStorage
import com.futo.platformplayer.stores.QueueSnapshotStorage
import com.futo.platformplayer.stores.QueueStorage
import com.futo.platformplayer.video.PlayerManager
import com.google.common.collect.Iterables


/***
 * Used to keep track of queue and other player related stuff
 */
class StatePlayer {
    private val MIN_BUFFER_DURATION = 10000;
    private val MAX_BUFFER_DURATION = 60000;
    private val MIN_PLAYBACK_START_BUFFER = 500;
    private val MIN_PLAYBACK_RESUME_BUFFER = 2500;
    private val BUFFER_SIZE = 1024 * 64;

    var isOpen : Boolean = false
        private set;

    //Players
    private var _exoplayer : PlayerManager? = null;
    private var _thumbnailExoPlayer : PlayerManager? = null;
    private var _shortExoPlayer: PlayerManager? = null

    //Video Status
    var rotationLock: Boolean = false
        get() = field
        set(value) {
            field = value
            onRotationLockChanged.emit(value)
        }
    val onRotationLockChanged = Event1<Boolean>()
    var autoplay: Boolean = Settings.instance.playback.autoplay
        get() = field
        set(value) {
            if (field != value)
                _autoplayed.clear()
            field = value
            autoplayChanged.emit(value)
        }
    private val _autoplayed = hashSetOf<String>()
    fun wasAutoplayed(url: String?): Boolean {
        if (url == null) {
            return false
        }
        synchronized(_autoplayed) {
            return _autoplayed.contains(url)
        }
    }
    fun setAutoplayed(url: String?) {
        if (url == null) {
            return
        }
        synchronized(_autoplayed) {
            _autoplayed.add(url)
        }
    }

    val autoplayChanged = Event1<Boolean>()
    var loopVideo : Boolean = false;

    //fork: recovery-error - a player stopped by an error isn't playing (the notification offers Play), unless it waits to resume
    val isPlaying: Boolean get() = _exoplayer?.let { it.player.playWhenReady && (it.player.playerError == null || it.isWaitingForConnection) } ?: false;

    //Queue
    //The queue order, which item is current, shuffle and repeat live in PlayQueue; this class adds the app's
    //queue semantics (types, Watch Later consumption, parking) and the events the UI listens to.
    private val _queue = PlayQueue<IPlatformVideo>({ it.url });
    private var _queueType = TYPE_QUEUE;
    private var _queueName: String? = null;
    private var _queueRemoveOnFinish = false;
    private val _queueStorage = FragmentedStorage.get<QueueStorage>();
    private val _snapshotStorage = FragmentedStorage.get<QueueSnapshotStorage>();
    private val _positionStorage = FragmentedStorage.get<QueuePositionStorage>();
    private var _positionSavedAt = 0L;
    private var _positionDirty = false;
    //fork: queue-stale - the queue and the position are written on their own thread. FragmentedStorageFile.save()
    //launches into the coroutine scope that was current when the file was first loaded (a background worker's, which
    //ends with the worker, or an activity's, which ends with it); every save after that was silently dropped.
    private val _snapshotWriter = DebouncedWriter(SNAPSHOT_DEBOUNCE_MS, { writeSnapshot() }, { Logger.e(TAG, "Failed to save the queue", it) });
    private val _positionWriter = DebouncedWriter(0, { _positionStorage.saveBlocking() }, { Logger.e(TAG, "Failed to save the queue position", it) });
    private var _restoring = false;
    /** The video of the queue restored on start, until the main screen puts it (paused) into the mini-player. */
    private var _restoredVideo: RestoredQueueVideo? = null;
    var queueFocused : Boolean = false
        private set;
    val queueRepeat: Boolean get() = synchronized(_queue) { _queue.repeat };
    val queueShuffle: Boolean get() = synchronized(_queue) { _queue.isShuffled };

    val queueSize: Int get() {
        synchronized(_queue) {
            return _queue.size
        }
    }

    /** A queue exists once something was queued or a list was played; a single tapped video has none. */
    val hasQueue: Boolean get() {
        return queueSize > 0
    }

    val queueName: String get() = _queueName ?: _queueType;

    //Events
    val onVideoChanging = Event1<IPlatformVideo>();
    val onQueueChanged = Event1<Boolean>();
    val onPlayerOpened = Event0();
    val onPlayerClosed = Event0();

    var currentVideo: IPlatformVideo? = null
        private set(value) {
            field = value;
            if (value != null)
                shownVideo = value;
        };
    //fork: queue-stale - what the player shows, part of the saved queue (also a video played outside the queue). Unlike
    //currentVideo it stays when playback ends or a load fails with nothing after it (the player still shows that
    //video); only closing the player clears it.
    private var shownVideo: IPlatformVideo? = null
        set(value) {
            val changed = field?.url != value?.url;
            field = value;
            if (changed && !_restoring)
                _snapshotWriter.request();
        };

    private var _currentPlaylistId: String? = null
    val playlistId: String? get() = if (_queueType == TYPE_PLAYLIST) _currentPlaylistId else null

    init {
        onQueueChanged.subscribe {
            persistLiveQueue()
        }
        restoreQueueFromLastRun()
        //fork: queue-stale - every change of the queue is saved, whichever path makes it (after the restore: restoring
        //is not a change and never writes the old state back)
        _queue.onChanged = { _snapshotWriter.request() }
    }

    fun setCurrentlyPlaying(video: IPlatformVideo?) {
        Log.i(TAG, "setCurrentlyPlaying ${video?.url} (${video?.name})")
        currentVideo = video;
    }


    //Player Status
    fun setPlayerOpen() {
        isOpen = true;
        onPlayerOpened.emit();
    }
    fun setPlayerClosed() {
        Log.i(TAG, "setCurrentlyPlaying (setPlayerClosed) null")
        setCurrentlyPlaying(null);
        shownVideo = null; //fork: queue-stale
        isOpen = false;
        clearQueue();
        flushQueue(); //fork: queue-stale - a deliberately ended queue stays ended, also when the app is killed right after
        onPlayerClosed.emit();
        closeMediaSession();
    }

    fun saveQueueAsPlaylist(name: String){
        val videos = getQueue();
        val playlist = Playlist(name, videos.map { SerializedPlatformVideo.fromVideo(it) });
        StatePlaylists.instance.createOrUpdatePlaylist(playlist);
    }

    //Notifications
    fun hasMediaSession() : Boolean {
        return MediaPlaybackService.getService() != null;
    }
    fun startOrUpdateMediaSession(context: Context, videoUpdated: IPlatformVideoDetails?) {
        MediaPlaybackService.getOrCreateService(context) {
            it.updateMediaSession(videoUpdated);
        };
    }
    fun updateMediaSession(videoUpdated: IPlatformVideoDetails?) {
        MediaPlaybackService.getService()?.updateMediaSession(videoUpdated);
    }
    fun updateMediaSessionPlaybackState(state: Int, pos: Long) {
        MediaPlaybackService.getService()?.updateMediaSessionPlaybackState(state, pos);
    }
    fun closeMediaSession() {
        MediaPlaybackService.getService()?.closeMediaSession();
    }

    //Queue Status
    fun getQueueProgress(): Int {
        synchronized(_queue) {
            return _queue.currentIndex;
        }
    }
    fun getQueueLength() : Int {
        synchronized(_queue) {
            return _queue.size;
        }
    }
    fun isInQueue(id : String) : Boolean {
        synchronized(_queue) {
            return _queue.items.any { it.id.value == id };
        }
    }

    fun isUrlInQueue(url : String) : Boolean {
        synchronized(_queue) {
            return _queue.items.any { it.url == url };
        }
    }

    fun getQueueType() : String {
        return _queueType;
    }
    /** The queue in play order (the shuffled order while shuffled). */
    fun getQueue() : List<IPlatformVideo> {
        synchronized(_queue) {
            return _queue.items;
        }
    }

    fun setQueueType(queueType : String) {
        when(queueType) {
            TYPE_QUEUE -> {
                _queueRemoveOnFinish = false;
            }
            TYPE_WATCHLATER -> {
                _queueRemoveOnFinish = true;
            }
            TYPE_PLAYLIST -> {
                _queueRemoveOnFinish = false;
            }
        }
        _queueType = queueType;
    }

    fun setQueueRepeat(enabled: Boolean) {
        synchronized(_queue) {
            _queue.repeat = enabled;
        }
    }
    fun setQueueShuffle(shuffle: Boolean) {
        synchronized(_queue) {
            _queue.setShuffle(shuffle);
        }
        onQueueChanged.emit(false);
    }

    //Modify Queue
    //Every way of starting a new queue starts from scratch: no shuffle, repeat, name or playlist carried over.
    private fun startQueue(videos: List<IPlatformVideo>, type: String, queueName: String?, startAt: Int, focus: Boolean, shuffle: Boolean) {
        //The queue being replaced stays resumable as "Last Queue"
        parkQueue();
        synchronized(_queue) {
            setQueueType(type);
            _queueName = queueName;
            _currentPlaylistId = null;
            _queue.set(videos, startAt, shuffle);
            queueFocused = focus;
        }
    }
    fun setQueue(videos: List<IPlatformVideo>, type: String, queueName: String? = null, focus: Boolean = false, shuffle: Boolean = false) {
        startQueue(videos, type, queueName, 0, focus, shuffle);
        onQueueChanged.emit(true);
    }
    fun setPlaylist(playlist: Playlist, toPlayIndex: Int = 0, focus: Boolean = false, shuffle: Boolean = false) {
        startQueue(playlist.videos, TYPE_PLAYLIST, playlist.name, toPlayIndex, focus, shuffle);
        _currentPlaylistId = playlist.id
        persistLiveQueue() //fork: queue-stale
        StatePlaylists.instance.didPlay(playlist.id);

        onQueueChanged.emit(true);
    }
    fun setQueueWithPosition(videos: List<IPlatformVideo>, type: String, pos: Int, focus: Boolean = false) {
        //TODO: Implement support for pagination
        startQueue(videos, type, null, if (pos in videos.indices) pos else 0, focus, false);
        onQueueChanged.emit(true);
    }
    /** Applies an order chosen in the queue editor; items that left the queue meanwhile are not brought back. */
    fun setQueueWithExisting(videos: List<IPlatformVideo>, withFocus: Boolean = false) {
        synchronized(_queue) {
            _queue.reorder(videos);
        }
        onQueueChanged.emit(false);
    }

    /** Starts a queue behind the video that is playing, if there is no queue yet. Call while holding the lock. */
    private fun ensureQueueStarted() {
        if (!_queue.isEmpty)
            return;
        setQueueType(TYPE_QUEUE);
        _queueName = null;
        _currentPlaylistId = null;
        _queue.set(listOfNotNull(currentVideo));
    }

    fun addToQueue(video: IPlatformVideo) {
        var didAdd = false;
        synchronized(_queue) {
            if(_queue.contains(video)) {
                return@synchronized;
            }

            ensureQueueStarted();
            didAdd = _queue.addLast(video);
        }
        if(didAdd) {
            onQueueChanged.emit(true);
            StateApp.instance.contextOrNull?.let { context ->
                val name = if (video.name.length > 20) (video.name.subSequence(0, 20).toString() + "...") else video.name;
                UIDialogs.toast(context, context.getString(R.string.queued) + " [$name]", false);
            }
        }
        else
            StateApp.instance.contextOrNull?.let { context ->
                UIDialogs.toast(context, context.getString(R.string.already_queued), false);
            }
    }
    /** Places a video directly after the current one (moving it there if already queued). */
    fun addNextToQueue(video: IPlatformVideo) {
        synchronized(_queue) {
            ensureQueueStarted();
            _queue.addNext(video);
        }
        onQueueChanged.emit(true);
    }
    /**
     * What tapping a video does while a queue exists: it plays right away, slotted in after the video that was
     * playing, and the queue carries on from there. An already queued video is jumped to instead of duplicated.
     */
    fun playNow(video: IPlatformVideo) {
        synchronized(_queue) {
            ensureQueueStarted();
            _queue.playNow(video);
        }
        onQueueChanged.emit(true);
    }
    /**
     * Upstream's entry point for videos opened from outside (links, other apps) while a queue exists. Mapped onto
     * the queue rework: playNow slots it in after the current video (or jumps to it), and the player switches to it.
     */
    fun insertToQueue(video: IPlatformVideo, playNow: Boolean = false) {
        if (!playNow) {
            addNextToQueue(video);
            return;
        }
        val switched = synchronized(_queue) {
            val wasCurrent = _queue.current?.url == video.url;
            ensureQueueStarted();
            _queue.playNow(video);
            !wasCurrent
        }
        onQueueChanged.emit(true);
        if (switched) {
            persistLiveQueue();
            onVideoChanging.emit(video);
        }
    }
    fun moveToFirstInQueue(video: IPlatformVideo) {
        synchronized(_queue) {
            _queue.moveToFirst(video);
        }
        onQueueChanged.emit(false);
    }
    fun moveToLastInQueue(video: IPlatformVideo) {
        synchronized(_queue) {
            _queue.moveToLast(video);
        }
        onQueueChanged.emit(false);
    }

    //fork: queue-select - several videos at once (the queue panel's selection), saved and reported like single moves
    /** Moves [videos] together to [target], in their queue order (see QueueBlockMove). Returns the single moves made. */
    fun moveBlockInQueue(videos: List<IPlatformVideo>, target: BlockTarget): List<BlockStep> {
        val steps = synchronized(_queue) {
            _queue.moveBlock(videos, target);
        }
        if (steps.isNotEmpty())
            onQueueChanged.emit(false);
        return steps;
    }
    /** fork: queue-select-2 - the selection [videos] dropped where [dragged] (the dragged list) has [draggedVideo]. */
    fun dropBlockInQueue(videos: List<IPlatformVideo>, dragged: List<IPlatformVideo>, draggedVideo: IPlatformVideo): List<BlockStep> {
        val steps = synchronized(_queue) {
            _queue.dropBlock(videos, dragged, draggedVideo);
        }
        if (steps.isNotEmpty())
            onQueueChanged.emit(false);
        return steps;
    }
    /** Removes [videos], each as the queue panel's trash button does (the playing one keeps playing). */
    fun removeBlockFromQueue(videos: List<IPlatformVideo>) {
        synchronized(_queue) {
            for (video in videos)
                _queue.remove(video);
        }
        onQueueChanged.emit(false);
    }
    //fork: queue-select end

    fun setQueuePosition(video: IPlatformVideo) {
          synchronized(_queue) {
              if (_queue.current?.url == video.url) {
                  return;
              }
              if (!_queue.jumpTo(video)) {
                  return;
              }
          }
          persistLiveQueue();
          onVideoChanging.emit(video);
    }
    fun getQueuePosition(video: IPlatformVideo): Int {
        synchronized(_queue) {
            return _queue.indexOf(video);
        }
    }
    /** Removing the playing video keeps it playing; the video after it stays next. */
    fun removeFromQueue(video: IPlatformVideo, shouldSwapCurrentItem: Boolean = false) {
        synchronized(_queue) {
            _queue.remove(video);
        }

        onQueueChanged.emit(shouldSwapCurrentItem);
    }
    //fork: subfeed - list commands from the subfeed server change the live queue, never what plays
    /** Places a video at [index] of the queue (moving it there if queued), or right after the playing one when null. */
    fun subfeedPlaceInQueue(video: IPlatformVideo, index: Int?) {
        synchronized(_queue) {
            ensureQueueStarted();
            if (index == null) _queue.addNext(video) else _queue.insertAt(video, index);
        }
        onQueueChanged.emit(false);
    }
    fun subfeedMoveInQueue(video: IPlatformVideo, index: Int): Boolean {
        val moved = synchronized(_queue) { _queue.moveTo(video, index) };
        if (moved)
            onQueueChanged.emit(false);
        return moved;
    }
    /** The queue becomes exactly [videos]; the playing video keeps playing (unlisted when it isn't among them). */
    fun subfeedReplaceQueue(videos: List<IPlatformVideo>) {
        synchronized(_queue) {
            ensureQueueStarted();
            _queue.replaceAll(videos);
        }
        onQueueChanged.emit(false);
    }
    //fork: subfeed end
    /** Clears the queue; a non-empty queue is parked as "Last Queue" first so it can be resumed. */
    fun clearQueue() {
        parkQueue();
        synchronized(_queue) {
            _queue.clear();
            _queueName = null;
            _currentPlaylistId = null;
            setQueueType(TYPE_QUEUE);
        }
        onQueueChanged.emit(false);
    }

    //Queue Parking
    /** Plays the parked "Last Queue" from the video that was playing when it was parked. */
    fun resumeLastQueue(): Boolean {
        val playlist = StatePlaylists.instance.getPlaylist(StatePlaylists.LAST_QUEUE_PLAYLIST_ID) ?: return false;
        if (playlist.videos.isEmpty())
            return false;
        setPlaylist(playlist, _queueStorage.parkedIndex.coerceIn(0, playlist.videos.size - 1), true);
        return true;
    }

    private fun parkQueue() {
        val (videos, index) = synchronized(_queue) { Pair(_queue.items, _queue.currentIndex) };
        if (videos.isEmpty())
            return;
        park(videos.map { SerializedPlatformVideo.fromVideo(it) }, index);
    }

    //The queue that was live when the app last stopped (killed, rebooted, updated) is live again on start, as it was.
    //Nothing is emitted: a restore is not a change (no navigation, no autoplay, nothing reported as changed).
    private fun restoreQueueFromLastRun() {
        _restoring = true;
        try {
            var snapshot = _snapshotStorage.snapshot;
            //418045 and older kept the live queue in QueueStorage: taken over once
            if (_queueStorage.liveVideos.isNotEmpty()) {
                if (snapshot.isEmpty)
                    snapshot = QueueSnapshot(_queueStorage.liveVideos, _queueStorage.liveIndex);
                _queueStorage.liveVideos = listOf();
                _queueStorage.liveIndex = -1;
                _queueStorage.saveBlocking();
                _snapshotStorage.snapshot = snapshot;
                _snapshotStorage.saveBlocking();
            }
            //fork: queue-stale - 418046 could lose its saves, among them the empty queue saved when the queue was
            //ended: its snapshot is the queue parked as "Last Queue" since, so it stays ended (it is in "Last Queue")
            val parked = try { StatePlaylists.instance.getPlaylist(StatePlaylists.LAST_QUEUE_PLAYLIST_ID)?.videos?.map { it.url } } catch (e: Throwable) { null };
            if (snapshot.endedAfterwards(parked, StatePlaylists.LAST_QUEUE_PLAYLIST_ID)) {
                Log.i(TAG, "The saved queue (${snapshot.videos.size} videos, 418046) was ended since (it is the parked Last Queue): not restored.");
                _snapshotStorage.snapshot = QueueSnapshot(writer = QueueSnapshot.WRITER);
                _snapshotStorage.saveBlocking();
                return;
            }
            if (snapshot.isEmpty)
                return;

            val shown = synchronized(_queue) {
                val queueCurrent = snapshot.restoreInto(_queue) { it };
                setQueueType(snapshot.type ?: TYPE_QUEUE);
                _queueName = snapshot.name;
                _currentPlaylistId = snapshot.playlistId;
                //What the player showed: the queue's current video, or the one played outside the queue
                snapshot.playing ?: queueCurrent ?: snapshot.unlistedCurrent
            } ?: return;
            currentVideo = shown;
            val positionMs = _positionStorage.position.positionFor(shown.url);
            _restoredVideo = RestoredQueueVideo(shown, positionMs / 1000);
            Log.i(TAG, "Restored the queue of the last run: ${queueSize} videos, current #${getQueueProgress()}, showing ${shown.url} at ${positionMs / 1000}s (type ${_queueType}, writer ${snapshot.writer}).");
        }
        catch (e: Throwable) {
            Log.e(TAG, "Failed to restore the queue of the last run", e);
            synchronized(_queue) { _queue.clear(); }
            currentVideo = null;
            shownVideo = null;
            _restoredVideo = null;
        }
        finally {
            _restoring = false;
        }
    }

    /** The restored queue's video to show paused in the mini-player, once (null when nothing was restored or it was shown). */
    fun takeRestoredVideo(): RestoredQueueVideo? {
        val restored = _restoredVideo;
        _restoredVideo = null;
        if (restored == null || currentVideo?.url != restored.video.url)
            return null;
        return restored;
    }

    /** Playback progress of the video at [url]; saved at most every few seconds (and by [savePlaybackPosition]). */
    fun notePlaybackPosition(url: String?, positionMs: Long) {
        if (url == null || positionMs < 0)
            return;
        val position = _positionStorage.position;
        if (position.url == url && position.positionMs == positionMs)
            return;
        _positionStorage.position = QueuePosition(url, positionMs);
        _positionDirty = true;
        if (System.currentTimeMillis() - _positionSavedAt >= POSITION_SAVE_INTERVAL_MS)
            savePlaybackPosition();
    }
    /** Saves the noted position now if it changed (the player pausing, the app going to the background). */
    fun savePlaybackPosition() {
        if (!_positionDirty)
            return;
        _positionDirty = false;
        _positionSavedAt = System.currentTimeMillis();
        _positionWriter.request(); //fork: queue-stale - not FragmentedStorageFile.save() (see _snapshotWriter)
    }

    //fork: queue-stale
    /** Writes the queue and the position now if a change waits (the app going to the background, the player closing). */
    fun flushQueue() {
        savePlaybackPosition();
        _snapshotWriter.flush();
        _positionWriter.flush();
    }

    private fun park(videos: List<SerializedPlatformVideo>, index: Int) {
        try {
            val playlist = StatePlaylists.instance.getPlaylist(StatePlaylists.LAST_QUEUE_PLAYLIST_ID)?.apply {
                this.videos.clear()
                this.videos.addAll(videos)
            } ?: Playlist("Last Queue", videos).apply {
                id = StatePlaylists.LAST_QUEUE_PLAYLIST_ID
            }
            //Device-local, so not synced
            StatePlaylists.instance.createOrUpdatePlaylist(playlist, false)
            _queueStorage.parkedIndex = index.coerceAtLeast(0);
            _queueStorage.saveBlocking();
        }
        catch (e: Throwable) {
            Logger.e(TAG, "Failed to park the queue", e);
        }
    }

    //fork: queue-stale - saving is debounced: the queue as it is when the write runs is what is written
    private fun persistLiveQueue() {
        _snapshotWriter.request();
    }

    private fun writeSnapshot() {
        val snapshot = synchronized(_queue) {
            QueueSnapshot.capture(_queue, { SerializedPlatformVideo.fromVideo(it) }, _queueType, _queueName, _currentPlaylistId, shownVideo, { it.url })
        };
        _snapshotStorage.snapshot = snapshot;
        _snapshotStorage.saveBlocking();
        Log.i(TAG, "Saved the queue: ${snapshot.videos.size} videos, current #${snapshot.index}${snapshot.playing?.let { ", playing ${it.url} outside the queue" } ?: ""}");
    }

    //Queue Nav
    fun getCurrentQueueItem(adjustIfNegative: Boolean = true) : IPlatformVideo? {
        synchronized(_queue) {
            return _queue.current ?: if (adjustIfNegative) _queue.items.firstOrNull() else null;
        }
    }

    /***
     * Checks what the prev queue item would without consuming it.
     * @param forceLoop If start of queue should be ignored and loop around to end without queueRepeat being true
     */
    fun getPrevQueueItem(forceLoop: Boolean = false) : IPlatformVideo? {
        synchronized(_queue) {
            return _queue.peekPrevious(forceLoop || _queue.repeat);
        }
    }
    /***
     * Checks what the next queue item would without consuming it.
     * @param forceLoop If end of queue should be ignored and loop around to start without queueRepeat being true
     */
    fun getNextQueueItem(forceLoop: Boolean = false) : IPlatformVideo? {
        synchronized(_queue) {
            return _queue.peekNext(forceLoop || _queue.repeat);
        }
    }
    fun restartQueue() : IPlatformVideo? {
        val first = synchronized(_queue) {
            val first = _queue.items.firstOrNull() ?: return null;
            _queue.jumpTo(first);
            first
        }
        persistLiveQueue();
        return first;
    }

    //The queue's current item is only consumed when it is what actually played (not e.g. a video opened by url)
    private fun shouldConsumeCurrent(withoutRemoval: Boolean): Boolean =
        _queueRemoveOnFinish && !withoutRemoval && _queue.current?.url == currentVideo?.url;

    /***
     * Triggers the next queue item, removing it depending on the queue type, should ONLY be used if you're directly consuming this item
     * @param withoutRemoval Prevents the removal behavior of certain playlists, should be true for manual user actions like next
     * @param bypassVideoLoop Bypasses any single-video-looping behavior, should be true for manual user actions like next
     * @param playingVideo The video in the player, looped when looping is on (currentVideo is cleared when a video ends without a next item)
     */
    fun nextQueueItem(withoutRemoval: Boolean = false, bypassVideoLoop: Boolean = false, playingVideo: IPlatformVideo? = null) : IPlatformVideo? {
        if(loopVideo && !bypassVideoLoop) {
            return playingVideo ?: currentVideo;
        }

        val next = synchronized(_queue) {
            if (_queue.isEmpty) {
                return null;
            }
            _queue.advance(_queue.repeat, shouldConsumeCurrent(withoutRemoval))
        }
        persistLiveQueue();
        return next;
    }

    /***
     * Triggers the prev queue item, removing it depending on the queue type
     * @param withoutRemoval Prevents the removal behavior of certain playlists, should be true for manual user actions like next
     */
    fun prevQueueItem(withoutRemoval: Boolean = false) : IPlatformVideo? {
        val previous = synchronized(_queue) {
            if (_queue.isEmpty) {
                return null;
            }
            _queue.goBack(true, shouldConsumeCurrent(withoutRemoval))
        }
        persistLiveQueue();
        return previous;
    }

    fun replaceQueuePlaceholder(placeholder: PlatformVideoPlaceholder, video: IPlatformVideoDetails) {
        val replaced = synchronized(_queue) {
            _queue.replace(placeholder, video)
        }
        if (replaced) {
            persistLiveQueue()
            onQueueChanged.emit(false)
        }
    }

    //Player Initialization
    fun getPlayerOrCreate(context: Context) : PlayerManager {
        if(_exoplayer == null) {
            val player = createExoPlayer(context);
            _exoplayer = PlayerManager(player);
        }
        return _exoplayer!!;
    }
    fun getThumbnailPlayerOrCreate(context: Context) : PlayerManager {
        if(_thumbnailExoPlayer == null) {
            val player = createExoPlayer(context);
            _thumbnailExoPlayer = PlayerManager(player);
        }
        return _thumbnailExoPlayer!!;
    }
    fun getShortPlayerOrCreate(context: Context) : PlayerManager {
        if(_shortExoPlayer == null) {
            val player = createExoPlayer(context);
            _shortExoPlayer = PlayerManager(player);
        }
        return _shortExoPlayer!!;
    }

    @OptIn(UnstableApi::class)
    private fun createExoPlayer(context : Context): ExoPlayer {
        return ExoPlayer.Builder(context)
            .setRenderersFactory(
                object : DefaultRenderersFactory(context) {
                    override fun buildTextRenderers(
                        context: Context,
                        output: TextOutput,
                        outputLooper: Looper,
                        extensionRendererMode: Int,
                        out: java.util.ArrayList<Renderer>
                    ) {
                        super.buildTextRenderers(
                            context,
                            output,
                            outputLooper,
                            extensionRendererMode,
                            out
                        )
                        (Iterables.getLast<Renderer?>(out) as TextRenderer)
                            .experimentalSetLegacyDecodingEnabled(true)
                    }
                })
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(context)
                    .experimentalParseSubtitlesDuringExtraction(false)
            )
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setAllocator(DefaultAllocator(true, BUFFER_SIZE))
                    .setBufferDurationsMs(
                        MIN_BUFFER_DURATION,
                        MAX_BUFFER_DURATION,
                        MIN_PLAYBACK_START_BUFFER,
                        MIN_PLAYBACK_RESUME_BUFFER
                    )
                    .setTargetBufferBytes(-1)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build())
            .setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT)
            .build();
    }

    fun dispose(){
        flushQueue(); //fork: queue-stale - the next StatePlayer of this process restores what this one saved
        val player = _exoplayer;
        val thumbPlayer = _thumbnailExoPlayer;
        val shortPlayer = _shortExoPlayer
        _exoplayer = null;
        _thumbnailExoPlayer = null;
        _shortExoPlayer = null
        player?.release();
        thumbPlayer?.release();
        shortPlayer?.release()
    }


    companion object {
        val TAG = "PlayerState";
        val TYPE_QUEUE = "Queue";
        val TYPE_PLAYLIST = "Playlist";
        val TYPE_WATCHLATER = "Watch Later";
        private const val POSITION_SAVE_INTERVAL_MS = 5000L;
        private const val SNAPSHOT_DEBOUNCE_MS = 500L;

        private var _instance : StatePlayer? = null;
        val instance : StatePlayer
            get(){
            if(_instance == null)
                _instance = StatePlayer();
            return _instance!!;
        };

        fun dispose(){
            val instance = _instance;
            _instance = null;
            instance?.dispose();
            Logger.i(TAG, "Disposed StatePlayer");
        }
    }
}
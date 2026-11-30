package com.futo.platformplayer.subfeed

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.futo.platformplayer.BuildConfig
import com.futo.platformplayer.api.media.models.video.IPlatformVideo
import com.futo.platformplayer.api.media.models.video.SerializedPlatformVideo
import com.futo.platformplayer.logging.Logger
import com.futo.platformplayer.models.Playlist
import com.futo.platformplayer.states.StateApp
import com.futo.platformplayer.states.StatePlatform
import com.futo.platformplayer.states.StatePlayer
import com.futo.platformplayer.states.StatePlaylists
import com.futo.platformplayer.stores.FragmentedStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.time.OffsetDateTime

/**
 * The explicit command path (subfeed 0.4.0): Ciel manages Justus's lists on his behalf. Justus: "I need you to be able
 * to manage my queue on my behalf". Separate from the bridge's sync, which stays read only: only commands the server
 * hands out (GET /api/v1/lists/commands/pending) change anything here, through Grayjay's own state classes, at once and
 * without asking (no caps, no confirmation, no delay).
 *
 *  - While the app is in the foreground a long-poll loop (wait=50 s) picks a command up within moments; it stops when
 *    the app goes to the background. Coming back to the foreground fetches at once.
 *  - In the background the 15-minute subfeed work applies pending commands too (SubfeedBridge.backgroundTick).
 *  - Before the first command of a batch the local backup is written (as before any restore), so it can be restored.
 *  - "queue" is the live play queue while the player is open: changed while playing, what plays never changes (a
 *    removed playing video keeps playing, as Grayjay's own removal does); with the player closed it is the parked
 *    "Last Queue" that Resume plays. Watch Later and playlists through StatePlaylists, as a user change (synced to
 *    Grayjay's other devices).
 *  - Each command is reported (applied with what it changed, or failed with the reason), the lists are uploaded
 *    (PUT /lists/state), and a notification says what happened, with Undo for the batch.
 */
class CommandApplier {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val applyMutex = Mutex()
    private var _loop: Job? = null
    private var _lastStateHash: Int? = null
    /** Each command's videos once resolved (command id -> videos), for the process's lifetime; the newest kept. */
    private val _resolved = object : LinkedHashMap<Long, List<SerializedPlatformVideo>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<SerializedPlatformVideo>>?) = size > RESOLVED_KEPT
    }

    private fun context(fallback: Context? = null): Context? = fallback?.applicationContext ?: StateApp.instance.contextOrNull?.applicationContext

    //region Lifecycle
    /** The app came to the foreground: fetch now and keep long-polling while it stays there. */
    fun onForeground(ctx: Context) {
        try {
            if (!SubfeedStore.state(ctx).enabled)
                return
            if (_loop?.isActive == true)
                return
            val app = ctx.applicationContext
            _loop = scope.launch { loop(app) }
        } catch (e: Throwable) {
            Logger.e(TAG, "Starting the command loop failed", e)
        }
    }

    /** The app went to the background: the long-poll stops (the periodic subfeed work takes over). */
    fun onBackground() {
        _loop?.cancel()
        _loop = null
    }

    val looping: Boolean get() = _loop?.isActive == true

    private suspend fun loop(ctx: Context) {
        var backoff = MIN_BACKOFF_MS
        while (scope.isActive) {
            if (!SubfeedStore.state(ctx).enabled)
                return
            try {
                applyPending(ctx, LONG_POLL_S)
                backoff = MIN_BACKOFF_MS
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Logger.i(TAG, "Commands: server not reachable (${e.message})")
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
            } catch (e: Throwable) {
                Logger.w(TAG, "Commands: ${e.javaClass.simpleName}: ${e.message}")
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
            }
        }
    }
    //endregion

    //region Fetch, apply, report
    /**
     * Asks for pending commands (waiting up to [waitS] seconds for one), applies them in order, reports each, uploads
     * the lists when they changed. Returns the number of commands handled. Throws when the server can't be asked.
     */
    suspend fun applyPending(ctx: Context, waitS: Int): Int {
        val state = SubfeedStore.state(ctx)
        if (!state.enabled)
            return 0
        val client = SubfeedClient(state.serverUrl)
        val response = withContext(Dispatchers.IO) { client.get(SubfeedClient.LIST_COMMANDS_PENDING + "?wait=$waitS") }
        if (!response.ok)
            throw IllegalStateException("pending commands: HTTP ${response.code} ${response.body.take(200)}")
        val commands = SubfeedJson.items(response.json(), "commands").mapNotNull { ListCommand.parse(it) }
        //Applying runs in the applier's own scope, not the caller's: the app going to the background cancels only the
        //waiting long-poll, a batch that has started is finished (and reported). applyMutex and the handled/reported
        //bookkeeping keep a second fetch of the same commands from applying them twice.
        val work = scope.async {
            try {
                applyMutex.withLock {
                    if (commands.isNotEmpty())
                        applyBatch(ctx, client, commands)
                    uploadStateIfChanged(ctx, client)
                    commands.size
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.w(TAG, "Commands: applying failed: ${e.javaClass.simpleName}: ${e.message}")
                throw e
            }
        }
        return work.await()
    }

    private suspend fun applyBatch(ctx: Context, client: SubfeedClient, commands: List<ListCommand>) {
        //A report that didn't reach the server (its answer lost): sent again, never applied twice
        //A command handled already (a second fetch raced the first one's report): never applied twice either
        val stored = SubfeedStore.state(ctx).commandReports
        val handled = SubfeedStore.state(ctx).handledCommands.toHashSet()
        val fresh = commands.filter { it.id.toString() !in stored && it.id !in handled }
        if (fresh.isNotEmpty()) {
            //Protection first, as before a restore: the state before the batch, restorable from the settings
            val file = withContext(Dispatchers.IO) { SubfeedBridge.instance.writeBackup(ctx, "before-commands") }
            Logger.i(TAG, "Commands: ${fresh.size} to apply (#${fresh.joinToString { it.id.toString() }}), backup ${file.name}")
        }
        val applied = mutableListOf<ListCommand>()
        val failed = mutableListOf<Pair<ListCommand, String>>()
        for (command in fresh) {
            val report = try {
                val result = applyOne(command)
                applied.add(command)
                buildJsonObject { put("id", command.id); put("state", "applied"); put("result", result) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: CommandFailure) {
                failed.add(command to (e.message ?: "failed"))
                buildJsonObject { put("id", command.id); put("state", "failed"); put("reason", e.message ?: "failed") }
            } catch (e: Throwable) {
                Logger.e(TAG, "Command #${command.id} failed", e)
                val reason = "${e.javaClass.simpleName}: ${e.message}"
                failed.add(command to reason)
                buildJsonObject { put("id", command.id); put("state", "failed"); put("reason", reason.take(1900)) }
            }
            //Kept until the server has it: a lost answer is reported again instead of applying again
            SubfeedStore.update(ctx) {
                it.commandReports = it.commandReports + (command.id.toString() to report.toString())
                it.handledCommands = (it.handledCommands + command.id).takeLast(HANDLED_KEPT)
            }
            Logger.i(TAG, "Command #${command.id} ${command.list} ${command.op}: ${report["state"]}")
        }
        sendReports(ctx, client, commands.map { it.id.toString() }.toSet())
        if (fresh.isNotEmpty())
            notifyBatch(ctx, applied, failed)
    }

    private fun sendReports(ctx: Context, client: SubfeedClient, ids: Set<String>) {
        val reports = SubfeedStore.state(ctx).commandReports.filterKeys { it in ids }
        if (reports.isEmpty())
            return
        val response = client.post(SubfeedClient.LIST_COMMAND_RESULTS, JsonObject(mapOf(
            "results" to JsonArray(reports.values.map { Json.parseToJsonElement(it) }))))
        if (response.ok || response.code in 400..499 && response.code != 408 && response.code != 429)
            SubfeedStore.update(ctx) { it.commandReports = it.commandReports - reports.keys }
        if (!response.ok)
            Logger.w(TAG, "Reporting commands: HTTP ${response.code} ${response.body.take(200)}")
    }

    /** Applies one command; the report for the server's undo. CommandFailure: can't be applied (with the reason). */
    private suspend fun applyOne(c: ListCommand): JsonObject {
        //Looking a video up may take the network: done before, off the main thread
        val videos = withContext(Dispatchers.IO) { resolveVideos(c) }
        return withContext(Dispatchers.Main) {
            when {
                c.list == "queue" -> if (hasLiveQueue()) applyLiveQueue(c, videos) else applyParkedQueue(c, videos)
                c.list == "watch_later" -> applyWatchLater(c, videos)
                c.playlistRef != null -> applyPlaylist(c, videos)
                else -> throw CommandFailure("unknown list ${c.list}")
            }
        }
    }
    //endregion

    /** Something plays or a queue exists (closing the player parks the queue and clears both). */
    private fun hasLiveQueue(): Boolean = StatePlayer.instance.let { it.currentVideo != null || it.hasQueue }

    //region Videos
    /**
     * The videos an add / clear-and-set / create brings, in order (Grayjay's own object where one is known; what the
     * server says about a video at once; a plugin lookup only for an entry without a title, several at a time). Kept
     * per command for the process's lifetime: a batch applied again (an interruption) does not look anything up again.
     */
    private suspend fun resolveVideos(c: ListCommand): List<SerializedPlatformVideo> {
        val entries = when (c.op) {
            "add" -> listOf(c.entry)
            "clear-and-set", "create" -> c.entries
            else -> return listOf()
        }
        synchronized(_resolved) { _resolved[c.id] }?.let { return it }
        val library = lazy { libraryIndex() }
        val videos = EntryResolver(
            whole = { SubfeedJson.toVideo(it) },
            known = { library.value[SubfeedUrls.normalize(it)] },
            described = { SubfeedJson.toVideo(withThumbnail(it)) },
            lookup = { url -> lookUp(url) },
            bare = { SubfeedJson.toVideo(withThumbnail(it)) ?: SubfeedJson.toVideo(JsonObject(withThumbnail(it) + mapOf("title" to JsonPrimitive(SubfeedJson.str(it, "url")!!))))!! },
            onLookupFailed = { url, e ->
                if (e is kotlinx.coroutines.TimeoutCancellationException) Logger.i(TAG, "Looking up $url timed out")
                else Logger.i(TAG, "Looking up $url failed: ${e.message}")
            }
        ).resolve(entries)
        synchronized(_resolved) { _resolved[c.id] = videos }
        return videos
    }

    /** Looked up by the source plugin, as Grayjay does for a pasted link; null when no source knows the URL. */
    private suspend fun lookUp(url: String): SerializedPlatformVideo? {
        if (!StatePlatform.instance.hasEnabledContentClient(url))
            return null
        val details = StatePlatform.instance.getContentDetails(url).await()
        return if (details is IPlatformVideo) SerializedPlatformVideo.fromVideo(details) else null
    }

    /** A YouTube entry without a thumbnail gets the one derived from its id (no lookup), so it doesn't look empty. */
    private fun withThumbnail(entry: JsonObject): JsonObject {
        if (SubfeedJson.str(entry, "thumbnail") != null)
            return entry
        val thumbnail = SubfeedJson.str(entry, "url")?.let { SubfeedUrls.thumbnail(it) } ?: return entry
        return JsonObject(entry + mapOf("thumbnail" to JsonPrimitive(thumbnail)))
    }

    /** The videos in the library already (the queue, Watch Later, the playlists; the first one found per URL). */
    private fun libraryIndex(): Map<String, SerializedPlatformVideo> {
        val index = HashMap<String, SerializedPlatformVideo>()
        for (v in StatePlayer.instance.getQueue())
            index.putIfAbsent(SubfeedUrls.normalize(v.url), SerializedPlatformVideo.fromVideo(v))
        for (v in StatePlaylists.instance.getWatchLater())
            index.putIfAbsent(SubfeedUrls.normalize(v.url), v)
        for (p in StatePlaylists.instance.getPlaylists())
            for (v in p.videos)
                index.putIfAbsent(SubfeedUrls.normalize(v.url), v)
        return index
    }

    private val edit = ListEdit<SerializedPlatformVideo>({ SubfeedUrls.normalize(it.url) }, { SubfeedJson.video(it) })

    private fun url(c: ListCommand): String = c.url ?: throw CommandFailure("${c.op} needs a url")
    private fun to(c: ListCommand): Int = (c.args["to"] as? JsonPrimitive)?.intOrNull ?: throw CommandFailure("move needs to")
    //endregion

    //region The lists (main thread)
    private fun applyWatchLater(c: ListCommand, videos: List<SerializedPlatformVideo>): JsonObject {
        val current = StatePlaylists.instance.getWatchLater()
        val isNew = c.op == "add" && edit.indexOf(current, videos[0].url) < 0
        val outcome = when (c.op) {
            "add" -> edit.add(current, videos[0], c.position)
            "remove" -> edit.remove(current, url(c), "Watch Later")
            "move" -> edit.move(current, url(c), to(c), "Watch Later")
            "clear-and-set" -> edit.set(current, videos)
            else -> throw CommandFailure("${c.op} is for a playlist")
        }
        StatePlaylists.instance.updateWatchLater(ArrayList(outcome.items), true)
        if (isNew)
            StatePlaylists.instance.setWatchLaterAddTime(videos[0].url, OffsetDateTime.now())
        return outcome.report
    }

    private fun userPlaylists(): List<Playlist> = StatePlaylists.instance.getPlaylists().filter { it.id != StatePlaylists.LAST_QUEUE_PLAYLIST_ID }

    private fun applyPlaylist(c: ListCommand, videos: List<SerializedPlatformVideo>): JsonObject {
        val ref = c.playlistRef!!
        if (c.op == "create") {
            val name = SubfeedJson.str(c.args, "name") ?: ref
            val id = SubfeedJson.str(c.args, "id")
            if (id != null && StatePlaylists.instance.getPlaylist(id) != null)
                throw CommandFailure("a playlist with id $id exists")
            val seen = hashSetOf<String>()
            val playlist = if (id != null) Playlist(id, name, videos.filter { seen.add(SubfeedUrls.normalize(it.url)) })
                else Playlist(name, videos.filter { seen.add(SubfeedUrls.normalize(it.url)) })
            StatePlaylists.instance.createOrUpdatePlaylist(playlist, true)
            return buildJsonObject { put("changed", true); put("id", playlist.id); put("name", name) }
        }
        val id = PlaylistRefs.resolve(ref, userPlaylists().map { PlaylistName(it.id, it.name) })
        val playlist = StatePlaylists.instance.getPlaylist(id) ?: throw CommandFailure("no playlist \"$ref\"")
        val what = "playlist \"${playlist.name}\""
        when (c.op) {
            "rename" -> {
                val old = playlist.name
                val name = SubfeedJson.str(c.args, "name") ?: throw CommandFailure("rename needs name")
                playlist.name = name
                StatePlaylists.instance.createOrUpdatePlaylist(playlist, true)
                return buildJsonObject { put("changed", old != name); put("id", id); put("old_name", old) }
            }
            "delete" -> {
                val report = buildJsonObject {
                    put("changed", true)
                    put("id", id)
                    put("playlist", buildJsonObject {
                        put("id", id); put("name", playlist.name); put("items", JsonArray(playlist.videos.map { SubfeedJson.video(it) }))
                    })
                }
                StatePlaylists.instance.removePlaylist(playlist, true)
                return report
            }
        }
        val outcome = when (c.op) {
            "add" -> edit.add(playlist.videos, videos[0], c.position)
            "remove" -> edit.remove(playlist.videos, url(c), what)
            "move" -> edit.move(playlist.videos, url(c), to(c), what)
            "clear-and-set" -> edit.set(playlist.videos, videos)
            else -> throw CommandFailure("unknown op ${c.op}")
        }
        playlist.videos = ArrayList(outcome.items)
        StatePlaylists.instance.createOrUpdatePlaylist(playlist, true)
        return JsonObject(outcome.report + mapOf("id" to JsonPrimitive(id)))
    }

    /** The player is closed: the queue is the parked "Last Queue" (what Resume plays). Device-local, as parking is. */
    private fun applyParkedQueue(c: ListCommand, videos: List<SerializedPlatformVideo>): JsonObject {
        val parked = StatePlaylists.instance.getPlaylist(StatePlaylists.LAST_QUEUE_PLAYLIST_ID)
            ?: Playlist(StatePlaylists.LAST_QUEUE_PLAYLIST_ID, "Last Queue", listOf())
        val outcome = when (c.op) {
            "add" -> edit.add(parked.videos, videos[0], c.position)
            "remove" -> edit.remove(parked.videos, url(c), "the queue")
            "move" -> edit.move(parked.videos, url(c), to(c), "the queue")
            "clear-and-set" -> edit.set(parked.videos, videos)
            else -> throw CommandFailure("${c.op} is for a playlist")
        }
        parked.videos = ArrayList(outcome.items)
        StatePlaylists.instance.createOrUpdatePlaylist(parked, false)
        return JsonObject(outcome.report + mapOf("target" to JsonPrimitive("parked")))
    }

    /** The player is open: the live queue, changed while it plays; what plays never changes. */
    private fun applyLiveQueue(c: ListCommand, videos: List<SerializedPlatformVideo>): JsonObject {
        val player = StatePlayer.instance
        fun queue() = player.getQueue()
        fun find(url: String): IPlatformVideo? = SubfeedUrls.normalize(url).let { k -> queue().firstOrNull { SubfeedUrls.normalize(it.url) == k } }
        fun indexOf(url: String) = SubfeedUrls.normalize(url).let { k -> queue().indexOfFirst { SubfeedUrls.normalize(it.url) == k } }
        val playing = player.currentVideo?.url?.let { SubfeedUrls.normalize(it) }
        val report = when (c.op) {
            "add" -> {
                val video = videos[0]
                val existing = find(video.url)
                val prior = indexOf(video.url)
                val rest = queue().filter { SubfeedUrls.normalize(it.url) != SubfeedUrls.normalize(video.url) }
                val playingAt = rest.indexOfFirst { SubfeedUrls.normalize(it.url) == playing }
                val index: Int? = when (val p = c.position) {
                    Position.Next -> if (playingAt >= 0) playingAt + 1 else if (rest.isEmpty()) 0 else null
                    else -> p.index(rest.size)
                }
                player.subfeedPlaceInQueue(existing ?: video, index)
                val now = indexOf(video.url)
                buildJsonObject {
                    put("changed", prior != now)
                    put("prior_index", if (prior >= 0) JsonPrimitive(prior) else kotlinx.serialization.json.JsonNull)
                    put("index", now)
                }
            }
            "remove" -> {
                val target = find(url(c)) ?: throw CommandFailure("not in the queue: ${url(c)}")
                val index = indexOf(url(c))
                player.removeFromQueue(target)
                buildJsonObject {
                    put("changed", true)
                    put("index", index)
                    put("item", SubfeedJson.video(SerializedPlatformVideo.fromVideo(target)))
                    put("was_playing", SubfeedUrls.normalize(target.url) == playing)
                }
            }
            "move" -> {
                val target = find(url(c)) ?: throw CommandFailure("not in the queue: ${url(c)}")
                val from = indexOf(url(c))
                player.subfeedMoveInQueue(target, to(c))
                val now = indexOf(url(c))
                buildJsonObject { put("changed", from != now); put("from_index", from); put("index", now) }
            }
            "clear-and-set" -> {
                val before = queue()
                val keep = before.associateBy { SubfeedUrls.normalize(it.url) }
                player.subfeedReplaceQueue(videos.map { keep[SubfeedUrls.normalize(it.url)] ?: it })
                buildJsonObject {
                    put("changed", before.map { SubfeedUrls.normalize(it.url) } != queue().map { SubfeedUrls.normalize(it.url) })
                    put("before", JsonArray(before.map { SubfeedJson.video(SerializedPlatformVideo.fromVideo(it)) }))
                }
            }
            else -> throw CommandFailure("${c.op} is for a playlist")
        }
        return JsonObject(report + mapOf("target" to JsonPrimitive("live")))
    }
    //endregion

    //region The lists for Ciel (PUT /lists/state)
    private fun compact(v: IPlatformVideo): JsonObject = buildJsonObject {
        put("url", v.url)
        put("title", v.name)
        put("channel", v.author.name)
        put("duration_s", v.duration)
    }

    /** The play queue (live or parked), Watch Later and the playlists, in order. */
    fun buildState(): JsonObject {
        val player = StatePlayer.instance
        //Watch Later stores additions asynchronously while its order is set at once: wait (briefly) until they agree
        for (attempt in 0 until 20) {
            if (StatePlaylists.instance.getWatchLater().map { it.url }.toHashSet() == StatePlaylists.instance.getWatchLaterOrdering().toHashSet())
                break
            Thread.sleep(250)
        }
        val queue = if (hasLiveQueue()) buildJsonObject {
            put("live", true)
            put("type", player.getQueueType())
            put("name", player.queueName)
            put("current_index", player.getQueueProgress())
            put("playing", player.currentVideo?.let { compact(it) } ?: kotlinx.serialization.json.JsonNull)
            put("items", JsonArray(player.getQueue().map { compact(it) }))
        } else buildJsonObject {
            put("live", false)
            put("parked", true)
            put("items", JsonArray((StatePlaylists.instance.getPlaylist(StatePlaylists.LAST_QUEUE_PLAYLIST_ID)?.videos ?: listOf()).map { compact(it) }))
        }
        return buildJsonObject {
            put("queue", queue)
            put("watch_later", buildJsonObject { put("items", JsonArray(StatePlaylists.instance.getWatchLater().map { compact(it) })) })
            put("playlists", JsonArray(userPlaylists().map { p ->
                buildJsonObject { put("id", p.id); put("name", p.name); put("items", JsonArray(p.videos.map { compact(it) })) }
            }))
        }
    }

    private fun uploadStateIfChanged(ctx: Context, client: SubfeedClient) {
        val state = buildState()
        val hash = state.toString().hashCode()
        if (hash == _lastStateHash)
            return
        val response = client.put(SubfeedClient.LIST_STATE, JsonObject(state + mapOf(
            "taken_at" to JsonPrimitive(SubfeedJson.isoNow()),
            "app_version" to JsonPrimitive(BuildConfig.VERSION_NAME))))
        if (response.ok)
            _lastStateHash = hash
        else
            Logger.w(TAG, "Uploading the lists: HTTP ${response.code}")
    }
    //endregion

    //region Notification and undo
    private fun notifyBatch(ctx: Context, applied: List<ListCommand>, failed: List<Pair<ListCommand, String>>) {
        try {
            val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "subfeed: changes by Ciel", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "What Ciel changed in the queue, Watch Later or a playlist, with Undo"
            })
            val all = applied + failed.map { it.first }
            val title = CommandSummary.title(all)
            val text = CommandSummary.text(applied, failed)
            val notificationId = NOTIFICATION_BASE + (all.minOf { it.id } % 1000).toInt()
            val builder = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(com.futo.platformplayer.R.drawable.foreground)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
            val undoable = applied.filter { !it.by.startsWith("undo") }.map { it.id }
            if (undoable.isNotEmpty()) {
                val intent = Intent(ctx, CommandUndoReceiver::class.java)
                    .putExtra(CommandUndoReceiver.EXTRA_IDS, undoable.toLongArray())
                    .putExtra(CommandUndoReceiver.EXTRA_NOTIFICATION, notificationId)
                val pending = PendingIntent.getBroadcast(ctx, notificationId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                builder.addAction(0, "Undo", pending)
            }
            manager.notify(notificationId, builder.build())
        } catch (e: Throwable) {
            Logger.w(TAG, "Notification failed: ${e.message}")
        }
    }

    /** The notification's Undo: the server queues the inverses (newest first), then they are applied like any command. */
    suspend fun undo(ctx: Context, ids: List<Long>) {
        val state = SubfeedStore.state(ctx)
        val response = withContext(Dispatchers.IO) {
            SubfeedClient(state.serverUrl).post(SubfeedClient.LIST_COMMANDS_UNDO, JsonObject(mapOf("ids" to JsonArray(ids.map { JsonPrimitive(it) }))))
        }
        if (!response.ok)
            throw IllegalStateException("undo: HTTP ${response.code} ${response.body.take(200)}")
        Logger.i(TAG, "Undo of #${ids.joinToString()} queued")
    }
    //endregion

    companion object {
        private const val TAG = "SubfeedCommands"
        const val LONG_POLL_S = 50
        private const val MIN_BACKOFF_MS = 2_000L
        private const val MAX_BACKOFF_MS = 60_000L
        private const val RESOLVED_KEPT = 200
        const val CHANNEL = "subfeedCommands"
        const val NOTIFICATION_BASE = 79000
        private const val HANDLED_KEPT = 500

        private var _instance: CommandApplier? = null
        val instance: CommandApplier
            @Synchronized get() = _instance ?: CommandApplier().also { _instance = it }
    }
}

/** The notification's Undo button. */
class CommandUndoReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ids = intent.getLongArrayExtra(EXTRA_IDS)?.toList() ?: return
        val notification = intent.getIntExtra(EXTRA_NOTIFICATION, -1)
        if (notification >= 0)
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(notification)
        //The request and the applying in a worker: it outlives this receiver and starts the app's state if needed
        WorkManager.getInstance(context).enqueue(OneTimeWorkRequestBuilder<SubfeedCommandWorker>()
            .setInputData(workDataOf(SubfeedCommandWorker.UNDO_IDS to ids.toLongArray())).build())
    }

    companion object {
        const val EXTRA_IDS = "ids"
        const val EXTRA_NOTIFICATION = "notification"
    }
}

/** Posts an undo (if given), then applies whatever is pending, with the app's state loaded as the periodic work does. */
class SubfeedCommandWorker(private val appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val ids = inputData.getLongArray(UNDO_IDS)?.toList() ?: listOf()
        return try {
            if (ids.isNotEmpty())
                CommandApplier.instance.undo(appContext, ids)
            if (CommandApplier.instance.looping)
                return Result.success()       //the open app's long-poll picks the inverses up at once
            if (StateApp.instance.contextOrNull != null && FragmentedStorage.isInitialized)
                CommandApplier.instance.applyPending(appContext, 0)
            else
                StateApp.instance.startBackground(appContext, true, false) { CommandApplier.instance.applyPending(appContext, 0) }
            Result.success()
        } catch (e: IOException) {
            Logger.i("SubfeedCommands", "Undo: server not reachable (${e.message}), retrying")
            Result.retry()
        } catch (e: Throwable) {
            Logger.e("SubfeedCommands", "Undo failed", e)
            Result.failure()
        }
    }

    companion object {
        const val UNDO_IDS = "undo_ids"
    }
}

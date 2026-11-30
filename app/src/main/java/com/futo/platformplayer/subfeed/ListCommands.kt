package com.futo.platformplayer.subfeed

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * A list command from the subfeed server (GET /api/v1/lists/commands/pending): Ciel changing one of Grayjay's lists on
 * Justus's behalf. [list] is "queue", "watch_later" or "playlist:<name or id>"; [op] add | remove | move |
 * clear-and-set | create | rename | delete. See the server's README ("List commands").
 */
data class ListCommand(val id: Long, val list: String, val op: String, val args: JsonObject, val by: String) {
    val url: String? get() = SubfeedJson.str(args, "url")
    val playlistRef: String? get() = if (list.startsWith(PLAYLIST)) list.removePrefix(PLAYLIST) else null

    /** Where an add goes. */
    val position: Position get() {
        val p = args["position"] as? JsonPrimitive
        p?.intOrNull?.let { return Position.At(it) }
        return when (p?.contentOrNull) {
            "top" -> Position.Top
            "next" -> Position.Next
            else -> Position.Bottom
        }
    }

    /** The entries of a clear-and-set or create, in order (url plus whatever metadata came with it). */
    val entries: List<JsonObject> get() = (args["urls"] as? JsonArray)?.mapNotNull {
        when (it) {
            is JsonObject -> it
            is JsonPrimitive -> it.contentOrNull?.let { u -> JsonObject(mapOf("url" to JsonPrimitive(u))) }
            else -> null
        }
    } ?: listOf()

    /** An add's entry: its url with the metadata the server or an undo gave it (title, channel, Grayjay's object). */
    val entry: JsonObject get() = JsonObject(((args["item"] as? JsonObject) ?: JsonObject(mapOf())) + mapOf("url" to (args["url"] ?: JsonNull)))

    companion object {
        const val PLAYLIST = "playlist:"

        fun parse(json: JsonElement?): ListCommand? {
            val o = json as? JsonObject ?: return null
            val id = SubfeedJson.long(o, "id") ?: return null
            return ListCommand(id, SubfeedJson.str(o, "list") ?: return null, SubfeedJson.str(o, "op") ?: return null,
                o["args"] as? JsonObject ?: JsonObject(mapOf()), SubfeedJson.str(o, "by") ?: "")
        }
    }
}

sealed class Position {
    object Top : Position()
    object Bottom : Position()
    /** Right after the playing video (the queue); the top of any other list. */
    object Next : Position()
    data class At(val index: Int) : Position()

    /** The index in a list of [size] items (the item itself not counted); [next] is where "next" goes there. */
    fun index(size: Int, next: Int = 0): Int = when (this) {
        Top -> 0
        Bottom -> size
        Next -> next.coerceIn(0, size)
        is At -> index.coerceIn(0, size)
    }
}

/** A command that can't be applied: reported to the server as failed with this reason. */
class CommandFailure(reason: String) : Exception(reason)

/** What one command did, as the server's undo needs it (see the server's README for each op's fields). */
class ListOutcome<T>(val items: List<T>, val report: JsonObject)

/**
 * The list changes themselves, on a plain list (Watch Later, a playlist, the parked queue), identified by
 * [key] (the URL in the server's form). [describe] gives an entry's metadata for the report (an undo puts it back).
 */
class ListEdit<T>(private val key: (T) -> String, private val describe: (T) -> JsonObject) {
    fun indexOf(items: List<T>, url: String): Int {
        val k = SubfeedUrls.normalize(url)
        return items.indexOfFirst { key(it) == k }
    }

    /** Adds [item] at [position]; already in the list: moved there (the report's prior_index says from where). */
    fun add(items: List<T>, item: T, position: Position): ListOutcome<T> {
        val prior = indexOf(items, key(item))
        val list = items.toMutableList()
        val placed = if (prior >= 0) list.removeAt(prior) else item
        val at = position.index(list.size)
        list.add(at, placed)
        return ListOutcome(list, buildJsonObject {
            put("changed", prior != at)
            put("prior_index", if (prior >= 0) JsonPrimitive(prior) else JsonNull)
            put("index", at)
        })
    }

    fun remove(items: List<T>, url: String, what: String): ListOutcome<T> {
        val index = indexOf(items, url)
        if (index < 0)
            throw CommandFailure("not in $what: $url")
        val list = items.toMutableList()
        val gone = list.removeAt(index)
        return ListOutcome(list, buildJsonObject {
            put("changed", true)
            put("index", index)
            put("item", describe(gone))
        })
    }

    fun move(items: List<T>, url: String, to: Int, what: String): ListOutcome<T> {
        val from = indexOf(items, url)
        if (from < 0)
            throw CommandFailure("not in $what: $url")
        val list = items.toMutableList()
        val moving = list.removeAt(from)
        val at = to.coerceIn(0, list.size)
        list.add(at, moving)
        return ListOutcome(list, buildJsonObject {
            put("changed", at != from)
            put("from_index", from)
            put("index", at)
        })
    }

    /** The list becomes exactly [newItems] (a URL listed twice is kept once); the report keeps the list it replaced. */
    fun set(items: List<T>, newItems: List<T>): ListOutcome<T> {
        val seen = hashSetOf<String>()
        val list = newItems.filter { seen.add(key(it)) }
        return ListOutcome(list, buildJsonObject {
            put("changed", list.map(key) != items.map(key))
            put("before", JsonArray(items.map(describe)))
        })
    }
}

/** A playlist as the command resolution sees it. */
data class PlaylistName(val id: String, val name: String)

object PlaylistRefs {
    /**
     * The playlist "playlist:<ref>" means: the one with that id, else the one with exactly that name, else the one with
     * that name ignoring case. None or several: a failure that says so (a name used twice needs the id).
     */
    fun resolve(ref: String, playlists: List<PlaylistName>): String {
        playlists.firstOrNull { it.id == ref }?.let { return it.id }
        for (match in listOf<(PlaylistName) -> Boolean>({ it.name == ref }, { it.name.equals(ref, ignoreCase = true) })) {
            val hits = playlists.filter(match)
            if (hits.size == 1)
                return hits[0].id
            if (hits.size > 1)
                throw CommandFailure("${hits.size} playlists are named \"$ref\" (ids ${hits.joinToString { it.id }}); use playlist:<id>")
        }
        throw CommandFailure("no playlist \"$ref\"")
    }
}

/** The notification for a batch: "<who>: added 2 to the queue, removed 1 from Watch Later". */
object CommandSummary {
    fun listName(list: String): String = when {
        list == "queue" -> "the queue"
        list == "watch_later" -> "Watch Later"
        else -> "\"" + list.removePrefix(ListCommand.PLAYLIST) + "\""
    }

    private fun phrase(op: String, n: Int, list: String): String = when (op) {
        "add" -> "added $n to $list"
        "remove" -> "removed $n from $list"
        "move" -> "moved $n in $list"
        "clear-and-set" -> "replaced $list"
        "create" -> "created $list"
        "rename" -> "renamed $list"
        "delete" -> "deleted $list"
        else -> "$op $list"
    }

    /** [applied]: (command, changed) of the batch; [failed]: (command, reason). */
    fun text(applied: List<ListCommand>, failed: List<Pair<ListCommand, String>>): String {
        val parts = applied.groupBy { it.op to it.list }.map { (k, v) -> phrase(k.first, v.size, listName(k.second)) }.toMutableList()
        if (failed.isNotEmpty())
            parts.add("${failed.size} failed (${failed.first().second}${if (failed.size > 1) ", ..." else ""})")
        return parts.joinToString(", ")
    }

    fun title(commands: List<ListCommand>): String {
        val names = commands.map { it.by }.toSet()
        return when {
            names.all { it.startsWith("undo") } -> "subfeed: undone"
            names.size == 1 && !names.first().startsWith("owner") -> names.first().replaceFirstChar { it.uppercase() }
            else -> "subfeed"
        }
    }
}

/**
 * The videos an add / clear-and-set / create brings, in order, without making the phone wait on the network (Ciel's
 * clear-and-set of 101 videos used to look each one up through the YouTube plugin, one after the other, up to 15 s
 * each: minutes with nothing to see). Per entry, the first that answers:
 *  - [whole]: Grayjay's whole object the entry carries (an undo brings back exactly what was removed);
 *  - [known]: the same video in the library already (the queue, Watch Later, a playlist);
 *  - [described]: built from what the server says about it (title, channel, duration), at once, no lookup;
 *  - [lookup]: only an entry without a title is looked up by the source plugin, several at a time (at most
 *    [concurrency]), each for at most [timeoutMs];
 *  - [bare]: the bare link when the lookup fails or takes too long.
 */
class EntryResolver<V : Any>(
    private val whole: (JsonObject) -> V?,
    private val known: (String) -> V?,
    private val described: (JsonObject) -> V?,
    private val lookup: suspend (String) -> V?,
    private val bare: (JsonObject) -> V,
    private val concurrency: Int = LOOKUP_CONCURRENCY,
    private val timeoutMs: Long = LOOKUP_TIMEOUT_MS,
    private val onLookupFailed: (String, Throwable) -> Unit = { _, _ -> }
) {
    suspend fun resolve(entries: List<JsonObject>): List<V> = coroutineScope {
        val permits = Semaphore(concurrency)
        val slots = entries.map { entry ->
            val url = SubfeedJson.str(entry, "url") ?: throw CommandFailure("an entry without url")
            val now = (if (entry["video"] is JsonObject) whole(entry) else null)
                ?: known(url)
                ?: (if (SubfeedJson.str(entry, "title") != null) described(entry) else null)
            if (now != null) CompletableDeferred(now)
            else async { permits.withPermit { lookupOrNull(url) } ?: bare(entry) }
        }
        slots.awaitAll()
    }

    private suspend fun lookupOrNull(url: String): V? = try {
        withTimeout(timeoutMs) { lookup(url) }
    } catch (e: TimeoutCancellationException) {
        onLookupFailed(url, e)
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        onLookupFailed(url, e)
        null
    }

    companion object {
        const val LOOKUP_CONCURRENCY = 6
        const val LOOKUP_TIMEOUT_MS = 8_000L
    }
}

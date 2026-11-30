package com.futo.platformplayer.subfeed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The bridge is read only: no code path in com.futo.platformplayer.subfeed calls an API that changes Grayjay's Watch
 * Later, playlists, play queue, subscriptions or history, except
 *  - the two restores the user confirms in the settings (restoreWatchLater, restorePlaylists), reached from their
 *    confirmation dialogs only, and
 *  - the explicit command path (CommandApplier.kt): the list commands Ciel sends through the subfeed server (subfeed
 *    0.4.0), applied by its apply* functions, reached from applying a fetched command only.
 */
class SubfeedReadOnlyTests {
    private val sources: Map<String, List<String>> by lazy {
        //Unit tests run in the module directory (app/)
        val dir = listOf(File("src/main/java/com/futo/platformplayer/subfeed"), File("app/src/main/java/com/futo/platformplayer/subfeed"))
            .first { it.isDirectory }
        dir.listFiles { f -> f.name.endsWith(".kt") }!!.associate { it.name to it.readLines() }
    }

    private val mutations = listOf(
        //StatePlaylists: Watch Later and playlists
        "updateWatchLater", "updateWatchLaterOrdering", "addToWatchLater", "removeFromWatchLater", "setWatchLaterAddTime",
        "createOrUpdatePlaylist", "addToPlaylist", "removePlaylist", "didPlay", "createPlaylistFromChannel", "playlistStore",
        //StatePlayer: the play queue
        "subfeedPlaceInQueue", "subfeedMoveInQueue", "subfeedReplaceQueue", "removeFromQueue", "addToQueue", "addNextToQueue",
        "setQueue", "setQueueWithPosition", "setQueueWithExisting", "clearQueue", "insertToQueue", "playNow", "setPlaylist",
        //StateSubscriptions
        "addSubscription", "removeSubscription", "saveSubscription", "saveSubscriptionAsync", "saveSubscriptionOther",
        "saveSubscriptionOtherAsync", "applySubscriptionRemovals", "updateSubscriptions", "updateSubscriptionChannel",
        "clearSubscriptionFeed",
        //StateHistory
        "updateHistoryPosition", "markAsWatched", "removeHistory", "removeHistoryRange", "syncRemoteHistory"
    )
    //Per file: the functions that may call a mutation API
    private val allowed = mapOf(
        "SubfeedBridge.kt" to setOf("restoreWatchLater", "restorePlaylists"),
        "CommandApplier.kt" to setOf("applyWatchLater", "applyPlaylist", "applyParkedQueue", "applyLiveQueue")
    )
    private val funLine = Regex("^    (?:(?:private|internal|public|suspend|inline|override)\\s+)*fun\\s+(?:<[^>]+>\\s*)?(\\w+)")

    /** The class member function (4-space indent) each line belongs to, null outside one. */
    private fun enclosing(lines: List<String>): List<String?> {
        var current: String? = null
        return lines.map { line ->
            val fn = funLine.find(line)
            val indent = line.length - line.trimStart().length
            when {
                fn != null -> current = fn.groupValues[1]
                line.isBlank() || indent > 4 || line.trim() == "}" && indent == 4 -> {}
                else -> current = null //a property, an annotation, the class itself: outside any function
            }
            current
        }
    }

    private fun code(line: String): String? {
        val t = line.trimStart()
        return if (t.startsWith("*") || t.startsWith("/*") || t.startsWith("//")) null else line.substringBefore("//")
    }

    private fun calls(name: String) = Regex("(?<![\\w])$name\\s*[({]|\\.$name\\b")

    /** Function name -> the functions (of that file) that call it. */
    private fun callers(file: String, names: Set<String>): Map<String, Set<String?>> {
        val lines = sources[file]!!
        val owners = enclosing(lines)
        val out = mutableMapOf<String, MutableSet<String?>>()
        for ((i, line) in lines.withIndex()) {
            val code = code(line) ?: continue
            if (funLine.containsMatchIn(line))
                continue
            for (r in names)
                if (Regex("\\b$r\\(").containsMatchIn(code))
                    out.getOrPut(r) { mutableSetOf() }.add(owners[i])
        }
        return out
    }

    @Test
    fun noMutationOutsideTheRestoresAndTheCommandPath() {
        val offending = mutableListOf<String>()
        for ((file, lines) in sources) {
            val owners = enclosing(lines)
            val ok = allowed[file] ?: setOf()
            for ((i, line) in lines.withIndex()) {
                val code = code(line) ?: continue
                for (m in mutations) {
                    if (calls(m).containsMatchIn(code) && funLine.find(line)?.groupValues?.get(1) != m && owners[i] !in ok)
                        offending.add("$file:${i + 1} ${owners[i]}: ${line.trim()}")
                }
            }
        }
        assertEquals("mutation API calls outside the confirmed restores and the command path", listOf<String>(), offending)
    }

    @Test
    fun theRestoresAreReachedFromTheirConfirmationsOnly() {
        val callers = callers("SubfeedBridge.kt", setOf("restoreWatchLater", "restorePlaylists"))
        assertEquals(setOf<String?>("confirmRestore"), callers["restoreWatchLater"])
        assertEquals(setOf<String?>("confirmPlaylistRestore"), callers["restorePlaylists"])
        //And nothing outside the bridge calls them
        for ((file, _) in sources.filterKeys { it != "SubfeedBridge.kt" })
            assertTrue(file, callers(file, setOf("restoreWatchLater", "restorePlaylists")).isEmpty())
    }

    @Test
    fun theCommandPathIsReachedFromFetchedCommandsOnly() {
        //apply* <- applyOne <- applyBatch <- applyPending (which fetches GET /lists/commands/pending)
        val applies = allowed["CommandApplier.kt"]!!
        val callers = callers("CommandApplier.kt", applies + setOf("applyOne", "applyBatch"))
        for (a in applies)
            assertEquals(a, setOf<String?>("applyOne"), callers[a])
        assertEquals(setOf<String?>("applyBatch"), callers["applyOne"])
        assertEquals(setOf<String?>("applyPending"), callers["applyBatch"])
        for ((file, _) in sources.filterKeys { it != "CommandApplier.kt" })
            assertTrue(file, callers(file, applies + setOf("applyOne", "applyBatch")).isEmpty())
    }

    @Test
    fun theScanSeesTheBridgeAndTheApplier() {
        //Guards the scan itself: it reads both files and finds their own mutation calls where they are allowed
        for ((file, ok) in allowed) {
            val lines = sources[file]!!
            val owners = enclosing(lines)
            val found = lines.indices.filter { i -> mutations.any { calls(it).containsMatchIn(code(lines[i]) ?: "") } }.map { owners[it] }.toSet()
            assertEquals(file, ok, found)
        }
        assertTrue(sources.size >= 9)
    }

    @Test
    fun theScanCatchesAMutation() {
        val lines = listOf(
            "class X {",
            "    private fun pull(ctx: Context) {",
            "        StatePlaylists.instance.updateWatchLater(ArrayList(updated), false)",
            "    }",
            "}"
        )
        val owners = enclosing(lines)
        assertEquals("pull", owners[2])
        assertTrue(calls("updateWatchLater").containsMatchIn(lines[2]))
    }
}

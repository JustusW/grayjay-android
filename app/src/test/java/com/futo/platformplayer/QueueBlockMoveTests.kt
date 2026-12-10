package com.futo.platformplayer

import com.futo.platformplayer.api.media.PlatformID
import com.futo.platformplayer.api.media.models.PlatformAuthorLink
import com.futo.platformplayer.api.media.models.Thumbnail
import com.futo.platformplayer.api.media.models.Thumbnails
import com.futo.platformplayer.api.media.models.contents.ContentType
import com.futo.platformplayer.api.media.models.video.IPlatformVideo
import com.futo.platformplayer.api.media.models.video.SerializedPlatformVideo
import com.futo.platformplayer.queue.BlockStep
import com.futo.platformplayer.queue.BlockTarget
import com.futo.platformplayer.queue.BlockTarget.FIRST
import com.futo.platformplayer.queue.BlockTarget.LAST
import com.futo.platformplayer.queue.BlockTarget.NEXT
import com.futo.platformplayer.queue.BlockTarget.UP
import com.futo.platformplayer.queue.BlockTarget.DOWN
import com.futo.platformplayer.queue.PlayQueue
import com.futo.platformplayer.queue.QueueBlockMove
import com.futo.platformplayer.queue.QueueSnapshot
import com.futo.platformplayer.subfeed.ListEdit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.random.Random

/** fork: queue-select - moving the queue panel's selected videos as a block (first / next / last). */
class QueueBlockMoveTests {
    private fun queue(vararg items: String, startAt: Int = 0) =
        PlayQueue<String>({ it }, Random(1)).apply { set(items.toList(), startAt) }

    /** Moves [selected] in a queue of [items] playing [startAt]; checks the steps replay to the same order. */
    private fun move(items: String, selected: String, target: BlockTarget, startAt: Int = 0): Pair<PlayQueue<String>, List<BlockStep>> {
        val q = queue(*items.map { it.toString() }.toTypedArray(), startAt = startAt)
        val before = q.items
        val steps = q.moveBlock(selected.map { it.toString() }, target)
        assertEquals("the steps, replayed as single moves, give the queue's order", q.items, QueueBlockMove.apply(before, steps))
        return q to steps
    }

    private fun PlayQueue<String>.str() = items.joinToString("")

    //Order kept, mixed positions
    @Test
    fun firstKeepsTheSelectionsOrderAndTheRest() {
        val (q, _) = move("abcdef", "bdf", FIRST)
        assertEquals("bdface", q.str())
    }

    @Test
    fun lastKeepsTheSelectionsOrderAndTheRest() {
        val (q, _) = move("abcdef", "ace", LAST)
        assertEquals("bdface", q.str())
    }

    @Test
    fun selectionOrderIsTheQueueOrderNotTheClickOrder() {
        val (q, _) = move("abcdef", "fdb", FIRST)
        assertEquals("bdface", q.str())
    }

    @Test
    fun nextPutsTheBlockRightAfterThePlayingItem() {
        //c plays; a (before it) and e, f (after it) go right after it, in queue order
        val (q, _) = move("abcdefg", "afe", NEXT, startAt = 2)
        assertEquals("bcaefdg", q.str())
        assertEquals("c", q.current)
        assertEquals("a", q.peekNext())
    }

    @Test
    fun nextWithThePlayingItemLastAppends() {
        val (q, _) = move("abcd", "ab", NEXT, startAt = 3)
        assertEquals("cdab", q.str())
        assertEquals("d", q.current)
    }

    @Test
    fun nextWithNothingPlayingIsFirst() {
        val q = PlayQueue<String>({ it })
        //An empty queue has no current item; addLast makes the first one current, so build without one
        assertEquals(listOf<BlockStep>(), q.moveBlock(listOf("a"), NEXT))
        assertEquals(listOf("b", "d", "a", "c"), QueueBlockMove.apply(listOf("a", "b", "c", "d"),
            QueueBlockMove.steps(listOf("a", "b", "c", "d"), setOf("b", "d"), NEXT, null, 0)))
    }

    //The playing item in the selection
    @Test
    fun firstTakesThePlayingItemAlongAndItKeepsPlaying() {
        val (q, _) = move("abcde", "bd", FIRST, startAt = 3)
        assertEquals("bdace", q.str())
        assertEquals("d", q.current)
        assertEquals(1, q.currentIndex)
        assertEquals("a", q.peekNext())
    }

    @Test
    fun lastTakesThePlayingItemAlongAndItKeepsPlaying() {
        val (q, _) = move("abcde", "bc", LAST, startAt = 1)
        assertEquals("adebc", q.str())
        assertEquals("b", q.current)
        assertEquals("c", q.peekNext())
    }

    @Test
    fun nextLeavesThePlayingItemWhereItIsAndTheRestFollowsIt() {
        //c plays and is selected with a and e: c stays, a and e follow it
        val (q, _) = move("abcdef", "ace", NEXT, startAt = 2)
        assertEquals("bcaedf", q.str())
        assertEquals("c", q.current)
        assertEquals(1, q.currentIndex)
        assertEquals("a", q.peekNext())
    }

    @Test
    fun nextWithOnlyThePlayingItemSelectedDoesNothing() {
        val (q, steps) = move("abc", "b", NEXT, startAt = 1)
        assertEquals("abc", q.str())
        assertTrue(steps.isEmpty())
    }

    @Test
    fun nextAfterThePlayingItemWasRemovedGoesWhereItWas() {
        //b plays and is removed from the list (still playing): "next" is before c, what followed it
        val q = queue("a", "b", "c", "d", "e", startAt = 1)
        q.remove("b")
        val before = q.items
        val steps = q.moveBlock(listOf("e", "a"), NEXT)
        assertEquals("aecd", q.str())
        assertEquals(q.items, QueueBlockMove.apply(before, steps))
        assertEquals("b", q.current)
        assertEquals("a", q.peekNext())
    }

    //All and none
    @Test
    fun allSelectedFirstOrLastChangesNothing() {
        for (target in listOf(FIRST, LAST)) {
            val (q, steps) = move("abcd", "abcd", target, startAt = 2)
            assertEquals("abcd", q.str())
            assertTrue(steps.isEmpty())
            assertEquals("c", q.current)
        }
    }

    @Test
    fun allSelectedNextPutsEverythingElseAfterThePlayingItem() {
        val (q, _) = move("abcde", "abcde", NEXT, startAt = 2)
        assertEquals("cabde", q.str())
        assertEquals("c", q.current)
    }

    @Test
    fun noneSelectedChangesNothing() {
        for (target in BlockTarget.values()) {
            val (q, steps) = move("abcd", "", target, startAt = 1)
            assertEquals("abcd", q.str())
            assertTrue(steps.isEmpty())
        }
    }

    @Test
    fun alreadyInPlaceMakesNoSteps() {
        assertTrue(move("abcd", "ab", FIRST).second.isEmpty())
        assertTrue(move("abcd", "cd", LAST).second.isEmpty())
        assertTrue(move("abcd", "bc", NEXT, startAt = 0).second.isEmpty())
    }

    @Test
    fun selectedItemsNotQueuedAreIgnored() {
        val (q, _) = move("abcd", "dx", FIRST)
        assertEquals("dabc", q.str())
    }

    //Shuffle: the order the user sees is what moves
    @Test
    fun shuffledQueueMovesInTheShownOrder() {
        val q = queue("a", "b", "c", "d", "e", "f")
        q.setShuffle(true)
        val shown = q.items
        val selected = listOf(shown[4], shown[1])
        q.moveBlock(selected, FIRST)
        assertEquals(listOf(shown[1], shown[4]) + shown.filter { it !in selected }, q.items)
        q.setShuffle(false)
        assertEquals(6, q.items.size)
    }

    //Saved like every other change
    @Test
    fun aBlockMoveIsReportedForSaving() {
        val q = queue("a", "b", "c", "d")
        var changes = 0
        q.onChanged = { changes++ }
        q.moveBlock(listOf("c", "d"), FIRST)
        assertTrue(changes > 0)
    }

    private fun video(n: Int) = SerializedPlatformVideo(
        ContentType.MEDIA,
        PlatformID("YouTube", "vid$n", "plugin-yt"),
        "Video $n",
        Thumbnails(arrayOf(Thumbnail("https://i.ytimg.com/vi/vid$n/hq.jpg", 1))),
        PlatformAuthorLink(PlatformID("YouTube", "ch$n"), "Channel $n", "https://www.youtube.com/channel/ch$n", null, 10),
        OffsetDateTime.of(2026, 11, 30, 12, n, 0, 0, ZoneOffset.UTC),
        "https://www.youtube.com/watch?v=vid$n",
        "https://youtu.be/vid$n",
        3600L + n,
        1000L * n
    )

    @Test
    fun theMovedOrderSurvivesARestart() {
        val q = PlayQueue<IPlatformVideo>({ it.url }).apply { set((1..6).map { video(it) }, 2) }
        q.moveBlock(listOf(video(5), video(1)), NEXT)
        val text = QueueSnapshot.capture(q, { SerializedPlatformVideo.fromVideo(it) }, "Queue", null, null).encode()
        val restored = PlayQueue<IPlatformVideo>({ it.url })
        QueueSnapshot.decode(text)!!.restoreInto(restored) { it }
        assertEquals(listOf(2, 3, 1, 5, 4, 6).map { video(it).url }, restored.items.map { it.url })
        assertEquals(video(3).url, restored.current!!.url)
    }

    //Sync: each step is a subfeed "move" command; the server's list (ListEdit.move) ends up like the phone's
    @Test
    fun theStepsAsMoveCommandsGiveTheServerTheSameList() {
        val edit = ListEdit<String>({ it }, { JsonObject(mapOf("url" to JsonPrimitive(it))) })
        val cases = listOf(
            Triple("abcdefgh", "bdgh", FIRST), Triple("abcdefgh", "aceg", LAST), Triple("abcdefgh", "ahd", NEXT),
            Triple("abcdefgh", "abcdefgh", NEXT), Triple("abcdefgh", "e", FIRST), Triple("abcdefgh", "", LAST))
        for ((items, selected, target) in cases) {
            val (q, steps) = move(items, selected, target, startAt = 3)
            var server = items.map { it.toString() }
            for (step in steps) {
                val outcome = edit.move(server, step.key, step.index, "the queue")
                assertEquals(true, outcome.report["changed"].toString().toBoolean())
                server = outcome.items
            }
            assertEquals("$items $selected $target", q.items, server)
        }
    }

    @Test
    fun aBlockOfKItemsTakesAtMostKMoves() {
        val keys = ('a'..'t').map { it.toString() }
        val selected = setOf("b", "e", "j", "q", "t")
        for (target in BlockTarget.values())
            assertTrue(QueueBlockMove.steps(keys, selected, target, "h", 8).size <= selected.size)
    }

    //fork: queue-select-2 - up / down
    @Test
    fun oneItemMovesExactlyOnePlace() {
        assertEquals("acbde", move("abcde", "c", UP).first.str())
        assertEquals("abdce", move("abcde", "c", DOWN).first.str())
    }

    @Test
    fun oneItemAtTheEndsDoesNotMove() {
        assertTrue(move("abcde", "a", UP).second.isEmpty())
        assertTrue(move("abcde", "e", DOWN).second.isEmpty())
    }

    @Test
    fun aWholeBlockMovesOnePlaceWithoutBreaking() {
        assertEquals("acdbef", move("abcdef", "cd", UP).first.str())
        assertEquals("abecdf", move("abcdef", "cd", DOWN).first.str())
    }

    @Test
    fun aBlockWithGapsClosesUpAroundItsLeadingItemWhileMovingOnePlace() {
        //Up: c (the topmost, at 2) goes to 1 and e follows it
        assertEquals("acebdf", move("abcdef", "ce", UP).first.str())
        //Down: d (the bottom-most, at 3) goes to 4 and b comes along right above it
        assertEquals("acebdf", move("abcdef", "bd", DOWN).first.str())
    }

    @Test
    fun aBlockWithGapsAtTheEndsOnlyClosesUp() {
        assertEquals("acbd", move("abcd", "ac", UP).first.str())
        assertEquals("acbd", move("abcd", "bd", DOWN).first.str())
    }

    @Test
    fun aWholeBlockAtTheEndsDoesNotMove() {
        assertTrue(move("abcd", "ab", UP).second.isEmpty())
        assertTrue(move("abcd", "cd", DOWN).second.isEmpty())
    }

    @Test
    fun upAndDownTakeThePlayingItemAlong() {
        val (q, _) = move("abcde", "cd", UP, startAt = 2)
        assertEquals("acdbe", q.str())
        assertEquals("c", q.current)
        val (q2, _) = move("abcde", "bc", DOWN, startAt = 2)
        assertEquals("adbce", q2.str())
        assertEquals("c", q2.current)
    }

    @Test
    fun upThenDownIsBackWhereItWasForAWholeBlock() {
        val q = queue("a", "b", "c", "d", "e", "f")
        q.moveBlock(listOf("c", "d"), UP)
        q.moveBlock(listOf("c", "d"), DOWN)
        assertEquals("abcdef", q.str())
    }

    //fork: queue-select-2 - group drag and drop
    private fun drop(items: String, selected: String, dragged: String, draggedKey: String, startAt: Int = 0): Pair<PlayQueue<String>, List<BlockStep>> {
        val q = queue(*items.map { it.toString() }.toTypedArray(), startAt = startAt)
        val before = q.items
        val steps = q.dropBlock(selected.map { it.toString() }, dragged.map { it.toString() }, draggedKey)
        assertEquals("the steps, replayed as single moves, give the queue's order", q.items, QueueBlockMove.apply(before, steps))
        return q to steps
    }

    @Test
    fun dropAboveEverythingPutsTheBlockFirst() {
        //d (selected with b) dragged to the top
        assertEquals("bdacefg", drop("abcdefg", "bd", "dabcefg", "d").first.str())
    }

    @Test
    fun dropBelowEverythingPutsTheBlockLast() {
        //b dragged to the bottom
        assertEquals("acefgbd", drop("abcdefg", "bd", "acdefgb", "b").first.str())
    }

    @Test
    fun dropInTheMiddleKeepsTheSelectionsOrderAndTheRest() {
        //b dragged down below e: the block goes after e, in queue order (b before d)
        assertEquals("acebdfg", drop("abcdefg", "bd", "acdebfg", "b").first.str())
        //f (selected with a and c) dragged up above b: the block goes after the row above the drop that isn't selected
        assertEquals("acfbdeg", drop("abcdefg", "acf", "afbcdeg", "f").first.str())
    }

    @Test
    fun dropInsideTheGroupGathersItAroundTheDrop() {
        //b, c and e selected; e dragged up between c and d: the nearest unselected row above is a
        assertEquals("abcedf", drop("abcdef", "bce", "abcedf", "e").first.str())
        //d (selected with b) dragged up one place, past c: the group gathers after a
        assertEquals("abdcefg", drop("abcdefg", "bd", "abdcefg", "d").first.str())
    }

    @Test
    fun aDragThatEndsWhereItStartedMovesNothing() {
        val (q, steps) = drop("abcdefg", "bd", "abcdefg", "d")
        assertEquals("abcdefg", q.str())
        assertTrue(steps.isEmpty())
    }

    @Test
    fun anUnselectedDraggedRowIsNotAGroupDrag() {
        assertTrue(QueueBlockMove.dropSteps(listOf("a", "b", "c"), setOf("b", "c"), listOf("b", "a", "c"), "a").isEmpty())
    }

    @Test
    fun theDropPredecessorSkipsSelectedRows() {
        assertEquals("a", QueueBlockMove.dropPredecessor(listOf("a", "b", "x", "c"), setOf("b", "x"), "x"))
        assertEquals(null, QueueBlockMove.dropPredecessor(listOf("b", "x", "a"), setOf("b", "x"), "x"))
    }

    @Test
    fun aDroppedGroupWithThePlayingItemKeepsPlaying() {
        val (q, _) = drop("abcdef", "ce", "abcdfe", "e", startAt = 2)
        assertEquals("abdfce", q.str())
        assertEquals("c", q.current)
    }

    @Test
    fun groupDropStepsAsMoveCommandsGiveTheServerTheSameList() {
        val edit = ListEdit<String>({ it }, { JsonObject(mapOf("url" to JsonPrimitive(it))) })
        val (q, steps) = drop("abcdefgh", "bdg", "gabcdefh", "g")
        var server = "abcdefgh".map { it.toString() }
        for (step in steps)
            server = edit.move(server, step.key, step.index, "the queue").items
        assertEquals("bdgacefh", q.str())
        assertEquals(q.items, server)
    }
}

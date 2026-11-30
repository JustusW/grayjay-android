package com.futo.platformplayer.subfeed

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The list commands' pure part: parsing, positions, the list changes and their reports (the server's undo uses them). */
class ListCommandsTests {
    private val y = "https://www.youtube.com/watch?v="
    private fun u(c: Char) = y + c.toString().repeat(11)
    private val edit = ListEdit<String>({ SubfeedUrls.normalize(it) }, { JsonObject(mapOf("url" to JsonPrimitive(it))) })

    private fun cmd(json: String) = ListCommand.parse(Json.parseToJsonElement(json))!!
    private fun int(o: JsonObject, k: String) = o[k]?.jsonPrimitive?.intOrNull
    private fun changed(o: JsonObject) = o["changed"]!!.jsonPrimitive.booleanOrNull

    @Test
    fun parsesACommand() {
        val c = cmd("""{"id": 7, "list": "playlist:Music", "op": "add", "by": "ciel",
            "args": {"url": "${u('a')}", "position": 2, "item": {"title": "A"}}}""")
        assertEquals(7L, c.id)
        assertEquals("Music", c.playlistRef)
        assertEquals(Position.At(2), c.position)
        assertEquals(u('a'), c.url)
        assertEquals("A", SubfeedJson.str(c.entry, "title"))
        assertEquals(u('a'), SubfeedJson.str(c.entry, "url"))
        assertNull(cmd("""{"id": 1, "list": "queue", "op": "remove", "args": {"url": "x"}}""").playlistRef)
        assertNull(ListCommand.parse(Json.parseToJsonElement("""{"list": "queue"}""")))
        val set = cmd("""{"id": 2, "list": "watch_later", "op": "clear-and-set", "args": {"urls": [{"url": "a", "title": "t"}, "b"]}}""")
        assertEquals(listOf("a", "b"), set.entries.map { SubfeedJson.str(it, "url") })
    }

    @Test
    fun positions() {
        assertEquals(Position.Top, cmd("""{"id": 1, "list": "queue", "op": "add", "args": {"position": "top"}}""").position)
        assertEquals(Position.Next, cmd("""{"id": 1, "list": "queue", "op": "add", "args": {"position": "next"}}""").position)
        assertEquals(Position.Bottom, cmd("""{"id": 1, "list": "queue", "op": "add", "args": {}}""").position)
        assertEquals(0, Position.Top.index(5))
        assertEquals(5, Position.Bottom.index(5))
        assertEquals(3, Position.Next.index(5, 3))
        assertEquals(5, Position.At(99).index(5))
    }

    @Test
    fun addReportsWhereItWasAndWhereItIs() {
        val list = listOf(u('a'), u('b'), u('c'))
        val added = edit.add(list, u('x'), Position.At(1))
        assertEquals(listOf(u('a'), u('x'), u('b'), u('c')), added.items)
        assertEquals(JsonNull, added.report["prior_index"])
        assertEquals(1, int(added.report, "index"))
        assertEquals(true, changed(added.report))
        //Already there (in another URL form): moved, not duplicated
        val moved = edit.add(list, "https://youtu.be/" + "c".repeat(11), Position.Top)
        assertEquals(listOf(u('c'), u('a'), u('b')), moved.items)
        assertEquals(2, int(moved.report, "prior_index"))
        val same = edit.add(list, u('c'), Position.Bottom)
        assertEquals(list, same.items)
        assertEquals(false, changed(same.report))
    }

    @Test
    fun removeKeepsTheItemAndItsIndexForTheUndo() {
        val out = edit.remove(listOf(u('a'), u('b'), u('c')), "https://m.youtube.com/watch?v=" + "b".repeat(11), "Watch Later")
        assertEquals(listOf(u('a'), u('c')), out.items)
        assertEquals(1, int(out.report, "index"))
        assertEquals(u('b'), out.report["item"]!!.jsonObject["url"]!!.jsonPrimitive.content)
        val e = assertThrows(CommandFailure::class.java) { edit.remove(listOf(u('a')), u('z'), "Watch Later") }
        assertTrue(e.message!!.startsWith("not in Watch Later"))
    }

    @Test
    fun moveAndItsInverse() {
        val list = listOf(u('a'), u('b'), u('c'), u('d'))
        val out = edit.move(list, u('a'), 2, "the queue")
        assertEquals(listOf(u('b'), u('c'), u('a'), u('d')), out.items)
        assertEquals(0, int(out.report, "from_index"))
        //The server's inverse: move it back to from_index
        assertEquals(list, edit.move(out.items, u('a'), 0, "the queue").items)
        assertEquals(listOf(u('b'), u('c'), u('d'), u('a')), edit.move(list, u('a'), 99, "x").items)
    }

    @Test
    fun setKeepsTheReplacedListAndDropsDuplicates() {
        val list = listOf(u('a'), u('b'))
        val out = edit.set(list, listOf(u('c'), u('a'), u('c')))
        assertEquals(listOf(u('c'), u('a')), out.items)
        assertEquals(listOf(u('a'), u('b')), out.report["before"]!!.jsonArray.map { it.jsonObject["url"]!!.jsonPrimitive.content })
        assertEquals(false, changed(edit.set(list, list).report))
        assertEquals(listOf<String>(), edit.set(list, listOf()).items)
    }

    @Test
    fun playlistReferences() {
        val pls = listOf(PlaylistName("id-1", "queue"), PlaylistName("id-2", "queue"), PlaylistName("id-3", "Music"),
            PlaylistName("id-4", "Talks"))
        assertEquals("id-3", PlaylistRefs.resolve("Music", pls))
        assertEquals("id-3", PlaylistRefs.resolve("music", pls))
        assertEquals("id-2", PlaylistRefs.resolve("id-2", pls))
        val twice = assertThrows(CommandFailure::class.java) { PlaylistRefs.resolve("queue", pls) }
        assertTrue(twice.message!!, twice.message!!.contains("2 playlists are named \"queue\""))
        val none = assertThrows(CommandFailure::class.java) { PlaylistRefs.resolve("Nope", pls) }
        assertEquals("no playlist \"Nope\"", none.message)
    }

    @Test
    fun theNotificationText() {
        val a = cmd("""{"id": 1, "list": "queue", "op": "add", "by": "ciel", "args": {}}""")
        val b = cmd("""{"id": 2, "list": "queue", "op": "add", "by": "ciel", "args": {}}""")
        val c = cmd("""{"id": 3, "list": "watch_later", "op": "remove", "by": "ciel", "args": {}}""")
        val d = cmd("""{"id": 4, "list": "playlist:Nope", "op": "add", "by": "ciel", "args": {}}""")
        assertEquals("Ciel", CommandSummary.title(listOf(a, b)))
        assertEquals("added 2 to the queue, removed 1 from Watch Later", CommandSummary.text(listOf(a, b, c), listOf()))
        assertEquals("added 1 to the queue, 1 failed (no playlist \"Nope\")", CommandSummary.text(listOf(a), listOf(d to "no playlist \"Nope\"")))
        val undo = cmd("""{"id": 5, "list": "queue", "op": "remove", "by": "undo by owner phone", "args": {}}""")
        assertEquals("subfeed: undone", CommandSummary.title(listOf(undo)))
    }
}

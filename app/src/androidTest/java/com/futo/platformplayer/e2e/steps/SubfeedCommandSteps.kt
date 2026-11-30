package com.futo.platformplayer.e2e.steps

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.futo.platformplayer.Settings
import com.futo.platformplayer.e2e.support.Backdoor
import com.futo.platformplayer.e2e.support.Fixture
import com.futo.platformplayer.e2e.support.NavUi
import com.futo.platformplayer.e2e.support.PlayerControl
import com.futo.platformplayer.e2e.support.PlayerUi
import com.futo.platformplayer.e2e.support.QueuePanelUi
import com.futo.platformplayer.e2e.support.Wait
import com.futo.platformplayer.e2e.support.quotedNames
import com.futo.platformplayer.states.StatePlayer
import com.futo.platformplayer.states.StatePlaylists
import com.futo.platformplayer.subfeed.CommandApplier
import com.futo.platformplayer.subfeed.SubfeedBridge
import io.cucumber.java.en.Given
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * Ciel's list commands (subfeed 0.4.0) end to end: Ciel posts commands to the REAL subfeed server (gate_server.py, the
 * admin key from the instrumentation argument subfeedAdminKey) and the app applies them through its long-poll, while
 * the fixture source plays its local clips (no network).
 */
class SubfeedCommandSteps {
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val http = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()
    private val posted = mutableListOf<Long>()
    private var playing: Pair<String?, Long>? = null
    private var lastCommand: Long? = null
    private var bigPostedAt = 0L

    //region The server
    private fun call(method: String, path: String, body: JsonElement? = null, admin: Boolean = false): Pair<Int, JsonElement?> {
        val builder = Request.Builder().url(SERVER + path).header("X-Gate-Step", "1")
        if (admin)
            builder.header("X-Subfeed-Writer", InstrumentationRegistry.getArguments().getString("subfeedAdminKey")
                ?: throw IllegalStateException("instrumentation argument subfeedAdminKey missing"))
        val requestBody = (body?.toString() ?: "{}").toRequestBody("application/json".toMediaType())
        when (method) {
            "GET" -> builder.get()
            "POST" -> builder.post(requestBody)
            else -> throw IllegalArgumentException(method)
        }
        http.newCall(builder.build()).execute().use {
            val text = it.body.string()
            return it.code to (if (text.isBlank()) null else Json.parseToJsonElement(text))
        }
    }

    private fun obj(vararg pairs: Pair<String, Any>) = JsonObject(pairs.associate { (k, v) ->
        k to when (v) {
            is JsonElement -> v
            is Number -> JsonPrimitive(v)
            else -> JsonPrimitive(v.toString())
        }
    })

    /** Ciel (the admin key) posts a command; the playback state at that moment is kept for "kept playing". */
    private fun ciel(vararg pairs: Pair<String, Any>): Long {
        rememberPlayback()
        val (code, json) = call("POST", "/api/v1/lists/commands", obj(*pairs), admin = true)
        assertEquals(json.toString(), 201, code)
        val id = json!!.jsonObject["id"]!!.jsonPrimitive.longOrNull!!
        posted.add(id)
        lastCommand = id
        return id
    }

    private fun command(id: Long): JsonObject = call("GET", "/api/v1/lists/commands/$id", admin = true).second!!.jsonObject
    private fun serverLists(): JsonObject = call("GET", "/api/v1/lists/state", admin = true).second!!.jsonObject
    private fun titles(items: JsonElement?) = items!!.jsonArray.map { it.jsonObject["title"]!!.jsonPrimitive.content }
    private fun url(name: String) = Fixture.videoUrl(Backdoor.numberOf(name))

    private fun rememberPlayback() {
        if (Backdoor.onMain { StatePlayer.instance.currentVideo } == null || playing != null)
            return
        playing = PlayerControl.currentUrl() to PlayerControl.actual().first
    }

    private fun shot(name: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.executeShellCommand("mkdir -p /data/local/tmp/e2e/subfeed-commands").close()
        Thread.sleep(500)
        automation.executeShellCommand("screencap -p /data/local/tmp/e2e/subfeed-commands/$name.png").close()
        Thread.sleep(1500)
    }

    /** The notification shade, closed again (left open, it keeps the window focus from the next scenario). */
    private fun closeShade() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("cmd statusbar collapse").close()
        Thread.sleep(800)
    }

    //After the failure capture (order 20000), before the teardown
    @io.cucumber.java.After(order = 15000)
    fun closeShadeAfterwards() = closeShade()
    //endregion

    //region Arrange
    @Given("subfeed is on and listening for Ciel's commands")
    fun subfeedIsOnAndListening() {
        rememberPlayback()
        Settings.instance.subfeed.enabled = true
        Settings.instance.saveBlocking()
        //What MainActivity.onResume does: the bridge's foreground hook starts the command long-poll
        SubfeedBridge.instance.onForeground()
        Wait.until("the command long-poll to run") { assertTrue(CommandApplier.instance.looping) }
    }

    @Given("^Ciel queued \"([^\"]+)\" for the queue, \"([^\"]+)\" for the top of the queue and the removal of \"([^\"]+)\" from Watch Later$")
    fun cielQueuedABatch(add: String, top: String, remove: String) {
        assertTrue("nothing may fetch them yet", !CommandApplier.instance.looping)
        ciel("list" to "queue", "op" to "add", "url" to url(add))
        ciel("list" to "queue", "op" to "add", "url" to url(top), "position" to "top")
        ciel("list" to "watch_later", "op" to "remove", "url" to url(remove))
    }
    //endregion

    //region Act
    @When("^Ciel adds \"([^\"]+)\" to the queue$")
    fun cielAddsToTheQueue(name: String) {
        ciel("list" to "queue", "op" to "add", "url" to url(name))
    }

    @When("^Ciel moves \"([^\"]+)\" to position (\\d+) in the queue and removes \"([^\"]+)\" from it$")
    fun cielMovesAndRemoves(move: String, to: Int, remove: String) {
        ciel("list" to "queue", "op" to "move", "url" to url(move), "to" to to)
        ciel("list" to "queue", "op" to "remove", "url" to url(remove))
    }

    @When("^Ciel removes \"([^\"]+)\" from the queue$")
    fun cielRemovesFromTheQueue(name: String) {
        ciel("list" to "queue", "op" to "remove", "url" to url(name))
    }

    @When("^Ciel adds \"([^\"]+)\" to the top of Watch Later and removes \"([^\"]+)\" from it$")
    fun cielChangesWatchLater(add: String, remove: String) {
        ciel("list" to "watch_later", "op" to "add", "url" to url(add), "position" to "top")
        ciel("list" to "watch_later", "op" to "remove", "url" to url(remove))
    }

    @When("^Ciel adds \"([^\"]+)\" to the playlist \"([^\"]+)\", creates the playlist \"([^\"]+)\" with \"([^\"]+)\" and renames \"([^\"]+)\" to \"([^\"]+)\"$")
    fun cielChangesPlaylists(add: String, playlist: String, create: String, with: String, rename: String, to: String) {
        ciel("list" to "playlist:$playlist", "op" to "add", "url" to url(add))
        ciel("list" to "playlist:$create", "op" to "create", "urls" to JsonArray(listOf(JsonPrimitive(url(with)))))
        ciel("list" to "playlist:$rename", "op" to "rename", "name" to to)
    }

    @When("^Ciel adds \"([^\"]+)\" to the playlist \"([^\"]+)\"$")
    fun cielAddsToAPlaylist(name: String, playlist: String) {
        ciel("list" to "playlist:$playlist", "op" to "add", "url" to url(name))
    }

    @When("I open the queue to see it")
    fun iOpenTheQueueToSeeIt() {
        QueuePanelUi.open()
        Thread.sleep(800)
        shot("queue-panel-" + System.currentTimeMillis())
    }

    @When("I tap Undo in the notification")
    fun iTapUndoInTheNotification() {
        device.openNotification()
        val undo = device.wait(Until.findObject(By.text(Pattern.compile("(?i)undo"))), 15_000)
        assertNotNull("the notification's Undo", undo)
        undo.click()
        Thread.sleep(500)
        closeShade()
    }
    //endregion

    @When("Ciel replaces the queue with 100 YouTube videos the server describes")
    fun cielReplacesTheQueueWith100Videos() {
        val entries = (1..BIG).map { n ->
            obj("url" to bigUrl(n), "title" to "Ciel pick $n", "channel" to "Channel ${(n % 7) + 1}", "duration_s" to 60 + n)
        }
        bigPostedAt = SystemClock.elapsedRealtime()
        ciel("list" to "queue", "op" to "clear-and-set", "urls" to JsonArray(entries))
    }

    @When("^Ciel replaces the queue with ((?:\"[^\"]+\"(?:, )?)+) that the source takes (\\d+) ms each to look up$")
    fun cielReplacesTheQueueWithSlowLookups(list: String, ms: Int) {
        //No title: the phone looks each one up through the (fixture) source, which takes [ms] for a "?slow=" URL
        val urls = quotedNames(list).map { url(it) + "?slow=$ms" }
        ciel("list" to "queue", "op" to "clear-and-set", "urls" to JsonArray(urls.map { JsonPrimitive(it) }))
    }

    @When("the app goes to the background while the phone applies it")
    fun theAppGoesToTheBackgroundWhileThePhoneAppliesIt() {
        val id = lastCommand!!
        Wait.until("the phone to fetch command $id", 15_000) {
            assertTrue("not fetched yet", command(id)["fetched_at"] !is JsonNull)
        }
        device.pressHome()
        Wait.until("the long-poll to stop (the app in the background)", 5_000) { assertTrue(!CommandApplier.instance.looping) }
        //Still being applied (the lookups take seconds): the old code cancelled it here and never finished it
        assertEquals("still being applied when the app went to the background", "pending", command(id)["state"]!!.jsonPrimitive.content)
        Log.i(TAG, "Command #$id: the app went to the background while it was being applied")
        shot("background-home")
    }

    private fun parkedQueue(): List<String> =
        StatePlaylists.instance.getPlaylist(StatePlaylists.LAST_QUEUE_PLAYLIST_ID)?.videos?.map { it.name } ?: listOf()

    //region Assert
    @Then("^within (\\d+) seconds the parked queue is ((?:\"[^\"]+\"(?:, )?)+)$")
    fun withinSecondsTheParkedQueueIs(seconds: Int, list: String) {
        val expected = quotedNames(list)
        Wait.until("the parked queue to be $expected", seconds * 1000L) { assertEquals(expected, parkedQueue()) }
    }

    @Then("the long-poll did not run again meanwhile")
    fun theLongPollDidNotRunAgainMeanwhile() {
        assertTrue("the long-poll runs (the app came back?)", !CommandApplier.instance.looping)
        val c = command(lastCommand!!)
        Log.i(TAG, "Command #${lastCommand} fetched ${c["fetched_at"]}, applied ${c["applied_at"]} with the app in the background")
    }

    @Then("^within (\\d+) seconds the queue holds those 100 videos with their titles, channels and thumbnails$")
    fun withinSecondsTheQueueHoldsThe100Videos(seconds: Int) {
        val expected = (1..BIG).map { bigUrl(it) }
        val deadline = bigPostedAt + seconds * 1000L
        var queue: List<com.futo.platformplayer.api.media.models.video.IPlatformVideo> = listOf()
        while (SystemClock.elapsedRealtime() < deadline) {
            queue = Backdoor.onMain { StatePlayer.instance.getQueue().toList() }
            if (queue.map { it.url } == expected)
                break
            Thread.sleep(50)
        }
        val shownAfterMs = SystemClock.elapsedRealtime() - bigPostedAt
        assertEquals("the queue after ${shownAfterMs} ms", expected, queue.map { it.url })
        queue.forEachIndexed { i, v ->
            val n = i + 1
            assertEquals("Ciel pick $n", v.name)
            assertEquals("Channel ${(n % 7) + 1}", v.author.name)
            assertEquals((60 + n).toLong(), v.duration)
            assertEquals("https://i.ytimg.com/vi/${bigId(n)}/mqdefault.jpg", v.thumbnails.getHQThumbnail())
        }
        //The server's own times for the batch: fetched by the phone -> reported applied
        val c = Wait.until("the report of the clear-and-set") {
            command(lastCommand!!).also { assertEquals("applied", it["state"]!!.jsonPrimitive.content) }
        }
        val timing = "clear-and-set of $BIG described YouTube videos: posted -> in the queue ${shownAfterMs} ms (test clock); " +
            "server: created ${c["created_at"]?.jsonPrimitive?.content}, fetched ${c["fetched_at"]?.jsonPrimitive?.content}, " +
            "applied ${c["applied_at"]?.jsonPrimitive?.content}"
        //In the logcat the run keeps (tag SubfeedCommandSteps)
        Log.i(TAG, timing)
        shot("queue-100")
    }

    @Then("^within (\\d+) seconds the queue is ((?:\"[^\"]+\"(?:, )?)+)$")
    fun withinSecondsTheQueueIs(seconds: Int, list: String) {
        val expected = quotedNames(list)
        Wait.until("the queue to be $expected", seconds * 1000L) {
            assertEquals(expected, Backdoor.onMain { StatePlayer.instance.getQueue().map { it.name } })
        }
        shot("queue-" + expected.joinToString("-") { it.removePrefix("Video ") })
    }

    @Then("^\"([^\"]+)\" kept playing without a break$")
    fun keptPlaying(name: String) {
        val (url, position) = playing ?: throw AssertionError("no playback was recorded")
        PlayerUi.waitUntilPlaying(name)
        assertEquals(url, PlayerControl.currentUrl())
        assertEquals(url(name), url)
        Wait.until("'$name' to be playing on, past ${position} ms") {
            val (now, isPlaying) = PlayerControl.actual()
            assertTrue("not playing", isPlaying)
            assertTrue("position $now is not past $position", now > position)
        }
    }

    @Then("^within (\\d+) seconds my Watch Later is ((?:\"[^\"]+\"(?:, )?)+)$")
    fun withinSecondsMyWatchLaterIs(seconds: Int, list: String) {
        val expected = quotedNames(list)
        Wait.until("Watch Later to be $expected", seconds * 1000L) {
            assertEquals(expected, StatePlaylists.instance.getWatchLater().map { it.name })
        }
    }

    @Then("^within (\\d+) seconds the playlist \"([^\"]+)\" holds ((?:\"[^\"]+\"(?:, )?)+)$")
    fun withinSecondsThePlaylistHolds(seconds: Int, name: String, list: String) {
        val expected = quotedNames(list)
        Wait.until("playlist '$name' to hold $expected", seconds * 1000L) {
            val p = StatePlaylists.instance.getPlaylists().singleOrNull { it.name == name }
            assertNotNull("playlist '$name'", p)
            assertEquals(expected, p!!.videos.map { it.name })
        }
    }

    @Then("I see Watch Later and the playlists")
    fun iSeeWatchLaterAndThePlaylists() {
        if (Backdoor.onMain { StatePlayer.instance.currentVideo } != null)
            PlayerUi.minimize()
        NavUi.openWatchLater()
        Thread.sleep(800)
        shot("watch-later")
        NavUi.openTab("Playlists")
        Thread.sleep(800)
        shot("playlists")
    }

    @Then("^I see the playlist \"([^\"]+)\"$")
    fun iSeeThePlaylist(name: String) {
        NavUi.openPlaylist(name)
        Thread.sleep(800)
        shot("playlist-" + name.replace(Regex("[^A-Za-z0-9]+"), "-"))
    }

    @Then("the server lists every command as applied")
    fun theServerListsEveryCommandAsApplied() {
        Wait.until("the server to have every command's report") {
            for (id in posted)
                assertEquals("command $id", "applied", command(id)["state"]!!.jsonPrimitive.content)
        }
    }

    @Then("^the server lists that command as failed: (.+)$")
    fun theServerListsThatCommandAsFailed(reason: String) {
        val id = lastCommand!!
        Wait.until("command $id to be reported failed", 15_000) {
            val c = command(id)
            assertEquals("failed", c["state"]!!.jsonPrimitive.content)
            assertEquals(reason, c["reason"]!!.jsonPrimitive.content)
        }
    }

    @Then("the server shows my queue as it is now")
    fun theServerShowsMyQueue() {
        Wait.until("the server's copy of the play queue") {
            val q = serverLists()["queue"]!!.jsonObject
            assertEquals(true, q["live"]!!.jsonPrimitive.booleanOrNull)
            assertEquals(Backdoor.onMain { StatePlayer.instance.getQueue().map { it.name } }, titles(q["items"]))
        }
    }

    @Then("the server shows my Watch Later and playlists as they are now")
    fun theServerShowsMyWatchLaterAndPlaylists() {
        Wait.until("the server's copy of Watch Later and the playlists") {
            val s = serverLists()
            assertEquals(StatePlaylists.instance.getWatchLater().map { it.name }, titles(s["watch_later"]!!.jsonObject["items"]))
            val server = s["playlists"]!!.jsonArray.associate { it.jsonObject["name"]!!.jsonPrimitive.content to titles(it.jsonObject["items"]) }
            val local = StatePlaylists.instance.getPlaylists().filter { it.id != StatePlaylists.LAST_QUEUE_PLAYLIST_ID }
                .associate { it.name to it.videos.map { v -> v.name } }
            assertEquals(local, server)
        }
    }

    @Then("^a notification from \"([^\"]+)\" says \"(.+)\"$")
    fun aNotificationSays(title: String, text: String) {
        device.openNotification()
        assertNotNull("a notification titled '$title'", device.wait(Until.findObject(By.text(title)), 15_000))
        val found = device.wait(Until.findObject(By.textContains(text)), 15_000)
        assertNotNull("a notification '$title: $text'", found)
        Thread.sleep(800)
        shot("notification-" + System.currentTimeMillis())
        closeShade()
        Thread.sleep(800)
    }
    //endregion

    companion object {
        private const val SERVER = "http://subfeed.wingert.internal"
        private const val TAG = "SubfeedCommandSteps"
        private const val BIG = 100
        private fun bigId(n: Int) = "ciel" + n.toString().padStart(7, '0')
        private fun bigUrl(n: Int) = "https://www.youtube.com/watch?v=" + bigId(n)
    }
}

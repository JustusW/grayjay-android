package com.futo.platformplayer.subfeed

import com.futo.platformplayer.subfeed.HomeRestoreLogic.Plugin
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The one-time restore of 421050: every Home visibility the removed "Home shows only subfeed" switched off goes
 * back, then the record is deleted and it never runs again.
 */
class HomeRestoreLogicTests {
    private val self = SubfeedPluginInstaller.PLUGIN_ID
    private val yt = "35ae969a-a7db-11ed-afa1-0242ac120002"
    private val nebula = "nebula"
    private val peertube = "peertube"
    private val odysee = "odysee"

    /** A phone's plugins and its subfeed record, run through the logic the way SubfeedHomeRestore does. */
    private class Phone(val self: String, vararg plugins: Pair<String, Boolean?>) {
        val home = linkedMapOf(*plugins)
        var remembered: Map<String, Boolean?> = mapOf()
        var handled: List<String> = listOf()
        var done = false
        var runs = 0

        fun start() {
            if (!HomeRestoreLogic.due(done, remembered, handled))
                return
            runs++
            val plan = HomeRestoreLogic.plan(home.map { Plugin(it.key, it.value) }, self, remembered, handled)
            for ((id, value) in plan.put) home[id] = value
            val cleared = plan.put.keys + plan.unchanged + plan.gone
            remembered = remembered - cleared
            handled = handled - cleared
            done = remembered.isEmpty() && handled.isEmpty()
        }
    }

    @Test
    fun aRememberedValueIsRestoredExactly() {
        val plan = HomeRestoreLogic.plan(
            listOf(Plugin(self, true), Plugin(yt, false), Plugin(nebula, false), Plugin(peertube, false)), self,
            mapOf(yt to true, nebula to null, peertube to false), listOf(yt, nebula, peertube))
        assertEquals(mapOf(yt to true, nebula to null, peertube to false), plan.put)
        assertTrue(plan.gone.isEmpty())
    }

    @Test
    fun handledButNotRememberedAndOffGoesBackToTheStockDefault() {
        val plan = HomeRestoreLogic.plan(listOf(Plugin(yt, false), Plugin(nebula, false, stockDefault = false)), self, mapOf(), listOf(yt, nebula))
        assertEquals(mapOf(yt to true, nebula to false), plan.put)
    }

    @Test
    fun handledButNotRememberedAndOnIsLeftAlone() {
        val plan = HomeRestoreLogic.plan(listOf(Plugin(yt, true), Plugin(nebula, null)), self, mapOf(), listOf(yt, nebula))
        assertTrue(plan.put.isEmpty())
        assertEquals(listOf(yt, nebula), plan.unchanged)
    }

    @Test
    fun sourcesTheOldCodeNeverTouchedAreLeftAlone() {
        //Odysee is off by the user's own choice and was never in the record; subfeed's own stays as it is
        val phone = Phone(self, self to true, yt to false, odysee to false, peertube to null)
        phone.remembered = mapOf(yt to true)
        phone.handled = listOf(yt)
        phone.start()
        assertEquals(mapOf(self to true, yt to true, odysee to false, peertube to null), phone.home)
    }

    @Test
    fun subfeedsOwnHomeIsNeverChanged() {
        val plan = HomeRestoreLogic.plan(listOf(Plugin(self, true), Plugin(yt, false)), self, mapOf(self to false, yt to true), listOf(self, yt))
        assertFalse(plan.put.containsKey(self))
        assertEquals(mapOf(yt to true), plan.put)
        assertTrue(self in plan.unchanged)
    }

    @Test
    fun uninstalledPluginsAreDroppedFromTheRecord() {
        val plan = HomeRestoreLogic.plan(listOf(Plugin(yt, false)), self, mapOf(yt to true, "gone" to true), listOf(yt, "gone", "gone2"))
        assertEquals(mapOf(yt to true), plan.put)
        assertEquals(listOf("gone", "gone2"), plan.gone)
    }

    @Test
    fun itRunsOnceAndTheRecordIsDeleted() {
        //What 421049 left on his phone: YouTube and Nebula switched off, PeerTube was off before
        val phone = Phone(self, self to true, yt to false, nebula to false, peertube to false, odysee to true)
        phone.remembered = mapOf(yt to true, nebula to null, peertube to false)
        phone.handled = listOf(yt, nebula, peertube)
        phone.start()
        assertEquals(mapOf(self to true, yt to true, nebula to null, peertube to false, odysee to true), phone.home)
        assertTrue(phone.remembered.isEmpty())
        assertTrue(phone.handled.isEmpty())
        assertTrue(phone.done)
        assertEquals(1, phone.runs)

        //Later he switches YouTube's Home off by hand: the next starts never touch it again
        phone.home[yt] = false
        phone.start()
        phone.start()
        assertEquals(1, phone.runs)
        assertEquals(false, phone.home[yt])
    }

    @Test
    fun aFreshInstallHasNothingToDoAndIsMarkedDone() {
        assertTrue(HomeRestoreLogic.due(false, mapOf(), listOf()))
        val plan = HomeRestoreLogic.plan(listOf(Plugin(self, true), Plugin(yt, true)), self, mapOf(), listOf())
        assertTrue(plan.put.isEmpty() && plan.gone.isEmpty() && plan.unchanged.isEmpty())
        assertFalse(HomeRestoreLogic.due(true, mapOf(), listOf()))
    }

    @Test
    fun aFailedSaveStaysDueForTheNextStart() {
        assertTrue(HomeRestoreLogic.due(false, mapOf(yt to true), listOf(yt)))
        assertTrue(HomeRestoreLogic.due(true, mapOf(), listOf(yt)))
    }

    @Test
    fun theRecordFromAnOldStateFileLoadsAndTheDoneFlagSurvives() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        //A state written by 421049 (home-only active)
        val old = json.decodeFromString<SubfeedState>(
            """{"enabled":true,"homeOnlyRemembered":{"$yt":true,"$nebula":null},"homeOnlyHandled":["$yt","$nebula"],"homeOnlyStatus":"only subfeed"}""")
        assertEquals(mapOf(yt to true, nebula to null), old.homeOnlyRemembered)
        assertTrue(old.homeOnlyRemembered.containsKey(nebula))
        assertEquals(listOf(yt, nebula), old.homeOnlyHandled)
        assertFalse(old.homeRestoreDone)
        val after = old.copy(homeOnlyRemembered = mapOf(), homeOnlyHandled = listOf(), homeOnlyStatus = null, homeRestoreDone = true)
        val back = json.decodeFromString<SubfeedState>(json.encodeToString(after))
        assertTrue(back.homeRestoreDone)
        assertTrue(back.homeOnlyRemembered.isEmpty() && back.homeOnlyHandled.isEmpty())
    }

    @Test
    fun nothingInTheAppSwitchesAHomeVisibilityOffAnymore() {
        val dir = listOf(File("src/main/java/com/futo/platformplayer"), File("app/src/main/java/com/futo/platformplayer"))
            .first { it.isDirectory }
        val offenders = dir.walkTopDown().filter { it.name.endsWith(".kt") }
            .flatMap { f -> f.readLines().mapIndexedNotNull { i, l -> if (Regex("enableHome\\s*=\\s*false").containsMatchIn(l)) "${f.name}:${i + 1}" else null } }
            .toList()
        assertEquals(listOf<String>(), offenders)
        assertFalse(File(dir, "subfeed/SubfeedHomeOnly.kt").exists())
    }
}

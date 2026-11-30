package com.futo.platformplayer.subfeed

import com.futo.platformplayer.subfeed.HomeOnlyLogic.Plugin
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home shows only subfeed: remember once, switch off, respect a hand-made change, restore exactly. */
class HomeOnlyLogicTests {
    private val self = SubfeedPluginInstaller.PLUGIN_ID
    private val yt = "35ae969a-a7db-11ed-afa1-0242ac120002"
    private val nebula = "nebula"
    private val peertube = "peertube"

    /** The plugins' Home values and the subfeed record, run through the logic the way SubfeedHomeOnly does. */
    private class Phone(vararg plugins: Pair<String, Boolean?>) {
        val home = linkedMapOf(*plugins)
        var remembered: Map<String, Boolean?> = mapOf()
        var handled: List<String> = listOf()

        fun apply(self: String) {
            val plan = HomeOnlyLogic.apply(home.map { Plugin(it.key, it.value) }, self, remembered, handled)
            remembered = remembered + plan.remember
            for (id in plan.switchOff) home[id] = false
            handled = (handled + plan.handled).distinct()
        }

        fun restore() {
            val plan = HomeOnlyLogic.restore(remembered, home.keys)
            for ((id, value) in plan.put) home[id] = value
            remembered = remembered - (plan.put.keys + plan.gone)
            if (remembered.isEmpty()) handled = listOf()
        }
    }

    @Test
    fun everyOtherPluginIsRememberedAndSwitchedOffSubfeedIsNotTouched() {
        val plan = HomeOnlyLogic.apply(
            listOf(Plugin(self, true), Plugin(yt, true), Plugin(nebula, null), Plugin(peertube, false)), self, mapOf(), listOf())
        assertEquals(mapOf(yt to true, nebula to null, peertube to false), plan.remember)
        assertEquals(listOf(yt, nebula), plan.switchOff)
        assertEquals(listOf(peertube), plan.alreadyOff)
        assertFalse(self in plan.handled)
        assertFalse(plan.remember.containsKey(self))
    }

    @Test
    fun aHandledPluginIsNeverSwitchedOffAgain() {
        //He switched YouTube's Home back on by hand after it was handled
        val plan = HomeOnlyLogic.apply(listOf(Plugin(self, true), Plugin(yt, true)), self, mapOf(yt to true), listOf(yt))
        assertTrue(plan.handled.isEmpty())
        assertTrue(plan.remember.isEmpty())
    }

    @Test
    fun aPluginAddedLaterIsHandledOnTheNextRound() {
        val plan = HomeOnlyLogic.apply(listOf(Plugin(self, true), Plugin(yt, false), Plugin(nebula, true)), self, mapOf(yt to true), listOf(yt))
        assertEquals(mapOf(nebula to true), plan.remember)
        assertEquals(listOf(nebula), plan.switchOff)
    }

    @Test
    fun aRoundThatFailedHalfWayKeepsTheOriginalValue() {
        //Remembered as on, switched off, but the round died before it was marked handled: retried, value stays "on"
        val plan = HomeOnlyLogic.apply(listOf(Plugin(yt, false)), self, mapOf(yt to true), listOf())
        assertTrue(plan.remember.isEmpty())
        assertEquals(listOf(yt), plan.handled)
        val restore = HomeOnlyLogic.restore(mapOf(yt to true), listOf(yt))
        assertEquals(mapOf(yt to true), restore.put)
    }

    @Test
    fun restorePutsBackExactlyAndDropsUninstalledPlugins() {
        val plan = HomeOnlyLogic.restore(mapOf(yt to true, nebula to null, peertube to false, "gone" to true), listOf(self, yt, nebula, peertube))
        assertEquals(mapOf(yt to true, nebula to null, peertube to false), plan.put)
        assertEquals(listOf("gone"), plan.gone)
    }

    @Test
    fun activeOnlyWithSyncOnAndThePluginInstalledAndEnabled() {
        assertTrue(HomeOnlyLogic.active(true, true, true))
        assertFalse(HomeOnlyLogic.active(false, true, true))
        assertFalse(HomeOnlyLogic.active(true, false, false))
        assertFalse(HomeOnlyLogic.active(true, true, false))
    }

    @Test
    fun aFullCycleEndsExactlyWhereItStarted() {
        val phone = Phone(self to true, yt to true, nebula to null, peertube to false)
        val before = LinkedHashMap(phone.home)

        phone.apply(self)
        assertEquals(mapOf(self to true, yt to false, nebula to false, peertube to false), phone.home)

        //He switches YouTube back on by hand: the next rounds leave it on
        phone.home[yt] = true
        phone.apply(self)
        phone.apply(self)
        assertEquals(true, phone.home[yt])

        //A plugin installed later is handled once
        phone.home["later"] = true
        phone.apply(self)
        assertEquals(false, phone.home["later"])

        phone.restore()
        assertEquals(before + ("later" to true), phone.home)
        assertTrue(phone.remembered.isEmpty())
        assertTrue(phone.handled.isEmpty())

        //Switched on again: a fresh record, everything handled again
        phone.apply(self)
        assertEquals(false, phone.home[yt])
        assertEquals(true, phone.remembered[yt])
    }

    @Test
    fun theRecordSurvivesTheStateFileWithNullValues() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val state = SubfeedState(homeOnlyRemembered = mapOf(yt to true, nebula to null), homeOnlyHandled = listOf(yt, nebula), homeOnlyStatus = "x")
        val back = json.decodeFromString<SubfeedState>(json.encodeToString(state))
        assertEquals(state.homeOnlyRemembered, back.homeOnlyRemembered)
        assertTrue(back.homeOnlyRemembered.containsKey(nebula))
        assertEquals(state.homeOnlyHandled, back.homeOnlyHandled)
        //A state written by 415043 (no record yet) loads with an empty one
        val old = json.decodeFromString<SubfeedState>("""{"enabled":true,"pluginAutoEnabled":true,"pluginStatus":"version 3, enabled"}""")
        assertTrue(old.homeOnlyRemembered.isEmpty())
        assertTrue(old.homeOnlyHandled.isEmpty())
    }
}

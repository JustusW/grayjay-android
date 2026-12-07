package com.futo.platformplayer.subfeed

import android.content.Context
import android.util.Log
import com.futo.platformplayer.activities.MainActivity
import com.futo.platformplayer.fragment.mainactivity.main.HomeFragment
import com.futo.platformplayer.logging.Logger
import com.futo.platformplayer.states.StateApp
import com.futo.platformplayer.states.StatePlatform
import com.futo.platformplayer.states.StatePlugins
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The decisions of [SubfeedHomeRestore], without Android (unit tested).
 *
 * A plugin's Home visibility is SourcePluginDescriptor.appSettings.tabEnabled.enableHome (Boolean?, null = the
 * plugin's default, which JSClient.enableInHome reads as on); the stock default is its config's enableInHome.
 */
object HomeRestoreLogic {
    data class Plugin(val id: String, val home: Boolean?, val stockDefault: Boolean = true)

    /**
     * What the one-time restore does: the values to put back (installed plugins), the remembered or handled ids no
     * longer installed (dropped), and the handled ids that need nothing (on already, or subfeed's own).
     */
    data class Plan(val put: Map<String, Boolean?>, val gone: List<String>, val unchanged: List<String>)

    /**
     * Every remembered value goes back exactly (null stays null). A plugin the old home-only code handled but has no
     * remembered value for goes back to its stock default if it is off now. Subfeed's own Home visibility and every
     * plugin the old code never touched are left alone.
     */
    fun plan(plugins: List<Plugin>, selfId: String, remembered: Map<String, Boolean?>, handled: Collection<String>): Plan {
        val installed = plugins.associateBy { it.id }
        val put = linkedMapOf<String, Boolean?>()
        val gone = mutableListOf<String>()
        val unchanged = mutableListOf<String>()
        for (id in (remembered.keys + handled).distinct()) {
            val plugin = installed[id]
            when {
                plugin == null -> gone.add(id)
                id == selfId -> unchanged.add(id)
                remembered.containsKey(id) -> put[id] = remembered[id]
                plugin.home == false -> put[id] = plugin.stockDefault
                else -> unchanged.add(id)
            }
        }
        return Plan(put, gone, unchanged)
    }

    /** Whether the migration still has to run: not marked done, or something is still recorded. */
    fun due(done: Boolean, remembered: Map<String, Boolean?>, handled: Collection<String>): Boolean =
        !done || remembered.isNotEmpty() || handled.isNotEmpty()
}

/**
 * One-time migration (versionCode 421050): Grayjay 415044 .. 421049 switched off every other source's Home
 * visibility while the subfeed plugin was on ("Home shows only subfeed"). That feature is gone; on the first start of
 * this version every source's Home visibility goes back to the value remembered before it was switched off (a source
 * handled without a remembered value, and off now, goes back to its stock default), then the remembered values and
 * the handled-ids record are deleted from the subfeed state and the migration is marked done, so it never runs again.
 * A source that failed to save stays in the record and is retried on the next start.
 *
 * Every step is logged with tag "subfeed".
 */
object SubfeedHomeRestore {
    private const val TAG = SubfeedPluginInstaller.TAG
    private val lock = Mutex()

    /** Runs the migration if it is still due (app start). Never throws. */
    suspend fun runOnce(ctx: Context) {
        try {
            lock.withLock { runLocked(ctx.applicationContext) }
        } catch (e: Throwable) {
            logW("home restore: unexpected failure, retried on the next start: ${e.javaClass.simpleName}: ${e.message}", e)
        }
    }

    private suspend fun runLocked(ctx: Context) {
        val state = SubfeedStore.state(ctx)
        if (!HomeRestoreLogic.due(state.homeRestoreDone, state.homeOnlyRemembered, state.homeOnlyHandled)) {
            log("home restore: done already, not run again")
            return
        }
        if (state.homeOnlyRemembered.isEmpty() && state.homeOnlyHandled.isEmpty()) {
            SubfeedStore.update(ctx) { it.homeOnlyStatus = null; it.homeRestoreDone = true }
            log("home restore: nothing was switched off by the old home-only code, marked done")
            return
        }
        log("home restore: starting, ${state.homeOnlyRemembered.size} remembered value(s), ${state.homeOnlyHandled.size} handled source(s)")

        //Before Grayjay has loaded its plugins every recorded one would look uninstalled: wait for them
        var waited = 0
        while (!StatePlatform.instance.hasClients && waited < 60_000) {
            delay(500)
            waited += 500
        }
        if (!StatePlatform.instance.hasClients) {
            logW("home restore: Grayjay's plugins are not loaded yet, retried on the next start")
            return
        }

        withContext(Dispatchers.IO) {
            val plugins = StatePlugins.instance.getPlugins().map {
                HomeRestoreLogic.Plugin(it.config.id, it.appSettings.tabEnabled.enableHome, it.config.enableInHome)
            }
            val plan = HomeRestoreLogic.plan(plugins, SubfeedPluginInstaller.PLUGIN_ID, state.homeOnlyRemembered, state.homeOnlyHandled)
            val cleared = mutableListOf<String>()
            var failed = 0
            for ((id, value) in plan.put) {
                try {
                    val descriptor = StatePlugins.instance.getPlugin(id) ?: continue
                    val before = descriptor.appSettings.tabEnabled.enableHome
                    descriptor.appSettings.tabEnabled.enableHome = value
                    StatePlugins.instance.savePlugin(id)
                    cleared.add(id)
                    val how = if (state.homeOnlyRemembered.containsKey(id)) "remembered value" else "stock default (handled, nothing remembered)"
                    log("home restore: ${name(id)} ($id) Home ${before ?: "default"} -> ${value ?: "default"} ($how)")
                } catch (e: Throwable) {
                    failed++
                    logW("home restore: ${name(id)} ($id) failed, retried on the next start", e)
                }
            }
            for (id in plan.unchanged) {
                cleared.add(id)
                log("home restore: ${name(id)} ($id) Home left as it is (${if (id == SubfeedPluginInstaller.PLUGIN_ID) "subfeed's own" else "on already"})")
            }
            for (id in plan.gone) {
                cleared.add(id)
                log("home restore: $id is no longer installed, its record is dropped")
            }
            val after = SubfeedStore.update(ctx) {
                it.homeOnlyRemembered = it.homeOnlyRemembered - cleared.toSet()
                it.homeOnlyHandled = it.homeOnlyHandled - cleared.toSet()
                it.homeOnlyStatus = null
                it.homeRestoreDone = it.homeOnlyRemembered.isEmpty() && it.homeOnlyHandled.isEmpty()
            }
            if (after.homeRestoreDone)
                log("home restore: done, ${plan.put.size} source(s) restored; remembered values deleted, not run again; Home shows ${homeSources()}")
            else
                logW("home restore: $failed source(s) failed, ${after.homeOnlyRemembered.size + after.homeOnlyHandled.size} left in the record, retried on the next start")
            if (plan.put.isNotEmpty())
                reloadHome()
        }
    }

    private fun name(id: String): String = try { StatePlugins.instance.getPlugin(id)?.config?.name ?: id } catch (_: Throwable) { id }

    /** The sources Home reads from now (the same filter as HomeFragment). */
    private fun homeSources(): String = try {
        StatePlatform.instance.getSortedEnabledClient()
            .filter { if (it is com.futo.platformplayer.api.media.platforms.js.JSClient) it.enableInHome else true }
            .joinToString { it.name }.ifEmpty { "nothing" }
    } catch (e: Throwable) { "?" }

    /** Home shows the change at once when it is open (otherwise it reloads by itself when shown). */
    private suspend fun reloadHome() = withContext(Dispatchers.Main) {
        try {
            ((StateApp.instance.activity as? MainActivity)?.fragCurrent as? HomeFragment)?.reloadFeed()
            log("home restore: Home reloaded")
        } catch (e: Throwable) {
            logW("home restore: Home reload failed", e)
        }
    }

    private fun log(text: String) {
        Logger.i(TAG, text)
        try { Log.i(TAG, text) } catch (_: Throwable) { }
    }

    private fun logW(text: String, e: Throwable? = null) {
        Logger.w(TAG, text, e)
        try { Log.w(TAG, text, e) } catch (_: Throwable) { }
    }
}

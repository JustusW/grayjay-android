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
 * The remember / switch off / restore decisions of [SubfeedHomeOnly], without Android (unit tested).
 *
 * A plugin's Home visibility is SourcePluginDescriptor.appSettings.tabEnabled.enableHome (Boolean?, null = the
 * plugin's default, which JSClient.enableInHome reads as on).
 */
object HomeOnlyLogic {
    data class Plugin(val id: String, val home: Boolean?)

    /** What one apply round does: values to remember first (kept once), then the plugins to switch off. */
    data class ApplyPlan(val remember: Map<String, Boolean?>, val switchOff: List<String>, val alreadyOff: List<String>) {
        val handled: List<String> get() = switchOff + alreadyOff
    }

    /** What a restore does: the values to put back (installed plugins) and the remembered ids no longer installed. */
    data class RestorePlan(val put: Map<String, Boolean?>, val gone: List<String>)

    /**
     * Every plugin except subfeed's own that was never handled: its value is remembered (unless a value is remembered
     * already, from a round that failed half way: that one is the original), then it is switched off. A plugin
     * handled before is left alone, so a Home toggle the user switched back on stays on.
     */
    fun apply(plugins: List<Plugin>, selfId: String, remembered: Map<String, Boolean?>, handled: Collection<String>): ApplyPlan {
        val fresh = plugins.filter { it.id != selfId && it.id !in handled }.distinctBy { it.id }
        val remember = fresh.filter { !remembered.containsKey(it.id) }.associate { it.id to it.home }
        val (off, on) = fresh.partition { it.home == false }
        return ApplyPlan(remember, on.map { it.id }, off.map { it.id })
    }

    /** Every remembered value goes back exactly (null stays null); a plugin no longer installed is dropped. */
    fun restore(remembered: Map<String, Boolean?>, installed: Collection<String>): RestorePlan {
        val (present, gone) = remembered.keys.partition { it in installed }
        return RestorePlan(present.associateWith { remembered[it] }, gone)
    }

    /** Whether Home-only applies now: subfeed sync on, the subfeed plugin installed and enabled. */
    fun active(syncOn: Boolean, installed: Boolean, enabled: Boolean): Boolean = syncOn && installed && enabled
}

/**
 * While subfeed sync is on and the subfeed plugin is installed and enabled, Home shows ONLY subfeed (Ciel: so subfeed's
 * rare/favourite ordering holds): the Home visibility (the plugin page's Visibility > Home) of every other plugin is
 * remembered once in the subfeed state (keyed by plugin id) and switched off. Subfeed's own is never touched. A plugin
 * handled once is never switched off again, so a Home toggle the user switches back on by hand stays on.
 *
 * When subfeed sync is switched off, or the subfeed plugin is disabled or uninstalled, every remembered value is put
 * back exactly and the record is cleared.
 *
 * Every step is logged with tag "subfeed"; the last outcome shows in Settings > subfeed > Home. A failure is logged
 * and retried on the next round; it never stops the sync.
 */
object SubfeedHomeOnly {
    private const val TAG = SubfeedPluginInstaller.TAG
    private val lock = Mutex()

    /** One round from the sync: apply or restore depending on the plugin's state. Never throws. */
    suspend fun update(ctx: Context, syncOn: Boolean, reason: String) {
        try {
            lock.withLock { withContext(Dispatchers.IO) { updateLocked(ctx.applicationContext, syncOn, reason) } }
        } catch (e: Throwable) {
            fail(ctx, "home: unexpected failure ($reason)", e)
        }
    }

    /** Puts everything back if anything is remembered (sync switched off). Never throws. */
    suspend fun restoreIfRemembered(ctx: Context, reason: String) {
        try {
            val state = SubfeedStore.state(ctx)
            if (state.homeOnlyRemembered.isEmpty() && state.homeOnlyHandled.isEmpty())
                return
            //Before Grayjay has loaded its plugins every remembered one would look uninstalled: wait for them
            var waited = 0
            while (!StatePlatform.instance.hasClients && waited < 60_000) {
                delay(500)
                waited += 500
            }
            if (!StatePlatform.instance.hasClients) {
                fail(ctx, "home: Grayjay's plugins are not loaded yet, retried when the app comes back ($reason)", null)
                return
            }
            lock.withLock { withContext(Dispatchers.IO) { restoreLocked(ctx.applicationContext, reason) } }
        } catch (e: Throwable) {
            fail(ctx, "home: unexpected failure ($reason)", e)
        }
    }

    private suspend fun updateLocked(ctx: Context, syncOn: Boolean, reason: String) {
        if (!StatePlatform.instance.hasClients) {
            log("home: Grayjay's plugins are not loaded yet, next round ($reason)")
            return
        }
        val installed = StatePlugins.instance.getPlugin(SubfeedPluginInstaller.PLUGIN_ID) != null
        val enabled = StatePlatform.instance.isClientEnabled(SubfeedPluginInstaller.PLUGIN_ID)
        if (!HomeOnlyLogic.active(syncOn, installed, enabled)) {
            val why = when {
                !syncOn -> "subfeed sync is off"
                !installed -> "the subfeed plugin is not installed"
                else -> "the subfeed plugin is disabled"
            }
            val state = SubfeedStore.state(ctx)
            if (state.homeOnlyRemembered.isEmpty() && state.homeOnlyHandled.isEmpty()) {
                if (state.homeOnlyStatus == null || !state.homeOnlyStatus!!.startsWith("off"))
                    SubfeedStore.update(ctx) { it.homeOnlyStatus = "off: $why" }
                return
            }
            log("home: $why ($reason), restoring")
            restoreLocked(ctx, "$why, $reason")
            return
        }

        val plugins = StatePlugins.instance.getPlugins().map { HomeOnlyLogic.Plugin(it.config.id, it.appSettings.tabEnabled.enableHome) }
        val state = SubfeedStore.state(ctx)
        val plan = HomeOnlyLogic.apply(plugins, SubfeedPluginInstaller.PLUGIN_ID, state.homeOnlyRemembered, state.homeOnlyHandled)
        if (plan.handled.isEmpty()) {
            val status = statusText(state)
            if (state.homeOnlyStatus != status)
                SubfeedStore.update(ctx) { it.homeOnlyStatus = status }
            return
        }

        //The original values first, so a failure half way never loses one
        if (plan.remember.isNotEmpty()) {
            SubfeedStore.update(ctx) { it.homeOnlyRemembered = it.homeOnlyRemembered + plan.remember }
            for ((id, value) in plan.remember)
                log("home: remembered ${name(id)} ($id) Home = ${value ?: "default"}")
        }

        val done = mutableListOf<String>()
        var failed = 0
        for (id in plan.switchOff) {
            try {
                val descriptor = StatePlugins.instance.getPlugin(id) ?: continue
                descriptor.appSettings.tabEnabled.enableHome = false
                StatePlugins.instance.savePlugin(id)
                done.add(id)
                log("home: ${name(id)} ($id) Home switched off")
            } catch (e: Throwable) {
                failed++
                logW("home: switching off Home for ${name(id)} ($id) failed, next round", e)
            }
        }
        for (id in plan.alreadyOff) {
            done.add(id)
            log("home: ${name(id)} ($id) Home was off already")
        }
        val after = SubfeedStore.update(ctx) { it.homeOnlyHandled = (it.homeOnlyHandled + done).distinct() }
        val status = statusText(after) + if (failed > 0) ", $failed failed (next round)" else ""
        SubfeedStore.update(ctx) { it.homeOnlyStatus = status }
        log("home: applied ($reason): $status; Home shows ${homeSources()}")
        if (plan.switchOff.isNotEmpty())
            reloadHome()
    }

    private suspend fun restoreLocked(ctx: Context, reason: String) {
        val state = SubfeedStore.state(ctx)
        val installed = StatePlugins.instance.getPlugins().map { it.config.id }
        val plan = HomeOnlyLogic.restore(state.homeOnlyRemembered, installed)
        val restored = mutableListOf<String>()
        var failed = 0
        for ((id, value) in plan.put) {
            try {
                val descriptor = StatePlugins.instance.getPlugin(id) ?: continue
                descriptor.appSettings.tabEnabled.enableHome = value
                StatePlugins.instance.savePlugin(id)
                restored.add(id)
                log("home: ${name(id)} ($id) Home restored to ${value ?: "default"}")
            } catch (e: Throwable) {
                failed++
                logW("home: restoring Home for ${name(id)} ($id) failed, next round", e)
            }
        }
        for (id in plan.gone)
            log("home: $id is no longer installed, its remembered Home value is dropped")
        val cleared = restored + plan.gone
        val after = SubfeedStore.update(ctx) {
            it.homeOnlyRemembered = it.homeOnlyRemembered - cleared.toSet()
            //The record is cleared once everything is back (handled ids without a remembered value need nothing back)
            it.homeOnlyHandled = if (it.homeOnlyRemembered.isEmpty()) listOf() else it.homeOnlyHandled - cleared.toSet()
        }
        val status = if (failed == 0 && after.homeOnlyRemembered.isEmpty())
            "off: restored ${restored.size} source(s) ($reason)"
        else
            "restoring: ${restored.size} restored, $failed failed (next round) ($reason)"
        SubfeedStore.update(ctx) { it.homeOnlyStatus = status }
        log("home: $status; Home shows ${if (StatePlatform.instance.hasClients) homeSources() else "-"}")
        if (restored.isNotEmpty())
            reloadHome()
    }

    private fun statusText(state: SubfeedState): String =
        "only subfeed: ${state.homeOnlyHandled.size} other source(s) handled, ${state.homeOnlyRemembered.size} remembered"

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
            log("home: Home reloaded")
        } catch (e: Throwable) {
            logW("home: Home reload failed", e)
        }
    }

    private fun fail(ctx: Context, what: String, e: Throwable?) {
        val text = if (e != null) "$what: ${e.javaClass.simpleName}: ${e.message}" else what
        logW(text, e)
        try {
            SubfeedStore.update(ctx) { it.homeOnlyStatus = text.removePrefix("home: ") }
        } catch (_: Throwable) {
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

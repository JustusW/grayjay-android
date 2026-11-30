package com.futo.platformplayer.subfeed

import android.content.Context
import android.util.Log
import com.futo.platformplayer.SignatureProvider
import com.futo.platformplayer.activities.MainActivity
import com.futo.platformplayer.api.http.ManagedHttpClient
import com.futo.platformplayer.api.media.platforms.js.JSClient
import com.futo.platformplayer.api.media.platforms.js.SourcePluginConfig
import com.futo.platformplayer.api.media.platforms.js.SourcePluginDescriptor
import com.futo.platformplayer.fragment.mainactivity.main.HomeFragment
import com.futo.platformplayer.logging.Logger
import com.futo.platformplayer.states.StateApp
import com.futo.platformplayer.states.StatePlatform
import com.futo.platformplayer.states.StatePlugins
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.net.URL

/**
 * Installs, updates and enables the subfeed Grayjay plugin by itself, with no dialog (Justus: zero taps). Runs on every
 * subfeed sync round. Only this ONE plugin: the served config must carry [PLUGIN_ID] and [PUBLIC_KEY] (Justus's
 * Grayjay key, pinned here), and the script must verify against the pinned key. Anything else is refused and logged;
 * no other plugin is ever installed, changed, enabled or disabled here.
 *
 * Every step and every failure is logged with tag "subfeed" (logcat: INTERNAL;subfeed) and the outcome is kept in
 * SubfeedState.pluginStatus (shown in the subfeed settings), so a device report shows the cause. A failure never
 * breaks the sync; the next round tries again.
 */
object SubfeedPluginInstaller {
    const val TAG = "subfeed"
    const val PLUGIN_ID = "37b8a295-ddde-4e66-b21f-9ed918151ec7"
    /** Justus's Grayjay key (E:\code\android\keystore\grayjay-personal.jks, 4096-bit RSA, sha256 1ee731c4...91f5e8). */
    const val PUBLIC_KEY = "MIICIjANBgkqhkiG9w0BAQEFAAOCAg8AMIICCgKCAgEAnKGRlXcXQQXRuk446FZ0sBqMdYyb7OpLh2gMooQvHKILyF6EeVHt3koHsp+1tclwvE8JyfljWwXYIIIOTLXRrM8OFh24nydHaHx7wErY9gzbDMHMWwNqBlSyUey3BNZlQ/KfezaGLVGO2DzzOTI7v9WDvZRvU8yQ7q7TZS+HdAaG9z8HLv5Ho5oheTeraAEyPhYztiQPMdJfXnrcf+Ry0BZVMpbAMgTLnwrxbMuW9YyyMc/pwRydm7gef0DKh6TfXW3SHZgMBuffvDX9shHVDBDyCvDK9Lt5bOdAHQH31gQ4ByLQayvPjED4Cg9u+w8vNbxZOkypbEgtsGy5korjtZdlQfayiaolCjj78SgcMgIIvVkG1rlgSiPxkzHrISwOxSezI3UkGIX/GaebGOsvvI6ekLTl8lWmMV4UgEbFTwzWA+2lWRCC02bjMlPSlxifCXx+Ke9n4ES4cpRCawKWroNlpy8+HlRxiiCa8EAu7DcmpMryrYois/JIaVTmJUKcbWY0euZyBG90dqeAARHcSkBEN0/QsWiGhGYbKV7Z0Sfr9OabCtAEiDmxnmnqetXXnUx56L3BiHNEt5MWzbuZpzs04lJvkyNmBEXWrCcUDQPtKnqLCXdPlf1iF06YU6bIClvvhTv6LJWIe6XnSJ/y4i3s047gffjsvouykPRce5cCAwEAAQ=="
    const val CONFIG_PATH = "/plugin/config.json"

    private val running = Mutex()

    /** The config.json URL under the subfeed server's base URL. */
    fun configUrl(baseUrl: String): String = baseUrl.trim().trimEnd('/') + CONFIG_PATH

    /**
     * Whether a served config may be installed: exactly the pinned id and key, signed. Null when it may, else the
     * reason it is refused.
     */
    fun refusal(id: String?, publicKey: String?, signature: String?): String? = when {
        id != PLUGIN_ID -> "plugin id $id is not the subfeed plugin's ($PLUGIN_ID)"
        publicKey != PUBLIC_KEY -> "plugin key is not Justus's pinned Grayjay key"
        signature.isNullOrBlank() -> "plugin config has no scriptSignature"
        else -> null
    }

    /** Install (none installed) or update (served version higher) the plugin. */
    fun needsInstall(installedVersion: Int?, servedVersion: Int): Boolean = installedVersion == null || servedVersion > installedVersion

    /** One round: never throws. A round already running is not started twice. */
    suspend fun ensure(ctx: Context, baseUrl: String) {
        if (!running.tryLock()) {
            log("plugin: a check is running already, skipped")
            return
        }
        try {
            withContext(Dispatchers.IO) { ensureLocked(ctx.applicationContext, baseUrl) }
        } catch (e: Throwable) {
            fail(ctx, "plugin: unexpected failure", e)
        } finally {
            running.unlock()
        }
    }

    private suspend fun ensureLocked(ctx: Context, baseUrl: String) {
        //Grayjay loads its plugins at start (StatePlatform.updateAvailableClients); installing alongside that load
        //would race it, so the first round of a cold start waits for it (at most a minute, then the next round)
        var waited = 0
        while (!StatePlatform.instance.hasClients && waited < 60_000) {
            delay(500)
            waited += 500
        }
        if (!StatePlatform.instance.hasClients) {
            fail(ctx, "plugin: Grayjay's plugins are not loaded yet, next round", null)
            return
        }

        val url = configUrl(baseUrl)
        log("plugin: fetching $url")
        val client = ManagedHttpClient()
        client.setTimeout(15_000)
        val configJson = try {
            client.get(url).use { r ->
                if (!r.isOk) throw IllegalStateException("HTTP ${r.code}")
                r.body?.string().takeUnless { it.isNullOrBlank() } ?: throw IllegalStateException("empty answer")
            }
        } catch (e: Throwable) {
            fail(ctx, "plugin: config $url not fetched", e)
            return
        }
        val config = try {
            SourcePluginConfig.fromJson(configJson, url)
        } catch (e: Throwable) {
            fail(ctx, "plugin: config $url is not a plugin config", e)
            return
        }
        refusal(config.id, config.scriptPublicKey, config.scriptSignature)?.let {
            fail(ctx, "plugin: refused, $it", null)
            return
        }

        val installed = StatePlugins.instance.getPlugin(PLUGIN_ID)
        log("plugin: served version ${config.version}, installed ${installed?.config?.version ?: "none"}")
        if (needsInstall(installed?.config?.version, config.version)) {
            if (!config.isSupportedByApp()) {
                fail(ctx, "plugin: version ${config.version} needs a newer Grayjay (${config.getRequiredAppVersion()})", null)
                return
            }
            //The script next to the config that was fetched (the config's own sourceUrl may name another host)
            val scriptUrl = try { URL(URL(url), config.scriptUrl).toString() } catch (e: Throwable) { config.absoluteScriptUrl }
            log("plugin: fetching script $scriptUrl")
            val script = try {
                client.get(scriptUrl).use { r ->
                    if (!r.isOk) throw IllegalStateException("HTTP ${r.code}")
                    r.body?.string().takeUnless { it.isNullOrEmpty() } ?: throw IllegalStateException("empty script")
                }
            } catch (e: Throwable) {
                fail(ctx, "plugin: script $scriptUrl not fetched", e)
                return
            }
            val verified = try { SignatureProvider.verify(script, config.scriptSignature!!, PUBLIC_KEY) } catch (e: Throwable) {
                fail(ctx, "plugin: signature check failed", e)
                return
            }
            if (!verified) {
                fail(ctx, "plugin: script signature does not verify with the pinned key, not installed", null)
                return
            }
            log("plugin: signature verified with the pinned key")

            //Grayjay's own install path (StatePlugins.installPluginBackground) without its dialogs
            try {
                StatePlugins.instance.whileUpdating(PLUGIN_ID) {
                    JSClient(ctx, SourcePluginDescriptor(config), null, script).validate()
                    log("plugin: script validated")
                    val icon = config.absoluteIconUrl?.let { iconUrl ->
                        try {
                            client.get(iconUrl).use { r -> if (r.isOk) r.body?.bytes() else null }
                        } catch (e: Throwable) {
                            logW("plugin: icon $iconUrl not fetched, installing without", e)
                            null
                        }
                    }
                    StatePlugins.instance.createPlugin(config, script, icon, installed != null)?.let { throw it }
                    StatePlugins.instance.clearUpdateAvailable(config)
                    log("plugin: ${if (installed == null) "installed" else "updated ${installed.config.version} ->"} version ${config.version}")
                    StatePlatform.instance.updateAvailableClients(ctx)
                    log("plugin: Grayjay's plugins reloaded")
                }
            } catch (e: Throwable) {
                fail(ctx, "plugin: install of version ${config.version} failed", e)
                return
            }
        }

        //Enabled like the toggle under Sources: on the first install, and once on a phone where it was there already
        //(Justus's manual attempts); after that a user who switches it off keeps it off
        val state = SubfeedStore.state(ctx)
        val enabled = StatePlatform.instance.isClientEnabled(PLUGIN_ID)
        if (!enabled && (installed == null || !state.pluginAutoEnabled)) {
            try {
                StatePlatform.instance.enableClient(listOf(PLUGIN_ID))
                log("plugin: enabled (enabled now: ${StatePlatform.instance.getEnabledClients().joinToString { it.name }})")
            } catch (e: Throwable) {
                fail(ctx, "plugin: enabling failed", e)
                return
            }
        }
        if (!state.pluginAutoEnabled)
            SubfeedStore.update(ctx) { it.pluginAutoEnabled = true }

        val nowEnabled = StatePlatform.instance.isClientEnabled(PLUGIN_ID)
        val version = StatePlugins.instance.getPlugin(PLUGIN_ID)?.config?.version
        val status = "version $version, ${if (nowEnabled) "enabled" else "disabled (switched off under Sources)"}"
        if (installed == null || installed.config.version != version || !enabled && nowEnabled) {
            log("plugin: done, $status; Home reloads")
            reloadHome()
        } else
            log("plugin: up to date, $status")
        SubfeedStore.update(ctx) { it.pluginStatus = status }
    }

    /** Home shows the plugin's feed at once when it is open (otherwise it reloads by itself when shown). */
    private suspend fun reloadHome() = withContext(Dispatchers.Main) {
        try {
            ((StateApp.instance.activity as? MainActivity)?.fragCurrent as? HomeFragment)?.reloadFeed()
        } catch (e: Throwable) {
            logW("plugin: Home reload failed", e)
        }
    }

    private fun fail(ctx: Context, what: String, e: Throwable?) {
        val text = if (e != null) "$what: ${e.javaClass.simpleName}: ${e.message}" else what
        logW(text, e)
        try {
            SubfeedStore.update(ctx) { it.pluginStatus = text.removePrefix("plugin: ") }
        } catch (_: Throwable) {
        }
    }

    //Grayjay's Logger writes only when logging is switched on in its settings (release builds); the plugin steps go to
    //logcat (tag "subfeed") always as well, so any device report shows them
    private fun log(text: String) {
        Logger.i(TAG, text)
        try { Log.i(TAG, text) } catch (_: Throwable) { }
    }

    private fun logW(text: String, e: Throwable? = null) {
        Logger.w(TAG, text, e)
        try { Log.w(TAG, text, e) } catch (_: Throwable) { }
    }
}

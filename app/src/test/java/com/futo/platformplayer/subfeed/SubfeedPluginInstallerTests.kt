package com.futo.platformplayer.subfeed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

/** The auto-install takes exactly the one pinned plugin: its id, Justus's key, signed; never anything else. */
class SubfeedPluginInstallerTests {
    private val id = SubfeedPluginInstaller.PLUGIN_ID
    private val key = SubfeedPluginInstaller.PUBLIC_KEY

    @Test
    fun thePinnedKeyIsJustussGrayjayKey() {
        val sha = MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(key)).joinToString("") { "%02x".format(it) }
        assertEquals("1ee731c4c2cbc1db1f059d6607419b0c147436bc04ae19ee62ea34b3d391f5e8", sha)
    }

    @Test
    fun onlyThePinnedPluginIsAccepted() {
        assertNull(SubfeedPluginInstaller.refusal(id, key, "sig"))
        assertNotNull(SubfeedPluginInstaller.refusal("another-id", key, "sig"))
        assertNotNull(SubfeedPluginInstaller.refusal(null, key, "sig"))
        assertNotNull(SubfeedPluginInstaller.refusal(id, key.replaceFirst('A', 'B'), "sig"))
        assertNotNull(SubfeedPluginInstaller.refusal(id, null, "sig"))
        assertNotNull(SubfeedPluginInstaller.refusal(id, key, null))
        assertNotNull(SubfeedPluginInstaller.refusal(id, key, " "))
    }

    @Test
    fun installsWhenMissingOrNewerOnly() {
        assertTrue(SubfeedPluginInstaller.needsInstall(null, 3))
        assertTrue(SubfeedPluginInstaller.needsInstall(3, 4))
        assertFalse(SubfeedPluginInstaller.needsInstall(3, 3))
        assertFalse(SubfeedPluginInstaller.needsInstall(4, 3))
    }

    @Test
    fun configUrlIsUnderTheServer() {
        assertEquals("http://subfeed.wingert.internal/plugin/config.json", SubfeedPluginInstaller.configUrl("http://subfeed.wingert.internal"))
        assertEquals("http://10.0.2.2:8772/plugin/config.json", SubfeedPluginInstaller.configUrl(" http://10.0.2.2:8772/ "))
    }
}

package com.futo.platformplayer.e2e.steps

import android.app.NotificationManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import com.futo.platformplayer.Settings
import com.futo.platformplayer.e2e.support.Backdoor
import com.futo.platformplayer.e2e.support.FeedUi
import com.futo.platformplayer.e2e.support.Fixture
import com.futo.platformplayer.e2e.support.PlayerControl
import com.futo.platformplayer.e2e.support.PlayerUi
import com.futo.platformplayer.e2e.support.Wait
import com.futo.platformplayer.receivers.MediaControlReceiver
import com.futo.platformplayer.states.StateApp
import io.cucumber.java.After
import io.cucumber.java.en.Given
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class ConnectionLossSteps {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private var wentOffline = false

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    private fun retryLockHeld() = shell("dumpsys power").lines().any { it.contains("PARTIAL_WAKE_LOCK") && it.contains("Grayjay:PlaybackRetry") }

    @Given("the video server is unreachable")
    fun theVideoServerIsUnreachable() {
        FeedUi.bringIntoView("Video 01")
        Fixture.suspendMediaServer()
    }

    @When("the video server is reachable again")
    fun theVideoServerIsReachableAgain() = Fixture.resumeMediaServer(instrumentation.targetContext, instrumentation.context)

    @Given("^playback may resume within 10 seconds of a loss$")
    fun playbackMayResumeWithin10Seconds() {
        Settings.instance.playback.connectivityLossRestart = 1
    }

    @Given("the phone is offline")
    fun thePhoneIsOffline() {
        wentOffline = true
        shell("svc wifi disable")
        shell("svc data disable")
        Wait.until("the network to be gone") { assertFalse(StateApp.instance.hasDefaultNetwork) }
    }

    @After(order = 30000)
    fun backOnline() {
        if (!wentOffline) return
        shell("svc wifi enable")
        shell("svc data enable")
    }

    @When("^I open \"([^\"]+)\"$")
    fun iOpen(name: String) {
        FeedUi.tap(name)
        PlayerUi.waitUntilPlaying(name)
    }

    @Then("the load error is shown")
    fun theLoadErrorIsShown() {
        Wait.until("the load error", timeoutMs = 40_000) { assertTrue(device.hasObject(By.text("Failed to load media"))) }
    }

    @Then("no load error is shown")
    fun noLoadErrorIsShown() {
        Thread.sleep(3000)
        assertFalse(device.hasObject(By.text("Failed to load media")))
    }

    @When("I press Retry in the load error")
    fun iPressRetry() = device.findObject(By.text("Retry")).click()

    @Then("^\"([^\"]+)\" really plays$")
    fun reallyPlays(name: String) {
        PlayerUi.waitUntilPlaying(name)
        Wait.until("the player to play") { assertTrue(PlayerControl.actual().let { it.second && it.first > 1000 }) }
        assertFalse(device.hasObject(By.text("Failed to load media")))
    }

    @Then("the notification offers Play")
    fun theNotificationOffersPlay() {
        val manager = instrumentation.targetContext.getSystemService(NotificationManager::class.java)
        Wait.until("the notification to offer Play") {
            val actions = manager.activeNotifications.flatMap { n -> n.notification.actions?.map { it.title.toString() } ?: listOf() }
            assertTrue("$actions", "Play" in actions)
            assertFalse("$actions", "Pause" in actions)
        }
    }

    //The waits are 0.5, 2 and 5 s, each held a second longer: only the third can still run 1.5 s after the pause
    @When("playback is paused during the last retry's wait")
    fun playbackIsPausedDuringTheLastRetry() {
        var holds = 0
        var held = false
        Wait.until("the third retry's wake lock", timeoutMs = 30_000) {
            val now = retryLockHeld()
            if (now && !held) holds++
            held = now
            assertEquals(3, holds)
        }
        Backdoor.onMain { MediaControlReceiver.onPauseReceived.emit() }
    }

    @Then("the retry wake lock is released at once")
    fun theRetryWakeLockIsReleasedAtOnce() {
        val paused = SystemClock.uptimeMillis()
        Wait.until("the wake lock to be released", timeoutMs = 1500) { assertFalse(retryLockHeld()) }
        assertTrue(SystemClock.uptimeMillis() - paused < 2500)
    }
}

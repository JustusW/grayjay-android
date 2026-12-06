package com.futo.platformplayer.e2e.steps

import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.futo.platformplayer.activities.MainActivity
import com.futo.platformplayer.e2e.World
import com.futo.platformplayer.e2e.support.App
import com.futo.platformplayer.e2e.support.Backdoor
import com.futo.platformplayer.e2e.support.NavUi
import com.futo.platformplayer.e2e.support.PlayerUi
import com.futo.platformplayer.fragment.mainactivity.main.VideoDetailFragment
import com.futo.platformplayer.e2e.support.Wait
import com.futo.platformplayer.e2e.support.quotedNames
import com.futo.platformplayer.queue.QueueSnapshot
import com.futo.platformplayer.states.StateApp
import com.futo.platformplayer.states.StatePlayer
import com.futo.platformplayer.stores.FragmentedStorage
import com.futo.platformplayer.stores.QueuePositionStorage
import com.futo.platformplayer.stores.QueueSnapshotStorage
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.io.File

/**
 * 418047 regression (queue-stale): what the queue looks like is what is on disk, also in a process the subfeed worker
 * started. 418046 kept the queue in memory correctly but dropped every save made after the scope it was loaded under
 * had ended, so these steps read the file itself, not the in-memory state.
 */
class QueueDiskSteps {
    private val snapshotFile: File
        get() = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "${QueueSnapshotStorage::class.java.name}.json")

    private fun onDisk(): QueueSnapshot = QueueSnapshot.decode(snapshotFile.takeIf { it.exists() }?.readText()) ?: QueueSnapshot()

    private fun closeApp() {
        val activity = App.activity()
        Backdoor.onMain { activity.finish() }
        Wait.until("the app to go away") {
            check(Backdoor.onMain { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.DESTROYED).contains(activity) || activity.isDestroyed })
        }
        Backdoor.onMain { StatePlayer.dispose() }
    }

    /** A new process holds nothing in memory: the queue files are read from disk again. */
    private fun forgetLoadedQueueFiles() {
        synchronized(FragmentedStorage._cachedFiles) {
            FragmentedStorage._cachedFiles.remove(QueueSnapshotStorage::class.java.name)
            FragmentedStorage._cachedFiles.remove(QueuePositionStorage::class.java.name)
        }
    }

    private fun openApp() {
        World.activity = ActivityScenario.launch(MainActivity::class.java).also {
            Wait.until("the app to start again") { check(it.state.isAtLeast(Lifecycle.State.RESUMED)) }
        }
        waitForTheRestoredVideo()
    }

    /**
     * A saved queue comes back with its video in the player: it opens at full size and minimizes itself (MainActivity.
     * showRestoredQueue). A step that presses back while that runs hits the already minimized player and sends the app
     * to picture-in-picture, so the next steps wait for it to settle.
     */
    private fun waitForTheRestoredVideo() {
        if (onDisk().isEmpty)
            return
        val until = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < until && PlayerUi.state() == VideoDetailFragment.State.CLOSED)
            Thread.sleep(50)
        Wait.until("the restored video to settle in the mini-player") {
            check(PlayerUi.state() != VideoDetailFragment.State.MAXIMIZED)
        }
    }

    /**
     * What the subfeed worker does when the app isn't open: StateApp.startBackground gives the app its own scope, the
     * list state is built (which creates StatePlayer and loads the queue files), and the worker ends with its scope.
     */
    @When("the subfeed worker starts the app in the background")
    fun theSubfeedWorkerStartsTheAppInTheBackground() {
        closeApp()
        forgetLoadedQueueFiles()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        runBlocking {
            withContext(Dispatchers.IO) {
                StateApp.instance.setGlobalContext(context, this)
                StatePlayer.instance.getQueue()
            }
        }
    }

    @When("I go to Home")
    fun iGoToHome() = NavUi.openTab("Home")

    @When("the app is opened")
    fun theAppIsOpened() = openApp()

    /** The app killed (after going to the background, which flushes) and started again from what is on disk. */
    @When("the app is killed and started again")
    fun theAppIsKilledAndStartedAgain() {
        closeApp()
        forgetLoadedQueueFiles()
        openApp()
    }

    @Then("^the saved queue on disk is ((?:\"[^\"]+\"(?:, )?)+)$")
    fun theSavedQueueOnDiskIs(list: String) {
        val expected = quotedNames(list)
        Wait.until("the queue on disk to be $expected") {
            assertEquals(expected, onDisk().videos.map { it.name })
        }
    }

    @Then("^the saved queue on disk plays \"([^\"]+)\"$")
    fun theSavedQueueOnDiskPlays(name: String) {
        Wait.until("the queue on disk to play $name") {
            val snapshot = onDisk()
            assertEquals(name, (snapshot.playing ?: snapshot.videos.getOrNull(snapshot.index) ?: snapshot.unlistedCurrent)?.name)
        }
    }

    @Then("the saved queue on disk is empty")
    fun theSavedQueueOnDiskIsEmpty() {
        Wait.until("the queue on disk to be empty") {
            val snapshot = onDisk()
            assertTrue("on disk: ${snapshot.videos.map { it.name }}", snapshot.isEmpty)
        }
    }

    @Then("^the player shows \"([^\"]+)\"$")
    fun thePlayerShows(name: String) {
        Wait.until("the player to show $name") {
            assertEquals(name, StatePlayer.instance.currentVideo?.name)
        }
    }

    @Then("the player shows nothing")
    fun thePlayerShowsNothing() {
        Thread.sleep(1500)
        assertNull(StatePlayer.instance.currentVideo)
        assertTrue(StatePlayer.instance.getQueue().isEmpty())
    }
}

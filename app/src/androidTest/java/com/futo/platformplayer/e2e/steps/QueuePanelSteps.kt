package com.futo.platformplayer.e2e.steps

import android.os.ParcelFileDescriptor
import android.view.View
import com.futo.platformplayer.e2e.support.App
import com.futo.platformplayer.e2e.support.Backdoor
import com.futo.platformplayer.views.lists.VideoListEditorView
import androidx.test.espresso.Espresso.onView
import androidx.test.platform.app.InstrumentationRegistry
import com.futo.platformplayer.R
import com.futo.platformplayer.e2e.support.PlayerUi
import com.futo.platformplayer.e2e.support.QueuePanelUi
import com.futo.platformplayer.e2e.support.Wait
import com.futo.platformplayer.e2e.support.hasItemTitles
import com.futo.platformplayer.e2e.support.quotedNames
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import org.junit.Assert.assertEquals

class QueuePanelSteps {
    @When("I open the queue")
    fun iOpenTheQueue() = QueuePanelUi.open()

    @When("^I choose \"([^\"]+)\" for \"([^\"]+)\" in the queue$")
    fun iChooseForInTheQueue(option: String, name: String) = QueuePanelUi.chooseOption(name, option)

    @When("^I tap \"([^\"]+)\" in the queue$")
    fun iTapInTheQueue(name: String) = QueuePanelUi.tap(name)

    @When("^I remove \"([^\"]+)\" from the queue$")
    fun iRemoveFromTheQueue(name: String) = QueuePanelUi.remove(name)

    @Then("^the queue options for \"([^\"]+)\" are ((?:\"[^\"]+\"(?:, )?)+)$")
    fun theQueueOptionsForAre(name: String, list: String) {
        val expected = quotedNames(list)
        QueuePanelUi.openOptions(name)
        Wait.until("the queue options to be $expected") {
            assertEquals(expected, PlayerUi.menuOptionTexts().filter { it in expected })
        }
    }

    @Then("the queue panel is open")
    fun theQueuePanelIsOpen() {
        //Give a (wrongly) closing panel time to slide away before checking
        Thread.sleep(1000)
        QueuePanelUi.isOpen()
    }

    @Then("^the queue panel lists ((?:\"[^\"]+\"(?:, )?)+)$")
    fun theQueuePanelLists(list: String) {
        val expected = quotedNames(list)
        Wait.until("the queue panel to list $expected") {
            QueuePanelUi.isOpen()
            onView(QueuePanelUi.list).check(hasItemTitles(R.id.text_video_name, expected))
        }
    }

    @Then("^\"([^\"]+)\" is marked as playing in the queue panel$")
    fun isMarkedAsPlayingInTheQueuePanel(name: String) {
        Wait.until("'$name' to be marked as playing in the queue panel") {
            QueuePanelUi.isOpen()
            QueuePanelUi.assertMarkedAsPlaying(name)
        }
    }

    //fork: queue-select
    @When("^I select ((?:\"[^\"]+\"(?:, )?)+) in the queue$")
    fun iSelectInTheQueue(list: String) {
        for (name in quotedNames(list))
            QueuePanelUi.select(name)
    }

    @When("^I press \"(First|Next|Last|Up|Down)\" for \"([^\"]+)\" in the queue$")
    fun iPressForInTheQueue(button: String, name: String) = QueuePanelUi.pressRowButton(name, button)

    @When("^I press \"(First|Next|Last|Up|Down|Remove|All|Clear)\" for the selected videos$")
    fun iPressForTheSelectedVideos(button: String) = QueuePanelUi.pressSelectionButton(button)

    @Then("^the queue selection shows \"([^\"]+)\"$")
    fun theQueueSelectionShows(text: String) {
        Wait.until("the selection bar to show '$text'") { QueuePanelUi.assertSelection(text) }
    }

    @Then("the queue selection is hidden")
    fun theQueueSelectionIsHidden() {
        Wait.until("the selection bar to be hidden") { QueuePanelUi.assertSelection(null) }
    }

    /** The whole list the panel shows, not only the rows laid out on screen. */
    @Then("^the queue panel holds ((?:\"[^\"]+\"(?:, )?)+)$")
    fun theQueuePanelHolds(list: String) {
        val expected = quotedNames(list)
        Wait.until("the queue panel to hold $expected") {
            QueuePanelUi.isOpen()
            val shown = Backdoor.onMain {
                App.activity().findViewById<View>(R.id.videodetail_container_queue).findViewById<VideoListEditorView>(R.id.editor).videos.map { it.name }
            }
            assertEquals(expected, shown)
        }
    }

    //fork: queue-select-2
    @Then("^\"(First|Up|Down|Last)\" for \"([^\"]+)\" in the queue is (enabled|disabled)$")
    fun rowButtonIs(button: String, name: String, state: String) {
        Wait.until("'$button' of '$name' to be $state") {
            assertEquals(state == "enabled", QueuePanelUi.rowButtonEnabled(name, button))
        }
    }

    @When("^I drag \"([^\"]+)\" onto \"([^\"]+)\" in the queue(?: taking a screenshot \"([^\"]+)\" while dragging)?$")
    fun iDragOntoInTheQueue(name: String, target: String, screenshot: String?) {
        QueuePanelUi.drag(name, target) { if (screenshot != null) takeScreenshot(screenshot, 300) }
    }

    /** A screenshot for looking at, in /data/local/tmp/e2e/shots (pull with adb). */
    @Then("^a screenshot \"([^\"]+)\" is taken$")
    fun aScreenshotIsTaken(name: String) = takeScreenshot(name, 1200)

    private fun takeScreenshot(name: String, settleMs: Long) {
        //Let list animations finish
        Thread.sleep(settleMs)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        for (command in listOf("mkdir -p /data/local/tmp/e2e/shots", "screencap -p /data/local/tmp/e2e/shots/$name.png"))
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes() }
    }
    //fork: queue-select end
}

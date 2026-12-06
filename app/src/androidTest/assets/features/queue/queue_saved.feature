@queue @persistence @saved
Feature: The queue on disk is the queue on screen
  418046 kept giving back the same old queue: in a process the subfeed worker had started, every save of the
  queue was dropped (it went to the worker's coroutine scope, which had ended). Whatever is seen when the app
  closes is what comes back, and a queue that was ended stays ended.

  Background:
    Given I am playing a queue of "Video 01", "Video 02", "Video 03"

  Scenario: Every change is saved in a process the subfeed worker started
    When the subfeed worker starts the app in the background
    And the app is opened
    Then the queue is "Video 01", "Video 02", "Video 03"
    When I add "Video 05" to the queue from the home feed
    Then the saved queue on disk is "Video 01", "Video 02", "Video 03", "Video 05"
    When I open the queue
    And I remove "Video 02" from the queue
    Then the saved queue on disk is "Video 01", "Video 03", "Video 05"
    When I skip to the next video
    Then the saved queue on disk plays "Video 03"
    When the app is killed and started again
    Then the queue is "Video 01", "Video 03", "Video 05"
    And the player shows "Video 03"

  Scenario: Playing a playlist and a video outside the queue are saved
    Given I have a playlist "Mix" with "Video 07", "Video 08"
    When the subfeed worker starts the app in the background
    And the app is opened
    And I play the playlist "Mix"
    Then the saved queue on disk is "Video 07", "Video 08"
    When I go to Home
    And I tap "Video 04" in the home feed
    Then the saved queue on disk plays "Video 04"
    When the app is killed and started again
    Then the player shows "Video 04"

  Scenario: A queue swiped away stays away
    When the subfeed worker starts the app in the background
    And the app is opened
    And I close the player
    Then the saved queue on disk is empty
    And the last queue is "Video 01", "Video 02", "Video 03"
    When the app is killed and started again
    Then the player shows nothing

  Scenario: A single video without a queue comes back
    When I close the player
    And I tap "Video 04" in the home feed
    Then "Video 04" is playing
    And the saved queue on disk plays "Video 04"
    When the app is killed and started again
    Then the player shows "Video 04"

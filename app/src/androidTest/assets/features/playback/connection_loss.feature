@playback @connection
Feature: Playback after a lost connection
  The app resumes by itself while it may. Once it has given up, it says so and offers Retry, and it never
  keeps the phone awake for a retry that was called off. (fork: recovery-error, recovery-lock)

  @new
  Scenario: Giving up after the retries shows the error with a working Retry
    Given the video server is unreachable
    When I open "Video 01"
    Then the load error is shown
    And the notification offers Play
    When the video server is reachable again
    And I press Retry in the load error
    Then "Video 01" really plays

  @new
  Scenario: The time limit passing offline shows the error
    Given playback may resume within 10 seconds of a loss
    And the video server is unreachable
    And the phone is offline
    When I open "Video 02"
    Then the load error is shown
    And the notification offers Play

  @new
  Scenario: Pausing during the retries lets the phone sleep at once
    Given the video server is unreachable
    When I open "Video 03"
    And playback is paused during the last retry's wait
    Then the retry wake lock is released at once
    And no load error is shown

@queue @select
Feature: Selecting videos in the queue and moving them as a block
  Every entry of the queue panel has a checkbox and its own First / Next / Last buttons, which do what the
  video menu's Play first / Play next / Play last do. Selected videos move together, in their queue order:
  First puts them at the start, Last at the end, Next right after the playing video (which itself stays where
  it is when it is selected). The moved queue is saved like any other change.

  Background:
    Given I am playing a queue of "Video 01", "Video 02", "Video 03", "Video 04", "Video 05", "Video 06", "Video 07", "Video 08" starting at "Video 03"
    When I open the queue

  @new
  Scenario: Each entry's own First and Next and Last buttons
    When I press "Last" for "Video 01" in the queue
    Then the queue is "Video 02", "Video 03", "Video 04", "Video 05", "Video 06", "Video 07", "Video 08", "Video 01"
    When I press "First" for "Video 06" in the queue
    Then the queue is "Video 06", "Video 02", "Video 03", "Video 04", "Video 05", "Video 07", "Video 08", "Video 01"
    When I press "Next" for "Video 08" in the queue
    Then the queue is "Video 06", "Video 02", "Video 03", "Video 08", "Video 04", "Video 05", "Video 07", "Video 01"
    And "Video 03" is playing

  @new
  Scenario: Selected videos move as a block and the moved queue survives a restart
    Then a screenshot "1-list" is taken
    When I select "Video 07", "Video 02", "Video 05" in the queue
    Then the queue selection shows "3 selected"
    And a screenshot "2-three-selected" is taken
    When I press "First" for the selected videos
    Then the queue is "Video 02", "Video 05", "Video 07", "Video 01", "Video 03", "Video 04", "Video 06", "Video 08"
    And the queue selection shows "3 selected"
    And a screenshot "3-moved-first" is taken
    When I press "Next" for the selected videos
    Then the queue is "Video 01", "Video 03", "Video 02", "Video 05", "Video 07", "Video 04", "Video 06", "Video 08"
    And "Video 03" is playing
    And a screenshot "4-moved-next" is taken
    When I press "Last" for the selected videos
    Then the queue is "Video 01", "Video 03", "Video 04", "Video 06", "Video 08", "Video 02", "Video 05", "Video 07"
    And a screenshot "5-moved-last" is taken
    And the saved queue on disk is "Video 01", "Video 03", "Video 04", "Video 06", "Video 08", "Video 02", "Video 05", "Video 07"
    When the app is killed and started again
    Then the queue is "Video 01", "Video 03", "Video 04", "Video 06", "Video 08", "Video 02", "Video 05", "Video 07"
    And the player shows "Video 03"
    When I open the queue
    Then the queue panel holds "Video 01", "Video 03", "Video 04", "Video 06", "Video 08", "Video 02", "Video 05", "Video 07"
    And a screenshot "6-after-restart" is taken

  @new
  Scenario: Next with the playing video selected keeps it where it is
    When I select "Video 01", "Video 03", "Video 06" in the queue
    And I press "Next" for the selected videos
    Then the queue is "Video 02", "Video 03", "Video 01", "Video 06", "Video 04", "Video 05", "Video 07", "Video 08"
    And "Video 03" is playing

  @new
  Scenario: The playing video moves along with First and keeps playing
    When I select "Video 03", "Video 05" in the queue
    And I press "First" for the selected videos
    Then the queue is "Video 03", "Video 05", "Video 01", "Video 02", "Video 04", "Video 06", "Video 07", "Video 08"
    And "Video 03" is playing

  @new
  Scenario: Remove the selected videos then select all and clear
    When I select "Video 02", "Video 04" in the queue
    And I press "Remove" for the selected videos
    Then the queue is "Video 01", "Video 03", "Video 05", "Video 06", "Video 07", "Video 08"
    And the queue selection is hidden
    When I select "Video 05" in the queue
    And I press "All" for the selected videos
    Then the queue selection shows "6 selected"
    When I press "Clear" for the selected videos
    Then the queue selection is hidden

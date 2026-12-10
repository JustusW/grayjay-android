@queue @select @select2
Feature: Up and down in the queue and dragging a selection as a group
  Every queue entry has Up and Down buttons (one place; not at the ends). The selection bar's Up and Down move
  the selected videos one place as a block; a selection with gaps closes up around its topmost (Up) or bottom-most
  (Down) video in the same step. Dragging a selected row while more are selected moves the whole selection, in
  queue order, to where it is dropped; dragging an unselected row moves only that row.

  Background:
    Given I am playing a queue of "Video 01", "Video 02", "Video 03", "Video 04", "Video 05", "Video 06", "Video 07", "Video 08" starting at "Video 03"
    When I open the queue

  @new
  Scenario: Each entry's Up and Down move it one place and stop at the ends
    Then a screenshot "7-row-buttons" is taken
    And "Up" for "Video 01" in the queue is disabled
    And "First" for "Video 01" in the queue is disabled
    And "Down" for "Video 01" in the queue is enabled
    And "Down" for "Video 08" in the queue is disabled
    And "Last" for "Video 08" in the queue is disabled
    When I press "Up" for "Video 05" in the queue
    Then the queue is "Video 01", "Video 02", "Video 03", "Video 05", "Video 04", "Video 06", "Video 07", "Video 08"
    When I press "Down" for "Video 01" in the queue
    Then the queue is "Video 02", "Video 01", "Video 03", "Video 05", "Video 04", "Video 06", "Video 07", "Video 08"
    And "Video 03" is playing

  @new
  Scenario: The selection moves up and down one place as a block
    When I select "Video 04", "Video 06" in the queue
    And I press "Up" for the selected videos
    Then the queue is "Video 01", "Video 02", "Video 04", "Video 06", "Video 03", "Video 05", "Video 07", "Video 08"
    And a screenshot "8-block-up" is taken
    When I press "Down" for the selected videos
    Then the queue is "Video 01", "Video 02", "Video 03", "Video 04", "Video 06", "Video 05", "Video 07", "Video 08"
    And a screenshot "9-block-down" is taken
    And the saved queue on disk is "Video 01", "Video 02", "Video 03", "Video 04", "Video 06", "Video 05", "Video 07", "Video 08"
    And "Video 03" is playing

  @new
  Scenario: Dragging a selected row drags the whole selection
    When I select "Video 02", "Video 05", "Video 06" in the queue
    And I drag "Video 05" onto "Video 07" in the queue taking a screenshot "10-group-drag" while dragging
    Then the queue is "Video 01", "Video 03", "Video 04", "Video 07", "Video 02", "Video 05", "Video 06", "Video 08"
    And the queue panel holds "Video 01", "Video 03", "Video 04", "Video 07", "Video 02", "Video 05", "Video 06", "Video 08"
    And the queue selection shows "3 selected"
    And "Video 03" is playing
    And a screenshot "11-after-group-drag" is taken
    And the saved queue on disk is "Video 01", "Video 03", "Video 04", "Video 07", "Video 02", "Video 05", "Video 06", "Video 08"

  @new
  Scenario: Dragging an unselected row moves only that row
    When I select "Video 02" in the queue
    And I drag "Video 05" onto "Video 07" in the queue
    Then the queue is "Video 01", "Video 02", "Video 03", "Video 04", "Video 06", "Video 07", "Video 05", "Video 08"

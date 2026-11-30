@subfeed @subfeed-commands
Feature: Ciel manages my lists through subfeed, at once and without asking
  Justus: "I need you to be able to manage my queue on my behalf and see my history." Ciel posts list commands to the
  REAL subfeed server (its admin key); the open app picks them up within seconds (long-poll), applies them through
  Grayjay's own play queue and playlists, reports each back and shows what changed in a notification with Undo.
  Playback never stops for it. The fixture source plays local clips; nothing reaches the network.

  Background:
    Given the subfeed server is empty and its fake YouTube has 3 channels

  @subfeed-commands-queue
  Scenario: Ciel changes the play queue while a video plays, and the video plays on
    Given I am playing a queue of "Video 01", "Video 02", "Video 03" starting at "Video 01"
    And subfeed is on and listening for Ciel's commands
    When Ciel adds "Video 05" to the queue
    Then within 10 seconds the queue is "Video 01", "Video 02", "Video 03", "Video 05"
    And "Video 01" kept playing without a break
    When I open the queue to see it
    And Ciel moves "Video 05" to position 1 in the queue and removes "Video 02" from it
    Then within 10 seconds the queue is "Video 01", "Video 05", "Video 03"
    When Ciel removes "Video 01" from the queue
    Then within 10 seconds the queue is "Video 05", "Video 03"
    And "Video 01" kept playing without a break
    And the next video is "Video 05"
    And the server lists every command as applied
    And the server shows my queue as it is now

  @subfeed-commands-lists
  Scenario: Ciel changes Watch Later and playlists
    Given my Watch Later contains "Video 06", "Video 07", "Video 08"
    And I have a playlist "Evening" with "Video 09"
    And subfeed is on and listening for Ciel's commands
    When Ciel adds "Video 10" to the top of Watch Later and removes "Video 07" from it
    Then within 10 seconds my Watch Later is "Video 10", "Video 06", "Video 08"
    When Ciel adds "Video 11" to the playlist "Evening", creates the playlist "Ciel picks" with "Video 12" and renames "Evening" to "Late evening"
    Then within 10 seconds the playlist "Late evening" holds "Video 09", "Video 11"
    And within 10 seconds the playlist "Ciel picks" holds "Video 12"
    And the server lists every command as applied
    And the server shows my Watch Later and playlists as they are now
    And I see Watch Later and the playlists
    And I see the playlist "Late evening"

  @subfeed-commands-undo
  Scenario: The notification says what Ciel did, and its Undo puts everything back
    Given I am playing a queue of "Video 01", "Video 02", "Video 03" starting at "Video 01"
    And my Watch Later contains "Video 06", "Video 07"
    And Ciel queued "Video 05" for the queue, "Video 04" for the top of the queue and the removal of "Video 07" from Watch Later
    When subfeed is on and listening for Ciel's commands
    Then within 10 seconds the queue is "Video 04", "Video 01", "Video 02", "Video 03", "Video 05"
    And within 10 seconds my Watch Later is "Video 06"
    And a notification from "Ciel" says "added 2 to the queue, removed 1 from Watch Later"
    When I tap Undo in the notification
    Then within 20 seconds the queue is "Video 01", "Video 02", "Video 03"
    And within 10 seconds my Watch Later is "Video 06", "Video 07"
    And "Video 01" kept playing without a break
    And a notification from "subfeed: undone" says "added 1 to Watch Later, removed 2 from the queue"

  @subfeed-commands-failed
  Scenario: A command that can't be applied is reported failed, with the reason
    Given subfeed is on and listening for Ciel's commands
    When Ciel adds "Video 05" to the playlist "Does not exist"
    Then the server lists that command as failed: no playlist "Does not exist"
    And a notification from "Ciel" says "1 failed (no playlist "Does not exist")"

  @subfeed-commands-big
  Scenario: Ciel replaces the queue with 100 videos the server describes, and they are there within seconds
    Live on Grayjay 415041: a clear-and-set of 101 YouTube videos showed nothing for minutes (each one was looked up
    through the YouTube plugin, one after the other). A video the server describes is shown from that at once.
    Given I am playing a queue of "Video 01", "Video 02", "Video 03" starting at "Video 01"
    And subfeed is on and listening for Ciel's commands
    When Ciel replaces the queue with 100 YouTube videos the server describes
    Then within 10 seconds the queue holds those 100 videos with their titles, channels and thumbnails
    And "Video 01" kept playing without a break
    And the server lists every command as applied
    And the server shows my queue as it is now
    When I open the queue to see it

  @subfeed-commands-background
  Scenario: The app goes to the background while a batch is applied, and the batch still completes
    Going to the background stops only the waiting long-poll; a batch the phone has started is finished and reported.
    Given subfeed is on and listening for Ciel's commands
    When Ciel replaces the queue with "Video 01", "Video 02", "Video 03", "Video 04" that the source takes 1500 ms each to look up
    And the app goes to the background while the phone applies it
    Then within 60 seconds the parked queue is "Video 01", "Video 02", "Video 03", "Video 04"
    And the server lists every command as applied
    And the long-poll did not run again meanwhile

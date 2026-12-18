package com.futo.platformplayer.views.adapters.feedtypes

import com.futo.platformplayer.toHumanNowDiffString
import java.time.OffsetDateTime

/**
 * The metadata line of a video item ("57K views • 3 days ago").
 *
 * Layouts with their own age view (list_video_thumbnail, used by the recommendations under
 * the playing video) get the views and the age as two parts, so a narrow row shortens the
 * views and never drops the age. Other layouts keep the single joined line.
 */
object PreviewMetadataText {
    const val SEPARATOR = " • "

    /** The age as the feeds show it ("3 days ago"); blank when the plugin gave no date. */
    fun ageText(datetime: OffsetDateTime?): String {
        val ago = datetime?.toHumanNowDiffString() ?: ""
        return if (ago.isNotBlank()) "$ago ago" else ""
    }

    /** The single line, exactly as before: "<views> • <time>" or just "<time>". */
    fun joined(views: String, time: String): String =
        if (views.isNotBlank()) views + SEPARATOR + time else time

    /** Views and age for layouts with a separate age view; the separator travels with the age. */
    fun split(views: String, time: String): Pair<String, String> {
        if (time.isBlank())
            return Pair(views, "")
        return Pair(views, if (views.isNotBlank()) SEPARATOR + time else time)
    }
}

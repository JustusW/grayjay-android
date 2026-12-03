package com.futo.platformplayer.models

import com.futo.platformplayer.api.media.models.video.IPlatformVideo

/** The current video of the queue restored on start: shown in the mini-player paused at [timeSeconds], never autoplayed. */
data class RestoredQueueVideo(val video: IPlatformVideo, val timeSeconds: Long);

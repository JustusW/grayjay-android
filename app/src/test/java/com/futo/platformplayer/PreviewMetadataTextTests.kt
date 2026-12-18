package com.futo.platformplayer

import com.futo.platformplayer.views.adapters.feedtypes.PreviewMetadataText
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.OffsetDateTime

class PreviewMetadataTextTests {
    @Test
    fun ageText_isTheFeedText() {
        assertEquals("3 days ago", PreviewMetadataText.ageText(OffsetDateTime.now().minusDays(3).minusHours(1)))
        assertEquals("1 week ago", PreviewMetadataText.ageText(OffsetDateTime.now().minusDays(8)))
        assertEquals("2 hours ago", PreviewMetadataText.ageText(OffsetDateTime.now().minusHours(2).minusMinutes(5)))
    }

    @Test
    fun ageText_noDateMeansNothing() {
        assertEquals("", PreviewMetadataText.ageText(null))
    }

    @Test
    fun split_keepsAgeInItsOwnPart() {
        assertEquals(Pair("57K views", " • 3 days ago"), PreviewMetadataText.split("57K views", "3 days ago"))
    }

    @Test
    fun split_withoutViews_ageAlone() {
        assertEquals(Pair("", "3 days ago"), PreviewMetadataText.split("", "3 days ago"))
    }

    @Test
    fun split_withoutDate_noAgeNoPlaceholder() {
        assertEquals(Pair("57K views", ""), PreviewMetadataText.split("57K views", ""))
        assertEquals(Pair("", ""), PreviewMetadataText.split("", ""))
    }

    @Test
    fun joined_matchesTheOldSingleLine() {
        assertEquals("57K views • 3 days ago", PreviewMetadataText.joined("57K views", "3 days ago"))
        assertEquals("57K views • ", PreviewMetadataText.joined("57K views", ""))
        assertEquals("3 days ago", PreviewMetadataText.joined("", "3 days ago"))
    }
}

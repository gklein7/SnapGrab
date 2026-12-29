package com.github.gklein7.snapgrab

import org.junit.Assert.assertEquals
import org.junit.Test

class QualityOptionsTest {
    private fun options(vararg values: String) = values.map { QualityOption(it, it) }

    @Test
    fun keepsTheChosenResolutionWhenAvailable() {
        assertEquals(
            "720p",
            QualityOptions.reconcile("720p", options("best", "720p", "480p"), 1080),
        )
    }

    @Test
    fun usesBestWhenTheVideoTopsOutAtOrBelowTheChoice() {
        assertEquals("best", QualityOptions.reconcile("1080p", options("best", "480p"), 1080))
        assertEquals("best", QualityOptions.reconcile("1080p", options("best", "480p"), 720))
    }

    @Test
    fun usesTheClosestLowerResolution() {
        assertEquals(
            "640p",
            QualityOptions.reconcile("720p", options("best", "960p", "640p", "360p"), 1280),
        )
    }

    @Test
    fun usesTheSmallestResolutionWhenAllAreHigher() {
        assertEquals("720p", QualityOptions.reconcile("480p", options("best", "720p"), 1080))
    }

    @Test
    fun usesBestWhenResolutionsAreUnknown() {
        assertEquals("best", QualityOptions.reconcile("720p", options("best"), null))
    }

    @Test
    fun fitsAPreferenceMissingFromTheDefaults() {
        assertEquals("1080p", QualityOptions.reconcile("1440p", QualityOptions.defaults, null))
    }
}

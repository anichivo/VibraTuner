package com.personal.vibratuner.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class StorageSummaryTest {

    @Test
    fun totalSumsPluginUniqueCatalogYouTubeAndCache() {
        val total = computeStorageTotalBytes(
            pluginSizeBytes = 120_000_000L,
            catalogFileBytesByKey = mapOf("a" to 5_000_000L, "b" to 3_000_000L),
            youtubeFileBytesByKey = mapOf("yt1" to 10_000_000L),
            cacheBytes = 500_000L
        )
        assertEquals(138_500_000L, total)
    }

    @Test
    fun missingPluginAndNegativeValuesDoNotSubtractFromTotal() {
        val total = computeStorageTotalBytes(
            pluginSizeBytes = null,
            catalogFileBytesByKey = mapOf("a" to -100L, "b" to 1_000L),
            youtubeFileBytesByKey = emptyMap(),
            cacheBytes = -50L
        )
        assertEquals(1_000L, total)
    }
}

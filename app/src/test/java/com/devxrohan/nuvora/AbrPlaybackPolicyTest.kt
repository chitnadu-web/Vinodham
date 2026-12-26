package com.devxrohan.nuvora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AbrPlaybackPolicyTest {

    @Test
    fun fourKHardwareDevicesAreNotCappedAt1080p() {
        // Fire TV Stick 4K / Chromecast with Google TV 4K (2 GB RAM, 4K panel, HW decoding)
        assertEquals(2160, adaptiveHeightForDevice(totalMb = 2048, lowRam = false, panelHeight = 2160, hardwareDecoding = true))
        // Google TV Streamer / Nvidia Shield (3-4 GB RAM, 4K panel, HW decoding)
        assertEquals(2160, adaptiveHeightForDevice(totalMb = 4096, lowRam = false, panelHeight = 2160, hardwareDecoding = true))
        // 4K TV even if Android marks lowRam=true when HW decoder + 2160p panel are present
        assertEquals(2160, adaptiveHeightForDevice(totalMb = 1536, lowRam = true, panelHeight = 2160, hardwareDecoding = true))
    }

    @Test
    fun lowRamAndSoftwareDecodingStaySafelyCapped() {
        // 1080p Fire TV Stick (low RAM, 1080p panel, HW decoding)
        assertEquals(1080, adaptiveHeightForDevice(totalMb = 1536, lowRam = true, panelHeight = 1080, hardwareDecoding = true))
        // Low-RAM software decoding drops to 720p
        assertEquals(720, adaptiveHeightForDevice(totalMb = 1536, lowRam = true, panelHeight = 1080, hardwareDecoding = false))
        // Non-low-RAM software decoding caps at 1080p
        assertEquals(1080, adaptiveHeightForDevice(totalMb = 6144, lowRam = false, panelHeight = 2160, hardwareDecoding = false))
    }

    @Test
    fun defaultQualityPreferencesDoNotEnforce1080pCeiling() {
        val defaults = SettingsState()
        assertEquals(QualityPreference.any, defaults.wifiQuality)
        assertEquals(QualityPreference.any, defaults.mobileQuality)
        assertEquals(2160, preferredAdaptiveHeight(deviceCap = 2160, quality = defaults.wifiQuality))
        assertEquals(2160, preferredAdaptiveHeight(deviceCap = 2160, quality = QualityPreference.q4k))
        assertEquals(1080, preferredAdaptiveHeight(deviceCap = 1080, quality = QualityPreference.q4k))
        assertEquals(720, preferredAdaptiveHeight(deviceCap = 2160, quality = QualityPreference.q720))
    }

    @Test
    fun adaptiveStepDownFollowsLadderCleanly() {
        assertEquals(1440, stepDownAdaptiveHeight(2160))
        assertEquals(1080, stepDownAdaptiveHeight(1440))
        assertEquals(720, stepDownAdaptiveHeight(1080))
        assertNull(stepDownAdaptiveHeight(720))
    }

    @Test
    fun adaptiveStreamDetectionHandlesHlsDashAndSingleFile() {
        assertTrue(looksLikeAdaptiveVideo("/live/master.m3u8", ""))
        assertTrue(looksLikeAdaptiveVideo("/vod/manifest.mpd", ""))
        assertTrue(looksLikeAdaptiveVideo("/stream", "format=.m3u8"))
        assertFalse(looksLikeAdaptiveVideo("/movies/film.mp4", ""))
    }

    @Test
    fun dashManifestParsesMultiVariantAndSingleQuality() {
        val multiMpd = """
            <MPD mediaPresentationDuration="PT1H30M">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <Representation id="1" height="480" bandwidth="1000000"/>
                  <Representation id="2" height="720" bandwidth="2500000"/>
                  <Representation id="3" height="1080" bandwidth="5000000"/>
                  <Representation id="4" height="2160" bandwidth="15000000"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val multi = parseDashManifest(multiMpd)
        assertNotNull(multi)
        assertEquals(listOf(2160, 1080, 720, 480), multi!!.heights.sortedDescending())

        val singleMpd = """
            <MPD mediaPresentationDuration="PT30M">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <Representation id="1" height="1080" bandwidth="5000000"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val single = parseDashManifest(singleMpd)
        assertNotNull(single)
        assertEquals(1, single!!.heights.size)
        // Single-quality stream must not expose a multi-rung ABR ladder
        assertTrue(single.heights.takeIf { it.size > 1 }.orEmpty().isEmpty())
    }
}

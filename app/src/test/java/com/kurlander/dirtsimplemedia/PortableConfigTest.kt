package com.kurlander.dirtsimplemedia

import com.kurlander.dirtsimplemedia.config.ConfigFolderStore
import com.kurlander.dirtsimplemedia.config.ConfigParseResult
import com.kurlander.dirtsimplemedia.config.PortableConfig
import com.kurlander.dirtsimplemedia.config.PortableConfigCodec
import com.kurlander.dirtsimplemedia.policy.OrientationPreference
import com.kurlander.dirtsimplemedia.policy.PictureCaptionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortableConfigTest {
    @Test fun roundTripValidConfigPreservesAllApprovedPreferences() {
        val original = PortableConfig(
            schemaVersion = 1,
            orientation = OrientationPreference.LANDSCAPE,
            maxVolumePercent = 70,
            basicImmersiveBars = true,
            resumeVideos = true,
            resumeTimeoutHours = 24,
            pictureCaptionMode = PictureCaptionMode.DATE
        )
        val json = PortableConfigCodec.toJson(original)
        val parsed = PortableConfigCodec.parse(json)
        assertTrue("Expected valid parse: $parsed", parsed is ConfigParseResult.Valid)
        assertEquals(original, (parsed as ConfigParseResult.Valid).config)
    }

    @Test fun defaultsFillOptionalFieldsWhenOnlySchemaVersionPresent() {
        val parsed = PortableConfigCodec.parse("""{"schemaVersion": 1}""")
        assertTrue(parsed is ConfigParseResult.Valid)
        val cfg = (parsed as ConfigParseResult.Valid).config
        assertEquals(OrientationPreference.AUTO, cfg.orientation)
        assertEquals(100, cfg.maxVolumePercent)
        assertFalse(cfg.basicImmersiveBars)
        assertTrue(cfg.resumeVideos)
        assertEquals(12, cfg.resumeTimeoutHours)
        assertEquals(PictureCaptionMode.NONE, cfg.pictureCaptionMode)
    }

    @Test fun legacyResumeVideosFalseMapsToZeroTimeoutHours() {
        val parsed = PortableConfigCodec.parse("""{"schemaVersion": 1, "resumeVideos": false}""")
        assertTrue(parsed is ConfigParseResult.Valid)
        val cfg = (parsed as ConfigParseResult.Valid).config
        assertFalse(cfg.resumeVideos)
        assertEquals(0, cfg.resumeTimeoutHours)
    }

    @Test fun rejectsSecretOrSecurityWeakeningFields() {
        val payloads = listOf(
            """{"schemaVersion": 1, "adminPin": "1234"}""",
            """{"schemaVersion": 1, "wifiPassword": "secret"}""",
            """{"schemaVersion": 1, "wifiSsid": "HomeNet"}""",
            """{"schemaVersion": 1, "disableLockdown": true}""",
            """{"schemaVersion": 1, "recoveryCode": "AAAA-BBBB-CCCC"}""",
            """{"schemaVersion": 1, "apkUrl": "https://evil.invalid/app.apk"}"""
        )
        for (raw in payloads) {
            val res = PortableConfigCodec.parse(raw)
            assertTrue("Expected rejection for $raw", res is ConfigParseResult.Invalid)
        }
    }

    @Test fun rejectsInvalidSchemaVersionValuesAndOversizedPayload() {
        assertTrue(PortableConfigCodec.parse("""{"schemaVersion": 2}""") is ConfigParseResult.Invalid)
        assertTrue(PortableConfigCodec.parse("""{"orientation": "landscape"}""") is ConfigParseResult.Invalid)
        assertTrue(PortableConfigCodec.parse("""{"schemaVersion": 1, "orientation": "upside_down"}""") is ConfigParseResult.Invalid)
        assertTrue(PortableConfigCodec.parse("""{"schemaVersion": 1, "maxVolumePercent": 5}""") is ConfigParseResult.Invalid)
        assertTrue(PortableConfigCodec.parse("""{"schemaVersion": 1, "maxVolumePercent": 150}""") is ConfigParseResult.Invalid)
        assertTrue(PortableConfigCodec.parse("""{"schemaVersion": 1, "resumeTimeoutHours": 7}""") is ConfigParseResult.Invalid)
        assertTrue(PortableConfigCodec.parse("""{"schemaVersion": 1, "pictureCaptionMode": "filename"}""") is ConfigParseResult.Invalid)
        assertTrue(PortableConfigCodec.parse("""{"schemaVersion": 1, "unknownOption": true}""") is ConfigParseResult.Invalid)
        assertTrue(PortableConfigCodec.parse(" ".repeat(20_000)) is ConfigParseResult.Invalid)
    }

    @Test fun configFolderHashCheckSkipsUnchangedUnlessForced() {
        val h1 = ConfigFolderStore.sha256Hex("""{"schemaVersion":1}""".toByteArray())
        val h2 = ConfigFolderStore.sha256Hex("""{"schemaVersion":1,"orientation":"landscape"}""".toByteArray())
        assertTrue(ConfigFolderStore.shouldApplyContent(h1, lastAppliedHash = null, force = false))
        assertFalse(ConfigFolderStore.shouldApplyContent(h1, lastAppliedHash = h1, force = false))
        assertTrue(ConfigFolderStore.shouldApplyContent(h1, lastAppliedHash = h1, force = true))
        assertTrue(ConfigFolderStore.shouldApplyContent(h2, lastAppliedHash = h1, force = false))
    }
}

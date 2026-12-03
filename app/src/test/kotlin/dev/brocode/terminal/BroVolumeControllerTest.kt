package dev.brocode.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BroVolumeControllerTest {

    @Test
    fun parseCommand_handlesEmptyAndSingleStreamQueries() {
        assertEquals(BroVolumeController.ParsedCommand.QueryAll, BroVolumeController.parseCommand("   "))

        val musicQuery = BroVolumeController.parseCommand("music")
        assertTrue(musicQuery is BroVolumeController.ParsedCommand.QueryStream)
        assertEquals("music", (musicQuery as BroVolumeController.ParsedCommand.QueryStream).streamName)

        val aliasQuery = BroVolumeController.parseCommand("NOTIF")
        assertTrue(aliasQuery is BroVolumeController.ParsedCommand.QueryStream)
        assertEquals("notification", (aliasQuery as BroVolumeController.ParsedCommand.QueryStream).streamName)
    }

    @Test
    fun parseCommand_defaultsSingleValueToMusicStream() {
        val cmd = BroVolumeController.parseCommand("50%")
        assertTrue(cmd is BroVolumeController.ParsedCommand.SetStream)
        val set = cmd as BroVolumeController.ParsedCommand.SetStream
        assertEquals("music", set.streamName)
        assertEquals("50%", set.valueToken)
    }

    @Test
    fun parseCommand_parsesExplicitStreamAndRejectsUnknown() {
        val cmd = BroVolumeController.parseCommand("alarm max")
        assertTrue(cmd is BroVolumeController.ParsedCommand.SetStream)
        val set = cmd as BroVolumeController.ParsedCommand.SetStream
        assertEquals("alarm", set.streamName)
        assertEquals("max", set.valueToken)

        val bad = BroVolumeController.parseCommand("bluetooth 50%")
        assertTrue(bad is BroVolumeController.ParsedCommand.InvalidStream)
        assertEquals("bluetooth", (bad as BroVolumeController.ParsedCommand.InvalidStream).rawStream)
    }

    @Test
    fun resolveTargetVolume_handlesPercentRelativeKeywordsAndClamping() {
        // 15-step device (e.g. Lenovo tablet)
        assertEquals(8, BroVolumeController.resolveTargetVolume("50%", currentVol = 3, maxVol = 15))
        assertEquals(0, BroVolumeController.resolveTargetVolume("mute", currentVol = 10, maxVol = 15))
        assertEquals(15, BroVolumeController.resolveTargetVolume("max", currentVol = 2, maxVol = 15))
        assertEquals(12, BroVolumeController.resolveTargetVolume("up", currentVol = 10, maxVol = 15))
        assertEquals(8, BroVolumeController.resolveTargetVolume("down", currentVol = 10, maxVol = 15))
        assertEquals(12, BroVolumeController.resolveTargetVolume("+2", currentVol = 10, maxVol = 15))
        assertEquals(0, BroVolumeController.resolveTargetVolume("-50", currentVol = 10, maxVol = 15))
        assertEquals(15, BroVolumeController.resolveTargetVolume("200%", currentVol = 10, maxVol = 15))

        // 160-step device (e.g. OnePlus fine-grained media volume)
        assertEquals(80, BroVolumeController.resolveTargetVolume("50%", currentVol = 20, maxVol = 160))
        assertEquals(96, BroVolumeController.resolveTargetVolume("+10%", currentVol = 80, maxVol = 160))
        assertEquals(64, BroVolumeController.resolveTargetVolume("-10%", currentVol = 80, maxVol = 160))

        // Invalid token
        assertNull(BroVolumeController.resolveTargetVolume("loud", currentVol = 5, maxVol = 15))
    }

    @Test
    fun volumePercent_roundsAndGuardsZeroMax() {
        assertEquals(0, BroVolumeController.volumePercent(0, 0))
        assertEquals(50, BroVolumeController.volumePercent(80, 160))
        assertEquals(100, BroVolumeController.volumePercent(15, 15))
    }
}

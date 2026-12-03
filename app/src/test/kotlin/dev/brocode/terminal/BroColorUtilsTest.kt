package dev.brocode.terminal

import dev.brocode.terminal.ui.BroColorUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BroColorUtilsTest {

    @Test
    fun normalizeHexColor_validatesAndUppercases() {
        assertEquals("#FF7A18", BroColorUtils.normalizeHexColor("ff7a18"))
        assertEquals("#00FF88", BroColorUtils.normalizeHexColor("  #00ff88  "))
        assertNull(BroColorUtils.normalizeHexColor("#FFF"))
        assertNull(BroColorUtils.normalizeHexColor("#GGGGGG"))
        assertNull(BroColorUtils.normalizeHexColor(""))
    }

    @Test
    fun transparencyHelpers_snapToTenPercentAndConvertAlpha() {
        assertEquals(0, BroColorUtils.clampTransparencyPercent(-20))
        assertEquals(0, BroColorUtils.clampTransparencyPercent(4))
        assertEquals(10, BroColorUtils.clampTransparencyPercent(5))
        assertEquals(50, BroColorUtils.clampTransparencyPercent(50))
        assertEquals(100, BroColorUtils.clampTransparencyPercent(130))

        assertEquals(1.0f, BroColorUtils.transparencyToBgAlpha(0), 0.0001f)
        assertEquals(0.4f, BroColorUtils.transparencyToBgAlpha(60), 0.0001f)
        assertEquals(0.0f, BroColorUtils.transparencyToBgAlpha(100), 0.0001f)
    }

    @Test
    fun hsvToHex_producesExpectedPrimaryAndNeutralColors() {
        assertEquals("#FF0000", BroColorUtils.hsvToHex(0f, 1f, 1f))
        assertEquals("#00FF00", BroColorUtils.hsvToHex(120f, 1f, 1f))
        assertEquals("#0000FF", BroColorUtils.hsvToHex(240f, 1f, 1f))
        assertEquals("#FFFFFF", BroColorUtils.hsvToHex(0f, 0f, 1f))
        assertEquals("#000000", BroColorUtils.hsvToHex(180f, 1f, 0f))
    }
}

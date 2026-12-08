package dev.brocode.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class TabCloseFocusTest {

    @Test
    fun nextActiveTabIndexAfterClose_selectsImmediateRightNeighborLikeBrowser() {
        // Closing tab 0 of [A, B, C] -> remaining [B, C] -> index 0 (B)
        assertEquals(0, nextActiveTabIndexAfterClose(closedIdx = 0, remainingSize = 2))
        // Closing tab 1 of [A, B, C] -> remaining [A, C] -> index 1 (C)
        assertEquals(1, nextActiveTabIndexAfterClose(closedIdx = 1, remainingSize = 2))
        // Closing last tab 2 of [A, B, C] -> remaining [A, B] -> index 1 (B)
        assertEquals(1, nextActiveTabIndexAfterClose(closedIdx = 2, remainingSize = 2))
        // Closing the only remaining tab -> -1
        assertEquals(-1, nextActiveTabIndexAfterClose(closedIdx = 0, remainingSize = 0))
    }

    @Test
    fun cliProvisionerFingerprint_isDeterministicAndDetectsChanges() {
        val scriptsA = linkedMapOf("pkg" to "#!/bin/sh\necho hi\n", "bro-torch" to "#!/bin/sh\n")
        val linksA = linkedMapOf("xdg-open" to "bro-open")

        val fp1 = BroCliProvisioner.computeFingerprint(scriptsA, linksA)
        val fp2 = BroCliProvisioner.computeFingerprint(scriptsA, linksA)
        assertEquals(fp1, fp2)
        assertEquals(64, fp1.length)

        val scriptsB = linkedMapOf("pkg" to "#!/bin/sh\necho changed\n", "bro-torch" to "#!/bin/sh\n")
        val fp3 = BroCliProvisioner.computeFingerprint(scriptsB, linksA)
        assertNotEquals(fp1, fp3)
    }

    @Test
    fun isBroShellMirrorPeer_distinguishesAdbBroShellFromWifiSsh() {
        assertEquals(true, isBroShellMirrorPeer("ADB"))
        assertEquals(true, isBroShellMirrorPeer("adb"))
        assertEquals(false, isBroShellMirrorPeer("192.168.1.42"))
        assertEquals(false, isBroShellMirrorPeer("PC"))
    }
}

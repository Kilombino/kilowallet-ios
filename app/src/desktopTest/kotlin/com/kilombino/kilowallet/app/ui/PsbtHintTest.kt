package com.kilombino.kilowallet.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Reported and patched by Russo (iOS publisher): the signer's steps match the signer picked. */
class PsbtHintTest {
    @Test fun instructionsFollowTheSelectedSignerInBothDirections() {
        val unified = psbtScanHint(false)
        assertTrue("0x21" in unified)
        assertFalse("COLDCARD" in unified || "BBQr" in unified)

        val legacy = psbtScanHint(true)
        assertTrue("COLDCARD" in legacy && "BBQr" in legacy)
        assertTrue("SHA-256" in legacy && "check" in legacy)
        assertFalse("0x21" in legacy || "unified" in legacy)
        assertEquals(unified, psbtScanHint(false))
    }

    @Test fun returnInstructionsFollowTheSelectedSigner() {
        // COLDCARD: its old-way signature is what is expected; nothing says it is refused.
        val legacy = psbtReturnHint(true)
        assertTrue("Every signature is checked" in legacy)
        assertFalse("refused" in legacy || "0x21" in legacy)
        // Unified: an old-way signature is refused (allowLegacy only with the COLDCARD's PSBT).
        val unified = psbtReturnHint(false)
        assertTrue("Every signature is checked" in unified && "refused" in unified)
    }
}

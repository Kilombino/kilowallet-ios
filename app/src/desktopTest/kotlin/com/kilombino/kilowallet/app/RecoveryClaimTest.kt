package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.ln.LnOtherChain
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class RecoveryClaimTest {
    private val found = LnOtherChain.Found(emptyList(), emptyList(), emptyList(), 0, 0, 0)

    @Test fun replacementWithIdenticalFindingsStillNeedsItsOwnApproval() {
        val old = LnRecoverPhase.Review(found)
        val replacement = LnRecoverPhase.Review(found)
        val phase = MutableStateFlow<LnRecoverPhase>(old)
        phase.value = replacement
        assertNull(phase.claimReview(old, "unlock"))
        assertSame(replacement, phase.value)
        assertNotNull(phase.claimReview(replacement, "unlock"))
        assertNull(phase.claimReview(replacement, "unlock"))
    }

    @Test fun cancelledUnlockCannotClaimAnotherUnlockWithTheSamePrompt() {
        val first = LnRecoverPhase.Review(found)
        val phase = MutableStateFlow<LnRecoverPhase>(first)
        val stale = assertNotNull(phase.claimReview(first, "unlock"))
        phase.value = LnRecoverPhase.Idle
        val next = LnRecoverPhase.Review(found)
        phase.value = next
        val current = assertNotNull(phase.claimReview(next, "unlock"))
        assertFalse(phase.compareAndSet(stale, LnRecoverPhase.Busy("sign")))
        assertSame(current, phase.value)
    }
}

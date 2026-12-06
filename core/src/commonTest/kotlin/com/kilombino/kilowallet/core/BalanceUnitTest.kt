package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.wallet.BalanceUnit
import kotlin.test.Test
import kotlin.test.assertEquals

/** The balance's sats ↔ BTC switch (Android 1.7.0 BalanceUnitTest): sats without decimals, BTC with 8, the other unit underneath. */
class BalanceUnitTest {
    private fun n(s: String) = s.replace("\u202F", " ")
    private fun n(p: Pair<String, String>) = n(p.first) to p.second

    @Test fun satsAndBtc() {
        assertEquals("12 345" to "sats", n(BalanceUnit.big(12_345, false)))
        assertEquals("0.00012345 BTC", BalanceUnit.small(12_345, false))
        assertEquals("0.00012345" to "BTC", BalanceUnit.big(12_345, true))
        assertEquals("12 345 sats", n(BalanceUnit.small(12_345, true)))
        assertEquals("1.50000000" to "BTC", BalanceUnit.big(150_000_000, true))
    }
}

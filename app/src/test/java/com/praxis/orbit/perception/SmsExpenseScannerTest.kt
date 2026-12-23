package com.praxis.orbit.perception

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsExpenseScannerTest {

    @Test
    fun `ignores OTP and promo messages`() {
        assertNull(
            SmsExpenseScanner.parseTransactionalSms(
                "HDFCBK",
                "Your OTP for Rs 5000 payment is 482910. Do not share with anyone."
            )
        )
        assertNull(
            SmsExpenseScanner.parseTransactionalSms(
                "PROMO",
                "Pre-approved loan offer of Rs 5,00,000! Click here now."
            )
        )
    }

    @Test
    fun `parses bank debit SMS with merchant and dining category`() {
        val parsed = SmsExpenseScanner.parseTransactionalSms(
            "HDFCBK",
            "Rs 850.50 debited from A/C XX1234 at Swiggy on 10-12-26."
        )
        assertNotNull(parsed)
        assertEquals(85050L, parsed?.amountMinorUnits)
        assertEquals("Swiggy", parsed?.merchantOrParty)
        assertEquals("dining", parsed?.category)
        assertFalse(parsed?.isPayable ?: true)
    }

    @Test
    fun `parses utility bill due SMS as payable`() {
        val parsed = SmsExpenseScanner.parseTransactionalSms(
            "BSES",
            "Your Electricity bill of ₹1,420 is due on 15-Dec."
        )
        assertNotNull(parsed)
        assertEquals(142000L, parsed?.amountMinorUnits)
        assertEquals("utilities", parsed?.category)
        assertTrue(parsed?.isPayable ?: false)
    }
}

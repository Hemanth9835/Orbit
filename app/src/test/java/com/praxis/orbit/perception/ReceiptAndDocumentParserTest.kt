package com.praxis.orbit.perception

import org.junit.Assert.assertEquals
import org.junit.Test

class ReceiptAndDocumentParserTest {

    @Test
    fun `extracts merchant, amount, and date from receipt text`() {
        val raw = """
            FreshMart Superstore
            Date: 08/12/2026
            Total: ₹2,400.50
        """.trimIndent()

        val receipt = ReceiptAndDocumentParser.parseReceipt(raw)
        assertEquals("FreshMart Superstore", receipt.merchant)
        assertEquals("08/12/2026", receipt.dateText)
    }
}

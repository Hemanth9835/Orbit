package com.praxis.orbit.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AutoMemoryExtractorTest {

    @Test
    fun `extracts secret and financial facts automatically`() {
        val secret = AutoMemoryExtractor.extractOrNull("My Wi-Fi password is orbit-2026")
        assertNotNull(secret)
        assertEquals("secret", secret!!.category)

        val expense = AutoMemoryExtractor.extractOrNull("I spent ₹450 on groceries today")
        assertNotNull(expense)
        assertEquals("financial", expense!!.category)

        assertNull(AutoMemoryExtractor.extractOrNull("Set an alarm for 6 PM"))
    }
}

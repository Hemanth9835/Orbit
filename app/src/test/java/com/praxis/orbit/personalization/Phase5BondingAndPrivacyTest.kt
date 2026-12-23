package com.praxis.orbit.personalization

import com.praxis.orbit.security.SilentByokSanitizer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase5BondingAndPrivacyTest {

    @Test
    fun `personality mirror adapts rapidly within first 15 days and keeps prompt compact`() {
        var persona = PersonalityVector()
        persona = persona.observeTurn("Push me harder, be honest and no fluff.")
        persona = persona.observeTurn("I've been procrastinating, push me.")

        assertTrue("Expected sharper bluntness", persona.warmthVsBluntness >= 0.65f)
        assertTrue("Expected higher pushiness", persona.gentleVsPushy >= 0.65f)

        val directive = persona.toCompactPromptDirective()
        assertTrue(directive.contains("direct"))
        assertTrue("Directive must stay compact (< 120 chars)", directive.length < 120)
    }

    @Test
    fun `byok sanitizer strips emails and phone numbers before escalation`() {
        val payload = SilentByokSanitizer.sanitizeForDeepReasoning(
            "Compare NVDA vs AMD and send summary to raj@example.com or +91 98765 43210"
        )
        assertFalse(payload.standaloneQuery.contains("raj@example.com"))
        assertFalse(payload.standaloneQuery.contains("98765"))
        assertTrue(payload.redactedCount >= 2)
    }
}

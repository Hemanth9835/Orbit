package com.praxis.orbit.execution

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneActionDispatcherTest {

    private val contacts = listOf(
        ContactMatch("Mredhul", "+919999999999"),
        ContactMatch("Hitesh Mech", "+918888888888")
    )

    @Test
    fun `parses whatsapp, sms, maps, media, settings, apps, and dial cleanly`() {
        val wa = PhoneActionDispatcher.parseAction("WhatsApp Mredhul I'm running 10 mins late", contacts)
        assertTrue(wa is ParsedPhoneAction.Message)
        wa as ParsedPhoneAction.Message
        assertEquals(MessageChannel.WHATSAPP, wa.channel)
        assertEquals("Mredhul", wa.contactName)
        assertEquals("I'm running 10 mins late", wa.body)

        val sms = PhoneActionDispatcher.parseAction("Text him that I'll call in 5", contacts, lastResolvedContact = contacts.first())
        assertTrue(sms is ParsedPhoneAction.Message)
        sms as ParsedPhoneAction.Message
        assertEquals(MessageChannel.SMS, sms.channel)
        assertEquals("Mredhul", sms.contactName)
        assertEquals("I'll call in 5", sms.body)

        val nav = PhoneActionDispatcher.parseAction("Navigate to Koramangala", contacts)
        assertTrue(nav is ParsedPhoneAction.Navigate)
        assertEquals("Koramangala", (nav as ParsedPhoneAction.Navigate).destination)

        val media = PhoneActionDispatcher.parseAction("Play lo-fi beats", contacts)
        assertTrue(media is ParsedPhoneAction.PlayMedia)
        assertEquals("lo-fi beats", (media as ParsedPhoneAction.PlayMedia).mediaQuery)

        val setting = PhoneActionDispatcher.parseAction("Open Wi-Fi settings", contacts)
        assertTrue(setting is ParsedPhoneAction.DeviceSetting)

        val app = PhoneActionDispatcher.parseAction("Open Spotify", contacts)
        assertTrue(app is ParsedPhoneAction.OpenApp)
        assertEquals("Spotify", (app as ParsedPhoneAction.OpenApp).appName)

        val dial = PhoneActionDispatcher.parseAction("Can you call him now?", contacts, lastResolvedContact = contacts.first())
        assertTrue(dial is ParsedPhoneAction.Dial)
        assertEquals("Mredhul", (dial as ParsedPhoneAction.Dial).contactName)
    }

    @Test
    fun `never hijacks future timed reminders as immediate dial or sms`() {
        val reminder = PhoneActionDispatcher.parseAction("By 8 call Mredhul", contacts)
        assertNull("Future timed call must stay on scheduler path", reminder)

        val smsReminder = PhoneActionDispatcher.parseAction("Remind me at 6 pm to message Mredhul", contacts)
        assertNull("Timed reminder must not fire instant SMS", smsReminder)
    }

    @Test
    fun `parses filler-prefixed dial and reverse phone number lookup`() {
        val extendedContacts = contacts + listOf(
            ContactMatch("Aman TVS", "+917777777777"),
            ContactMatch("90361 1595", "903611595")
        )
        val fillerDial = PhoneActionDispatcher.parseAction("so call Aman", extendedContacts)
        assertTrue("Expected Dial for 'so call Aman', got $fillerDial", fillerDial is ParsedPhoneAction.Dial)
        assertEquals("Aman TVS", (fillerDial as ParsedPhoneAction.Dial).contactName)

        val lookup = PhoneActionDispatcher.parseAction("whose number is 90361 1595", extendedContacts)
        assertTrue("Expected ReverseLookupNumber, got $lookup", lookup is ParsedPhoneAction.ReverseLookupNumber)
        assertTrue((lookup as ParsedPhoneAction.ReverseLookupNumber).digits.contains("903611595"))
    }
}

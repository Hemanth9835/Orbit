package com.praxis.orbit.personalization

import com.praxis.orbit.FakeBrainDao
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ZeroDriftPersonalizationTest {

    @Test
    fun `PersonalizationAliasStore resolves confirmed aliases without touching model weights`() = runTest {
        val dao = FakeBrainDao()
        PersonalizationAliasStore.saveConfirmedAlias(dao, "bhai", "Rohan")
        PersonalizationAliasStore.saveConfirmedAlias(dao, "boss", "Vikram")

        val resolved = PersonalizationAliasStore.resolveAliases("Call bhai and message boss", dao)
        assertEquals("Call Rohan and message Vikram", resolved)
    }
}

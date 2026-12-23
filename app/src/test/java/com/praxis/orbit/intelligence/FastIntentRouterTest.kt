package com.praxis.orbit.intelligence

import com.praxis.orbit.models.TaskActionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FastIntentRouterTest {

    @Test
    fun `fast-paths clear alarm commands`() {
        val res = FastIntentRouter.routeOrNull("set an alarm for 6:30 p.m. today")
        assertNotNull(res)
        assertEquals(TaskActionType.ALARM, res!!.tasks.first().actionType)
        assertEquals("18:30", res.tasks.first().startTime)
    }

    @Test
    fun `defers open-ended requests to SLM`() {
        assertNull(FastIntentRouter.routeOrNull("summarize my week and suggest a study plan"))
    }
}

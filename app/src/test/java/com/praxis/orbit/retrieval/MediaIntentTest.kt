package com.praxis.orbit.retrieval

import org.junit.Assert.*
import org.junit.Test

class MediaIntentTest {
    private val engine = PhoneContextQueryEngine

    @Test fun ordinarySpeechDoesNotRequestMedia() {
        listOf(
            "Rahul and Priya went to Bengaluru.",
            "What is the weather in Bengaluru?",
            "Show me directions to Mumbai.",
            "I took photos in Kochi last winter.",
            "I visited Delhi two years ago.",
            "I usually write on a whiteboard.",
            "I deleted the OTP screenshot.",
            "Find a picnic spot in Chennai.",
            "Show me a doctor in Bengaluru.",
            "Find a photo studio in Jaipur.",
            "Show the weather in Goa with pictures.",
            "Please don't show my photos.",
            "Do not open the gallery.",
            "What are the best places to take pictures in Goa?",
            "Nearly done."
        ).forEach {
            assertNotEquals(it, PhoneQueryKind.MEDIA_SEARCH, engine.classifyQuery(it))
            assertFalse(it, engine.wantsGalleryContext(it))
        }
    }

    @Test fun explicitVisualRequestsKeepTheirFilters() {
        listOf("Show photos from Bengaluru.", "Please find my pictures from last winter.",
            "Could you show me the whiteboard screenshot?", "Open my gallery.",
            "Find videos from Hyderabad", "Where are my photos from two years ago?",
            "Show pictures of hotels in Pune", "Orbit, show my OTP screenshot").forEach {
            assertEquals(it, PhoneQueryKind.MEDIA_SEARCH, engine.classifyQuery(it))
            assertTrue(it, engine.wantsGalleryContext(it))
        }
    }

    @Test fun filesAndAudioDoNotNeedPhotoContext() {
        listOf("Open my Aadhaar PDF", "Find my voice notes", "Play my music",
            "Locate the invoice from Bengaluru").forEach {
            assertEquals(it, PhoneQueryKind.MEDIA_SEARCH, engine.classifyQuery(it))
            assertFalse(it, engine.wantsGalleryContext(it))
        }
    }
    @Test fun conversationalScenarios() {
        val relative = "benchmarks/datasets/orbit_voice/v09_scenarios.csv"
        val bank = listOf(java.io.File(relative), java.io.File("..", relative)).first { it.isFile }
        val rows = bank.readLines().drop(1).filter { it.isNotBlank() }
        assertTrue(rows.isNotEmpty())
        val failures = rows.mapNotNull { row ->
            val (id, _, expected, prompt) = row.split(',', limit = 4)
            val text = prompt.trim('"')
            val route = engine.classifyQuery(text)
            val actual = when {
                engine.wantsGalleryContext(text) -> if (route == PhoneQueryKind.MEDIA_SEARCH) "VISUAL" else "INCONSISTENT"
                route == PhoneQueryKind.MEDIA_SEARCH -> "OTHER_MEDIA"
                else -> "NONE"
            }
            if (expected == actual) null else "$id expected $expected got $actual"
        }
        assertTrue(failures.joinToString(), failures.isEmpty())
    }
}

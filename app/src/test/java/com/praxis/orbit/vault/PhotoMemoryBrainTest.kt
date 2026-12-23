package com.praxis.orbit.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class PhotoMemoryBrainTest {

    @Test
    fun offlineGeoGazetteerReverseGeocodesAndMatchesMcLeodganjTypo() {
        val city = OfflineGeoGazetteer.reverseGeocode(32.241, 76.322)
        assertNotNull(city)
        assertEquals("McLeodganj", city?.name)

        val typoMatch = OfflineGeoGazetteer.findPlaceInQuery("almost 2 years back i went to mclodganj")
        assertNotNull(typoMatch)
        assertEquals("McLeodganj", typoMatch?.name)

        val dharamMatch = OfflineGeoGazetteer.findPlaceInQuery("dharamshala trip")
        assertEquals("McLeodganj", dharamMatch?.name)

        // Regression: "tran[sf]ormer" must NEVER false-match "sf" (San Francisco)
        assertEquals(null, OfflineGeoGazetteer.findPlaceInQuery("whiteboard marker about transformer architecture"))
    }

    @Test
    fun tripClusteringPropagatesMcLeodganjToNonGpsNeighborPhotosAndVideos() {
        val baseMs = LocalDate.of(2024, 12, 18).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val geotagged = PhotoMemoryRecord(
            mediaId = 1, contentUri = "content://1", displayName = "IMG_1.jpg", folder = "DCIM",
            mimeType = "image/jpeg", dateTakenMs = baseMs, lat = 32.2426, lon = 76.3213,
            placeName = "McLeodganj", placeRegion = "Himachal Pradesh", dHash = 111L, sharpnessScore = 0.8
        )
        val noGpsVideo = PhotoMemoryRecord(
            mediaId = 2, contentUri = "content://2", displayName = "VID_2.mp4", folder = "DCIM",
            mimeType = "video/mp4", isVideo = true, dateTakenMs = baseMs + 4L * 3_600_000L,
            dHash = 222222L, sharpnessScore = 0.7
        )
        val weeksLater = PhotoMemoryRecord(
            mediaId = 3, contentUri = "content://3", displayName = "IMG_3.jpg", folder = "DCIM",
            mimeType = "image/jpeg", dateTakenMs = baseMs + 20L * 86_400_000L,
            dHash = 333333L, sharpnessScore = 0.6
        )

        val clustered = PhotoMemoryEngine.assignTripClusters(listOf(geotagged, noGpsVideo, weeksLater), ZoneOffset.UTC)
        val vidAfter = clustered.first { it.mediaId == 2L }
        val laterAfter = clustered.first { it.mediaId == 3L }
        assertEquals("McLeodganj", vidAfter.placeName)
        assertEquals("", laterAfter.placeName)
    }

    @Test
    fun hybridSearchFindsMcLeodganjTwoYearsBackAndWhiteboardTransformerDedupingBursts() {
        val today = LocalDate.of(2026, 12, 20)
        val twoYrsAgoMs = LocalDate.of(2024, 12, 18).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val mcleodSharp = PhotoMemoryRecord(
            mediaId = 10, contentUri = "content://10", displayName = "IMG_10.jpg", folder = "DCIM",
            mimeType = "image/jpeg", dateTakenMs = twoYrsAgoMs, placeName = "McLeodganj",
            dHash = 0b1010101010101010L, sharpnessScore = 0.92
        )
        val mcleodBlurryDup = mcleodSharp.copy(
            mediaId = 11, contentUri = "content://11", displayName = "IMG_11.jpg",
            dHash = 0b1010101010101011L, sharpnessScore = 0.25
        )
        val whiteboard = PhotoMemoryRecord(
            mediaId = 20, contentUri = "content://20", displayName = "IMG_20.jpg", folder = "DCIM",
            mimeType = "image/jpeg", dateTakenMs = twoYrsAgoMs + 600L * 86_400_000L,
            mood = PhotoMood.WHITEBOARD_HIGH_CONTRAST, dHash = 0x7FFF000011112222L,
            ocrSnippet = "Whiteboard • Transformer Architecture self attention Q K V", sharpnessScore = 0.85
        )
        val otpJunk = PhotoMemoryRecord(
            mediaId = 30, contentUri = "content://30", displayName = "Screenshot_otp.jpg", folder = "Screenshots",
            mimeType = "image/jpeg", dateTakenMs = twoYrsAgoMs, isOtpJunk = true,
            sourceType = PhotoSourceType.SCREENSHOT, ocrSnippet = "Your OTP is 918273"
        )

        val records = listOf(mcleodSharp, mcleodBlurryDup, whiteboard, otpJunk)
        val tripHits = PhotoMemoryEngine.searchRecords(records, "almost 2 years back i went to mclodganj", today = today)
        assertEquals(1, tripHits.size)
        assertEquals(10L, tripHits.first().mediaId)

        val wbHits = PhotoMemoryEngine.searchRecords(records, "whiteboard marker about transformer architecture", today = today)
        assertEquals(1, wbHits.size)
        assertEquals(20L, wbHits.first().mediaId)

        val otpHits = PhotoMemoryEngine.searchRecords(records, "old otp screenshots", today = today)
        assertEquals(1, otpHits.size)
        assertEquals(30L, otpHits.first().mediaId)
    }

    @Test
    fun flashbackSkipsSensitiveDocsAndRequiresFiveSharpPhotos() {
        val today = LocalDate.of(2026, 12, 20)
        val twoYrsMs = LocalDate.of(2024, 12, 19).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val tripPhotos = (1..5).map { i ->
            PhotoMemoryRecord(
                mediaId = i.toLong(), contentUri = "content://$i", displayName = "IMG_$i.jpg",
                folder = "DCIM", mimeType = "image/jpeg", dateTakenMs = twoYrsMs + i * 1000L,
                placeName = "McLeodganj", sharpnessScore = 0.7, isSensitive = false
            )
        }
        val sensitive = PhotoMemoryRecord(
            mediaId = 99, contentUri = "content://99", displayName = "aadhaar.jpg",
            folder = "DCIM", mimeType = "image/jpeg", dateTakenMs = twoYrsMs,
            placeName = "McLeodganj", sharpnessScore = 0.9, isSensitive = true
        )

        val fb = PhotoMemoryEngine.findFlashback(tripPhotos + sensitive, today = today, zoneId = ZoneOffset.UTC)
        assertNotNull(fb)
        assertEquals("2 years ago · McLeodganj", fb?.title)
        assertFalse(fb!!.records.any { it.isSensitive })
    }

    @Test
    fun dHashAndIso6709ParsingAndSourceClassificationWork() {
        assertTrue(PhotoBrainAnalyzer.areNearDuplicates(0b11110000L, 0b11110011L))
        assertFalse(PhotoBrainAnalyzer.areNearDuplicates(0b11110000L, 0b00001111L))

        val (lat, lon) = PhotoBrainAnalyzer.parseIso6709Location("+32.2426+076.3213/")
        assertEquals(32.2426, lat!!, 0.001)
        assertEquals(76.3213, lon!!, 0.001)

        assertEquals(PhotoSourceType.SCREENSHOT, PhotoBrainAnalyzer.classifySourceType("Pictures/Screenshots", "Screenshot_1.jpg", ""))
        assertEquals(PhotoSourceType.WHATSAPP_MEDIA, PhotoBrainAnalyzer.classifySourceType("WhatsApp Images", "IMG-WA001.jpg", ""))
        assertEquals(PhotoSourceType.CAMERA_PHOTO, PhotoBrainAnalyzer.classifySourceType("DCIM/Camera", "IMG_2024.jpg", "Xiaomi"))
        assertTrue(PhotoBrainAnalyzer.isOtpOrJunkScreenshot(PhotoSourceType.SCREENSHOT, "Your OTP is 445566. Do not share."))
        assertTrue(PhotoBrainAnalyzer.isSensitiveDocument("Permanent Account Number ABCDE1234F"))
    }
}

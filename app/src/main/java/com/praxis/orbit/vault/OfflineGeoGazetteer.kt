package com.praxis.orbit.vault

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class OfflineCity(
    val name: String,
    val region: String,
    val lat: Double,
    val lon: Double,
    val aliases: List<String> = emptyList()
)

/**
 * 0 MB-bloat offline reverse-geocoder for India, Himalayan/weekend getaways, and major world hubs.
 * Converts photo EXIF GPS coordinates -> human place name with zero network calls.
 * Also supports fuzzy alias matching (e.g. "mclodganj", "mcleod", "dharamshala" -> McLeodganj).
 */
object OfflineGeoGazetteer {

    private val CITIES: List<OfflineCity> = listOf(
        // Himachal & Uttarakhand
        OfflineCity("McLeodganj", "Himachal Pradesh", 32.2426, 76.3213, listOf("mclodganj", "mcleod", "dharamshala", "dharamsala", "bhagsunag", "bhagsu", "triund", "kangra")),
        OfflineCity("Manali", "Himachal Pradesh", 32.2396, 77.1887, listOf("solang", "rohtang", "kullu", "sissu", "atal tunnel")),
        OfflineCity("Kasol", "Himachal Pradesh", 32.0100, 77.3150, listOf("parvati", "kheerganga", "tosh", "malana")),
        OfflineCity("Shimla", "Himachal Pradesh", 31.1048, 77.1734, listOf("kufri", "mashobra", "mall road")),
        OfflineCity("Spiti", "Himachal Pradesh", 32.2461, 78.0349, listOf("kaza", "key monastery", "chandratal")),
        OfflineCity("Bir Billing", "Himachal Pradesh", 32.0493, 76.7219, listOf("bir", "billing", "palampur")),
        OfflineCity("Dalhousie", "Himachal Pradesh", 32.5387, 75.9710, listOf("khajjiar")),
        OfflineCity("Leh", "Ladakh", 34.1526, 77.5771, listOf("ladakh", "pangong", "nubra", "khardung")),
        OfflineCity("Rishikesh", "Uttarakhand", 30.0869, 78.2676, listOf("haridwar", "shivpuri", "lakshman jhula")),
        OfflineCity("Dehradun", "Uttarakhand", 30.3165, 78.0322, listOf("doon")),
        OfflineCity("Mussoorie", "Uttarakhand", 30.4598, 78.0644, listOf("landour", "kempty")),
        OfflineCity("Nainital", "Uttarakhand", 29.3919, 79.4542, listOf("bhimtal", "almora", "mukteshwar")),
        OfflineCity("Auli", "Uttarakhand", 30.5290, 79.5661, listOf("joshimath")),
        // North India
        OfflineCity("Delhi", "NCR", 28.6139, 77.2090, listOf("new delhi", "ncr", "connaught", "saket", "hauz khas")),
        OfflineCity("Gurugram", "Haryana", 28.4595, 77.0266, listOf("gurgaon", "cyber city", "dlf")),
        OfflineCity("Noida", "Uttar Pradesh", 28.5355, 77.3910, listOf("greater noida")),
        OfflineCity("Chandigarh", "Punjab", 30.7333, 76.7794, listOf("mohali", "panchkula")),
        OfflineCity("Amritsar", "Punjab", 31.6340, 74.8723, listOf("golden temple")),
        OfflineCity("Jaipur", "Rajasthan", 26.9124, 75.7873, listOf("amer", "pink city")),
        OfflineCity("Udaipur", "Rajasthan", 24.5854, 73.7125, listOf("pichola")),
        OfflineCity("Jodhpur", "Rajasthan", 26.2389, 73.0243, listOf("mehrangarh")),
        OfflineCity("Jaisalmer", "Rajasthan", 26.9157, 70.9083, listOf("sam dunes")),
        OfflineCity("Agra", "Uttar Pradesh", 27.1767, 78.0081, listOf("taj mahal")),
        OfflineCity("Varanasi", "Uttar Pradesh", 25.3176, 82.9739, listOf("banaras", "kashi")),
        OfflineCity("Lucknow", "Uttar Pradesh", 26.8467, 80.9462),
        OfflineCity("Srinagar", "Jammu & Kashmir", 34.0837, 74.7973, listOf("kashmir", "gulmarg", "pahalgam", "dal lake")),
        // West & South India
        OfflineCity("Mumbai", "Maharashtra", 19.0760, 72.8777, listOf("bombay", "bandra", "andheri", "powai", "colaba", "navi mumbai")),
        OfflineCity("Pune", "Maharashtra", 18.5204, 73.8567, listOf("hinjewadi", "baner", "koregaon", "lonavala", "mahabaleshwar")),
        OfflineCity("Goa", "Goa", 15.2993, 74.1240, listOf("panaji", "panjim", "calangute", "baga", "anjuna", "vagator", "arambol", "palolem")),
        OfflineCity("Ahmedabad", "Gujarat", 23.0225, 72.5714, listOf("gandhinagar")),
        OfflineCity("Surat", "Gujarat", 21.1702, 72.8311),
        OfflineCity("Indore", "Madhya Pradesh", 22.7196, 75.8577),
        OfflineCity("Bhopal", "Madhya Pradesh", 23.2599, 77.4126),
        OfflineCity("Bengaluru", "Karnataka", 12.9716, 77.5946, listOf("bangalore", "indiranagar", "koramangala", "whitefield", "hsr")),
        OfflineCity("Mysuru", "Karnataka", 12.2958, 76.6394, listOf("mysore")),
        OfflineCity("Coorg", "Karnataka", 12.3375, 75.8069, listOf("madikeri", "kodagu")),
        OfflineCity("Gokarna", "Karnataka", 14.5479, 74.3188, listOf("om beach")),
        OfflineCity("Hampi", "Karnataka", 15.3350, 76.4600),
        OfflineCity("Hyderabad", "Telangana", 17.3850, 78.4867, listOf("hitech", "gachibowli", "jubilee hills", "secunderabad")),
        OfflineCity("Chennai", "Tamil Nadu", 13.0827, 80.2707, listOf("madras")),
        OfflineCity("Puducherry", "Tamil Nadu", 11.9416, 79.8083, listOf("pondicherry", "pondy", "auroville")),
        OfflineCity("Ooty", "Tamil Nadu", 11.4102, 76.6950, listOf("coonoor", "nilgiris")),
        OfflineCity("Kodaikanal", "Tamil Nadu", 10.2381, 77.4892, listOf("kodai")),
        OfflineCity("Kochi", "Kerala", 9.9312, 76.2673, listOf("cochin", "fort kochi", "ernakulam")),
        OfflineCity("Munnar", "Kerala", 10.0889, 77.0595),
        OfflineCity("Alleppey", "Kerala", 9.4981, 76.3388, listOf("alappuzha")),
        OfflineCity("Varkala", "Kerala", 8.7379, 76.7163),
        // East & Northeast
        OfflineCity("Kolkata", "West Bengal", 22.5726, 88.3639, listOf("calcutta")),
        OfflineCity("Darjeeling", "West Bengal", 27.0410, 88.2663),
        OfflineCity("Gangtok", "Sikkim", 27.3314, 88.6138, listOf("sikkim", "lachung")),
        OfflineCity("Shillong", "Meghalaya", 25.5788, 91.8933, listOf("meghalaya", "cherrapunji", "dawki")),
        OfflineCity("Guwahati", "Assam", 26.1445, 91.7362),
        OfflineCity("Puri", "Odisha", 19.8135, 85.8312, listOf("bhubaneswar", "konark")),
        // Popular International
        OfflineCity("Dubai", "UAE", 25.2048, 55.2708, listOf("abu dhabi")),
        OfflineCity("Singapore", "Singapore", 1.3521, 103.8198),
        OfflineCity("Bangkok", "Thailand", 13.7563, 100.5018, listOf("thailand", "phuket", "krabi")),
        OfflineCity("Bali", "Indonesia", -8.3405, 115.0920, listOf("ubud", "seminyak")),
        OfflineCity("London", "UK", 51.5072, -0.1276),
        OfflineCity("Paris", "France", 48.8566, 2.3522),
        OfflineCity("Tokyo", "Japan", 35.6762, 139.6503, listOf("kyoto", "osaka")),
        OfflineCity("New York", "USA", 40.7128, -74.0060, listOf("nyc", "manhattan")),
        OfflineCity("San Francisco", "USA", 37.7749, -122.4194, listOf("sf", "bay area"))
    )

    fun reverseGeocode(lat: Double, lon: Double, maxKm: Double = 75.0): OfflineCity? {
        if (lat == 0.0 && lon == 0.0) return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        var best: OfflineCity? = null
        var bestKm = Double.MAX_VALUE
        for (city in CITIES) {
            val km = haversineKm(lat, lon, city.lat, city.lon)
            if (km < bestKm) {
                bestKm = km
                best = city
            }
        }
        return if (bestKm <= maxKm) best else null
    }

    /**
     * Resolves a city/place mentioned in user speech (including common misspellings like "mclodganj").
     * Strictly uses word boundaries so substrings like "tran[sf]ormer" never match "sf" (San Francisco)!
     */
    fun findPlaceInQuery(rawQuery: String): OfflineCity? {
        val lower = rawQuery.lowercase()
        // Exact word-boundary name or alias hit first
        for (city in CITIES) {
            if (containsWholePhrase(lower, city.name.lowercase())) return city
            if (city.aliases.any { containsWholePhrase(lower, it.lowercase()) }) return city
        }
        // Lightweight typo tolerance (edit distance <= 2) ONLY for distinctive words length >= 7
        val words = lower.replace(Regex("[^a-z\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 7 }
        for (w in words) {
            for (city in CITIES) {
                val cName = city.name.lowercase()
                if (cName.length >= 6 && kotlin.math.abs(w.length - cName.length) <= 2 && editDistance(w, cName) <= 2) return city
                if (city.aliases.any { it.length >= 6 && !it.contains(' ') && kotlin.math.abs(w.length - it.length) <= 2 && editDistance(w, it) <= 2 }) return city
            }
        }
        return null
    }

    private fun containsWholePhrase(haystack: String, phrase: String): Boolean {
        if (phrase.isBlank()) return false
        return Regex("""\b${Regex.escape(phrase)}\b""").containsMatchIn(haystack)
    }

    fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    private fun editDistance(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
                prev = temp
            }
        }
        return dp[b.length]
    }
}

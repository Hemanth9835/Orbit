package com.praxis.orbit.companion

import android.content.Context
import com.praxis.orbit.ingestion.CrossAppSignal
import com.praxis.orbit.ingestion.CrossAppSignalExtractor
import com.praxis.orbit.ingestion.CrossAppSignalKind
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class PaLoopStatus {
    OPEN,
    DONE,
    SKIPPED
}

data class PaOpenLoopItem(
    val id: String,
    val category: String,
    val title: String,
    val subtitle: String,
    val sender: String = "",
    val url: String? = null,
    val linkedDocId: String? = null,
    val linkedDocTitle: String? = null,
    val amountText: String? = null,
    val dateHint: String? = null,
    val primaryActionLabel: String = "Done",
    val basePriority: Double = 0.70,
    val status: PaLoopStatus = PaLoopStatus.OPEN,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class PaDossierSnapshot(
    val whisperText: String,
    val generatedBy: String,
    val dateIso: String,
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * PA-1 Open-Loop Action Engine (Fast Reflex PA + Taste/Fatigue Memory):
 * - Converts live signals (bills, renewals, promises, PNR travel, shared job links)
 *   into crisp, actionable open loops with pre-attached Vault documents.
 * - Auto-closes bill loops when payment-confirmation alerts arrive.
 * - Learns dismissal fatigue: skipping a category 3+ times pushes it quiet.
 * - Surfaces AT MOST 3 top-ranked items; empty list = pure silence.
 */
object PaOpenLoopEngine {

    private const val PREFS_NAME = "orbit_pa_open_loops"
    private const val KEY_LOOPS = "loops_json"
    private const val KEY_SKIPS = "skip_counts_json"
    private const val KEY_DOSSIER = "dossier_json"
    private const val MAX_STORED_LOOPS = 60
    private const val FATIGUE_SKIP_THRESHOLD = 3
    private const val SURFACE_THRESHOLD = 0.45
    private const val DEFAULT_TTL_MS = 14L * 86_400_000L

    fun signalToLoop(
        signal: CrossAppSignal,
        linkedDocId: String? = null,
        linkedDocTitle: String? = null
    ): PaOpenLoopItem {
        val rawKey = signal.url?.lowercase(Locale.ROOT)
            ?: "${signal.kind.name}:${signal.senderOrApp.lowercase(Locale.ROOT)}:${signal.title.lowercase(Locale.ROOT)}:${signal.amountText.orEmpty()}"
        val stableId = "loop_${(rawKey.hashCode() and 0x7FFFFFFF).toString(16)}"

        val (priority, actionLabel, subtitle) = when (signal.kind) {
            CrossAppSignalKind.POLICY_RENEWAL -> Triple(
                0.92,
                if (linkedDocId != null) "Open PDF" else "Ping 7pm",
                listOfNotNull(signal.dateHint, signal.amountText, linkedDocTitle?.let { "Doc: $it" })
                    .joinToString(" · ").ifBlank { signal.summary.take(72) }
            )
            CrossAppSignalKind.EMI_OR_BILL -> Triple(
                0.90,
                "Ping 7pm",
                listOfNotNull(signal.amountText, signal.dateHint?.let { "Due $it" })
                    .joinToString(" · ").ifBlank { signal.summary.take(72) }
            )
            CrossAppSignalKind.PNR_TRAVEL -> Triple(
                0.88,
                if (linkedDocId != null) "Open Ticket" else "Done",
                listOfNotNull(signal.referenceCode?.let { "PNR $it" }, signal.dateHint)
                    .joinToString(" · ").ifBlank { signal.summary.take(72) }
            )
            CrossAppSignalKind.PROMISE_FOLLOW_UP -> Triple(
                0.82,
                if (linkedDocId != null) "Copy Masked" else "Ping 7pm",
                linkedDocTitle?.let { "Ready: $it" } ?: signal.summary.take(72)
            )
            CrossAppSignalKind.SHARED_LINK_ACTION -> Triple(
                0.78,
                "Open",
                listOfNotNull(signal.dateHint, signal.url?.removePrefix("https://")?.removePrefix("http://")?.take(42))
                    .joinToString(" · ").ifBlank { signal.summary.take(72) }
            )
            CrossAppSignalKind.DELIVERY -> Triple(
                0.62,
                "Done",
                signal.dateHint ?: signal.summary.take(72)
            )
        }

        return PaOpenLoopItem(
            id = stableId,
            category = signal.kind.name,
            title = signal.title.take(56),
            subtitle = subtitle.take(80),
            sender = signal.senderOrApp,
            url = signal.url,
            linkedDocId = linkedDocId,
            linkedDocTitle = linkedDocTitle,
            amountText = signal.amountText,
            dateHint = signal.dateHint,
            primaryActionLabel = actionLabel,
            basePriority = priority,
            status = PaLoopStatus.OPEN,
            createdAtMs = signal.timestampMs
        )
    }

    fun effectiveScore(
        item: PaOpenLoopItem,
        skipCounts: Map<String, Int>,
        nowMs: Long = System.currentTimeMillis()
    ): Double {
        if (item.status != PaLoopStatus.OPEN) return 0.0
        val ageMs = (nowMs - item.createdAtMs).coerceAtLeast(0L)
        if (ageMs > DEFAULT_TTL_MS) return 0.0
        val skips = skipCounts[item.category] ?: 0
        val fatigueMult = if (skips >= FATIGUE_SKIP_THRESHOLD) 0.2 else 1.0
        val ageDays = ageMs / 86_400_000.0
        val freshness = (1.0 - ageDays * 0.03).coerceIn(0.65, 1.0)
        return item.basePriority * fatigueMult * freshness
    }

    fun selectTopOpenLoops(
        loops: List<PaOpenLoopItem>,
        skipCounts: Map<String, Int>,
        limit: Int = 3,
        nowMs: Long = System.currentTimeMillis()
    ): List<PaOpenLoopItem> {
        return loops
            .map { it to effectiveScore(it, skipCounts, nowMs) }
            .filter { (_, score) -> score >= SURFACE_THRESHOLD }
            .sortedWith(compareByDescending<Pair<PaOpenLoopItem, Double>> { it.second }.thenByDescending { it.first.createdAtMs })
            .take(limit)
            .map { it.first }
    }

    fun autoClosePaidBills(
        loops: List<PaOpenLoopItem>,
        senderOrTitle: String,
        body: String
    ): Pair<List<PaOpenLoopItem>, Int> {
        if (!CrossAppSignalExtractor.isBillPaidAlert("$senderOrTitle $body")) return loops to 0
        val hay = "$senderOrTitle $body".lowercase(Locale.ROOT)
        var closedCount = 0
        val updated = loops.map { loop ->
            if (loop.status != PaLoopStatus.OPEN || loop.category != CrossAppSignalKind.EMI_OR_BILL.name) {
                loop
            } else {
                val senderToken = loop.sender.lowercase(Locale.ROOT)
                    .split(Regex("""\s+"""))
                    .firstOrNull { it.length >= 3 }
                val amountClean = loop.amountText?.replace(Regex("""[^\d]"""), "").orEmpty()
                val bodyDigits = hay.replace(Regex("""[^\d]"""), "")
                val matchesSender = senderToken != null && hay.contains(senderToken)
                val matchesAmount = amountClean.length >= 3 && bodyDigits.contains(amountClean)
                if (matchesSender || matchesAmount) {
                    closedCount++
                    loop.copy(status = PaLoopStatus.DONE)
                } else {
                    loop
                }
            }
        }
        return updated to closedCount
    }

    fun buildWhisperLine(
        topLoops: List<PaOpenLoopItem>,
        dossier: PaDossierSnapshot? = null
    ): String {
        if (topLoops.isEmpty()) return ""
        val firstLinkGroup = topLoops.filter { it.category == CrossAppSignalKind.SHARED_LINK_ACTION.name }
        if (firstLinkGroup.size >= 2) {
            val sender = firstLinkGroup.first().sender.ifBlank { "Someone" }
            if (firstLinkGroup.all { it.sender.equals(sender, ignoreCase = true) }) {
                return "$sender sent ${firstLinkGroup.size} links · tap"
            }
        }
        if (dossier != null && dossier.whisperText.isNotBlank() && dossier.generatedBy == "gemma4") {
            return "${dossier.whisperText.take(64).trimEnd('.')} · tap"
        }
        return if (topLoops.size == 1) {
            "${topLoops.first().title} · tap"
        } else {
            "${topLoops.size} things ready · tap"
        }
    }

    // ---- Android SharedPreferences persistence (zero schema migration risk) ----

    fun ingestSignal(
        context: Context,
        signal: CrossAppSignal,
        linkedDocId: String? = null,
        linkedDocTitle: String? = null
    ): PaOpenLoopItem {
        val item = signalToLoop(signal, linkedDocId, linkedDocTitle)
        synchronized(this) {
            val current = loadLoops(context).toMutableList()
            val existingIdx = current.indexOfFirst { it.id == item.id }
            if (existingIdx >= 0) {
                val prev = current[existingIdx]
                if (prev.status == PaLoopStatus.OPEN) {
                    current[existingIdx] = item.copy(
                        linkedDocId = item.linkedDocId ?: prev.linkedDocId,
                        linkedDocTitle = item.linkedDocTitle ?: prev.linkedDocTitle
                    )
                }
            } else {
                current.add(0, item)
            }
            saveLoops(context, current.take(MAX_STORED_LOOPS))
        }
        return item
    }

    fun tryAutoClosePaidBill(context: Context, senderOrTitle: String, body: String): Int {
        synchronized(this) {
            val current = loadLoops(context)
            val (updated, count) = autoClosePaidBills(current, senderOrTitle, body)
            if (count > 0) saveLoops(context, updated)
            return count
        }
    }

    fun markDone(context: Context, loopId: String) {
        synchronized(this) {
            val updated = loadLoops(context).map {
                if (it.id == loopId) it.copy(status = PaLoopStatus.DONE) else it
            }
            saveLoops(context, updated)
        }
    }

    fun markSkipped(context: Context, loopId: String) {
        synchronized(this) {
            val current = loadLoops(context)
            val target = current.firstOrNull { it.id == loopId }
            val updated = current.map {
                if (it.id == loopId) it.copy(status = PaLoopStatus.SKIPPED) else it
            }
            saveLoops(context, updated)
            if (target != null) {
                val skips = loadSkipCounts(context).toMutableMap()
                skips[target.category] = (skips[target.category] ?: 0) + 1
                saveSkipCounts(context, skips)
            }
        }
    }

    fun getTopLoops(context: Context, limit: Int = 3): List<PaOpenLoopItem> {
        return selectTopOpenLoops(loadLoops(context), loadSkipCounts(context), limit = limit)
    }

    fun saveDossier(context: Context, snapshot: PaDossierSnapshot) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val obj = JSONObject().apply {
            put("whisperText", snapshot.whisperText)
            put("generatedBy", snapshot.generatedBy)
            put("dateIso", snapshot.dateIso)
            put("updatedAtMs", snapshot.updatedAtMs)
        }
        prefs.edit().putString(KEY_DOSSIER, obj.toString()).apply()
    }

    fun loadDossier(context: Context): PaDossierSnapshot? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_DOSSIER, null) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            PaDossierSnapshot(
                whisperText = obj.optString("whisperText"),
                generatedBy = obj.optString("generatedBy", "ranked"),
                dateIso = obj.optString("dateIso"),
                updatedAtMs = obj.optLong("updatedAtMs", 0L)
            )
        }.getOrNull()
    }

    fun loadLoops(context: Context): List<PaOpenLoopItem> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_LOOPS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                PaOpenLoopItem(
                    id = o.optString("id"),
                    category = o.optString("category"),
                    title = o.optString("title"),
                    subtitle = o.optString("subtitle"),
                    sender = o.optString("sender"),
                    url = o.optString("url").takeIf { it.isNotBlank() },
                    linkedDocId = o.optString("linkedDocId").takeIf { it.isNotBlank() },
                    linkedDocTitle = o.optString("linkedDocTitle").takeIf { it.isNotBlank() },
                    amountText = o.optString("amountText").takeIf { it.isNotBlank() },
                    dateHint = o.optString("dateHint").takeIf { it.isNotBlank() },
                    primaryActionLabel = o.optString("primaryActionLabel", "Done"),
                    basePriority = o.optDouble("basePriority", 0.7),
                    status = runCatching { PaLoopStatus.valueOf(o.optString("status", "OPEN")) }
                        .getOrDefault(PaLoopStatus.OPEN),
                    createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis())
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun saveLoops(context: Context, loops: List<PaOpenLoopItem>) {
        val arr = JSONArray()
        for (item in loops) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("category", item.category)
                    put("title", item.title)
                    put("subtitle", item.subtitle)
                    put("sender", item.sender)
                    item.url?.let { put("url", it) }
                    item.linkedDocId?.let { put("linkedDocId", it) }
                    item.linkedDocTitle?.let { put("linkedDocTitle", it) }
                    item.amountText?.let { put("amountText", it) }
                    item.dateHint?.let { put("dateHint", it) }
                    put("primaryActionLabel", item.primaryActionLabel)
                    put("basePriority", item.basePriority)
                    put("status", item.status.name)
                    put("createdAtMs", item.createdAtMs)
                }
            )
        }
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_LOOPS, arr.toString()).apply()
    }

    fun loadSkipCounts(context: Context): Map<String, Int> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_SKIPS, null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            obj.keys().asSequence().associateWith { obj.optInt(it, 0) }
        }.getOrDefault(emptyMap())
    }

    private fun saveSkipCounts(context: Context, skips: Map<String, Int>) {
        val obj = JSONObject()
        skips.forEach { (k, v) -> obj.put(k, v) }
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_SKIPS, obj.toString()).apply()
    }
}

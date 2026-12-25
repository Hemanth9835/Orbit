package com.praxis.orbit.ingestion

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.Locale

enum class UrgentEventKind {
    RESCHEDULE,
    BILL_DUE,
    SECURITY_ALERT,
    REPEAT_MISSED_CALL
}

data class UrgentEventSignal(
    val key: String,
    val kind: UrgentEventKind,
    val senderOrTitle: String,
    val summary: String,
    val appLabel: String,
    val timestampMs: Long
)

data class CapturedNotification(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val senderOrTitle: String,
    val body: String,
    val category: String,
    val timestampMs: Long
)

/**
 * 100% On-Device Private Notification Listener (Phase 4):
 * Keeps a bounded rolling 24h in-memory buffer of unread messaging/email/missed-call alerts
 * (never persisted in plaintext and zero network upload) while filtering out OTP/promo noise.
 */
class OrbitNotificationListenerService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == packageName || sbn.isOngoing) return

        val extras = sbn.notification?.extras ?: return
        val category = sbn.notification?.category.orEmpty()
        val pkg = sbn.packageName.orEmpty()
        val isRelevantChannel = pkg in RELEVANT_PACKAGES ||
            category in setOf(Notification.CATEGORY_MESSAGE, Notification.CATEGORY_EMAIL, Notification.CATEGORY_CALL)
        if (!isRelevantChannel) return
        if (!PrivateSignalsHelper.isPackageAllowed(applicationContext, pkg)) return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        if (shouldSkipNoise(title, text)) return

        val item = CapturedNotification(
            key = sbn.key,
            packageName = pkg,
            appLabel = resolveFriendlyAppLabel(pkg),
            senderOrTitle = title.ifBlank { resolveFriendlyAppLabel(pkg) }.take(48),
            body = text.take(180),
            category = category,
            timestampMs = sbn.postTime
        )
        val urgent = recordNotification(item)
        if (urgent != null) {
            persistUrgentSignalAsync(applicationContext, urgent)
        }
        // Auto-close matching open bill loops when a payment confirmation alert arrives
        if (CrossAppSignalExtractor.isBillPaidAlert("${item.senderOrTitle} ${item.body}")) {
            runCatching {
                com.praxis.orbit.companion.PaOpenLoopEngine.tryAutoClosePaidBill(
                    context = applicationContext,
                    senderOrTitle = item.senderOrTitle,
                    body = item.body
                )
            }
        }
        CrossAppSignalExtractor.extract(
            senderOrTitle = item.senderOrTitle,
            body = item.body,
            appLabel = item.appLabel,
            timestampMs = item.timestampMs
        )?.let { crossApp ->
            persistCrossAppSignalAsync(applicationContext, crossApp)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: return
        synchronized(bufferLock) {
            buffer.removeAll { it.key == key }
        }
    }

    companion object {
        private const val MAX_ITEMS = 40
        private const val TTL_MS = 24 * 60 * 60 * 1000L

        private val RELEVANT_PACKAGES = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.google.android.gm",
            "com.google.android.apps.messaging",
            "com.android.mms",
            "com.Slack",
            "com.microsoft.teams",
            "org.telegram.messenger",
            "com.google.android.dialer",
            "com.android.contacts",
            "com.android.incallui"
        )

        private val NOISE_PATTERNS = listOf(
            "otp", "one time password", "verification code", "do not share",
            "checking for new messages", "messages from web", "backup in progress",
            "downloading", "syncing"
        )
        private val RESCHEDULE_REGEX = Regex(
            """\b(?:reschedul(?:e|ed|ing)|postpon(?:e|ed)|moved\s+to|shifted\s+to|pushed\s+to|delayed\s+(?:by|to)|running\s+\d+\s*(?:min|minute)|cancelled|canceled)\b""",
            RegexOption.IGNORE_CASE
        )
        private val BILL_DUE_REGEX = Regex(
            """\b(?:bill\s+due|payment\s+due|due\s+date|due\s+on|due\s+tomorrow|overdue|policy\s+expir|renewal\s+due|last\s+date\s+to\s+pay|emi\s+due)\b""",
            RegexOption.IGNORE_CASE
        )
        private val SECURITY_REGEX = Regex(
            """\b(?:unauthori[sz]ed|suspicious|card\s+blocked|account\s+locked|failed\s+login|fraud|declined\s+transaction|disputed)\b""",
            RegexOption.IGNORE_CASE
        )

        private val bufferLock = Any()
        private val buffer = mutableListOf<CapturedNotification>()
        private val urgentSignals = mutableListOf<UrgentEventSignal>()
        private val missedCallTimestampsBySender = mutableMapOf<String, MutableList<Long>>()
        private const val REPEAT_CALL_WINDOW_MS = 60 * 60 * 1000L

        fun isNotificationAccessEnabled(context: Context): Boolean {
            val cn = ComponentName(context, OrbitNotificationListenerService::class.java)
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
            return flat.split(":").any {
                it.equals(cn.flattenToString(), ignoreCase = true) ||
                    it.equals(cn.flattenToShortString(), ignoreCase = true)
            }
        }

        fun openNotificationAccessSettings(context: Context): Boolean {
            return runCatching {
                val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }.isSuccess
        }

        internal fun shouldSkipNoise(title: String, body: String): Boolean {
            val combined = "$title $body".lowercase(Locale.ROOT)
            return NOISE_PATTERNS.any { combined.contains(it) }
        }

        internal fun recordNotification(
            item: CapturedNotification,
            nowMs: Long = System.currentTimeMillis()
        ): UrgentEventSignal? {
            synchronized(bufferLock) {
                pruneExpiredLocked(nowMs)
                buffer.removeAll { it.key == item.key }
                buffer.add(0, item)
                while (buffer.size > MAX_ITEMS) {
                    buffer.removeAt(buffer.lastIndex)
                }
                val signal = detectUrgentSignalLocked(item, nowMs)
                if (signal != null) {
                    urgentSignals.removeAll { it.key == signal.key }
                    urgentSignals.add(0, signal)
                    while (urgentSignals.size > 12) {
                        urgentSignals.removeAt(urgentSignals.lastIndex)
                    }
                }
                return signal
            }
        }

        private val brainPersistExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "orbit-notif-brain-sync").apply { isDaemon = true }
        }

        fun persistUrgentSignalAsync(context: Context, signal: UrgentEventSignal) {
            val appCtx = context.applicationContext
            brainPersistExecutor.execute {
                kotlinx.coroutines.runBlocking {
                    runCatching {
                        val db = com.praxis.orbit.data.TaskDatabase.getInstance(appCtx)
                        val repo = com.praxis.orbit.repository.BrainRepository(db.brainDao())
                        val attrs = org.json.JSONObject().apply {
                            put("source", "notification_radar")
                            put("kind", signal.kind.name)
                            put("appLabel", signal.appLabel)
                            put("sender", signal.senderOrTitle)
                            put("timestampMs", signal.timestampMs)
                            put("signalKey", signal.key)
                        }.toString()
                        val title = "${signal.kind.name.replace('_', ' ')}: ${signal.senderOrTitle}".take(56)
                        repo.upsertEntityWithEmbedding(
                            type = com.praxis.orbit.data.brain.BrainEntityType.FACT,
                            title = title,
                            summary = signal.summary.take(240),
                            attributesJson = attrs,
                            importance = if (signal.kind == UrgentEventKind.SECURITY_ALERT) 0.92f else 0.78f,
                            sensitivity = com.praxis.orbit.data.brain.BrainSensitivity.PRIVATE,
                            trustOrigin = com.praxis.orbit.data.TrustOrigin.EXTERNAL_UNTRUSTED,
                            now = signal.timestampMs
                        )
                    }
                }
            }
        }

        fun persistCrossAppSignalAsync(context: Context, signal: CrossAppSignal) {
            val appCtx = context.applicationContext
            brainPersistExecutor.execute {
                kotlinx.coroutines.runBlocking {
                    runCatching {
                        val db = com.praxis.orbit.data.TaskDatabase.getInstance(appCtx)
                        CrossAppSignalExtractor.persistAndLink(signal, db.brainDao())
                        val linkedDoc = if (signal.kind in setOf(
                                CrossAppSignalKind.PROMISE_FOLLOW_UP,
                                CrossAppSignalKind.POLICY_RENEWAL,
                                CrossAppSignalKind.PNR_TRAVEL
                            )
                        ) {
                            val query = listOfNotNull(signal.referenceCode, signal.summary)
                                .joinToString(" ").take(64)
                            com.praxis.orbit.vault.ConfidentialVaultService
                                .instantSpotlightMatch(appCtx, query, limit = 1)
                                .firstOrNull()
                        } else null
                        com.praxis.orbit.companion.PaOpenLoopEngine.ingestSignal(
                            context = appCtx,
                            signal = signal,
                            linkedDocId = linkedDoc?.entityId,
                            linkedDocTitle = linkedDoc?.displayTitle
                        )
                    }
                }
            }
        }

        private fun detectUrgentSignalLocked(item: CapturedNotification, nowMs: Long): UrgentEventSignal? {
            val combined = "${item.senderOrTitle} ${item.body}"
            val isMissedCall = item.category == Notification.CATEGORY_CALL &&
                combined.contains("missed call", ignoreCase = true)
            if (isMissedCall) {
                val senderKey = item.senderOrTitle.lowercase(Locale.ROOT)
                val list = missedCallTimestampsBySender.getOrPut(senderKey) { mutableListOf() }
                list.removeAll { (nowMs - it) > REPEAT_CALL_WINDOW_MS }
                list.add(item.timestampMs)
                if (list.size >= 2) {
                    return UrgentEventSignal(
                        key = "repeat_call:$senderKey",
                        kind = UrgentEventKind.REPEAT_MISSED_CALL,
                        senderOrTitle = item.senderOrTitle,
                        summary = "${list.size} missed calls from ${item.senderOrTitle} in the last hour",
                        appLabel = item.appLabel,
                        timestampMs = item.timestampMs
                    )
                }
            }

            val kind = when {
                SECURITY_REGEX.containsMatchIn(combined) -> UrgentEventKind.SECURITY_ALERT
                RESCHEDULE_REGEX.containsMatchIn(combined) -> UrgentEventKind.RESCHEDULE
                BILL_DUE_REGEX.containsMatchIn(combined) -> UrgentEventKind.BILL_DUE
                else -> return null
            }
            val label = when (kind) {
                UrgentEventKind.SECURITY_ALERT -> "Alert from ${item.senderOrTitle}"
                UrgentEventKind.RESCHEDULE -> "Schedule change: ${item.senderOrTitle}"
                UrgentEventKind.BILL_DUE -> "Bill / renewal: ${item.senderOrTitle}"
                UrgentEventKind.REPEAT_MISSED_CALL -> "Repeat missed call: ${item.senderOrTitle}"
            }
            return UrgentEventSignal(
                key = "${kind.name}:${item.key}",
                kind = kind,
                senderOrTitle = item.senderOrTitle,
                summary = "$label — ${item.body.take(90)}",
                appLabel = item.appLabel,
                timestampMs = item.timestampMs
            )
        }

        fun getUrgentSignals(limit: Int = 4, nowMs: Long = System.currentTimeMillis()): List<UrgentEventSignal> {
            synchronized(bufferLock) {
                pruneExpiredLocked(nowMs)
                return urgentSignals.take(limit)
            }
        }

        fun getTopUrgentAnchorOrNull(nowMs: Long = System.currentTimeMillis()): String? {
            val top = getUrgentSignals(limit = 1, nowMs = nowMs).firstOrNull() ?: return null
            return when (top.kind) {
                UrgentEventKind.REPEAT_MISSED_CALL -> "${top.summary} · tap to check"
                UrgentEventKind.RESCHEDULE -> "Heads up: ${top.senderOrTitle} mentioned a schedule change"
                UrgentEventKind.BILL_DUE -> "Heads up: ${top.senderOrTitle} bill or renewal due"
                UrgentEventKind.SECURITY_ALERT -> "Security alert from ${top.senderOrTitle} · tap to inspect"
            }
        }

        fun getUnreadSummaries(limit: Int = 8, nowMs: Long = System.currentTimeMillis()): List<CapturedNotification> {
            synchronized(bufferLock) {
                pruneExpiredLocked(nowMs)
                return buffer.take(limit)
            }
        }

        fun findNotificationsFrom(query: String, limit: Int = 4, nowMs: Long = System.currentTimeMillis()): List<CapturedNotification> {
            val clean = query.trim().lowercase(Locale.ROOT)
            if (clean.length < 2) return emptyList()
            return getUnreadSummaries(MAX_ITEMS, nowMs).filter {
                it.senderOrTitle.lowercase(Locale.ROOT).contains(clean) ||
                    it.appLabel.lowercase(Locale.ROOT).contains(clean) ||
                    it.body.lowercase(Locale.ROOT).contains(clean)
            }.take(limit)
        }

        internal fun clearForTests() {
            synchronized(bufferLock) {
                buffer.clear()
                urgentSignals.clear()
                missedCallTimestampsBySender.clear()
            }
        }

        private fun pruneExpiredLocked(nowMs: Long) {
            buffer.removeAll { (nowMs - it.timestampMs) > TTL_MS }
            urgentSignals.removeAll { (nowMs - it.timestampMs) > TTL_MS }
            missedCallTimestampsBySender.entries.removeAll { (_, times) ->
                times.removeAll { (nowMs - it) > REPEAT_CALL_WINDOW_MS }
                times.isEmpty()
            }
        }

        private fun resolveFriendlyAppLabel(pkg: String): String = when (pkg) {
            "com.whatsapp", "com.whatsapp.w4b" -> "WhatsApp"
            "com.google.android.gm" -> "Gmail"
            "com.google.android.apps.messaging", "com.android.mms" -> "Messages"
            "com.Slack" -> "Slack"
            "com.microsoft.teams" -> "Teams"
            "org.telegram.messenger" -> "Telegram"
            "com.google.android.dialer", "com.android.incallui" -> "Phone"
            else -> "Notification"
        }
    }
}

package com.praxis.orbit.execution

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.praxis.orbit.ui.EphemeralPill
import java.util.Locale

enum class MessageChannel { WHATSAPP, SMS }

sealed class ParsedPhoneAction {
    data class Dial(val contactName: String?, val phoneNumber: String) : ParsedPhoneAction()
    data class Message(
        val channel: MessageChannel,
        val contactName: String?,
        val phoneNumber: String?,
        val body: String
    ) : ParsedPhoneAction()
    data class Navigate(val destination: String) : ParsedPhoneAction()
    data class PlayMedia(val mediaQuery: String) : ParsedPhoneAction()
    data class OpenApp(val appName: String) : ParsedPhoneAction()
    data class DeviceSetting(val query: String) : ParsedPhoneAction()
    data class ComposeEmail(val recipient: String, val subject: String, val body: String) : ParsedPhoneAction()
    data class ReverseLookupNumber(val digits: String) : ParsedPhoneAction()
}

data class PhoneDispatchOutcome(
    val spokenReply: String,
    val resolvedContact: ContactMatch? = null,
    val pill: EphemeralPill.DeviceAction? = null
)

/**
 * Shared Cross-App Phone Action Dispatcher (Phase 3):
 * Powers Dial, WhatsApp/SMS compose, Maps navigation, Media search playback,
 * Installed App launcher, Device Settings panels, and Email composition
 * uniformly across both Living Orb and Call Mode.
 */
object PhoneActionDispatcher {

    private val FUTURE_OR_SCHEDULE_GUARD = Regex(
        """\b(?:at|by|for)\s+\d|\b\d{1,2}(?::\d{2})?\s*(?:am|pm)\b|\bremind(?:er)?\b|\balarm\b|\btomorrow\b""",
        RegexOption.IGNORE_CASE
    )

    fun tryDispatch(
        context: Context,
        utterance: String,
        lastResolvedContact: ContactMatch? = null,
        launchImmediately: Boolean = true
    ): PhoneDispatchOutcome? {
        val contacts = InnerCircleContactCorrector.loadPhoneContactsCached(context)
        val parsed = parseAction(utterance, contacts, lastResolvedContact) ?: return null
        return executeParsed(context, parsed, contacts, lastResolvedContact, launchImmediately)
    }

    /**
     * Pure-Kotlin parser testable in JVM unit tests without Android Context.
     */
    fun parseAction(
        utterance: String,
        knownContacts: List<ContactMatch> = emptyList(),
        lastResolvedContact: ContactMatch? = null
    ): ParsedPhoneAction? {
        val trimmed = utterance.trim()
        if (trimmed.isBlank()) return null
        val lower = trimmed.lowercase(Locale.ROOT)

        // Never hijack timed reminders/alarms/meetings as instant actions
        if (FUTURE_OR_SCHEDULE_GUARD.containsMatchIn(lower)) return null

        // 0. Reverse phone-number lookup ("whose number is 90361 1595")
        val revDigits = Regex("""\+?\d[\d\s-]{5,14}""").find(trimmed)?.value?.replace(Regex("[^\\d]"), "")
        if (revDigits != null &&
            (lower.contains("whose number") || lower.contains("who is") || lower.contains("whom") || lower.contains("whose call"))
        ) {
            return ParsedPhoneAction.ReverseLookupNumber(revDigits)
        }

        // 1. WhatsApp / SMS Compose
        parseMessageAction(trimmed, lower, knownContacts, lastResolvedContact)?.let { return it }

        // 2. Navigation / Directions (supports natural phrasings like "show me the way to ...")
        val navMatch = Regex(
            """^(?:please\s+|can\s+you\s+|hey\s+)?(?:navigate|directions|take\s+me|route|drive|show\s+(?:me\s+)?(?:the\s+)?(?:way|route|directions?))\s+(?:to\s+)?(.+)$""",
            RegexOption.IGNORE_CASE
        ).find(trimmed)
        if (navMatch != null) {
            val dest = navMatch.groupValues[1].trim().trimEnd('.', '!', '?')
            if (dest.isNotBlank() && dest.lowercase(Locale.ROOT) !in setOf("home", "back")) {
                return ParsedPhoneAction.Navigate(dest)
            }
        }

        // 3. Media Playback
        val mediaMatch = Regex(
            """^(?:please\s+)?(?:play|listen\s+to|put\s+on)\s+(.+)$""",
            RegexOption.IGNORE_CASE
        ).find(trimmed)
        if (mediaMatch != null) {
            val query = mediaMatch.groupValues[1]
                .replace(Regex("""^(?:some|the)\s+""", RegexOption.IGNORE_CASE), "")
                .trim()
                .trimEnd('.', '!', '?')
            if (query.isNotBlank()) {
                return ParsedPhoneAction.PlayMedia(query)
            }
        }

        // 4. Device Settings Panels (Wi-Fi, Bluetooth, Brightness, Sound)
        val mentionsSettingKeyword = lower.contains("wi-fi") || lower.contains("wifi") ||
            lower.contains("bluetooth") || lower.contains("brightness") ||
            lower.contains("display settings") || lower.contains("sound settings") ||
            lower.contains("volume settings")
        val hasSettingVerb = lower.contains("open") || lower.contains("turn on") ||
            lower.contains("turn off") || lower.contains("enable") ||
            lower.contains("disable") || lower.contains("toggle") ||
            lower.contains("settings")
        if (mentionsSettingKeyword && hasSettingVerb) {
            return ParsedPhoneAction.DeviceSetting(trimmed)
        }

        // 5. Email Compose
        val emailMatch = Regex(
            """^(?:please\s+)?(?:send|write|compose)\s+(?:an?\s+)?email(?:\s+to\s+([^:]+?))?(?:\s+(?:about|subject|:)\s*(.+))?$""",
            RegexOption.IGNORE_CASE
        ).find(trimmed)
        if (emailMatch != null) {
            val rawRecipient = emailMatch.groupValues[1].trim()
            val subjectOrBody = emailMatch.groupValues[2].trim()
            return ParsedPhoneAction.ComposeEmail(
                recipient = rawRecipient,
                subject = subjectOrBody.take(60),
                body = subjectOrBody
            )
        }

        // 6. Open Installed App
        val openMatch = Regex(
            """^(?:please\s+)?(?:open|launch|start)\s+(?:the\s+)?(.+?)(?:\s+app)?$""",
            RegexOption.IGNORE_CASE
        ).find(trimmed)
        if (openMatch != null) {
            val appName = openMatch.groupValues[1].trim().trimEnd('.', '!', '?')
            val appLower = appName.lowercase(Locale.ROOT)
            val isMediaOrNoteTarget = appLower.startsWith("my ") ||
                appLower == "note" ||
                listOf("photo", "pic", "image", "video", "pdf", "document", "receipt", "file", "aadhaar", "ticket")
                    .any { appLower.contains(it) }
            if (appName.isNotBlank() && !isMediaOrNoteTarget) {
                return ParsedPhoneAction.OpenApp(appName)
            }
        }

        // 7. Immediate Dial (strictly requires an explicit dial/call/ring/connect verb — never bare "now")
        val normalizedDialLead = lower.replace(
            Regex("""^(?:so|okay|ok|and|well|please|can\s+you|could\s+you)\s+""", RegexOption.IGNORE_CASE),
            ""
        ).trim()
        val hasDialVerb = Regex("""\b(?:call|dial|ring|connect\s+me)\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower)
        val wantsDial = (hasDialVerb && lower.contains(" now")) ||
            normalizedDialLead.startsWith("dial ") ||
            normalizedDialLead.startsWith("call ") ||
            normalizedDialLead.startsWith("connect me to ") ||
            lower.contains("connect me to ") ||
            lower.contains("can you call") ||
            lower.contains("could you call") ||
            lower.contains("please call") ||
            lower.contains("him to call") ||
            lower.contains("call him") ||
            lower.contains("call her")
        if (wantsDial) {
            val resolved = resolveContactFromText(trimmed, knownContacts, lastResolvedContact)
            val rawDigits = Regex("""\+?\d[\d\s-]{6,14}""").find(trimmed)?.value?.replace(Regex("[^+\\d]"), "")
            return when {
                resolved != null && resolved.phoneNumber.isNotBlank() ->
                    ParsedPhoneAction.Dial(resolved.displayName, resolved.phoneNumber)
                !rawDigits.isNullOrBlank() ->
                    ParsedPhoneAction.Dial(null, rawDigits)
                resolved != null ->
                    ParsedPhoneAction.Dial(resolved.displayName, "")
                else -> null
            }
        }

        return null
    }

    private fun parseMessageAction(
        trimmed: String,
        lower: String,
        knownContacts: List<ContactMatch>,
        lastResolvedContact: ContactMatch?
    ): ParsedPhoneAction.Message? {
        val channel = when {
            lower.contains("whatsapp") || lower.contains("whats app") -> MessageChannel.WHATSAPP
            lower.startsWith("text ") || lower.startsWith("sms ") ||
                lower.startsWith("message ") || lower.startsWith("send a text") ||
                lower.startsWith("send sms") || lower.startsWith("send a message") ||
                lower.startsWith("send message") -> MessageChannel.SMS
            else -> return null
        }

        val stripped = trimmed
            .replace(Regex("""^(?:please\s+)?(?:send\s+(?:a\s+|an\s+)?)?(?:whatsapp|whats\s*app|sms|text|message)(?:\s+message)?(?:\s+to)?\s*""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (stripped.isBlank()) return null

        // First try pronoun ("him/her/them ...")
        val firstWord = stripped.substringBefore(' ').lowercase(Locale.ROOT)
        if (firstWord in setOf("him", "her", "them") && lastResolvedContact != null) {
            val body = stripped.substringAfter(' ', "")
                .replace(Regex("""^(?:that|saying|:)\s*""", RegexOption.IGNORE_CASE), "")
                .trim()
            return ParsedPhoneAction.Message(channel, lastResolvedContact.displayName, lastResolvedContact.phoneNumber, body)
        }

        // Split on explicit separator ("that ", "saying ", ":") if present
        val sepMatch = Regex("""^(.+?)\s+(?:that|saying)\s+(.+)$|^([^:]+):\s*(.+)$""", RegexOption.IGNORE_CASE)
            .find(stripped)
        if (sepMatch != null) {
            val rawRecipient = (sepMatch.groupValues[1].ifBlank { sepMatch.groupValues[3] }).trim()
            val body = (sepMatch.groupValues[2].ifBlank { sepMatch.groupValues[4] }).trim()
            val contact = resolveBestContactMatch(rawRecipient, knownContacts)
            return ParsedPhoneAction.Message(channel, contact?.displayName ?: rawRecipient, contact?.phoneNumber, body)
        }

        // Match multi-word contact first ONLY for multi-word contacts (e.g. "Hitesh Mech"), else 1-word contact
        val tokens = stripped.split(Regex("\\s+"))
        if (tokens.size >= 2) {
            val twoWords = tokens.take(2).joinToString(" ")
            val multiWordMatch = resolveBestContactMatch(twoWords, knownContacts.filter { it.displayName.contains(' ') })
            if (multiWordMatch != null) {
                return ParsedPhoneAction.Message(channel, multiWordMatch.displayName, multiWordMatch.phoneNumber, tokens.drop(2).joinToString(" ").trim())
            }
        }
        if (tokens.isNotEmpty()) {
            val singleMatch = resolveBestContactMatch(tokens[0], knownContacts)
            if (singleMatch != null) {
                return ParsedPhoneAction.Message(channel, singleMatch.displayName, singleMatch.phoneNumber, tokens.drop(1).joinToString(" ").trim())
            }
        }

        val fallbackName = tokens.firstOrNull().orEmpty()
        val body = tokens.drop(1).joinToString(" ").trim()
        return ParsedPhoneAction.Message(channel, fallbackName.ifBlank { null }, null, body)
    }

    private fun resolveContactFromText(
        text: String,
        knownContacts: List<ContactMatch>,
        lastResolvedContact: ContactMatch?
    ): ContactMatch? {
        val lower = text.lowercase(Locale.ROOT)
        val explicitTokens = text.split(Regex("\\s+"))
            .map { it.trim('.', ',', '?', '!', '"', '\'', ':', ';') }
            .filter { it.length >= 3 }
        for (tok in explicitTokens) {
            if (tok.lowercase(Locale.ROOT) in setOf(
                    "so", "okay", "and", "connect", "call", "dial", "now", "can", "could", "you", "please",
                    "him", "her", "them", "friend", "friends", "my", "to", "on", "online", "for", "the",
                    "right", "with", "going", "meeting", "plans", "dinner", "check", "free", "time",
                    "have", "peacefully", "such", "from", "contact", "list"
                )
            ) continue
            resolveBestContactMatch(tok, knownContacts)?.let { return it }
        }
        if (lower.contains("him") || lower.contains("her") || lower.contains("them") || lower.contains("friend")) {
            return lastResolvedContact
        }
        return null
    }

    internal fun resolveBestContactMatch(query: String, contacts: List<ContactMatch>): ContactMatch? {
        val clean = query.trim()
        if (clean.length < 3 || contacts.isEmpty()) return null
        var best: ContactMatch? = null
        var bestScore = 0.0
        for (c in contacts) {
            val cleanName = NativeContactsReader.cleanReadableName(c.displayName).ifBlank { c.displayName }
            val nameTokens = cleanName.split(Regex("""\s+""")).filter { it.isNotBlank() }
            if (c.displayName.equals(clean, ignoreCase = true) ||
                cleanName.equals(clean, ignoreCase = true) ||
                nameTokens.any { it.equals(clean, ignoreCase = true) || (clean.length >= 4 && it.startsWith(clean, ignoreCase = true)) }
            ) {
                return c
            }
            if (clean.length >= 4) {
                val score = NativeContactsReader.contactSimilarityScore(clean, c.displayName)
                if (score > bestScore) {
                    bestScore = score
                    best = c
                }
            }
        }
        return if (bestScore >= 0.68) best else null
    }

    internal fun executeParsed(
        context: Context,
        parsed: ParsedPhoneAction,
        knownContacts: List<ContactMatch>,
        lastResolvedContact: ContactMatch?,
        launchImmediately: Boolean
    ): PhoneDispatchOutcome {
        return when (parsed) {
            is ParsedPhoneAction.Dial -> {
                if (parsed.phoneNumber.isBlank()) {
                    PhoneDispatchOutcome("I found ${parsed.contactName ?: "them"}, though no phone number is saved.")
                } else {
                    val res = if (launchImmediately) {
                        ExternalAppHandoff.openDialer(context, parsed.phoneNumber)
                    } else {
                        ActionExecutionResult.Launched("Ready to dial ${parsed.contactName ?: parsed.phoneNumber}")
                    }
                    val contactObj = parsed.contactName?.let { ContactMatch(it, parsed.phoneNumber) }
                    val reply = when (res) {
                        is ActionExecutionResult.Launched -> "Opening your dialer for ${parsed.contactName ?: parsed.phoneNumber} right now."
                        is ActionExecutionResult.Unavailable -> res.reason
                    }
                    PhoneDispatchOutcome(
                        spokenReply = reply,
                        resolvedContact = contactObj,
                        pill = EphemeralPill.DeviceAction(
                            id = "act-dial-${System.currentTimeMillis()}",
                            badge = "📞 CALL",
                            title = parsed.contactName ?: parsed.phoneNumber,
                            subtitle = parsed.phoneNumber,
                            actionLabel = "Dial",
                            confirmed = launchImmediately && res is ActionExecutionResult.Launched
                        )
                    )
                }
            }

            is ParsedPhoneAction.Message -> {
                val res = if (launchImmediately) {
                    launchMessageIntent(context, parsed)
                } else {
                    ActionExecutionResult.Launched("Message draft ready")
                }
                val contactObj = if (!parsed.contactName.isNullOrBlank() && !parsed.phoneNumber.isNullOrBlank()) {
                    ContactMatch(parsed.contactName, parsed.phoneNumber)
                } else null
                val chanLabel = if (parsed.channel == MessageChannel.WHATSAPP) "WhatsApp" else "SMS"
                val recipientLabel = parsed.contactName ?: "your contact"
                val reply = when (res) {
                    is ActionExecutionResult.Launched ->
                        "Opened $chanLabel for $recipientLabel${if (parsed.body.isNotBlank()) " with \"${parsed.body}\"" else ""}."
                    is ActionExecutionResult.Unavailable -> res.reason
                }
                PhoneDispatchOutcome(
                    spokenReply = reply,
                    resolvedContact = contactObj ?: lastResolvedContact,
                    pill = EphemeralPill.DeviceAction(
                        id = "act-msg-${System.currentTimeMillis()}",
                        badge = if (parsed.channel == MessageChannel.WHATSAPP) "💬 WHATSAPP" else "💬 SMS",
                        title = recipientLabel,
                        subtitle = parsed.body.ifBlank { "Tap to compose message" },
                        actionLabel = "Send",
                        confirmed = launchImmediately && res is ActionExecutionResult.Launched
                    )
                )
            }

            is ParsedPhoneAction.Navigate -> {
                val res = if (launchImmediately) {
                    ExternalAppHandoff.openNavigation(context, parsed.destination)
                } else ActionExecutionResult.Launched("Ready to navigate")
                val reply = when (res) {
                    is ActionExecutionResult.Launched -> "Opening Maps directions to ${parsed.destination}."
                    is ActionExecutionResult.Unavailable -> res.reason
                }
                PhoneDispatchOutcome(
                    spokenReply = reply,
                    pill = EphemeralPill.DeviceAction(
                        id = "act-nav-${System.currentTimeMillis()}",
                        badge = "🗺 MAPS",
                        title = parsed.destination,
                        subtitle = "Turn-by-turn directions",
                        actionLabel = "Go",
                        confirmed = launchImmediately && res is ActionExecutionResult.Launched
                    )
                )
            }

            is ParsedPhoneAction.PlayMedia -> {
                val res = if (launchImmediately) {
                    ExternalAppHandoff.openMediaSearch(context, parsed.mediaQuery)
                } else ActionExecutionResult.Launched("Ready to play")
                val reply = when (res) {
                    is ActionExecutionResult.Launched -> "Playing ${parsed.mediaQuery} on your music player."
                    is ActionExecutionResult.Unavailable -> res.reason
                }
                PhoneDispatchOutcome(
                    spokenReply = reply,
                    pill = EphemeralPill.DeviceAction(
                        id = "act-media-${System.currentTimeMillis()}",
                        badge = "🎵 MEDIA",
                        title = parsed.mediaQuery,
                        subtitle = "Music & audio playback",
                        actionLabel = "Play",
                        confirmed = launchImmediately && res is ActionExecutionResult.Launched
                    )
                )
            }

            is ParsedPhoneAction.DeviceSetting -> {
                val res = if (launchImmediately) {
                    ExternalAppHandoff.openDeviceSetting(context, parsed.query)
                } else ActionExecutionResult.Launched("Opened settings panel")
                val reply = when (res) {
                    is ActionExecutionResult.Launched -> res.message
                    is ActionExecutionResult.Unavailable -> res.reason
                }
                PhoneDispatchOutcome(
                    spokenReply = reply,
                    pill = EphemeralPill.DeviceAction(
                        id = "act-set-${System.currentTimeMillis()}",
                        badge = "⚡ SETTINGS",
                        title = parsed.query.take(36),
                        subtitle = "Quick device control",
                        actionLabel = "Open",
                        confirmed = launchImmediately && res is ActionExecutionResult.Launched
                    )
                )
            }

            is ParsedPhoneAction.OpenApp -> {
                val res = if (launchImmediately) {
                    ExternalAppHandoff.launchInstalledAppByName(context, parsed.appName)
                } else ActionExecutionResult.Launched("Ready to open ${parsed.appName}")
                val reply = when (res) {
                    is ActionExecutionResult.Launched -> res.message
                    is ActionExecutionResult.Unavailable -> res.reason
                }
                PhoneDispatchOutcome(
                    spokenReply = reply,
                    pill = if (res is ActionExecutionResult.Launched) {
                        EphemeralPill.DeviceAction(
                            id = "act-app-${System.currentTimeMillis()}",
                            badge = "📱 APP",
                            title = parsed.appName,
                            subtitle = "Launched on device",
                            actionLabel = "Open",
                            confirmed = launchImmediately
                        )
                    } else null
                )
            }

            is ParsedPhoneAction.ComposeEmail -> {
                val contact = resolveBestContactMatch(parsed.recipient, knownContacts)
                val res = if (launchImmediately) {
                    ExternalAppHandoff.openEmailComposer(context, parsed.recipient, parsed.subject, parsed.body)
                } else ActionExecutionResult.Launched("Email draft ready")
                val reply = when (res) {
                    is ActionExecutionResult.Launched -> "Opened your email composer."
                    is ActionExecutionResult.Unavailable -> res.reason
                }
                PhoneDispatchOutcome(
                    spokenReply = reply,
                    resolvedContact = contact,
                    pill = EphemeralPill.DeviceAction(
                        id = "act-email-${System.currentTimeMillis()}",
                        badge = "✉ EMAIL",
                        title = parsed.recipient.ifBlank { "New Email" },
                        subtitle = parsed.subject.ifBlank { "Compose draft" },
                        actionLabel = "Open",
                        confirmed = launchImmediately && res is ActionExecutionResult.Launched
                    )
                )
            }

            is ParsedPhoneAction.ReverseLookupNumber -> {
                val found = NativeContactsReader.findByPhoneNumber(context, parsed.digits)
                val reply = if (found != null) {
                    "That number belongs to ${found.displayName} (${found.phoneNumber})."
                } else {
                    "I couldn't find ${parsed.digits} saved under any contact name in your phonebook."
                }
                PhoneDispatchOutcome(
                    spokenReply = reply,
                    resolvedContact = found,
                    pill = found?.let {
                        EphemeralPill.DeviceAction(
                            id = "act-rev-${System.currentTimeMillis()}",
                            badge = "👤 CONTACT",
                            title = it.displayName,
                            subtitle = it.phoneNumber,
                            actionLabel = "Dial",
                            confirmed = true
                        )
                    }
                )
            }
        }
    }

    private fun launchMessageIntent(context: Context, action: ParsedPhoneAction.Message): ActionExecutionResult {
        if (action.channel == MessageChannel.WHATSAPP) {
            val digits = action.phoneNumber.orEmpty().replace(Regex("[^\\d]"), "")
            if (digits.length >= 10) {
                val waNumber = if (digits.length == 10) "91$digits" else digits
                val waUri = Uri.parse("https://api.whatsapp.com/send?phone=$waNumber&text=${Uri.encode(action.body)}")
                val waIntent = Intent(Intent.ACTION_VIEW, waUri).apply {
                    setPackage("com.whatsapp")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (runCatching { context.startActivity(waIntent) }.isSuccess) {
                    return ActionExecutionResult.Launched("Opened WhatsApp chat.")
                }
            }
            val sendWa = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, action.body)
                setPackage("com.whatsapp")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { context.startActivity(sendWa) }.isSuccess) {
                return ActionExecutionResult.Launched("Opened WhatsApp.")
            }
        }

        val smsUri = Uri.parse("smsto:${Uri.encode(action.phoneNumber.orEmpty())}")
        val smsIntent = Intent(Intent.ACTION_SENDTO, smsUri).apply {
            if (action.body.isNotBlank()) putExtra("sms_body", action.body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(smsIntent)
            ActionExecutionResult.Launched("Opened SMS messages.")
        }.getOrElse {
            ActionExecutionResult.Unavailable("No messaging app could handle this request.")
        }
    }
}

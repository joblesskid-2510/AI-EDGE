package com.example.engine

import java.util.Calendar
import java.util.Locale

interface IntentInterpreter {
    fun interpret(input: String, context: ConversationContext): InterpretedPlan
}

/**
 * Adaptive, typo-tolerant, context-aware on-device natural language interpreter.
 * Resolves varied phrasings, casual language, spelling mistakes, follow-up references
 * ("him", "there", "the second one"), and multi-step requests into deterministic AssistantActions.
 */
class IntelligentLocalInterpreter : IntentInterpreter {

    override fun interpret(input: String, context: ConversationContext): InterpretedPlan {
        val raw = input.trim()
        if (raw.isBlank()) {
            return InterpretedPlan(raw, listOf(AssistantAction.Unrecognized("")), "Waiting…")
        }

        val normalized = normalizeCasualInput(raw)
        val lower = normalized.lowercase(Locale.US)

        // 1. Check cancellation / confirmation of pending state first
        if (context.pendingConfirmation != null) {
            if (isAffirmative(lower)) {
                return InterpretedPlan(raw, listOf(AssistantAction.ConfirmPending), "Proceeding…")
            }
            if (isNegative(lower)) {
                return InterpretedPlan(raw, listOf(AssistantAction.CancelPending), "Canceling…")
            }
        }

        // 2. Check pending clarification (contact disambiguation or missing slot)
        context.pendingClarification?.let { clarification ->
            if (isNegative(lower)) {
                return InterpretedPlan(raw, listOf(AssistantAction.CancelPending), "Canceling…")
            }
            resolveClarificationReply(raw, normalized, clarification)?.let { resolved ->
                return InterpretedPlan(raw, listOf(resolved), statusHintFor(resolved))
            }
        }

        // 3. Resolve contextual follow-up references before general parsing
        resolveContextualFollowUp(normalized, context)?.let { followUp ->
            return InterpretedPlan(raw, listOf(followUp), statusHintFor(followUp))
        }

        // 4. Unified compound intents (so "Open Maps and drive me to Mumbai" stays one crisp action)
        parseUnifiedCompoundIntent(normalized, context)?.let { unified ->
            return InterpretedPlan(raw, listOf(unified), statusHintFor(unified))
        }

        // 5. Split genuine multi-step commands (e.g., "Set an alarm for 7 AM and turn on Bluetooth")
        val clauses = splitIndependentClauses(normalized)
        val actions = clauses.map { clause -> parseSingleIntent(clause, context) }
        val hint = actions.firstOrNull()?.let { statusHintFor(it) } ?: "Understanding…"
        return InterpretedPlan(raw, actions, hint)
    }

    private fun resolveClarificationReply(
        raw: String,
        normalized: String,
        clarification: PendingClarification
    ): AssistantAction? {
        val lower = normalized.lowercase(Locale.US)
        return when (clarification) {
            is PendingClarification.ChooseContact -> {
                val ordinal = extractOrdinalIndex(lower)
                val picked = when {
                    ordinal != null && ordinal in clarification.candidates.indices -> clarification.candidates[ordinal]
                    else -> clarification.candidates.firstOrNull { candidate ->
                        val cLower = candidate.name.lowercase(Locale.US)
                        cLower.contains(lower) || lower.contains(cLower) ||
                            cLower.split(" ").any { it.length >= 3 && lower.contains(it) }
                    }
                } ?: return null

                when (val act = clarification.action) {
                    is AssistantAction.SendWhatsApp -> act.copy(recipientQuery = picked.name, resolvedContact = picked)
                    is AssistantAction.SendSms -> act.copy(recipientQuery = picked.name, resolvedContact = picked)
                    is AssistantAction.CallContact -> act.copy(recipientQuery = picked.name, resolvedContact = picked)
                    else -> null
                }
            }

            is PendingClarification.ProvideMissingSlot -> {
                when (clarification.slotKey) {
                    "message" -> {
                        // Strip lead-in like "tell him ...", "say ..."
                        val cleanedMsg = raw.trim()
                            .replace(Regex("""(?i)^(?:tell|say\s+to|message|text)\s+(?:him|her|them)\s+(?:that\s+)?"""), "")
                            .replace(Regex("""(?i)^(?:say|saying)\s+(?:that\s+)?"""), "")
                            .trim()
                        if (cleanedMsg.isBlank()) return null
                        when (val act = clarification.action) {
                            is AssistantAction.SendWhatsApp -> act.copy(message = cleanedMsg)
                            is AssistantAction.SendSms -> act.copy(message = cleanedMsg)
                            else -> null
                        }
                    }

                    "recipient" -> {
                        val cleanedName = raw.trim()
                            .replace(Regex("""(?i)^(?:call|message|text|to)\s+"""), "")
                            .trim()
                        if (cleanedName.isBlank()) return null
                        when (val act = clarification.action) {
                            is AssistantAction.SendWhatsApp -> act.copy(recipientQuery = cleanedName)
                            is AssistantAction.SendSms -> act.copy(recipientQuery = cleanedName)
                            is AssistantAction.CallContact -> act.copy(recipientQuery = cleanedName)
                            else -> null
                        }
                    }

                    "alarm_time" -> {
                        val parsedTime = parseClockTime(normalized) ?: return null
                        val act = clarification.action as? AssistantAction.SetAlarm ?: return null
                        act.copy(hour24 = parsedTime.first, minute = parsedTime.second)
                    }

                    "destination" -> {
                        val dest = raw.trim().replace(Regex("""(?i)^(?:to|for)\s+"""), "").trim()
                        if (dest.isBlank()) return null
                        AssistantAction.NavigateTo(dest)
                    }

                    else -> null
                }
            }
        }
    }

    private fun resolveContextualFollowUp(
        text: String,
        context: ConversationContext
    ): AssistantAction? {
        val lower = text.lowercase(Locale.US)

        // Follow-up ordinal navigation: "Navigate to the second one", "Take me to #2", "Go to the first one"
        val ordinal = extractOrdinalIndex(lower)
        val asksNavigation = containsNavigationVerb(lower) || lower.startsWith("go to ") || lower.startsWith("open ")
        if (ordinal != null && asksNavigation && context.lastNearbyResults.isNotEmpty()) {
            val candidate = context.lastNearbyResults.getOrNull(ordinal)
            if (candidate != null) {
                return AssistantAction.NavigateTo(destination = candidate.query)
            }
        }

        // "Navigate there" / "Take me there" / "Drive there" / "Go to that place"
        if ((lower.contains(" there") || lower.endsWith("there") || lower.contains("that place")) &&
            containsNavigationVerb(lower)
        ) {
            val target = context.lastDestination
                ?: context.lastNearbyResults.firstOrNull()?.query
                ?: context.lastNearbyQuery
            if (!target.isNullOrBlank()) {
                return AssistantAction.NavigateTo(destination = target)
            }
        }

        // Follow-up pronoun messaging: "Tell him I'll reach in 10 minutes", "Send her hi on WhatsApp", "Call him"
        val hasPronoun = Regex("""(?i)\b(him|her|them)\b""").containsMatchIn(lower)
        if (hasPronoun && context.lastContact != null) {
            val contact = context.lastContact
            if (Regex("""(?i)\b(call|phone|ring|dial)\b""").containsMatchIn(lower)) {
                return AssistantAction.CallContact(recipientQuery = contact.name, resolvedContact = contact)
            }
            val msgMatch = Regex(
                """(?i)(?:tell|message|text|whatsapp|send|reply\s+to)\s+(?:him|her|them)(?:\s+on\s+whatsapp|\s+via\s+sms)?\s*(?:that\s+|saying\s+)?(.+)?"""
            ).find(text)
            if (msgMatch != null) {
                val msg = msgMatch.groupValues[1].trim().ifBlank { null }
                val preferSms = lower.contains("sms") || lower.contains("text message") ||
                    (context.lastAction is AssistantAction.SendSms && !lower.contains("whatsapp"))
                return if (preferSms) {
                    AssistantAction.SendSms(contact.name, msg, contact)
                } else {
                    AssistantAction.SendWhatsApp(contact.name, msg, contact)
                }
            }
        }

        return null
    }

    private fun parseUnifiedCompoundIntent(
        text: String,
        context: ConversationContext
    ): AssistantAction? {
        val lower = text.lowercase(Locale.US)

        // "Open Maps and drive me to Mumbai" / "Open Google Maps and show me the route to Mumbai"
        val mapsCompound = Regex(
            """(?i)^(?:open|launch|use)\s+(?:google\s+)?maps?\s+(?:and\s+)?(?:drive|take|navigate|route|directions?|show(?:\s+me)?\s+(?:the\s+)?(?:route|directions?|way))\s*(?:me\s+)?(?:to\s+)?(.+)$"""
        ).find(text)
        if (mapsCompound != null) {
            val target = cleanTrailingPunctuation(mapsCompound.groupValues[1])
            return mapDestinationOrNearby(target)
        }

        // "Open WhatsApp and send my friend a message saying hi" / "Open WhatsApp and message Rahul hi"
        if (hasFuzzyToken(lower, listOf("whatsapp", "watsapp", "wattsapp", "whatsap"))) {
            parseWhatsAppIntent(text, context)?.let { return it }
        }

        // "Open YouTube and play my favourite music" / "Open YouTube and search for ..."
        if (hasFuzzyToken(lower, listOf("youtube", "youtbe", "utube"))) {
            parseYouTubeIntent(text)?.let { return it }
        }

        // "Open Chrome and search for the latest AI news"
        if (hasFuzzyToken(lower, listOf("chrome", "browser", "google")) &&
            (lower.contains("search") || lower.contains("look up") || lower.contains("open ") || lower.contains(".com") || lower.contains(".org"))
        ) {
            parseChromeIntent(text)?.let { return it }
        }

        // "Open settings and turn on dark mode" / "Open settings and enable bluetooth"
        if (hasFuzzyToken(lower, listOf("settings", "setings", "setting")) &&
            (lower.contains("dark") || lower.contains("bluetooth") || lower.contains("wifi") || lower.contains("wi-fi") || lower.contains("display") || lower.contains("sound"))
        ) {
            parseDeviceSettingIntent(text)?.let { return it }
        }

        return null
    }

    private fun splitIndependentClauses(text: String): List<String> {
        val lower = text.lowercase(Locale.US)
        // Never split reminder/message/calendar/search payloads that legitimately contain "and"
        if (lower.startsWith("remind") || lower.contains("saying ") || lower.contains("search for ") ||
            lower.startsWith("schedule ") || lower.startsWith("add event")
        ) {
            return listOf(text)
        }
        val parts = text.split(Regex("""(?i)\s+(?:and\s+then|then)\s+|\s*;\s*"""))
            .flatMap { segment ->
                segment.split(
                    Regex(
                        """(?i)\s+and\s+(?=(?:set|turn|enable|disable|switch|open|launch|call|dial|remind|start|find|navigate|drive|take|play|mute|raise|lower)\b)"""
                    )
                )
            }
            .map { it.trim() }
            .filter { it.isNotBlank() }
        return parts.ifEmpty { listOf(text) }
    }

    private fun parseSingleIntent(clause: String, context: ConversationContext): AssistantAction {
        val text = cleanTrailingPunctuation(clause)
        val lower = text.lowercase(Locale.US)

        // 1. WhatsApp
        if (hasFuzzyToken(lower, listOf("whatsapp", "watsapp", "wattsapp", "whatsap"))) {
            parseWhatsAppIntent(text, context)?.let { return it }
        }

        // 2. YouTube
        if (hasFuzzyToken(lower, listOf("youtube", "youtbe", "utube"))) {
            parseYouTubeIntent(text)?.let { return it }
        }

        // 3. Chrome / Web Search
        parseChromeIntent(text)?.let { return it }

        // 4. Alarms & Timers
        parseAlarmOrTimerIntent(text)?.let { return it }

        // 5. Reminders
        parseReminderIntent(text)?.let { return it }

        // 6. Calendar Events
        parseCalendarIntent(text)?.let { return it }

        // 7. Device settings (Bluetooth, Wi-Fi, Dark Mode, Settings)
        parseDeviceSettingIntent(text)?.let { return it }

        // 8. Flashlight & Volume
        parseHardwareControlIntent(text)?.let { return it }

        // 9. Camera
        if (Regex("""(?i)\b(camera|take\s+a\s+photo|take\s+a\s+picture|record\s+a?\s*video|selfie)\b""").containsMatchIn(lower)) {
            return AssistantAction.OpenCamera(videoMode = lower.contains("video"))
        }

        // 10. Notifications
        if (hasFuzzyToken(lower, listOf("notification", "notifications", "unread"))) {
            return AssistantAction.CheckNotifications()
        }

        // 11. Nearby Places ("Find the nearest petrol pump", "Find a good restaurant nearby", "Navigate me to the nearest hospital")
        parseNearbyIntent(text)?.let { return it }

        // 12. Navigation ("Take me to Mumbai", "I want to go to Mumbai", "Drive me to Mumbai", "Navigate to Mumbai")
        parseNavigationIntent(text)?.let { return it }

        // 13. Phone Calls ("Call my mother", "Phone Rahul", "Call")
        parseCallIntent(text)?.let { return it }

        // 14. General Messaging ("Message Rahul", "Send a message to Rahul saying ...", "Text Mom ...")
        parseGeneralMessageIntent(text)?.let { return it }

        // 15. Play music shortcut -> YouTube
        val playRegex = Regex("""(?i)^play\s+(.+)$""").find(text)
        if (playRegex != null) {
            return AssistantAction.OpenYouTube(query = playRegex.groupValues[1].trim(), preferPlay = true)
        }

        // 16. Generic Open App ("Open Instagram", "Launch Spotify")
        val openAppRegex = Regex("""(?i)^(?:open|launch|start)\s+(.+)$""").find(text)
        if (openAppRegex != null) {
            val target = openAppRegex.groupValues[1].trim()
            if (target.equals("maps", true) || target.equals("google maps", true)) {
                return AssistantAction.OpenApp("Google Maps")
            }
            return AssistantAction.OpenApp(target)
        }

        return AssistantAction.Unrecognized(text)
    }

    private fun parseWhatsAppIntent(text: String, context: ConversationContext): AssistantAction? {
        val lower = text.lowercase(Locale.US)
        val working = text.replace(
            Regex("""(?i)^(?:open|launch|use)\s+(?:whatsapp|watsapp|wattsapp|whatsap)\s*(?:and\s+)?"""),
            ""
        ).trim()

        if (working.isBlank()) {
            return AssistantAction.OpenApp("WhatsApp")
        }

        // Pattern A: "send (a) (whatsapp) message to <recipient> saying <msg>"
        val sendToSaying = Regex(
            """(?i)(?:send|write)\s+(?:a\s+)?(?:(?:whatsapp|watsapp|wattsapp|whatsap)\s+)?(?:message|msg|text)\s+to\s+(.+?)\s+(?:saying|that|with\s+message|text)\s+(.+)$"""
        ).find(working)
        if (sendToSaying != null) {
            return AssistantAction.SendWhatsApp(
                recipientQuery = cleanRecipient(sendToSaying.groupValues[1]),
                message = cleanMessageBody(sendToSaying.groupValues[2])
            )
        }

        // Pattern B1: "send <recipient> (a) message saying <msg>"
        val sendRecipientMsgSaying = Regex(
            """(?i)(?:send|text|message|whatsapp|watsapp|wattsapp|whatsap)\s+(.+?)\s+(?:a\s+)?(?:message|msg|text)\s+(?:saying|that)\s+(.+)$"""
        ).find(working)
        if (sendRecipientMsgSaying != null) {
            return AssistantAction.SendWhatsApp(
                recipientQuery = cleanRecipient(sendRecipientMsgSaying.groupValues[1]),
                message = cleanMessageBody(sendRecipientMsgSaying.groupValues[2])
            )
        }

        // Pattern B2: "whatsapp <recipient> saying <msg>"
        val directSaying = Regex(
            """(?i)(?:send|text|message|whatsapp|watsapp|wattsapp|whatsap)\s+(.+?)\s+(?:saying|that)\s+(.+)$"""
        ).find(working)
        if (directSaying != null) {
            return AssistantAction.SendWhatsApp(
                recipientQuery = cleanRecipient(directSaying.groupValues[1]),
                message = cleanMessageBody(directSaying.groupValues[2])
            )
        }

        // Pattern C: "WhatsApp <recipient>" or "Message <recipient> on WhatsApp"
        val waToOnly = Regex(
            """(?i)^(?:whatsapp|watsapp|wattsapp|whatsap)\s+(?:to\s+)?([a-zA-Z0-9\s.+_-]{2,30})$"""
        ).find(working)
        if (waToOnly != null) {
            val target = cleanRecipient(waToOnly.groupValues[1])
            return AssistantAction.SendWhatsApp(recipientQuery = target, message = null)
        }

        val msgOnWa = Regex(
            """(?i)(?:send\s+(?:a\s+)?(?:whatsapp\s+)?message\s+to|message|text)\s+(.+?)(?:\s+on\s+(?:whatsapp|watsapp|wattsapp|whatsap))?$"""
        ).find(working)
        if (msgOnWa != null) {
            val recipient = cleanRecipient(msgOnWa.groupValues[1])
            return AssistantAction.SendWhatsApp(recipientQuery = recipient, message = null)
        }

        // Bare "Send a WhatsApp message" (missing both recipient and message)
        if (lower.contains("send") || lower.contains("message") || lower.contains("text")) {
            return AssistantAction.SendWhatsApp(
                recipientQuery = context.lastContact?.name,
                message = null,
                resolvedContact = context.lastContact
            )
        }

        // Bare "Open WhatsApp"
        return AssistantAction.OpenApp("WhatsApp")
    }

    private fun parseGeneralMessageIntent(text: String): AssistantAction? {
        // "Message Rahul saying I'll be late" / "Text Mom I reached home" / "Message Rahul"
        val sayingRegex = Regex(
            """(?i)^(?:send\s+(?:a\s+)?(?:sms|text|message)\s+to|message|text|sms)\s+(.+?)\s+(?:saying|that)\s+(.+)$"""
        ).find(text)
        if (sayingRegex != null) {
            val preferSms = text.lowercase(Locale.US).contains("sms")
            val recipient = cleanRecipient(sayingRegex.groupValues[1])
            val body = cleanMessageBody(sayingRegex.groupValues[2])
            return if (preferSms) {
                AssistantAction.SendSms(recipient, body)
            } else {
                AssistantAction.SendWhatsApp(recipient, body)
            }
        }

        val toOnly = Regex(
            """(?i)^(?:send\s+(?:a\s+)?(?:sms|text|message)\s+to|message|text|sms)\s+(.+)$"""
        ).find(text)
        if (toOnly != null) {
            val preferSms = text.lowercase(Locale.US).contains("sms")
            val recipient = cleanRecipient(toOnly.groupValues[1])
            return if (preferSms) {
                AssistantAction.SendSms(recipient, null)
            } else {
                AssistantAction.SendWhatsApp(recipient, null)
            }
        }

        if (Regex("""(?i)^(?:send\s+(?:a\s+)?(?:message|sms|text)|message|text)$""").matches(text)) {
            return AssistantAction.SendWhatsApp(null, null)
        }
        return null
    }

    private fun parseCallIntent(text: String): AssistantAction? {
        val callMatch = Regex("""(?i)^(?:call|phone|dial|ring)(?:\s+(.+))?$""").find(text) ?: return null
        val target = callMatch.groupValues[1].trim().ifBlank { null }
        return AssistantAction.CallContact(recipientQuery = target?.let { cleanRecipient(it) })
    }

    private fun parseNavigationIntent(text: String): AssistantAction? {
        val patterns = listOf(
            Regex("""(?i)^(?:take|drive|navigate|route|guide)\s+(?:me\s+)?(?:to\s+)(.+)$"""),
            Regex("""(?i)^(?:i\s+want\s+to\s+go|i\s+wanna\s+go|let'?s\s+go|go)\s+to\s+(.+)$"""),
            Regex("""(?i)^(?:show\s+(?:me\s+)?(?:the\s+)?(?:route|directions?|way)|directions?|route)\s+(?:to\s+|for\s+)?(.+)$"""),
            Regex("""(?i)^(?:navigat\w*|driv\w*)\s+(?:me\s+)?to\s+(.+)$""")
        )
        for (regex in patterns) {
            val m = regex.find(text)
            if (m != null) {
                val dest = cleanTrailingPunctuation(m.groupValues[1])
                if (dest.isNotBlank()) {
                    return mapDestinationOrNearby(dest)
                }
            }
        }
        return null
    }

    private fun mapDestinationOrNearby(destination: String): AssistantAction {
        val lower = destination.lowercase(Locale.US)
        val nearbyMatch = Regex("""(?i)^(?:the\s+)?(?:nearest|closest|nearby)\s+(.+)$""").find(destination)
        if (nearbyMatch != null) {
            return AssistantAction.FindNearby(
                placeQuery = normalizePlaceName(nearbyMatch.groupValues[1]),
                autoNavigateNearest = true
            )
        }
        if (lower.endsWith(" nearby") || lower.endsWith(" near me")) {
            val place = destination.replace(Regex("""(?i)\s+(?:nearby|near\s+me)$"""), "").trim()
            return AssistantAction.FindNearby(
                placeQuery = normalizePlaceName(place),
                autoNavigateNearest = true
            )
        }
        return AssistantAction.NavigateTo(destination = destination)
    }

    private fun parseNearbyIntent(text: String): AssistantAction? {
        val patterns = listOf(
            Regex("""(?i)^(?:find|search|locate|show|look\s+for|where\s+is|where\s+are)\s+(?:me\s+)?(?:the\s+|a\s+|an\s+|some\s+)?(?:good\s+|best\s+)?(?:nearest|closest)\s+(.+)$"""),
            Regex("""(?i)^(?:find|search|locate|show|look\s+for)\s+(?:me\s+)?(?:a\s+|an\s+|some\s+)?(?:good\s+|best\s+)?(.+?)\s+(?:nearby|near\s+me|around\s+here|close\s+by)$"""),
            Regex("""(?i)^(?:nearest|closest|nearby)\s+(.+)$"""),
            Regex("""(?i)^(.+?)\s+(?:near\s+me|nearby)$""")
        )
        for (regex in patterns) {
            val m = regex.find(text)
            if (m != null) {
                val rawPlace = cleanTrailingPunctuation(m.groupValues[1])
                    .replace(Regex("""(?i)^(?:good|best|a|an|the|some)\s+"""), "")
                    .trim()
                if (rawPlace.isNotBlank()) {
                    return AssistantAction.FindNearby(
                        placeQuery = normalizePlaceName(rawPlace),
                        autoNavigateNearest = false
                    )
                }
            }
        }
        return null
    }

    private fun parseYouTubeIntent(text: String): AssistantAction? {
        val playMatch = Regex(
            """(?i)(?:open\s+)?(?:youtube|youtbe|utube)\s+(?:and\s+)?(?:play|listen\s+to|watch)\s+(.+)$"""
        ).find(text)
        if (playMatch != null) {
            val rawQuery = cleanTrailingPunctuation(playMatch.groupValues[1])
                .replace(Regex("""(?i)^my\s+(?:favourite|favorite)\s+"""), "")
                .trim()
            return AssistantAction.OpenYouTube(query = rawQuery.ifBlank { "music" }, preferPlay = true)
        }

        val searchMatch = Regex(
            """(?i)(?:(?:open\s+)?(?:youtube|youtbe|utube)\s+(?:and\s+)?(?:search|find|look\s+up)\s+(?:for\s+)?|search\s+(?:on\s+|in\s+)?(?:youtube|youtbe|utube)\s+(?:for\s+)?)(.+)$"""
        ).find(text)
        if (searchMatch != null) {
            return AssistantAction.OpenYouTube(
                query = cleanTrailingPunctuation(searchMatch.groupValues[1]),
                preferPlay = false
            )
        }

        val playOnYt = Regex("""(?i)^(?:play|watch)\s+(.+?)\s+on\s+(?:youtube|youtbe|utube)$""").find(text)
        if (playOnYt != null) {
            val q = cleanTrailingPunctuation(playOnYt.groupValues[1])
                .replace(Regex("""(?i)^my\s+(?:favourite|favorite)\s+"""), "")
            return AssistantAction.OpenYouTube(query = q, preferPlay = true)
        }

        return AssistantAction.OpenApp("YouTube")
    }

    private fun parseChromeIntent(text: String): AssistantAction? {
        val chromeSearch = Regex(
            """(?i)(?:(?:open\s+)?(?:chrome|browser|google)\s+(?:and\s+)?(?:search|look\s+up|google|find)\s+(?:for\s+)?|search\s+(?:on\s+|in\s+)?(?:chrome|google|the\s+web)\s+(?:for\s+)?)(.+)$"""
        ).find(text)
        if (chromeSearch != null) {
            return AssistantAction.OpenChrome(
                queryOrUrl = cleanTrailingPunctuation(chromeSearch.groupValues[1]),
                isDirectUrl = false
            )
        }

        val urlMatch = Regex("""(?i)^(?:open|go\s+to|visit)\s+(?:chrome\s+and\s+(?:open|go\s+to)\s+)?((?:https?://)?[a-z0-9.-]+\.[a-z]{2,}(?:/\S*)?)$""").find(text)
        if (urlMatch != null) {
            return AssistantAction.OpenChrome(queryOrUrl = urlMatch.groupValues[1].trim(), isDirectUrl = true)
        }

        val genericSearch = Regex("""(?i)^(?:google|search\s+for|look\s+up)\s+(.+)$""").find(text)
        if (genericSearch != null) {
            return AssistantAction.OpenChrome(
                queryOrUrl = cleanTrailingPunctuation(genericSearch.groupValues[1]),
                isDirectUrl = false
            )
        }

        if (Regex("""(?i)^(?:open|launch)\s+chrome$""").matches(text)) {
            return AssistantAction.OpenApp("Chrome")
        }
        return null
    }

    private fun parseAlarmOrTimerIntent(text: String): AssistantAction? {
        val lower = text.lowercase(Locale.US)
        if (hasFuzzyToken(lower, listOf("alarm", "alaram", "alram")) || lower.startsWith("wake me up")) {
            val parsed = parseClockTime(text)
            val label = Regex("""(?i)(?:called|labeled|named|for)\s+([a-zA-Z\s]{2,30})$""")
                .find(text)?.groupValues?.get(1)?.trim()
                ?.takeUnless { it.matches(Regex("""(?i)\d.*|tomorrow|morning|evening""")) }
                ?: "Alarm"
            return AssistantAction.SetAlarm(
                hour24 = parsed?.first,
                minute = parsed?.second,
                label = label
            )
        }

        if (lower.contains("timer") || lower.startsWith("count down")) {
            val durRegex = Regex("""(?i)(\d{1,3})\s*(second|seconds|sec|secs|minute|minutes|min|mins|hour|hours|hr|hrs)""").find(lower)
            val seconds = if (durRegex != null) {
                val n = durRegex.groupValues[1].toIntOrNull() ?: 5
                val unit = durRegex.groupValues[2]
                when {
                    unit.startsWith("h") -> n * 3600
                    unit.startsWith("m") -> n * 60
                    else -> n
                }
            } else null
            return AssistantAction.SetTimer(seconds = seconds, label = "Timer")
        }
        return null
    }

    private fun parseReminderIntent(text: String): AssistantAction? {
        val lower = text.lowercase(Locale.US)
        if (!lower.startsWith("remind") && !lower.contains("set a reminder") && !lower.contains("add reminder")) {
            return null
        }
        val stripped = text
            .replace(Regex("""(?i)^(?:remind\s+me\s+(?:to\s+)?|set\s+a\s+reminder\s+(?:to\s+)?|add\s+reminder\s+(?:to\s+)?)"""), "")
            .trim()
        if (stripped.isBlank()) {
            return AssistantAction.CreateReminder(title = null, triggerAtMs = null, timeLabel = null)
        }

        val (triggerMs, timeLabel, cleanTitle) = extractReminderTimeAndTitle(stripped)
        return AssistantAction.CreateReminder(
            title = cleanTitle.ifBlank { null },
            triggerAtMs = triggerMs,
            timeLabel = timeLabel
        )
    }

    private fun parseCalendarIntent(text: String): AssistantAction? {
        val lower = text.lowercase(Locale.US)
        if (!hasFuzzyToken(lower, listOf("calendar", "calender")) &&
            !lower.startsWith("schedule ") && !lower.startsWith("add event") && !lower.startsWith("create event")
        ) {
            return null
        }
        val stripped = text
            .replace(Regex("""(?i)^(?:schedule|add|create)\s+(?:a\s+|an\s+)?(?:calendar\s+)?(?:event|meeting|appointment)?\s*(?:called|titled|named|for)?\s*"""), "")
            .trim()
        val (startMs, _, title) = extractReminderTimeAndTitle(stripped.ifBlank { "New Event" })
        return AssistantAction.CreateCalendarEvent(
            title = title.ifBlank { "New Event" },
            startMs = startMs
        )
    }

    private fun parseDeviceSettingIntent(text: String): AssistantAction? {
        val lower = text.lowercase(Locale.US)
        val enable = when {
            lower.contains("turn on") || lower.contains("enable") || lower.contains("switch on") -> true
            lower.contains("turn off") || lower.contains("disable") || lower.contains("switch off") -> false
            else -> null
        }
        return when {
            hasFuzzyToken(lower, listOf("bluetooth", "blutooth", "bluetoth")) ->
                AssistantAction.ChangeDeviceSetting(DeviceSettingTarget.BLUETOOTH, enable)
            lower.contains("wi-fi") || lower.contains("wifi") ->
                AssistantAction.ChangeDeviceSetting(DeviceSettingTarget.WIFI, enable)
            lower.contains("dark mode") || lower.contains("dark theme") || lower.contains("night mode") ->
                AssistantAction.ChangeDeviceSetting(DeviceSettingTarget.DARK_MODE, enable)
            lower.contains("display settings") ->
                AssistantAction.ChangeDeviceSetting(DeviceSettingTarget.DISPLAY, null)
            lower.contains("sound settings") ->
                AssistantAction.ChangeDeviceSetting(DeviceSettingTarget.SOUND, null)
            lower.contains("location settings") ->
                AssistantAction.ChangeDeviceSetting(DeviceSettingTarget.LOCATION, null)
            Regex("""(?i)^(?:open\s+)?(?:phone\s+|device\s+)?(?:settings|setings)$""").matches(text) ->
                AssistantAction.ChangeDeviceSetting(DeviceSettingTarget.GENERAL, null)
            else -> null
        }
    }

    private fun parseHardwareControlIntent(text: String): AssistantAction? {
        val lower = text.lowercase(Locale.US)
        if (lower.contains("flashlight") || lower.contains("torch")) {
            val enable = when {
                lower.contains("off") || lower.contains("disable") -> false
                lower.contains("on") || lower.contains("enable") -> true
                else -> null
            }
            return AssistantAction.ToggleFlashlight(enable)
        }
        if (lower.contains("volume") || lower == "mute") {
            if (lower.contains("mute")) return AssistantAction.SetVolume(0)
            if (lower.contains("max") || lower.contains("full")) return AssistantAction.SetVolume(100)
            Regex("""(\d{1,3})\s*(?:%|percent)?""").find(lower)?.let { m ->
                val pct = m.groupValues[1].toIntOrNull()?.coerceIn(0, 100)
                if (pct != null && (lower.contains("set") || lower.contains("to ") || lower.contains("%") || lower.contains("percent"))) {
                    return AssistantAction.SetVolume(pct)
                }
            }
            if (lower.contains("up") || lower.contains("increase") || lower.contains("louder") || lower.contains("raise")) {
                return AssistantAction.AdjustVolume(15)
            }
            if (lower.contains("down") || lower.contains("decrease") || lower.contains("lower") || lower.contains("quieter")) {
                return AssistantAction.AdjustVolume(-15)
            }
        }
        return null
    }

    private fun normalizeCasualInput(raw: String): String {
        return raw.trim()
            .replace(Regex("""(?i)^(?:hey|hi|hello|okay|ok)\s+(?:aegis|aegisvoice|assistant)?[\s,]*"""), "")
            .replace(Regex("""(?i)^(?:can\s+you|could\s+you|would\s+you|will\s+you|please|pls|kindly)\s+"""), "")
            .replace(Regex("""(?i)^(?:please|pls)\s+"""), "")
            .replace(Regex("""(?i)\s+(?:please|pls)$"""), "")
            .trim()
    }

    private fun cleanRecipient(raw: String): String {
        return raw.trim()
            .replace(Regex("""(?i)^(?:to|my\s+contact)\s+"""), "")
            .replace(Regex("""(?i)\s+(?:on\s+whatsapp|via\s+whatsapp|on\s+sms)$"""), "")
            .trim()
    }

    private fun cleanMessageBody(raw: String): String {
        return raw.trim().trim('"', '\'', '“', '”')
    }

    private fun cleanTrailingPunctuation(raw: String): String {
        return raw.trim().trimEnd('.', '?', '!', ',')
    }

    private fun normalizePlaceName(raw: String): String {
        val tokens = raw.lowercase(Locale.US).split(Regex("\\s+")).map { token ->
            when {
                FuzzyMatcher.editDistance(token, "hospital") <= 2 && token.length >= 6 -> "hospital"
                FuzzyMatcher.editDistance(token, "restaurant") <= 2 && token.length >= 7 -> "restaurant"
                FuzzyMatcher.editDistance(token, "pharmacy") <= 2 && token.length >= 6 -> "pharmacy"
                FuzzyMatcher.editDistance(token, "petrol") <= 1 && token.length >= 5 -> "petrol"
                else -> token
            }
        }
        return tokens.joinToString(" ").trim()
    }

    private fun parseClockTime(text: String): Pair<Int, Int>? {
        val match = Regex("""(?i)(?:for|at)?\s*(\d{1,2})(?::(\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)?""").find(text)
            ?: return null
        var hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: 0
        val ampm = match.groupValues[3].lowercase(Locale.US).replace(".", "")
        if (ampm == "pm" && hour in 1..11) hour += 12
        if (ampm == "am" && hour == 12) hour = 0
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour to minute
    }

    private fun extractReminderTimeAndTitle(stripped: String): Triple<Long, String, String> {
        val now = Calendar.getInstance()
        val cal = Calendar.getInstance()
        var title = stripped
        var timeLabel = "in 1 hour"

        val relMatch = Regex("""(?i)\bin\s+(\d{1,3})\s+(minute|minutes|min|mins|hour|hours|hr|hrs)\b""").find(stripped)
        if (relMatch != null) {
            val amount = relMatch.groupValues[1].toIntOrNull() ?: 15
            val unit = relMatch.groupValues[2].lowercase(Locale.US)
            if (unit.startsWith("h")) {
                cal.add(Calendar.HOUR_OF_DAY, amount)
                timeLabel = "in $amount ${if (amount == 1) "hour" else "hours"}"
            } else {
                cal.add(Calendar.MINUTE, amount)
                timeLabel = "in $amount ${if (amount == 1) "minute" else "minutes"}"
            }
            title = stripped.removeRange(relMatch.range).replace(Regex("""(?i)\bto\s+$"""), "").trim()
        } else {
            val atMatch = Regex("""(?i)(tomorrow\s+)?at\s+(\d{1,2})(?::(\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)?""").find(stripped)
            if (atMatch != null) {
                val isTomorrow = atMatch.groupValues[1].isNotBlank()
                var hour = atMatch.groupValues[2].toIntOrNull() ?: 9
                val minute = atMatch.groupValues[3].toIntOrNull() ?: 0
                val ampm = atMatch.groupValues[4].lowercase(Locale.US).replace(".", "")
                if (ampm == "pm" && hour in 1..11) hour += 12
                if (ampm == "am" && hour == 12) hour = 0
                cal.set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
                cal.set(Calendar.MINUTE, minute.coerceIn(0, 59))
                cal.set(Calendar.SECOND, 0)
                if (isTomorrow || cal.timeInMillis <= now.timeInMillis) {
                    cal.add(Calendar.DAY_OF_YEAR, 1)
                }
                val displayH = if (hour % 12 == 0) 12 else hour % 12
                val suffix = if (hour >= 12) "PM" else "AM"
                val minPart = if (minute == 0) "" else String.format(Locale.US, ":%02d", minute)
                timeLabel = "${if (isTomorrow) "tomorrow " else ""}at $displayH$minPart $suffix"
                title = stripped.removeRange(atMatch.range).trim()
            } else {
                cal.add(Calendar.HOUR_OF_DAY, 1)
            }
        }
        val cleanTitle = title.trim().trimStart(',', ' ').replaceFirstChar { it.uppercase() }
        return Triple(cal.timeInMillis, timeLabel, cleanTitle)
    }

    private fun extractOrdinalIndex(lower: String): Int? = when {
        Regex("""\b(second|2nd|#2)\b""").containsMatchIn(lower) -> 1
        Regex("""\b(third|3rd|#3)\b""").containsMatchIn(lower) -> 2
        Regex("""\b(fourth|4th|#4)\b""").containsMatchIn(lower) -> 3
        Regex("""\b(fifth|5th|#5)\b""").containsMatchIn(lower) -> 4
        Regex("""\b(first|1st|#1)\b""").containsMatchIn(lower) -> 0
        Regex("""^(?:number\s+)?1$|^(?:number\s+)?one$""").matches(lower.trim()) -> 0
        Regex("""^(?:number\s+)?2$|^(?:number\s+)?two$""").matches(lower.trim()) -> 1
        Regex("""^(?:number\s+)?3$|^(?:number\s+)?three$""").matches(lower.trim()) -> 2
        Regex("""^(?:number\s+)?4$|^(?:number\s+)?four$""").matches(lower.trim()) -> 3
        Regex("""^(?:number\s+)?5$|^(?:number\s+)?five$""").matches(lower.trim()) -> 4
        else -> null
    }

    private fun containsNavigationVerb(lower: String): Boolean {
        return Regex("""\b(navigate|navigat\w*|drive|take\s+me|go\s+to|route|directions?)\b""").containsMatchIn(lower)
    }

    private fun hasFuzzyToken(lower: String, keywords: List<String>): Boolean {
        val tokens = lower.split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
        return FuzzyMatcher.containsFuzzyKeyword(tokens, keywords)
    }

    private fun isAffirmative(lower: String): Boolean =
        lower in setOf("yes", "yeah", "yep", "sure", "confirm", "ok", "okay", "send", "send it", "go ahead", "do it", "call", "proceed")

    private fun isNegative(lower: String): Boolean =
        lower in setOf("no", "nope", "cancel", "stop", "never mind", "nevermind", "abort", "don't", "dont")

    private fun statusHintFor(action: AssistantAction): String = when (action) {
        is AssistantAction.NavigateTo -> "Opening Maps…"
        is AssistantAction.FindNearby -> "Finding nearby places…"
        is AssistantAction.SendWhatsApp -> "Preparing WhatsApp message…"
        is AssistantAction.SendSms -> "Preparing text message…"
        is AssistantAction.CallContact -> "Looking up contact…"
        is AssistantAction.SetAlarm -> "Setting alarm…"
        is AssistantAction.SetTimer -> "Starting timer…"
        is AssistantAction.CreateCalendarEvent -> "Preparing calendar event…"
        is AssistantAction.CreateReminder -> "Saving reminder…"
        is AssistantAction.OpenYouTube -> "Opening YouTube…"
        is AssistantAction.OpenChrome -> "Opening Chrome…"
        is AssistantAction.ChangeDeviceSetting -> "Opening settings…"
        is AssistantAction.ToggleFlashlight -> "Updating flashlight…"
        is AssistantAction.SetVolume, is AssistantAction.AdjustVolume -> "Adjusting volume…"
        is AssistantAction.OpenCamera -> "Opening Camera…"
        is AssistantAction.CheckNotifications -> "Checking notifications…"
        is AssistantAction.OpenApp -> "Opening ${action.appName}…"
        AssistantAction.ConfirmPending -> "Executing…"
        AssistantAction.CancelPending -> "Canceled."
        is AssistantAction.Unrecognized -> "Understanding…"
    }
}

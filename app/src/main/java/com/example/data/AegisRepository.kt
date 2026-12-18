package com.example.data

import com.example.data.crypto.LocalVaultCipher
import com.example.data.db.AegisDao
import com.example.data.db.AppConnectionCategory
import com.example.data.db.AppPolicyEntity
import com.example.data.db.CommandHistoryEntity
import com.example.data.db.LocalModelCategory
import com.example.data.db.LocalModelEntity
import com.example.data.db.LocalModelStatus
import com.example.data.db.PrivateNoteEntity
import com.example.data.db.ReminderEntity
import com.example.data.db.RoutineEntity
import com.example.data.db.ShortcutEntity
import com.example.data.prefs.AegisPreferences
import com.example.data.prefs.AegisSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class DecryptedNote(
    val id: Long,
    val title: String,
    val body: String,
    val tag: String,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

/**
 * Classifies financial, UPI/payment, password manager, and authenticator apps
 * as Protected by default so AegisVoice never inspects their screens or notifications.
 */
object ProtectedAppClassifier {
    private val protectedPackageKeywords = listOf(
        "bank", "banking", "chase", "wellsfargo", "bofa", "citi", "hsbc", "barclays",
        "hdfc", "icici", "sbi", "axis", "kotak", "amex", "capitalone", "monzo", "revolut",
        "upi", "bhim", "phonepe", "paytm", "gpay", "tez", "paisa", "cred", "venmo",
        "cashapp", "paypal", "zelle", "stripe", "wise", "wallet", "fin", "robinhood",
        "coinbase", "binance", "metamask", "trustwallet", "zerodha", "groww",
        "1password", "bitwarden", "keepass", "lastpass", "dashlane", "protonpass", "nordpass",
        "authenticator", "authy", "duo", "okta", "yubico", "otp", "totp", "passkey",
        "keychain", "vault", "enpass", "aegis.authenticator"
    )

    private val protectedLabelKeywords = listOf(
        "bank", "banking", "upi", "pay", "wallet", "password", "authenticator",
        "2fa", "otp", "vault", "credit", "finance", "brokerage", "crypto"
    )

    fun isSensitiveApp(packageName: String, appLabel: String): Boolean {
        val pkg = packageName.lowercase()
        val lbl = appLabel.lowercase()
        if (pkg.contains("aegisvoice") || pkg == "com.example") return false
        return protectedPackageKeywords.any { pkg.contains(it) } ||
            protectedLabelKeywords.any { kw ->
                // Avoid false positives like "Google Play"
                if (kw == "pay" && lbl.contains("play")) false
                else lbl.contains(kw)
            }
    }
}

class AegisRepository(
    private val dao: AegisDao,
    private val preferences: AegisPreferences,
    private val vaultCipher: LocalVaultCipher
) {
    val settings: Flow<AegisSettings> = preferences.settingsFlow
    val history: Flow<List<CommandHistoryEntity>> = dao.observeHistory()
    val appPolicies: Flow<List<AppPolicyEntity>> = dao.observeAppPolicies()
    val routines: Flow<List<RoutineEntity>> = dao.observeRoutines()
    val shortcuts: Flow<List<ShortcutEntity>> = dao.observeShortcuts()
    val reminders: Flow<List<ReminderEntity>> = dao.observeReminders()
    val localModels: Flow<List<LocalModelEntity>> = dao.observeLocalModels()

    val notes: Flow<List<DecryptedNote>> = dao.observeNotes().map { entities ->
        entities.map { entity ->
            DecryptedNote(
                id = entity.id,
                title = entity.title,
                body = vaultCipher.decrypt(entity.encryptedBody, entity.ivBase64),
                tag = entity.tag,
                createdAtMs = entity.createdAtMs,
                updatedAtMs = entity.updatedAtMs
            )
        }
    }

    suspend fun ensureDefaultsSeeded() {
        if (dao.countRoutines() == 0) {
            defaultRoutines().forEach { dao.upsertRoutine(it) }
        }
        if (dao.countShortcuts() == 0) {
            defaultShortcuts().forEach { dao.upsertShortcut(it) }
        }
        if (dao.countLocalModels() == 0) {
            dao.insertModelsIfMissing(defaultLocalModels())
        }
    }

    suspend fun syncInstalledApps(installedApps: List<Pair<String, String>>) {
        val existingMap = dao.getAllAppPolicies().associateBy { it.packageName }
        val toInsert = mutableListOf<AppPolicyEntity>()
        installedApps.forEach { (pkg, label) ->
            if (!existingMap.containsKey(pkg)) {
                val autoProtected = ProtectedAppClassifier.isSensitiveApp(pkg, label)
                val defaultConnected = !autoProtected && isCommonAssistantTarget(pkg)
                toInsert.add(
                    AppPolicyEntity(
                        packageName = pkg,
                        appName = label,
                        category = when {
                            autoProtected -> AppConnectionCategory.PROTECTED.name
                            defaultConnected -> AppConnectionCategory.CONNECTED.name
                            else -> AppConnectionCategory.AVAILABLE.name
                        },
                        canLaunch = !autoProtected,
                        canReadNotifications = defaultConnected,
                        canInspectScreen = false,
                        isAutoProtected = autoProtected
                    )
                )
            }
        }
        if (toInsert.isNotEmpty()) {
            dao.insertAppPoliciesIfMissing(toInsert)
        }
    }

    private fun isCommonAssistantTarget(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p.contains("whatsapp") ||
            p.contains("instagram") ||
            p.contains("youtube") ||
            p.contains("maps") ||
            p.contains("messaging") ||
            p.contains("dialer") ||
            p.contains("deskclock") ||
            p.contains("calendar") ||
            p.contains("spotify")
    }

    suspend fun updateAppPolicy(policy: AppPolicyEntity) {
        val enforced = if (policy.category == AppConnectionCategory.PROTECTED.name) {
            policy.copy(
                canReadNotifications = false,
                canInspectScreen = false,
                updatedAtMs = System.currentTimeMillis()
            )
        } else {
            policy.copy(updatedAtMs = System.currentTimeMillis())
        }
        dao.upsertAppPolicy(enforced)
    }

    suspend fun getAllAppPolicies(): List<AppPolicyEntity> = dao.getAllAppPolicies()

    suspend fun getAppPolicy(packageName: String): AppPolicyEntity? = dao.getAppPolicy(packageName)

    suspend fun recordCommandHistory(entry: CommandHistoryEntity) {
        dao.insertHistory(entry)
    }

    suspend fun deleteHistoryItem(id: Long) = dao.deleteHistoryItem(id)

    suspend fun getHistorySince(sinceMs: Long): List<CommandHistoryEntity> = dao.getHistorySince(sinceMs)

    suspend fun applyRetentionPolicy(retentionDays: Int) {
        if (retentionDays <= 0) return
        val cutoff = System.currentTimeMillis() - retentionDays * 24L * 60L * 60L * 1000L
        dao.pruneHistoryOlderThan(cutoff)
    }

    suspend fun saveNote(id: Long = 0, title: String, body: String, tag: String) {
        val now = System.currentTimeMillis()
        val encrypted = vaultCipher.encrypt(body)
        dao.upsertNote(
            PrivateNoteEntity(
                id = id,
                title = title.trim().ifBlank { "Untitled Note" },
                encryptedBody = encrypted.cipherTextBase64,
                ivBase64 = encrypted.ivBase64,
                tag = tag.ifBlank { "Personal" },
                createdAtMs = if (id == 0L) now else now,
                updatedAtMs = now
            )
        )
    }

    suspend fun deleteNote(id: Long) = dao.deleteNote(id)

    suspend fun getAllDecryptedNotes(): List<DecryptedNote> =
        dao.getAllNotes().map { entity ->
            DecryptedNote(
                id = entity.id,
                title = entity.title,
                body = vaultCipher.decrypt(entity.encryptedBody, entity.ivBase64),
                tag = entity.tag,
                createdAtMs = entity.createdAtMs,
                updatedAtMs = entity.updatedAtMs
            )
        }

    suspend fun saveRoutine(routine: RoutineEntity): Long = dao.upsertRoutine(routine)

    suspend fun deleteRoutine(id: Long) = dao.deleteRoutine(id)

    suspend fun getAllRoutines(): List<RoutineEntity> = dao.getAllRoutines()

    suspend fun markRoutineRun(routine: RoutineEntity) {
        dao.updateRoutine(routine.copy(lastRunMs = System.currentTimeMillis()))
    }

    suspend fun saveShortcut(shortcut: ShortcutEntity): Long = dao.upsertShortcut(shortcut)

    suspend fun deleteShortcut(id: Long) = dao.deleteShortcut(id)

    suspend fun getAllShortcuts(): List<ShortcutEntity> = dao.getAllShortcuts()

    suspend fun addReminder(title: String, triggerAtMs: Long): Long =
        dao.insertReminder(ReminderEntity(title = title, triggerAtMs = triggerAtMs))

    suspend fun getActiveReminders(): List<ReminderEntity> = dao.getActiveReminders()

    suspend fun setReminderCompleted(id: Long, completed: Boolean) = dao.setReminderCompleted(id, completed)

    suspend fun deleteReminder(id: Long) = dao.deleteReminder(id)

    suspend fun upsertLocalModel(model: LocalModelEntity) = dao.upsertLocalModel(model)

    suspend fun setActiveModel(category: String, modelId: String) =
        dao.setActiveModelForCategory(category, modelId)

    suspend fun deleteLocalModel(modelId: String) = dao.deleteLocalModel(modelId)

    suspend fun getAllLocalModels(): List<LocalModelEntity> = dao.getAllLocalModels()

    suspend fun clearAllLocalData(includeNotes: Boolean, includeHistory: Boolean, includeReminders: Boolean) {
        if (includeHistory) dao.clearHistory()
        if (includeNotes) dao.clearNotes()
        if (includeReminders) dao.clearReminders()
    }

    // Preference delegates
    suspend fun setOnboardingCompleted(completed: Boolean) = preferences.setOnboardingCompleted(completed)
    suspend fun setPrivacyLockdown(enabled: Boolean) = preferences.setPrivacyLockdown(enabled)
    suspend fun setBiometricLockEnabled(enabled: Boolean) = preferences.setBiometricLockEnabled(enabled)
    suspend fun setDataRetentionDays(days: Int) {
        preferences.setDataRetentionDays(days)
        applyRetentionPolicy(days)
    }
    suspend fun setSaveConversationHistory(enabled: Boolean) = preferences.setSaveConversationHistory(enabled)
    suspend fun enableTemporaryDownloadMode(durationMinutes: Int = 10) {
        val expires = System.currentTimeMillis() + durationMinutes * 60_000L
        preferences.setTempDownloadExpiresAt(expires)
    }
    suspend fun disableTemporaryDownloadMode() = preferences.setTempDownloadExpiresAt(0L)
    suspend fun setTtsSpeechRate(rate: Float) = preferences.setTtsSpeechRate(rate)
    suspend fun setTtsPitch(pitch: Float) = preferences.setTtsPitch(pitch)
    suspend fun setSelectedTtsVoiceName(voice: String) = preferences.setSelectedTtsVoiceName(voice)
    suspend fun setAutoSpeakResponses(enabled: Boolean) = preferences.setAutoSpeakResponses(enabled)
    suspend fun setPreferredNavigationPackage(pkg: String) = preferences.setPreferredNavigationPackage(pkg)

    companion object {
        private fun defaultRoutines(): List<RoutineEntity> = listOf(
            RoutineEntity(
                name = "Good Morning",
                triggerPhrases = "good morning|morning routine|start my day",
                description = "Greets you, reports local time and reminders, and summarizes permitted notifications.",
                stepsSerialized = listOf(
                    "Greet me for the morning and tell the time",
                    "Check my reminders",
                    "Summarize my notifications"
                ).joinToString("\n"),
                isPredefined = true,
                isEnabled = true,
                iconKey = "wb_sunny"
            ),
            RoutineEntity(
                name = "Driving Mode",
                triggerPhrases = "driving mode|activate my driving routine|start driving|i am driving",
                description = "Adjusts media volume for spoken directions, activates driving summary mode, and opens your preferred navigation app.",
                stepsSerialized = listOf(
                    "Set volume to 75 percent",
                    "Check whether I have any new notifications",
                    "Open navigation"
                ).joinToString("\n"),
                isPredefined = true,
                isEnabled = true,
                iconKey = "directions_car"
            ),
            RoutineEntity(
                name = "Privacy Lockdown",
                triggerPhrases = "privacy lockdown|lockdown mode|emergency privacy|stop automation",
                description = "Immediately halts active speech and automation operations and locks assistant automation until you re-enable it.",
                stepsSerialized = listOf(
                    "Enable privacy lockdown"
                ).joinToString("\n"),
                isPredefined = true,
                isEnabled = true,
                iconKey = "gpp_good"
            )
        )

        private fun defaultShortcuts(): List<ShortcutEntity> = listOf(
            ShortcutEntity(
                phrase = "daily brief",
                commandExpression = "Summarize what happened today",
                description = "Quick spoken overview of today's activity, reminders, and notifications."
            ),
            ShortcutEntity(
                phrase = "quiet desk",
                commandExpression = "Set my volume to 20 percent and check whether I have any new notifications",
                description = "Lowers volume and checks unread alerts quietly."
            )
        )

        private fun defaultLocalModels(): List<LocalModelEntity> = listOf(
            LocalModelEntity(
                id = "aegis_core_nlu_v2",
                displayName = "Aegis Core Local NLU",
                category = LocalModelCategory.NLU.name,
                sizeLabel = "Built-in (2.1 MB)",
                description = "Ultra-fast deterministic & semantic intent planner with multi-step clause decomposition, fuzzy app resolution, and time parsing. Runs 100% offline.",
                status = LocalModelStatus.READY.name,
                isActive = true,
                version = "2.4"
            ),
            LocalModelEntity(
                id = "android_offline_stt",
                displayName = "On-Device Speech Recognizer",
                category = LocalModelCategory.SPEECH_STT.name,
                sizeLabel = "System Local",
                description = "Uses Android's offline speech recognition engine (EXTRA_PREFER_OFFLINE) directly on device without transmitting voice audio.",
                status = LocalModelStatus.READY.name,
                isActive = true,
                version = "System"
            ),
            LocalModelEntity(
                id = "android_local_tts",
                displayName = "Local Neural Voice Synthesizer",
                category = LocalModelCategory.SPEECH_TTS.name,
                sizeLabel = "System Local",
                description = "Offline Android Text-to-Speech engine prioritizing local non-network voices with customizable speed and pitch.",
                status = LocalModelStatus.READY.name,
                isActive = true,
                version = "System"
            ),
            LocalModelEntity(
                id = "aegis_lexicon_extended",
                displayName = "Extended Offline Command Lexicon",
                category = LocalModelCategory.NLU.name,
                sizeLabel = "1.4 MB (Optional)",
                description = "Adds expanded synonym and multi-step phrasing rules stored in app-private storage. Requires Temporary Download Mode or local import.",
                status = LocalModelStatus.AVAILABLE.name,
                isActive = false,
                version = "1.2"
            ),
            LocalModelEntity(
                id = "local_llm_gguf_slot",
                displayName = "Custom Local LLM (.task / .gguf)",
                category = LocalModelCategory.LLM.name,
                sizeLabel = "User-Provided",
                description = "Import a quantized on-device model file from your device storage via Android's zero-permission file picker for offline reasoning metadata.",
                status = LocalModelStatus.AVAILABLE.name,
                isActive = false,
                version = "Local"
            )
        )
    }
}

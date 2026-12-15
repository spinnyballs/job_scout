package com.jobscout.android.data

import android.content.Context
import android.content.SharedPreferences
import com.jobscout.android.model.CandidateProfile
import com.jobscout.android.model.QABankEntry
import com.jobscout.android.model.ScannerConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class ConfigRepository(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val configFile = File(context.filesDir, "scanner_config.json")
    private val profileFile = File(context.filesDir, "candidate_profile.json")

    /** Keystore-backed; never falls back to plaintext. See [SecretStore]. */
    private val secrets: SecretStore by lazy { SecretStore(context) }

    fun loadConfig(): ScannerConfig {
        if (!configFile.exists()) {
            val assetText = context.assets.open("scanner_config.json").bufferedReader().use { it.readText() }
            // Normalize any legacy model names on first seed while keeping all queries & guardrails
            val parsed = json.decodeFromString<ScannerConfig>(assetText)
            val normalizedLlm = parsed.llm.copy(
                geminiModel = if (parsed.llm.geminiModel == "gemini-3.8-flash") "gemini-2.5-flash" else parsed.llm.geminiModel,
                deepseekModel = if (parsed.llm.deepseekModel == "deepseek-flash") "deepseek-chat" else parsed.llm.deepseekModel
            )
            val seeded = parsed.copy(llm = normalizedLlm)
            saveConfig(seeded)
            return seeded
        }
        return json.decodeFromString(configFile.readText())
    }

    fun saveConfig(config: ScannerConfig): ScannerConfig {
        configFile.writeText(json.encodeToString(config))
        return config
    }

    fun loadProfile(): CandidateProfile {
        if (!profileFile.exists()) {
            val assetText = context.assets.open("candidate_profile.json").bufferedReader().use { it.readText() }
            profileFile.writeText(assetText)
        }
        return json.decodeFromString(profileFile.readText())
    }

    fun saveProfile(profile: CandidateProfile): CandidateProfile {
        profileFile.writeText(json.encodeToString(profile))
        return profile
    }

    fun loadDefaultQaEntries(): List<QABankEntry> {
        val assetText = context.assets.open("qa_bank_defaults.json").bufferedReader().use { it.readText() }
        return json.decodeFromString(assetText)
    }

    // --- Extensible API Key Store ---

    fun getApiKey(keyName: String): String = secrets.get(keyName)

    /**
     * Stores the key encrypted, or removes it when [value] is blank.
     * @throws SecretStoreException if it can't be stored securely; nothing is written then.
     */
    @Throws(SecretStoreException::class)
    fun setApiKey(keyName: String, value: String) {
        secrets.put(keyName, value)
    }

    fun listStoredKeyNames(): List<String> = secrets.names()

    /**
     * A one-off message for the user when saved API keys are unusable, or null when all is well.
     * Calling it clears the "keys were lost" flag so the message is shown once.
     */
    fun takeSecretStorageWarning(): String? {
        secrets.unavailableReason?.let {
            return "Secure key storage failed on this device, so API keys can't be saved ($it)."
        }
        if (secrets.needsReentry) {
            secrets.acknowledgeReentry()
            return "Recovering saved API keys failed on this device, so they were removed. Please re-enter them in Settings."
        }
        return null
    }

    private val appPrefs: SharedPreferences by lazy {
        context.getSharedPreferences("job_scout_app_prefs", Context.MODE_PRIVATE)
    }

    fun getDesktopSyncUrl(): String =
        appPrefs.getString("desktop_sync_url", "")?.trim() ?: ""

    fun setDesktopSyncUrl(url: String) {
        appPrefs.edit().putString("desktop_sync_url", url.trim().trimEnd('/')).apply()
    }

    // --- Desktop pairing token (issued by Desktop's /api/sync/pair) ---
    // Kept in its own encrypted file so it never shows up in the API key list. If the Keystore
    // is unusable the token is held in memory only (re-pair after restart), never in plaintext.

    private val syncSecretsPrefs: SharedPreferences? by lazy {
        try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                "job_scout_sync_secrets",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (_: Exception) {
            null
        }
    }

    @Volatile
    private var memoryOnlySyncToken: String = ""

    fun getDesktopSyncToken(): String {
        val prefs = syncSecretsPrefs ?: return memoryOnlySyncToken
        // A restored backup can't be decrypted on a new device; treat that as "not paired".
        return runCatching { prefs.getString("desktop_sync_token", "")?.trim() }.getOrNull() ?: ""
    }

    fun setDesktopSyncToken(token: String) {
        val prefs = syncSecretsPrefs
        if (prefs == null) {
            memoryOnlySyncToken = token.trim()
        } else {
            prefs.edit().putString("desktop_sync_token", token.trim()).apply()
        }
    }

    fun clearDesktopSyncToken() {
        memoryOnlySyncToken = ""
        syncSecretsPrefs?.edit()?.remove("desktop_sync_token")?.apply()
    }

    fun maskKey(value: String): String =
        when {
            value.isBlank() -> "Not set"
            value.length >= 6 -> "••••${value.takeLast(4)}"
            else -> "Set"
        }
}

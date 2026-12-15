package com.jobscout.android.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Thrown when a secret cannot be stored encrypted. Nothing is written in that case. */
class SecretStoreException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Stores API keys encrypted with an AES-256-GCM key that lives in the Android Keystore and
 * never leaves it. Only ciphertext reaches disk, in the `job_scout_secrets_v2` preferences
 * file, which is excluded from cloud backup and device transfer (see res/xml/backup_rules.xml
 * and res/xml/data_extraction_rules.xml). The desktop pairing token uses the same scheme in its
 * own `job_scout_sync_secrets_v2` file, so it never shows up in the API key list.
 *
 * Use [forApiKeys] or [forSyncToken] rather than the constructor: one instance per file per
 * process keeps the decrypted cache consistent between the UI and background workers, and the
 * legacy migration runs once.
 *
 * There is deliberately no plaintext fallback: if the Keystore is unusable, writes throw
 * [SecretStoreException] and reads return "". If stored ciphertext can no longer be decrypted
 * (for example the Keystore key was wiped or the file came from another device) the entries are
 * dropped and [needsReentry] is set so the UI can ask the user to enter the keys again.
 */
class SecretStore private constructor(
    private val context: Context,
    prefsName: String,
    migrateLegacy: Boolean,
) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    /** Decrypted values, so Compose recompositions don't hit the Keystore every frame. */
    private val cache = mutableMapOf<String, String>()

    /** Set when the Keystore could not be opened or a key could not be created. */
    @Volatile
    var unavailableReason: String? = null
        private set

    /** Set when previously saved keys were found but could not be recovered. */
    @Volatile
    var needsReentry: Boolean = false
        private set

    init {
        val key = runCatching { getOrCreateKey(createIfMissing = !hasStoredEntries()) }
            .onFailure {
                Log.w(TAG, "Android Keystore unavailable", it)
                unavailableReason = it.message ?: it.javaClass.simpleName
            }
            .getOrNull()

        if (key == null && unavailableReason == null && hasStoredEntries()) {
            // Ciphertext exists but its key is gone (restored or copied from another device,
            // or the Keystore was reset). It can never be decrypted: drop it and ask again.
            Log.w(TAG, "Stored secrets have no Keystore key; clearing them")
            prefs.edit().clear().commit()
            needsReentry = true
        }

        if (migrateLegacy) LegacySecrets.migrateInto(context, this)
    }

    @Synchronized
    fun get(name: String): String {
        cache[name]?.let { return it }
        val stored = prefs.getString(name, null) ?: return ""
        val plain = try {
            decrypt(name, stored)
        } catch (e: Exception) {
            Log.w(TAG, "Could not decrypt $name; dropping it", e)
            prefs.edit().remove(name).apply()
            needsReentry = true
            return ""
        }
        cache[name] = plain
        return plain
    }

    /** Encrypts and stores [value], or removes [name] when [value] is blank. */
    @Synchronized
    @Throws(SecretStoreException::class)
    fun put(name: String, value: String) {
        val cleaned = value.trim()
        if (cleaned.isEmpty()) {
            remove(name)
            return
        }
        val encoded = try {
            encrypt(name, cleaned)
        } catch (e: Exception) {
            throw SecretStoreException(
                "secure storage is unavailable on this device (${e.message ?: e.javaClass.simpleName})",
                e
            )
        }
        if (!prefs.edit().putString(name, encoded).commit()) {
            throw SecretStoreException("could not write to app storage")
        }
        cache[name] = cleaned
    }

    @Synchronized
    fun remove(name: String) {
        prefs.edit().remove(name).apply()
        cache.remove(name)
    }

    @Synchronized
    fun names(): List<String> = prefs.all.keys.sorted()

    /** Call once the user has been told that keys must be re-entered. */
    fun acknowledgeReentry() {
        needsReentry = false
    }

    internal fun markNeedsReentry() {
        needsReentry = true
    }

    private fun hasStoredEntries(): Boolean = prefs.all.isNotEmpty()

    private fun encrypt(name: String, plain: String): String {
        val key = getOrCreateKey(createIfMissing = true)
            ?: throw IllegalStateException("Keystore key missing")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        // Bind the ciphertext to its key name so values can't be swapped between entries.
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        val sealed = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return FORMAT_VERSION + ":" + Base64.encodeToString(iv + sealed, Base64.NO_WRAP)
    }

    private fun decrypt(name: String, stored: String): String {
        val prefix = "$FORMAT_VERSION:"
        require(stored.startsWith(prefix)) { "Unknown secret format" }
        val bytes = Base64.decode(stored.removePrefix(prefix), Base64.NO_WRAP)
        require(bytes.size > IV_BYTES) { "Truncated secret" }
        val key = getOrCreateKey(createIfMissing = false)
            ?: throw IllegalStateException("Keystore key missing")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        val plain = cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
        return String(plain, Charsets.UTF_8)
    }

    private fun getOrCreateKey(createIfMissing: Boolean): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        if (!createIfMissing) return null
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private const val TAG = "SecretStore"
        const val PREFS_NAME = "job_scout_secrets_v2"
        const val SYNC_PREFS_NAME = "job_scout_sync_secrets_v2"
        private const val KEY_ALIAS = "job_scout_secrets_v2"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FORMAT_VERSION = "v1"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128

        private val instances = mutableMapOf<String, SecretStore>()

        /** API keys, shown in Settings. Also moves keys saved by older app versions. */
        fun forApiKeys(context: Context): SecretStore = shared(context, PREFS_NAME, migrateLegacy = true)

        /** The desktop Wi-Fi sync pairing token. */
        fun forSyncToken(context: Context): SecretStore = shared(context, SYNC_PREFS_NAME, migrateLegacy = false)

        @Synchronized
        private fun shared(context: Context, prefsName: String, migrateLegacy: Boolean): SecretStore =
            instances.getOrPut(prefsName) { SecretStore(context.applicationContext, prefsName, migrateLegacy) }
    }
}

/**
 * One-time move of keys saved by earlier versions of the app:
 *  - `job_scout_secrets`: EncryptedSharedPreferences (androidx.security-crypto, now deprecated).
 *  - `job_scout_secrets_fallback`: plaintext copy written when that library failed to start.
 *
 * Both files are deleted afterwards, whether or not their contents could be recovered, so no
 * plaintext key stays on disk. Anything that could not be moved sets [SecretStore.needsReentry].
 */
private object LegacySecrets {
    private const val TAG = "LegacySecrets"
    private const val ENCRYPTED_PREFS = "job_scout_secrets"
    private const val PLAINTEXT_PREFS = "job_scout_secrets_fallback"
    private const val LEGACY_MASTER_KEY_ALIAS = "_androidx_security_master_key_"

    fun migrateInto(context: Context, store: SecretStore) {
        if (prefsFileExists(context, PLAINTEXT_PREFS)) {
            val values = runCatching {
                context.getSharedPreferences(PLAINTEXT_PREFS, Context.MODE_PRIVATE).all
            }.getOrDefault(emptyMap<String, Any?>())
            copy(values, store)
            context.deleteSharedPreferences(PLAINTEXT_PREFS)
        }

        if (prefsFileExists(context, ENCRYPTED_PREFS)) {
            val values = runCatching { readEncryptedPrefs(context) }
                .onFailure { Log.w(TAG, "Could not open legacy encrypted prefs", it) }
                .getOrNull()
            if (values == null) store.markNeedsReentry() else copy(values, store)
            context.deleteSharedPreferences(ENCRYPTED_PREFS)
            runCatching {
                KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                    .deleteEntry(LEGACY_MASTER_KEY_ALIAS)
            }
        }
    }

    private fun copy(values: Map<String, *>, store: SecretStore) {
        for ((name, value) in values) {
            val text = (value as? String)?.trim().orEmpty()
            if (text.isEmpty()) continue
            // Don't overwrite a key the user has already saved in the new store.
            if (store.get(name).isNotEmpty()) continue
            try {
                store.put(name, text)
            } catch (e: SecretStoreException) {
                Log.w(TAG, "Could not migrate $name", e)
                store.markNeedsReentry()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun readEncryptedPrefs(context: Context): Map<String, *> {
        val masterKey = androidx.security.crypto.MasterKey.Builder(context)
            .setKeyScheme(androidx.security.crypto.MasterKey.KeyScheme.AES256_GCM)
            .build()
        return androidx.security.crypto.EncryptedSharedPreferences.create(
            context,
            ENCRYPTED_PREFS,
            masterKey,
            androidx.security.crypto.EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            androidx.security.crypto.EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        ).all
    }

    private fun prefsFileExists(context: Context, name: String): Boolean =
        File(context.applicationInfo.dataDir, "shared_prefs/$name.xml").exists()
}

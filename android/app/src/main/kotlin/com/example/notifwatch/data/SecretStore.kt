package com.example.notifwatch.data

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import com.example.notifwatch.rules.RuleJson.LegacySettingIds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** An MQTT password, MQTT shared secret and Telegram bot token, in memory only. "" = not set. */
data class ConnectionSecrets(
    val mqttPassword: String = "",
    val mqttSharedSecret: String = "",
    val telegramToken: String = "",
) {
    /** Never prints the values, so a log line or crash report cannot leak them. */
    override fun toString(): String = "ConnectionSecrets(****)"
}

/**
 * The secrets of the main MQTT and Telegram settings and of every rule's connection settings,
 * encrypted with AES-256-GCM. The key is created inside the Android Keystore and can never be read
 * out, not even by this app. Each value is stored in the private file [FILE_NAME] as
 * Base64(IV length + IV + ciphertext). Backups are off; a copy restored on another phone cannot be
 * decrypted and counts as not set.
 * Keystore calls take milliseconds: use this class from a background thread.
 */
class SecretStore(context: Context, private val legacyPrefs: SharedPreferences) {

    /** Secrets of the main settings. Stored names are permanent; [legacyKey]: version 1's plain-text copy. */
    enum class Secret(val key: String, val legacyKey: String?) {
        MQTT_PASSWORD("mqtt_pass", "mqtt_pass"),
        MQTT_SHARED_SECRET("mqtt_secret", "mqtt_secret"),
        TELEGRAM_TOKEN("tg_token", null),
    }

    /**
     * Secrets of one connection setting of a rule, stored as `rule:<rule id>:<setting id>:<suffix>`.
     * A rule last saved by version 2.1 has one set for the whole rule, as `rule:<rule id>:<suffix>`.
     * Permanent names.
     */
    private enum class RuleSecret(val suffix: String) {
        MQTT_PASSWORD("mqtt_pass"),
        MQTT_SHARED_SECRET("mqtt_secret"),
        TELEGRAM_TOKEN("tg_token"),
    }

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    private val _version = MutableStateFlow(0)
    /** Increases whenever a secret changes, so the monitoring service can reconnect. */
    val version: StateFlow<Int> = _version.asStateFlow()

    @Volatile private var migrated = false

    /** True when a value is stored; cheap (no decryption). */
    fun isSet(secret: Secret): Boolean {
        ensureMigrated()
        return prefs.contains(secret.key) || legacyValue(secret).isNotEmpty()
    }

    /** The decrypted value, or "" when none is stored or it cannot be decrypted. */
    @Synchronized
    fun get(secret: Secret): String {
        ensureMigrated()
        // The plain copy is only present when encrypting during the migration failed (see ensureMigrated).
        if (!prefs.contains(secret.key)) return legacyValue(secret)
        return read(secret.key)
    }

    /** Stores [value] encrypted; an empty value removes the secret. False when the Keystore failed. */
    fun put(secret: Secret, value: String): Boolean = put(mapOf(secret to value))

    /** Stores all [values] or, when the Keystore fails, none (then false). Empty values remove their secret. */
    @Synchronized
    fun put(values: Map<Secret, String>): Boolean {
        ensureMigrated()
        if (!write(values.mapKeys { it.key.key })) return false
        // A plain copy left by a failed migration must not come back once its value is replaced or cleared.
        val legacyKeys = values.keys.mapNotNull { it.legacyKey }.filter(legacyPrefs::contains)
        if (legacyKeys.isNotEmpty()) legacyPrefs.edit { legacyKeys.forEach(::remove) }
        return true
    }

    private fun legacyValue(secret: Secret): String =
        secret.legacyKey?.let { legacyPrefs.getString(it, null) }.orEmpty()

    /** The secrets of the main MQTT and Telegram settings. */
    fun defaults(): ConnectionSecrets = ConnectionSecrets(
        mqttPassword = get(Secret.MQTT_PASSWORD),
        mqttSharedSecret = get(Secret.MQTT_SHARED_SECRET),
        telegramToken = get(Secret.TELEGRAM_TOKEN),
    )

    /**
     * The secrets of rule [ruleId]'s connection settings [settingIds], by setting id. Settings without
     * any are left out. Cheap when nothing is stored (no decryption).
     */
    @Synchronized
    fun forRule(ruleId: Long, settingIds: Collection<Int>): Map<Int, ConnectionSecrets> {
        val result = HashMap<Int, ConnectionSecrets>()
        for (settingId in settingIds) {
            val secrets = ConnectionSecrets(
                mqttPassword = readSetting(ruleId, settingId, RuleSecret.MQTT_PASSWORD),
                mqttSharedSecret = readSetting(ruleId, settingId, RuleSecret.MQTT_SHARED_SECRET),
                telegramToken = readSetting(ruleId, settingId, RuleSecret.TELEGRAM_TOKEN),
            )
            if (secrets != ConnectionSecrets()) result[settingId] = secrets
        }
        return result
    }

    /**
     * Replaces every secret of rule [ruleId] with [secrets] (by setting id) in one write; empty values
     * and settings left out are removed. False when the Keystore failed (then nothing changed).
     */
    @Synchronized
    fun putForRule(ruleId: Long, secrets: Map<Int, ConnectionSecrets>): Boolean {
        val prefix = "$RULE_PREFIX$ruleId:"
        val values = HashMap<String, String>()
        prefs.all.keys.filter { it.startsWith(prefix) }.forEach { values[it] = "" }     // removed unless set below
        for ((settingId, set) in secrets) {
            values[settingKey(ruleId, settingId, RuleSecret.MQTT_PASSWORD)] = set.mqttPassword
            values[settingKey(ruleId, settingId, RuleSecret.MQTT_SHARED_SECRET)] = set.mqttSharedSecret
            values[settingKey(ruleId, settingId, RuleSecret.TELEGRAM_TOKEN)] = set.telegramToken
        }
        return write(values)
    }

    /** Deletes the secrets of every rule whose id is not in [ruleIds] (deleted rules). */
    @Synchronized
    fun retainRules(ruleIds: Set<Long>) {
        val orphans = prefs.all.keys.filter { key ->
            key.startsWith(RULE_PREFIX) && key.split(':').getOrNull(1)?.toLongOrNull() !in ruleIds
        }
        if (orphans.isEmpty()) return
        prefs.edit { orphans.forEach(::remove) }
        _version.value++
    }

    private fun settingKey(ruleId: Long, settingId: Int, secret: RuleSecret) = "$RULE_PREFIX$ruleId:$settingId:${secret.suffix}"

    /** A setting's secret, or for a rule not saved since 2.1 the rule-wide secret its upgraded settings inherit. */
    private fun readSetting(ruleId: Long, settingId: Int, secret: RuleSecret): String {
        read(settingKey(ruleId, settingId, secret)).let { if (it.isNotEmpty()) return it }
        val upgradedSettings = when (secret) {
            RuleSecret.MQTT_PASSWORD, RuleSecret.MQTT_SHARED_SECRET -> setOf(LegacySettingIds.MQTT_LISTEN, LegacySettingIds.MQTT_SEND)
            RuleSecret.TELEGRAM_TOKEN -> setOf(LegacySettingIds.TELEGRAM_LISTEN, LegacySettingIds.TELEGRAM_SEND)
        }
        return if (settingId in upgradedSettings) read("$RULE_PREFIX$ruleId:${secret.suffix}") else ""
    }

    /**
     * Decrypts the value stored under [key]; "" when none is stored or it cannot be decrypted. A Keystore
     * failure is tried again a few times first, as it may pass; a value that stays unreadable is deleted.
     */
    private fun read(key: String): String {
        val stored = prefs.getString(key, null) ?: return ""
        for (attempt in 1..READ_ATTEMPTS) {
            try {
                return decrypt(stored)
            } catch (e: AEADBadTagException) {
                break       // encrypted with a key that no longer exists (lost, or another phone's)
            } catch (e: IllegalArgumentException) {
                break       // corrupt
            } catch (e: GeneralSecurityException) {
                if (attempt == READ_ATTEMPTS) break     // otherwise the Keystore may recover: try again
            } catch (e: ProviderException) {
                if (attempt == READ_ATTEMPTS) break
            }
            try {
                Thread.sleep(RETRY_PAUSE_MS shl (attempt - 1))
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()      // shutting down: keep the value for the next start
                return ""
            }
        }
        prefs.edit { remove(key) }
        return ""
    }

    /**
     * Encrypts every value first, then writes them all at once, so a Keystore failure changes
     * nothing. Empty values are removed. False when the Keystore failed.
     */
    private fun write(values: Map<String, String>): Boolean {
        val encrypted = HashMap<String, String>(values.size)
        for ((key, value) in values) {
            if (value.isNotEmpty()) encrypted[key] = keystoreOrNull { encrypt(value) } ?: return false
        }
        prefs.edit {
            for (key in values.keys) {
                val value = encrypted[key]
                if (value == null) remove(key) else putString(key, value)
            }
        }
        _version.value++
        return true
    }

    /**
     * Encrypts the MQTT password and shared secret that version 1 left as plain text in the settings
     * file, then deletes the plain copies. Safe to run twice and safe to be interrupted: a plain copy
     * is deleted only after its encrypted copy is on disk.
     */
    // Hence commit(), not apply(). KTX edit() is not used for it because it hides commit()'s result.
    @SuppressLint("ApplySharedPref", "UseKtx")
    private fun ensureMigrated() {
        if (migrated) return
        synchronized(this) {
            if (migrated) return
            for (secret in Secret.entries) {
                val legacyKey = secret.legacyKey ?: continue
                if (!legacyPrefs.contains(legacyKey)) continue
                val plain = legacyPrefs.getString(legacyKey, "") ?: ""
                if (plain.isNotEmpty()) {
                    // On failure keep the plain copy rather than lose it; get() still finds it.
                    val encrypted = keystoreOrNull { encrypt(plain) } ?: continue
                    if (!prefs.edit().putString(secret.key, encrypted).commit()) continue
                }
                legacyPrefs.edit { remove(legacyKey) }
            }
            migrated = true
        }
    }

    /** Runs a Keystore encryption; null when the Keystore fails. */
    private inline fun <T> keystoreOrNull(block: () -> T): T? = try {
        block()
    } catch (e: GeneralSecurityException) {
        null
    } catch (e: ProviderException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())     // the Keystore picks a fresh random IV
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(byteArrayOf(iv.size.toByte()) + iv + encrypted, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String {
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val ivLength = bytes.firstOrNull()?.toInt() ?: throw IllegalArgumentException("empty")
        // Android Keystore's GCM uses 12-byte IVs only, so anything else can never be decrypted.
        require(ivLength == IV_BYTES && bytes.size >= 1 + ivLength + TAG_BITS / 8) { "corrupt" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 1, ivLength))
        return String(cipher.doFinal(bytes, 1 + ivLength, bytes.size - 1 - ivLength), Charsets.UTF_8)
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        /** File and key alias are permanent: changing them makes stored secrets unreadable. */
        const val FILE_NAME = "notifwatch_secrets"
        const val KEY_ALIAS = "notifwatch_secrets_v1"
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val IV_BYTES = 12
        /** A failing decryption waits 200, 400 and 800 ms between attempts, 1.4 s in all, before giving up. */
        const val READ_ATTEMPTS = 4
        const val RETRY_PAUSE_MS = 200L
        /** Prefix of the keys of rules' own secrets. Permanent. */
        const val RULE_PREFIX = "rule:"
    }
}

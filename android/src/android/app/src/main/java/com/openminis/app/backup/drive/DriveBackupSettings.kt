package com.openminis.app.backup.drive

import android.content.Context
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties

/** User preferences shared by the Drive settings screen and background receiver. */
object DriveBackupSettings {
    const val PREFS_NAME = "almutabasir_drive_backup"
    const val ACTION_RUN_BACKUP = "io.github.almutabasir.action.RUN_DRIVE_BACKUP"
    const val ACCOUNT_TYPE = "com.google"
    const val TOKEN_TYPE = "oauth2:https://www.googleapis.com/auth/drive.file"
    private const val SECRET_PREFS = "almutabasir_drive_backup_secrets"
    private const val SECRET_KEY = "scheduled_passphrase"
    private const val KEYSTORE_ALIAS = "io.github.almutabasir.app.drive-backup-passphrase.v1"

    enum class Frequency { OFF, DAILY, WEEKLY, MONTHLY }

    fun account(context: Context): String? = prefs(context).getString("account", null)
    fun setAccount(context: Context, account: String?) {
        prefs(context).edit().apply {
            if (account.isNullOrBlank()) remove("account") else putString("account", account)
        }.apply()
    }

    fun frequency(context: Context): Frequency = runCatching {
        Frequency.valueOf(prefs(context).getString("frequency", "OFF") ?: "OFF")
    }.getOrDefault(Frequency.OFF)

    fun setFrequency(context: Context, value: Frequency) {
        prefs(context).edit().putString("frequency", value.name).apply()
    }

    fun hour(context: Context): Int = prefs(context).getInt("hour", 3).coerceIn(0, 23)
    fun minute(context: Context): Int = prefs(context).getInt("minute", 0).coerceIn(0, 59)
    fun setTime(context: Context, hour: Int, minute: Int) {
        prefs(context).edit().putInt("hour", hour.coerceIn(0, 23))
            .putInt("minute", minute.coerceIn(0, 59)).apply()
    }

    /** Store only authenticated ciphertext; never falls back to plaintext preferences. */
    fun setScheduledPassphrase(context: Context, value: String) {
        require(value.isNotBlank())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs(context).edit().putString(
            SECRET_KEY,
            Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP),
        ).apply()
    }

    fun scheduledPassphrase(context: Context): String? {
        val encoded = prefs(context).getString(SECRET_KEY, null) ?: return null
        return runCatching {
            val packed = Base64.decode(encoded, Base64.NO_WRAP)
            require(packed.size > 12)
            val iv = packed.copyOfRange(0, 12)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            cipher.doFinal(packed.copyOfRange(12, packed.size)).toString(Charsets.UTF_8)
        }.getOrNull()
    }

    fun clearScheduledPassphrase(context: Context) {
        prefs(context).edit().remove(SECRET_KEY).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }
}

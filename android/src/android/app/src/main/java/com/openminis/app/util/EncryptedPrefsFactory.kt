package com.openminis.app.util

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * T-android-keystore-aead-fail: self-healing wrapper around
 * [EncryptedSharedPreferences.create].
 *
 * The default flow throws `AEADBadTagException` (wrapped as
 * `GeneralSecurityException`) on launch when the AndroidKeystore master
 * key can no longer decrypt the Tink keyset blob — observed on Samsung
 * One UI / Android 16 after backup-restore or biometric re-enroll. The
 * exception bubbles to the main thread and the app dies in a relaunch
 * loop because every cold start hits the same lazy init.
 *
 * Strategy:
 *  1. Try normal creation, then retry once without deleting any persisted data.
 *  2. Callers handling credentials can disable plaintext fallback and receive
 *     an exception instead. A failed encrypted store must never erase shared
 *     AndroidKeyStore/Tink state or silently downgrade a credential to plaintext.
 *  3. The legacy fallback remains opt-in for existing non-provider consumers
 *     until their own storage contracts can be migrated independently.
 */
object EncryptedPrefsFactory {
    private const val TAG = "EncryptedPrefsFactory"

    fun safeCreate(
        context: Context,
        fileName: String,
        allowPlainTextFallback: Boolean = true,
    ): SharedPreferences = safeCreate(context, fileName, allowPlainTextFallback) {
        build(context, fileName)
    }

    /** Injectable builder seam keeps failure handling testable without Android Keystore. */
    internal fun safeCreate(
        context: Context,
        fileName: String,
        allowPlainTextFallback: Boolean,
        createEncryptedPrefs: () -> SharedPreferences,
    ): SharedPreferences {
        try {
            return createEncryptedPrefs()
        } catch (first: Exception) {
            Log.w(TAG, "first encrypted create($fileName) failed (${first.javaClass.simpleName})")
        }

        // Retry without deleting the encrypted XML, the shared Tink keyset file,
        // or the shared master-key alias. A single store's failure must not
        // invalidate credentials owned by every other encrypted store.
        try {
            return createEncryptedPrefs()
        } catch (second: Exception) {
            Log.e(TAG, "retry encrypted create($fileName) failed (${second.javaClass.simpleName})")
            if (!allowPlainTextFallback) {
                throw IllegalStateException("Encrypted preferences unavailable for $fileName", second)
            }
        }

        Log.w(TAG, "falling back to plain SharedPreferences for $fileName")
        return context.getSharedPreferences("${fileName}_plain_fallback", Context.MODE_PRIVATE)
    }

    private fun build(context: Context, fileName: String): SharedPreferences {
        val masterKey = MasterKey.Builder(context, MasterKey.DEFAULT_MASTER_KEY_ALIAS)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            fileName,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }
}

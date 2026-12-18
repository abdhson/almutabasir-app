package com.openminis.app.backup.drive

import android.accounts.Account
import android.accounts.AccountManager
import android.accounts.AccountManagerCallback
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.TextView

/** Uses Android's account chooser and Google authenticator; no account-list permission is requested. */
class GoogleDriveConnectActivity : Activity() {
    private val manager by lazy { AccountManager.get(this) }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var pendingAccount: Account? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(com.openminis.app.R.string.drive_connect_title)
        setContentView(TextView(this).apply {
            text = getString(com.openminis.app.R.string.drive_connect_progress)
            textSize = 16f
            setPadding(32, 48, 32, 48)
        })
        val chooser = AccountManager.newChooseAccountIntent(
            null,
            null,
            arrayOf(DriveBackupSettings.ACCOUNT_TYPE),
            null,
            null,
            null,
            null,
        )
        startActivityForResult(chooser, REQUEST_CHOOSE_ACCOUNT)
    }

    @Deprecated("The AccountManager chooser returns through this compatibility callback.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQUEST_CHOOSE_ACCOUNT -> {
                if (resultCode != RESULT_OK) return finishWithError(getString(com.openminis.app.R.string.drive_connect_failed))
                val name = data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
                    ?: return finishWithError(getString(com.openminis.app.R.string.drive_connect_failed))
                val type = data.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE)
                    ?: DriveBackupSettings.ACCOUNT_TYPE
                if (type != DriveBackupSettings.ACCOUNT_TYPE) {
                    return finishWithError(getString(com.openminis.app.R.string.drive_connect_failed))
                }
                pendingAccount = Account(name, type)
                requestToken()
            }
            REQUEST_AUTHENTICATOR -> {
                if (resultCode != RESULT_OK) finishWithError(getString(com.openminis.app.R.string.drive_connect_failed))
                else requestToken()
            }
        }
    }

    private fun requestToken() {
        val account = pendingAccount ?: return finishWithError(getString(com.openminis.app.R.string.drive_connect_failed))
        manager.getAuthToken(
            account,
            DriveBackupSettings.TOKEN_TYPE,
            true,
            AccountManagerCallback { future ->
                try {
                    val result = future.result
                    val token = result.getString(AccountManager.KEY_AUTHTOKEN)
                    if (!token.isNullOrBlank()) {
                        // Tokens stay in AccountManager; only the selected account identity is kept.
                        DriveBackupSettings.setAccount(this, account.name)
                        setResult(RESULT_OK, Intent().putExtra(EXTRA_ACCOUNT, account.name))
                        finish()
                    } else {
                        @Suppress("DEPRECATION")
                        val consent = result.getParcelable<Intent>(AccountManager.KEY_INTENT)
                        if (consent != null) startActivityForResult(consent, REQUEST_AUTHENTICATOR)
                        else finishWithError(
                            result.getString(AccountManager.KEY_ERROR_MESSAGE)
                                ?: getString(com.openminis.app.R.string.drive_connect_failed),
                        )
                    }
                } catch (error: Exception) {
                    finishWithError(error.localizedMessage ?: getString(com.openminis.app.R.string.drive_connect_failed))
                }
            },
            mainHandler,
        )
    }

    private fun finishWithError(message: String) {
        setResult(RESULT_CANCELED, Intent().putExtra(EXTRA_ERROR, message))
        finish()
    }

    companion object {
        private const val REQUEST_CHOOSE_ACCOUNT = 731
        private const val REQUEST_AUTHENTICATOR = 732
        const val EXTRA_ACCOUNT = "com.openminis.app.backup.drive.ACCOUNT"
        const val EXTRA_ERROR = "com.openminis.app.backup.drive.ERROR"
    }
}

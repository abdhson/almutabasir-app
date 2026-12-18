package com.openminis.app.backup.drive

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Minimal Google Drive v3 client. Tokens are requested from AccountManager and never persisted here. */
object GoogleDriveBackupClient {
    data class DriveFile(val id: String, val name: String, val createdTime: String)

    fun upload(context: Context, accountName: String, file: File): DriveFile {
        require(file.isFile) { "Backup package is missing." }
        val boundary = "almutabasir-${System.nanoTime()}"
        val name = "almutabasir-backup-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.almutabasirbak"
        val metadata = JSONObject().put("name", name).put("mimeType", "application/zip")
            .put("description", "Encrypted Almutabasir backup package")
        val connection = open(
            context,
            accountName,
            URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id,name,createdTime"),
            "POST",
        )
        connection.setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
        connection.doOutput = true
        connection.setChunkedStreamingMode(256 * 1024)
        try {
            connection.outputStream.buffered().use { out ->
                out.write("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n".toByteArray())
                out.write(metadata.toString().toByteArray(Charsets.UTF_8))
                out.write("\r\n--$boundary\r\nContent-Type: application/zip\r\n\r\n".toByteArray())
                file.inputStream().buffered().use { it.copyTo(out, 256 * 1024) }
                out.write("\r\n--$boundary--\r\n".toByteArray())
            }
            val response = response(connection)
            return DriveFile(response.getString("id"), response.optString("name", name), response.optString("createdTime"))
        } finally {
            connection.disconnect()
        }
    }

    fun latest(context: Context, accountName: String): DriveFile? {
        val query = "trashed = false and (name contains '.almutabasirbak' or name contains '.almutabasir.enc')"
        val url = URL("https://www.googleapis.com/drive/v3/files?q=${encode(query)}&orderBy=createdTime desc&pageSize=100&fields=files(id,name,createdTime)")
        val connection = open(context, accountName, url, "GET")
        return try {
            val files = response(connection).optJSONArray("files") ?: return null
            if (files.length() == 0) return null
            val item = files.getJSONObject(0)
            DriveFile(item.getString("id"), item.optString("name"), item.optString("createdTime"))
        } finally {
            connection.disconnect()
        }
    }

    fun download(context: Context, accountName: String, id: String, destination: File) {
        val connection = open(
            context,
            accountName,
            URL("https://www.googleapis.com/drive/v3/files/${Uri.encode(id)}?alt=media"),
            "GET",
        )
        try {
            ensureSuccess(connection)
            destination.parentFile?.mkdirs()
            connection.inputStream.buffered().use { input ->
                destination.outputStream().buffered().use { output -> input.copyTo(output, 256 * 1024) }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun open(context: Context, accountName: String, url: URL, method: String): HttpURLConnection {
        val token = accessToken(context, accountName)
        return (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 30_000
            readTimeout = 300_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
        }
    }

    private fun accessToken(context: Context, accountName: String): String {
        val manager = AccountManager.get(context.applicationContext)
        val account = Account(accountName, DriveBackupSettings.ACCOUNT_TYPE)
        val bundle = manager.getAuthToken(
            account,
            DriveBackupSettings.TOKEN_TYPE,
            null,
            false,
            null,
            null,
        ).result
        val token = bundle.getString(AccountManager.KEY_AUTHTOKEN)
        if (token.isNullOrBlank()) {
            if (bundle.containsKey(AccountManager.KEY_INTENT)) {
                throw IOException("Google Drive authorization expired. Reconnect the Google account in Backup & Restore settings.")
            }
            throw IOException(bundle.getString(AccountManager.KEY_ERROR_MESSAGE) ?: "Could not obtain a Google Drive access token.")
        }
        return token
    }

    private fun response(connection: HttpURLConnection): JSONObject {
        ensureSuccess(connection)
        return JSONObject(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
    }

    private fun ensureSuccess(connection: HttpURLConnection) {
        val code = connection.responseCode
        if (code in 200..299) return
        val body = runCatching {
            connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull().orEmpty()
        if (code == 401) {
            throw IOException("Google Drive authorization expired. Reconnect the Google account in Backup & Restore settings.")
        }
        throw IOException("Google Drive returned HTTP $code${body.take(500).takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()}")
    }

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())
}

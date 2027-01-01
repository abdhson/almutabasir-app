package app.phonedive

import android.content.Context
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit

class SkydiveAuthException(
    message: String,
    val accountIssue: Boolean = false,
    val trouble: SkydiveTrouble? = null,
) : Exception(message)

/**
 * ChatGPT OAuth PKCE sign-in and WebRTC SDP signaling for OpenAI Skydive (`https://chatgpt.com/realtime/sd`),
 * matching `PallavAg/mobile-dive`'s `GlideAccount` + `BrowserLogin`.
 */
class SkydiveAuth(private val prefs: Prefs) {
    companion object {
        private const val ISSUER = "https://auth.openai.com"
        private const val AUTHORIZE = "$ISSUER/oauth/authorize"
        private const val TOKEN = "$ISSUER/oauth/token"
        private const val REALTIME_SD = "https://chatgpt.com/realtime/sd"
        private const val CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann"
        private const val REDIRECT_PORT = 1455
        private const val CALLBACK_PATH = "/auth/callback"
        private const val REDIRECT_URI = "http://127.0.0.1:$REDIRECT_PORT$CALLBACK_PATH"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    private val client = Http.auth.newBuilder()
        .callTimeout(24, TimeUnit.SECONDS)
        .readTimeout(24, TimeUnit.SECONDS)
        .build()

    private fun b64url(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun sha256(s: String) = b64url(MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)))
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    suspend fun signIn(context: Context) = withContext(Dispatchers.IO) {
        val state = UUID.randomUUID().toString()
        val verifier = UUID.randomUUID().toString() + UUID.randomUUID().toString()

        val server = runCatching {
            ServerSocket(REDIRECT_PORT, 4, InetAddress.getByName("127.0.0.1"))
        }.getOrElse {
            throw SkydiveAuthException(
                "Sign-in port $REDIRECT_PORT isn't available. Close any other sign-in window and retry.",
                accountIssue = true,
            )
        }

        server.use { sock ->
            val authUrl = buildString {
                append(AUTHORIZE).append('?')
                append("response_type=code")
                append("&client_id=").append(enc(CLIENT_ID))
                append("&redirect_uri=").append(enc(REDIRECT_URI))
                append("&scope=").append(enc("openid profile email offline_access"))
                append("&state=").append(enc(state))
                append("&code_challenge=").append(enc(sha256(verifier)))
                append("&code_challenge_method=S256")
                append("&id_token_add_organizations=true")
                append("&codex_cli_simplified_flow=true")
                append("&originator=mobiledive")
            }
            withContext(Dispatchers.Main) {
                val tabs = CustomTabsIntent.Builder().setShowTitle(true).build()
                tabs.launchUrl(context, Uri.parse(authUrl))
            }
            val code = awaitCallback(sock, state)
                ?: throw SkydiveAuthException("Skydive sign-in cancelled or timed out.", accountIssue = true)
            exchange(code, verifier)
        }
    }

    fun signOut() {
        prefs.clearSkydiveTokens()
    }

    private fun awaitCallback(server: ServerSocket, expectedState: String): String? {
        server.soTimeout = 180_000
        while (true) {
            val conn = runCatching { server.accept() }.getOrNull() ?: return null
            conn.use { s ->
                s.soTimeout = 5000
                val reader = s.getInputStream().bufferedReader()
                val reqLine = reader.readLine() ?: return@use
                var hostOk = false
                while (true) {
                    val hdr = reader.readLine() ?: break
                    if (hdr.isEmpty()) break
                    if (hdr.equals("host: 127.0.0.1:$REDIRECT_PORT", ignoreCase = true)) hostOk = true
                }
                val parts = reqLine.split(' ')
                if (parts.size < 2 || parts[0] != "GET" || !hostOk) return@use
                val target = parts[1]
                val qIdx = target.indexOf('?')
                val path = if (qIdx >= 0) target.substring(0, qIdx) else target
                if (path != CALLBACK_PATH) return@use
                val query = if (qIdx >= 0) target.substring(qIdx + 1) else ""
                val params = query.split('&').mapNotNull { kv ->
                    val eq = kv.indexOf('=')
                    if (eq <= 0) null
                    else URLDecoder.decode(kv.substring(0, eq), "UTF-8") to URLDecoder.decode(kv.substring(eq + 1), "UTF-8")
                }.toMap()
                if (params["state"] != expectedState) return@use
                val html = "<html><body style='background:#090C12;color:#fff;font-family:sans-serif;text-align:center;padding:60px'><h2>Skydive connected!</h2><p>You can return to PhoneDive now.</p></body></html>"
                val resp = "HTTP/1.1 200 OK\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\nContent-Length: ${html.toByteArray().size}\r\n\r\n$html"
                runCatching {
                    s.getOutputStream().write(resp.toByteArray())
                    s.getOutputStream().flush()
                }
                val code = params["code"]
                return if (!code.isNullOrEmpty()) code else null
            }
        }
    }

    private fun exchange(code: String, verifier: String) {
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("redirect_uri", REDIRECT_URI)
            .add("client_id", CLIENT_ID)
            .add("code_verifier", verifier)
            .build()
        val req = Request.Builder().url(TOKEN).post(form).build()
        client.newCall(req).execute().use { resp ->
            val raw = (resp.body?.string() ?: "")
            if (resp.code != 200) {
                throw SkydiveAuthException("Skydive sign-in failed (HTTP ${resp.code}).", accountIssue = true)
            }
            val json = JSONObject(raw)
            val access = json.optString("access_token", "")
            if (access.isEmpty()) throw SkydiveAuthException("OpenAI did not complete Skydive sign-in.", accountIssue = true)
            val accountId = extractAccountId(json.optString("id_token", ""))
            save(json, access, accountId, preserveRefresh = false)
        }
    }

    private fun extractAccountId(idToken: String): String? {
        val parts = idToken.split('.')
        if (parts.size != 3) return null
        return runCatching {
            val decoded = String(Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8)
            JSONObject(decoded).optJSONObject("https://api.openai.com/auth")
                ?.optString("chatgpt_account_id", "")?.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun save(json: JSONObject, access: String, accountId: String?, preserveRefresh: Boolean) {
        prefs.skydiveAccessToken = access
        val rt = json.optString("refresh_token", "")
        if (rt.isNotEmpty()) prefs.skydiveRefreshToken = rt
        else if (!preserveRefresh) prefs.skydiveRefreshToken = null
        if (!accountId.isNullOrEmpty()) prefs.skydiveAccountId = accountId
        val exp = json.optLong("expires_in", 3600L).coerceAtLeast(60L)
        prefs.skydiveExpiresAt = System.currentTimeMillis() + exp * 1000L
    }

    private fun renew() {
        val refresh = prefs.skydiveRefreshToken
        if (refresh.isNullOrBlank()) {
            signOut()
            throw SkydiveAuthException("Your Skydive sign-in expired. Connect ChatGPT again.", accountIssue = true)
        }
        val payload = JSONObject()
            .put("grant_type", "refresh_token")
            .put("client_id", CLIENT_ID)
            .put("refresh_token", refresh)
            .toString()
        val req = Request.Builder()
            .url(TOKEN)
            .post(payload.toRequestBody(JSON_MEDIA))
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = (resp.body?.string() ?: "")
            if (resp.code == 400 || resp.code == 401) {
                signOut()
                throw SkydiveAuthException("Your Skydive sign-in expired. Connect ChatGPT again.", accountIssue = true)
            }
            if (resp.code != 200) {
                throw SkydiveAuthException("Couldn't renew your Skydive sign-in (HTTP ${resp.code}).", accountIssue = true)
            }
            val json = JSONObject(raw)
            val access = json.optString("access_token", "")
            if (access.isEmpty()) throw SkydiveAuthException("Couldn't renew your Skydive sign-in.", accountIssue = true)
            save(json, access, prefs.skydiveAccountId, preserveRefresh = true)
        }
    }

    suspend fun answer(
        sdp: String,
        width: Int,
        height: Int,
        earlier: String? = null,
        aloud: Boolean = false,
        languageMode: String = "en",
    ): String = withContext(Dispatchers.IO) {
        if (prefs.skydiveExpiresAt > 0L && prefs.skydiveExpiresAt - System.currentTimeMillis() < 90_000L) {
            renew()
        }
        val access = prefs.skydiveAccessToken
            ?: throw SkydiveAuthException("Connect your ChatGPT account under Skydive in Settings first.", accountIssue = true)

        val computer = JSONObject()
            .put("platform", "macos")
            .put("reasoning_effort", "low")
            .put("command_extensions", JSONArray().put("hangup"))
            .put("drawing", JSONObject().put("supported", JSONArray().put("ink").put("annotations.clear")))
            .put("previews", JSONArray().put("label_text"))
            .put(
                "timing",
                JSONObject()
                    .put("sleep_mode", "relative")
                    .put("client_monotonic", true)
                    .put("client_action_freshness", true),
            )
        val instructions = SkydiveInstructions.build(
            width = width,
            height = height,
            deviceLabel = "Android phone",
            earlier = earlier,
            aloud = aloud,
            languageMode = languageMode,
            yoloMode = prefs.yoloMode,
        )
        val body = JSONObject()
            .put(
                "session",
                JSONObject()
                    .put("type", "skydive")
                    .put("computer", computer)
                    .put("context", instructions),
            )
            .put(
                "transport",
                JSONObject()
                    .put("type", "webrtc")
                    .put("dcid", 0)
                    .put("sdp", sdp),
            )
            .toString()

        fun buildRequest(token: String): Request = Request.Builder()
            .url(REALTIME_SD)
            .post(body.toRequestBody(JSON_MEDIA))
            .header("Authorization", "Bearer $token")
            .header("User-Agent", "MobileDive/1.0 (Android) SkydiveEvents/1")
            .header("originator", "mobiledive")
            .apply {
                prefs.skydiveAccountId?.takeIf { it.isNotEmpty() }?.let { header("ChatGPT-Account-Id", it) }
            }
            .build()

        var code: Int
        var raw: String
        client.newCall(buildRequest(access)).execute().use { resp ->
            code = resp.code
            raw = (resp.body?.string() ?: "")
        }
        if (code == 401) {
            renew()
            val renewed = prefs.skydiveAccessToken
                ?: throw SkydiveAuthException("Sign in to Skydive again.", accountIssue = true)
            client.newCall(buildRequest(renewed)).execute().use { resp ->
                code = resp.code
                raw = (resp.body?.string() ?: "")
            }
        }

        if (code == 200 || code == 201) {
            val answer = runCatching {
                JSONObject(raw).optJSONObject("transport")?.optString("sdp", "").orEmpty()
            }.getOrDefault("")
            if (answer.isNotEmpty()) return@withContext answer
        }
        if (code in 500..599) {
            throw SkydiveAuthException("Skydive isn't available right now (HTTP $code). Try again.")
        }
        val event = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
        val trouble = SkydiveTrouble.parse(event, status = code)
        throw SkydiveAuthException(trouble.userMessage, accountIssue = trouble.kind == SkydiveTrouble.Kind.ACCESS, trouble = trouble)
    }
}

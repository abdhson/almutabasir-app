package app.phonedive

import android.content.Context
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.concurrent.TimeUnit

data class ChatGptModelInfo(
    val id: String,
    val name: String,
    val efforts: List<String>,
    val defaultEffort: String?,
    val description: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("efforts", JSONArray(efforts))
        .put("default", defaultEffort ?: "").put("description", description)

    companion object {
        /** The reasoning levels of the Responses API, for a model that does not list its own. */
        val STANDARD_EFFORTS = listOf("low", "medium", "high")

        fun listFromJson(raw: String): List<ChatGptModelInfo> = runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val e = o.optJSONArray("efforts")
                ChatGptModelInfo(
                    o.getString("id"),
                    o.optString("name").ifEmpty { o.getString("id") },
                    if (e == null) emptyList() else (0 until e.length()).map { e.getString(it) },
                    o.optString("default").ifEmpty { null },
                    o.optString("description"),
                )
            }
        }.getOrDefault(emptyList())

        fun listToJson(models: List<ChatGptModelInfo>): String =
            JSONArray().apply { models.forEach { put(it.toJson()) } }.toString()
    }
}

/**
 * OpenAI Sign in with ChatGPT (SIWC) PKCE OAuth.
 * Uses `chatgpt.tokens.use.direct` against the public Responses API (`POST /v1/responses`),
 * drawing from the user's own ChatGPT Plus/Pro/Business unified token pool with `store: false`.
 */
class ChatGptAuth(private val prefs: Prefs) {
    companion object {
        private const val ISSUER = "https://auth.openai.com"
        private const val AUTHORIZE = "$ISSUER/api/accounts/authorize"
        private const val TOKEN = "$ISSUER/api/accounts/oauth/token"
        private const val REVOKE = "$ISSUER/api/accounts/oauth/revoke"
        private const val JWKS = "$ISSUER/.well-known/jwks.json"
        private const val RESOURCE = "https://api.openai.com/v1"
        /** Efficient model for visual understanding and computer use (OpenAI catalog, Dec 2026). */
        const val DEFAULT_MODEL = "gpt-6.1-terra"
        private const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
        private const val DYNAMIC_CLIENT = "dynamic_agent_client"
        private const val CALLBACK_PATH = "/auth/callback"
    }

    private fun b64url(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun randomToken() = b64url(ByteArray(32).also { SecureRandom().nextBytes(it) })
    private fun sha256(s: String) = b64url(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /**
     * Launches Chrome Custom Tabs for official ChatGPT sign-in, waits on 127.0.0.1 callback,
     * exchanges PKCE code, verifies RS256 id_token via JWKS, stores encrypted tokens, and loads models.
     */
    suspend fun signIn(context: Context, newAccount: Boolean = false): List<ChatGptModelInfo> = withContext(Dispatchers.IO) {
        val verifier = randomToken()
        val nonce = randomToken()
        val state = randomToken()
        val previousClient = if (newAccount) null else prefs.chatGptPendingClient ?: prefs.chatGptClientId
        val hostId = prefs.chatGptHostId

        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val callback = "http://127.0.0.1:${server.localPort}$CALLBACK_PATH"
            val authUrl = buildString {
                append(AUTHORIZE).append('?')
                append("response_type=code")
                append("&state=").append(enc(state))
                append("&code_challenge=").append(enc(sha256(verifier)))
                append("&code_challenge_method=S256")
                append("&redirect_uri=").append(enc(callback))
                append("&nonce=").append(enc(nonce))
                append("&scope=").append(enc("openid profile email offline_access resource.invoke $PLAN_SCOPE"))
                append("&client_id=").append(enc(previousClient ?: DYNAMIC_CLIENT))
                append("&resource=").append(enc(RESOURCE))
                append("&ext_agent_host_id=").append(enc(hostId))
                if (previousClient == null) append("&agent_name_hint=ALMUTABASIR")
            }

            withContext(Dispatchers.Main) {
                val tabs = CustomTabsIntent.Builder().setShowTitle(true).build()
                tabs.launchUrl(context, Uri.parse(authUrl))
            }

            val (code, issuedClient) = awaitCallback(server, state)
                ?: throw PlannerError("Sign-in cancelled or timed out")

            val client = (issuedClient ?: previousClient)
                ?.takeIf { it.isNotBlank() && it != DYNAMIC_CLIENT }
                ?: throw PlannerError("ChatGPT did not return an OAuth client ID")
            if (previousClient == null) prefs.chatGptPendingClient = client

            val tokenBody = FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("code_verifier", verifier)
                .add("client_id", client)
                .add("redirect_uri", callback)
                .add("resource", RESOURCE)
                .build()
            val tokenJson = postForm(TOKEN, tokenBody)
            val scopes = tokenJson.optString("scope").split(' ')
            if (PLAN_SCOPE !in scopes) throw PlannerError("Plan token-sharing permission was not granted")

            val idToken = tokenJson.optString("id_token")
            if (idToken.isNotBlank()) {
                val subject = verifyIdToken(idToken, client, nonce)
                if (prefs.chatGptClientId == client && prefs.chatGptSubjectHash != null && prefs.chatGptSubjectHash != subject) {
                    throw PlannerError("Signed in with a different ChatGPT account; use Switch Account")
                }
                prefs.chatGptSubjectHash = subject
            }

            saveTokens(client, tokenJson)
            prefs.chatGptPendingClient = null
            prefs.chatGptClientId = client

            storeModels(fetchModels())
        }
    }

    /** Returns a valid bearer token, transparently refreshing if within 45s of expiry. */
    @Synchronized
    fun bearerToken(): String {
        val current = prefs.chatGptAccessToken
        val client = prefs.chatGptClientId
        if (current.isNullOrBlank() || client.isNullOrBlank()) throw PlannerError("Sign in with ChatGPT in ALMUTABASIR first")
        val now = System.currentTimeMillis() / 1000
        if (now + 45 < prefs.chatGptExpiresAt) return current

        val refresh = prefs.chatGptRefreshToken ?: throw PlannerError("ChatGPT session expired — sign in again")
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", refresh)
            .add("client_id", client)
            .add("resource", RESOURCE)
            .build()
        val json = try {
            postForm(TOKEN, form)
        } catch (e: Exception) {
            prefs.clearChatGptTokens()
            throw PlannerError("ChatGPT token refresh failed — sign in again")
        }
        saveTokens(client, json)
        return prefs.chatGptAccessToken ?: throw PlannerError("ChatGPT token missing")
    }

    /** Dynamic catalog required by OpenAI SIWC guidelines (`visibility == "list"`). */
    /** Fetches the model list again and stores it. Returns the new list. */
    suspend fun refreshModels(): List<ChatGptModelInfo> = withContext(Dispatchers.IO) { storeModels(fetchModels()) }

    private fun storeModels(models: List<ChatGptModelInfo>): List<ChatGptModelInfo> {
        if (models.isEmpty()) return models
        prefs.chatGptModelsJson = ChatGptModelInfo.listToJson(models)
        prefs.chatGptModelsCache = models.joinToString(",") { it.id }
        if (models.none { it.id == prefs.chatGptModel }) {
            prefs.chatGptModel = (models.firstOrNull { it.id == DEFAULT_MODEL } ?: models.first()).id
        }
        return models
    }

    fun fetchModels(): List<ChatGptModelInfo> {
        val token = bearerToken()
        val req = Request.Builder()
            .url("$RESOURCE/models")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .build()
        Http.auth.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw PlannerError("Models list HTTP ${res.code}")
            val raw = res.body?.string() ?: throw PlannerError("Empty model catalog")
            val obj = JSONObject(raw)
            val arr = obj.optJSONArray("models") ?: obj.optJSONArray("data") ?: return emptyList()
            val out = ArrayList<Pair<Int, ChatGptModelInfo>>()
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                if (m.has("visibility") && m.optString("visibility") != "list") continue
                val slug = m.optString("slug")
                val id = slug.ifEmpty { m.optString("id") }
                if (id.isBlank()) continue
                // A plain API catalog also lists image, audio and embedding models: keep only chat models.
                if (slug.isEmpty() && !(id.startsWith("gpt-") || id.matches(Regex("^o\\d.*")))) continue
                val name = m.optString("display_name").ifEmpty { id }
                val levels = m.optJSONArray("supported_reasoning_levels") ?: m.optJSONArray("supported_reasoning_efforts")
                val efforts = if (levels == null) emptyList() else (0 until levels.length()).mapNotNull {
                    (levels.optJSONObject(it)?.optString("effort") ?: levels.optString(it)).ifBlank { null }
                }
                val def = m.optString("default_reasoning_level").ifEmpty { m.optString("default_reasoning_effort") }
                    .ifEmpty { null }
                val prio = if (m.has("priority")) m.optInt("priority") else 1000 + i
                out += prio to ChatGptModelInfo(id, name, efforts, def, m.optString("description"))
            }
            return out.sortedBy { it.first }.map { it.second }.distinctBy { it.id }
        }
    }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        val refresh = prefs.chatGptRefreshToken
        val client = prefs.chatGptClientId
        prefs.clearChatGptTokens()
        if (!refresh.isNullOrBlank() && !client.isNullOrBlank()) {
            runCatching {
                val form = FormBody.Builder()
                    .add("token", refresh)
                    .add("token_type_hint", "refresh_token")
                    .add("client_id", client)
                    .build()
                postForm(REVOKE, form)
            }
        }
    }

    private fun saveTokens(client: String, json: JSONObject) {
        val at = json.optString("access_token").takeIf { it.isNotBlank() }
            ?: throw PlannerError("Missing access_token")
        val rt = json.optString("refresh_token").takeIf { it.isNotBlank() }
        val exp = json.optLong("expires_in", 3600L).coerceIn(60L, 86400L)
        prefs.chatGptAccessToken = at
        if (rt != null) prefs.chatGptRefreshToken = rt
        prefs.chatGptExpiresAt = System.currentTimeMillis() / 1000 + exp
    }

    private fun postForm(url: String, body: FormBody): JSONObject {
        val req = Request.Builder().url(url).post(body).header("Accept", "application/json").build()
        Http.auth.newCall(req).execute().use { res ->
            val txt = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw PlannerError("Auth HTTP ${res.code}: ${txt.take(200)}")
            return if (txt.isBlank()) JSONObject() else JSONObject(txt)
        }
    }

    private fun verifyIdToken(jwt: String, client: String, nonce: String): String {
        val parts = jwt.split('.')
        require(parts.size == 3) { "Malformed id_token" }
        fun dec(s: String) = Base64.getUrlDecoder().decode(s)
        val header = JSONObject(String(dec(parts[0])))
        require(header.optString("alg") == "RS256")
        val kid = header.optString("kid")
        val jwksRaw = Http.auth.newCall(Request.Builder().url(JWKS).build()).execute().use { it.body?.string().orEmpty() }
        val keys = JSONObject(jwksRaw).getJSONArray("keys")
        val key = (0 until keys.length()).map { keys.getJSONObject(it) }.firstOrNull { it.optString("kid") == kid }
            ?: throw PlannerError("Matching JWKS key not found")
        val spec = RSAPublicKeySpec(BigInteger(1, dec(key.getString("n"))), BigInteger(1, dec(key.getString("e"))))
        val sig = Signature.getInstance("SHA256withRSA")
        sig.initVerify(KeyFactory.getInstance("RSA").generatePublic(spec))
        sig.update("${parts[0]}.${parts[1]}".toByteArray())
        require(sig.verify(dec(parts[2]))) { "Invalid id_token signature" }
        val claims = JSONObject(String(dec(parts[1])))
        require(claims.optString("iss") == ISSUER && claims.optString("nonce") == nonce)
        val now = System.currentTimeMillis() / 1000
        require(claims.optLong("exp") > now)
        return sha256(claims.getString("sub"))
    }

    private fun awaitCallback(server: ServerSocket, expectedState: String): Pair<String, String?>? {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(150)
        while (!server.isClosed) {
            val rem = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (rem <= 0) return null
            server.soTimeout = rem.toInt()
            server.accept().use { peer ->
                peer.soTimeout = 2000
                val line = peer.getInputStream().bufferedReader().readLine() ?: return@use
                if (!line.startsWith("GET $CALLBACK_PATH?")) return@use
                val query = line.removePrefix("GET ").substringBefore(' ').substringAfter('?', "")
                val params = HashMap<String, String>()
                for (pair in query.split('&')) {
                    if (pair.isEmpty()) continue
                    params[URLDecoder.decode(pair.substringBefore('='), "UTF-8")] =
                        URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
                }
                val html = "<html><body style='background:#0b0f17;color:#fff;font-family:sans-serif;text-align:center;padding:60px'>" +
                    "<h2>ALMUTABASIR connected!</h2><p>You can return to ALMUTABASIR now.</p></body></html>"
                val bytes = html.toByteArray()
                val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\n" +
                    "Connection: close\r\nContent-Length: ${bytes.size}\r\n\r\n"
                runCatching { peer.getOutputStream().write(resp.toByteArray() + bytes) }
                if (params["state"] != expectedState || params.containsKey("error")) return null
                val code = params["code"]?.takeIf { it.isNotBlank() } ?: return null
                return code to params["client_id"]
            }
        }
        return null
    }
}

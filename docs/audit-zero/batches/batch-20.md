# Batch 20 — OAuth وMCP والتشفير والخدمات والمشاركة

## النطاق وطريقة الفحص

قُرئت بالكامل ملفات الإنتاج `OAuthRedirectActivity.kt` (1–60)، `OAuthCallbackServer.kt` (1–155)، `MCPOAuthController.kt` (1–206)، `MCPRepository.kt` (1–487)، `BackupCrypto.kt` (1–317)، `AgentForegroundService.kt` (1–1090)، `ShareReceiverActivity.kt` (1–410)، `MCPOAuthStore.kt` (1–91)، `McpPkce.kt` (1–102)، `ScheduledTaskAlarmReceiver.kt` (1–131)، `MinisNotificationListenerService.kt` (1–130)، `MinisDocumentsProvider.kt` (1–224)، و`AndroidManifest.xml` (1–635). روجعت نطاقات callers في إعدادات MCP، `MCPOAuthConfig`, مخزن OAuth، `SessionActivityTracker`, `MainActivity`, `ShareCoordinator`, واستيراد الحزم. لم أفتح `AppDatabase.kt` أو `provider.db` أو `RiskGate.kt` أو `BrowserGuard.kt`، ولم أراجع P4 أو iOS أو lame.

لم أكرر ملاحظة قبول OAuth callback بلا `state` في `MCPOAuthController` لأنها النمط نفسه المسجل سابقاً في F-001؛ النتائج أدناه مستقلة عنه.

## F-078 — Medium — confirmed — خادم callback المحلي يربط wildcard بدل loopback

**المراجع:** `OAuthCallbackServer.kt:42-64,100-121`; يستخدمه `MCPOAuthController.kt:81-91` لتدفق loopback.

```kotlin
                val portsToTry = listOf(port) + fallbackPorts
                var bound = false
                for (p in portsToTry) {
                    try {
                        serverSocket = ServerSocket(p)
                        boundPort = p
                        bound = true
                        break
                    } catch (e: java.net.BindException) {
                        Log.w(TAG, "Port $p in use, trying next...")
                    }
                }
                if (!bound) {
                    Log.e(TAG, "All ports unavailable: $portsToTry")
                    return@Thread
                }
                Log.d(TAG, "Listening on port $boundPort")
                while (running) {
                    val socket = serverSocket?.accept() ?: break
                    try {
                        val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                        val requestLine = reader.readLine() ?: continue
                        Log.d(TAG, "Request: $requestLine")
```

```kotlin
                        val code = params["code"]
                        val state = params["state"]

                        // Send response
                        val html = "<html><body><h1>Authorization complete</h1><p>You can close this tab.</p><script>window.close()</script></body></html>"
                        val response = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${html.length}\r\nConnection: close\r\n\r\n$html"
                        socket.getOutputStream().write(response.toByteArray())
                        socket.close()

                        if (code != null) {
                            onCode(code, state)
                            stop()
                            return@Thread
                        }
```

**الأثر والشروط:** `ServerSocket(port)` دون عنوان محلي يربط wildcard interfaces، بينما يستقبل listener أول callback يحوي `code` ثم يوقف نفسه. إذا كان المنفذ reachable على الشبكة المحلية، يستطيع peer محلي إرسال callback مبكر يستهلك جلسة التفويض ويؤدي إلى فشلها/إلغائها. الأثر المثبت هنا اعتراض/تعطيل تدفق login؛ لا أدعي سرقة رمز OAuth.

## F-079 — Low — confirmed — تسجيل OAuth redirect وطلب callback يكشف code/state

**المراجع:** `OAuthRedirectActivity.kt:26-50`; `OAuthCallbackServer.kt:62-64`; النشاط exported في `AndroidManifest.xml:422-436`.

```kotlin
        val uri = intent?.data
        Log.i(TAG, "OAuth redirect received: $uri")

        if (uri != null) {
            val code = uri.getQueryParameter("code")
            val state = uri.getQueryParameter("state")

            if (code != null) {
                // Forward the callback to our local server by making a local HTTP request.
                // The OAuthCallbackServer is already listening on the port.
                Thread {
                    try {
                        val port = uri.port.takeIf { it > 0 } ?: 54545
                        val localUrl = "http://127.0.0.1:$port${uri.path}?${uri.query}"
                        Log.d(TAG, "Forwarding to local server: $localUrl")
                        // nanoMuse: never through the system proxy; a VPN or proxy app would swallow the loopback request (#441).
                        val conn = java.net.URL(localUrl).openConnection(java.net.Proxy.NO_PROXY) as java.net.HttpURLConnection
                        conn.connectTimeout = 5000
```

**الأثر والشروط:** URI الكامل وسطر طلب HTTP الخام يحتويان query parameters؛ فعند احتوائهما `code` و`state` تُكتب القيم مباشرةً إلى Android logs. من يجمع سجلات الجهاز محلياً أو عبر أدوات تشخيص لديه فرصة للاطلاع على رموز مؤقتة ومعلومات الجلسة. لم أسجل هنا ثانيةً خلل قبول state المفقود.

## F-080 — Medium — confirmed — لا يُفرض HTTPS على token endpoint الخاص بـMCP OAuth

**المراجع:** `MCPOAuthConfig.kt:24-27`; `MCPOAuthController.kt:127-138`; `AndroidManifest.xml:199-200`.

```kotlin
    val isConfigured: Boolean
        get() = clientId.isNotBlank() &&
            authorizationEndpoint.isNotBlank() &&
            tokenEndpoint.isNotBlank()
```

```kotlin
        val body = buildTokenExchangeBody(
            code = code,
            redirect = redirect,
            clientId = oauth.clientId,
            verifier = verifier,
            clientSecret = MCPOAuthStore.clientSecret(context, server),
            resource = resource,
        )
        return try {
            // nanoMuse: Negotiate JSON and include invalid endpoint errors in safe failure handling.
            val request = McpOAuthTokens.request(oauth.tokenEndpoint, body)
            http.newCall(request).execute().use { resp ->
```

**الأثر والشروط:** صلاحية الإعداد تتحقق من كون endpoint غير فارغ فقط؛ ويُمرر endpoint المضبوط كما هو إلى بناء الطلب، كما يسمح إعداد التطبيق بحركة cleartext. إذا ضُبط `tokenEndpoint` إلى `http://` (يدوياً أو ضمن metadata مستوردة)، فإن تبادل الرمز قد يرسل authorization code وبيانات client، ومنها `client_secret`، دون TLS، ما يعرّضها للتنصت/التعديل على المسار. لم يظهر في caller قيد HTTPS قبل إنشاء الطلب.

## F-081 — Medium — confirmed — iterations المأخوذة من manifest غير موثوق تمر إلى PBKDF2 بلا سقف

**المراجع:** `BackupCrypto.kt:125-143,153-160`; `BackupPackageReader.kt:89-108`.

```kotlin
        return when (kdf.alg) {
            "pbkdf2-hmac-sha256" -> {
                val iterations = kdf.iterations ?: PBKDF2_ITERATIONS
                Keys(pbkdf2(passphrase, salt, iterations), namespace)
            }
            // "argon2id" would come from a future build that vendors Argon2;
            // refusing loudly is correct — see the header comment.
            else -> throw UnsupportedKDFException(kdf.alg)
        }
```

```kotlin
        val namespace = if (encryption.scheme == BackupCrypto.ALMUTABASIR_SCHEME) {
            "almutabasirbak"
        } else {
            "minisbak"
        }
        val keys = BackupCrypto.deriveKeys(passphrase, encryption.kdf, namespace)
        if (!BackupCrypto.verifierMatches(encryption.verifier, keys)) {
            keys.destroy()
            throw BackupCrypto.WrongPassphraseException()
        }
        verifyManifestAuthenticity(manifest, keys)
        return keys
```

**الأثر والشروط:** `iterations` من descriptor في manifest غير المشفر تُمرر مباشرةً إلى اشتقاق PBKDF2 قبل مقارنة verifier أو التحقق من MAC. يمكن لحزمة معدّة خصيصاً اختيار قيمة ضخمة ضمن مجال Integer فتستهلك CPU زمناً مطولاً قبل رفض كلمة المرور أو فحص سلامة الحزمة؛ أثرها DoS محلي على المستخدم الذي يحاول استعادة الملف.

## F-082 — Medium — confirmed — stream المشاركة يُنسخ بلا حد على مسار واجهة المستخدم

**المراجع:** `ShareReceiverActivity.kt:48-65,291-306`; `AndroidManifest.xml:310-393` يعلن النشاط exported لأنواع مشاركة واسعة.

```kotlin
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // nanoMuse: provider import prompts and shared content wait for authentication.
        secureSetContent { LaunchedEffect(Unit) { receiveUnlocked() } }
    }

    private fun receiveUnlocked() {
        val items = mutableListOf<PendingShare.Item>()
        try {
            when (intent?.action) {
                Intent.ACTION_SEND -> handleSingleSend(intent, items)
                Intent.ACTION_SEND_MULTIPLE -> handleMultipleSend(intent, items)
                Intent.ACTION_VIEW -> handleView(intent, items)
                else -> AppLogger.warning(TAG, "unhandled action: ${intent?.action}")
            }
        } catch (e: Throwable) {
            AppLogger.error(TAG, "extraction failed: ${e.message}")
        }
```

```kotlin
    private fun copyUriToStaging(uri: Uri, mimeType: String): String? {
        val ext = guessExtension(mimeType, uri)
        val prefix = when {
            mimeType.startsWith("image/") -> "shared-image"
            mimeType.startsWith("video/") -> "shared-video"
            else -> "shared"
        }
        val name = "$prefix-${shortId()}${if (ext.isNotEmpty()) ".$ext" else ""}"
        val dest = File(SharedShareStore.sharedFileDirectory(this), name)
        return try {
            contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { input.copyTo(it) }
            }
            name
```

**الأثر والشروط:** `LaunchedEffect` ينفذ `receiveUnlocked()` على سياق واجهة Compose، والدالة تستدعي نسخاً متزامناً إلى staging. لا يوجد حد bytes أو stream dispatcher؛ URI بطيء أو كبير (بما فيه stream يستمر طويلاً) من تطبيق مشارك يمكن أن يعلّق واجهة التطبيق/يسبب ANR، ويستهلك تخزين التطبيق بلا سقف مضبوط.

## F-083 — Medium — confirmed — إحياء START_STICKY قد يبقي FGS وwakelock بلا جلسات

**المراجع:** `AgentForegroundService.kt:179-200,203-220,276-296,663-675`; عند revival تكون tracker في العملية الجديدة ابتدائية.

```kotlin
    override fun onCreate() {
        super.onCreate()
        // Safe-mode bail-out. When CrashFrequencyDetector tripped in
        // MinisApp.onCreate, the Application skipped its lateinit init
        // for repositories — but a sticky FG service that was running
        // pre-crash will still be re-created by the system on the next
        // process spawn.
        if (com.openminis.app.crash.CrashFrequencyDetector.isSafeMode()) {
            Log.w(TAG, "safe-mode ON — skipping overlay/wake-lock bring-up")
            createNotificationChannel()
            return
        }
        createNotificationChannel()
        startTimeMs = SystemClock.elapsedRealtime()
        acquireWakeLock()
        startOverlayObserver()
        Log.d(TAG, "Service created")
    }
```

```kotlin
        val sessionCount = intent?.getIntExtra(EXTRA_SESSION_COUNT, 0) ?: 0
        val toolStatus = intent?.getStringExtra(EXTRA_TOOL_STATUS) ?: "Idle"

        val notification = buildNotification(sessionCount, toolStatus)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                foregroundServiceTypes(),
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val stopAfterSkydive = intent?.action == ACTION_STOP_SKYDIVE &&
            !SessionActivityTracker.shouldRunService()
        if (stopAfterSkydive) starts.stop { stopSelfResult(startId) }
        // nanoMuse: leaving the last chat while starting defers its stop until promotion completes.
        starts.promoted(ticket) { stopSelfResult(startId) }
        return if (stopAfterSkydive) START_NOT_STICKY else START_STICKY
```

```kotlin
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "minis:inference",
            ).apply {
                setReferenceCounted(false)
                // No timeout — release happens deterministically in onDestroy
                // when SessionActivityTracker reports zero active sessions.
                acquire()
            }
```

**الأثر والشروط:** عند إعادة إنشاء النظام للخدمة بـ`intent == null` بعد موت العملية، يعاد تعيين `SessionActivityTracker` في الذاكرة، بينما `sessionCount` يصبح صفرًا و`toolStatus` هو Idle. المسار العادي لا يوقف الخدمة عند `activeSessions` الخالية؛ يعيد `START_STICKY` ويجدد foreground notification. كما تُكتسب partial wakelock بلا timeout عند `onCreate`، فلا تتحرر حتى `onDestroy`. إذا بقيت الخدمة بعد revival بلا حدث إيقاف لاحق، يستمر foreground/wakelock بلا عمل فعلي.

## F-084 — Medium — confirmed — حذف خادم MCP لا يمسح أسرار OAuth المخزنة على ID

**المراجع:** `MCPIntegrationsScreen.kt:186-201`; `MCPRepository.kt:293-298`; `MCPOAuthStore.kt:38-39,87-90`.

```kotlin
            confirmButton = {
                MinisTextButton(onClick = {
                    mcpRepository.delete(id)
                    deleteId = null
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
```

```kotlin
    fun delete(id: String) {
        db.execSQL("DELETE FROM mcp_session_overrides WHERE mcp_id=?", arrayOf(id))
        _servers.value = _servers.value.filter { it.id != id }
        save()
        Log.i(TAG, "Deleted MCP server: $id")
    }
```

```kotlin
    /** Forget everything for a server — tokens AND client secret (server deleted). */
    fun purge(context: Context, server: String) {
        prefs(context).edit().remove(tokensKey(server)).remove(secretKey(server)).apply()
    }
```

**الأثر والشروط:** مسار الحذف من واجهة MCP يزيل config/overrides فقط ولا يستدعي `MCPOAuthStore.purge`، مع أن المخزن يحتفظ بالtokens وclient secret في مفاتيح namespaced حسب `server id`. إذا أُعيد استخدام المعرّف لخادم آخر، تبقى أسرار الخادم السابق قابلة للقراءة تحت ID نفسه، وقد تُستخدم بيانات refresh/secret مع endpoint الجديد.

## F-085 — Low — confirmed — مقتطف نص المشاركة يُسجل في diagnostics

**المراجع:** `ShareReceiverActivity.kt:235-248`; `ShareCoordinator.kt:108-129,132-133`.

```kotlin
            type == "text/plain" -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
                    ?: return
                if (text.length <= INLINE_TEXT_LIMIT) {
                    out += PendingShare.Item(PendingShare.Item.Kind.INLINE_TEXT, text)
                } else {
                    val name = "shared-text-${shortId()}.txt"
                    File(SharedShareStore.sharedFileDirectory(this), name)
                        .writeText(text, Charsets.UTF_8)
                    out += PendingShare.Item(PendingShare.Item.Kind.ATTACHMENT, name)
                }
```

```kotlin
        val items = share.items.mapIndexed { i, item ->
            val v = item.value
            val preview = v.take(DIAG_VALUE_PREVIEW).replace("\n", "\\n")
            "#$i(${item.kind.name} len=${v.length} \"$preview\"" +
                if (v.length > DIAG_VALUE_PREVIEW) "…\")" else "\")"
        }
        // ttlRemaining is measured from bufferedAtMs, matching consumeBuffer's own
        // expiry test — using share.timestampMs here would report a different
        // number than the one that actually governs the drop.
        AppLogger.info(
            TAG,
            "[XSessionDiag] share/$phase: items=${share.items.size} " +
                "shareTimestampMs=${share.timestampMs} bufferedAtMs=$bufferedAtMs now=$nowMs " +
                "ageMs=${nowMs - bufferedAtMs} ttlRemainingMs=${BUFFER_TTL_MS - (nowMs - bufferedAtMs)} " +
                "-> ${items.joinToString(" | ")}",
        )
```

**الأثر والشروط:** لكل مشاركة نصية قصيرة من نوع `INLINE_TEXT`، يسجل `ShareCoordinator` أول 100 محرف من قيمة النص ضمن رسالة diagnostics؛ `AppLogger.info` يرسلها إلى سجلات الجهاز. يمكن كشف مقتطفات حساسة إذا جُمعت السجلات محلياً أو أُرفقت بتقرير تشخيص.

## ملفات سليمة مُفحصة بالكامل

`MCPOAuthStore.kt` (المشكلة في caller المحذوف لا في وجود دالة purge)، `McpPkce.kt`, `ScheduledTaskAlarmReceiver.kt`, `MinisNotificationListenerService.kt`, `MinisDocumentsProvider.kt` (غير مسجل في manifest ولا يظهر له مسار إنتاجي حالي)، و`AndroidManifest.xml` — قُرئت كاملة ولم يظهر فيها finding مستقل جديد.

## الخلاصة

النتائج الجديدة F-078..F-085، وكلها `ChatGPT_CrossCheck = PENDING`. لم أُعد تسجيل finding state-null القديم، ولم تُعدّل ملفات تشغيلية أو قواعد بيانات، ولم يُشغّل build أو tests أو GitHub Actions.

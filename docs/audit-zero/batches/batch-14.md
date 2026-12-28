# Batch 14 — معالجات offload وصلاحيات الوصول

## النطاق وطريقة الفحص

قُرئت كاملةً: `OffloadGate.kt` (71 سطرًا)، `NotificationOffloadHandler.kt` (586)، `ContactsOffloadHandler.kt` (332)، `DeviceOffloadHandler.kt` (155)، `LocationOffloadHandler.kt` (445)، و`ModelUseOffloadHandler.kt` (1822). تتبعت التسجيل في `MinisApp.kt` واختيار handler في `NativeOffload.kt`، ومرور `sessionId` ونتائج الصلاحيات إلى handlers. كما قُرئت مواقع callers ذات الصلة في `OffloadPermissionManager.kt` و`PRootKernel.kt`؛ لم تُراجع هذه الملفات الإضافية كاملةً في هذه الدفعة.

## ملفات سليمة مُفحصة بالكامل

- `ContactsOffloadHandler.kt`: تحقق بوابة contacts ثم أذونات القراءة/الكتابة النظامية قبل العمليات؛ لم يظهر تجاوز جديد.
- `DeviceOffloadHandler.kt`: يعرض معلومات جهاز تشخيصية ضمن CLI المسجل؛ لم يظهر تسريب أو خلل مستقل جديد ضمن المسار المفحوص.
- `OffloadGate.kt`: يمرر قرارات ASK/BYPASS إلى المدير؛ سجلت مشكلة التزامن في F-062 أدناه عبر حالة التعليق المشتركة في `OffloadPermissionManager`، وليس خللاً منفصلاً في تنسيق الرد.
- `ModelUseOffloadHandler.kt`: وجدت مشكلتي احتواء/مسارات موضحتين في F-059 وF-060.
- `NotificationOffloadHandler.kt`: وجدت غياب بوابة تفويض الوكيل في مسار قراءة الإشعارات (F-061).
- `LocationOffloadHandler.kt`: وجدت إنشاء executor لا يُغلق في F-063.

## F-059 — High — confirmed — fallback إلى ملف المضيف يتجاوز رفض مسار الصورة

**الموقع:** `ModelUseOffloadHandler.kt:1622-1648`؛ الاستدعاء عند 1531-1536 وتمرير صورة الطلب عند 243-252 و384-390.

```kotlin
        // file:///abs/path → strip prefix, treat as host path; fall back
        // to resolveHostPath so bind-mounted /var/minis/* still works
        // when callers write file:///var/minis/... .
        val linuxPath = when {
            url.startsWith("file://") -> url.removePrefix("file://")
            url.startsWith("/") -> url
            else -> throw ImageInputError(
                "Unsupported image_url '$url'. Use a data: URL, file:///host/path, " +
                    "/var/minis/<scope>/<path>, or an absolute Linux path."
            )
        }
        val hostFile: File = PRootKernel.resolveHostPath(linuxPath)
            ?: File(linuxPath).takeIf { it.exists() && it.isFile }
            ?: throw ImageInputError("Image file not found at '$url'.")
        if (!hostFile.exists() || !hostFile.isFile) {
            throw ImageInputError("Image file not found at '$url' (resolved to ${hostFile.absolutePath}).")
        }
        val bytes = try {
            hostFile.readBytes()
        } catch (e: Throwable) {
            throw ImageInputError("Image file at '$url' is unreadable: ${e.message}")
        }
        return LLMMessage.ImagePart(
            data = bytes,
            mimeType = imageMimeForExtension(linuxPath),
            linuxPath = linuxPath,
        )
```

**السلسلة والأثر:** عندما يرفض `PRootKernel.resolveHostPath` مسارًا (بما فيه مسارات متراجعة)، يسمح fallback بـ`File(linuxPath)` على نظام المضيف. يمكن لاستدعاء `minis-model-use run` تضمين `image_url` مطلق أو `file://` يصل إلى ملف قابل للقراءة خارج المسارات المربوطة؛ تُقرأ بايتاته ثم تُضمّن في طلب المزوّد. يتطلب ذلك وجود الملف وإمكان قراءته، وبلوغ مسار استدعاء النموذج؛ لا يعني تجاوز صلاحيات نظام التشغيل.

## F-060 — Medium — confirmed — مسار `--output` قد يكتب خارج مجلد جلسة offload

**الموقع:** `ModelUseOffloadHandler.kt:1281-1288`؛ استعمال الناتج للكتابة عند 417-427 ولحفظ الصور عند 1208-1218.

```kotlin
     * isn't a session-scoped `/var/minis/<sub>` path.
     */
    private fun sessionScopedHostFile(linuxPath: String, sessionId: String?): File? {
        if (sessionId == null) return null
        val m = Regex("^/var/minis/(attachments|offloads|workspace|browser)(/.*)?$").find(linuxPath)
            ?: return null
        val sub = m.groupValues[1]
        val rest = m.groupValues[2].removePrefix("/")
        val base = File(context.filesDir, "minis-sessions/$sessionId/$sub")
        return if (rest.isEmpty()) base else File(base, rest)
    }
```

```kotlin
            val hostFile = sessionScopedHostFile(outputPath, sessionId)
                ?: PRootKernel.resolveHostPath(outputPath)
                ?: return NativeOffloadResult(
                    2,
                    "minis-model-use run: cannot resolve --output '$outputPath'\n",
                )
            val firstMedia = response.mediaAttachments.firstOrNull()
            val outputIsMedia = isImageExt(outputExt) || isAudioExt(outputExt) || isVideoExt(outputExt)
            if (firstMedia != null && outputIsMedia) {
                hostFile.parentFile?.mkdirs()
                hostFile.writeBytes(firstMedia.data)
```

**الأثر والشروط:** يبدأ المسار من بادئة مقبولة ثم يلحق `sessionId` وذيل المسار دون رفض `..` أو canonical containment؛ لا يتبع هذا الفرع حماية `resolveHostPath` لأن `sessionScopedHostFile` يسبقها. عند استخدام `--output` مع sessionId ومسار ذي segments متراجعة، قد تُكتب مخرجات النموذج في موقع آخر داخل صلاحيات التطبيق أو في مساحة جلسة أخرى. لا يثبت ذلك الكتابة خارج مساحة التطبيق الخاصة.

## F-061 — Medium — confirmed — قائمة الإشعارات لا تمر عبر بوابة صلاحية الوكيل

**الموقع:** `NotificationOffloadHandler.kt:69-89,447-493,515-539`؛ سجل الأداة في `OffloadPermissionManager.kt:82`.

```kotlin
    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1), booleanFlags = setOf("all"))
        // [T-offload-defaults-batch-android] Help only on explicit
        // --help/-h; no subcommand defaults to `list`.
        if (args.hasFlag("h", "help")) {
            return NativeOffloadResult(0, HELP)
        }

        return try {
            when (val sub = args.positional.firstOrNull() ?: "list") {
                "send", "schedule" -> handleSend(args)
                "clear" -> {
                    nm.cancelAll()
                    NativeOffloadResult(0, OffloadOutput.formatBody("All notifications cleared.", args) + "\n")
                }
                "list" -> handleList(args)
                "pending" -> handlePending(args)
                "cancel" -> handleCancel(args)
                "settings" -> handleSettings(args)
                else -> NativeOffloadResult(2, "android-notification: unknown subcommand '$sub'\n$HELP")
            }
```

```kotlin
            val extras = sbn.notification.extras
            val title = extras.getCharSequence("android.title")?.toString() ?: ""
            val text = extras.getCharSequence("android.text")?.toString()
                ?: extras.getCharSequence("android.bigText")?.toString()
                ?: ""
            val subText = extras.getCharSequence("android.subText")?.toString()
            val pkg = sbn.packageName ?: ""
            val appName = appNameCache.getOrPut(pkg) {
                try {
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                } catch (_: Throwable) { pkg }
            }
            val obj = JSONObject()
                .put("package", pkg)
                .put("app", appName)
                .put("title", title)
                .put("body", text)
                .put("post_time", sbn.postTime)
```

**الأثر والشروط:** بعد أن يمنح المستخدم التطبيق Notification Access النظامي، يستطيع استدعاء `android-notification list` قراءة اسم الحزمة وعنوان ومحتوى الإشعار. `handle` لا يطلب تفويضًا من `OffloadGate`؛ وفئة التسجيل SYSTEM مخفية من إعدادات التفويض العادية. هذا يزيل خطوة ASK/DENY الخاصة بالوكيل عن النصوص الحساسة التي يعرضها Android؛ يلزم وجود إشعار نشط وتفعيل وصول الإشعارات.

## F-062 — Medium — confirmed — طلب ASK_ONCE المتزامن قد يعلّق إلى غير نهاية

**الموقع:** `OffloadGate.kt:40-45`، continuation المفردة في `OffloadPermissionManager.kt:122,381-395`، وworker لكل اتصال في `NativeOffload.kt:216-233`.

```kotlin
    private fun runAcceptLoop(s: LocalServerSocket) {
        while (true) {
            val client = try {
                s.accept()
            } catch (e: Exception) {
                Log.i(TAG, "accept loop terminated: ${e.message}")
                return
            }
            Log.d(TAG, "accepted client from proot extension")
            thread(name = "native-offload-worker", isDaemon = true) {
                try {
                    handleClient(client)
                } catch (e: Exception) {
                    Log.w(TAG, "worker error: ${e.message}", e)
                } finally {
                    try { client.close() } catch (_: Exception) {}
                }
            }
        }
    }
```

```kotlin
                // Show dialog and wait for response.
                val info = toolRegistry.find { it.toolName == toolName }
                val response = suspendCancellableCoroutine<Response> { cont ->
                    pendingContinuation = cont
                    _pendingRequest.value = PermissionRequest(
                        toolName = toolName,
                        toolTitle = toolTitle,
                        description = "Allow ${info?.displayName ?: toolName} access?",
                        sessionId = sessionId,
                    )
                    cont.invokeOnCancellation {
                        _pendingRequest.value = null
                        pendingContinuation = null
                    }
                }
```

**الأثر والشروط:** إذا وصل طلبان متداخلان لأداتين تتطلبان ASK_ONCE، يكتب الثاني فوق `pendingContinuation` المفردة. لا يوجد timeout ظاهر للتعليق؛ إجابة الحوار تستأنف continuation الحالية فقط، فيمكن ترك worker الأول وعميل CLI عالقين، وقد يعرض الحوار طلبًا غير الذي توقّع المستخدم. يتطلب ذلك تداخل طلبين على الأقل في وضع ASK_ONCE؛ لا ينطبق على BYPASS/NOT_ALLOWED.

## F-063 — Medium — confirmed — executor للموقع يترك خيطًا حيًا لكل طلب حديث

**الموقع:** `LocationOffloadHandler.kt:241-251,275-279`.

```kotlin
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    @Suppress("MissingPermission")
                    lm.getCurrentLocation(
                        provider,
                        cancel,
                        Executors.newSingleThreadExecutor(),
                    ) { loc ->
                        holder[0] = loc
                        latch.countDown()
                    }
                } else {
```

```kotlin
                if (latch.await(perProvTimeoutMs, TimeUnit.MILLISECONDS)) {
                    holder[0]?.let { return it }
                } else {
                    cancel?.cancel()
                }
```

**الأثر والشروط:** يُنشأ executor جديد داخل حلقة مزودي الموقع ولا يحتفظ الكود بمرجع لإغلاقه. مع تنفيذ callback على Android R+، يبقى thread العامل حيًا لعدم استدعاء `shutdown`؛ تكرار `getCurrentLocation` مع عدم توفر آخر موقع معروف قد يراكم خيوطًا ومقابض نظام. الخطر مشروط بدخول المسار الحديث ووصول callback.

## النتيجة

النتائج الجديدة: F-059..F-063. جميع قيم `ChatGPT_CrossCheck = PENDING`. لم تُعدّل ملفات تشغيلية ولم تُشغّل GitHub Actions.

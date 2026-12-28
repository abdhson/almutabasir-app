# Batch 17 — Offload handlers وحدود الجلسات

## النطاق وطريقة الفحص

قُرئت بالكامل `PhotosOffloadHandler.kt` (1–1062)، `SessionsOffloadHandler.kt` (1–358)، `AccessibilityOffloadHandler.kt` (1–1185)، `CalendarOffloadHandler.kt` (1–766)، `ClipboardOffloadHandler.kt` (1–246)، `ShizukuOffloadHandler.kt` (1–1226)، `SpeechOffloadHandler.kt` (1–465)، `WeatherOffloadHandler.kt` (1–309)، و`OffloadGate.kt` (1–72). تتبعت registration في `MinisApp.kt`، وdispatch في `NativeOffload.kt`، ومسارات الجلسة/الصلاحيات في `PRootKernel.kt`, `PersistentShell.kt`, `OffloadPermissionManager.kt`, و`ChatRepository.kt` بالمواضع ذات الصلة. كانت قراءة `OffloadPermissionManager.kt` جزئية ومحددة بالمراجع، لا مراجعة كاملة له.

## F-069 — High — confirmed — استيراد Photos يقرأ مسار المضيف مباشرةً وينسخ ملفاً إلى MediaStore

**المراجع:** `PhotosOffloadHandler.kt:633-655,686-719`; dispatch في `NativeOffload.kt:252-285`; مقارنة مع `PRootKernel.kt:711-736`.

```kotlin
    private fun handleImport(args: OffloadArgs): NativeOffloadResult {
        // [T-photos-positional-path] Accept `import <file>` as well as
        // `import --path <file>`, matching apple-photos (iOS 048d2d9f). The
        // file is this subcommand's only natural argument, so the bare form is
        // what an LLM (or a human) reaches for first; requiring the flag turned
        // a correct-looking call into an argument error. positional[0] is the
        // subcommand itself, so the path is positional[1].
        val path = args.get("path") ?: args.positional.getOrNull(1)
            ?: return NativeOffloadResult(
                2,
                "android-photos import: a file path is required (positional or --path <file>)\n",
            )
        val src = File(path)
        if (!src.exists() || !src.isFile) {
```

```kotlin
            val written = context.contentResolver.openOutputStream(uri)?.use { os ->
                FileInputStream(src).use { input ->
                    var n = 0L
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val r = input.read(buf); if (r <= 0) break
                        os.write(buf, 0, r); n += r
                    }
                    n
                }
            } ?: throw java.io.IOException("openOutputStream returned null")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val finishValues = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                context.contentResolver.update(uri, finishValues, null, null)
            }
            val newId = ContentUris.parseId(uri)
```

**الأثر والشروط:** القيمة من argv تعامل كمسار على المضيف عبر `File(path)` ثم تفتح بواسطة UID التطبيق، من غير تحويلها إلى مسار bind-mounted موثوق أو تحقق containment. إذا كان shell/agent قادراً على تمرير مسار مطلق لملف يستطيع التطبيق قراءته، ثم اجتاز بوابة Photos وصلاحية الكتابة، ينسخ الملف إلى MediaStore. يمكن بعدها تصديره مجدداً إلى مساحة مرئية للجلسة. موافقة Photos تمنح عملية إدارة وسائط ولا تعني موافقة منفصلة على كشف ملف خاص بالتطبيق.

## F-070 — High — confirmed — قيمة session ID من البيئة تتحكم في تفويض الجلسة ومسار ملفات التصدير

**المراجع:** `NativeOffload.kt:252-285`; `OffloadGate.kt:40-50`; `PhotosOffloadHandler.kt:526-541`; مسار الاحتواء المقابل `PRootKernel.kt:682-709`.

```kotlin
        val pid = input.readLEInt()
        val argc = input.readLEInt()
        if (argc < 0 || argc > 256) throw IllegalStateException("bad argc=$argc")
        val argv = ArrayList<String>(argc)
        repeat(argc) { argv.add(input.readLEString()) }

        val envc = input.readLEInt()
        if (envc < 0 || envc > 4096) throw IllegalStateException("bad envc=$envc")
        val env = LinkedHashMap<String, String>(envc)
        repeat(envc) {
            val s = input.readLEString()
            val eq = s.indexOf('=')
            if (eq >= 0) env[s.substring(0, eq)] = s.substring(eq + 1) else env[s] = ""
        }
        val cwd = input.readLEString()

        val name = argv.firstOrNull().orEmpty().substringAfterLast('/')
        Log.d(TAG, "recv pid=$pid name='$name' argc=$argc argv=$argv cwd=$cwd envc=$envc")

        val t0 = System.nanoTime()
        val handler = handlers[name]
        val result = if (handler == null) {
            Log.w(TAG, "no handler registered for '$name' (known=${handlers.keys})")
            NativeOffloadResult(exitCode = 127, output = "native_offload: no handler for '$name'\n")
        } else {
            try {
                handler.handle(NativeOffloadRequest(
                    pid = pid,
                    argv = argv,
                    env = env,
                    cwd = cwd,
                    sessionId = env["MINIS_CHAT_SESSION_ID"]?.takeIf { it.isNotEmpty() },
```

```kotlin
    fun allow(toolName: String, displayName: String, sessionId: String? = null): Boolean = runBlocking {
        OffloadPermissionManager.checkPermission(
            toolName,
            displayName,
            sessionId ?: OffloadPermissionManager.OFFLOAD_GLOBAL_SESSION_ID,
        )
    }

    /** Overload that pulls the chat session id straight off the request. */
    fun allow(toolName: String, displayName: String, request: NativeOffloadRequest): Boolean =
        allow(toolName, displayName, request.sessionId)
```

```kotlin
        // [GH#139] Session-scoped when we know the caller's chat, so the export
        // lands in the dir PRoot bind-mounts at /var/minis/offloads for THIS
        // session. Mirrors ModelUseOffloadHandler.sessionScopedHostFile and
        // PRootKernel.resolveSessionHostPath, which use the same layout.
        val sandboxVisible = sessionId != null
        val outDir = if (sandboxVisible) {
            File(context.filesDir, "minis-sessions/$sessionId/offloads").also { it.mkdirs() }
        } else {
            File(context.filesDir, "photos-export").also { it.mkdirs() }
        }
        val safeName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(64)
        val ext = displayName.substringAfterLast('.', "")
            .ifEmpty { if (mediaType == "video") "mp4" else "jpg" }
        val sizeSuffix = if (size == "original") "" else "_$size"
```

**الأثر والشروط:** `sessionId` يقرأ مباشرة من `MINIS_CHAT_SESSION_ID` في env غير المتحقق منه، ثم يستعمله `OffloadGate` كمفتاح grant/denial الجلسي. يمكن لاستدعاء CLI يمرر قيمة جلسة أخرى أن يعيد استخدام grant موجود لتلك الجلسة بدلاً من تفويض جلسته الفعلية؛ ويتطلب تجاوز الموافقة وجود grant سابق للجلسة المنتحلة. في مسار Photos أيضاً تدخل القيمة ذاتها في مكوّن المسار دون canonical containment، ما قد يخرج عن مجلد الجلسة المقصود. مسار `PRootKernel.resolveSessionHostPath` يطبّق تحققاً لا يظهر في هذا المسار.

## F-071 — Medium — potential — CLI الجلسات يتيح قراءة transcripts عبر الجلسات بلا بوابة

**المراجع:** `SessionsOffloadHandler.kt:41-81,152-217`; تسجيل الأداة في `MinisApp.kt:578-584`; مصدر البيانات في `ChatRepository.kt:472-535,547-634`. تسجيل الاسم غير ظاهر في `OffloadPermissionManager`؛ الوصول العابر للجلسات يحتاج تأكيد قصد المنتج.

```kotlin
    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        // argv[0] is the program name ("minis-sessions-cli"); subcommand
        // and options follow. Drop argv[0] before parsing so positional[0]
        // is the subcommand name. `full` is declared boolean so
        // `--full <token>` never greedily consumes the next token as a value
        // (e.g. `--full` placed before the subcommand).
        val args = OffloadArgs(request.argv.drop(1), booleanFlags = setOf("full"))
        if (args.hasFlag("h", "help")) {
            return NativeOffloadResult(0, OffloadOutput.formatBody(HELP_TEXT, args) + "\n")
        }

        val sub = args.positional.firstOrNull() ?: "list"
        return try {
            when (sub) {
                "list" -> cmdList(args)
                "search" -> cmdSearch(args)
                "messages" -> cmdMessages(args)
```

```kotlin
    private fun cmdMessages(args: OffloadArgs): NativeOffloadResult {
        val sessionId = args.get("id")?.takeIf { it.isNotBlank() }
            ?: run {
                val err = errorEnvelope(
                    "messages",
                    "INVALID_ARGS",
                    "--id <session_id> is required. Use 'list' first to find session IDs.",
                )
                return NativeOffloadResult(
                    EXIT_INVALID_ARGS,
                    OffloadOutput.formatBody(err.toString(2), args) + "\n" + HELP_TEXT,
                )
            }
        val limit = parseLimit(args)
        val offset = (args.getInt("offset") ?: 0).coerceAtLeast(0)
        // [T-android-sessions-cli-full] --full lifts the per-message text cap
        // from the default 600 to 50000 chars (iOS parity). Previously the flag
        // was silently ignored — every message stayed truncated at 600 no
        // matter what the caller passed, gutting transcript exports.
        val full = args.hasFlag("full")
        val maxChars = if (full) ChatRepository.MESSAGE_TEXT_MAX_FULL else ChatRepository.MESSAGE_TEXT_MAX
```

```kotlin
        val (page, total) = runBlocking {
            // Single coroutine block so the two reads see a consistent
            // snapshot — ordering matters less than ensuring we don't
            // surface a `total` that disagrees with the slice we
            // returned (e.g. another session interleaving inserts mid-
            // call). Room serializes via the suspending dispatcher so
            // these run sequentially in the same coroutine.
            // Both reads take the SAME date range on purpose: an unfiltered
            // count next to a filtered page would make `total` describe the
            // whole session while the slice covers only the matches, so
            // `hasMore` would lie. iOS 8f3189a73 calls this out explicitly.
            repo.loadMessagePage(sessionId, offset, limit, maxChars, startMs, endMs) to
                repo.messageCountInRange(sessionId, startMs, endMs)
        }
```

**الأثر والشروط:** المعالج يوزّع `list/search/messages` دون `OffloadGate`، ويمكن لـ`messages --id <session_id>` طلب transcript جلسة أخرى؛ خيار `--full` يرفع سقف نص الرسالة إلى 50,000 حرف. الأثر المحتمل إفشاء محادثات خاصة بين جلسات مختلفة. مستوى الخطورة مشروط بنية المنتج: إن كان CLI مقصوداً ليكون أداة مشروع/عامل مشترك، فقد يكون السلوك ميزة؛ إن كان ينبغي أن يحترم حدود chat/agent، فهو تجاوز خصوصية مهم. لذلك لا أرفع الحالة فوق **potential** حتى يتضح هذا القصد.

## ملفات سليمة مُفحصة بالكامل

`AccessibilityOffloadHandler.kt`, `CalendarOffloadHandler.kt`, `ClipboardOffloadHandler.kt`, `ShizukuOffloadHandler.kt`, `SpeechOffloadHandler.kt`, و`WeatherOffloadHandler.kt` — تمت قراءتها كاملة ولم يظهر finding جديد ضمن النطاق. أما `PhotosOffloadHandler.kt` و`SessionsOffloadHandler.kt` فهما ضمن F-069..F-071؛ و`OffloadGate.kt` ضمن سلسلة F-070.

## الخلاصة

النتائج الجديدة F-069..F-071؛ جميع قيم `ChatGPT_CrossCheck = PENDING`. لم يُعد تسجيل findings أقدم، ولم يُعدّل أي كود تشغيلي أو إعداد خارج `docs/audit-zero/`، ولم تُشغّل build أو tests أو GitHub Actions.

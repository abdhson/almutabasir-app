# Batch 10 — إمكانية الوصول وملف SOUL

## النطاق وطريقة الفحص

قُرئت الملفات الخمسة التالية كاملةً سطرًا بسطر، مع البحث عن مستدعياتها ومسارات الوصول الإنتاجية: `AccessibilityRecoveryManager.kt` (356 سطرًا)، `MinisAccessibilityService.kt` (424)، `NodeRegistry.kt` (57)، `RestrictedSettingsManager.kt` (210)، و`SoulStore.kt` (564). شمل تتبع callers معالج `android-a11y-cli`، واجهات الأذونات، `MainActivity`، واجهات إعداد SOUL وحقول `minis-config`، و`ProfileSync` وبناة موجه النظام. لم تُفتح أو تُلمس `AppDatabase.kt` أو `provider.db` أو `RiskGate.kt` أو `BrowserGuard.kt`.

## ملفات سليمة مُفحصة بالكامل

- `RestrictedSettingsManager.kt`: فُحص الملف كاملًا مع المستدعين. لم أرفع ملاحظة استمرار تخمين المصدر بعد السماح اليدوي إلى finding؛ الكود يشرح صراحةً أن app-op غير قابل للقراءة للتطبيق، وأن إشارة `packageSource` تقريبية عن حالة التثبيت، وأن latch يُضبط بعد تحقق مسار Shizuku. لا يُعامل هذا القيد المعلن بحد ذاته كخلل مستقل في هذه الدفعة.

## F-050 — Medium — confirmed — فشل قراءة قائمة خدمات الوصول يتحول إلى قائمة فارغة ثم يُكتب فوق القائمة القائمة

**الملف والسطور:** `AccessibilityRecoveryManager.kt:248-269`.

**المقتطف الحرفي:**

```kotlin
    suspend fun repairWithShizuku(context: Context): Boolean {
        if (!ShizukuManager.isReady()) {
            AppLogger.info(TAG, "repair skipped: Shizuku not ready")
            return false
        }
        val target = componentId(context)

        val existing = try {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )?.split(':')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        } catch (_: Throwable) { emptyList() }

        val merged = (existing + target).distinct().joinToString(":")

        val r1 = ShizukuManager.runProcess(
            arrayOf("settings", "put", "secure", Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, merged)
        )
        if (r1.exitCode != 0) {
            AppLogger.warning(TAG, "repair failed writing service list: exit=${r1.exitCode} ${r1.combined}")
            return false
```

**سلسلة المستدعين والأثر:** `AccessibilityOffloadHandler.handle` → `ensureGrantOrPrompt` → اختيار `REPAIR` → استجابة `MainActivity` → `repairWithShizuku`؛ ويوجد استدعاء مباشر أيضًا من صف الإصلاح في `SystemPermissionsScreen`. إذا تعذر `Settings.Secure.getString` ورمى استثناءً، يواصل المسار الكتابة كما لو لم تكن هناك خدمات أخرى مفعّلة. عند نجاح أوامر Shizuku قد تُستبدل قائمة الخدمات كاملةً بمكوّن Minis فقط، فيُعطّل TalkBack أو خدمة وصول أخرى. النتيجة المؤكدة هي سلوك المتابعة والكتابة بعد فشل القراءة؛ وقوع استثناء القراءة ظرفي.

## F-051 — Medium — confirmed — مهلة الإيماءة لا تلغي runnable المنتظر على main looper

**الملف والسطور:** `MinisAccessibilityService.kt:290-309`.

**المقتطف الحرفي:**

```kotlin
    fun dispatchSimpleGesture(path: Path, startTime: Long, durationMs: Long, timeoutMs: Long = 5000): Boolean {
        if (_connection.value != AccessibilityConnection.CONNECTED) return false
        val stroke = safeAccessibilityCall<GestureDescription.StrokeDescription?>(null) {
            GestureDescription.StrokeDescription(path, startTime, durationMs)
        } ?: return false
        val gesture = safeAccessibilityCall<GestureDescription?>(null) {
            GestureDescription.Builder().addStroke(stroke).build()
        } ?: return false
        val done = java.util.concurrent.CountDownLatch(1)
        val ok = booleanArrayOf(false)
        val callback = object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { safeAccessibilityCall(Unit) { ok[0] = true; done.countDown() } }
            override fun onCancelled(g: GestureDescription?) { safeAccessibilityCall(Unit) { ok[0] = false; done.countDown() } }
        }
        safeAccessibilityCall(Unit) { Handler(Looper.getMainLooper()).post {
            val accepted = safeAccessibilityCall(false) { dispatchGesture(gesture, callback, null) }
            if (!accepted) done.countDown()
        } }
        return safeAccessibilityCall(false) { done.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) && ok[0] }
    }
```

**سلسلة المستدعين والأثر:** `AccessibilityOffloadHandler.tapXYRaw` يستدعي الدالة ثم يعيد `GESTURE_FAILED` إذا انتهت المهلة أو أُلغيت الإيماءة؛ وتستخدمها كذلك عمليات التمرير والنقر الأخرى. الـ`Runnable` المضاف إلى `Handler` لا يُحتفظ به ولا يُسحب عند انتهاء `await`. لذلك إذا تأخر main looper أكثر من `timeoutMs`، ترجع الدالة `false` لكن قد تنفذ الإيماءة لاحقًا بعد أن أبلغت الطبقة الأعلى بالفشل. وقد يتكرر الأثر إذا أعاد العميل الطلب بناءً على هذا الرد.

## F-052 — Low — confirmed — مسح سجل العقد عند كل إضافة يجعل تفريغ شجرة الواجهة تربيعي الكلفة

**الملف والسطور:** `NodeRegistry.kt:23-47`.

**المقتطف الحرفي:**

```kotlin
    fun put(node: AccessibilityNodeInfo): String {
        evictExpired()
        val id = nextId()
        map[id] = Entry(node, System.currentTimeMillis())
        return id
    }

    fun get(id: String): AccessibilityNodeInfo? {
        val e = map[id] ?: return null
        if (System.currentTimeMillis() - e.createdAt > TTL_MS) {
            map.remove(id)
            return null
        }
        return e.node
    }

    fun clear() { map.clear() }

    private fun evictExpired() {
        val now = System.currentTimeMillis()
        val it = map.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (now - e.value.createdAt > TTL_MS) it.remove()
        }
    }
```

**سلسلة المستدعين والأثر:** مسار `android-a11y-cli ui dump`: `uiDump` → `walkNode` لكل عقدة → `nodeToJson` → `NodeRegistry.put`. كل إضافة تمسح كامل السجل، حتى عندما لا يوجد إدخال منتهي الصلاحية. عند إنشاء N معرّفًا في تفريغ واحد، تتراكم عمليات المسح إلى O(N²) تقريبًا، ويزداد التأخير مع إدخالات سابقة ضمن TTL أو تفريغات متكررة على شجرة كبيرة.

## F-053 — Medium — confirmed — محلل SOUL لا يعكس تهريب الاقتباس والشرطة العكسية

**الملف والسطور:** `SoulStore.kt:125-147`؛ التسلسل يهرب `\\` و`"` في `SoulStore.kt:182-183`.

**المقتطف الحرفي:**

```kotlin
        for (raw in frontmatter) {
            val line = raw.trim()
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            // [T-android-soul-custom-icon] FIRST colon only. The `icon` value
            // can be `data:image/png;base64,…`, which contains further colons —
            // splitting on all of them would truncate the payload. (indexOf
            // already gives the first; this comment exists so it stays that way.)
            val key = line.substring(0, colon).trim().lowercase()
            var value = line.substring(colon + 1).trim()
            if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length - 1)
            }
            when (key) {
                "name" -> if (value.isNotEmpty()) name = value
                "emoji" -> if (value.isNotEmpty()) emoji = value
                "icon" -> icon = value
                "style" -> style = value
                "lang" -> if (value.isNotEmpty()) lang = value
                else -> Unit
            }
        }
        return SoulFile(SoulMetadata(name, emoji, icon, style, lang), body)
```

**سلسلة المستدعين والأثر:** واجهة `SoulSettingsScreen` وحقول `minis-config` تكتب عبر `SoulStore.save`; ويعيد `SoulStore.load` التحليل عند فتح الإعدادات وعند بناء `SystemPromptBuilder` لهوية المساعد. التسلسل يهرب الاقتباس والشرطة العكسية، لكن التحليل لا يفكهما، بل يزيل الغلاف الخارجي فقط. لذلك قيمة metadata تحتوي `"` أو `\\` تُقرأ بعد الحفظ بنص مختلف؛ مثلًا قد يظهر backslash حرفيًا في اسم المساعد أو النمط، ويتضاعف عند حفظ القيمة مرة أخرى.

## F-054 — Low — confirmed — save يحدّث cache باسم legacy خام رغم تطبيعه عند load

**الملف والسطور:** `SoulStore.kt:354-388`.

**المقتطف الحرفي:**

```kotlin
    fun load(context: Context): SoulFile? {
        val file = fileLocation(context)
        if (!file.exists()) return null
        return try {
            val parsed = SoulMDParser.parse(file.readText())
            if (io.github.nanomuse.identity.NanoMuseIdentity.isLegacyDefaultName(parsed.metadata.name)) {
                parsed.copy(metadata = parsed.metadata.copy(name = SoulMetadata.DEFAULT.name))
            } else {
                parsed
            }
        } catch (t: Throwable) {
            AppLogger.warning(TAG, "SOUL.md load failed: ${t.message}")
            null
        }
    }

    /** Atomic write through a `.tmp` sibling, then rename. */
    fun save(context: Context, file: SoulFile) {
        val target = fileLocation(context)
        target.parentFile?.mkdirs()
        val text = SoulMDParser.serialize(file)
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            // Fallback: copy + delete tmp on filesystems that reject
            // cross-inode rename (shouldn't apply inside filesDir, but
            // defensive — keeps us from leaving a stale .tmp behind).
            target.writeText(text)
            tmp.delete()
        }
        _cachedMetadata.value = file.metadata
        // The agent's name is the account's — the other devices hear of a change
        io.github.nanomuse.cloud.ProfileSync.changed()
        io.github.nanomuse.sync.DocsSync.changed("soul")
    }
```

**سلسلة المستدعين والأثر:** `ProfileSync.pull` يقرأ الاسم البعيد، ثم يمرر `cur.copy(metadata = ...name)` إلى `SoulStore.save`. إذا كان الاسم legacy مثل `nanoMuse`، يعيد `load` الاسم الافتراضي المعاصر، لكن `save` يضع الاسم القادم كما هو في `_cachedMetadata`. لذلك قد تعرض مكونات الواجهة التي تراقب `cachedMetadata` الاسم القديم بينما تعيد قراءة SOUL لبناء الموجه الاسم الافتراضي الجديد؛ لا يستدعي `save` تطبيع `load` أو `refreshCache` قبل نشر القيمة.

## النتيجة

النتائج الجديدة: F-050..F-054. جميع قيم `ChatGPT_CrossCheck = PENDING`. اكتملت المراجعة السطرية للملفات الخمسة في هذا النطاق فقط؛ تستمر طبقة P0 في `batch-11`. لم تُجرَ تعديلات تشغيلية أو تُشغّل GitHub Actions.

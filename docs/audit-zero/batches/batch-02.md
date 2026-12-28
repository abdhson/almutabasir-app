# Batch 02 — ProviderRepository والتخزين والتصدير

## نطاق القراءة والتتبع

قُرئ `android/src/android/app/src/main/java/com/openminis/app/data/repository/ProviderRepository.kt` كاملًا من الأسطر 1-3121، مع تتبع callers الظاهرة عبر البحث في كود Android. شمل الفحص: دورة تحميل Room/JSON، الأقفال والنسخ، mutators، تحديث النماذج، قواعد التفكير، إدارة المفاتيح، backup/restore، وتصدير/استيراد إعدادات المزود.

تمت قراءة المقاطع المستدعية ذات الصلة في:

- `ProviderDetailScreen.kt:1041-1075` — إنشاء ملف التصدير وتمريره إلى Android share sheet.
- `ProviderDebugMethods.kt:169-230` — مسار debug export/import.
- `ShareReceiverActivity.kt:205-229` — مسار استقبال JSON المشترك.

لم يُعدّل أي كود تشغيلي.

## F-006 — Medium — مؤكد — عمليات Room المتزامنة قد تحجب خيط المستدعي

**الملف والسطور:** `ProviderRepository.kt:504-535` و`537-592`، مع callers من mutators مثل `addInstance`, `removeInstance`, `replaceEntries` وعمليات قواعد التفكير.

**المقتطف الحرفي 1:**

```kotlin
    // internal (was private): the debug server's read-only provider.* handlers
    // read `config.value` directly and must be able to force the lazy load —
    // on a cold process they otherwise report an EMPTY config, which reads as
    // "all your providers are gone" rather than "not loaded yet".
    internal fun ensureConfigLoaded() {
        if (_configLoaded.value) return
        synchronized(configLock) {
            if (_configLoaded.value) return
            // [T-android-provider-empty-load-wipe] loadConfig() throws when the
            // store is unreadable. Do NOT let that escape into the caller: this
            // runs from UI handlers (every read-modify-write mutator calls it),
            // and a throw there crashes whichever gesture triggered it. Leaving
            // _configLoaded false means the next access retries, and callers
            // see the empty placeholder — which is safe, because the mutators'
            // saves cannot overwrite a store the loader refused to read.
            val loaded = try {
                loadConfig()
            } catch (e: Exception) {
                android.util.Log.e(
                    "ProviderRepo",
                    "[ProviderStore] ensureConfigLoaded failed; staying unloaded for retry: ${e.message}",
                )
                return
            }
            _config.value = loaded
            _configLoaded.value = true
        }
```

**المقتطف الحرفي 2:**

```kotlin
            // Catch persistence failures so callers stay fire-and-forget
            // (matches the legacy `apply()` contract — pre-Room saveConfig
            // never threw). DB write fails are rare in practice (disk full,
            // SQLite corruption, transaction deadlock) but uncaught they'd
            // crash whichever UI handler triggered the mutation. Still
            // emit the in-memory state so the UI reflects the user's
            // intent even when the disk write didn't land; the next
            // successful save resyncs everything.
            val canonical = try {
                runBlocking { persistToDbAndMirror(config) }
            } catch (e: Exception) {
                android.util.Log.e(
                    "ProviderRepo",
                    "[ProviderStore] saveConfig persistence failed; emitting in-memory only: ${e.message}",
                    e,
                )
                config
            }
            _config.value = canonical.copy(
                instances = canonical.instances.toMutableList(),
                modelEntries = canonical.modelEntries.toMutableList(),
                modelGroups = canonical.modelGroups.toMutableList(),
                agentLoopModelEntryIds = canonical.agentLoopModelEntryIds.toMutableList(),
                agentLoopGroupIds = canonical.agentLoopGroupIds.toMutableList(),
                revision = ProviderConfig.nextRevision(),
            )
```

**التحليل:** `loadConfig()` يلف suspend Room/Preferences في `runBlocking`، و`saveConfig()` يفعل الشيء نفسه تحت `configLock`. تعليقات المصدر نفسها تحدد أن `ensureConfigLoaded` يُستدعى من UI handlers وأن الحفظ قد يستغرق I/O و`commit()`. النتيجة المؤكدة هي حجب خيط المستدعي؛ أما حدوث ANR في كل جهاز/حجم قاعدة فمحتمل وليس مثبتًا من الملف وحده.

**سيناريو الفشل:** أول تفاعل إعدادات بعد cold start يستدعي mutator قبل اكتمال التحميل؛ ينتظر قراءة Room/JSON على خيط الواجهة. أو ينفذ حفظًا كبيرًا/بطيئًا فيمسك `configLock` ويمنع القراءات والكتابات الأخرى حتى ينتهي DB write وSharedPreferences `commit()`.

**الإصلاح المقترح دون تنفيذ:** تحويل API mutators إلى `suspend` أو جدولة عمليات persistence على scope IO مع نتيجة/حالة خطأ صريحة، وإزالة `runBlocking` من مسار UI. يلزم تصميم ترتيب أحداث يحافظ على منع phantom-empty overwrite ولا يسمح بإعادة ترتيب عمليات الحفظ.

## F-007 — High — مؤكد — تصدير المزود يضع الأسرار في ملف قابل للمشاركة

**الملفات والسطور:** `ProviderRepository.kt:2507-2638` و`ProviderDetailScreen.kt:1041-1073`.

**المقتطف الحرفي من المستودع:**

```kotlin
            put("models", modelsArr)
            loadApiKey(instanceId)?.let { key ->
                put("apiKey", Base64.encodeToString(key.toByteArray(), Base64.NO_WRAP))
            }
            // Export manual OAuth bearer token (mirrors iOS `manualOAuthToken` key).
            // Stored per-instance via OAuthManager; only present for OAuth providers
            // where the user pasted a static token via the Manual Bearer Token UI.
            run {
                val mgr = com.openminis.app.auth.OAuthManager.forInstance(context, instance)
                val manual = mgr?.loadManualBearerToken()
                if (!manual.isNullOrEmpty()) {
                    put("manualOAuthToken", Base64.encodeToString(manual.toByteArray(), Base64.NO_WRAP))
                }
            }
            // [T-android-provider-export-oauth-token] (XIN 38955) Export the
            // STRUCTURED OAuth-login credential (access_token / refresh_token /
            // expire_at) saved by the OAuth login flow under a separate pref than
            // apiKey / manualOAuthToken.
            run {
                val mgr = oauthManagerFor(instance)
                mgr?.exportStoredTokensJson()?.let { tokenJson ->
                    put("oauthToken", Base64.encodeToString(tokenJson.toByteArray(), Base64.NO_WRAP))
                }
```

**المقتطف الحرفي من caller:**

```kotlin
/**
 * Export the provider instance as JSON and hand it to the system share sheet
 * via FileProvider. Mirrors iOS `ProviderShareSheet` — writes a <label>.json
 * file to app-scoped cache and emits ACTION_SEND with a content:// URI.
 */
private fun exportProviderInstance(
    context: android.content.Context,
    providerRepository: ProviderRepository,
    instance: com.openminis.app.data.model.ProviderInstance,
) {
    val json = providerRepository.exportInstanceJSON(instance.id) ?: return
    val safeLabel = instance.label.ifBlank { "provider" }
        .replace(Regex("[^A-Za-z0-9._-]"), "_")
    val dir = java.io.File(context.cacheDir, "shared").apply { mkdirs() }
    val file = java.io.File(dir, "$safeLabel.json")
    runCatching { file.writeText(json) }.onFailure { return }

    val uri = try {
        androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
    } catch (_: Throwable) {
        return
    }

    val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "application/json"
        putExtra(android.content.Intent.EXTRA_STREAM, uri)
        putExtra(android.content.Intent.EXTRA_SUBJECT, "$safeLabel.json")
        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
```

**التحليل:** base64 هنا encoding لا تشفير؛ التصدير يحتوي API key وmanual bearer وstructured OAuth JSON الذي قد يحتوي access/refresh token. caller يكتب الملف ثم يمنح تطبيق المشاركة المختار صلاحية قراءة URI.

**سيناريو الفشل:** يختار المستخدم تطبيق بريد/تخزين/مراسلة أو تطبيقًا غير موثوق من share sheet؛ يحصل ذلك التطبيق على ملف يحوي credentials قابلة للفك فورًا، وقد يبقى الملف في تاريخ الرسائل أو التخزين السحابي. الخطر لا يتطلب كسر FileProvider؛ إنه جزء من العقد الحالي للتصدير.

**الإصلاح المقترح دون تنفيذ:** فصل “تصدير إعدادات غير حساسة” عن “نسخة احتياطية للأسرار”، وجعل التصدير الافتراضي يستبعد كل credentials. إذا لزم نقل الأسرار، استخدم مسار backup مشفّر بكلمة مرور/مفتاح يقدمه المستخدم، وتحذيرًا صريحًا قبل المنح إلى share target، مع حذف ملف cache بعد الإرسال قدر الإمكان.

## مراجعة إضافية: التصدير/الاستعادة والـ refresh

- `collectBackupProviderSecret` و`restoreBackupProviderSecret` يعتمدان على مسار backup منفصل ويطبقان سياسة عدم الكتابة فوق credential موجود. لم أسجل خللًا مؤكدًا مستقلًا بعد قراءة العقدين.
- `refreshModels` يستخدم `usableApiKey` لمعالجة endpoints التي تسمح بمفتاح فارغ، ويجري نداءات الشبكة داخل `suspend`/`Dispatchers.IO` في المسارات المقروءة. التسجيل في السطر 2208 لا يطبع قيمة المفتاح، لكنه يطبع `effectiveBaseURL`؛ يلزم cross-check لاحق لمعرفة ما إذا كانت عناوين المستخدم قد تحتوي query secrets.
- استيراد JSON يقبل base64 أو plain-text fallback عمدًا للتوافق مع صادرات قديمة؛ هذا يزيد قابلية قبول credential من ملف مشترك، لكنه لا يثبت وحده تجاوز صلاحيات لأن المستخدم/مسار share هو من يقدّم الملف.

## ملفات/مناطق سليمة مُفحصة بالكامل

- `ProviderRepository.kt:1-3121`: فُحصت دورة config، lock/copy-on-write، model/group/voice resolution، refresh، credentials، export/import، وmodality interop. النتائج المسجلة في هذه الدفعة هي F-006 وF-007 فقط.
- `ProviderDebugMethods.kt:169-230`: التصدير/الاستيراد يمرران العقد نفسه؛ لا أعدّ وصف “trusted RPC” ضمانًا عامًا لمسار share UI.
- `ShareReceiverActivity.kt:205-229`: يتحقق من access lock ووجود repository قبل الاستيراد؛ لم يظهر crash مؤكد في هذا المقطع.

## إعادة فحص النتائج السابقة

- Z-04: تأكد جوهريًا وأعيد توثيقه كـ F-006 مع توسيع النطاق من مواضع التفكير إلى load/save ومسار UI.
- Z-01 وZ-02 وZ-06 وZ-09: خارج الملف الحالي؛ تبقى نتائج batch-01 هي المرجع.
- Z-03 وZ-05 وZ-07 وZ-08 وZ-10: لم تُراجع في هذه الدفعة.

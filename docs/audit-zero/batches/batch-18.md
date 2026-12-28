# Batch 18 — ProviderSync وRemoteDeviceTask

## النطاق وطريقة الفحص

قُرئت بالكامل ملفات الإنتاج `ConversationSync.kt` (1–477)، `ProviderSync.kt` (1–786)، `RemoteChatBridge.kt` (1–119)، `RemoteDeviceRoute.kt` (1–38)، `RemoteDeviceTask.kt` (1–41)، `RemoteTaskApprovals.kt` (1–52)، `RemoteTaskChat.kt` (1–81)، `RemoteTaskReply.kt` (1–63)، `SyncApi.kt` (1–317)، و`SyncEngine.kt` (1–564). ولتتبّع الاستدعاءات قُرئت بالكامل `SyncEntities.kt`, `LocalChats.kt`, `DeviceConversations.kt`, `Hub.kt`, `HubClient.kt`, `RemoteApprovalGate.kt`, `DeviceMention.kt`, `NanoMuseCloud.kt`, `MediaStore.kt`, `Transcript.kt`, و`AccountData.kt`؛ كما روجعت نطاقات المستدعين في `ChatViewModel.kt` و`ProviderRepository.kt` دون إعادة تدقيق الملفين كاملين. قُرئت اختبارات المزمنة ذات الصلة؛ لم أفتح `AppDatabase.kt` أو أي ملف محظور.

تأكدت أن `ConversationSync.active()` ثابتة على `false` وأن مسار `run()` يخرج قبل إنشاء `SyncEngine`؛ لذا لم أسجل findings جديدة عن مسار محادثات legacy هذا.

## F-072 — Medium — confirmed — canonical sync ID يدمج مثيلات المزوّد الرسمي

**المراجع:** `ProviderSync.kt:533-542,685-703`; إضافة المثيل في `ProviderRepository.kt:646-650`.

```kotlin
    private fun collectSyncable(context: Context, r: ProviderRepository): List<LocalSyncEntry> {
        val out = ArrayList<LocalSyncEntry>()
        val seen = HashSet<String>()
        for (inst in r.instances) {
            val entry = buildSyncEntry(context, r, inst) ?: continue
            if (seen.add(entry.syncId)) out.add(entry)
        }
        return out
    }
```

```kotlin
    internal fun canonicalSyncId(
        provider: String,
        protocol: String,
        baseUrl: String,
        officialUrls: List<String> = emptyList(),
    ): String {
        val slug = provider.trim().lowercase(Locale.ROOT)
        val norm = normalizeBaseUrlForId(baseUrl)
        val host = hostnameOf(baseUrl)
        if (slug.isNotEmpty() && slug != "custom" && SAFE_SLUG_RE.matches(slug)) {
            if (norm.isEmpty()) return slug
            if (officialUrls.isEmpty() || (host.isNotEmpty() && officialUrls.any { hostnameOf(it) == host })) {
                return slug
            }
        }
        val proto = protocol.trim().lowercase(Locale.ROOT).ifEmpty { "openai" }
        val digest = sha256Hex("$proto|${norm.ifEmpty { baseUrl.trim().lowercase(Locale.ROOT) }}").take(12)
        return "custom-$digest"
    }
```

**الأثر والشروط:** مثيلان منفصلان من نوع API-key للمزوّد الرسمي نفسه وعلى المضيف الرسمي نفسه ينتجان `syncId` واحداً (slug فقط). `collectSyncable` يحتفظ بالأول فقط لكل ID، كما أن تحديث أحدهما يكتب تحت ID نفسه؛ يمكن أن تُستبدل إعدادات اعتماد المثيل الآخر أو تُستورد نسخة واحدة بدلاً من الاثنتين. يتطلب وجود أكثر من مثيل من المزوّد الرسمي ذاته؛ مسار إضافة المثيلات لا يفرض تفرداً ظاهراً للـslug.

## F-073 — Medium — confirmed — مزامنة النماذج تدمج الإضافات ولا تنفذ الحذف

**المراجع:** `ProviderSync.kt:416-445`; الحذف المحلي في `ProviderRepository.kt:1251-1264` لا يستدعي `ProviderSync.changed`.

```kotlin
        if (models.isNotEmpty()) {
            val existingModelIds = r.entriesFor(targetInstance.id).map { it.baseModel.id }.toSet()
            applying = true
            try {
                for (modelId in models) {
                    if (modelId in existingModelIds) continue
                    r.addEntry(
                        ModelEntry(
                            providerInstanceId = targetInstance.id,
                            baseModel = LLMModel(
                                id = modelId,
                                displayName = modelId,
                                provider = targetInstance.providerType.name,
                            ),
                            isCustom = customModels || mapping.customBaseURL != null,
                        ),
                    )
                }
            } finally {
                applying = false
            }
        } else if (targetInstance.isEnabled && r.entriesFor(targetInstance.id).isEmpty()) {
            runCatching { runBlocking { r.refreshModels(targetInstance) } }
        }

        p.edit()
            .putString("hash_$syncId", remoteFingerprint)
            .putString("inst_$syncId", targetInstance.id)
            .putString("sync_${targetInstance.id}", syncId)
            .apply()
```

```kotlin
    fun removeEntry(entryId: String): Unit = synchronized(configLock) {
        ensureConfigLoaded()
        val config = workingCopy()
        config.modelEntries.removeAll { it.id == entryId }
        config.modelGroups.forEach { group ->
            group.memberEntryIds.removeAll { it == entryId }
        }
        // T171: cascade-clean the agent-loop direct-entry pin so the
        // AgentLoopModelsScreen never surfaces a checkmark on a model that
        // no longer exists. Mirrors iOS ProviderConfigStore.removeEntry
        // (Providers/ProviderConfigStore.swift L268).
        config.agentLoopModelEntryIds.removeAll { it == entryId }
        saveConfig(config)
    }
```

**الأثر والشروط:** عند استقبال قائمة non-empty، يضاف كل نموذج جديد فقط ولا يزال النموذج المحلي الذي حُذف من اللقطة البعيدة. القائمة الفارغة لا تزيل النماذج المحلية الموجودة أيضاً. والحذف المحلي لا يطلق `ProviderSync.changed`، بخلاف إضافة بعض النماذج المخصصة؛ لذلك قد تبقى الموديلات المحذوفة قابلة للاختيار على أجهزة أخرى إلى أن تتزامن لقطة لاحقة، وقد تفشل الطلبات إن استُخدمت.

## F-074 — Medium — confirmed — تحديث المثيل الموجود لا ينسخ providerType من mapping

**المراجع:** `ProviderSync.kt:370-407`.

```kotlin
        val cloudId = NanoMuseCloud.instance(context)?.id
        val linkedId = p.getString("inst_$syncId", null)
        val existing = linkedId?.takeIf { it != cloudId }?.let { r.instance(it) }
            ?: r.instances.firstOrNull {
                it.id != cloudId &&
                    it.credentialType == ProviderCredential.apiKey &&
                    computeSyncId(context, it) == syncId
            }

        applying = true
        val targetInstance: ProviderInstance = try {
            if (existing != null) {
                val updated = existing.copy(
                    label = label,
                    isEnabled = isEnabled,
                    customBaseURL = mapping.customBaseURL,
                    appendV1Suffix = mapping.appendV1Suffix,
                    customUserAgent = customUa,
                    useResponsesAPI = mapping.useResponsesAPI,
                    azureMode = azureMode,
                )
                r.updateInstance(updated)
                if (apiKey.isNotEmpty()) r.saveApiKey(updated.id, apiKey)
                updated
            } else {
                val created = ProviderInstance(
                    id = UUID.randomUUID().toString(),
                    label = label,
                    providerType = mapping.providerType,
                    credentialType = ProviderCredential.apiKey,
                    isEnabled = isEnabled,
```

**الأثر والشروط:** فرع التحديث ينسخ إعدادات mapping إلى مثيل موجود لكنه لا يمرر `providerType = mapping.providerType`، في حين يضبط النوع صراحة عند الإنشاء. إذا غيّر السجل البعيد نوع/بروتوكول المزوّد لمعرّف مرتبط قائم، يبقى الجهاز المستقبل بالنوع القديم وقد يوجّه الطلبات أو يفسر إعدادها عبر provider غير الملائم.

## F-075 — Medium — confirmed — قناة أحداث المهمة غير محدودة وتسمح بتراكم الذاكرة

**المراجع:** `RemoteDeviceTask.kt:18-39`; `HubClient.kt:121-124,300-303` يحتفظ أيضاً بالأحداث قبل callback؛ مهمة المصدر في `RemoteTaskChat` تستهلكها تسلسلياً.

```kotlin
        if (!device.online) throw HubException("device_offline", "the destination is offline")
        if ("task" !in device.actions) throw HubException("unknown_action", "the destination does not accept tasks")
        try {
            return coroutineScope {
                val events = Channel<JSONObject>(Channel.UNLIMITED)
                val consumer = launch { for (event in events) onEvent(event) }
                try {
                    val result = call(callId, device.id, "task", JSONObject()
                        .put("text", text).put("language", language).put("stream", true)) { events.trySend(it) }
                    events.close()
                    consumer.join()
                    result
                } finally {
                    events.close()
                    consumer.cancel()
                }
            }
        } catch (e: Exception) {
            withContext(NonCancellable) { runCatching { stop(callId) } }
            throw e
        }
```

**الأثر والشروط:** تُضاف كل رسالة event إلى `Channel.UNLIMITED` بينما ينفذ consumer `onEvent` بالتتابع؛ لا حد للصف أو back-pressure. يستطيع peer بعيد كثير الإرسال أثناء مهمة طويلة مراكمة JSON في ذاكرة التطبيق حتى انتهاء المهمة/المهلة أو تعطل العملية. يعتمد الأثر على سرعة المصدر مقابل المعالجة وعلى مدة المهمة.

## ملفات سليمة مُفحصة بالكامل

`ConversationSync.kt` (مسار legacy غير نشط كما ذُكر)، `RemoteChatBridge.kt`, `RemoteDeviceRoute.kt`, `RemoteTaskApprovals.kt`, `RemoteTaskChat.kt`, `RemoteTaskReply.kt`, `SyncApi.kt`, `SyncEngine.kt`, `SyncEntities.kt`, `LocalChats.kt`, `DeviceConversations.kt`, `Hub.kt`, `HubClient.kt`, `RemoteApprovalGate.kt`, `DeviceMention.kt`, `NanoMuseCloud.kt`, `MediaStore.kt`, `Transcript.kt`, و`AccountData.kt` — قُرئت كاملة ولم يظهر فيها finding مستقل جديد ضمن النطاق.

## الخلاصة

النتائج الجديدة F-072..F-075؛ `ChatGPT_CrossCheck = PENDING` لكل منها. لم يُعد تسجيل أي finding قديم، ولم تُعدّل ملفات تشغيلية أو قواعد بيانات، ولم تُشغّل build أو tests أو GitHub Actions.

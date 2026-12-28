# Batch 23 — Agent-loop configuration and provider persistence

## النطاق

قُرئت الملفات العشرون أدناه كاملةً، مع تتبع الاستدعاءات عبر `ProviderRepository`, و`ConfigBuiltins`, و`OpenAIProvider`، وأداة استخدام النماذج، وواجهة قواعد التفكير. روجعت أيضاً خيارات تنسيق القواعد ومسارات تحميل DB/JSON. لم يُعدّ unknown `maxThinkingLevel` finding: `ProviderRepository` يهيّئ `Json` مع `coerceInputValues = true`، والحقل nullable وله default `null`.

## Findings جديدة

### F-086 — Medium — مؤكد

**الموضع:** `provider/thinking/ThinkingRuleResolver.kt:488-492`، مع قائمة الاختيارات في `ui/settings/ThinkingRuleEditor.kt:244-256` واستدعاء `OpenAIProvider.kt:2601-2621`.

تتيح واجهة التحرير تنسيقات `BOOLEAN_TOGGLE`, `EXTRA_BODY_TOGGLE`, و`CUSTOM_PATH` وغيرها، لكن مسار OpenAI لا يصدر كل هذه التنسيقات ويصل إلى `error(...)` في `else`. لذلك فإن حفظ واختيار تنسيق لا يدعمه باعث OpenAI يؤدي إلى استثناء محلي بدلاً من إرسال طلب الدردشة.

```kotlin
// ThinkingRuleEditor.kt:244-251
    OMIT(R.string.thinking_fmt_omit_title, R.string.thinking_fmt_omit_desc),
    REASONING_EFFORT(R.string.thinking_fmt_effort_title, R.string.thinking_fmt_effort_desc),
    REASONING_EFFORT_NESTED(R.string.thinking_fmt_effort_nested_title, R.string.thinking_fmt_effort_nested_desc),
    BOOLEAN_TOGGLE(R.string.thinking_fmt_bool_title, R.string.thinking_fmt_bool_desc),
    EXTRA_BODY_TOGGLE(R.string.thinking_fmt_extrabody_title, R.string.thinking_fmt_extrabody_desc),
    DEEPSEEK_SIBLING(R.string.thinking_fmt_deepseek_title, R.string.thinking_fmt_deepseek_desc),
    QWEN_DUAL(R.string.thinking_fmt_qwen_title, R.string.thinking_fmt_qwen_desc),
    CUSTOM_PATH(R.string.thinking_fmt_custom_title, R.string.thinking_fmt_custom_desc);
```

```kotlin
// ThinkingRuleResolver.kt:488-492
            else -> {
                // Phase 1: declared for vocabulary completeness, never resolved to on this
                // path. Reaching here means the registry named a format the OpenAI emitter
                // cannot produce — a programmer error, not a runtime condition.
                error("ThinkingWireFormat $format is not emitted on the OpenAI path in Phase 1")
            }
```

### F-087 — Medium — محتمل (مسار التوافق مع بيانات إصدار أحدث)

**الموضع:** `data/db/ProviderConfigMapping.kt:196-205`; fallback في `ProviderRepository.kt:304-345`.

تحويل snapshot قاعدة البيانات يستعمل `ProviderType.valueOf(row.providerType)` مباشرةً، رغم وجود `ProviderType.decoded` المصمم للقيم الخارجية/المجهولة. إذا وصل صف مزود من إصدار أحدث بنوع غير موجود في الإصدار الحالي، يفشل تحويل DB؛ ثم يحاول المستودع JSON mirror. و`ProviderInstance.providerType` حقل مطلوب، لذلك قد يفشل فك المرآة أيضاً عند قيمة enum مجهولة. الأثر مشروط بقراءة بيانات أحدث من إصدار أقدم؛ لم يُختبر ذلك runtime.

```kotlin
// ProviderConfigMapping.kt:196-205
fun ProviderConfigSnapshot.toProviderConfig(jsonForBlobs: Json): ProviderConfig {
    val instances = this.instances.map { row ->
        ProviderInstance(
            id = row.id,
            label = row.label,
            providerType = ProviderType.valueOf(row.providerType),
            credentialType = ProviderCredential.valueOf(row.credentialType),
            isEnabled = row.isEnabled != 0,
            createdAt = row.createdAt,
            customBaseURL = row.customBaseURL,
            appendV1Suffix = row.appendV1Suffix != 0,
```

```kotlin
// ProviderConfig.kt:85-95
    companion object {
        /**
         * [T-android-provider-type-parity] Decode a raw provider-type string,
         * never throwing: an unrecognized value maps to [unsupported].
         *
         * Mirrors iOS `ProviderType.decoded(_:)`. Use this anywhere a value
         * originates OUTSIDE this build — backup packages, sync payloads,
         * config files — so one unknown string can't fail the whole document.
         */
        fun decoded(raw: String): ProviderType =
            entries.firstOrNull { it.name == raw } ?: unsupported
```

### F-088 — Medium — محتمل

**الموضع:** `agent/SoulIcon.kt:155-183`; `ConfigBuiltins.kt:1042-1069`.

حقل `soul.icon` يقبل `ConfigSchema.Str()` دون حد على طول النص. مسار data-URI أو base64 يفك الحمولة كاملةً إلى `ByteArray` قبل فك الصورة، ولا يظهر حد لحجم الملف/أبعاد الصورة قبل تحميلها. إدخال صورة/حمولة ضخمة بعد إقرار المستخدم لتغيير الإعداد قد يسبب ضغط ذاكرة أو نفادها؛ الإجراء مصنف حساس ويتطلب الموافقة المعتادة، لذا لا أدّعي أن الإدخال غير الموثوق يُنفذ دون موافقة.

```kotlin
// ConfigBuiltins.kt:1042-1054
                valueSchema = ConfigSchema.Str(),
                risk = ConfigRisk.SENSITIVE,
                revertable = false,
                reader = {
                    val raw = loadCurrent().metadata.icon
                    ConfigValue.Str(
                        if (com.openminis.app.agent.SoulIcon.isDataUri(raw)) "<image>" else raw,
                    )
                },
                writer = { v ->
                    val raw = (v as? ConfigValue.Str)?.value
                        ?: throw ConfigError.TypeMismatch("string")
                    val trimmed = raw.trim()
```

```kotlin
// SoulIcon.kt:178-183
    private fun decodeBase64(s: String): ByteArray? = runCatching {
        Base64.decode(s.trim(), Base64.DEFAULT)
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    private fun looksLikeBareBase64(v: String): Boolean =
        v.length >= 32 && v.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
```

### F-089 — Low — مؤكد

**الموضع:** `agent/SoulIcon.kt:267-275, 376-385`.

يعتبر `isEmojiGlyph` أي مجموعة متعددة code points تحتوي U+200D إيموجي، بينما تقطيع grapheme يجمع أي scalar يلي ZWJ. لهذا يُقبل مثلاً `A‍B` (حرفان لاتينيان يفصل بينهما ZWJ) على أنه رمز emoji واحد. الأثر قصور تحقق/قبول قيمة غير مطابقة، وليس تجاوز صلاحية.

```kotlin
// SoulIcon.kt:267-275
        if (codePoints.size > 1) {
            // A variation selector-16 or keycap makes an otherwise-text base
            // render as emoji; a ZWJ or regional-indicator pair is emoji by
            // construction.
            if (codePoints.any { it == 0xFE0F || it == 0x20E3 || it == 0x200D }) return true
            if (codePoints.all { it in 0x1F1E6..0x1F1FF }) return true
            return codePoints.any { hasEmojiPresentation(it) }
        }
        return hasEmojiPresentation(codePoints[0])
```

## ملفات سليمة مُفحصة بالكامل

`SoulIcon.kt` (له findingان أعلاه)، `ProvidersCollection.kt`, `ProviderAgentLoopIdEntity.kt`, `ProviderConfigDao.kt`, `ProviderConfigMetaEntity.kt`, `ProviderDatabase.kt`, `ProviderInstanceEntity.kt`, `ProviderModelEntryEntity.kt`, `ProviderModelGroupEntity.kt`, `ProviderThinkingRuleEntity.kt`, `ProviderConfig.kt`, `ThinkingLevelCatalog.kt`, `UserAgentOverride.kt`, `ThinkingRule.kt`, `ThinkingRuleCoding.kt`, `ThinkingWireFormat.kt`, `ProviderCatalogue.kt`, `AgentLoopAddSheets.kt` — لا findings مستقلة مؤكدة أخرى ضمن هذه الملفات. `ProviderConfigMapping.kt` و`ThinkingRuleResolver.kt` لهما الملاحظتان المسجلتان أعلاه فقط.

جميع القيم الجديدة لـ`ChatGPT_CrossCheck` هي `PENDING`. لم يُعدّل كود تشغيلي أو إعدادات خارج `docs/audit-zero/`، ولم تُشغّل GitHub Actions.

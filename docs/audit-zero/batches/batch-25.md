# Batch-25 — Android production: database downgrade, scheduled tasks, provider RPC

- Repository/branch: `abdhson/almutabasir-app` / `audit/zero-errors`.
- Scope: Room downgrade path, scheduled-task persistence and callers, and provider debug/mutation RPC capability parity. All source inspection was read-only.
- Outcome: findings `F-093..F-095`. The Room concern remains **potential**: its schema-validation outcome was not tested at runtime. `RiskGate.kt` and `BrowserGuard.kt` were read in full for this pass; no new finding was identified. Existing observations F-062 and F-071 remain duplicates and were not assigned new IDs.

## F-093 — Medium — potential (not runtime-tested)

**Location:** `AppDatabase.kt:256-309,318-325`; context: `DatabaseVersionGuard.kt:20-26,100-112`.

`MIGRATION_12_11` intentionally performs no SQL while the 11→12 migration adds four nullable columns. The source comment argues that extra columns are ignored by Room, and the registered reverse migration handles the version edge. However, if the Room version used by an older build performs exact table-schema validation, the unchanged newer schema may fail validation when opening the downgraded database. The downgrade was **not tested with MigrationTestHelper or a runtime database** during this audit; therefore this is a potential compatibility defect, not a confirmed crash. The full `AppDatabase.kt` and `DatabaseVersionGuard.kt` files were read without modifying them.

```kotlin
// AppDatabase.kt:297-309
         * does NOT cover renames, drops, type changes, or changes to the
         * MEANING of existing data (Room cannot detect the last one at all).
         * Those need a real reverse migration — or the version pre-check in
         * [com.openminis.app.data.db.DatabaseVersionGuard], which is the
         * backstop for exactly this case.
         */
        val MIGRATION_12_11 = object : Migration(12, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Intentionally empty. See the doc comment above — the four
                // columns added by MIGRATION_11_12 are left in place.
            }
        }
```

## F-094 — Medium — confirmed

**Location:** `ScheduledTaskStore.kt:39-55`; callers: `ScheduledTasksViewModel.kt:141-156`, plus `ScheduledTaskManager` create/update/enable/run-record paths.

`upsert` and `delete` perform an unsynchronized read-modify-write against a shared JSON array in `SharedPreferences`. The ViewModel dispatches set-enabled/delete writes on `Dispatchers.IO`, and the manager also records/reschedules tasks through this store. Concurrent updates can both read the same old array and then overwrite each other; the last `apply()` wins, losing a task update or run record. Related alarm registration/cancellation is performed separately from persistence, so an interleaved delete/update can also leave the stored task list out of sync with scheduled alarms.

```kotlin
// ScheduledTaskStore.kt:37-55
    fun get(taskId: String): ScheduledTask? = all().firstOrNull { it.id == taskId }

    fun upsert(task: ScheduledTask) {
        val current = all().filter { it.id != task.id }
        write(current + task)
    }

    fun delete(taskId: String) {
        write(all().filter { it.id != taskId })
    }

    fun clear() {
        prefs.edit().remove(KEY_TASKS).apply()
    }

    private fun write(tasks: List<ScheduledTask>) {
        val arr = JSONArray()
        for (t in tasks) arr.put(t.toJson())
        prefs.edit().putString(KEY_TASKS, arr.toString()).apply()
    }
```

```kotlin
// ScheduledTasksViewModel.kt:141-156
    fun setEnabled(taskId: String, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { manager.setEnabled(taskId, enabled) }
    }

    fun delete(taskId: String) {
        viewModelScope.launch(Dispatchers.IO) { manager.delete(taskId) }
    }

    suspend fun get(taskId: String): ScheduledTask? = withContext(Dispatchers.IO) {
        manager.get(taskId)
    }

    suspend fun upsert(task: ScheduledTask, isNew: Boolean): ScheduledTask =
        withContext(Dispatchers.IO) {
            if (isNew) manager.create(task) else manager.update(task)
        }
```

## F-095 — Low — confirmed

**Location:** `ProviderDebugMethods.kt:58-77`; `ProviderMutationMethods.kt:55-64`.

The provider type/debug RPC advertises `customBaseURLSupported = true` for both OpenAI and Anthropic (and says the suffix is configurable), while the create mutation rejects every non-OpenAI provider whenever `customBaseURL` is supplied. Thus the RPC discovery contract tells clients Anthropic custom endpoints are supported but the corresponding creation path refuses the request. This is an API/capability inconsistency; no claim is made that an existing instance is corrupted.

```kotlin
// ProviderDebugMethods.kt:58-77
        // T192: Anthropic now supports custom base URL too (Anthropic-
        // compatible endpoints like DeepSeek-anthropic, Bailian-anthropic).
        // iOS LLMProviderFactory.makeAnthropicProvider has always allowed
        // this — Android was the only platform reporting the field as
        // unsupported via RPC `provider.types`.
        val customBaseSupported = type == ProviderType.openAI || type == ProviderType.anthropic
        return JSONObject().apply {
            put("id", type.name)
            put("displayName", type.displayName)
            put("supportedCredentials", supportedCreds)
            put("oauthFlow", when (type) {
                ProviderType.anthropic -> "claude"
                ProviderType.openAI -> "codex"
                else -> JSONObject.NULL
            })
            put("defaultBaseURL", defaultBaseURL(type))
            put("customBaseURLSupported", customBaseSupported)
            put("appendV1SuffixConfigurable", customBaseSupported)
            put("builtInModelIds", builtInIds)
        }
```

```kotlin
// ProviderMutationMethods.kt:55-64
        val customBaseURL = params.optString("customBaseURL", "").ifEmpty { null }
        val appendV1Suffix = params.optBoolean("appendV1Suffix", true)
        val isEnabled = params.optBoolean("isEnabled", true)
        val useResponsesAPI = params.optBoolean("useResponsesAPI", false)
        val seedBuiltInModels = params.optBoolean("seedBuiltInModels", true)

        // Mirrors iOS gating: customBaseURL only honored on OpenAI-shape types.
        if (customBaseURL != null && type != ProviderType.openAI) {
            throw RPCException(-32602, "customBaseURL only supported for providerType=openAI")
        }
```

## ملفات سليمة مُفحصة بالكامل

- `DatabaseVersionGuard.kt` — قراءة نسخة قاعدة البيانات وقرار شاشة downgrade؛ لا finding مستقلاً، مع بقاء F-093 احتمالاً غير مختبر.
- `ScheduledTasksViewModel.kt` — مسارات IO وواجهات المهام؛ أُدرج caller context ضمن F-094.
- `RiskGate.kt` — قراءة كاملة فقط؛ لا finding جديد.
- `BrowserGuard.kt` — قراءة كاملة فقط؛ لا finding جديد.

## Tracking

- Added findings: `F-093`, `F-094`, `F-095`; every `ChatGPT_CrossCheck` remains `PENDING`.
- `AppDatabase.kt`, `RiskGate.kt`, and `BrowserGuard.kt` were not modified; `AppDatabase.kt` was read-only.
- Existing F-062/F-071 signals were not duplicated as new IDs.
- No operational code, resources, or configuration files were changed; GitHub Actions were not run.
- Next: `PENDING`.

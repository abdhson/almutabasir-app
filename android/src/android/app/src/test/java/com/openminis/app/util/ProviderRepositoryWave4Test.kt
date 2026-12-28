package com.openminis.app.util

import android.content.Context
import android.content.SharedPreferences
import com.openminis.app.data.db.ProviderAgentLoopIdEntity
import com.openminis.app.data.db.ProviderConfigDao
import com.openminis.app.data.db.ProviderConfigMetaEntity
import com.openminis.app.data.db.ProviderInstanceEntity
import com.openminis.app.data.db.ProviderModelEntryEntity
import com.openminis.app.data.db.ProviderModelGroupEntity
import com.openminis.app.data.db.ProviderThinkingRuleEntity
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.ProviderConfig
import com.openminis.app.data.model.ProviderCredential
import com.openminis.app.data.model.ProviderInstance
import com.openminis.app.data.model.ProviderType
import com.openminis.app.data.repository.ProviderRepository
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

class ProviderRepositoryWave4Test {
    private fun repository(
        dao: MemoryProviderDao = MemoryProviderDao(),
        prefs: MemoryPrefs = MemoryPrefs(),
        secrets: MemoryPrefs = MemoryPrefs(),
    ) = ProviderRepository(Mockito.mock(Context::class.java), dao, prefs, secrets, startInitialLoad = false)

    @Test
    fun freshInstallLoadsEmptyButCorruptMirrorIsNotAcceptedAsFreshInstall() {
        val freshDao = MemoryProviderDao()
        val fresh = repository(dao = freshDao)
        assertTrue(fresh.ensureConfigLoaded())
        assertTrue(fresh.config.value.instances.isEmpty())

        val corruptPrefs = MemoryPrefs().apply { values["config"] = "{not-json" }
        val corruptDao = MemoryProviderDao().apply { failInstanceCount = true }
        val unreadable = repository(dao = corruptDao, prefs = corruptPrefs)
        assertFalse(unreadable.ensureConfigLoaded())
        unreadable.addInstance(instance("must-not-be-written"))
        assertTrue(unreadable.config.value.instances.isEmpty())
        assertEquals("{not-json", corruptPrefs.getString("config", null))
        assertTrue(corruptDao.instances.isEmpty())
    }

    @Test
    fun userMutationDuringUnreadableInitialLoadCannotReplaceStoredData() {
        val prefs = MemoryPrefs().apply { values["config"] = "corrupt-but-preserved" }
        val dao = MemoryProviderDao().apply { failInstanceCount = true }
        val repo = repository(dao = dao, prefs = prefs)

        repo.addInstance(instance("new-instance"))

        assertFalse(repo.configLoaded.value)
        assertTrue(repo.config.value.instances.isEmpty())
        assertEquals("corrupt-but-preserved", prefs.getString("config", null))
        assertTrue(dao.instances.isEmpty())
    }

    @Test
    fun userMutationWaitingOnInitialLoadIsAppliedAfterTheLoadedSnapshot() {
        val prefs = MemoryPrefs()
        prefs.values["config"] = Json { encodeDefaults = true }.encodeToString(
            ProviderConfig.serializer(),
            ProviderConfig(instances = mutableListOf(instance("preexisting"))),
        )
        val dao = MemoryProviderDao().apply {
            blockInstanceCountEntered = CountDownLatch(1)
            blockInstanceCountRelease = CountDownLatch(1)
        }
        val repo = ProviderRepository(
            Mockito.mock(Context::class.java), dao, prefs, MemoryPrefs(), startInitialLoad = true,
        )
        assertTrue("initial loader did not reach Room", dao.blockInstanceCountEntered!!.await(5, TimeUnit.SECONDS))
        val mutationStarted = CountDownLatch(1)
        val mutationDone = CountDownLatch(1)
        val mutation = thread {
            mutationStarted.countDown()
            repo.addInstance(instance("user-added"))
            mutationDone.countDown()
        }
        assertTrue(mutationStarted.await(5, TimeUnit.SECONDS))
        dao.blockInstanceCountRelease!!.countDown()
        assertTrue("user mutation did not finish after load", mutationDone.await(10, TimeUnit.SECONDS))
        mutation.join()

        assertEquals(setOf("preexisting", "user-added"), repo.config.value.instances.map { it.id }.toSet())
    }

    @Test
    fun mirrorCommitFailureDoesNotPublishOrPersistAProvider() {
        val dao = MemoryProviderDao()
        val prefs = MemoryPrefs().apply { commitResult = false }
        val repo = repository(dao = dao, prefs = prefs)
        assertTrue(repo.ensureConfigLoaded())

        repo.addInstance(instance("commit-failure"))

        assertTrue(repo.config.value.instances.isEmpty())
        assertTrue(dao.instances.isEmpty())
        assertNull(prefs.getString("config", null))
    }

    @Test
    fun roomFailureRollsBackMirrorAndDoesNotPublishTheNewSnapshot() {
        val dao = MemoryProviderDao()
        val prefs = MemoryPrefs()
        val repo = repository(dao = dao, prefs = prefs)
        assertTrue(repo.ensureConfigLoaded())
        dao.failNextReplace = true

        repo.addInstance(instance("room-failure"))

        assertTrue(repo.config.value.instances.isEmpty())
        assertTrue(dao.instances.isEmpty())
        assertNull(prefs.getString("config", null))
    }

    @Test
    fun failedProviderRemovalKeepsItsStoredApiCredential() {
        val dao = MemoryProviderDao()
        val secrets = MemoryPrefs()
        val repo = repository(dao = dao, secrets = secrets)
        assertTrue(repo.ensureConfigLoaded())
        val provider = instance("credential-owner")
        repo.addInstance(provider)
        secrets.edit().putString("apikey_${provider.id}", "keep-me").commit()
        dao.failNextReplace = true

        repo.removeInstance(provider.id)

        assertTrue(repo.config.value.instances.any { it.id == provider.id })
        assertEquals("keep-me", secrets.getString("apikey_${provider.id}", null))
    }

    @Test
    fun concurrentProviderMutationsAreSerializedWithoutLosingEitherUpdate() {
        val repo = repository()
        assertTrue(repo.ensureConfigLoaded())
        val start = CountDownLatch(1)
        val done = CountDownLatch(2)
        val first = thread { start.await(); repo.addInstance(instance("parallel-a")); done.countDown() }
        val second = thread { start.await(); repo.addInstance(instance("parallel-b")); done.countDown() }
        start.countDown()
        assertTrue("provider mutations did not finish", done.await(10, TimeUnit.SECONDS))
        first.join()
        second.join()

        assertEquals(setOf("parallel-a", "parallel-b"), repo.config.value.instances.map { it.id }.toSet())
    }

    @Test
    fun staleEmptyDisabledAndDeletedRefreshResultsCannotReplaceCurrentEntries() {
        val repo = repository()
        assertTrue(repo.ensureConfigLoaded())
        val provider = instance("refresh-provider", baseUrl = "http://127.0.0.1:8456")
        repo.addInstance(provider)
        val existing = repo.config.value.modelEntries
            .filter { it.providerInstanceId == provider.id }
            .map { it.baseModel }
        val custom = LLMModel(
            id = "user-model", displayName = "User model", provider = "test", contextWindow = 32_000,
            maxOutputTokens = 2_000, supportsReasoning = false,
        )
        assertTrue(repo.replaceEntries(provider.id, listOf(custom), expectedInstance = provider))
        assertFalse(repo.replaceEntries(provider.id, emptyList(), expectedInstance = provider))
        assertEquals(listOf("user-model"), repo.config.value.modelEntries
            .filter { it.providerInstanceId == provider.id }.map { it.baseModel.id })

        assertFalse(repo.replaceEntries(provider.id, existing, expectedInstance = provider.copy(customBaseURL = "http://old.invalid")))
        repo.updateInstance(provider.copy(isEnabled = false))
        assertFalse(repo.replaceEntries(provider.id, existing, expectedInstance = provider))
        repo.removeInstance(provider.id)
        assertFalse(repo.replaceEntries(provider.id, existing, expectedInstance = provider))
        assertTrue(repo.config.value.modelEntries.none { it.providerInstanceId == provider.id })
    }

    @Test
    fun emptyApiKeyCannotEraseStoredCredentialAndReadFailureDoesNotWrite() {
        val secrets = MemoryPrefs()
        val repo = repository(secrets = secrets)
        secrets.edit().putString("apikey_p", "valid-secret").commit()

        assertFalse(repo.saveApiKey("p", ""))
        assertEquals("valid-secret", repo.loadApiKey("p"))

        secrets.commitResult = false
        assertFalse(repo.saveApiKey("p", "replacement"))
        secrets.commitResult = true
        assertEquals("valid-secret", repo.loadApiKey("p"))

        secrets.throwOnRead = true
        assertFalse(repo.saveApiKey("p", "replacement"))
        assertNull(repo.loadApiKey("p"))
        secrets.throwOnRead = false
        assertEquals("valid-secret", repo.loadApiKey("p"))
    }

    @Test
    fun relayCredentialRejectsEmptyValuesAndReportsStorageFailure() {
        val secrets = MemoryPrefs()
        val repo = repository(secrets = secrets)
        assertTrue(repo.saveRelayAuthKey("relay-secret"))
        assertFalse(repo.saveRelayAuthKey(""))
        assertEquals("relay-secret", repo.loadRelayAuthKey())
        secrets.commitResult = false
        assertFalse(repo.saveRelayAuthKey("new-relay-secret"))
        assertFalse(repo.deleteRelayAuthKey())
        secrets.commitResult = true
        assertEquals("relay-secret", repo.loadRelayAuthKey())
        secrets.throwOnRead = true
        assertFalse(repo.saveRelayAuthKey("replacement-after-read-failure"))
        secrets.throwOnRead = false
        assertEquals("relay-secret", repo.loadRelayAuthKey())
    }

    @Test
    fun backupMergePreservesLocalProviderContentCredentialsAndThinkingRules() {
        val dao = MemoryProviderDao()
        val secrets = MemoryPrefs()
        val repo = repository(dao = dao, secrets = secrets)
        assertTrue(repo.ensureConfigLoaded())
        val local = instance("same-id").copy(label = "local label")
        repo.addInstance(local)
        secrets.edit().putString("apikey_${local.id}", "device-secret").commit()
        val rule = ProviderThinkingRuleEntity(
            id = "rule-1", providerInstanceId = local.id, label = "local rule", scopeKind = "allModels",
        )
        dao.thinkingRules += rule
        val remote = ProviderConfig(instances = mutableListOf(local.copy(label = "backup label"), instance("remote-only")))

        val result = repo.mergeBackupProviderConfig(remote)

        assertEquals(1 to 2, result)
        assertEquals("local label", repo.config.value.instances.first { it.id == local.id }.label)
        assertEquals("device-secret", secrets.getString("apikey_${local.id}", null))
        assertEquals(listOf(rule), dao.thinkingRules)
    }

    @Test
    fun encryptedPrefsStrictModeRetriesWithoutPlaintextFallback() {
        val context = Mockito.mock(Context::class.java)
        var attempts = 0
        val failure = assertThrows(IllegalStateException::class.java) {
            EncryptedPrefsFactory.safeCreate(context, "provider_secrets", false) {
                attempts += 1
                throw IOException("keyset payload must not appear in logs")
            }
        }
        assertEquals(2, attempts)
        assertTrue(failure.message!!.contains("Encrypted preferences unavailable"))
        Mockito.verifyNoInteractions(context)
    }

    private fun instance(id: String, baseUrl: String? = null) = ProviderInstance(
        id = id,
        label = id,
        providerType = ProviderType.openAI,
        credentialType = ProviderCredential.apiKey,
        customBaseURL = baseUrl,
        appendV1Suffix = false,
    )

    private class MemoryProviderDao : ProviderConfigDao {
        var failInstanceCount = false
        var failNextReplace = false
        var blockInstanceCountEntered: CountDownLatch? = null
        var blockInstanceCountRelease: CountDownLatch? = null
        var instances = mutableListOf<ProviderInstanceEntity>()
        var entries = mutableListOf<ProviderModelEntryEntity>()
        var groups = mutableListOf<ProviderModelGroupEntity>()
        var loopIds = mutableListOf<ProviderAgentLoopIdEntity>()
        var meta = mutableListOf<ProviderConfigMetaEntity>()
        val thinkingRules = mutableListOf<ProviderThinkingRuleEntity>()

        override suspend fun loadInstances() = instances.toList()
        override suspend fun loadEntries() = entries.toList()
        override suspend fun loadGroups() = groups.toList()
        override suspend fun loadAgentLoopIds() = loopIds.toList()
        override suspend fun loadMeta() = meta.toList()
        override suspend fun upsertInstances(rows: List<ProviderInstanceEntity>) { instances.addAll(rows) }
        override suspend fun upsertEntries(rows: List<ProviderModelEntryEntity>) { entries.addAll(rows) }
        override suspend fun upsertGroups(rows: List<ProviderModelGroupEntity>) { groups.addAll(rows) }
        override suspend fun upsertAgentLoopIds(rows: List<ProviderAgentLoopIdEntity>) { loopIds.addAll(rows) }
        override suspend fun upsertMeta(rows: List<ProviderConfigMetaEntity>) { meta.addAll(rows) }
        override suspend fun clearInstances() { instances.clear() }
        override suspend fun clearEntries() { entries.clear() }
        override suspend fun clearGroups() { groups.clear() }
        override suspend fun clearAgentLoopIds() { loopIds.clear() }
        override suspend fun clearMeta() { meta.clear() }
        override suspend fun replaceAll(
            instances: List<ProviderInstanceEntity>,
            entries: List<ProviderModelEntryEntity>,
            groups: List<ProviderModelGroupEntity>,
            loopIds: List<ProviderAgentLoopIdEntity>,
            meta: List<ProviderConfigMetaEntity>,
        ) {
            if (failNextReplace) {
                failNextReplace = false
                throw IOException("injected Room failure")
            }
            this.instances = instances.toMutableList()
            this.entries = entries.toMutableList()
            this.groups = groups.toMutableList()
            this.loopIds = loopIds.toMutableList()
            this.meta = meta.toMutableList()
        }
        override suspend fun instanceCount(): Int {
            blockInstanceCountEntered?.countDown()
            if (blockInstanceCountRelease?.await(10, TimeUnit.SECONDS) == false) {
                throw IOException("timed out waiting for the test loader release")
            }
            if (failInstanceCount) throw IOException("injected Room read failure")
            return instances.size
        }
        override suspend fun loadThinkingRules(instanceId: String) = thinkingRules.filter { it.providerInstanceId == instanceId }
        override suspend fun loadAllThinkingRules() = thinkingRules.toList()
        override suspend fun upsertThinkingRule(row: ProviderThinkingRuleEntity) {
            thinkingRules.removeAll { it.id == row.id }
            thinkingRules += row
        }
        override suspend fun deleteThinkingRule(id: String) { thinkingRules.removeAll { it.id == id } }
        override suspend fun deleteThinkingRulesForInstance(instanceId: String) {
            thinkingRules.removeAll { it.providerInstanceId == instanceId }
        }
        override suspend fun replaceThinkingRules(instanceId: String, rows: List<ProviderThinkingRuleEntity>) {
            deleteThinkingRulesForInstance(instanceId)
            thinkingRules.addAll(rows)
        }
    }

    private class MemoryPrefs : SharedPreferences {
        val values = mutableMapOf<String, Any?>()
        var commitResult = true
        var throwOnRead = false

        private fun checkReadable() { if (throwOnRead) throw IllegalStateException("injected preferences read failure") }
        override fun getAll(): MutableMap<String, *> { checkReadable(); return values }
        override fun getString(key: String, defValue: String?): String? { checkReadable(); return values[key] as? String ?: defValue }
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? {
            checkReadable()
            @Suppress("UNCHECKED_CAST")
            return (values[key] as? MutableSet<String>) ?: defValues
        }
        override fun getInt(key: String, defValue: Int): Int { checkReadable(); return values[key] as? Int ?: defValue }
        override fun getLong(key: String, defValue: Long): Long { checkReadable(); return values[key] as? Long ?: defValue }
        override fun getFloat(key: String, defValue: Float): Float { checkReadable(); return values[key] as? Float ?: defValue }
        override fun getBoolean(key: String, defValue: Boolean): Boolean { checkReadable(); return values[key] as? Boolean ?: defValue }
        override fun contains(key: String): Boolean { checkReadable(); return values.containsKey(key) }
        override fun edit(): SharedPreferences.Editor = Editor()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private inner class Editor : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            private var clearAll = false
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { pending[key] = values }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { removed += key }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                if (!commitResult) return false
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) values.clear()
                removed.forEach(values::remove)
                values.putAll(pending)
            }
        }
    }
}

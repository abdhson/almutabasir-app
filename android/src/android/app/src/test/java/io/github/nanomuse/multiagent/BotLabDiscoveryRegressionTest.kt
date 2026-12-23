package io.github.nanomuse.multiagent

import androidx.sqlite.db.SupportSQLiteQuery
import com.openminis.app.data.db.ChatDao
import com.openminis.app.data.repository.ChatRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class BotLabDiscoveryRegressionTest {
    private fun repository(queries: MutableList<SupportSQLiteQuery>): ChatRepository {
        val dao = Proxy.newProxyInstance(ChatDao::class.java.classLoader, arrayOf(ChatDao::class.java)) { _, method, args ->
            when (method.name) {
                "runSessionsMetaQuery", "runMessageSearchQuery" -> {
                    queries += args!![0] as SupportSQLiteQuery
                    emptyList<Any>()
                }
                else -> error("Unexpected DAO access: ${method.name}")
            }
        } as ChatDao
        return ChatRepository(dao)
    }

    @Test fun `offloaded session list excludes lab source and reserved lab identifiers`() = runBlocking {
        val queries = mutableListOf<SupportSQLiteQuery>()
        repository(queries).querySessionsMeta(null, null, 20, null, null)
        val sql = queries.single().sql
        assertTrue(sql.contains("s.source != 'bot_lab'"))
        assertTrue(sql.contains("s.id NOT GLOB '__lab__*'"))
    }

    @Test fun `message search excludes lab even when its identifier is supplied`() = runBlocking {
        val queries = mutableListOf<SupportSQLiteQuery>()
        repository(queries).searchMessages(listOf("__lab__saqr"), listOf("مرحبا"), 20, null, null)
        val sql = queries.single().sql
        assertTrue(sql.contains("s.id = m.session_id"))
        assertTrue(sql.contains("s.source != 'bot_lab'"))
        assertTrue(sql.contains("s.id NOT GLOB '__lab__*'"))
        assertTrue(sql.contains("m.session_id IN (?)"))
    }
}

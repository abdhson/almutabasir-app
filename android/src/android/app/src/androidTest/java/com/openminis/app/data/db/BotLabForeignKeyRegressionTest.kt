package com.openminis.app.data.db

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.data.repository.BotRepository
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.ui.bots.BotLabSessionCleanup
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BotLabForeignKeyRegressionTest {
    private lateinit var database: AppDatabase

    @Before fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After fun tearDown() { database.close() }

    @Test fun unsavedSaqrKeepsParentThroughNullEffectDisposalAndAcceptsGreeting() = runBlocking {
        val dao = database.chatDao()
        val bots = BotRepository(database)
        var currentId: String? = null
        val initialEffect = BotLabSessionCleanup(currentId, {}, { runBlocking { bots.discardLabSession(it) } })
        val lab = bots.createLabSession("صقر", "gemini-3.1-flash-lite", "تجريبي", 1)
        currentId = lab.id
        initialEffect.dispose()
        assertNotNull(dao.getSessionById(currentId))
        assertNull(lab.botId) // A draft bot needs no saved bots-table parent.
        assertEquals("تجريبي", lab.botSystemPromptSnapshot)
        dao.appendWithPreview(MessageEntity("greeting", lab.id, "user", "[{\"type\":\"text\",\"value\":\"مرحبا\"}]", 1, sortOrder = 0), "مرحبا")
        assertEquals(1, dao.loadMessages(lab.id).size)
        database.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { cursor ->
            assertEquals(0, cursor.count)
        }
    }

    @Test fun labHiddenOnlyFromDiscoveryNotDirectLookupOrMessages() = runBlocking {
        val dao = database.chatDao()
        val lab = BotRepository(database).createLabSession("صقر", "gemini-3.1-flash-lite", "تجريبي", 1)
        dao.insertSession(ChatSessionEntity("public", "مرحبا", "model", 1, 1))
        dao.appendWithPreview(MessageEntity("lab-msg", lab.id, "user", "مرحبا", 1, sortOrder = 0), null)
        dao.appendWithPreview(MessageEntity("public-msg", "public", "user", "مرحبا", 1, sortOrder = 0), null)
        assertEquals(listOf("public"), dao.listSessions().map { it.id })
        assertEquals(listOf("public"), dao.searchSessions("%مرحبا%").map { it.id })
        assertNotNull(dao.getSessionById(lab.id))
        assertEquals(1, dao.loadMessages(lab.id).size)
        val chats = ChatRepository(dao)
        assertEquals(listOf("public"), chats.querySessionsMeta(null, null, 20, null, null).map { it.id })
        assertTrue(chats.searchMessages(listOf(lab.id), listOf("مرحبا"), 20, null, null).isEmpty())
        BotRepository(database).discardLabSession(lab.id)
        assertNull(dao.getSessionById(lab.id))
        assertTrue(dao.loadMessages(lab.id).isEmpty())
        assertNotNull(dao.getSessionById("public"))
    }
}

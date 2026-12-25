package com.openminis.app.data.repository

import androidx.room.withTransaction
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.BotEntity
import com.openminis.app.data.db.ChatSessionEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID

internal fun botEntryBinding(modelEntryId: String): String =
    "{\"type\":\"entry\",\"entryId\":${org.json.JSONObject.quote(modelEntryId)}}"

class BotRepository(private val database: AppDatabase) {
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val botDao = database.botDao()
    private val chatDao = database.chatDao()

    fun observeBots(): Flow<List<BotEntity>> = botDao.observeBots()
    suspend fun getBot(id: String): BotEntity? = botDao.getBot(id)

    suspend fun save(
        existingId: String?,
        name: String,
        iconKey: String,
        description: String,
        systemPrompt: String,
        modelEntryId: String,
        providerInstanceId: String,
        mcpIdsJson: String = "[]",
    ): BotEntity {
        val cleanName = name.trim().take(BotEntity.MAX_NAME_LENGTH)
        require(cleanName.isNotEmpty()) { "Bot name is required" }
        require(systemPrompt.length <= BotEntity.MAX_PROMPT_LENGTH) { "Bot instructions are too long" }
        val now = System.currentTimeMillis()
        val old = existingId?.let { botDao.getBot(it) }
        val bot = BotEntity(
            id = existingId ?: UUID.randomUUID().toString(),
            name = cleanName,
            iconKey = iconKey.ifBlank { "smart_toy" },
            description = description.trim().take(BotEntity.MAX_DESCRIPTION_LENGTH),
            systemPrompt = systemPrompt.trim(),
            modelEntryId = modelEntryId,
            providerInstanceId = providerInstanceId,
            mcpIdsJson = mcpIdsJson,
            createdAt = old?.createdAt ?: now,
            updatedAt = now,
            configVersion = if (old == null) 1 else old.configVersion + 1,
        )
        botDao.insertBot(bot)
        return bot
    }

    suspend fun copy(bot: BotEntity): BotEntity = save(
        existingId = null,
        name = "${bot.name} (نسخة)",
        iconKey = bot.iconKey,
        description = bot.description,
        systemPrompt = bot.systemPrompt,
        modelEntryId = bot.modelEntryId,
        providerInstanceId = bot.providerInstanceId,
        mcpIdsJson = bot.mcpIdsJson,
    )

    /** Deletes only the requested bot and sessions whose bot_id equals it. */
    suspend fun deleteBotAndSessions(botId: String) {
        database.withTransaction {
            chatDao.deleteMessagesForBot(botId)
            chatDao.deleteSessionsForBot(botId)
            botDao.deleteBot(botId)
        }
    }

    suspend fun createBotSession(bot: BotEntity): ChatSessionEntity {
        val now = System.currentTimeMillis()
        val session = ChatSessionEntity(
            id = UUID.randomUUID().toString(),
            title = bot.name,
            modelId = bot.modelEntryId,
            createdAt = now,
            updatedAt = now,
            modelBinding = botEntryBinding(bot.modelEntryId),
            source = "bot",
            botId = bot.id,
            botSystemPromptSnapshot = bot.systemPrompt,
            botConfigVersion = bot.configVersion,
        )
        chatDao.insertSession(session)
        return session
    }

    suspend fun createLabSession(
        name: String,
        modelEntryId: String,
        systemPrompt: String,
        configVersion: Int,
    ): ChatSessionEntity {
        val now = System.currentTimeMillis()
        val session = ChatSessionEntity(
            id = "__lab__${UUID.randomUUID()}",
            title = "Lab: $name",
            modelId = modelEntryId,
            createdAt = now,
            updatedAt = now,
            modelBinding = botEntryBinding(modelEntryId),
            source = "bot_lab",
            botId = null,
            botSystemPromptSnapshot = systemPrompt,
            botConfigVersion = configVersion,
        )
        chatDao.insertSession(session)
        return session
    }

    suspend fun discardLabSession(sessionId: String) {
        database.withTransaction {
            chatDao.deleteMessages(sessionId)
            chatDao.deleteSession(sessionId)
        }
    }

    fun discardLabSessionEventually(sessionId: String) {
        cleanupScope.launch { discardLabSession(sessionId) }
    }

    suspend fun existingSessionForBot(botId: String): ChatSessionEntity? =
        chatDao.listSessionsForBot(botId).firstOrNull()
}

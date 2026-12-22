package com.openminis.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface BotDao {
    @Query("SELECT * FROM bots WHERE is_archived = 0 ORDER BY updated_at DESC")
    fun observeBots(): Flow<List<BotEntity>>

    @Query("SELECT * FROM bots WHERE id = :id LIMIT 1")
    suspend fun getBot(id: String): BotEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBot(bot: BotEntity)

    @Query("DELETE FROM bots WHERE id = :id")
    suspend fun deleteBot(id: String)

    @Query("UPDATE bots SET name = :name, icon_key = :iconKey, description = :description, system_prompt = :systemPrompt, model_entry_id = :modelEntryId, provider_instance_id = :providerInstanceId, mcp_ids_json = :mcpIdsJson, updated_at = :updatedAt, config_version = :configVersion WHERE id = :id")
    suspend fun updateBot(
        id: String,
        name: String,
        iconKey: String,
        description: String,
        systemPrompt: String,
        modelEntryId: String,
        providerInstanceId: String,
        mcpIdsJson: String,
        updatedAt: Long,
        configVersion: Int,
    )
}

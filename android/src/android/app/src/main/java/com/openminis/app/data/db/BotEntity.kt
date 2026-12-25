package com.openminis.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Persistent local definition of a user-created Lab & Bots bot. */
@Entity(
    tableName = "bots",
    indices = [Index(value = ["updated_at"], name = "index_bots_updated_at")],
)
data class BotEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "icon_key") val iconKey: String,
    val description: String,
    @ColumnInfo(name = "system_prompt") val systemPrompt: String,
    @ColumnInfo(name = "model_entry_id") val modelEntryId: String,
    @ColumnInfo(name = "provider_instance_id") val providerInstanceId: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "is_archived") val isArchived: Boolean = false,
    @ColumnInfo(name = "memory_policy") val memoryPolicy: String = MEMORY_INHERIT,
    /** JSON array of MCP ids only; credentials stay in MCPRepository/OAuthStore. */
    @ColumnInfo(name = "mcp_ids_json") val mcpIdsJson: String = "[]",
    @ColumnInfo(name = "config_version") val configVersion: Int = 1,
) {
    companion object {
        const val MEMORY_INHERIT = "INHERIT"
        const val MAX_NAME_LENGTH = 80
        const val MAX_DESCRIPTION_LENGTH = 240
        const val MAX_PROMPT_LENGTH = 32_000
    }
}

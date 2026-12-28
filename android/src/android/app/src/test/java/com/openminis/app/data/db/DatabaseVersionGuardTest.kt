package com.openminis.app.data.db

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [T-android-downgrade-compat] Keeps the guard's version constant honest.
 *
 * [DatabaseVersionGuard.CODE_DB_VERSION] and [AppDatabase]'s `@Database`
 * annotation share one compile-time constant because the annotation has BINARY
 * retention — it is genuinely not readable via reflection at runtime. Keeping
 * one source of truth prevents drift in both directions:
 *
 *  - constant too LOW → the guard fires on every launch of a healthy install
 *    and users get a "your data is from a newer version" screen forever;
 *  - constant too HIGH → the guard never fires and a real downgrade goes back
 *    to crashing at first database access.
 *
 * The direct assertion below checks the shared source of truth, while the
 * separate schema-export test keeps Room's migration metadata present.
 */
class DatabaseVersionGuardTest {

    private val schemaDir = File("schemas/com.openminis.app.data.db.AppDatabase")

    private fun exportedVersions(): List<Int> =
        (schemaDir.listFiles { f -> f.extension == "json" } ?: emptyArray())
            .mapNotNull { it.nameWithoutExtension.toIntOrNull() }
            .sorted()

    @Test
    fun `schema json is exported`() {
        assertTrue(
            "No exported Room schema found at ${schemaDir.absolutePath}. " +
                "exportSchema must stay true and room.schemaLocation must stay configured, " +
                "or MigrationTestHelper has nothing to replay.",
            exportedVersions().isNotEmpty(),
        )
    }

    @Test
    fun `guard constant matches AppDatabase version`() {
        assertEquals(14, APP_DATABASE_VERSION)
        assertEquals(
            "DatabaseVersionGuard.CODE_DB_VERSION must match AppDatabase version",
            APP_DATABASE_VERSION,
            DatabaseVersionGuard.CODE_DB_VERSION,
        )
    }

    /** The exported schema must actually contain the four attribution columns. */
    @Test
    fun `exported schema has the attribution columns`() {
        val latest = exportedVersions().lastOrNull() ?: return
        val json = JSONObject(File(schemaDir, "$latest.json").readText())
        val entities = json.getJSONObject("database").getJSONArray("entities")
        var messages: JSONObject? = null
        for (i in 0 until entities.length()) {
            val e = entities.getJSONObject(i)
            if (e.getString("tableName") == "messages") messages = e
        }
        requireNotNull(messages) { "messages table missing from exported schema" }

        val fields = messages.getJSONArray("fields")
        val byName = buildMap {
            for (i in 0 until fields.length()) {
                val f = fields.getJSONObject(i)
                put(f.getString("columnName"), f)
            }
        }
        for (col in listOf("model_id", "model_display_name", "provider_type", "provider_instance_id")) {
            val f = byName[col] ?: error("$col missing from exported messages schema")
            // Nullability is load-bearing: NULL is how the Usage page tells a
            // pre-migration row apart from a measured one, and it is what lets
            // an older build INSERT without knowing these columns.
            assertTrue("$col must be nullable", !f.getBoolean("notNull"))
        }
    }
}

package io.github.nanomuse.connectors

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

class ConnectorsArabicTest {
    private val asset: File = listOf(
        "src/main/assets/nanomuse/connectors.json",
        "app/src/main/assets/nanomuse/connectors.json",
    ).map(::File).first { it.isFile }

    @Test fun `every bundled connector has an Arabic description`() {
        val (_, connectors) = ConnectorsCatalogue.parse(asset.readText())
        assertTrue(connectors.isNotEmpty())
        val missing = connectors.filter { c ->
            val ar = ConnectorArabicDescriptions.forId(c.id)
            ar.isNullOrBlank() || c.about(Locale("ar")) != ar
        }.map { it.id }
        assertTrue("Missing Arabic descriptions for: $missing", missing.isEmpty())
    }
}

package com.openminis.app.ui.chat

/** XML 1.0 attribute escaping for attachment metadata generated locally. */
internal object AttachmentMetadataXml {
    fun escapeAttribute(value: String): String = buildString(value.length) {
        var offset = 0
        while (offset < value.length) {
            val codePoint = value.codePointAt(offset)
            when (codePoint) {
                '&'.code -> append("&amp;")
                '<'.code -> append("&lt;")
                '>'.code -> append("&gt;")
                '"'.code -> append("&quot;")
                '\''.code -> append("&apos;")
                '\t'.code -> append("&#9;")
                '\n'.code -> append("&#10;")
                '\r'.code -> append("&#13;")
                else -> if (isXml10Character(codePoint)) appendCodePoint(codePoint)
            }
            offset += Character.charCount(codePoint)
        }
    }

    private fun isXml10Character(codePoint: Int): Boolean =
        codePoint == 0x9 || codePoint == 0xA || codePoint == 0xD ||
            codePoint in 0x20..0xD7FF || codePoint in 0xE000..0xFFFD ||
            codePoint in 0x10000..0x10FFFF
}

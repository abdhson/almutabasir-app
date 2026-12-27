package com.openminis.app.sandbox

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

internal const val MAX_COMMAND_CAPTURE_CHARS = 50_000
internal const val MAX_LIVE_LINE_CHARS = 8_192

/** Bounded head/tail capture with an explicit truncation marker. */
internal class BoundedCommandOutput(
    private val maxChars: Int = MAX_COMMAND_CAPTURE_CHARS,
) {
    private val markerReserve = 96
    private val retainedChars = maxChars - markerReserve
    private val headLimit = retainedChars / 2
    private val tailLimit = retainedChars - headLimit
    private var complete: StringBuilder? = StringBuilder()
    private val head = StringBuilder(headLimit)
    private val tail = StringBuilder(tailLimit)
    private var totalChars = 0L

    init {
        require(maxChars > markerReserve + 8) { "maxChars must leave room for the truncation marker" }
    }

    val isTruncated: Boolean
        get() = complete == null

    fun append(text: String) {
        if (text.isEmpty()) return
        totalChars += text.length
        val current = complete
        if (current != null && current.length + text.length <= maxChars) {
            current.append(text)
            return
        }

        if (current != null) {
            val combined = current.toString() + text
            complete = null
            head.append(combined, 0, minOf(headLimit, combined.length))
            val tailStart = maxOf(head.length, combined.length - tailLimit)
            tail.append(combined, tailStart, combined.length)
            return
        }

        tail.append(text)
        if (tail.length > tailLimit) tail.delete(0, tail.length - tailLimit)
    }

    fun snapshot(): String {
        val current = complete
        if (current != null) return current.toString()
        val omitted = (totalChars - head.length - tail.length).coerceAtLeast(0)
        val marker = "\n[output truncated: $omitted characters omitted]\n"
        val markerRoom = (maxChars - head.length - tail.length).coerceAtLeast(0)
        return head.toString() + marker.take(markerRoom) + tail.toString()
    }
}

/** Emits only completed lines; an overlong line is withheld from live UI output. */
internal class CompleteLineBuffer(
    private val maxLineChars: Int = MAX_LIVE_LINE_CHARS,
) {
    private val pending = StringBuilder()
    private var droppingLongLine = false
    private var finished = false

    init {
        require(maxLineChars > 0)
    }

    fun append(text: String): List<String> {
        if (finished || text.isEmpty()) return emptyList()
        val ready = mutableListOf<String>()
        for (char in text) {
            if (char == '\n') {
                emitCurrent(ready)
                pending.setLength(0)
                droppingLongLine = false
            } else if (!droppingLongLine) {
                if (pending.length < maxLineChars) {
                    pending.append(char)
                } else {
                    pending.setLength(0)
                    droppingLongLine = true
                }
            }
        }
        return ready
    }

    fun finish(): List<String> {
        if (finished) return emptyList()
        finished = true
        val ready = mutableListOf<String>()
        emitCurrent(ready)
        pending.setLength(0)
        droppingLongLine = false
        return ready
    }

    private fun emitCurrent(ready: MutableList<String>) {
        if (droppingLongLine) {
            ready += "[Long terminal line omitted from live stream]"
        } else {
            val line = pending.toString().replace("\r", "")
            if (line.isNotEmpty()) ready += line
        }
    }
}

/** Stateful UTF-8 decoding so a multi-byte character may span any number of reads. */
internal class StreamingUtf8Decoder {
    private val decoder = StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    // Kept in write mode between calls. compact() preserves any incomplete
    // UTF-8 sequence left by decode(false) at the start of the next batch.
    private var input = ByteBuffer.allocate(4096)
    private var finished = false

    fun decode(bytes: ByteArray, length: Int): String {
        check(!finished) { "decoder already finished" }
        require(length in 0..bytes.size)
        ensureWriteCapacity(length)
        input.put(bytes, 0, length)
        input.flip()
        return try {
            decodeInto(input, endOfInput = false)
        } finally {
            input.compact()
        }
    }

    fun finish(): String {
        if (finished) return ""
        finished = true
        input.flip()
        return decodeInto(input, endOfInput = true)
    }

    private fun ensureWriteCapacity(additional: Int) {
        if (input.remaining() >= additional) return
        val required = input.position() + additional
        val expanded = ByteBuffer.allocate(maxOf(input.capacity() * 2, required))
        input.flip()
        expanded.put(input)
        input = expanded
    }

    private fun decodeInto(input: ByteBuffer, endOfInput: Boolean): String {
        var output = CharBuffer.allocate(maxOf(8, (input.remaining() * decoder.maxCharsPerByte()).toInt() + 4))
        while (true) {
            val result = decoder.decode(input, output, endOfInput)
            if (result.isOverflow) {
                output = grow(output)
                continue
            }
            result.throwException()
            break
        }
        if (endOfInput) {
            while (true) {
                val result = decoder.flush(output)
                if (result.isOverflow) {
                    output = grow(output)
                    continue
                }
                result.throwException()
                break
            }
        }
        output.flip()
        return output.toString()
    }

    private fun grow(buffer: CharBuffer): CharBuffer {
        val expanded = CharBuffer.allocate(buffer.capacity() * 2)
        buffer.flip()
        expanded.put(buffer)
        return expanded
    }
}

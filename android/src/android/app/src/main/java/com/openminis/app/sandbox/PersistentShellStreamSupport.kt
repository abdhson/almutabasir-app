package com.openminis.app.sandbox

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

/** Decodes only complete UTF-8 sequences and carries an incomplete trailing sequence across reads. */
internal class StreamingUtf8Decoder {
    private var pendingBytes = ByteArray(0)
    private var finished = false

    fun decode(bytes: ByteArray, length: Int): String {
        check(!finished) { "decoder already finished" }
        require(length in 0..bytes.size)

        val combined = ByteArray(pendingBytes.size + length)
        pendingBytes.copyInto(combined)
        bytes.copyInto(combined, destinationOffset = pendingBytes.size, startIndex = 0, endIndex = length)

        val completeLength = completeUtf8PrefixLength(combined)
        pendingBytes = combined.copyOfRange(completeLength, combined.size)
        return if (completeLength == 0) "" else String(combined, 0, completeLength, StandardCharsets.UTF_8)
    }

    fun finish(): String {
        if (finished) return ""
        finished = true
        val trailing = pendingBytes
        pendingBytes = ByteArray(0)
        // The String UTF-8 decoder replaces any final incomplete sequence, as the
        // previous CharsetDecoder was configured to do on end-of-input.
        return if (trailing.isEmpty()) "" else String(trailing, StandardCharsets.UTF_8)
    }

    /** Returns the largest prefix ending at a code-point boundary. */
    private fun completeUtf8PrefixLength(bytes: ByteArray): Int {
        var index = 0
        while (index < bytes.size) {
            val first = bytes[index].toInt() and 0xff
            val sequenceLength = when (first) {
                in 0xc2..0xdf -> 2
                in 0xe0..0xef -> 3
                in 0xf0..0xf4 -> 4
                else -> 1
            }
            if (sequenceLength == 1) {
                index++
                continue
            }

            val available = bytes.size - index
            val checkedLength = minOf(sequenceLength, available)
            var validPrefix = true
            for (offset in 1 until checkedLength) {
                if ((bytes[index + offset].toInt() and 0xc0) != 0x80) {
                    validPrefix = false
                    break
                }
            }
            if (validPrefix && checkedLength > 1) {
                val second = bytes[index + 1].toInt() and 0xff
                validPrefix = when (first) {
                    0xe0 -> second >= 0xa0
                    0xed -> second <= 0x9f
                    0xf0 -> second >= 0x90
                    0xf4 -> second <= 0x8f
                    else -> true
                }
            }
            if (!validPrefix) {
                // Let the platform decoder replace malformed bytes instead of
                // mistaking them for a valid, incomplete trailing character.
                index++
            } else if (available < sequenceLength) {
                return index
            } else {
                index += sequenceLength
            }
        }
        return index
    }
}

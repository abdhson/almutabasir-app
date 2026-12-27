package com.openminis.app.sandbox

import java.io.ByteArrayOutputStream
import java.io.File

/** Pure-JVM path policy shared by sandbox resolvers and their unit tests. */
internal object SandboxPathContainment {
    /**
     * Resolve a relative path below [root], rejecting lexical traversal and any
     * canonical target (including symlink targets) outside the canonical root.
     */
    fun resolveWithin(root: File, relativePath: String): File? {
        if (relativePath.startsWith('/') || relativePath.startsWith('\\')) return null
        if (relativePath.split('/', '\\').any { it == ".." }) return null
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return null
        val candidate = runCatching { File(canonicalRoot, relativePath).canonicalFile }.getOrNull() ?: return null
        return candidate.takeIf { isContained(canonicalRoot, it) }
    }

    /** Canonical (symlink-aware) containment test. Equality means the root itself. */
    fun isContained(root: File, candidate: File): Boolean {
        val canonicalRoot = runCatching { root.canonicalFile.toPath().normalize() }.getOrNull() ?: return false
        val canonicalCandidate = runCatching { candidate.canonicalFile.toPath().normalize() }.getOrNull() ?: return false
        return canonicalCandidate == canonicalRoot || canonicalCandidate.startsWith(canonicalRoot)
    }

    /**
     * Percent-decode a URI path exactly once. Unlike URLDecoder, '+' remains
     * literal. Malformed escapes are retained verbatim so callers can report a
     * normal unresolved-path error rather than crashing.
     */
    fun decodeUriPathOnce(value: String): String {
        if ('%' !in value) return value
        val out = ByteArrayOutputStream(value.length)
        var i = 0
        while (i < value.length) {
            if (value[i] == '%' && i + 2 < value.length) {
                val byte = value.substring(i + 1, i + 3).toIntOrNull(16)
                if (byte != null) {
                    out.write(byte)
                    i += 3
                    continue
                }
            }
            val codePoint = value.codePointAt(i)
            out.write(String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8))
            i += Character.charCount(codePoint)
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}

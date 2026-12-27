package com.openminis.app.sandbox

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxPathContainmentTest {
    @Test
    fun `allows ordinary children and rejects lexical traversal`() {
        val root = Files.createTempDirectory("sandbox-root").toFile()
        try {
            val child = SandboxPathContainment.resolveWithin(root, "workspace/note.txt")
            assertNotNull(child)
            assertTrue(SandboxPathContainment.isContained(root, child!!))
            assertNull(SandboxPathContainment.resolveWithin(root, "../outside.txt"))
            assertNull(SandboxPathContainment.resolveWithin(root, "workspace/../../outside.txt"))
            assertNull(SandboxPathContainment.resolveWithin(root, "/etc/passwd"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `rejects encoded traversal after caller URI decoding`() {
        val root = Files.createTempDirectory("sandbox-encoded").toFile()
        try {
            val decoded = SandboxPathContainment.decodeUriPathOnce("%2e%2e/outside.txt")
            assertEquals("../outside.txt", decoded)
            assertNull(SandboxPathContainment.resolveWithin(root, decoded))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `rejects a symlink that escapes the canonical root`() {
        val parent = Files.createTempDirectory("sandbox-symlink").toFile()
        val root = File(parent, "root").apply { mkdirs() }
        val outside = File(parent, "outside").apply { mkdirs() }
        try {
            File(outside, "secret.txt").writeText("secret")
            Files.createSymbolicLink(File(root, "escape").toPath(), outside.toPath())
            assertNull(SandboxPathContainment.resolveWithin(root, "escape/secret.txt"))
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun `allows a symlink that remains within the canonical root`() {
        val root = Files.createTempDirectory("sandbox-internal-link").toFile()
        val target = File(root, "real").apply { mkdirs() }
        try {
            File(target, "note.txt").writeText("inside")
            Files.createSymbolicLink(File(root, "alias").toPath(), target.toPath())
            val resolved = SandboxPathContainment.resolveWithin(root, "alias/note.txt")
            assertEquals(File(target, "note.txt").canonicalFile, resolved)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `URI decoding does not treat plus as a space`() {
        assertEquals("workspace/a+b/my file.txt", SandboxPathContainment.decodeUriPathOnce("workspace/a+b/my%20file.txt"))
    }
}

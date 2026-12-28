package com.openminis.app.sandbox

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class SessionCommandLockRegistryTest {
    @Test
    fun `lock generation remains stable and commands queued behind old owner`() = runBlocking {
        val registry = SessionCommandLockRegistry()
        val firstLease = registry.acquire("same-session")
        val firstLock = firstLease.mutex
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        var secondLease: SessionCommandLockRegistry.Lease? = null
        var firstJob: Deferred<Unit>? = null
        var secondJob: Deferred<Unit>? = null

        try {
            val first = async(Dispatchers.Default) {
                firstLock.withLock {
                    order += "first-enter"
                    firstEntered.complete(Unit)
                    releaseFirst.await()
                    order += "first-exit"
                }
            }
            firstJob = first
            firstEntered.await()

            registry.retire("same-session")
            // A command already queued as termination occurs still shares the same generation.
            secondLease = registry.acquire("same-session")
            assertSame(firstLock, secondLease!!.mutex)
            val secondEntered = CompletableDeferred<Unit>()
            val second = async(Dispatchers.Default) {
                secondLease!!.mutex.withLock {
                    order += "second-enter"
                    secondEntered.complete(Unit)
                    Unit
                }
            }
            secondJob = second

            releaseFirst.complete(Unit)
            first.await()
            second.await()
            secondEntered.await()

            assertEquals(listOf("first-enter", "first-exit", "second-enter"), order)
        } finally {
            releaseFirst.complete(Unit)
            firstJob?.cancelAndJoin()
            secondJob?.cancelAndJoin()
            firstLease.close()
            secondLease?.close()
        }

        val replacement = registry.acquire("same-session")
        try {
            assertNotSame(firstLock, replacement.mutex)
        } finally {
            replacement.close()
        }
    }
}

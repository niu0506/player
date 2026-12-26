package io.github.niu0506.player

import io.github.niu0506.player.data.withOrderedRetry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Test

class OrderedRetryTest {

    @Test
    fun `retry holds the lock so later writes cannot overtake`() = runBlocking {
        val mutex = Mutex()
        val events = mutableListOf<String>()
        val firstStarted = CompletableDeferred<Unit>()
        var firstAttempts = 0

        val first = launch(Dispatchers.Default) {
            withOrderedRetry(mutex, maxAttempts = 2, retryDelayMs = 20) {
                firstAttempts++
                if (firstAttempts == 1) {
                    firstStarted.complete(Unit)
                    throw IllegalStateException("first attempt fails")
                }
                events += "first-success"
            }
        }
        firstStarted.await()
        val second = launch(Dispatchers.Default) {
            withOrderedRetry(mutex, maxAttempts = 1, retryDelayMs = 0) {
                events += "second-success"
            }
        }
        first.join()
        second.join()

        assertEquals(listOf("first-success", "second-success"), events)
    }
}

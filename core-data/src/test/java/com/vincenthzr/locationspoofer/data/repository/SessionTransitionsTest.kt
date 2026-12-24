package com.vincenthzr.locationspoofer.data.repository

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionTransitionsTest {
    @Test fun cancellationDoesNotSplitPublicationFromServiceWork() = runBlocking {
        withTimeout(5_000) {
            val transitions = SessionTransitions()
            val published = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val events = mutableListOf<String>()
            val start = launch {
                transitions.run {
                    events.add("publish")
                    published.complete(Unit)
                    withTimeout(3_000) { finish.await() }
                    events.add("service")
                }
            }
            published.await()
            start.cancel()
            val stale = launch(start = CoroutineStart.UNDISPATCHED) { transitions.run { events.add("cancelled") } }
            stale.cancelAndJoin()
            val stop = launch(start = CoroutineStart.UNDISPATCHED) { transitions.run { events.add("stop") } }
            finish.complete(Unit)
            start.join()
            stop.join()
            assertEquals(listOf("publish", "service", "stop"), events)
        }
    }
}

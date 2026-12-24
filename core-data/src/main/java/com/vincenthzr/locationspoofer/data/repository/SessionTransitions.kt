package com.vincenthzr.locationspoofer.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Acquire before ConfigManager's write lock. Root and service work runs outside that inner lock. */
internal class SessionTransitions {
    private val mutex = Mutex()

    suspend fun run(block: suspend () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        // Waiting is cancellable. Finish an admitted transition even if the caller goes away.
        mutex.withLock { withContext(NonCancellable) { block() } }
    }
}

package com.vincenthzr.locationspoofer.utils

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class PendingPublicationTest {
    private val pending = PendingPublication()
    private val calls = mutableListOf<String>()
    private fun point(lat: Double) = JSONObject()
        .put("active", true).put("lat", lat).put("lng", 120.0)
        .put("sim_mode", "STILL").put("start_timestamp", 123L)

    @Test fun retryCompletesOnlyLatestPointOnce() {
        pending.accept(point(30.0), null) { calls.add("old") }
        val latest = point(31.0)
        pending.accept(latest, null) { calls.add("latest") }
        assertEquals(emptyList<String>(), calls)
        pending.complete(latest)
        pending.complete(latest)
        assertEquals(listOf("latest"), calls)
    }

    @Test fun environmentPatchRetainsCompletionAndUsesFinalSnapshot() {
        val base = point(30.0)
        pending.accept(base, null) { calls.add(it.getString("wifi_json")) }
        val patched = JSONObject(base.toString()).put("wifi_json", "new")
        pending.accept(patched, base, null)
        pending.complete(patched)
        assertEquals(listOf("new"), calls)
    }

    @Test fun motionOrPositionChangeSupersedesPoint() {
        val base = point(30.0)
        for (next in listOf(point(31.0), point(30.0).put("sim_mode", "JOYSTICK"),
            point(30.0).put("start_timestamp", 456L))) {
            pending.accept(base, null) { calls.add("stale") }
            pending.accept(next, base, null)
            pending.complete(next)
        }
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun committedSessionChangeDropsOldCompletion() {
        pending.accept(point(30.0), null) { calls.add("stale") }
        pending.clear()
        pending.complete(point(31.0))
        assertEquals(emptyList<String>(), calls)
    }
}

package com.vincenthzr.locationspoofer.utils

import org.json.JSONObject

/** Owned by ConfigManager's write mutex. Never store a UI callback here. */
internal class PendingPublication {
    private var completion: ((JSONObject) -> Unit)? = null

    fun accept(snapshot: JSONObject, patchBase: JSONObject?, onPublished: ((JSONObject) -> Unit)?) {
        // Settings/environment patches inherit the pending position. A motion change supersedes it.
        if (patchBase == null ||
            patchBase.optDouble("lat") != snapshot.optDouble("lat") ||
            patchBase.optDouble("lng") != snapshot.optDouble("lng") ||
            positionKeys.any { patchBase.optString(it) != snapshot.optString(it) }
        ) {
            completion = onPublished
        }
    }

    fun complete(snapshot: JSONObject) {
        val callback = completion
        clear()
        callback?.invoke(snapshot)
    }

    fun clear() {
        completion = null
    }

    private val positionKeys = listOf("active", "sim_mode", "is_route_mode", "start_timestamp")
}

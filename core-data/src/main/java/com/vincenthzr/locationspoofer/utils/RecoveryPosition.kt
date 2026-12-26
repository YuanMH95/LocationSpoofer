package com.vincenthzr.locationspoofer.utils

internal fun parseRecoveryPosition(settings: Map<String, *>): Pair<Double, Double>? {
    if (settings["is_spoofing_active"] != true) return null
    val lat = (settings["last_spoofed_lat"] as? String)?.toDoubleOrNull() ?: return null
    val lng = (settings["last_spoofed_lng"] as? String)?.toDoubleOrNull() ?: return null
    if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
    return lat to lng
}

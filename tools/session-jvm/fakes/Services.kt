package com.vincenthzr.locationspoofer.utils

import android.content.Context
import com.vincenthzr.locationspoofer.data.model.RootSolution

class RootManager {
    suspend fun checkRootAccess(solution: RootSolution) = true
    var beforeGrant: suspend () -> Unit = {}
    suspend fun grantMockLocation(): Boolean {
        beforeGrant()
        return true
    }
    suspend fun revokeMockLocation() = true
    fun executeCommand(command: String) = "SUCCESS"
    suspend fun forceStopApps(packages: List<String>) = emptyList<Pair<String, Boolean>>()
    suspend fun testRootSetup(solution: RootSolution): Nothing = error("unexpected")
}
class LSPosedManager { fun isModuleActive() = true }
class SettingsManager(context: Context) {
    private val prefs = context.getSharedPreferences("app_settings", 0)
    fun recoveryPosition() = parseRecoveryPosition(prefs.all)
    var isSpoofingActive: Boolean
        get() = prefs.getBoolean("is_spoofing_active", false)
        set(value) { prefs.edit().putBoolean("is_spoofing_active", value).apply() }
    val lastSpoofedLat get() = prefs.getString("last_spoofed_lat", "0")!!
    val lastSpoofedLng get() = prefs.getString("last_spoofed_lng", "0")!!
    fun savePublishedPosition(lat: Double, lng: Double) {
        prefs.edit().putString("last_spoofed_lat", lat.toString()).putString("last_spoofed_lng", lng.toString()).apply()
        isSpoofingActive = true
    }
    fun getAppCoordinateSystems() = emptyMap<String, String>()
    fun getSystemHookPackages() = emptySet<String>()
    val rootSolution = "AUTO"
    val altitude = "0"
    val satelliteCount = "20"
    val realismLevel = 1
    val speedFluctuationPct = 1
    val mockWifi = true
    val mockCell = true
    val mockBluetooth = true
    val enableJitter = true
    val isSystemHookGlobalMode = false
    val vendorOverride = ""
    val forceLocationEnabled = false
    val debugDumpSystemServices = false
    val useGaitTemplate = false
    val gaitTemplate = ""
    val altitudeVariationM = 0.0
}

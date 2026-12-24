package com.vincenthzr.locationspoofer.data.repository

import android.content.Context
import android.location.LocationManager
import android.os.Build
import com.vincenthzr.locationspoofer.data.db.SavedRouteDao
import com.vincenthzr.locationspoofer.data.db.SavedRouteEntity
import com.vincenthzr.locationspoofer.data.model.RootSetupTestResult
import com.vincenthzr.locationspoofer.data.model.RootSolution
import com.vincenthzr.locationspoofer.data.model.RoutePoint
import com.vincenthzr.locationspoofer.data.state.SpoofingState
import com.vincenthzr.locationspoofer.utils.ConfigManager
import com.vincenthzr.locationspoofer.utils.LSPosedManager
import com.vincenthzr.locationspoofer.utils.RootManager
import com.vincenthzr.locationspoofer.utils.SettingsManager
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

class LocationRepository(
    private val configManager: ConfigManager,
    private val rootManager: RootManager,
    private val lsposedManager: LSPosedManager,
    private val settingsManager: SettingsManager,
    private val savedRouteDao: SavedRouteDao,
    private val spoofingServiceController: SpoofingServiceController
) {
    private val sessionCounter = AtomicLong(0L)

    /** 每次成功启动或停止模拟时递增，用于丢弃过期的异步位置更新任务 */
    val currentSessionId: Long get() = sessionCounter.get()

    val foregroundServiceFailures = ForegroundServiceFailures.flow

    private val pointUpdateSeq = AtomicLong()
    fun nextPointUpdate(): Long = pointUpdateSeq.incrementAndGet()
    fun isLatestPoint(sequence: Long): Boolean = pointUpdateSeq.get() == sequence

    data class PublishedPoint(val sessionId: Long, val sequence: Long, val lat: Double, val lng: Double)
    private val _publishedPoint = MutableSharedFlow<PublishedPoint>(
        extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val publishedPoint = _publishedPoint.asSharedFlow()
    private val _activeSession = MutableStateFlow<Long?>(null)
    val activeSession = _activeSession.asStateFlow()
    private val transitions = SessionTransitions()
    // One coherent pair even if an update finishes while the service request is being prepared.
    @Volatile var currentServicePosition = 0.0 to 0.0
        private set

    private val coldRestore = configManager.onColdPublication { context, snapshot ->
        transitions.run {
            // A manual start/stop may have won while the replay was in flight.
            if (currentSessionId != 0L || !settingsManager.isSpoofingActive) return@run false
            val lat = snapshot.getDouble("lat")
            val lng = snapshot.getDouble("lng")
            applyPosition(snapshot, lat, lng, "STILL", 0f, snapshot.optLong("start_timestamp"), false)
            SpoofingState.realismLevel = snapshot.optInt("realism_level", settingsManager.realismLevel)
            SpoofingState.speedFluctuationPct = snapshot.optInt("speed_fluctuation_pct", settingsManager.speedFluctuationPct)
            SpoofingState.routeDistanceOffset = 0.0
            settingsManager.savePublishedPosition(lat, lng)
            changeSession(true, lat, lng)
            startService(context)
            true
        }
    }

    private fun changeSession(active: Boolean, lat: Double, lng: Double) {
        currentServicePosition = lat to lng
        nextPointUpdate()
        SpoofingState.isActive = active
        val session = sessionCounter.incrementAndGet()
        _activeSession.value = if (active) session else null
    }

    private fun applyPosition(
        snapshot: JSONObject, lat: Double, lng: Double, mode: String, bearing: Float,
        timestamp: Long, route: Boolean
    ) {
        SpoofingState.latitude = lat
        SpoofingState.longitude = lng
        SpoofingState.startTimestamp = timestamp
        SpoofingState.simMode = mode
        SpoofingState.simBearing = bearing
        SpoofingState.routeJson = snapshot.optJSONArray("route_points")?.toString() ?: "[]"
        SpoofingState.isRouteMode = route
        SpoofingState.wifiJson = snapshot.optJSONObject("wifi_json")?.toString() ?: "[]"
        SpoofingState.cellJson = snapshot.optJSONArray("cell_json")?.toString() ?: "[]"
        SpoofingState.bluetoothJson = snapshot.optJSONArray("bluetooth_json")?.toString() ?: "[]"
        SpoofingState.enableJitter = snapshot.optBoolean("enable_jitter", true)
    }

    /** 用户在设置里选择的 root 方案；解析失败（脏数据/尚未设置）时退回 AUTO */
    private fun currentRootSolution(): RootSolution =
        try {
            RootSolution.valueOf(settingsManager.rootSolution)
        } catch (e: Exception) {
            RootSolution.AUTO
        }

    suspend fun checkRootAccess(): Boolean = rootManager.checkRootAccess(currentRootSolution())

    /** 检测 Root 权限与框架配置通道是否正常，返回完整诊断结果供设置页"测试"按钮展示 */
    suspend fun testRootSetup(): RootSetupTestResult = rootManager.testRootSetup(currentRootSolution())

    /** 强制停止目标 App，让它们下次启动时加载当前模块并订阅框架配置 */
    suspend fun forceStopApps(packages: List<String>) = rootManager.forceStopApps(packages)

    /** Only the boot receiver waits for the foreground-service request, within its timeout. */
    suspend fun recoverAfterBoot(context: Context, awaitColdRestore: Boolean = false): Boolean {
        val recoverySession = currentSessionId
        val restoring = coldRestore?.isCompleted == false
        val hasRoot = rootManager.checkRootAccess(currentRootSolution())
        // The session ID changes before grantMockLocation/startForeground finish.
        // Wait before checking the ID so a racing publication cannot end the broadcast early.
        if (awaitColdRestore) coldRestore?.join()
        if (currentSessionId != recoverySession || restoring) return hasRoot
        if (SpoofingState.isActive) {
            if (!spoofingServiceController.isRunning) transitions.run {
                if (currentSessionId == recoverySession && !spoofingServiceController.isRunning) {
                    startService(context)
                }
                true
            }
            return hasRoot
        }

        if (settingsManager.isSpoofingActive) {
            val lastLat = settingsManager.lastSpoofedLat.toDoubleOrNull() ?: 0.0
            val lastLng = settingsManager.lastSpoofedLng.toDoubleOrNull() ?: 0.0
            if (lastLat != 0.0 && lastLng != 0.0) {
                startSpoofing(
                    context, lastLat, lastLng,
                    "STILL", 0f, System.currentTimeMillis(),
                    emptyList(), false,
                    settingsManager.getAppCoordinateSystems(),
                    mockWifi = settingsManager.mockWifi,
                    mockCell = settingsManager.mockCell,
                    mockBluetooth = settingsManager.mockBluetooth,
                    enableJitter = settingsManager.enableJitter,
                    expectedSessionId = recoverySession
                )
            }
        } else if (spoofingServiceController.isRunning) {
            stopSpoofing(context, recoverySession)
        }

        return hasRoot
    }

    fun isModuleActive(): Boolean = lsposedManager.isModuleActive()

    suspend fun startSpoofing(
        context: Context,
        lat: Double,
        lng: Double,
        simMode: String,
        simBearing: Float,
        startTime: Long,
        routePoints: List<RoutePoint>,
        isRouteMode: Boolean,
        appCoordinateSystems: Map<String, String>,
        wifiJson: String = "[]",
        cellJson: String = "[]",
        bluetoothJson: String = "[]",
        mockWifi: Boolean = true,
        mockCell: Boolean = true,
        mockBluetooth: Boolean = true,
        enableJitter: Boolean = true,
        speedMs: Double = 0.0,
        stopAtDestination: Boolean = false,
        enableStepSimulation: Boolean = true,
        stepCadenceSpm: Int = 165,
        isAutoCadence: Boolean = true,
        expectedSessionId: Long? = null
    ): Boolean = transitions.run {
        if (expectedSessionId != null && expectedSessionId != currentSessionId) return@run false
        val realism = settingsManager.realismLevel
        val fluctuation = settingsManager.speedFluctuationPct
        val alt = settingsManager.altitude.toDoubleOrNull() ?: 0.0
        val satCount = settingsManager.satelliteCount.toIntOrNull() ?: 20
        val published = configManager.saveConfig(
            lat,
            lng,
            true,
            simMode,
            simBearing,
            startTime,
            routePoints,
            isRouteMode,
            wifiJson,
            appCoordinateSystems,
            cellJson,
            bluetoothJson,
            mockWifi,
            mockCell,
            mockBluetooth,
            enableJitter,
            alt,
            satCount,
            speedMs,
            stopAtDestination,
            enableStepSimulation,
            stepCadenceSpm,
            isAutoCadence,
            queueOnFailure = false,
            sessionRealism = realism to fluctuation,
            onPublished = {
                SpoofingState.realismLevel = realism
                SpoofingState.speedFluctuationPct = fluctuation
                SpoofingState.routeDistanceOffset = 0.0
                SpoofingState.latitude = lat
                SpoofingState.longitude = lng
                SpoofingState.startTimestamp = startTime
                SpoofingState.simMode = simMode
                SpoofingState.simBearing = simBearing
                SpoofingState.wifiJson = wifiJson
                SpoofingState.cellJson = cellJson
                SpoofingState.bluetoothJson = bluetoothJson
                SpoofingState.routeJson = routePointsToJson(routePoints)
                SpoofingState.isRouteMode = isRouteMode
                SpoofingState.enableJitter = enableJitter
                settingsManager.savePublishedPosition(lat, lng)
                changeSession(true, lat, lng)
            }
        )
        if (!published) return@run false

        startService(context)
        true
    }

    private suspend fun startService(context: Context) {
        // 与 stopSpoofing() 里的 revokeMockLocation() 对称：上一次停止模拟时会把
        // android:mock_location 重置为 default（用于避免被系统安全中心一直记录为"模拟中"），
        // 如果这里不重新授予，第二次开始模拟时该 AppOps 就会一直停留在 default，
        // 导致"模拟一次后关闭再开就再也无法模拟"。
        rootManager.grantMockLocation()
        // A newer static point may have been published while grantMockLocation suspended.
        val (lat, lng) = currentServicePosition
        val serviceStarted = spoofingServiceController.startForeground(context, lat, lng)
        if (!serviceStarted) {
            android.util.Log.w("LocationSpoofer", "Config published, but SpoofingService failed to start")
            ForegroundServiceFailures.report()
        }
    }

    suspend fun stopSpoofing(context: Context, expectedSessionId: Long? = null): Boolean = transitions.run {
        if (expectedSessionId != null && expectedSessionId != currentSessionId) return@run false
        val published = configManager.saveConfig(
            0.0,
            0.0,
            false,
            queueOnFailure = false,
            onPublished = {
                SpoofingState.latitude = 0.0
                SpoofingState.longitude = 0.0
                SpoofingState.wifiJson = "[]"
                SpoofingState.cellJson = "[]"
                SpoofingState.bluetoothJson = "[]"
                SpoofingState.routeJson = "[]"
                SpoofingState.isRouteMode = false
                settingsManager.isSpoofingActive = false
                changeSession(false, 0.0, 0.0)
            }
        )
        if (!published) return@run false

        // 1. 同步在当前进程清理所有可能残留的 TestProvider
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (lm != null) {
            try {
                lm.setTestProviderEnabled(LocationManager.GPS_PROVIDER, false)
            } catch (e: Throwable) {
            }
            try {
                lm.removeTestProvider(LocationManager.GPS_PROVIDER)
            } catch (e: Throwable) {
            }
            try {
                lm.setTestProviderEnabled(LocationManager.NETWORK_PROVIDER, false)
            } catch (e: Throwable) {
            }
            try {
                lm.removeTestProvider(LocationManager.NETWORK_PROVIDER)
            } catch (e: Throwable) {
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    lm.setTestProviderEnabled(LocationManager.FUSED_PROVIDER, false)
                    lm.removeTestProvider(LocationManager.FUSED_PROVIDER)
                }
            } catch (e: Throwable) {
            }
        }

        // 2. 停止前台模拟服务
        spoofingServiceController.stop(context)

        // 3. 彻底重置系统的 mock_location 状态，防止被澎湃OS/系统安全中心记录为模拟中
        rootManager.revokeMockLocation()
        true
    }

    val isFloatingJoystickShowing: Boolean get() = spoofingServiceController.isFloatingJoystickShowing

    fun setFloatingJoystickVisible(context: Context, visible: Boolean) =
        spoofingServiceController.setFloatingJoystickVisible(context, visible)

    /** 只改配置里的部分字段，见 [ConfigManager.patchConfig] */
    suspend fun patchConfig(mutate: (JSONObject) -> Unit): Boolean = configManager.patchConfig(mutate = mutate)

    /** 系统进程读取的配置写入失败事件，界面据此提示用户 */
    val configWriteFailures get() = configManager.writeFailures

    /** 路线 / 摇杆移动过程中刷新周边 Wi-Fi、基站、蓝牙数据，不改动位置和运动状态 */
    suspend fun updateEnvironment(wifiJson: String, cellJson: String, bluetoothJson: String) {
        SpoofingState.wifiJson = wifiJson
        SpoofingState.cellJson = cellJson
        SpoofingState.bluetoothJson = bluetoothJson
        configManager.patchConfig { configManager.putEnvironment(it, wifiJson, cellJson, bluetoothJson) }
    }

    suspend fun updateConfig(
        lat: Double,
        lng: Double,
        simMode: String,
        simBearing: Float,
        startTime: Long,
        routePoints: List<RoutePoint>,
        isRouteMode: Boolean,
        appCoordinateSystems: Map<String, String>,
        wifiJson: String = SpoofingState.wifiJson,
        cellJson: String = SpoofingState.cellJson,
        bluetoothJson: String = SpoofingState.bluetoothJson,
        mockWifi: Boolean = true,
        mockCell: Boolean = true,
        mockBluetooth: Boolean = true,
        enableJitter: Boolean = true,
        speedMs: Double = 0.0,
        stopAtDestination: Boolean = false,
        enableStepSimulation: Boolean = true,
        stepCadenceSpm: Int = 165,
        isAutoCadence: Boolean = true,
        expectedSessionId: Long = currentSessionId,
        expectedUpdateSeq: Long = nextPointUpdate()
    ): Boolean {
        if (!SpoofingState.isActive) return false
        if (currentSessionId != expectedSessionId) return false

        val alt = settingsManager.altitude.toDoubleOrNull() ?: 0.0
        val satCount = settingsManager.satelliteCount.toIntOrNull() ?: 20
        return configManager.saveConfig(
            lat,
            lng,
            true,
            simMode,
            simBearing,
            startTime,
            routePoints,
            isRouteMode,
            wifiJson,
            appCoordinateSystems,
            cellJson,
            bluetoothJson,
            mockWifi,
            mockCell,
            mockBluetooth,
            enableJitter,
            alt,
            satCount,
            speedMs,
            stopAtDestination,
            enableStepSimulation,
            stepCadenceSpm,
            isAutoCadence,
            shouldWrite = {
                SpoofingState.isActive && currentSessionId == expectedSessionId &&
                    pointUpdateSeq.get() == expectedUpdateSeq
            },
            onPublished = { snapshot ->
                applyPosition(snapshot, lat, lng, simMode, simBearing, startTime, isRouteMode)
                if (!isRouteMode && simMode == "STILL") {
                    currentServicePosition = lat to lng
                    settingsManager.savePublishedPosition(lat, lng)
                    _publishedPoint.tryEmit(PublishedPoint(expectedSessionId, expectedUpdateSeq, lat, lng))
                }
            }
        )
    }

    suspend fun updateWifiJson(wifiJson: String, appCoordinateSystems: Map<String, String>) {
        val session = currentSessionId
        configManager.patchConfig(
            shouldWrite = { SpoofingState.isActive && session == currentSessionId }
        ) { json ->
            configManager.putWifi(json, wifiJson)
            json.put("app_coordinate_systems", JSONObject(appCoordinateSystems))
            SpoofingState.wifiJson = wifiJson
        }
    }

    private fun routePointsToJson(points: List<RoutePoint>): String {
        val arr = JSONArray()
        points.forEach { p ->
            arr.put(JSONObject().apply {
                put("lat", p.lat)
                put("lng", p.lng)
            })
        }
        return arr.toString()
    }

    fun getSavedRoutes(): kotlinx.coroutines.flow.Flow<List<SavedRouteEntity>> {
        return savedRouteDao.getAllSavedRoutes()
    }

    suspend fun getAllSavedRoutesList(): List<SavedRouteEntity> {
        return savedRouteDao.getAllSavedRoutesList()
    }

    suspend fun insertSavedRoute(name: String, points: List<RoutePoint>) {
        val pointsJson = routePointsToJson(points)
        savedRouteDao.insertSavedRoute(
            SavedRouteEntity(
                name = name,
                pointsJson = pointsJson
            )
        )
    }

    suspend fun insertSavedRouteEntity(route: SavedRouteEntity) {
        savedRouteDao.insertSavedRoute(route)
    }

    suspend fun deleteSavedRoute(route: SavedRouteEntity) {
        savedRouteDao.deleteSavedRoute(route)
    }
}

import android.content.Context
import com.vincenthzr.locationspoofer.data.db.SavedRouteDao
import com.vincenthzr.locationspoofer.data.motion.ConfigMotionSink
import com.vincenthzr.locationspoofer.data.motion.MotionController
import com.vincenthzr.locationspoofer.data.repository.LocationRepository
import com.vincenthzr.locationspoofer.data.repository.SpoofingServiceController
import com.vincenthzr.locationspoofer.data.state.SpoofingState
import com.vincenthzr.locationspoofer.utils.*
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Run one scenario per JVM via run.sh so no previous collector can publish into this boot. */
class RecoveryIntegrationTest {
    @Test fun recovery() = runBlocking {
        withTimeout(10_000) {
            val scenario = System.getProperty("scenario")
            val context = Context()
            val settings = SettingsManager(context)
            val framework = XposedService()
            val root = RootManager()
            val granting = CompletableDeferred<Unit>()
            val resumeGrant = CompletableDeferred<Unit>()
            root.beforeGrant = {
                granting.complete(Unit)
                resumeGrant.await()
            }
            val requested = CompletableDeferred<Double>()
            val requests = java.util.concurrent.CopyOnWriteArrayList<Pair<Double, Double>>()
            val running = CompletableDeferred<Unit>()
            val service = object : SpoofingServiceController {
                override val isRunning get() = running.isCompleted
                override val isFloatingJoystickShowing = false
                override fun setFloatingJoystickVisible(context: Context, visible: Boolean) = Unit
                override fun stop(context: Context) = Unit
                override fun startForeground(context: Context, lat: Double, lng: Double): Boolean {
                    requests.add(lat to lng)
                    if (scenario != "asyncService") {
                        check(running.complete(Unit)) { "duplicate service request" }
                    }
                    requested.complete(lat)
                    return true
                }
            }
            val legacyPosition = when (scenario) {
                "legacyEquator" -> 0.0 to 20.0
                "legacyMeridian" -> 10.0 to 0.0
                "legacyOrigin" -> 0.0 to 0.0
                else -> 10.0 to 20.0
            }
            if (scenario != "start") {
                settings.savePublishedPosition(legacyPosition.first, legacyPosition.second)
                if (scenario == "legacyMalformed") {
                    context.getSharedPreferences("app_settings", 0).edit()
                        .putString("last_spoofed_lat", "broken").commit()
                }
                if (scenario == "disabled") settings.isSpoofingActive = false
                val cold = JSONObject().put("active", scenario != "stopped")
                    .put("lat", if (scenario == "invalid") 100.0 else 11.0).put("lng", 22.0)
                    .put("sim_mode", when (scenario) {
                        "joystick" -> "JOYSTICK"
                        "route" -> "WALKING"
                        else -> "STILL"
                    })
                    .put("is_route_mode", scenario == "route")
                    .put("route_points", JSONArray().put(JSONObject().put("lat", 11.0)))
                    .put("sim_bearing", 90.0).put("speed_m_s", 3.0).put("route_distance_offset", 20.0)
                if (!scenario.startsWith("legacy")) {
                    val raw = if (scenario == "corrupt") "{broken" else cold.toString()
                    context.getSharedPreferences("framework_config_state", 0).edit()
                        .putString("desired_config", raw).commit()
                }
            }
            val config = ConfigManager(context, root)
            val repo = LocationRepository(config, root, LSPosedManager(), settings, SavedRouteDao(), service)
            val motion = MotionController(ConfigMotionSink(repo, config), { 0 to 0 }, autoTick = false)
            suspend fun remote(): JSONObject {
                while (true) {
                    val text = framework.remote.getString(FrameworkConfigChannel.SNAPSHOT_KEY, null)
                    if (text != null) return JSONObject(JSONObject(text).getString("payload"))
                    delay(5)
                }
            }
            suspend fun select(lat: Double) = repo.updateConfig(
                lat, 22.0, "STILL", 0f, 123L, emptyList(), false, emptyMap()
            )
            when (scenario) {
                "stopped", "disabled", "invalid", "corrupt" -> {
                    resumeGrant.complete(Unit)
                    XposedModuleStatus.update(framework)
                    assertFalse(remote().getBoolean("active"))
                    repo.recoverAfterBoot(context, awaitColdRestore = true)
                    assertFalse(remote().getBoolean("active"))
                    assertFalse(settings.isSpoofingActive)
                    assertFalse(SpoofingState.isActive)
                    assertFalse(requested.isCompleted)
                }
                "legacyMalformed" -> {
                    resumeGrant.complete(Unit)
                    XposedModuleStatus.update(framework)
                    assertTrue(repo.recoverAfterBoot(context, awaitColdRestore = true))
                    assertFalse(SpoofingState.isActive)
                    assertTrue(requests.isEmpty())
                }
                "legacy", "legacyEquator", "legacyMeridian", "legacyOrigin" -> {
                    resumeGrant.complete(Unit)
                    XposedModuleStatus.update(framework)
                    assertTrue(repo.recoverAfterBoot(context, awaitColdRestore = true))
                    assertEquals(legacyPosition, repo.currentServicePosition)
                    assertEquals(listOf(legacyPosition), requests.toList())
                    assertTrue(remote().getBoolean("active"))
                    assertEquals("STILL", remote().getString("sim_mode"))
                    assertEquals(1L, repo.activeSession.value)
                    assertTrue(repo.stopSpoofing(context))
                    assertEquals(0.0 to 0.0, repo.currentServicePosition)
                }
                "asyncService" -> {
                    resumeGrant.complete(Unit)
                    XposedModuleStatus.update(framework)
                    assertTrue(repo.recoverAfterBoot(context, awaitColdRestore = true))
                    assertFalse(service.isRunning)
                    assertTrue(requested.isCompleted)
                    assertTrue(repo.recoverAfterBoot(context))
                    // Before Android confirms startup, one idempotent retry is acceptable.
                    val count = requests.size
                    assertTrue(count in 1..2)
                    assertTrue(requests.all { it == (11.0 to 22.0) })
                    running.complete(Unit)
                    assertTrue(repo.recoverAfterBoot(context))
                    assertEquals(count, requests.size)
                    assertEquals(1L, repo.currentSessionId)
                    assertEquals(11.0 to 22.0, repo.currentServicePosition)
                    println("Requests before running flag: $count")
                }
                "joystick", "route" -> {
                    val boot = async(start = CoroutineStart.UNDISPATCHED) {
                        repo.recoverAfterBoot(context, awaitColdRestore = true)
                    }
                    assertFalse(boot.isCompleted)
                    assertTrue(repo.recoverAfterBoot(context))
                    XposedModuleStatus.update(framework)
                    granting.await()
                    assertTrue(SpoofingState.isActive)
                    assertFalse(boot.isCompleted)
                    assertFalse(requested.isCompleted)
                    val snapshot = remote()
                    assertEquals("STILL", snapshot.getString("sim_mode"))
                    assertFalse(snapshot.getBoolean("is_route_mode"))
                    assertEquals(0, snapshot.getJSONArray("route_points").length())
                    for (key in listOf("speed_m_s", "sim_bearing", "route_distance_offset")) {
                        assertEquals(0.0, snapshot.getDouble(key), 0.0)
                    }
                    resumeGrant.complete(Unit)
                    assertTrue(boot.await())
                    assertTrue(requested.isCompleted)
                    assertEquals(11.0, requested.await(), 0.0)
                    assertEquals(1L, repo.activeSession.value)
                    assertTrue(select(14.0))
                    assertTrue(repo.stopSpoofing(context))
                    assertFalse(remote().getBoolean("active"))
                }
                "manualStop" -> {
                    val boot = async(start = CoroutineStart.UNDISPATCHED) {
                        repo.recoverAfterBoot(context, awaitColdRestore = true)
                    }
                    XposedModuleStatus.update(framework)
                    granting.await()
                    val stop = async(start = CoroutineStart.UNDISPATCHED) { repo.stopSpoofing(context) }
                    resumeGrant.complete(Unit)
                    assertTrue(stop.await())
                    assertTrue(boot.await())
                    assertEquals(2L, repo.currentSessionId)
                    assertFalse(settings.isSpoofingActive)
                    assertFalse(SpoofingState.isActive)
                    assertFalse(remote().getBoolean("active"))
                    assertNull(repo.activeSession.value)
                }
                "timeout" -> {
                    assertNull(withTimeoutOrNull(100) { repo.recoverAfterBoot(context, true) })
                    resumeGrant.complete(Unit)
                    XposedModuleStatus.update(framework)
                    assertEquals(11.0, requested.await(), 0.0)
                    assertTrue(SpoofingState.isActive)
                }
                "start" -> {
                    XposedModuleStatus.update(framework)
                    val start = async { repo.startSpoofing(
                        context, 11.0, 22.0, "STILL", 0f, 123L, emptyList(), false, emptyMap()
                    ) }
                    granting.await()
                    repo.currentServicePosition.let { (lat, lng) -> motion.syncStaticPosition(lat, lng) }
                    val event = async(start = CoroutineStart.UNDISPATCHED) { repo.publishedPoint.first() }
                    assertTrue(select(15.0))
                    motion.onStaticStarted(event.await().lat, event.await().lng)
                    resumeGrant.complete(Unit)
                    assertTrue(start.await())
                    assertEquals(15.0 to 22.0, repo.currentServicePosition)
                    assertEquals(15.0, requested.await(), 0.0)
                    assertEquals(15.0, motion.state.value.lat, 0.0)
                    assertEquals(15.0, remote().getDouble("lat"), 0.0)
                }
                "reattach" -> {
                    resumeGrant.complete(Unit)
                    XposedModuleStatus.update(framework)
                    requested.await()
                    repo.currentServicePosition.let { (lat, lng) -> motion.syncStaticPosition(lat, lng) }
                    XposedModuleStatus.clear()
                    assertFalse(select(18.0))
                    XposedModuleStatus.update(XposedService())
                    while (settings.lastSpoofedLat != "18.0") delay(5)
                    assertTrue(repo.publishedPoint.replayCache.isEmpty())
                    assertEquals(11.0, motion.state.value.lat, 0.0)
                    assertEquals(1L, repo.activeSession.first())
                    repo.currentServicePosition.let { (lat, lng) -> motion.syncStaticPosition(lat, lng) }
                    assertEquals(18.0, motion.state.value.lat, 0.0)
                }
                else -> error("Unknown scenario: $scenario")
            }
            Unit
        }
    }
}

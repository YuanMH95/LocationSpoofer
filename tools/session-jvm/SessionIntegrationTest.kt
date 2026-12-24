import android.content.Context
import android.location.Geocoder
import com.vincenthzr.locationspoofer.data.db.SavedRouteDao
import com.vincenthzr.locationspoofer.data.motion.ConfigMotionSink
import com.vincenthzr.locationspoofer.data.repository.LocationRepository
import com.vincenthzr.locationspoofer.data.repository.SpoofingServiceController
import com.vincenthzr.locationspoofer.data.state.SpoofingState
import com.vincenthzr.locationspoofer.utils.*
import io.github.libxposed.service.XposedService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

// One process-wide ConfigManager and one simulated cold boot, as in the app.
class SessionIntegrationTest {
    @Test fun coldBootAndPointRaces() = runBlocking {
        withTimeout(15_000) {
            val context = Context()
            val settings = SettingsManager(context)
            val transport = context.getSharedPreferences("framework_config_state", 0)
            settings.savePublishedPosition(10.0, 20.0)
            val cold = JSONObject().put("active", true).put("lat", 11.0).put("lng", 22.0)
                .put("sim_mode", "STILL").put("start_timestamp", 123L)
            transport.edit().putString("desired_config", cold.toString()).commit()
            val service = object : SpoofingServiceController {
                val starts = CompletableDeferred<Double>()
                override val isRunning get() = starts.isCompleted
                override val isFloatingJoystickShowing = false
                override fun setFloatingJoystickVisible(context: Context, visible: Boolean) = Unit
                override fun stop(context: Context) = Unit
                override fun startForeground(context: Context, lat: Double, lng: Double) = starts.complete(lat)
            }
            val root = RootManager()
            val config = ConfigManager(context, root)
            val repo = LocationRepository(config, root, LSPosedManager(), settings, SavedRouteDao(), service)
            val sink = ConfigMotionSink(repo, config)
            val framework = XposedService()
            fun remote(): JSONObject {
                val envelope = framework.remote.getString(FrameworkConfigChannel.SNAPSHOT_KEY, null)!!
                return JSONObject(JSONObject(envelope).getString("payload"))
            }
            suspend fun select(lat: Double, seq: Long = repo.nextPointUpdate()) = repo.updateConfig(
                lat, 22.0, "STILL", 0f, 123L, emptyList(), false, emptyMap(),
                expectedSessionId = 1L, expectedUpdateSeq = seq
            )
            repo.recoverAfterBoot(context)
            assertFalse(SpoofingState.isActive)
            assertNull(repo.activeSession.value)
            XposedModuleStatus.update(framework)
            assertEquals(11.0, service.starts.await(), 0.0)
            assertTrue(SpoofingState.isActive)
            assertEquals(1L, repo.currentSessionId)
            assertEquals(1L, repo.activeSession.value)
            assertEquals(11.0, SpoofingState.latitude, 0.0)

            val received = mutableListOf<Double>()
            val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                repo.publishedPoint.collect { received.add(it.lat) }
            }
            // Block the old request in non-suspending Geocoder until the newer write has
            // returned and released the mutex. Exercise cancellation and sequence independently.
            for (case in 0..2) {
                val entered = CompletableDeferred<Unit>()
                val release = CountDownLatch(1)
                val blocked = java.util.concurrent.atomic.AtomicBoolean()
                Geocoder.lookup = {
                    if (blocked.compareAndSet(false, true)) {
                        entered.complete(Unit)
                        check(release.await(5, TimeUnit.SECONDS))
                    }
                }
                val old = async { select(12.0 + case * 2) }
                entered.await()
                val latest = if (case == 0) 11.0 else 11.0 + case * 2
                try {
                    if (case != 2) old.cancel()
                    if (case != 0) assertTrue(select(latest))
                } finally {
                    release.countDown()
                }
                old.join()
                if (case == 2) assertFalse(old.await())
                assertEquals(latest, remote().getDouble("lat"), 0.0)
                assertEquals(latest, JSONObject(transport.getString("desired_config", null)!!).getDouble("lat"), 0.0)
                assertEquals(latest, settings.lastSpoofedLat.toDouble(), 0.0)
                assertEquals(latest, SpoofingState.latitude, 0.0)
                Geocoder.lookup = {}
            }
            yield()
            assertEquals(listOf(13.0, 15.0), received)
            collector.cancelAndJoin()
            sink.writeManual(16.0, 22.0, 0f, 1.0, 124L)
            assertEquals("JOYSTICK", SpoofingState.simMode)
            val next = async(start = CoroutineStart.UNDISPATCHED) { repo.publishedPoint.first() }
            yield()
            assertFalse(next.isCompleted)
            assertTrue(select(15.0))
            assertEquals(15.0, next.await().lat, 0.0)
            assertEquals("STILL", SpoofingState.simMode)
            repo.patchConfig { it.put("cell_json", "cells").put("bluetooth_json", "ble") }
            repo.updateWifiJson("{}", emptyMap())
            assertEquals("cells", remote().getString("cell_json"))
            assertEquals("ble", remote().getString("bluetooth_json"))
            XposedModuleStatus.clear()
            assertFalse(select(18.0))
            assertEquals(15.0, SpoofingState.latitude, 0.0)
            val replay = async(start = CoroutineStart.UNDISPATCHED) { repo.publishedPoint.first() }
            XposedModuleStatus.update(XposedService())
            assertEquals(18.0, replay.await().lat, 0.0)
            assertEquals(18.0, settings.lastSpoofedLat.toDouble(), 0.0)
            assertTrue(repo.stopSpoofing(context))
            assertNull(repo.activeSession.value)
            assertFalse(SpoofingState.isActive)
            XposedModuleStatus.clear()
        }
    }
}

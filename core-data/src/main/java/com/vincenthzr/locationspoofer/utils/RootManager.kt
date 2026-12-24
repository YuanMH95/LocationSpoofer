package com.vincenthzr.locationspoofer.utils

import com.vincenthzr.locationspoofer.data.model.RootSetupTestResult
import com.vincenthzr.locationspoofer.data.model.RootSolution
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class RootManager {

    companion object {
        private const val TAG = "LocationSpoofer"
        private const val DEFAULT_TIMEOUT_MS = 5_000L
        private const val MAX_OUTPUT_CHARS = 64 * 1024
        private val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z0-9._]+$")
    }

    suspend fun checkRootAccess(solution: RootSolution = RootSolution.AUTO): Boolean =
        withContext(Dispatchers.IO) {
            val hasRoot = executeCommand("id").contains("uid=0(root)")
            if (hasRoot) applyRootBackgroundExemptions()
            hasRoot
        }

    suspend fun applyRootBackgroundExemptions(packageName: String = "com.vincenthzr.locationspoofer"): Boolean =
        withContext(Dispatchers.IO) {
            if (!PACKAGE_NAME_REGEX.matches(packageName)) return@withContext false
            val cmds = """
                dumpsys deviceidle whitelist +$packageName 2>/dev/null || true
                cmd appops set $packageName RUN_IN_BACKGROUND allow 2>/dev/null || true
                cmd appops set $packageName RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true
                cmd appops set $packageName WAKE_LOCK allow 2>/dev/null || true
                cmd appops set $packageName AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore 2>/dev/null || true
                am set-standby-bucket $packageName active 2>/dev/null || true
            """.trimIndent()
            executeCommand(cmds) != "ERROR"
        }

    /** Read-only diagnostics: no SELinux patches, probe files, or root scripts are needed. */
    suspend fun testRootSetup(solution: RootSolution = RootSolution.AUTO): RootSetupTestResult =
        withContext(Dispatchers.IO) {
            val idOutput = executeCommand("id")
            val service = XposedModuleStatus.mService
            var accessible = false
            var published = false
            var detail = "Framework disconnected"
            if (service != null) {
                try {
                    val snapshot = service.getRemotePreferences(FrameworkConfigChannel.GROUP)
                        .getString(FrameworkConfigChannel.SNAPSHOT_KEY, null)
                    accessible = true
                    published = snapshot != null
                    detail = if (published) "Configuration published; check Hook status for receiver confirmation"
                        else "Framework ready; no configuration published yet"
                } catch (error: Exception) {
                    detail = "${error.javaClass.simpleName}: ${error.message}"
                }
            }
            RootSetupTestResult(
                hasRoot = idOutput.contains("uid=0(root)"),
                idOutput = idOutput,
                solution = solution,
                frameworkConnected = service != null,
                remoteConfigAccessible = accessible,
                configPublished = published,
                frameworkDetail = detail
            )
        }

    /** Force-stops selected apps so their next launch loads the current module and configuration. */
    suspend fun forceStopApps(packages: List<String>): List<Pair<String, Boolean>> =
        withContext(Dispatchers.IO) {
            packages.map { pkg ->
                if (!PACKAGE_NAME_REGEX.matches(pkg)) {
                    pkg to false
                } else {
                    pkg to (executeCommand("am force-stop $pkg") != "ERROR")
                }
            }
        }

    suspend fun grantMockLocation(): Boolean = withContext(Dispatchers.IO) {
        val result =
            executeCommand("appops set com.vincenthzr.locationspoofer android:mock_location allow")
        result != "ERROR"
    }

    suspend fun revokeMockLocation(): Boolean = withContext(Dispatchers.IO) {
        val result =
            executeCommand("appops set com.vincenthzr.locationspoofer android:mock_location default")
        result != "ERROR"
    }

    fun executeCommand(command: String): String = runCommand(command, null)

    fun executeCommandWithInput(command: String, input: String): String = runCommand(command, input)

    private fun runCommand(
        command: String,
        input: String?,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): String {
        return try {
            val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            // Drain output while feeding stdin asynchronously, so neither pipe can fill and deadlock
            // and stdin writes cannot block past timeoutMs.
            val outputBuilder = StringBuffer()
            val reader = kotlin.concurrent.thread(name = "LocationSpoofer-root-output", isDaemon = true) {
                try {
                    process.inputStream.bufferedReader(Charsets.UTF_8).use { buffered ->
                        val buffer = CharArray(4096)
                        while (true) {
                            val read = buffered.read(buffer)
                            if (read < 0) break
                            val remaining = MAX_OUTPUT_CHARS - outputBuilder.length
                            if (remaining > 0) {
                                outputBuilder.append(buffer, 0, minOf(read, remaining))
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            val inputError = AtomicReference<Throwable?>(null)
            val writerThread = if (input != null) {
                kotlin.concurrent.thread(name = "LocationSpoofer-root-input", isDaemon = true) {
                    try {
                        process.outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
                            writer.write(input)
                        }
                    } catch (e: Throwable) {
                        inputError.set(e)
                        android.util.Log.w(TAG, "Root command stdin write failed", e)
                    }
                }
            } else {
                runCatching { process.outputStream.close() }
                null
            }
            try {
                val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                if (!finished) {
                    android.util.Log.e(TAG, "Root command timed out after ${timeoutMs}ms")
                    process.destroyForcibly()
                    reader.join(500)
                    writerThread?.join(500)
                    return "ERROR"
                }
                reader.join(1_000)
                if (reader.isAlive) {
                    // A descendant may still own stdout. The daemon reader closes it on EOF.
                    android.util.Log.w(TAG, "Root command output incomplete after reader timeout")
                    return "ERROR"
                }
                writerThread?.join(500)
                if (writerThread?.isAlive == true) {
                    android.util.Log.w(TAG, "Root command stdin writer timed out")
                    return "ERROR"
                }
                if (inputError.get() != null) {
                    return "ERROR"
                }
                val output = outputBuilder.toString()
                val exitCode = process.exitValue()
                if (exitCode == 0) output.ifEmpty { "SUCCESS" }
                else {
                    android.util.Log.e(TAG, "Root command failed ($exitCode): ${output.take(2000)}")
                    "ERROR"
                }
            } finally {
                if (process.isAlive) process.destroyForcibly()
                // The writer owns stdin via use(). Closing a blocked writer's stream here
                // can wait on its monitor indefinitely, even after the parent has exited.
                if (writerThread?.isAlive != true) runCatching { process.outputStream.close() }
                if (!reader.isAlive) runCatching { process.inputStream.close() }
            }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Root command failed", e)
            "ERROR"
        }
    }
}

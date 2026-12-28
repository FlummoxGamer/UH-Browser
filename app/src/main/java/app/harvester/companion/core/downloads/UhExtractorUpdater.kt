package app.harvester.companion.core.downloads

import android.content.Context
import app.harvester.companion.SettingsPrefs
import app.harvester.companion.UHLog
import app.harvester.companion.core.network.UhHttpClient
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONObject

// --- Section: MediaEngineUpdateState ---

internal data class UhEngineUpdateState(
    val currentVersion: String = "",
    val checking: Boolean = false,
    val updating: Boolean = false,
    val statusText: String = "Built-in default",
    val lastCheckedMs: Long = 0L,
)

// --- Section: BuiltInMediaEngineUpdater ---

/**
 * Self-updates the pure-Python core modules of the Built-in Media Engine into app-private storage,
 * verifies archive integrity and package structure atomically, and exposes zero third-party branding.
 */
internal object UhExtractorUpdater {

    private const val ENGINE_DIR = "uh_media_engine"
    private const val BUNDLE_FILE = "engine_core.whl"
    private const val TEMP_BUNDLE_FILE = "engine_core.whl.tmp"
    private const val VERSION_FILE = "engine_version.txt"
    private const val RELEASE_API_URL = "https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest"
    private const val AUTO_CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L
    private const val MIN_VALID_WHEEL_BYTES = 500_000L

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val updateLock = AtomicBoolean(false)
    private val reloadPending = AtomicBoolean(false)

    private val _state = MutableStateFlow(UhEngineUpdateState())
    val state: StateFlow<UhEngineUpdateState> = _state.asStateFlow()

    private val updateClient by lazy {
        UhHttpClient.client.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun initState(context: Context) {
        val appCtx = context.applicationContext
        val version = currentVersion(appCtx)
        val lastMs = SettingsPrefs.getLong(appCtx, SettingsPrefs.K_EXTRACTOR_LAST_UPDATE_MS, 0L)
        val activeFile = bundleFile(appCtx)
        val hasUpdated = activeFile.isFile && activeFile.length() >= MIN_VALID_WHEEL_BYTES
        _state.value = _state.value.copy(
            currentVersion = version,
            lastCheckedMs = lastMs,
            statusText = when {
                hasUpdated && version.isNotBlank() -> "Up to date ($version)"
                hasUpdated -> "Updated core active"
                else -> "Built-in default"
            },
        )
    }

    fun isAutoUpdateEnabled(context: Context): Boolean =
        SettingsPrefs.getBool(context.applicationContext, SettingsPrefs.K_EXTRACTOR_AUTO_UPDATE, true)

    fun setAutoUpdateEnabled(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext
        SettingsPrefs.setBool(appCtx, SettingsPrefs.K_EXTRACTOR_AUTO_UPDATE, enabled)
        if (enabled) scheduleBackgroundUpdateCheck(appCtx)
    }

    fun currentVersion(context: Context): String {
        val appCtx = context.applicationContext
        val fileVer = runCatching {
            val vf = File(engineDir(appCtx), VERSION_FILE)
            if (vf.isFile) vf.readText().trim() else ""
        }.getOrDefault("")
        if (fileVer.isNotBlank()) return fileVer
        return SettingsPrefs.getString(appCtx, SettingsPrefs.K_EXTRACTOR_VERSION, "").trim()
    }

    fun activeBundlePath(context: Context): String? {
        val f = bundleFile(context.applicationContext)
        return if (f.isFile && f.length() >= MIN_VALID_WHEEL_BYTES) f.absolutePath else null
    }

    fun consumeReloadFlag(): Boolean = reloadPending.getAndSet(false)

    fun scheduleBackgroundUpdateCheck(context: Context) {
        val appCtx = context.applicationContext
        initState(appCtx)
        if (!isAutoUpdateEnabled(appCtx)) return
        val lastMs = SettingsPrefs.getLong(appCtx, SettingsPrefs.K_EXTRACTOR_LAST_UPDATE_MS, 0L)
        if (System.currentTimeMillis() - lastMs < AUTO_CHECK_INTERVAL_MS && activeBundlePath(appCtx) != null) {
            return
        }
        checkNowAsync(appCtx, force = false)
    }

    fun checkNowAsync(context: Context, force: Boolean = true) {
        val appCtx = context.applicationContext
        initState(appCtx)
        if (!updateLock.compareAndSet(false, true)) return
        ioScope.launch {
            try {
                checkAndApplyUpdate(appCtx, force = force)
            } finally {
                updateLock.set(false)
            }
        }
    }

    private fun checkAndApplyUpdate(appCtx: Context, force: Boolean) {
        val prev = _state.value
        _state.value = prev.copy(
            checking = true,
            updating = false,
            statusText = if (force) "Checking for engine updates…" else prev.statusText,
        )
        try {
            val req = Request.Builder()
                .url(RELEASE_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", UhHttpClient.DEFAULT_USER_AGENT)
                .get()
                .build()

            val releaseJson = updateClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                JSONObject(resp.body?.string().orEmpty())
            }

            val latestTag = releaseJson.optString("tag_name", "").trim()
            val assets = releaseJson.optJSONArray("assets")
            var downloadUrl = ""
            var expectedSha256 = ""
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name", "")
                    if (name.endsWith("-py3-none-any.whl", ignoreCase = true)) {
                        downloadUrl = a.optString("browser_download_url", "").trim()
                        val rawDigest = a.optString("digest", "").trim()
                        if (rawDigest.startsWith("sha256:", ignoreCase = true)) {
                            expectedSha256 = rawDigest.substringAfter(':').trim().lowercase()
                        }
                        break
                    }
                }
            }

            if (latestTag.isBlank() || downloadUrl.isBlank()) {
                throw IllegalStateException("Engine manifest incomplete")
            }

            val now = System.currentTimeMillis()
            SettingsPrefs.setLong(appCtx, SettingsPrefs.K_EXTRACTOR_LAST_UPDATE_MS, now)

            val installedVer = currentVersion(appCtx)
            val existingBundle = activeBundlePath(appCtx)
            if (existingBundle != null && installedVer == latestTag) {
                _state.value = _state.value.copy(
                    currentVersion = installedVer,
                    checking = false,
                    updating = false,
                    lastCheckedMs = now,
                    statusText = "Up to date ($installedVer)",
                )
                return
            }

            _state.value = _state.value.copy(
                checking = false,
                updating = true,
                lastCheckedMs = now,
                statusText = "Updating Built-in Media Engine ($latestTag)…",
            )

            val dir = engineDir(appCtx).apply { mkdirs() }
            val tmpFile = File(dir, TEMP_BUNDLE_FILE)
            if (tmpFile.exists()) tmpFile.delete()

            val dlReq = Request.Builder()
                .url(downloadUrl)
                .header("User-Agent", UhHttpClient.DEFAULT_USER_AGENT)
                .get()
                .build()

            val md = MessageDigest.getInstance("SHA-256")
            updateClient.newCall(dlReq).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Download HTTP ${resp.code}")
                val body = resp.body ?: throw IllegalStateException("Empty engine archive")
                body.byteStream().use { input ->
                    tmpFile.outputStream().use { output ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            md.update(buf, 0, n)
                        }
                        output.flush()
                    }
                }
            }

            if (!tmpFile.isFile || tmpFile.length() < MIN_VALID_WHEEL_BYTES) {
                tmpFile.delete()
                throw IllegalStateException("Downloaded engine package incomplete")
            }
            if (expectedSha256.isNotBlank()) {
                val actualSha = md.digest().joinToString("") { "%02x".format(it) }
                if (!actualSha.equals(expectedSha256, ignoreCase = true)) {
                    tmpFile.delete()
                    throw IllegalStateException("Engine checksum verification failed")
                }
            }
            if (!verifyPythonWheelStructure(tmpFile)) {
                tmpFile.delete()
                throw IllegalStateException("Invalid engine archive structure")
            }

            val finalFile = bundleFile(appCtx)
            if (finalFile.exists() && !finalFile.delete()) {
                tmpFile.copyTo(finalFile, overwrite = true)
                tmpFile.delete()
            } else if (!tmpFile.renameTo(finalFile)) {
                tmpFile.copyTo(finalFile, overwrite = true)
                tmpFile.delete()
            }

            val parsedVer = readWheelVersion(finalFile).ifBlank { latestTag }
            File(dir, VERSION_FILE).writeText(parsedVer)
            SettingsPrefs.setString(appCtx, SettingsPrefs.K_EXTRACTOR_VERSION, parsedVer)
            reloadPending.set(true)

            _state.value = _state.value.copy(
                currentVersion = parsedVer,
                checking = false,
                updating = false,
                lastCheckedMs = now,
                statusText = "Updated ($parsedVer)",
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            UHLog.w("media_dl", "Media engine update check note: ${t.message}")
            val ver = currentVersion(appCtx)
            val hasBundle = activeBundlePath(appCtx) != null
            _state.value = _state.value.copy(
                currentVersion = ver,
                checking = false,
                updating = false,
                statusText = if (force) {
                    "Could not check right now — tap to retry"
                } else if (hasBundle && ver.isNotBlank()) {
                    "Up to date ($ver)"
                } else {
                    "Built-in default"
                },
            )
        }
    }

    private fun verifyPythonWheelStructure(file: File): Boolean = runCatching {
        ZipFile(file).use { zip ->
            zip.getEntry("yt_dlp/__init__.py") != null &&
                zip.getEntry("yt_dlp/YoutubeDL.py") != null &&
                zip.getEntry("yt_dlp/version.py") != null
        }
    }.getOrDefault(false)

    private fun readWheelVersion(file: File): String = runCatching {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("yt_dlp/version.py") ?: return@use ""
            val txt = zip.getInputStream(entry).bufferedReader().use { it.readText() }
            Regex("""__version__\s*=\s*['"]([^'"]+)['"]""").find(txt)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        }
    }.getOrDefault("")

    private fun engineDir(context: Context): File = File(context.filesDir, ENGINE_DIR)
    private fun bundleFile(context: Context): File = File(engineDir(context), BUNDLE_FILE)
}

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
 * Self-updates the pure-Python core and JS challenge solver wheels of the Built-in Media Engine
 * via official package registry JSON endpoints, verifying SHA-256 digests and archive structure
 * atomically with zero third-party UI branding.
 */
internal object UhExtractorUpdater {

    private const val ENGINE_DIR = "uh_media_engine"
    private const val BUNDLE_FILE = "engine_core.whl"
    private const val TEMP_BUNDLE_FILE = "engine_core.whl.tmp"
    private const val VERSION_FILE = "engine_version.txt"

    private const val EJS_BUNDLE_FILE = "engine_ejs.whl"
    private const val TEMP_EJS_BUNDLE_FILE = "engine_ejs.whl.tmp"
    private const val EJS_VERSION_FILE = "engine_ejs_version.txt"

    private const val PYPI_CORE_API_URL = "https://pypi.org/pypi/yt-dlp/json"
    private const val PYPI_EJS_API_URL = "https://pypi.org/pypi/yt-dlp-ejs/json"

    private const val AUTO_CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L
    private const val MIN_VALID_CORE_BYTES = 500_000L
    private const val MIN_VALID_EJS_BYTES = 2_000L

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val updateLock = AtomicBoolean(false)
    private val reloadPending = AtomicBoolean(false)

    private val _state = MutableStateFlow(UhEngineUpdateState())
    val state: StateFlow<UhEngineUpdateState> = _state.asStateFlow()

    private val updateClient by lazy {
        UhHttpClient.client.newBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private fun solverStatusLabel(appCtx: Context): String =
        if (UhMediaExtractorParsers.discoverQuickJsBinaryPath(appCtx).isNotBlank() || UhAndroidJsRuntimeBridge.isReady()) {
            "Native QuickJS ready"
        } else {
            "Native QuickJS"
        }

    fun initState(context: Context) {
        val appCtx = context.applicationContext
        val version = currentVersion(appCtx)
        val lastMs = SettingsPrefs.getLong(appCtx, SettingsPrefs.K_EXTRACTOR_LAST_UPDATE_MS, 0L)
        val activeFile = bundleFile(appCtx)
        val hasUpdated = activeFile.isFile && activeFile.length() >= MIN_VALID_CORE_BYTES
        val solverLabel = solverStatusLabel(appCtx)
        _state.value = _state.value.copy(
            currentVersion = version,
            lastCheckedMs = lastMs,
            statusText = when {
                hasUpdated && version.isNotBlank() -> "Up to date ($version) • $solverLabel"
                hasUpdated -> "Updated core active • $solverLabel"
                else -> "Built-in default • $solverLabel"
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

    private fun currentEjsVersion(context: Context): String = runCatching {
        val vf = File(engineDir(context.applicationContext), EJS_VERSION_FILE)
        if (vf.isFile) vf.readText().trim() else ""
    }.getOrDefault("")

    fun activeBundlePath(context: Context): String? {
        val f = bundleFile(context.applicationContext)
        return if (f.isFile && f.length() >= MIN_VALID_CORE_BYTES) f.absolutePath else null
    }

    fun activeBundlePaths(context: Context): List<String> = buildList {
        activeBundlePath(context)?.let { add(it) }
        val ejs = ejsBundleFile(context.applicationContext)
        if (ejs.isFile && ejs.length() >= MIN_VALID_EJS_BYTES) add(ejs.absolutePath)
    }

    fun consumeReloadFlag(): Boolean = reloadPending.getAndSet(false)

    fun scheduleBackgroundUpdateCheck(context: Context) {
        val appCtx = context.applicationContext
        initState(appCtx)
        if (!isAutoUpdateEnabled(appCtx)) return
        val lastMs = SettingsPrefs.getLong(appCtx, SettingsPrefs.K_EXTRACTOR_LAST_UPDATE_MS, 0L)
        val hasCore = activeBundlePath(appCtx) != null
        val hasEjs = ejsBundleFile(appCtx).let { it.isFile && it.length() >= MIN_VALID_EJS_BYTES }
        if (System.currentTimeMillis() - lastMs < AUTO_CHECK_INTERVAL_MS && hasCore && hasEjs) {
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

    private data class WheelReleaseMeta(
        val version: String,
        val wheelUrl: String,
        val sha256: String,
    )

    private fun fetchPyPiWheelMeta(apiUrl: String): WheelReleaseMeta {
        val req = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/json")
            .header("User-Agent", UhHttpClient.DEFAULT_USER_AGENT)
            .get()
            .build()
        val root = updateClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Registry HTTP ${resp.code}")
            JSONObject(resp.body?.string().orEmpty())
        }
        val version = root.optJSONObject("info")?.optString("version", "").orEmpty().trim()
        val urls = root.optJSONArray("urls")
        var wheelUrl = ""
        var sha256 = ""
        if (urls != null) {
            for (i in 0 until urls.length()) {
                val u = urls.optJSONObject(i) ?: continue
                val pkgType = u.optString("packagetype", "").trim()
                val fileName = u.optString("filename", "").trim()
                if (pkgType.equals("bdist_wheel", ignoreCase = true) &&
                    fileName.endsWith("-py3-none-any.whl", ignoreCase = true)
                ) {
                    wheelUrl = u.optString("url", "").trim()
                    sha256 = u.optJSONObject("digests")?.optString("sha256", "").orEmpty().trim().lowercase()
                    break
                }
            }
        }
        if (version.isBlank() || wheelUrl.isBlank()) {
            throw IllegalStateException("Package wheel metadata missing")
        }
        return WheelReleaseMeta(version = version, wheelUrl = wheelUrl, sha256 = sha256)
    }

    private fun downloadAndInstallWheel(
        meta: WheelReleaseMeta,
        tmpFile: File,
        finalFile: File,
        minBytes: Long,
        validator: (File) -> Boolean,
    ) {
        if (tmpFile.exists()) tmpFile.delete()
        val dlReq = Request.Builder()
            .url(meta.wheelUrl)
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

        if (!tmpFile.isFile || tmpFile.length() < minBytes) {
            tmpFile.delete()
            throw IllegalStateException("Downloaded engine package incomplete")
        }
        if (meta.sha256.isNotBlank()) {
            val actualSha = md.digest().joinToString("") { "%02x".format(it) }
            if (!actualSha.equals(meta.sha256, ignoreCase = true)) {
                tmpFile.delete()
                throw IllegalStateException("Engine checksum verification failed")
            }
        }
        if (!validator(tmpFile)) {
            tmpFile.delete()
            throw IllegalStateException("Invalid engine archive structure")
        }

        val backupFile = File(finalFile.parentFile, "${finalFile.name}.bak")
        if (finalFile.isFile && finalFile.length() >= minBytes) {
            runCatching { finalFile.copyTo(backupFile, overwrite = true) }
        }

        if (finalFile.exists() && !finalFile.delete()) {
            tmpFile.copyTo(finalFile, overwrite = true)
            tmpFile.delete()
        } else if (!tmpFile.renameTo(finalFile)) {
            tmpFile.copyTo(finalFile, overwrite = true)
            tmpFile.delete()
        }
    }

    /**
     * Rolls back an updated core or EJS wheel if Python fails to import/execute it cleanly,
     * falling back to the previous `.bak` archive or the built-in bundled wheel.
     */
    fun rollbackBrokenUpdateIfNeeded(context: Context, errorMessage: String?): Boolean {
        val msg = errorMessage.orEmpty()
        val isBrokenImport = msg.contains("ImportError", ignoreCase = true) ||
            msg.contains("ModuleNotFoundError", ignoreCase = true) ||
            msg.contains("SyntaxError", ignoreCase = true) ||
            msg.contains("bad magic number", ignoreCase = true)
        if (!isBrokenImport) return false

        val appCtx = context.applicationContext
        val core = bundleFile(appCtx)
        val coreBak = File(core.parentFile, "${core.name}.bak")
        var restored = false
        if (core.exists()) {
            if (coreBak.isFile && coreBak.length() >= MIN_VALID_CORE_BYTES && verifyCoreWheelStructure(coreBak)) {
                runCatching {
                    coreBak.copyTo(core, overwrite = true)
                    restored = true
                }
            } else {
                restored = core.delete()
            }
        }
        val ejs = ejsBundleFile(appCtx)
        val ejsBak = File(ejs.parentFile, "${ejs.name}.bak")
        if (ejs.exists()) {
            if (ejsBak.isFile && ejsBak.length() >= MIN_VALID_EJS_BYTES && verifyEjsWheelStructure(ejsBak)) {
                runCatching { ejsBak.copyTo(ejs, overwrite = true) }
            } else {
                runCatching { ejs.delete() }
            }
        }
        if (restored) {
            reloadPending.set(true)
            initState(appCtx)
            UHLog.w("media_dl", "Rolled back faulty media engine wheel after import failure")
        }
        return restored
    }

    private fun checkAndApplyUpdate(appCtx: Context, force: Boolean) {
        val prev = _state.value
        _state.value = prev.copy(
            checking = true,
            updating = false,
            statusText = if (force) "Checking for engine updates…" else prev.statusText,
        )
        try {
            val coreMeta = fetchPyPiWheelMeta(PYPI_CORE_API_URL)
            val ejsMeta = runCatching { fetchPyPiWheelMeta(PYPI_EJS_API_URL) }.getOrNull()

            val now = System.currentTimeMillis()
            SettingsPrefs.setLong(appCtx, SettingsPrefs.K_EXTRACTOR_LAST_UPDATE_MS, now)

            val installedCoreVer = currentVersion(appCtx)
            val existingCore = activeBundlePath(appCtx)
            val coreUpToDate = existingCore != null && installedCoreVer == coreMeta.version

            val existingEjs = ejsBundleFile(appCtx).let { it.isFile && it.length() >= MIN_VALID_EJS_BYTES }
            val installedEjsVer = currentEjsVersion(appCtx)
            val ejsNeedsUpdate = ejsMeta != null && (!existingEjs || installedEjsVer != ejsMeta.version)

            if (coreUpToDate && !ejsNeedsUpdate) {
                val solverLabel = solverStatusLabel(appCtx)
                _state.value = _state.value.copy(
                    currentVersion = installedCoreVer,
                    checking = false,
                    updating = false,
                    lastCheckedMs = now,
                    statusText = "Up to date ($installedCoreVer) • $solverLabel",
                )
                return
            }

            _state.value = _state.value.copy(
                checking = false,
                updating = true,
                lastCheckedMs = now,
                statusText = "Updating Built-in Media Engine (${coreMeta.version})…",
            )

            val dir = engineDir(appCtx).apply { mkdirs() }
            var finalCoreVer = installedCoreVer

            if (!coreUpToDate) {
                val finalFile = bundleFile(appCtx)
                downloadAndInstallWheel(
                    meta = coreMeta,
                    tmpFile = File(dir, TEMP_BUNDLE_FILE),
                    finalFile = finalFile,
                    minBytes = MIN_VALID_CORE_BYTES,
                    validator = ::verifyCoreWheelStructure,
                )
                finalCoreVer = readCoreWheelVersion(finalFile).ifBlank { coreMeta.version }
                File(dir, VERSION_FILE).writeText(finalCoreVer)
                SettingsPrefs.setString(appCtx, SettingsPrefs.K_EXTRACTOR_VERSION, finalCoreVer)
                reloadPending.set(true)
            }

            if (ejsMeta != null && ejsNeedsUpdate) {
                runCatching {
                    downloadAndInstallWheel(
                        meta = ejsMeta,
                        tmpFile = File(dir, TEMP_EJS_BUNDLE_FILE),
                        finalFile = ejsBundleFile(appCtx),
                        minBytes = MIN_VALID_EJS_BYTES,
                        validator = ::verifyEjsWheelStructure,
                    )
                    File(dir, EJS_VERSION_FILE).writeText(ejsMeta.version)
                    reloadPending.set(true)
                }.onFailure { t ->
                    UHLog.w("media_dl", "JS solver package sync note: ${t.message}")
                }
            }

            val resolvedVer = finalCoreVer.ifBlank { coreMeta.version }
            val solverLabel = solverStatusLabel(appCtx)
            _state.value = _state.value.copy(
                currentVersion = resolvedVer,
                checking = false,
                updating = false,
                lastCheckedMs = now,
                statusText = "Updated ($resolvedVer) • $solverLabel",
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            UHLog.w("media_dl", "Media engine update check note: ${t.message}")
            val ver = currentVersion(appCtx)
            val hasBundle = activeBundlePath(appCtx) != null
            val solverLabel = solverStatusLabel(appCtx)
            _state.value = _state.value.copy(
                currentVersion = ver,
                checking = false,
                updating = false,
                statusText = if (force) {
                    "Could not check right now — tap to retry"
                } else if (hasBundle && ver.isNotBlank()) {
                    "Up to date ($ver) • $solverLabel"
                } else {
                    "Built-in default • $solverLabel"
                },
            )
        }
    }

    private fun verifyCoreWheelStructure(file: File): Boolean = runCatching {
        ZipFile(file).use { zip ->
            zip.getEntry("yt_dlp/__init__.py") != null &&
                zip.getEntry("yt_dlp/YoutubeDL.py") != null &&
                zip.getEntry("yt_dlp/version.py") != null
        }
    }.getOrDefault(false)

    private fun verifyEjsWheelStructure(file: File): Boolean = runCatching {
        ZipFile(file).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val n = entries.nextElement().name
                if (n.contains("yt_dlp_ejs/", ignoreCase = true) || n.endsWith(".js", ignoreCase = true)) {
                    return@use true
                }
            }
            false
        }
    }.getOrDefault(false)

    private fun readCoreWheelVersion(file: File): String = runCatching {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("yt_dlp/version.py") ?: return@use ""
            val txt = zip.getInputStream(entry).bufferedReader().use { it.readText() }
            Regex("""__version__\s*=\s*['"]([^'"]+)['"]""").find(txt)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        }
    }.getOrDefault("")

    // --- Section: StreamSnifferRulesStorage ---

    private const val SNIFFER_RULES_FILE = "sniffer_rules.json"
    private const val SNIFFER_RULES_ASSET = "web_extensions/uh_bridge/uh_sniffer_rules.json"

    @Volatile
    private var cachedSnifferRulesJson: String? = null

    fun getActiveSnifferRulesJson(context: Context): String {
        cachedSnifferRulesJson?.let { if (it.isNotBlank()) return it }
        val appCtx = context.applicationContext
        val dir = engineDir(appCtx)
        val updatedFile = File(dir, SNIFFER_RULES_FILE)
        val backupFile = File(dir, "$SNIFFER_RULES_FILE.bak")
        if (updatedFile.isFile && updatedFile.length() in 64L..262_144L) {
            val txt = runCatching { updatedFile.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
            if (isValidSnifferRulesJson(txt)) {
                cachedSnifferRulesJson = txt
                return txt
            }
            if (backupFile.isFile && backupFile.length() in 64L..262_144L) {
                val bakTxt = runCatching { backupFile.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
                if (isValidSnifferRulesJson(bakTxt)) {
                    runCatching { backupFile.copyTo(updatedFile, overwrite = true) }
                    cachedSnifferRulesJson = bakTxt
                    return bakTxt
                }
            }
            runCatching { updatedFile.delete() }
        }
        val bundled = runCatching {
            appCtx.assets.open(SNIFFER_RULES_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrDefault("")
        if (isValidSnifferRulesJson(bundled)) {
            cachedSnifferRulesJson = bundled
            return bundled
        }
        return ""
    }

    fun installSnifferRulesJson(context: Context, jsonText: String): Boolean {
        if (!isValidSnifferRulesJson(jsonText)) return false
        val appCtx = context.applicationContext
        val dir = engineDir(appCtx).apply { mkdirs() }
        val finalFile = File(dir, SNIFFER_RULES_FILE)
        val tmpFile = File(dir, "$SNIFFER_RULES_FILE.tmp")
        val bakFile = File(dir, "$SNIFFER_RULES_FILE.bak")
        return runCatching {
            tmpFile.writeText(jsonText, Charsets.UTF_8)
            if (finalFile.isFile && isValidSnifferRulesJson(finalFile.readText(Charsets.UTF_8))) {
                runCatching { finalFile.copyTo(bakFile, overwrite = true) }
            }
            if (finalFile.exists()) finalFile.delete()
            if (!tmpFile.renameTo(finalFile)) {
                tmpFile.copyTo(finalFile, overwrite = true)
                tmpFile.delete()
            }
            cachedSnifferRulesJson = jsonText
            true
        }.getOrDefault(false)
    }

    private fun isValidSnifferRulesJson(raw: String): Boolean {
        if (raw.isBlank() || raw.length > 262_144) return false
        return runCatching {
            val obj = JSONObject(raw)
            obj.optInt("version", 0) >= 1 &&
                obj.optJSONArray("streamOnlyExtensions")?.let { it.length() > 0 } == true &&
                obj.optJSONArray("subtitleExtensions")?.let { it.length() > 0 } == true
        }.getOrDefault(false)
    }

    private fun engineDir(context: Context): File = File(context.filesDir, ENGINE_DIR)
    private fun bundleFile(context: Context): File = File(engineDir(context), BUNDLE_FILE)
    private fun ejsBundleFile(context: Context): File = File(engineDir(context), EJS_BUNDLE_FILE)
}

package app.harvester.companion

import android.content.Context
import app.harvester.companion.capture.CaptureExportFormat
import app.harvester.companion.capture.CaptureModule
import app.harvester.companion.capture.CapturePreset
import app.harvester.companion.capture.CaptureStudioEngine
import org.json.JSONObject

/**
 * Backward-compatible thin facade delegating to [CaptureStudioEngine].
 */
object SessionRecorder {

    val ALL_CATEGORIES = listOf(
        "header", "wasm_blob", "wasm_memory", "crypto",
        "atob", "textdecoder", "worker_fetch", "sw_fetch", "wasm_call",
    )

    fun init(ctx: Context) {
        CaptureStudioEngine.init(ctx)
    }

    fun isActive(): Boolean = CaptureStudioEngine.isActive()

    fun isRawMode(): Boolean = CaptureStudioEngine.state.value.preset == CapturePreset.RAW

    fun setRawMode(on: Boolean) {
        CaptureStudioEngine.setPreset(if (on) CapturePreset.RAW else CapturePreset.SMART)
    }

    fun isEnabled(category: String): Boolean {
        val mod = mapLegacyCategory(category) ?: return true
        return mod in CaptureStudioEngine.state.value.enabledModules
    }

    fun setEnabled(category: String, on: Boolean) {
        val mod = mapLegacyCategory(category) ?: return
        CaptureStudioEngine.setModuleEnabled(mod, on)
    }

    fun start() = CaptureStudioEngine.start()

    fun stop() = CaptureStudioEngine.stop()

    fun reset() = CaptureStudioEngine.reset()

    suspend fun save(ctx: Context): String? {
        val st = CaptureStudioEngine.state.value
        if (st.totalCapturedCount == 0) return null
        return CaptureStudioEngine.exportSession(
            ctx = ctx,
            format = CaptureExportFormat.COMPACT_ZIP,
            redactSecrets = st.privacyShieldEnabled,
        )
    }

    fun record(type: String, payload: JSONObject) {
        if (!CaptureStudioEngine.isActive()) return
        CaptureStudioEngine.onExtensionHookEvent(
            JSONObject().apply {
                put("category", type)
                put("pageUrl", payload.optString("url"))
                put("payload", payload)
            },
        )
    }

    fun record(type: String, block: JSONObject.() -> Unit) {
        if (!CaptureStudioEngine.isActive()) return
        val o = JSONObject()
        runCatching { o.block() }
        record(type, o)
    }

    fun count(): Int = CaptureStudioEngine.state.value.totalCapturedCount

    fun filteredCount(): Int = CaptureStudioEngine.state.value.filteredNoiseCount

    fun duplicateCount(): Int = CaptureStudioEngine.state.value.deduplicatedCount

    fun currentId(): String = CaptureStudioEngine.state.value.sessionId.ifBlank { UHLog.sessionId }

    private fun mapLegacyCategory(category: String): CaptureModule? = when (category) {
        "header" -> CaptureModule.NETWORK
        "wasm_blob", "wasm_memory", "wasm_call" -> CaptureModule.WASM
        "crypto" -> CaptureModule.CRYPTO
        "atob", "textdecoder" -> CaptureModule.DECODE
        "worker_fetch", "sw_fetch" -> CaptureModule.WORKERS
        else -> null
    }
}

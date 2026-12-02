package dev.micprobe

import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

object Exporter {

    private const val LEGEND =
        "CONFIRMED = returned by an Android Bluetooth API, broadcast or callback. " +
            "ASSUMPTION = heuristic, unverified. LIMITATION = not observable via Android APIs or by this app. " +
            "INFO = app activity. This app sends no configuration commands and no application data."

    private fun environment(): JSONObject = JSONObject().apply {
        put("manufacturer", Build.MANUFACTURER)
        put("model", Build.MODEL)
        put("androidRelease", Build.VERSION.RELEASE)
        put("sdkInt", Build.VERSION.SDK_INT)
    }

    fun toJson(): String {
        val now = System.currentTimeMillis()
        val log = JSONArray()
        ObservationLog.snapshot().forEach {
            log.put(JSONObject().apply {
                put("epochMs", it.epochMs)
                put("time", ObservationLog.iso(it.epochMs))
                put("kind", it.kind.name)
                put("source", it.source)
                put("message", it.message)
            })
        }
        return JSONObject().apply {
            put("schema", 1)
            put("app", "MicProbe (read-only)")
            put("exportedAt", ObservationLog.iso(now))
            put("legend", LEGEND)
            put("environment", environment())
            put("baselineAddresses", DeviceRegistry.baseline?.let { JSONArray(it.toList()) })
            put("devices", DeviceRegistry.allJson())
            put("log", log)
        }.toString(2)
    }

    fun toText(): String = buildString {
        val now = System.currentTimeMillis()
        appendLine("MicProbe (read-only) export")
        appendLine("exportedAt: ${ObservationLog.iso(now)}")
        appendLine("phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine(LEGEND)
        appendLine()
        appendLine("=== DEVICES ===")
        appendLine(DeviceRegistry.allText())
        appendLine("=== LOG ===")
        ObservationLog.snapshot().forEach {
            appendLine("${ObservationLog.iso(it.epochMs)} [${it.kind}] ${it.source}: ${it.message}")
        }
    }
}

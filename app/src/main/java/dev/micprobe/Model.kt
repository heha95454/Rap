package dev.micprobe

import android.bluetooth.BluetoothDevice
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * CONFIRMED  = directly returned by an Android Bluetooth API / broadcast / callback.
 * ASSUMPTION = a heuristic or inference. NOT verified. Never treat as fact.
 * LIMITATION = something Android (or this app) cannot observe.
 * INFO       = app lifecycle / user actions.
 */
enum class Kind { CONFIRMED, ASSUMPTION, LIMITATION, INFO }

data class LogEntry(val epochMs: Long, val kind: Kind, val source: String, val message: String)

object ObservationLog {
    private val lock = Any()
    private val entries = ArrayList<LogEntry>()

    @Volatile
    var listener: (() -> Unit)? = null

    fun add(kind: Kind, source: String, message: String) {
        synchronized(lock) { entries.add(LogEntry(System.currentTimeMillis(), kind, source, message)) }
        listener?.invoke()
    }

    fun snapshot(): List<LogEntry> = synchronized(lock) { ArrayList(entries) }

    fun clear() {
        synchronized(lock) { entries.clear() }
        listener?.invoke()
    }

    fun iso(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).format(Date(ms))

    fun clock(ms: Long): String =
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(ms))
}

/** Everything observed about one Bluetooth address. All fields are API-reported unless noted. */
class DeviceRecord(val address: String) {
    var firstSeenMs = System.currentTimeMillis()
    var lastSeenMs = firstSeenMs

    val names = LinkedHashMap<String, MutableSet<String>>() // name -> sources that reported it

    var bondState: Int? = null
    var stackDeviceType: Int? = null // as classified by the Android stack; may be UNKNOWN

    var classRawHex: String? = null
    var classMajor: String? = null
    var classServices: List<String> = emptyList()

    var discoverySeen = false // returned by BluetoothAdapter.startDiscovery()
    var discoveryRssi: Int? = null

    var bleSeen = false // returned by BluetoothLeScanner
    var bleRssi: Int? = null
    var bleConnectable: Boolean? = null
    var bleLocalName: String? = null
    var bleTxPower: Int? = null
    var bleServiceUuids: List<String> = emptyList()
    var bleManufacturer: Map<String, String> = emptyMap()
    var bleServiceData: Map<String, String> = emptyMap()
    var bleRawHex: String? = null

    var sdpState: String = "not attempted"
    var sdpUuids: List<String>? = null

    var gattState: String = "not attempted"
    var gattServices: List<String> = emptyList()

    fun addName(name: String, source: String) {
        names.getOrPut(name) { LinkedHashSet() }.add(source)
    }

    fun isBonded() = bondState == BluetoothDevice.BOND_BONDED

    fun bestRssi(): Int? = listOfNotNull(discoveryRssi, bleRssi).maxOrNull()

    fun primaryName(): String = names.keys.firstOrNull() ?: "(no name reported)"

    fun isNew(baseline: Set<String>?) = baseline != null && address !in baseline

    fun rowText(baseline: Set<String>?): String {
        val flags = buildString {
            if (discoverySeen) append('D')
            if (bleSeen) append('L')
            if (isBonded()) append('P')
        }
        val rssi = bestRssi()?.let { "${it}dBm" } ?: "-"
        return (if (isNew(baseline)) "NEW " else "") +
            "$address [$flags] $rssi\n  ${primaryName()}"
    }

    /** Heuristics only. Each line must be read as an assumption. */
    fun hints(baseline: Set<String>?): List<String> {
        val out = ArrayList<String>()
        if (names.keys.any { it.contains("dji", true) || it.contains("mic", true) }) {
            out.add("Name contains 'dji' or 'mic'. Name-based guess; names can be spoofed, cached or absent.")
        }
        if (isNew(baseline)) {
            out.add("Address was not present when the baseline was set. Consistent with a device newly put in pairing mode, but not proof. BLE addresses may rotate and look 'new'.")
        }
        if (classMajor == "AUDIO_VIDEO") {
            out.add("Class of Device major class is AUDIO_VIDEO. This says what the device claims to be, not what its control channel is.")
        }
        if (sdpUuids?.any { it.contains("0x1101") } == true) {
            out.add("SDP lists a Serial Port UUID (0x1101). That shows a serial-style service exists. It does NOT show DJI uses it for configuration.")
        }
        if (discoverySeen && bleSeen) {
            out.add("Same address reported by classic discovery and BLE scan. Suggests dual-mode, but some stacks report LE-only devices in classic discovery.")
        }
        if (!discoverySeen && bleSeen && !isBonded()) {
            out.add("Seen only via BLE. Cannot conclude anything about BR/EDR support from this.")
        }
        return out
    }

    fun describe(baseline: Set<String>?): String = buildString {
        appendLine(address)
        appendLine("CONFIRMED (returned by Android APIs)")
        appendLine("- names: " + if (names.isEmpty()) "none reported" else names.entries.joinToString("; ") { "'${it.key}' via ${it.value.joinToString(",")}" })
        appendLine("- bond state: ${bondState?.let { Decoders.bondName(it) } ?: "unknown"}")
        appendLine("- stack device type: ${stackDeviceType?.let { Decoders.deviceTypeName(it) } ?: "unknown"}")
        appendLine("- class of device: ${classRawHex ?: "not reported"}  major=${classMajor ?: "-"}")
        appendLine("- class service bits: ${if (classServices.isEmpty()) "-" else classServices.joinToString(",")}")
        appendLine("- classic discovery: ${if (discoverySeen) "seen, rssi=${discoveryRssi ?: "n/a"}" else "not seen"}")
        appendLine("- BLE scan: ${if (bleSeen) "seen, rssi=${bleRssi ?: "n/a"}, connectable=${bleConnectable ?: "n/a"}" else "not seen"}")
        if (bleSeen) {
            appendLine("  local name=${bleLocalName ?: "-"} txPower=${bleTxPower ?: "-"}")
            appendLine("  service UUIDs: ${if (bleServiceUuids.isEmpty()) "-" else ""}")
            bleServiceUuids.forEach { appendLine("    $it") }
            appendLine("  manufacturer data: ${if (bleManufacturer.isEmpty()) "-" else ""}")
            bleManufacturer.forEach { appendLine("    company id ${it.key}: ${it.value}") }
            appendLine("  service data: ${if (bleServiceData.isEmpty()) "-" else ""}")
            bleServiceData.forEach { appendLine("    ${it.key}: ${it.value}") }
            appendLine("  raw advertisement: ${bleRawHex ?: "-"}")
        }
        appendLine("- SDP: $sdpState")
        sdpUuids?.forEach { appendLine("    $it") }
        appendLine("- GATT: $gattState")
        gattServices.forEach { appendLine("    $it") }
        appendLine("UNVERIFIED HINTS (assumptions)")
        val h = hints(baseline)
        if (h.isEmpty()) appendLine("- none") else h.forEach { appendLine("- $it") }
    }

    fun toJson(baseline: Set<String>?): JSONObject = JSONObject().apply {
        put("address", address)
        put("firstSeen", ObservationLog.iso(firstSeenMs))
        put("lastSeen", ObservationLog.iso(lastSeenMs))
        put("confirmed", JSONObject().apply {
            put("names", JSONObject().also { n -> names.forEach { (k, v) -> n.put(k, JSONArray(v.toList())) } })
            put("bondState", bondState?.let { Decoders.bondName(it) })
            put("stackDeviceType", stackDeviceType?.let { Decoders.deviceTypeName(it) })
            put("classOfDeviceHex", classRawHex)
            put("classMajor", classMajor)
            put("classServiceBits", JSONArray(classServices))
            put("classicDiscoverySeen", discoverySeen)
            put("classicDiscoveryRssi", discoveryRssi)
            put("bleSeen", bleSeen)
            put("bleRssi", bleRssi)
            put("bleConnectable", bleConnectable)
            put("bleLocalName", bleLocalName)
            put("bleTxPower", bleTxPower)
            put("bleServiceUuids", JSONArray(bleServiceUuids))
            put("bleManufacturerData", JSONObject(bleManufacturer))
            put("bleServiceData", JSONObject(bleServiceData))
            put("bleRawAdvertisementHex", bleRawHex)
            put("sdpState", sdpState)
            put("sdpUuids", sdpUuids?.let { JSONArray(it) })
            put("gattState", gattState)
            put("gattServices", JSONArray(gattServices))
        })
        put("unverifiedHints", JSONArray(hints(baseline)))
    }
}

object DeviceRegistry {
    private val map = LinkedHashMap<String, DeviceRecord>()

    /** Platform device objects, kept so GATT/SDP/pairing use the exact object the scan returned. */
    val devices = ConcurrentHashMap<String, BluetoothDevice>()

    @Volatile
    var baseline: Set<String>? = null

    @Synchronized
    fun update(address: String, block: (DeviceRecord) -> Unit): DeviceRecord {
        val r = map.getOrPut(address) { DeviceRecord(address) }
        r.lastSeenMs = System.currentTimeMillis()
        block(r)
        return r
    }

    @Synchronized
    fun addresses(): Set<String> = LinkedHashSet(map.keys)

    @Synchronized
    fun rows(): List<Pair<String, String>> {
        val b = baseline
        return map.values
            .sortedWith(
                compareByDescending<DeviceRecord> { it.isNew(b) }
                    .thenByDescending { it.bestRssi() ?: -999 }
            )
            .map { it.address to it.rowText(b) }
    }

    @Synchronized
    fun describe(address: String?): String {
        val r = address?.let { map[it] } ?: return "Tap a device above."
        return r.describe(baseline)
    }

    @Synchronized
    fun hasBle(address: String): Boolean = map[address]?.bleSeen == true

    @Synchronized
    fun allJson(): JSONArray {
        val b = baseline
        return JSONArray().also { a -> map.values.forEach { a.put(it.toJson(b)) } }
    }

    @Synchronized
    fun allText(): String {
        val b = baseline
        return map.values.joinToString("\n") { it.describe(b) }
    }

    @Synchronized
    fun clear() {
        map.clear()
        devices.clear()
        baseline = null
    }
}

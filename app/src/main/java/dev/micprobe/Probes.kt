package dev.micprobe

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * SDP probe. Uses only the public API: BluetoothDevice.uuids (cached) and fetchUuidsWithSdp().
 * Result arrives via ACTION_UUID in BluetoothObserver.
 */
object SdpProbe {
    private val handler = Handler(Looper.getMainLooper())

    @SuppressLint("MissingPermission")
    fun start(d: BluetoothDevice) {
        val addr = d.address
        ObservationLog.add(
            Kind.LIMITATION, "sdp",
            "Public Android APIs return only a list of service-class UUIDs. RFCOMM channel numbers, L2CAP PSMs and SDP attributes are NOT exposed."
        )
        val cached = try { d.uuids } catch (e: SecurityException) { null }
        if (cached != null) {
            val labels = cached.map { Decoders.uuidLabel(it.uuid) }
            DeviceRegistry.update(addr) {
                it.sdpUuids = labels
                it.sdpState = "cached list from device.uuids, ${labels.size} UUID(s); SDP refresh requested"
            }
            ObservationLog.add(Kind.CONFIRMED, "sdp", "device.uuids (stack cache, may be stale) for $addr: ${labels.size} UUID(s)")
            labels.forEach { ObservationLog.add(Kind.CONFIRMED, "sdp", "  $it") }
        } else {
            DeviceRegistry.update(addr) { it.sdpState = "no cached list; SDP query requested" }
            ObservationLog.add(Kind.CONFIRMED, "sdp", "device.uuids for $addr returned null (nothing cached)")
        }
        val started = try { d.fetchUuidsWithSdp() } catch (e: SecurityException) { false }
        ObservationLog.add(Kind.CONFIRMED, "sdp", "fetchUuidsWithSdp() returned $started (true = query was started)")
        handler.postDelayed({
            DeviceRegistry.update(addr) {
                if (it.sdpState.contains("requested")) {
                    it.sdpState = "no ACTION_UUID within 15 s (device off, out of range, not connectable, or stack declined)"
                    ObservationLog.add(Kind.CONFIRMED, "sdp", "No ACTION_UUID for $addr within 15 s")
                }
            }
        }, 15_000)
    }
}

/**
 * GATT enumeration. Connects over LE, runs service discovery, logs the attribute table, disconnects.
 * Never reads, writes, or subscribes to any characteristic or descriptor.
 */
@SuppressLint("MissingPermission")
class GattProbe(
    private val ctx: Context,
    private val device: BluetoothDevice,
    private val onFinished: () -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val addr = device.address
    private var gatt: BluetoothGatt? = null
    private var finished = false
    private val timeout = Runnable { finish("timeout after 20 s", "no result within 20 s") }

    fun start() {
        DeviceRegistry.update(addr) { it.gattState = "connecting" }
        ObservationLog.add(Kind.INFO, "gatt", "connectGatt(TRANSPORT_LE) to $addr; enumeration only, no reads or writes")
        handler.postDelayed(timeout, 20_000)
        gatt = device.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE)
    }

    fun cancel() = finish("cancelled by user", "cancelled")

    @Synchronized
    private fun finish(reason: String, state: String) {
        if (finished) return
        finished = true
        handler.removeCallbacks(timeout)
        DeviceRegistry.update(addr) { r ->
            if (r.gattState == "connecting" || r.gattState == "connected, discovering") r.gattState = state
        }
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (e: Exception) {
            // ignore; best effort
        }
        gatt = null
        ObservationLog.add(Kind.INFO, "gatt", "GATT session closed: $reason")
        handler.post { onFinished() }
    }

    private fun stateName(s: Int) = when (s) {
        BluetoothProfile.STATE_CONNECTED -> "CONNECTED"
        BluetoothProfile.STATE_DISCONNECTED -> "DISCONNECTED"
        BluetoothProfile.STATE_CONNECTING -> "CONNECTING"
        BluetoothProfile.STATE_DISCONNECTING -> "DISCONNECTING"
        else -> "UNKNOWN($s)"
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            ObservationLog.add(Kind.CONFIRMED, "gatt", "onConnectionStateChange status=$status newState=${stateName(newState)}")
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                DeviceRegistry.update(addr) { it.gattState = "connected, discovering" }
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                finish("disconnected (status=$status)", "connection failed or closed (status=$status)")
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            ObservationLog.add(Kind.CONFIRMED, "gatt", "onServicesDiscovered status=$status")
            if (status != BluetoothGatt.GATT_SUCCESS) {
                finish("service discovery failed", "service discovery failed (status=$status)")
                return
            }
            val lines = ArrayList<String>()
            for (s in g.services) {
                lines.add("service ${Decoders.uuidLabel(s.uuid)}")
                for (c in s.characteristics) {
                    lines.add("  char ${Decoders.uuidLabel(c.uuid)} props=${Decoders.gattProps(c.properties)}")
                    for (ds in c.descriptors) {
                        lines.add("    desc ${Decoders.uuidLabel(ds.uuid)}")
                    }
                }
            }
            DeviceRegistry.update(addr) {
                it.gattServices = lines
                it.gattState = "enumerated ${g.services.size} service(s)"
            }
            ObservationLog.add(Kind.CONFIRMED, "gatt", "${g.services.size} service(s) on $addr")
            lines.forEach { ObservationLog.add(Kind.CONFIRMED, "gatt", it) }
            ObservationLog.add(
                Kind.LIMITATION, "gatt",
                "Property flags show what the attribute table declares, not what a write would do. No characteristic was read or written."
            )
            finish("enumeration complete", "enumerated ${g.services.size} service(s)")
        }
    }
}

package dev.micprobe

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat

/** Copies what the platform reports about a BluetoothDevice into the registry. Read-only. */
object Recorder {
    @SuppressLint("MissingPermission")
    fun device(
        d: BluetoothDevice,
        source: String,
        cls: BluetoothClass? = null,
        rssi: Int? = null,
        reportedName: String? = null,
        fromDiscovery: Boolean = false
    ) {
        DeviceRegistry.devices[d.address] = d
        val name = reportedName ?: try { d.name } catch (e: SecurityException) { null }
        val bc = cls ?: try { d.bluetoothClass } catch (e: SecurityException) { null }
        val type = try { d.type } catch (e: SecurityException) { null }
        val bond = try { d.bondState } catch (e: SecurityException) { null }
        DeviceRegistry.update(d.address) { r ->
            if (fromDiscovery) {
                r.discoverySeen = true
                if (rssi != null) r.discoveryRssi = rssi
            }
            if (bond != null) r.bondState = bond
            if (type != null) r.stackDeviceType = type
            if (!name.isNullOrEmpty()) r.addName(name, source)
            if (bc != null) {
                r.classRawHex = "0x" + bc.toString()
                r.classMajor = Decoders.majorClassName(bc.majorDeviceClass)
                r.classServices = Decoders.serviceNames(bc)
            }
        }
    }
}

/** Receives system Bluetooth broadcasts: discovery results, name changes, bond changes, SDP UUIDs. */
class BluetoothObserver(private val ctx: Context) : BroadcastReceiver() {

    var onDiscoveryFinished: (() -> Unit)? = null

    fun register() {
        val f = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_NAME_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_UUID)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        ContextCompat.registerReceiver(ctx, this, f, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun unregister() {
        try {
            ctx.unregisterReceiver(this)
        } catch (_: IllegalArgumentException) {
        }
    }

    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            BluetoothAdapter.ACTION_DISCOVERY_STARTED ->
                ObservationLog.add(Kind.CONFIRMED, "classic", "ACTION_DISCOVERY_STARTED")

            BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                ObservationLog.add(Kind.CONFIRMED, "classic", "ACTION_DISCOVERY_FINISHED")
                onDiscoveryFinished?.invoke()
            }

            BluetoothDevice.ACTION_FOUND -> {
                val d = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
                val cls = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_CLASS, BluetoothClass::class.java)
                val raw = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE)
                val rssi = if (raw == Short.MIN_VALUE) null else raw.toInt()
                val name = intent.getStringExtra(BluetoothDevice.EXTRA_NAME)
                Recorder.device(d, "classic-discovery", cls, rssi, name, fromDiscovery = true)
                ObservationLog.add(
                    Kind.CONFIRMED, "classic",
                    "ACTION_FOUND ${d.address} name=${name ?: "(none)"} rssi=${rssi ?: "n/a"} " +
                        "cod=${cls?.let { "0x" + it.toString() } ?: "n/a"} major=${cls?.let { Decoders.majorClassName(it.majorDeviceClass) } ?: "n/a"}"
                )
            }

            BluetoothDevice.ACTION_NAME_CHANGED -> {
                val d = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
                val name = intent.getStringExtra(BluetoothDevice.EXTRA_NAME)
                Recorder.device(d, "name-changed", reportedName = name)
                ObservationLog.add(Kind.CONFIRMED, "classic", "ACTION_NAME_CHANGED ${d.address} name=${name ?: "(none)"}")
            }

            BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                val d = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
                val now = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)
                val prev = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1)
                DeviceRegistry.devices[d.address] = d
                DeviceRegistry.update(d.address) { it.bondState = now }
                ObservationLog.add(
                    Kind.CONFIRMED, "bond",
                    "ACTION_BOND_STATE_CHANGED ${d.address} ${Decoders.bondName(prev)} -> ${Decoders.bondName(now)}"
                )
            }

            BluetoothDevice.ACTION_UUID -> {
                val d = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
                @Suppress("DEPRECATION")
                val raw = intent.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID)
                val uuids = raw?.mapNotNull { (it as? ParcelUuid)?.uuid }
                if (uuids == null) {
                    DeviceRegistry.update(d.address) { it.sdpState = "ACTION_UUID received with no UUID list" }
                    ObservationLog.add(Kind.CONFIRMED, "sdp", "ACTION_UUID ${d.address}: no UUID list in intent")
                } else {
                    val labels = uuids.map { Decoders.uuidLabel(it) }
                    DeviceRegistry.update(d.address) {
                        it.sdpUuids = labels
                        it.sdpState = "ACTION_UUID received, ${labels.size} UUID(s)"
                    }
                    ObservationLog.add(Kind.CONFIRMED, "sdp", "ACTION_UUID ${d.address}: ${labels.size} UUID(s)")
                    labels.forEach { ObservationLog.add(Kind.CONFIRMED, "sdp", "  $it") }
                }
            }
        }
    }
}

/** BLE advertisement scanner. Passive: no connection is made. */
class BleScanner(private val adapter: BluetoothAdapter) {
    private val handler = Handler(Looper.getMainLooper())
    private var callback: ScanCallback? = null
    private var stopRunnable: Runnable? = null
    private val logged = HashSet<String>()

    @SuppressLint("MissingPermission")
    fun start(durationMs: Long, onFinished: () -> Unit) {
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            ObservationLog.add(Kind.LIMITATION, "ble", "bluetoothLeScanner is null (Bluetooth off or BLE unsupported). BLE scan skipped.")
            onFinished()
            return
        }
        logged.clear()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handle(result)
            }

            override fun onScanFailed(errorCode: Int) {
                ObservationLog.add(Kind.CONFIRMED, "ble", "onScanFailed errorCode=$errorCode")
            }
        }
        callback = cb
        ObservationLog.add(Kind.INFO, "ble", "BLE scan started for ${durationMs / 1000}s (passive, no connection)")
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
        val r = Runnable {
            stop()
            onFinished()
        }
        stopRunnable = r
        handler.postDelayed(r, durationMs)
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        stopRunnable?.let { handler.removeCallbacks(it) }
        stopRunnable = null
        val cb = callback ?: return
        callback = null
        try {
            adapter.bluetoothLeScanner?.stopScan(cb)
            ObservationLog.add(Kind.INFO, "ble", "BLE scan stopped")
        } catch (e: Exception) {
            ObservationLog.add(Kind.INFO, "ble", "stopScan failed: ${e.javaClass.simpleName}")
        }
    }

    private fun handle(result: ScanResult) {
        val d = result.device
        val rec = result.scanRecord
        Recorder.device(d, "ble-scan")
        DeviceRegistry.update(d.address) { r ->
            r.bleSeen = true
            r.bleRssi = result.rssi
            r.bleConnectable = result.isConnectable
            if (rec != null) {
                rec.deviceName?.let {
                    r.bleLocalName = it
                    r.addName(it, "ble-advertisement")
                }
                r.bleTxPower = rec.txPowerLevel.takeIf { it != Int.MIN_VALUE }
                r.bleServiceUuids = rec.serviceUuids?.map { Decoders.uuidLabel(it.uuid) } ?: emptyList()
                val m = LinkedHashMap<String, String>()
                val sd = rec.manufacturerSpecificData
                for (i in 0 until sd.size()) {
                    m["0x" + "%04X".format(sd.keyAt(i))] = Decoders.hex(sd.valueAt(i)) ?: ""
                }
                r.bleManufacturer = m
                r.bleServiceData = rec.serviceData.entries.associate { it.key.uuid.toString() to (Decoders.hex(it.value) ?: "") }
                r.bleRawHex = Decoders.hex(rec.bytes)
            }
        }
        if (logged.add(d.address)) {
            ObservationLog.add(
                Kind.CONFIRMED, "ble",
                "advertisement from ${d.address} name=${rec?.deviceName ?: "(none)"} rssi=${result.rssi} connectable=${result.isConnectable}"
            )
        }
    }
}

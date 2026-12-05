package dev.micprobe

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

@SuppressLint("MissingPermission")
class MainActivity : AppCompatActivity() {

    private val required = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    private val ui = Handler(Looper.getMainLooper())

    private var adapter: BluetoothAdapter? = null
    private var observer: BluetoothObserver? = null
    private var ble: BleScanner? = null
    private var gatt: GattProbe? = null
    private var spp: SppProbe? = null
    @Volatile private var pendingSppCapture: SppCapture? = null
    private var selected: String? = null
    private var rowAddresses: List<String> = emptyList()

    @Volatile
    private var refreshQueued = false

    private lateinit var tvStatus: TextView
    private lateinit var tvDetail: TextView
    private lateinit var tvLog: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var listAdapter: ArrayAdapter<String>

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
            if (r.values.all { it }) {
                ObservationLog.add(Kind.INFO, "app", "Bluetooth permissions granted. Tap the button again.")
            } else {
                ObservationLog.add(Kind.INFO, "app", "Bluetooth permissions denied. Scanning and probing are unavailable.")
            }
        }

    private val jsonExport =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            writeExport(uri, Exporter.toJson())
        }

    private val textExport =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            writeExport(uri, Exporter.toText())
        }

    private val sppZipExport =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            val capture = pendingSppCapture
            pendingSppCapture = null
            if (uri != null && capture != null) writeSppZip(uri, capture)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvDetail = findViewById(R.id.tvDetail)
        tvLog = findViewById(R.id.tvLog)
        logScroll = findViewById(R.id.logScroll)
        val list = findViewById<ListView>(R.id.deviceList)
        listAdapter = ArrayAdapter(this, R.layout.row_device, ArrayList<String>())
        list.adapter = listAdapter
        list.setOnItemClickListener { _, _, pos, _ ->
            rowAddresses.getOrNull(pos)?.let {
                selected = it
                scheduleRefresh()
            }
        }

        adapter = getSystemService(BluetoothManager::class.java)?.adapter
        ObservationLog.listener = { scheduleRefresh() }

        ObservationLog.add(Kind.INFO, "app", "MicProbe started. Read-only: no configuration commands, no application data, no firmware operations.")
        ObservationLog.add(
            Kind.CONFIRMED, "env",
            "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), " +
                "adapter present=${adapter != null}, LE scanner supported=${packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)}"
        )
        ObservationLog.add(
            Kind.LIMITATION, "env",
            "BLUETOOTH_SCAN is declared neverForLocation, so Android may drop some BLE advertisements it considers location-bearing (e.g. beacons)."
        )

        observer = BluetoothObserver(applicationContext).also {
            it.onDiscoveryFinished = { ui.post { setStatus("Idle (classic discovery finished)") } }
            it.register()
        }
        adapter?.let { ble = BleScanner(it) }

        findViewById<Button>(R.id.btnScan).setOnClickListener { startScan() }
        findViewById<Button>(R.id.btnStop).setOnClickListener { stopAll() }
        findViewById<Button>(R.id.btnBaseline).setOnClickListener { setBaseline() }
        findViewById<Button>(R.id.btnPair).setOnClickListener { pairSelected() }
        findViewById<Button>(R.id.btnSdp).setOnClickListener { sdpSelected() }
        findViewById<Button>(R.id.btnGatt).setOnClickListener { gattSelected() }
        findViewById<Button>(R.id.btnSpp).setOnClickListener { sppSelected() }
        findViewById<Button>(R.id.btnExportJson).setOnClickListener { jsonExport.launch("micprobe_${stamp()}.json") }
        findViewById<Button>(R.id.btnExportTxt).setOnClickListener { textExport.launch("micprobe_${stamp()}.txt") }
        findViewById<Button>(R.id.btnClear).setOnClickListener {
            stopAll()
            DeviceRegistry.clear()
            ObservationLog.clear()
            selected = null
        }
        scheduleRefresh()
    }

    override fun onDestroy() {
        stopAll()
        observer?.unregister()
        ObservationLog.listener = null
        super.onDestroy()
    }

    // ---------- scanning ----------

    private fun hasPerms() =
        required.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

    private fun ensureReady(): BluetoothAdapter? {
        if (!hasPerms()) {
            permLauncher.launch(required)
            return null
        }
        val a = adapter
        if (a == null) {
            setStatus("No Bluetooth adapter")
            return null
        }
        if (!a.isEnabled) {
            ObservationLog.add(Kind.INFO, "app", "Bluetooth is off. Turn it on in system settings, then retry.")
            setStatus("Bluetooth is off")
            return null
        }
        return a
    }

    private fun startScan() {
        val a = ensureReady() ?: return
        stopAll()
        loadBonded(a)
        setStatus("BLE scan (10 s), then classic discovery (~12 s)")
        ble?.start(10_000) { startClassic(a) }
    }

    private fun startClassic(a: BluetoothAdapter) {
        ui.post {
            if (!hasPerms()) return@post
            val ok = a.startDiscovery()
            ObservationLog.add(Kind.CONFIRMED, "classic", "startDiscovery() returned $ok")
            setStatus(if (ok) "Classic discovery running" else "Classic discovery failed to start")
        }
    }

    private fun stopAll() {
        ble?.stop()
        gatt?.cancel()
        spp?.cancel()
        try {
            adapter?.cancelDiscovery()
        } catch (_: SecurityException) {
        }
        setStatus("Idle")
    }

    private fun loadBonded(a: BluetoothAdapter) {
        val bonded: Set<BluetoothDevice> = (try { a.bondedDevices } catch (e: SecurityException) { null }) ?: emptySet()
        ObservationLog.add(Kind.CONFIRMED, "bonded", "Adapter reports ${bonded.size} bonded device(s)")
        bonded.forEach { Recorder.device(it, "bonded") }
    }

    private fun setBaseline() {
        val b = DeviceRegistry.addresses()
        DeviceRegistry.baseline = b
        ObservationLog.add(Kind.CONFIRMED, "baseline", "Baseline stored with ${b.size} address(es)")
        ObservationLog.add(
            Kind.ASSUMPTION, "baseline",
            "Addresses first seen after the baseline are marked NEW. BLE addresses can rotate, so NEW does not prove identity. " +
                "Procedure: scan with the transmitter OFF, tap Set baseline, put it in pairing mode, scan again."
        )
        scheduleRefresh()
    }

    // ---------- actions on the selected device ----------

    private fun selectedDevice(): BluetoothDevice? {
        val addr = selected
        if (addr == null) {
            ObservationLog.add(Kind.INFO, "app", "Select a device in the list first.")
            return null
        }
        return DeviceRegistry.devices[addr] ?: adapter?.getRemoteDevice(addr)
    }

    private fun pairSelected() {
        if (ensureReady() == null) return
        val d = selectedDevice() ?: return
        AlertDialog.Builder(this)
            .setTitle("Request system pairing?")
            .setMessage(
                "Android will show its own pairing dialog for ${d.address}. Pairing is a standard link-layer step, not a configuration command, " +
                    "but it stores a bond on both the phone and the device."
            )
            .setPositiveButton("Pair") { _, _ ->
                val ok = d.createBond()
                ObservationLog.add(Kind.CONFIRMED, "bond", "createBond() for ${d.address} returned $ok")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun sdpSelected() {
        if (ensureReady() == null) return
        val d = selectedDevice() ?: return
        SdpProbe.start(d)
    }

    private fun sppSelected() {
        if (ensureReady() == null) return
        val d = selectedDevice() ?: return
        if (spp != null) {
            ObservationLog.add(Kind.INFO, "spp", "An SPP connection test is already running.")
            return
        }
        stopAll()
        val probe = SppProbe(d) { capture ->
            spp = null
            ui.post {
                setStatus("Idle (SPP capture finished)")
                if (capture != null && capture.bytes.isNotEmpty()) {
                    pendingSppCapture = capture
                    sppZipExport.launch("micprobe_spp_${stamp()}.zip")
                }
            }
        }
        spp = probe
        setStatus("Connecting via RFCOMM/SPP (receive-only, 30 s / 1 MB)")
        probe.start()
    }

    private fun gattSelected() {
        if (ensureReady() == null) return
        val d = selectedDevice() ?: return
        if (gatt != null) {
            ObservationLog.add(Kind.INFO, "gatt", "A GATT session is already running.")
            return
        }
        if (!DeviceRegistry.hasBle(d.address)) {
            ObservationLog.add(
                Kind.ASSUMPTION, "gatt",
                "No BLE advertisement was observed from ${d.address}. A BR/EDR-only device will not answer; failure here is expected and is not evidence either way."
            )
        }
        stopAll()
        val p = GattProbe(applicationContext, d) { gatt = null; setStatus("Idle (GATT finished)") }
        gatt = p
        setStatus("GATT enumeration running")
        p.start()
    }

    // ---------- export ----------

    private fun stamp(): String =
        java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())

    private fun writeExport(uri: Uri?, content: String) {
        if (uri == null) return
        try {
            contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
            ObservationLog.add(Kind.INFO, "export", "Wrote ${content.length} chars to $uri")
        } catch (e: Exception) {
            ObservationLog.add(Kind.INFO, "export", "Export failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun writeSppZip(uri: Uri, capture: SppCapture) {
        try {
            val metadata = buildString {
                appendLine("MicProbe read-only SPP capture")
                appendLine("Device: ${selected ?: "unknown"}")
                appendLine("Captured bytes: ${capture.bytes.size}")
                appendLine("Elapsed ms: ${capture.elapsedMs}")
                appendLine("Reached 1,000,000-byte cap: ${capture.reachedLimit}")
                appendLine("No application data was transmitted to the device.")
            }
            contentResolver.openOutputStream(uri)?.use { raw ->
                ZipOutputStream(raw).use { zip ->
                    zip.putNextEntry(ZipEntry("capture.bin"))
                    zip.write(capture.bytes)
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("chunks.csv"))
                    zip.write(capture.chunksCsv.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("metadata.txt"))
                    zip.write(metadata.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
            }
            ObservationLog.add(Kind.INFO, "export", "Saved SPP capture ZIP: ${capture.bytes.size} raw bytes, ${capture.elapsedMs} ms.")
        } catch (e: Exception) {
            ObservationLog.add(Kind.INFO, "export", "SPP capture export failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    // ---------- UI ----------

    private fun setStatus(s: String) {
        ui.post { tvStatus.text = s }
    }

    private fun scheduleRefresh() {
        if (refreshQueued) return
        refreshQueued = true
        ui.postDelayed({
            refreshQueued = false
            render()
        }, 250)
    }

    private fun render() {
        val rows = DeviceRegistry.rows()
        rowAddresses = rows.map { it.first }
        listAdapter.clear()
        listAdapter.addAll(rows.map { it.second })
        tvDetail.text = DeviceRegistry.describe(selected)

        val sb = StringBuilder()
        ObservationLog.snapshot().takeLast(300).forEach {
            sb.append(ObservationLog.clock(it.epochMs)).append(" [").append(it.kind).append("] ")
                .append(it.source).append(": ").append(it.message).append('\\n')
        }
        tvLog.text = sb
        logScroll.post { logScroll.fullScroll(android.view.View.FOCUS_DOWN) }
    }
}

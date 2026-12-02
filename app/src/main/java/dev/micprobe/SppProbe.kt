package dev.micprobe

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Read-only RFCOMM/SPP probe. Connects and reads incoming bytes for at most
 * 30 seconds / 4096 bytes. It never writes application data to the device.
 */
class SppProbe(
    private val device: BluetoothDevice,
    private val onFinished: () -> Unit
) {
    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val LISTEN_MS = 30_000L
        private const val MAX_BYTES = 4096
    }

    private val cancelled = AtomicBoolean(false)
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var worker: Thread? = null

    @SuppressLint("MissingPermission")
    fun start() {
        if (worker != null) return
        ObservationLog.add(Kind.INFO, "spp", "Opening RFCOMM/SPP socket to ${device.address}; receive-only test for up to 30 s. No application bytes will be sent.")
        worker = Thread({
            var local: BluetoothSocket? = null
            try {
                local = device.createRfcommSocketToServiceRecord(SPP_UUID)
                socket = local
                if (cancelled.get()) throw InterruptedException("cancelled before connect")
                local.connect()
                if (cancelled.get()) throw InterruptedException("cancelled after connect")

                ObservationLog.add(Kind.CONFIRMED, "spp", "RFCOMM/SPP connection established. Listening for incoming bytes only; transmit path is unused.")

                val timer = Thread({
                    try {
                        Thread.sleep(LISTEN_MS)
                        if (!cancelled.get()) {
                            ObservationLog.add(Kind.INFO, "spp", "30-second receive window ended; closing socket.")
                            try { local.close() } catch (_: Exception) {}
                        }
                    } catch (_: InterruptedException) {}
                }, "MicProbe-SPP-timeout").also { it.isDaemon = true; it.start() }

                var total = 0
                val buffer = ByteArray(256)
                try {
                    val input = local.inputStream
                    while (!cancelled.get() && total < MAX_BYTES) {
                        val count = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES - total))
                        if (count < 0) {
                            ObservationLog.add(Kind.INFO, "spp", "Remote side closed the receive stream.")
                            break
                        }
                        if (count == 0) continue
                        total += count
                        val chunk = buffer.copyOfRange(0, count)
                        val hex = chunk.joinToString(" ") { "%02X".format(it) }
                        val ascii = chunk.map {
                            val v = it.toInt() and 0xFF
                            if (v in 32..126) v.toChar() else '.'
                        }.joinToString("")
                        ObservationLog.add(Kind.CONFIRMED, "spp", "Received $count byte(s) (total $total/$MAX_BYTES): HEX [$hex] ASCII [$ascii]")
                    }
                } finally {
                    timer.interrupt()
                }

                if (total == 0 && !cancelled.get()) {
                    ObservationLog.add(Kind.LIMITATION, "spp", "No incoming bytes observed during the receive window. This does not prove the SPP service cannot accept commands; it may be silent until queried.")
                } else if (total >= MAX_BYTES) {
                    ObservationLog.add(Kind.INFO, "spp", "Read limit reached ($MAX_BYTES bytes); stopping to keep the probe bounded.")
                }
            } catch (e: Exception) {
                val detail = if (e.message.isNullOrBlank()) e.javaClass.simpleName else "${e.javaClass.simpleName}: ${e.message}"
                val kind = if (cancelled.get()) Kind.INFO else Kind.LIMITATION
                ObservationLog.add(kind, "spp", "SPP receive test ended: $detail")
            } finally {
                try { local?.close() } catch (_: Exception) {}
                socket = null
                worker = null
                onFinished()
            }
        }, "MicProbe-SPP").also { it.isDaemon = true; it.start() }
    }

    fun cancel() {
        cancelled.set(true)
        try { socket?.close() } catch (_: Exception) {}
        try { worker?.interrupt() } catch (_: Exception) {}
    }
}

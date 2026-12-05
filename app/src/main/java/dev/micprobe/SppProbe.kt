package dev.micprobe

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

data class SppCapture(
    val bytes: ByteArray,
    val chunksCsv: String,
    val elapsedMs: Long,
    val reachedLimit: Boolean
)

/**
 * Read-only RFCOMM/SPP probe. Receives for at most 30 seconds or 1,000,000 bytes.
 * It never writes application data to the transmitter.
 */
class SppProbe(
    private val device: BluetoothDevice,
    private val onFinished: (SppCapture?) -> Unit
) {
    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val LISTEN_MS = 30_000L
        private const val MAX_BYTES = 1_000_000
    }

    private val cancelled = AtomicBoolean(false)
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var worker: Thread? = null

    @SuppressLint("MissingPermission")
    fun start() {
        if (worker != null) return
        ObservationLog.add(Kind.INFO, "spp", "Opening RFCOMM/SPP socket to ${device.address}; receive-only capture for up to 30 s / 1,000,000 bytes. No application bytes will be sent.")
        worker = Thread({
            var local: BluetoothSocket? = null
            var capture: SppCapture? = null
            try {
                local = device.createRfcommSocketToServiceRecord(SPP_UUID)
                socket = local
                if (cancelled.get()) throw InterruptedException("cancelled before connect")
                local.connect()
                if (cancelled.get()) throw InterruptedException("cancelled after connect")

                ObservationLog.add(Kind.CONFIRMED, "spp", "RFCOMM/SPP connection established. Listening for incoming bytes only; transmit path is unused.")

                val started = SystemClock.elapsedRealtime()
                val output = ByteArrayOutputStream(256 * 1024)
                val csv = StringBuilder("chunk,elapsed_ms,bytes,total_bytes\n")
                val buffer = ByteArray(4096)
                var chunks = 0
                var reachedLimit = false
                val timer = Thread({
                    try {
                        Thread.sleep(LISTEN_MS)
                        if (!cancelled.get()) {
                            ObservationLog.add(Kind.INFO, "spp", "30-second receive window ended; closing socket.")
                            try { local.close() } catch (_: Exception) {}
                        }
                    } catch (_: InterruptedException) {}
                }, "MicProbe-SPP-timeout").also { it.isDaemon = true; it.start() }

                try {
                    val input = local.inputStream
                    while (!cancelled.get()) {
                        val remaining = MAX_BYTES - output.size()
                        if (remaining <= 0) {
                            reachedLimit = true
                            break
                        }
                        val count = input.read(buffer, 0, minOf(buffer.size, remaining))
                        if (count < 0) break
                        if (count == 0) continue
                        output.write(buffer, 0, count)
                        chunks++
                        val elapsed = SystemClock.elapsedRealtime() - started
                        csv.append(chunks).append(',').append(elapsed).append(',').append(count).append(',').append(output.size()).append('\n')
                        if (chunks == 1 || chunks % 100 == 0) {
                            ObservationLog.add(Kind.CONFIRMED, "spp", "Capture progress: ${output.size()} bytes in $chunks chunks; ${elapsed} ms elapsed.")
                        }
                    }
                } catch (e: Exception) {
                    if (!cancelled.get()) {
                        ObservationLog.add(Kind.INFO, "spp", "Receive stream ended: ${e.javaClass.simpleName}: ${e.message ?: "no detail"}. Keeping captured bytes.")
                    }
                } finally {
                    timer.interrupt()
                }

                val elapsed = SystemClock.elapsedRealtime() - started
                capture = SppCapture(output.toByteArray(), csv.toString(), elapsed, reachedLimit)
                ObservationLog.add(Kind.CONFIRMED, "spp", "Capture finished: ${capture.bytes.size} bytes, $chunks chunks, ${elapsed} ms. Raw data is preserved for export.")
                if (reachedLimit) {
                    ObservationLog.add(Kind.LIMITATION, "spp", "The 1,000,000-byte safety cap was reached before the 30-second window ended.")
                }
            } catch (e: Exception) {
                val detail = if (e.message.isNullOrBlank()) e.javaClass.simpleName else "${e.javaClass.simpleName}: ${e.message}"
                val kind = if (cancelled.get()) Kind.INFO else Kind.LIMITATION
                ObservationLog.add(kind, "spp", "SPP receive test ended: $detail")
            } finally {
                try { local?.close() } catch (_: Exception) {}
                socket = null
                worker = null
                onFinished(capture)
            }
        }, "MicProbe-SPP").also { it.isDaemon = true; it.start() }
    }

    fun cancel() {
        cancelled.set(true)
        try { socket?.close() } catch (_: Exception) {}
        try { worker?.interrupt() } catch (_: Exception) {}
    }
}

package dev.micprobe

import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCharacteristic
import java.util.UUID

/** Pure decoding helpers. Names come from a small built-in table of Bluetooth SIG assigned numbers. */
object Decoders {

    fun hex(b: ByteArray?): String? = b?.joinToString("") { "%02X".format(it.toInt() and 0xFF) }

    private val sigNames = mapOf(
        // Classic service classes
        0x1101 to "Serial Port",
        0x1105 to "OBEX Object Push",
        0x1106 to "OBEX File Transfer",
        0x1108 to "Headset",
        0x110A to "Audio Source",
        0x110B to "Audio Sink",
        0x110C to "A/V Remote Control Target",
        0x110D to "Advanced Audio Distribution",
        0x110E to "A/V Remote Control",
        0x110F to "A/V Remote Control Controller",
        0x1112 to "Headset Audio Gateway",
        0x1115 to "PANU",
        0x1116 to "NAP",
        0x111E to "Handsfree",
        0x111F to "Handsfree Audio Gateway",
        0x1124 to "Human Interface Device",
        0x112F to "Phonebook Access Server",
        0x1132 to "Message Access Server",
        0x1200 to "PnP Information",
        0x1203 to "Generic Audio",
        // GATT services
        0x1800 to "Generic Access",
        0x1801 to "Generic Attribute",
        0x180A to "Device Information",
        0x180F to "Battery",
        0x1812 to "HID over GATT",
        // GATT characteristics / descriptors
        0x2902 to "Client Characteristic Configuration",
        0x2A00 to "Device Name",
        0x2A01 to "Appearance",
        0x2A19 to "Battery Level",
        0x2A24 to "Model Number String",
        0x2A25 to "Serial Number String",
        0x2A26 to "Firmware Revision String",
        0x2A27 to "Hardware Revision String",
        0x2A28 to "Software Revision String",
        0x2A29 to "Manufacturer Name String",
        0x2A50 to "PnP ID"
    )

    fun uuidLabel(u: UUID): String {
        val s = u.toString().lowercase()
        if (s.startsWith("0000") && s.endsWith("-0000-1000-8000-00805f9b34fb")) {
            val short = s.substring(4, 8).toInt(16)
            val h = "0x" + "%04X".format(short)
            val n = sigNames[short]
            return if (n != null) "$s ($h, SIG-assigned: $n)"
            else "$s ($h, SIG base UUID; name not in built-in table)"
        }
        return "$s (128-bit, outside SIG base range; vendor-defined or unknown, meaning NOT decoded)"
    }

    fun majorClassName(m: Int): String = when (m) {
        BluetoothClass.Device.Major.MISC -> "MISC"
        BluetoothClass.Device.Major.COMPUTER -> "COMPUTER"
        BluetoothClass.Device.Major.PHONE -> "PHONE"
        BluetoothClass.Device.Major.NETWORKING -> "NETWORKING"
        BluetoothClass.Device.Major.AUDIO_VIDEO -> "AUDIO_VIDEO"
        BluetoothClass.Device.Major.PERIPHERAL -> "PERIPHERAL"
        BluetoothClass.Device.Major.IMAGING -> "IMAGING"
        BluetoothClass.Device.Major.WEARABLE -> "WEARABLE"
        BluetoothClass.Device.Major.TOY -> "TOY"
        BluetoothClass.Device.Major.HEALTH -> "HEALTH"
        BluetoothClass.Device.Major.UNCATEGORIZED -> "UNCATEGORIZED"
        else -> "UNKNOWN(0x" + "%04X".format(m) + ")"
    }

    fun serviceNames(c: BluetoothClass): List<String> {
        val all = listOf(
            "LIMITED_DISCOVERABILITY" to BluetoothClass.Service.LIMITED_DISCOVERABILITY,
            "POSITIONING" to BluetoothClass.Service.POSITIONING,
            "NETWORKING" to BluetoothClass.Service.NETWORKING,
            "RENDER" to BluetoothClass.Service.RENDER,
            "CAPTURE" to BluetoothClass.Service.CAPTURE,
            "OBJECT_TRANSFER" to BluetoothClass.Service.OBJECT_TRANSFER,
            "AUDIO" to BluetoothClass.Service.AUDIO,
            "TELEPHONY" to BluetoothClass.Service.TELEPHONY,
            "INFORMATION" to BluetoothClass.Service.INFORMATION
        )
        return all.filter { c.hasService(it.second) }.map { it.first }
    }

    fun bondName(s: Int): String = when (s) {
        BluetoothDevice.BOND_NONE -> "BOND_NONE"
        BluetoothDevice.BOND_BONDING -> "BOND_BONDING"
        BluetoothDevice.BOND_BONDED -> "BOND_BONDED"
        else -> "UNKNOWN($s)"
    }

    fun deviceTypeName(t: Int): String = when (t) {
        BluetoothDevice.DEVICE_TYPE_CLASSIC -> "CLASSIC"
        BluetoothDevice.DEVICE_TYPE_LE -> "LE"
        BluetoothDevice.DEVICE_TYPE_DUAL -> "DUAL"
        BluetoothDevice.DEVICE_TYPE_UNKNOWN -> "UNKNOWN"
        else -> "UNKNOWN($t)"
    }

    fun gattProps(p: Int): String {
        val flags = listOf(
            "BROADCAST" to BluetoothGattCharacteristic.PROPERTY_BROADCAST,
            "READ" to BluetoothGattCharacteristic.PROPERTY_READ,
            "WRITE_NO_RESPONSE" to BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            "WRITE" to BluetoothGattCharacteristic.PROPERTY_WRITE,
            "NOTIFY" to BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            "INDICATE" to BluetoothGattCharacteristic.PROPERTY_INDICATE,
            "SIGNED_WRITE" to BluetoothGattCharacteristic.PROPERTY_SIGNED_WRITE,
            "EXTENDED_PROPS" to BluetoothGattCharacteristic.PROPERTY_EXTENDED_PROPS
        )
        val on = flags.filter { (p and it.second) != 0 }.map { it.first }
        return if (on.isEmpty()) "none" else on.joinToString("|")
    }
}

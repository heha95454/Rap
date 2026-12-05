# MicProbe (read-only Bluetooth investigator)

Kotlin / Android Studio, minSdk 31 (Android 12+), compileSdk 34.
Status: written but NOT compiled or run by the author of this file. Expect to fix small build issues.

## Build
1. Android Studio (Koala or newer) > Open > this folder.
2. Accept the Gradle 8.7 / AGP 8.5.2 sync prompts (no wrapper jar is bundled; Studio supplies Gradle).
3. Run on a physical phone (emulators have no Bluetooth radio).

## What it does
- Scan: BLE advertisement scan (10 s) then classic discovery (~12 s), run one after the other because they compete for the radio. Bonded devices are listed too.
- Does not filter by name. Use "Set baseline" with the transmitter OFF, then put it in pairing mode and scan again: addresses not in the baseline are tagged NEW.
- Per device: address, names (with the source of each), bond state, stack device type, Class of Device, BLE advertisement fields, RSSI.
- SDP UUIDs: BluetoothDevice.uuids (cache) plus fetchUuidsWithSdp(); result via ACTION_UUID.
- GATT list: connect (LE), discover services, log services/characteristics/descriptors, disconnect. No reads, writes or subscriptions.
- Pair: optional, system dialog, standard bonding. Not a configuration command, but it does store a bond on both sides.
- Export: JSON or TXT via the system file picker. Every line is tagged CONFIRMED / ASSUMPTION / LIMITATION / INFO.

## What it never does
No RFCOMM or L2CAP sockets, no GATT writes or reads, no HID/DUML or vendor packets, no firmware operations.

## Android limitations (important)
1. SDP: public APIs expose only service-class UUIDs. RFCOMM channel numbers, L2CAP PSMs and attributes are not available. For full SDP records use BlueZ (`sdptool browse`, `bluetoothctl`) or a Windows SDP browser.
2. No packet visibility. To see what another app (e.g. DJI Mimo) sends, enable "Bluetooth HCI snoop log" in Developer options and open the log in Wireshark. This app cannot do that.
3. BLE scan uses neverForLocation, so Android may filter some advertisement types.
4. BLE addresses can be random and rotate; a classic address and a BLE address for the same product may differ. Correlating them is an assumption.
5. Classic discovery only returns devices that are currently discoverable (pairing mode). Bonded devices appear from the bond list even when off.
6. device.uuids can be stale (stack cache). Names and class come from the stack cache too.
7. Some stacks report LE-only devices in classic discovery, so "seen in classic discovery" is not proof of BR/EDR support.
8. fetchUuidsWithSdp() may open a temporary ACL link to the device to run an SDP query. This is a standard read-only query.
9. A GATT failure (often status 133) against a BR/EDR-only device is expected and proves nothing.
10. Android 12+ needs BLUETOOTH_CONNECT for names, class, bond list and SDP; the app requests both permissions at runtime.


## Build APK in GitHub Actions (no Android Studio required)

This repository includes `.github/workflows/build-apk.yml`.

1. Create a GitHub repository and upload/push the contents of this `MicProbe` folder to its `main` branch.
2. On GitHub, open the repository's **Actions** tab.
3. Select **Build MicProbe APK** and click **Run workflow** (or wait for the first push build).
4. When the run finishes successfully, open the run and download the **MicProbe-debug-apk** artifact.
5. Extract the downloaded artifact ZIP. It contains `app-debug.apk`.
6. Transfer the APK to your Android phone and install it. Android may ask you to allow installation from that source.

The workflow installs JDK 17, Android SDK Platform 34 / Build Tools 34.0.0, and Gradle 8.7 on GitHub's runner, then runs `:app:assembleDebug`.

**Important:** this workflow has been added but has not been executed in this environment. The APK is not included here, and a successful build is not yet verified. The resulting APK is a debug build, not a Play Store release. Review the source before publishing it.


## SPP raw capture (1.2)\n\nThe SPP action receives incoming bytes for up to 30 seconds or 1,000,000 bytes, whichever comes first. It remains receive-only and does not send application data or configuration commands. After capture, Android's document picker saves a ZIP containing:\n\n- `capture.bin` — raw received bytes, unchanged\n- `chunks.csv` — chunk number, elapsed milliseconds, bytes in the chunk, cumulative bytes\n- `metadata.txt` — device address, capture size, duration, and whether the cap was reached\n\nThe 1 MB cap is intended to cover roughly 30 seconds at the previously observed ~27 KB/s rate. The capture alone does not identify the protocol or prove the stream is audio.\n
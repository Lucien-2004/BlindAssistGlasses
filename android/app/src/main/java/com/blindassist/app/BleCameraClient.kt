package com.blindassist.app

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.ParcelUuid
import java.util.UUID

@SuppressLint("MissingPermission") // Activity requests permissions before starting and handles revocation.
class BleCameraClient(private val context: Context, private val status: (String) -> Unit,
                      private val found: (BluetoothDevice) -> Unit,
                      private val frame: (FrameAssembler.Frame) -> Unit) {
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val handler = Handler(Looper.getMainLooper())
    private val assembler = FrameAssembler()
    @Volatile private var gatt: BluetoothGatt? = null
    private var scanner: BluetoothLeScanner? = null
    @Volatile private var scanning = false
    private val seen = mutableSetOf<String>()
    private val stopScan = Runnable { stopScan(); status("掃描結束，請選擇裝置或重新掃描") }
    private val connectTimeout = Runnable { disconnect(); status("連線逾時，請重試") }

    private val scan = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (scanning && synchronized(seen) { seen.add(result.device.address) }) found(result.device)
        }
        override fun onScanFailed(errorCode: Int) { stopScan(); status("BLE 掃描失敗：$errorCode") }
    }

    fun startScan() {
        disconnect()
        if (adapter?.isEnabled != true) { status("請先開啟手機藍牙；Android 11 以下也需開啟定位"); return }
        scanner = adapter?.bluetoothLeScanner
        synchronized(seen) { seen.clear() }
        scanning = true
        scanner?.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scan)
        status("掃描 BlindAssist 相機（15 秒）…")
        handler.postDelayed(stopScan, 15000)
    }

    fun stopScan() {
        handler.removeCallbacks(stopScan)
        if (scanning) scanner?.stopScan(scan)
        scanning = false
    }

    fun connect(device: BluetoothDevice) {
        disconnect()
        status("正在連線…")
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        handler.postDelayed(connectTimeout, 20000)
    }

    fun disconnect() {
        stopScan()
        handler.removeCallbacks(connectTimeout)
        val previous = gatt
        gatt = null
        previous?.disconnect()
        previous?.close()
        assembler.reset()
    }

    fun hasConnection(): Boolean = gatt != null

    private fun fail(connection: BluetoothGatt, message: String) {
        handler.post {
            if (connection === gatt) { disconnect(); status(message) }
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(connection: BluetoothGatt, code: Int, newState: Int) {
            if (connection !== gatt) return
            if (code != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                fail(connection, "連線已中斷（$code）"); return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connection.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                if (!connection.requestMtu(247) && !connection.discoverServices()) fail(connection, "無法探索 BLE 服務")
            }
        }
        override fun onMtuChanged(connection: BluetoothGatt, mtu: Int, code: Int) {
            if (connection === gatt && !connection.discoverServices()) fail(connection, "無法探索 BLE 服務")
        }
        override fun onServicesDiscovered(connection: BluetoothGatt, code: Int) {
            if (connection !== gatt) return
            val characteristic = connection.getService(SERVICE)?.getCharacteristic(IMAGE)
            val descriptor = characteristic?.getDescriptor(CCCD)
            if (code != BluetoothGatt.GATT_SUCCESS || characteristic == null || descriptor == null ||
                !connection.setCharacteristicNotification(characteristic, true)) {
                fail(connection, "找不到相機通知服務，請燒錄配套韌體"); return
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                if (connection.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) != BluetoothStatusCodes.SUCCESS)
                    fail(connection, "無法訂閱影像")
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                if (!connection.writeDescriptor(descriptor)) fail(connection, "無法訂閱影像")
            }
        }
        override fun onDescriptorWrite(connection: BluetoothGatt, descriptor: BluetoothGattDescriptor, code: Int) {
            if (connection !== gatt) return
            if (code != BluetoothGatt.GATT_SUCCESS) { fail(connection, "訂閱失敗：$code"); return }
            handler.removeCallbacks(connectTimeout)
            status("已連線，等待 JPEG 影像…")
        }
        override fun onCharacteristicChanged(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            receive(connection, characteristic, value)
        }
        @Deprecated("Android 12 and earlier notification callback")
        override fun onCharacteristicChanged(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            receive(connection, characteristic, characteristic.value ?: return)
        }
    }

    private fun receive(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        if (connection !== gatt || characteristic.uuid != IMAGE) return
        assembler.accept(value, SystemClock.elapsedRealtime())?.let(frame)
    }

    companion object {
        val SERVICE: UUID = UUID.fromString("d79a5000-8a2c-4b89-a452-79cc982acf15")
        val IMAGE: UUID = UUID.fromString("d79a5001-8a2c-4b89-a452-79cc982acf15")
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}

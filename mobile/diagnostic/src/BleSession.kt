package local.wearable.tracker.diagnostic

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.UUID

internal data class Candidate(
    val device: BluetoothDevice,
    val name: String,
    val family: String?,
    val rssi: Int?,
    val source: DeviceSource,
    val known: Boolean,
    val advertisesHeartRate: Boolean = false,
)

internal data class ReadingState(
    val message: String = "Подключите свой браслет",
    val scanning: Boolean = false,
    val candidates: List<Candidate> = emptyList(),
    val connected: Boolean = false,
    val busy: Boolean = false,
    val ready: Boolean = false,
    val heartRate: HeartRate? = null,
    val lastHeartRateTime: Long? = null,
    val battery: Int? = null,
    val capabilities: String? = null,
    val deviceName: String? = null,
    val hasPulseService: Boolean = false,
    val error: Boolean = false,
)

@SuppressLint("MissingPermission")
internal class BleSession(context: Context, private val changed: (ReadingState) -> Unit) {
    private val app = context.applicationContext
    private val manager = app.getSystemService(BluetoothManager::class.java)
    private val bluetooth = manager?.adapter
    private val preferences = app.getSharedPreferences("strap", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private var scan: ScanCallback? = null
    private var link: BluetoothGatt? = null
    private var state = ReadingState()
    private val devices = linkedMapOf<String, Candidate>()
    private val pending = ArrayDeque<Operation>()
    private var active: Operation? = null
    private var selected: Candidate? = null
    private val scanTimeout = Runnable { stopSearch() }
    private val connectionTimeout = Runnable {
        disconnect("Устройство не ответило. Поднесите браслет к телефону и попробуйте снова.", error = true)
    }
    private val operationTimeout = Runnable {
        val timedOut = active
        active = null
        pending.clear()
        if (timedOut?.id == HEART_RATE) update(state.copy(message = "Браслет не ответил на подписку на пульс.", error = true))
    }

    private data class Operation(val id: UUID, val descriptor: Boolean, val start: () -> Boolean)

    private fun update(value: ReadingState) { state = value; changed(value) }

    fun hasSavedDevice(): Boolean = savedAddress() != null

    fun connectSaved(): Boolean {
        if (link != null || state.scanning) return false
        val address = savedAddress() ?: return false
        val device = runCatching { bluetooth?.getRemoteDevice(address) }.getOrNull() ?: return false
        if (runCatching { bluetooth?.isEnabled }.getOrNull() != true) return false
        connect(Candidate(device, preferences.getString("name", "WHOOP") ?: "WHOOP",
            preferences.getString("family", null), null, DeviceSource.SAVED, known = true))
        return true
    }

    fun forget() {
        preferences.edit().clear().apply()
        devices.clear()
        disconnect("Браслет отвязан от «Ритма»")
    }

    fun search() {
        disconnect("Ищем браслет…")
        devices.clear()
        val adapter = bluetooth
        if (adapter == null) {
            update(ReadingState("На этом телефоне Bluetooth LE недоступен.", error = true))
            return
        }
        try {
            if (!adapter.isEnabled) {
                update(ReadingState("Bluetooth выключен.", error = true))
                return
            }
            val connected = manager?.getConnectedDevices(BluetoothProfile.GATT).orEmpty()
            for (device in connected) addSystemDevice(device, DeviceSource.CONNECTED)
            for (device in adapter.bondedDevices) {
                if (device.type == BluetoothDevice.DEVICE_TYPE_CLASSIC) continue
                addSystemDevice(device, DeviceSource.BONDED)
            }
            val saved = savedAddress()
            if (saved != null && saved !in devices) addSystemDevice(adapter.getRemoteDevice(saved), DeviceSource.SAVED)
            val scanner = adapter.bluetoothLeScanner
            if (scanner == null) {
                update(ReadingState("Поиск рядом недоступен. Проверьте Bluetooth.", candidates = rankedDevices(), error = true))
                return
            }
            val callback = object : ScanCallback() {
                override fun onScanResult(type: Int, result: ScanResult) = main.postResult {
                    if (scan !== this) return@postResult
                    val record = result.scanRecord
                    val advertised = record?.serviceUuids.orEmpty().map { it.uuid } + record?.serviceData.orEmpty().keys.map { it.uuid }
                    val systemName = runCatching { result.device.name }.getOrNull()
                    val family = DeviceIdentity.family(advertised)
                    val prior = devices[result.device.address]
                    val known = family != null || DeviceIdentity.isWhoop(record?.deviceName, systemName) || prior?.known == true
                    val broadcasts = DeviceIdentity.heart in advertised
                    if (!known && !broadcasts) return@postResult
                    val name = listOfNotNull(record?.deviceName, systemName).firstOrNull { DeviceIdentity.isWhoop(it) }
                        ?: prior?.name?.takeIf { prior.known }
                        ?: if (known) "WHOOP" else record?.deviceName ?: systemName ?: "Датчик пульса"
                    devices[result.device.address] = Candidate(result.device, name, family ?: prior?.family, result.rssi,
                        prior?.source ?: DeviceSource.NEARBY, known, broadcasts)
                    val list = rankedDevices()
                    if (list != state.candidates) update(state.copy(candidates = list))
                }

                override fun onScanFailed(error: Int) = main.postResult {
                    if (scan !== this) return@postResult
                    stopScan()
                    update(state.copy(message = "Поиск рядом недоступен ($error).", error = true))
                }
            }
            scan = callback
            update(ReadingState("Проверяем подключённые устройства и ищем рядом…", scanning = true, candidates = rankedDevices()))
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            main.postDelayed(scanTimeout, 12_000)
        } catch (_: SecurityException) {
            stopScan()
            update(ReadingState("Разрешите «Устройства поблизости» в настройках «Ритма».", candidates = rankedDevices(), error = true))
        } catch (_: IllegalStateException) {
            stopScan()
            update(ReadingState("Bluetooth выключен или поиск недоступен.", candidates = rankedDevices(), error = true))
        }
    }

    fun stopSearch() {
        stopScan()
        val results = rankedDevices()
        val message = if (results.any { it.known }) "Выберите свой WHOOP."
            else if (results.isNotEmpty()) "Имя WHOOP не видно. Проверьте уже подключённые устройства ниже."
            else "WHOOP не найден. Поднесите браслет к телефону и проверьте, что его видит приложение WHOOP."
        update(state.copy(message = message, error = results.isEmpty()))
    }

    private fun addSystemDevice(device: BluetoothDevice, source: DeviceSource) {
        val address = device.address
        if (address in devices) return
        val name = runCatching { device.name }.getOrNull()
        val alias = runCatching { device.alias }.getOrNull()
        val saved = address == savedAddress()
        val known = saved || DeviceIdentity.isWhoop(name, alias)
        val label = listOfNotNull(name, alias).firstOrNull { DeviceIdentity.isWhoop(it) }
            ?: if (saved) preferences.getString("name", "WHOOP") ?: "WHOOP"
                else alias ?: name ?: "Устройство • ${address.takeLast(5)}"
        devices[address] = Candidate(device, label, if (saved) preferences.getString("family", null) else null, null, source, known)
    }

    private fun savedAddress(): String? = preferences.getString("address", null)

    private fun rankedDevices(): List<Candidate> = devices.values.sortedWith(
        compareByDescending<Candidate> { it.known }.thenBy { it.source }.thenByDescending { it.rssi ?: Int.MIN_VALUE }.thenBy { it.name }
    )

    private fun stopScan() {
        main.removeCallbacks(scanTimeout)
        val callback = scan ?: return
        scan = null
        runCatching { bluetooth?.bluetoothLeScanner?.stopScan(callback) }
        update(state.copy(scanning = false))
    }

    fun connect(candidate: Candidate) {
        disconnect("Подключение…")
        selected = candidate
        update(ReadingState("Открываем Bluetooth-соединение…", busy = true, deviceName = candidate.name))
        link = runCatching { candidate.device.connectGatt(app, false, callbacks, BluetoothDevice.TRANSPORT_LE) }.getOrNull()
        if (link == null) disconnect("Подключение не началось. Проверьте Bluetooth и разрешения.", error = true)
        else main.postDelayed(connectionTimeout, 20_000)
    }

    fun disconnect(message: String = "Браслет отключён", error: Boolean = false) {
        stopScan()
        main.removeCallbacks(connectionTimeout)
        main.removeCallbacks(operationTimeout)
        pending.clear()
        active = null
        selected = null
        val previous = link
        link = null
        if (previous != null) {
            runCatching { previous.disconnect() }
            runCatching { previous.close() }
        }
        update(ReadingState(message, candidates = rankedDevices(), error = error))
    }

    private fun Handler.postResult(action: () -> Unit) { post(action) }

    private val callbacks = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) = main.postResult {
            if (link !== gatt) return@postResult
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                disconnect("Связь прервалась. Попробуйте подключиться ещё раз ($status).", error = true)
            } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                update(state.copy(message = "Подключено. Читаем службы…", connected = true))
                if (!runCatching { gatt.discoverServices() }.getOrDefault(false)) disconnect("Не удалось прочитать службы Bluetooth.", error = true)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) = main.postResult {
            if (link !== gatt) return@postResult
            main.removeCallbacks(connectionTimeout)
            if (status == BluetoothGatt.GATT_SUCCESS) configure(gatt) else disconnect("Ошибка обнаружения служб ($status).", error = true)
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) = main.postResult {
            if (link !== gatt || active?.descriptor != true || active?.id != descriptor.characteristic.uuid) return@postResult
            main.removeCallbacks(operationTimeout)
            active = null
            if (descriptor.characteristic.uuid == HEART_RATE && status != BluetoothGatt.GATT_SUCCESS) update(state.copy(message = "Браслет отклонил подписку на пульс ($status).", error = true))
            next()
        }

        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            readCompleted(gatt, characteristic.uuid, value.copyOf(), status)
        }

        @Deprecated("Android 12 callback")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < 33) readCompleted(gatt, characteristic.uuid, characteristic.value?.copyOf(), status)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            notification(gatt, characteristic.uuid, value.copyOf())
        }

        @Deprecated("Android 12 callback")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) characteristic.value?.copyOf()?.let { notification(gatt, characteristic.uuid, it) }
        }
    }

    private fun readCompleted(gatt: BluetoothGatt, id: UUID, value: ByteArray?, status: Int) = main.postResult {
        if (link !== gatt || active?.descriptor != false || active?.id != id) return@postResult
        main.removeCallbacks(operationTimeout)
        active = null
        if (id == BATTERY_LEVEL && status == BluetoothGatt.GATT_SUCCESS && value != null) {
            update(state.copy(battery = Measurements.battery(value)))
        }
        next()
    }

    private fun notification(gatt: BluetoothGatt, id: UUID, value: ByteArray) = main.postResult {
        if (link !== gatt) return@postResult
        if (id == BATTERY_LEVEL) {
            Measurements.battery(value)?.let { update(state.copy(battery = it)) }
            return@postResult
        }
        if (id != HEART_RATE) return@postResult
        val reading = Measurements.heartRate(value) ?: return@postResult
        update(state.copy(heartRate = reading, lastHeartRateTime = SystemClock.elapsedRealtime()))
    }

    @Suppress("DEPRECATION")
    private fun configure(gatt: BluetoothGatt) {
        val candidate = selected ?: return
        val services = gatt.services.map { it.uuid }
        val family = DeviceIdentity.family(services) ?: candidate.family
        if (!DeviceIdentity.canRead(services, candidate.known, candidate.advertisesHeartRate)) {
            disconnect("Это устройство не определилось как WHOOP. Выберите другой браслет.", error = true)
            return
        }
        val name = if (family != null && !candidate.known) "WHOOP" else candidate.name
        if (family != null || candidate.known) {
            preferences.edit().putString("address", candidate.device.address).putString("name", name)
                .putString("family", family).apply()
        }
        val hr = gatt.getService(HEART_SERVICE)?.getCharacteristic(HEART_RATE)
        val battery = gatt.getService(BATTERY_SERVICE)?.getCharacteristic(BATTERY_LEVEL)
        val descriptor = hr?.getDescriptor(CCCD)
        val properties = hr?.properties ?: 0
        val indication = properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0
        val notify = properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
        if (hr != null && descriptor != null && (indication || notify)) {
            pending += Operation(HEART_RATE, true) {
                val enable = if (notify) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                gatt.setCharacteristicNotification(hr, true) && if (Build.VERSION.SDK_INT >= 33) {
                    gatt.writeDescriptor(descriptor, enable) == BluetoothStatusCodes.SUCCESS
                } else {
                    descriptor.value = enable
                    gatt.writeDescriptor(descriptor)
                }
            }
        }
        if (battery != null && battery.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) {
            pending += Operation(BATTERY_LEVEL, false) { gatt.readCharacteristic(battery) }
        }
        val powerCccd = battery?.getDescriptor(CCCD)
        if (battery != null && powerCccd != null &&
            (battery.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
            pending += Operation(BATTERY_LEVEL, true) {
                val enable = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                gatt.setCharacteristicNotification(battery, true) && if (Build.VERSION.SDK_INT >= 33) {
                    gatt.writeDescriptor(powerCccd, enable) == BluetoothStatusCodes.SUCCESS
                } else {
                    powerCccd.value = enable
                    gatt.writeDescriptor(powerCccd)
                }
            }
        }
        val supportedPulse = hr != null && descriptor != null && (indication || notify)
        val message = if (supportedPulse) "Ждём первое измерение." else "Трансляция пульса недоступна на этом соединении."
        update(state.copy(message = message, busy = false, ready = true, capabilities = family,
            deviceName = name, hasPulseService = supportedPulse, error = false))
        next()
    }

    private fun next() {
        if (active != null || pending.isEmpty()) return
        val operation = pending.removeFirst()
        active = operation
        if (runCatching(operation.start).getOrDefault(false)) {
            main.postDelayed(operationTimeout, 8_000)
        } else {
            active = null
            if (operation.id == HEART_RATE) update(state.copy(message = "Не удалось подписаться на пульс.", error = true))
            next()
        }
    }

    private companion object {
        fun standard(id: String): UUID = UUID.fromString("0000$id-0000-1000-8000-00805f9b34fb")
        val HEART_SERVICE = DeviceIdentity.heart
        val HEART_RATE = standard("2a37")
        val BATTERY_SERVICE = standard("180f")
        val BATTERY_LEVEL = standard("2a19")
        val CCCD = standard("2902")
    }
}

package top.sunhy.app.bledebugger

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 蓝牙状态监听接口
 */
interface BleCallback {
    fun onConnectionStateChange(status: Int, newState: Int)
    fun onServicesDiscovered(status: Int, services: List<BluetoothGattService>)
    fun onCharacteristicWrite(characteristicUuid: String, status: Int, value: ByteArray)
    fun onCharacteristicChanged(characteristicUuid: String, value: ByteArray)
    fun onDescriptorWrite(characteristicUuid: String, status: Int)
    fun onReconnecting(attempt: Int)
    fun onCharacteristicRead(characteristicUuid: String, status: Int, value: ByteArray)
}

/**
 * 蓝牙连接管理器 (单例模式)
 */
@SuppressLint("MissingPermission")
object BleManager {
    private const val TAG = "BleManager"
    
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothGatt: BluetoothGatt? = null
    
    var connectionState = BluetoothProfile.STATE_DISCONNECTED
        private set
        
    var connectedDevice: BluetoothDevice? = null
        private set

    private var callback: BleCallback? = null
    
    // 重连参数
    var isAutoReconnect = false
    private var isUserDisconnect = false
    private var reconnectAttempt = 0
    private const val RECONNECT_DELAY_MS = 3000L
    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentDeviceAddress: String? = null
    private var contextRef: Context? = null
    
    // 开辟由 BleManager 独立管理的后台协程范围，避免 GlobalScope 滥用
    private val bleScope = CoroutineScope(Dispatchers.IO)

    // 连接优先权物理参数降级尝试三态机：0-未尝试, 1-高优先级尝试中, 2-不兼容高频已降级为兼容均衡模式
    var connectionPriorityAttemptState = 0
        private set

    /**
     * 初始化蓝牙适配器
     */
    fun init(context: Context) {
        contextRef = context.applicationContext
        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = bluetoothManager.adapter
    }

    /**
     * 注册回调
     */
    fun registerCallback(bleCallback: BleCallback) {
        callback = bleCallback
    }

    /**
     * 注销回调
     */
    fun unregisterCallback() {
        callback = null
    }

    /**
     * 连接蓝牙设备
     */
    fun connect(context: Context, address: String): Boolean {
        val adapter = bluetoothAdapter ?: return false
        if (!adapter.isEnabled) return false

        isUserDisconnect = false
        currentDeviceAddress = address

        // 重置连接参数尝试三态机状态为 0
        connectionPriorityAttemptState = 0

        // 如果已有连接，先彻底关闭
        closeGatt()

        val device = adapter.getRemoteDevice(address) ?: return false
        connectionState = BluetoothProfile.STATE_CONNECTING
        connectedDevice = device
        
        Log.d(TAG, "开始连接设备: ${device.name ?: "未知"} [$address]")
        
        // 发起 GATT 连接
        bluetoothGatt = device.connectGatt(context.applicationContext, false, gattCallback)
        return true
    }

    /**
     * 主动断开连接
     */
    fun disconnect() {
        isUserDisconnect = true
        isAutoReconnect = false
        reconnectAttempt = 0
        mainHandler.removeCallbacksAndMessages(null)
        
        bluetoothGatt?.let {
            Log.d(TAG, "用户主动断开连接")
            it.disconnect()
        }
    }

    /**
     * 关闭并释放 GATT 资源
     */
    fun closeGatt() {
        bluetoothGatt?.let {
            it.disconnect()
            it.close()
        }
        bluetoothGatt = null
        connectionState = BluetoothProfile.STATE_DISCONNECTED
        connectedDevice = null

        // 彻底断开或销毁连接时，务必关闭前台服务以安全释放 CPU WakeLock，防止设备无谓耗电！
        contextRef?.let { ctx ->
            val serviceIntent = Intent(ctx, BleForegroundService::class.java).apply {
                action = BleForegroundService.ACTION_STOP
            }
            try {
                ctx.startService(serviceIntent)
            } catch (e: Exception) {}
        }
    }

    /**
     * 写入字节数组数据
     */
    fun writeData(characteristic: BluetoothGattCharacteristic, data: ByteArray): Boolean {
        val gatt = bluetoothGatt ?: return false
        characteristic.value = data
        
        // 区分写入类型
        val writeType = if ((characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        characteristic.writeType = writeType
        
        return gatt.writeCharacteristic(characteristic)
    }

    /**
     * 主动读取特征值数据
     */
    fun readCharacteristic(characteristic: BluetoothGattCharacteristic): Boolean {
        val gatt = bluetoothGatt ?: return false
        return gatt.readCharacteristic(characteristic)
    }

    /**
     * 设置特征通知 (Notify / Indicate)
     */
    fun setCharacteristicNotification(characteristic: BluetoothGattCharacteristic, enable: Boolean): Boolean {
        val gatt = bluetoothGatt ?: return false
        if (!gatt.setCharacteristicNotification(characteristic, enable)) return false

        // 配置特征描述符以启用通知
        val clientConfigUuid = java.util.UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        val descriptor = characteristic.getDescriptor(clientConfigUuid) ?: return false
        
        val properties = characteristic.properties
        descriptor.value = if (enable) {
            if ((properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
                android.bluetooth.BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            } else if ((properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
                android.bluetooth.BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            } else {
                android.bluetooth.BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            }
        } else {
            android.bluetooth.BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
        }
        
        return gatt.writeDescriptor(descriptor)
    }

    /**
     * 请求更大的 MTU (最高 512)
     */
    fun requestMtu(mtu: Int): Boolean {
        return bluetoothGatt?.requestMtu(mtu) ?: false
    }

    /**
     * 清理 Android 系统的蓝牙缓存 (反射调用隐藏的 BluetoothGatt.refresh 方法)
     * 解决某些智能硬件（如小牛电动车、车载蓝牙、智能模块等）更换状态或重连后，服务树只显示部分/空缓存的底层 Bug！
     */
    fun refreshDeviceCache(): Boolean {
        val gatt = bluetoothGatt ?: return false
        return try {
            val refreshMethod = gatt.javaClass.getMethod("refresh")
            val bool = refreshMethod.invoke(gatt) as Boolean
            Log.d(TAG, "GATT 缓存刷新状态: $bool")
            bool
        } catch (e: Exception) {
            Log.e(TAG, "GATT 缓存刷新反射异常: ", e)
            false
        }
    }

    /**
     * 执行自动重连
     */
    private fun triggerReconnect() {
        val address = currentDeviceAddress ?: return
        val context = contextRef ?: return
        
        if (isUserDisconnect || !isAutoReconnect) return

        reconnectAttempt++
        Log.d(TAG, "触发重连逻辑，第 $reconnectAttempt 次尝试...")
        
        mainHandler.post(Runnable {
            callback?.onReconnecting(reconnectAttempt)
        })

        // 延迟重连
        mainHandler.postDelayed({
            if (!isUserDisconnect && isAutoReconnect) {
                connect(context, address)
            }
        }, RECONNECT_DELAY_MS)
    }

    /**
     * GATT 核心回调
     */
    private val gattCallback = object : BluetoothGattCallback() {
        
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            connectionState = newState
            Log.d(TAG, "连接状态改变 status: $status, newState: $newState")

            if (status == BluetoothGatt.GATT_SUCCESS) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    reconnectAttempt = 0
                    
                    // 状态机高可用判定：仅在尚未尝试过高频时才请求，已判定降级则绝不请求，直接采用默认兼容均衡模式！
                    if (connectionPriorityAttemptState == 0) {
                        Log.d(TAG, "首次连接，请求高频物理通信参数 (CONNECTION_PRIORITY_HIGH)")
                        connectionPriorityAttemptState = 1
                        gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                    } else if (connectionPriorityAttemptState == 2) {
                        Log.w(TAG, "已处于降级模式，直接使用默认均衡优先权 (CONNECTION_PRIORITY_BALANCED)")
                        gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
                    }
                    
                    // 启动后台维持前台服务，极大提升应用存活率和蓝牙连接持久度
                    contextRef?.let { ctx ->
                        val serviceIntent = Intent(ctx, BleForegroundService::class.java).apply {
                            action = BleForegroundService.ACTION_START
                            putExtra("device_name", gatt.device.name ?: "未知设备")
                            putExtra("device_address", gatt.device.address)
                        }
                        try {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                ctx.startForegroundService(serviceIntent)
                            } else {
                                ctx.startService(serviceIntent)
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "启动前台服务异常: ", e)
                        }
                    }

                    // 连接成功后，延迟 1000 毫秒再调用发现服务。
                    // 很多智能车辆、物联网芯片连上之后，需要短暂时间初始化内部协议栈，过早 discoverServices 会导致空结果。
                    mainHandler.postDelayed({
                        // 主动清除系统缓存，确保拿到 100% 完整的最新服务列表！
                        refreshDeviceCache()
                        bluetoothGatt?.discoverServices()
                    }, 1000)
                    
                    // 通过后台协程异步安全地保存设备连接历史，保证 GATT 线程的极度通畅
                    contextRef?.let { ctx ->
                        bleScope.launch {
                            HistoryManager.saveHistory(ctx, gatt.device.address, gatt.device.name ?: "未知设备")
                        }
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    closeGatt()
                }
            } else {
                // 异常物理断开
                val lastPriorityState = connectionPriorityAttemptState
                closeGatt()
                
                // 核心兼容性物理降级闭环：如果在尝试高优先级 (1) 后立刻发生异常错误断连 (status != 0)
                if (lastPriorityState == 1) {
                    Log.w(TAG, "该外设硬件无法兼容高优先级请求 (status = $status)，系统将自动降级重新连接！")
                    connectionPriorityAttemptState = 2 // 升级强扭为降级模式
                    
                    // 1. 向 UI 分发自定义状态码 -99 渲染兼容警告
                    mainHandler.post {
                        callback?.onConnectionStateChange(status, -99)
                    }
                    
                    // 2. 原地立即在 500ms 后发起一次免高频请求的降级重连兜底
                    val address = currentDeviceAddress
                    val context = contextRef
                    if (address != null && context != null && !isUserDisconnect) {
                        mainHandler.postDelayed({
                            connect(context, address)
                        }, 500)
                    }
                } else {
                    // 若已经是降级状态仍断线，说明是真正的弱信号，常规触发重连
                    if (isAutoReconnect && !isUserDisconnect) {
                        triggerReconnect()
                    }
                }
            }

            // 分发回调至 UI 线程
            mainHandler.post {
                callback?.onConnectionStateChange(status, newState)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            Log.d(TAG, "发现服务 status: $status")
            val services = if (status == BluetoothGatt.GATT_SUCCESS) gatt.services else emptyList()
            mainHandler.post {
                callback?.onServicesDiscovered(status, services)
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            Log.d(TAG, "写入特征值回调 UUID: ${characteristic.uuid}, status: $status")
            mainHandler.post {
                callback?.onCharacteristicWrite(characteristic.uuid.toString(), status, characteristic.value ?: byteArrayOf())
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            val value = characteristic.value ?: byteArrayOf()
            Log.d(TAG, "读取特征值回调 UUID: ${characteristic.uuid}, status: $status")
            mainHandler.post {
                callback?.onCharacteristicRead(characteristic.uuid.toString(), status, value)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            val value = characteristic.value ?: byteArrayOf()
            Log.d(TAG, "特征值变化通知 UUID: ${characteristic.uuid}, value size: ${value.size}")
            mainHandler.post {
                callback?.onCharacteristicChanged(characteristic.uuid.toString(), value)
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            Log.d(TAG, "描述符 CCCD 写入回调 UUID: ${descriptor.characteristic.uuid}, status: $status")
            mainHandler.post {
                callback?.onDescriptorWrite(descriptor.characteristic.uuid.toString(), status)
            }
        }
    }
}

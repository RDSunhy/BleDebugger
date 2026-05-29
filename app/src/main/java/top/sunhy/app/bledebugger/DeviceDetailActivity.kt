package top.sunhy.app.bledebugger

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Html
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseExpandableListAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import top.sunhy.app.bledebugger.databinding.ActivityDeviceDetailBinding
import top.sunhy.app.bledebugger.databinding.ItemGattServiceChildBinding
import top.sunhy.app.bledebugger.databinding.ItemGattServiceGroupBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// 动态生成设备 MAC 地址相关的 Preferences DataStore 键值对，保持极强的高内聚设计
private fun hexKey(address: String) = stringPreferencesKey("last_hex_$address")
private fun serviceKey(address: String) = stringPreferencesKey("last_service_$address")
private fun charKey(address: String) = stringPreferencesKey("last_char_$address")
private fun autoReconnectKey(address: String) = booleanPreferencesKey("last_auto_reconnect_$address")
private fun loopWriteKey(address: String) = booleanPreferencesKey("last_loop_write_$address")
private fun intervalKey(address: String) = stringPreferencesKey("last_interval_$address")

@SuppressLint("MissingPermission")
class DeviceDetailActivity : AppCompatActivity(), BleCallback {

    private lateinit var binding: ActivityDeviceDetailBinding
    private var deviceAddress: String = ""
    private var deviceName: String = ""

    // GATT 服务与特征数据
    private val servicesList = ArrayList<BluetoothGattService>()
    private lateinit var servicesAdapter: GattServicesAdapter

    // 当前选中的特征值
    private var selectedCharacteristic: BluetoothGattCharacteristic? = null

    // 循环写入 Handler 与 Runnable
    private val writeHandler = Handler(Looper.getMainLooper())
    private var isLoopWriting = false

    // 高可用状态追踪变量，用于自动恢复被物理抖动异常切断的循环发送任务
    private var isUserLoopWriteIntended = false
    private var lastLoopWriteChar: BluetoothGattCharacteristic? = null
    private var lastLoopWriteHex = ""
    private var lastLoopWriteInterval = 1000L
    
    // 结构化日志控制台存储与时间戳格式化
    private val logEntries = ArrayList<LogEntry>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDeviceDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        deviceAddress = intent.getStringExtra("device_address") ?: ""
        deviceName = intent.getStringExtra("device_name") ?: "未知设备"

        initUI()
        setupListeners()

        // 注册蓝牙回调并连接
        BleManager.registerCallback(this)
        connectBle()
    }

    private fun initUI() {
        binding.tvDeviceName.text = deviceName
        binding.tvMac.text = deviceAddress

        // 初始化服务展开列表
        servicesAdapter = GattServicesAdapter(this, servicesList)
        binding.elvServices.setAdapter(servicesAdapter)

        // 默认不可用状态
        updateWritePanelState(null)

        // 基于协程异步从 Preferences DataStore 中加载并渲染该设备上次的 4 大调试状态，不阻塞 UI 线程
        lifecycleScope.launch {
            val prefs = dataStore.data.first()

            // 1. 提前载入并恢复上次该设备调试的 Hex 数据
            val cachedHex = prefs[hexKey(deviceAddress)] ?: ""
            if (cachedHex.isNotBlank()) {
                binding.etHexInput.setText(cachedHex)
                logConsole("已自动为您载入上次调试的 Hex 数据", "primary")
            }

            // 2. 提前载入自动重连勾选状态并同步至 BleManager
            val cachedAutoReconnect = prefs[autoReconnectKey(deviceAddress)] ?: false
            binding.cbAutoReconnect.isChecked = cachedAutoReconnect
            BleManager.isAutoReconnect = cachedAutoReconnect

            // 3. 提前载入循环写入状态与间隔时间
            val cachedLoopWrite = prefs[loopWriteKey(deviceAddress)] ?: false
            val cachedInterval = prefs[intervalKey(deviceAddress)] ?: "1000"
            binding.cbLoopWrite.isChecked = cachedLoopWrite
            binding.etInterval.setText(cachedInterval)
        }
    }

    private fun setupListeners() {
        binding.btnBack.setOnClickListener {
            onBackPressed()
        }

        binding.btnDisconnect.setOnClickListener {
            val state = BleManager.connectionState
            if (state == BluetoothProfile.STATE_CONNECTED) {
                BleManager.disconnect()
            } else if (state == BluetoothProfile.STATE_CONNECTING) {
                logConsole("用户主动取消了当前连接。", "status_disconnected")
                BleManager.disconnect()
            } else {
                connectBle()
            }
        }

        binding.cbAutoReconnect.setOnCheckedChangeListener { _, isChecked ->
            BleManager.isAutoReconnect = isChecked
            logConsole("用户选择: [${if (isChecked) "开启" else "关闭"}] 断联后自动重连功能", "text_secondary")
            // 基于协程异步将自动重连选择持久化
            lifecycleScope.launch {
                dataStore.edit { preferences ->
                    preferences[autoReconnectKey(deviceAddress)] = isChecked
                }
            }
        }

        // 双击 Hex 输入框填入样例
        var lastClickTime = 0L
        binding.etHexInput.setOnClickListener {
            val clickTime = System.currentTimeMillis()
            if (clickTime - lastClickTime < 300) { // 300ms内双击
                binding.etHexInput.setText("6784855911124499612592282354227987263531")
                logConsole("已自动填入 Hex 调试样例数据", "primary")
            }
            lastClickTime = clickTime
        }

        // 展开列表特征点击监听
        binding.elvServices.setOnChildClickListener { _, _, groupPosition, childPosition, _ ->
            val service = servicesList[groupPosition]
            val characteristic = service.characteristics[childPosition]
            val properties = characteristic.properties

            // 检查是否支持读取、写入或通知之一
            val canRead = (properties and BluetoothGattCharacteristic.PROPERTY_READ) != 0
            val canWrite = (properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ||
                    (properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
            val canNotify = (properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 ||
                    (properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0

            if (canRead || canWrite || canNotify) {
                selectedCharacteristic = characteristic
                binding.tvSelectedCharUuid.text = characteristic.uuid.toString()
                binding.tvSelectedCharUuid.setTextColor(ContextCompat.getColor(this, R.color.primary))
                updateWritePanelState(characteristic)

                // 基于协程异步将选中的 Service/Characteristic UUID 写入 DataStore
                lifecycleScope.launch {
                    dataStore.edit { preferences ->
                        preferences[serviceKey(deviceAddress)] = service.uuid.toString()
                        preferences[charKey(deviceAddress)] = characteristic.uuid.toString()
                    }
                }

                // 更新列表高亮状态并刷新
                servicesAdapter.selectedCharUuid = characteristic.uuid.toString()
                servicesAdapter.notifyDataSetChanged()

                // 自动监听特征通知
                if (canNotify) {
                    BleManager.setCharacteristicNotification(characteristic, true)
                    logConsole("已自动开启该特征的 Notification 监听", "accent")
                }

                val options = ArrayList<String>()
                if (canRead) options.add("读取")
                if (canWrite) options.add("写入")
                if (canNotify) options.add("通知监听")
                logConsole("已选中特征: ${characteristic.uuid} [支持属性: ${options.joinToString("/")}]", "primary")
            } else {
                Toast.makeText(this, "该特征值不支持任何调试操作，请选择有操作标签的特征！", Toast.LENGTH_SHORT).show()
            }
            true
        }

        // 写入按钮点击事件
        binding.btnWriteData.setOnClickListener {
            if (isLoopWriting) {
                stopLoopWrite()
            } else {
                startWriteProcess()
            }
        }

        // 主动读取特征值数据按钮点击事件
        binding.btnReadData.setOnClickListener {
            val char = selectedCharacteristic
            if (char == null) {
                Toast.makeText(this, R.string.toast_select_char, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            logConsole("正在主动读取特征值: ${char.uuid.toString().take(8)}...", "status_scanning")
            val success = BleManager.readCharacteristic(char)
            if (!success) {
                logConsole("⚠️ 发起读取操作失败，底层通道繁忙或断链！", "console_err")
            }
        }

        // 清空控制台日志
        binding.btnClearLog.setOnClickListener {
            synchronized(logEntries) {
                logEntries.clear()
            }
            binding.tvConsoleLogs.text = ""
        }
    }

    private fun connectBle() {
        logConsole("正在发起连接至 $deviceAddress ...", "status_discovering")
        binding.tvStatusText.text = getString(R.string.status_connecting)
        binding.tvStatusText.setTextColor(ContextCompat.getColor(this, R.color.status_discovering))
        binding.viewStatusDot.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_discovering)
        
        binding.btnDisconnect.text = "连接中"
        binding.btnDisconnect.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_discovering)
        
        BleManager.connect(this, deviceAddress)
    }

    private fun startWriteProcess() {
        val char = selectedCharacteristic
        if (char == null) {
            Toast.makeText(this, R.string.toast_select_char, Toast.LENGTH_SHORT).show()
            return
        }

        val hexStr = binding.etHexInput.text.toString().trim().replace(" ", "")
        if (hexStr.isEmpty() || !HexUtils.isValidHex(hexStr)) {
            Toast.makeText(this, R.string.toast_invalid_hex, Toast.LENGTH_LONG).show()
            return
        }

        val isLoop = binding.cbLoopWrite.isChecked
        val intervalStr = binding.etInterval.text.toString().trim()
        val interval = intervalStr.toLongOrNull() ?: 1000L

        if (isLoop) {
            startLoopWrite(char, hexStr, interval)
        } else {
            performSingleWrite(char, hexStr)
        }
    }

    private fun performSingleWrite(char: BluetoothGattCharacteristic, hexStr: String) {
        val data = HexUtils.hexToBytes(hexStr)
        val success = BleManager.writeData(char, data)
        if (success) {
            logConsole("TX -> UUID: ${char.uuid.toString().take(8)}... 发送 [${HexUtils.bytesToHex(data)}]", "console_tx")
            
            // 写入成功后，启动协程异步将成功的 Hex 数据写入 DataStore
            lifecycleScope.launch {
                dataStore.edit { preferences ->
                    preferences[hexKey(deviceAddress)] = hexStr
                }
            }
        } else {
            logConsole("TX ERR -> UUID: ${char.uuid.toString().take(8)}... 发送失败", "console_err")
        }
    }

    private fun startLoopWrite(char: BluetoothGattCharacteristic, hexStr: String, interval: Long) {
        isLoopWriting = true
        // 标记并保存用户的循环写入意图状态与调试参数
        isUserLoopWriteIntended = true
        lastLoopWriteChar = char
        lastLoopWriteHex = hexStr
        lastLoopWriteInterval = interval

        binding.btnWriteData.text = getString(R.string.btn_stop_write)
        binding.btnWriteData.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_disconnected)
        
        // 锁定输入控件
        binding.etHexInput.isEnabled = false
        binding.cbLoopWrite.isEnabled = false
        binding.etInterval.isEnabled = false
        binding.elvServices.isEnabled = false
        binding.btnReadData.isEnabled = false

        logConsole("开启循环写入: 间隔 ${interval}ms", "status_scanning")

        // 开启循环前，也缓存该设备的 Hex 数据
        getSharedPreferences("ble_debugger_detail_prefs", Context.MODE_PRIVATE).edit()
            .putString("last_hex_$deviceAddress", hexStr).apply()

        val data = HexUtils.hexToBytes(hexStr)
        val runnable = object : Runnable {
            override fun run() {
                if (!isLoopWriting) return
                val success = BleManager.writeData(char, data)
                if (success) {
                    logConsole("🔄 TX -> 发送 [${HexUtils.bytesToHex(data)}]", "console_tx")
                } else {
                    logConsole("🔄 TX ERR -> 发送失败", "console_err")
                }
                writeHandler.postDelayed(this, interval)
            }
        }
        writeHandler.post(runnable)
    }

    private fun stopLoopWrite() {
        isLoopWriting = false
        // 用户手动主动关闭，彻底清除后台重连自动唤醒意图与参数
        isUserLoopWriteIntended = false
        lastLoopWriteChar = null
        lastLoopWriteHex = ""

        writeHandler.removeCallbacksAndMessages(null)

        binding.btnWriteData.text = getString(R.string.btn_write)
        binding.btnWriteData.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_connected)

        // 释放输入控件
        binding.etHexInput.isEnabled = true
        binding.cbLoopWrite.isEnabled = true
        binding.etInterval.isEnabled = true
        binding.elvServices.isEnabled = true
        binding.btnReadData.isEnabled = true

        logConsole("已停止循环写入", "status_disconnected")
    }

    private fun updateWritePanelState(char: BluetoothGattCharacteristic?) {
        if (char == null) {
            // 没有选中特征，隐藏或锁定所有核心面板元素
            binding.etHexInput.visibility = View.GONE
            binding.layoutLoopParams.visibility = View.GONE
            binding.layoutLiveMonitor.visibility = View.GONE
            binding.btnReadData.visibility = View.GONE
            binding.btnWriteData.visibility = View.GONE
            
            binding.tvSelectedCharUuid.text = getString(R.string.toast_select_char)
            binding.tvSelectedCharUuid.setTextColor(ContextCompat.getColor(this, R.color.status_disconnected))
            return
        }

        val properties = char.properties
        val canRead = (properties and BluetoothGattCharacteristic.PROPERTY_READ) != 0
        val canWrite = (properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ||
                       (properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        val canNotify = (properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 ||
                        (properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0

        // 1. 自适应控制 Live 数据监视舱（只要支持读取或通知，均予以展示以进行实时监控）
        if (canRead || canNotify) {
            binding.layoutLiveMonitor.visibility = View.VISIBLE
            // 重置一下内部数据为初始等待
            binding.tvMonitorHex.text = "HEX: --"
            binding.tvMonitorAscii.text = "TEXT: --"
            binding.tvMonitorDec.text = "DEC: --"
            binding.viewMonitorDot.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_connected)
        } else {
            binding.layoutLiveMonitor.visibility = View.GONE
        }

        // 2. 自适应控制输入框与循环写入面板
        if (canWrite) {
            binding.etHexInput.visibility = View.VISIBLE
            binding.layoutLoopParams.visibility = View.VISIBLE
            binding.btnWriteData.visibility = View.VISIBLE
            
            // 锁定或激活控件
            binding.etHexInput.isEnabled = true
            binding.cbLoopWrite.isEnabled = true
            binding.etInterval.isEnabled = true
            binding.btnWriteData.isEnabled = true
            binding.btnWriteData.text = getString(R.string.btn_write)
            binding.btnWriteData.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_connected)
        } else {
            binding.etHexInput.visibility = View.GONE
            binding.layoutLoopParams.visibility = View.GONE
            binding.btnWriteData.visibility = View.GONE
        }

        // 3. 自适应控制主动读取按钮
        if (canRead) {
            binding.btnReadData.visibility = View.VISIBLE
            binding.btnReadData.isEnabled = true
            binding.btnReadData.backgroundTintList = ContextCompat.getColorStateList(this, R.color.primary)
        } else {
            binding.btnReadData.visibility = View.GONE
        }
    }

    /**
     * 写入结构化控制台日志。支持前条相同数据判定归并、次数 (xN) 高亮统计，极致节省重绘性能！
     */
    private fun logConsole(message: String, colorResName: String) {
        val timestamp = timeFormat.format(Date())

        synchronized(logEntries) {
            val lastEntry = logEntries.lastOrNull()
            if (lastEntry != null && lastEntry.message == message && lastEntry.colorResName == colorResName) {
                // 数据与高亮颜色皆相同，仅需叠加发送次数
                lastEntry.count++
            } else {
                // 新消息，正常插入
                logEntries.add(LogEntry(timestamp, message, colorResName, 1))
            }
        }

        // 高效地在后台组装 HTML 串，彻底避免每次都进行低性能重绘拼串
        val htmlBuilder = StringBuilder()
        synchronized(logEntries) {
            for (entry in logEntries) {
                val colorHex = when (entry.colorResName) {
                    "console_tx" -> "#10B981" // 翠绿
                    "console_rx" -> "#3B82F6" // 蓝色
                    "console_err" -> "#EF4444" // 红色
                    "primary" -> "#06B6D4" // 极客蓝
                    "accent" -> "#F59E0B" // 亮橙色
                    "status_discovering" -> "#8B5CF6" // 紫色
                    "status_connected" -> "#10B981" // 绿色
                    "status_disconnected" -> "#6B7280" // 灰色
                    "status_scanning" -> "#F59E0B" // 亮橙
                    "text_secondary" -> "#9CA3AF" // 浅灰色
                    else -> "#FFFFFF"
                }
                val countSuffix = if (entry.count > 1) " <font color='#F59E0B'><b>(x${entry.count})</b></font>" else ""
                htmlBuilder.append("<font color='$colorHex'>[${entry.timestamp}] ${entry.message}</font>$countSuffix<br/>")
            }
        }

        binding.tvConsoleLogs.text = Html.fromHtml(htmlBuilder.toString())
        
        // 自动滚动到最底部
        binding.svConsole.post {
            binding.svConsole.fullScroll(View.FOCUS_DOWN)
        }
    }

    override fun onConnectionStateChange(status: Int, newState: Int) {
        runOnUiThread {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                // 动态获取自适应连接参数模式，并分流输出高亮至调试控制台
                val isFallback = BleManager.connectionPriorityAttemptState == 2
                val modeDesc = if (isFallback) "降级兼容均衡模式 (CONNECTION_PRIORITY_BALANCED)" else "高频抗干扰模式 (CONNECTION_PRIORITY_HIGH)"
                val modeColor = if (isFallback) "accent" else "status_connected"
                
                logConsole("已建立 GATT 连接！[连接模式: $modeDesc]，开始发现服务...", modeColor)
                binding.tvStatusText.text = getString(R.string.status_connected)
                binding.tvStatusText.setTextColor(ContextCompat.getColor(this, R.color.status_connected))
                binding.viewStatusDot.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_connected)
                binding.btnDisconnect.text = "断开"
                binding.btnDisconnect.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_disconnected)
            } else if (newState == -99) {
                // 捕获到底层分发的物理降级警告
                logConsole("⚠️ 兼容性提醒：该外设无法承受高优先级发包，系统已为您自动【降级为兼容均衡模式】原地重新连接...", "status_discovering")
                binding.tvStatusText.text = "降级重连中"
                binding.tvStatusText.setTextColor(ContextCompat.getColor(this, R.color.status_discovering))
                binding.viewStatusDot.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_discovering)
                
                binding.btnDisconnect.text = "连接中"
                binding.btnDisconnect.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_discovering)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                logConsole("蓝牙已断开 (状态码: $status)", "status_disconnected")
                binding.tvStatusText.text = getString(R.string.status_disconnected)
                binding.tvStatusText.setTextColor(ContextCompat.getColor(this, R.color.status_disconnected))
                binding.viewStatusDot.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_disconnected)
                
                binding.btnDisconnect.text = "连接"
                binding.btnDisconnect.backgroundTintList = ContextCompat.getColorStateList(this, R.color.primary)

                // 物理异常断开：仅在主线程中暂停 Handler 定时器，绝对保留用户的循环发送意图！
                writeHandler.removeCallbacksAndMessages(null)
                isLoopWriting = false
                if (isUserLoopWriteIntended) {
                    logConsole("🔄 物理连接丢失，已为您挂起循环发送。若已勾选自动重连，将在连接恢复后 100% 自动唤醒继续发送！", "status_discovering")
                }

                // 禁用写入控制面板
                selectedCharacteristic = null
                binding.tvSelectedCharUuid.text = getString(R.string.toast_select_char)
                binding.tvSelectedCharUuid.setTextColor(ContextCompat.getColor(this, R.color.status_disconnected))
                updateWritePanelState(null)

                // 清空发现的服务
                servicesList.clear()
                servicesAdapter.selectedCharUuid = null
                servicesAdapter.notifyDataSetChanged()
            }
        }
    }

    override fun onServicesDiscovered(status: Int, services: List<BluetoothGattService>) {
        runOnUiThread {
            if (status == BluetoothProfile.STATE_CONNECTED || status == 0) {
                logConsole("发现 ${services.size} 个 GATT 服务服务项！", "accent")
                servicesList.clear()
                servicesList.addAll(services)
                servicesAdapter.notifyDataSetChanged()
                
                // 成功发现服务后请求大 MTU，以支持超长 Hex 数据发送
                logConsole("正在请求扩展 MTU 至 512 字节...", "status_discovering")
                BleManager.requestMtu(512)

                // 核心优化：自动寻找并恢复上次调试选中的服务和特征值树项，实现开箱即连直达调试
                restoreLastDebugSelection()
            } else {
                logConsole("发现服务失败: $status", "console_err")
            }
        }
    }

    /**
     * 自动恢复上次选中的 Service 和 Characteristic 并执行高级展开与定位激活
     */
    private fun restoreLastDebugSelection() {
        lifecycleScope.launch {
            val prefs = dataStore.data.first()
            val cachedServiceUuid = prefs[serviceKey(deviceAddress)]
            val cachedCharUuid = prefs[charKey(deviceAddress)]

            if (cachedServiceUuid == null || cachedCharUuid == null) return@launch

            var targetGroupPosition = -1
            var targetChildPosition = -1
            var targetChar: BluetoothGattCharacteristic? = null

            // 搜索查找匹配的缓存项
            for (i in servicesList.indices) {
                val service = servicesList[i]
                if (service.uuid.toString().equals(cachedServiceUuid, ignoreCase = true)) {
                    val characteristics = service.characteristics
                    for (j in characteristics.indices) {
                        val char = characteristics[j]
                        if (char.uuid.toString().equals(cachedCharUuid, ignoreCase = true)) {
                            targetGroupPosition = i
                            targetChildPosition = j
                            targetChar = char
                            break
                        }
                    }
                }
                if (targetGroupPosition != -1) break
            }

            // 定位成功后执行流畅的一键配置
            if (targetGroupPosition != -1 && targetChildPosition != -1 && targetChar != null) {
                val finalGroupPos = targetGroupPosition
                val finalChildPos = targetChildPosition
                val finalChar = targetChar
                
                binding.elvServices.post {
                    try {
                        // 1. 自动展开对应的服务分类
                        binding.elvServices.expandGroup(finalGroupPos)
                        
                        // 2. 自动标记特征选择并高亮列表项
                        selectedCharacteristic = finalChar
                        binding.tvSelectedCharUuid.text = finalChar.uuid.toString()
                        binding.tvSelectedCharUuid.setTextColor(ContextCompat.getColor(this@DeviceDetailActivity, R.color.primary))
                        updateWritePanelState(finalChar)
                        
                        servicesAdapter.selectedCharUuid = finalChar.uuid.toString()
                        servicesAdapter.notifyDataSetChanged()

                        // 3. 平滑滚动并高亮聚焦到该子项位置
                        binding.elvServices.setSelectedChild(finalGroupPos, finalChildPos, true)

                        // 4. 延迟 300ms 自动开启该特征的 Notification 监听，避开连接初期的 GATT 并发高峰
                        val properties = finalChar.properties
                        val hasNotify = (properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 ||
                                        (properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                        if (hasNotify) {
                            writeHandler.postDelayed({
                                if (BleManager.connectionState == BluetoothProfile.STATE_CONNECTED) {
                                    BleManager.setCharacteristicNotification(finalChar, true)
                                    logConsole("已自动为您开启恢复特征的 Notification 监听", "accent")
                                }
                            }, 300)
                        } else {
                            // 5. 特殊处理纯写特征：由于不需要开启描述符监听，我们在此原地 100% 自动安全唤醒其挂起的循环写入任务！
                            val canWrite = (properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ||
                                           (properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                            if (canWrite && isUserLoopWriteIntended && lastLoopWriteChar != null &&
                                lastLoopWriteChar!!.uuid.toString().equals(finalChar.uuid.toString(), ignoreCase = true)) {
                                logConsole("🔄 物理连接已恢复，系统已为您自动唤醒并继续纯写特征数据循环发送！", "console_tx")
                                startLoopWrite(lastLoopWriteChar!!, lastLoopWriteHex, lastLoopWriteInterval)
                            }
                        }

                        logConsole("已为您自动定位并恢复上次调试选中的特征值！", "primary")
                    } catch (e: Exception) {
                        android.util.Log.e("DeviceDetail", "自动恢复上次选择的 GATT 项出错: ", e)
                    }
                }
            }
        }
    }

    override fun onCharacteristicWrite(characteristicUuid: String, status: Int, value: ByteArray) {
        runOnUiThread {
            if (status == 0) {
                // 成功写入在 onCharacteristicWrite 回调时可以记录
                // 单次或循环已在写入端记录，这里不再重复在控制台轰炸以保持控制台清爽，或也可以在此打印。
            } else {
                logConsole("⚠️ 写入返回异常 UUID: ${characteristicUuid.take(8)}... 状态码: $status", "console_err")
            }
        }
    }

    override fun onCharacteristicRead(characteristicUuid: String, status: Int, value: ByteArray) {
        runOnUiThread {
            if (status == 0) {
                logConsole("RX <- UUID: ${characteristicUuid.take(8)}... 主动读取 [${HexUtils.bytesToHex(value)}]", "console_rx")
                updateLiveMonitor(value, false)
            } else {
                logConsole("⚠️ 特征值读取异常 UUID: ${characteristicUuid.take(8)}... 状态码: $status", "console_err")
            }
        }
    }

    override fun onCharacteristicChanged(characteristicUuid: String, value: ByteArray) {
        runOnUiThread {
            logConsole("RX <- UUID: ${characteristicUuid.take(8)}... 收到通知 [${HexUtils.bytesToHex(value)}]", "console_rx")
            updateLiveMonitor(value, true)
        }
    }

    /**
     * 实时三维译码更新 Live 数据监控舱 (Hex, ASCII 文本, Dec 十进制)
     * @param value 原始 Byte 数据
     * @param isNotify 是否是物理推送 Notify 触发的变动（false 代表主动 Read）
     */
    private fun updateLiveMonitor(value: ByteArray, isNotify: Boolean) {
        if (value.isEmpty()) {
            binding.tvMonitorHex.text = "HEX: --"
            binding.tvMonitorAscii.text = "TEXT: --"
            binding.tvMonitorDec.text = "DEC: --"
            return
        }

        val hexStr = HexUtils.bytesToHex(value)
        
        // 1. HEX 翻译展示
        binding.tvMonitorHex.text = "HEX: $hexStr"

        // 2. TEXT (ASCII) 翻译展示：仅处理常规可读可见字符，避开各种控制字符，呈现出最完美的清洗后文本效果
        val asciiStr = value.map { byte ->
            val char = byte.toInt().toChar()
            if (byte in 32..126) char else '.'
        }.joinToString("")
        binding.tvMonitorAscii.text = "TEXT: $asciiStr"

        // 3. DEC 译码展示：支持单字节或多字节大端/小端的科学十进制换算
        val decVal = when (value.size) {
            1 -> (value[0].toInt() and 0xFF).toString()
            2 -> {
                // 默认提供符合大多数智能硬件规范的 Big-Endian 十进制正整数，也支持 Little-Endian 兜底
                val be = ((value[0].toInt() and 0xFF) shl 8) or (value[1].toInt() and 0xFF)
                val le = ((value[1].toInt() and 0xFF) shl 8) or (value[0].toInt() and 0xFF)
                "$be (BE) | $le (LE)"
            }
            4 -> {
                val be = ((value[0].toLong() and 0xFF) shl 24) or
                         ((value[1].toLong() and 0xFF) shl 16) or
                         ((value[2].toLong() and 0xFF) shl 8) or
                         (value[3].toLong() and 0xFF)
                val le = ((value[3].toLong() and 0xFF) shl 24) or
                         ((value[2].toLong() and 0xFF) shl 16) or
                         ((value[1].toLong() and 0xFF) shl 8) or
                         (value[0].toLong() and 0xFF)
                "$be (BE) | $le (LE)"
            }
            else -> {
                // 超长字节直接解析首字节
                "${value[0].toInt() and 0xFF} (首字节)"
            }
        }
        binding.tvMonitorDec.text = "DEC: $decVal"

        // 4. 呼吸灯闪烁反馈：蓝色(status_scanning)代表主动读取 Read，紫色(accent)代表物理通知 Notify
        val dotColor = if (isNotify) R.color.accent else R.color.status_scanning
        binding.viewMonitorDot.backgroundTintList = ContextCompat.getColorStateList(this, dotColor)
        
        // 瞬间进行呼吸灯的高光微动画提示
        binding.viewMonitorDot.alpha = 0.3f
        binding.viewMonitorDot.animate().alpha(1.0f).setDuration(300).start()
    }

    override fun onReconnecting(attempt: Int) {
        runOnUiThread {
            binding.tvStatusText.text = getString(R.string.status_reconnecting, attempt)
            binding.tvStatusText.setTextColor(ContextCompat.getColor(this, R.color.status_discovering))
            binding.viewStatusDot.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_discovering)
            logConsole("连接异常丢失，正在尝试第 $attempt 次自动重连...", "status_discovering")
        }
    }

    override fun onDescriptorWrite(characteristicUuid: String, status: Int) {
        runOnUiThread {
            if (status == 0) {
                // CCCD 描述符写入成功，代表 Notification 底层通知通道在底层彻底成功开启！
                // 此时判断如果之前被异常断开了循环发送意图，则立刻在此处 100% 绝对安全地自动唤醒重发！
                if (isUserLoopWriteIntended && lastLoopWriteChar != null && 
                    lastLoopWriteChar!!.uuid.toString().equals(characteristicUuid, ignoreCase = true)) {
                    logConsole("🔄 底层通知通道已彻底就绪，系统正在为您自动唤醒并继续数据循环发送！", "console_tx")
                    startLoopWrite(lastLoopWriteChar!!, lastLoopWriteHex, lastLoopWriteInterval)
                }
            } else {
                logConsole("⚠️ 写入描述符失败 status: $status", "console_err")
            }
        }
    }

    override fun onPause() {
        super.onPause()
        // 退出或切后台时，自动启动协程异步将 Hex 输入框、是否循环、循环间隔数据一次性写回 DataStore
        lifecycleScope.launch {
            dataStore.edit { preferences ->
                preferences[hexKey(deviceAddress)] = binding.etHexInput.text.toString().trim()
                preferences[loopWriteKey(deviceAddress)] = binding.cbLoopWrite.isChecked
                preferences[intervalKey(deviceAddress)] = binding.etInterval.text.toString().trim()
            }
        }
    }

    override fun onBackPressed() {
        if (BleManager.connectionState == BluetoothProfile.STATE_CONNECTED) {
            // 使用符合 Google Material 规范的高级 Dialog 构建器，100% 强制暗黑极客主题对比度渲染
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this, R.style.Theme_BleDebugger_Dialog)
                .setTitle("💡 退出调试提示")
                .setMessage("确定要断开当前的蓝牙连接并退出调试界面吗？这将停止所有正在进行的数据收发及循环发包任务。")
                .setPositiveButton("断开并退出") { dialog, _ ->
                    dialog.dismiss()
                    executeExitProcess()
                }
                .setNegativeButton("继续调试") { dialog, _ ->
                    dialog.dismiss()
                }
                .show()
        } else {
            // 若本就未连上蓝牙，则静默安全退出，不打扰用户的正常返回手势
            executeExitProcess()
        }
    }

    /**
     * 封装一整套主动切断蓝牙连接、释放前台 WakeLock 服务并退出页面的业务闭环逻辑
     */
    private fun executeExitProcess() {
        stopLoopWrite()
        BleManager.disconnect()
        BleManager.closeGatt()
        BleManager.unregisterCallback()
        super.onBackPressed()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopLoopWrite()
        BleManager.unregisterCallback()
    }
}

/**
 * GATT 服务与特征的可折叠列表适配器 (ExpandableListView)
 */
class GattServicesAdapter(
    private val context: Context,
    private val groups: List<BluetoothGattService>
) : BaseExpandableListAdapter() {

    // 当前选中的特征 UUID，用作视觉高亮反馈
    var selectedCharUuid: String? = null

    // 常用 Service UUID 友好翻译对照
    private val serviceNames = mapOf(
        "00001800-0000-1000-8000-00805f9b34fb" to "通用接入服务 (Generic Access)",
        "00001801-0000-1000-8000-00805f9b34fb" to "通用属性服务 (Generic Attribute)",
        "0000180a-0000-1000-8000-00805f9b34fb" to "设备信息服务 (Device Information)",
        "0000180f-0000-1000-8000-00805f9b34fb" to "电池电量服务 (Battery Service)",
        "0000180d-0000-1000-8000-00805f9b34fb" to "心率测量服务 (Heart Rate)",
        "0000ffe0-0000-1000-8000-00805f9b34fb" to "串口透传服务 (UART/Simple Keys)"
    )

    // 常用 Characteristic UUID 友好翻译对照
    private val charNames = mapOf(
        "00002a00-0000-1000-8000-00805f9b34fb" to "设备名称 (Device Name)",
        "00002a01-0000-1000-8000-00805f9b34fb" to "外观特征 (Appearance)",
        "00002a24-0000-1000-8000-00805f9b34fb" to "产品型号 (Model Number)",
        "00002a26-0000-1000-8000-00805f9b34fb" to "固件版本 (Firmware Rev)",
        "00002a19-0000-1000-8000-00805f9b34fb" to "电量百分比 (Battery Level)"
    )

    override fun getGroupCount(): Int = groups.size

    override fun getChildrenCount(groupPosition: Int): Int = groups[groupPosition].characteristics.size

    override fun getGroup(groupPosition: Int): Any = groups[groupPosition]

    override fun getChild(groupPosition: Int, childPosition: Int): Any =
        groups[groupPosition].characteristics[childPosition]

    override fun getGroupId(groupPosition: Int): Long = groupPosition.toLong()

    override fun getChildId(groupPosition: Int, childPosition: Int): Long = childPosition.toLong()

    override fun hasStableIds(): Boolean = true

    override fun getGroupView(
        groupPosition: Int,
        isExpanded: Boolean,
        convertView: View?,
        parent: ViewGroup?
    ): View {
        val binding: ItemGattServiceGroupBinding
        val view: View
        if (convertView == null) {
            binding = ItemGattServiceGroupBinding.inflate(LayoutInflater.from(context), parent, false)
            view = binding.root
            view.tag = binding
        } else {
            binding = convertView.tag as ItemGattServiceGroupBinding
            view = convertView
        }

        val service = groups[groupPosition]
        val uuid = service.uuid.toString()
        
        binding.tvServiceName.text = serviceNames[uuid] ?: "自定义服务"
        binding.tvServiceUuid.text = uuid
        
        return view
    }

    override fun getChildView(
        groupPosition: Int,
        childPosition: Int,
        isLastChild: Boolean,
        convertView: View?,
        parent: ViewGroup?
    ): View {
        val binding: ItemGattServiceChildBinding
        val view: View
        if (convertView == null) {
            binding = ItemGattServiceChildBinding.inflate(LayoutInflater.from(context), parent, false)
            view = binding.root
            view.tag = binding
        } else {
            binding = convertView.tag as ItemGattServiceChildBinding
            view = convertView
        }

        val characteristic = groups[groupPosition].characteristics[childPosition]
        val uuid = characteristic.uuid.toString()
        
        binding.tvCharName.text = charNames[uuid] ?: "自定义特征值"
        binding.tvCharUuid.text = uuid

        // 选中高亮极客蓝 (15% 透明度，辅以优雅对比背景)
        val isSelected = uuid.equals(selectedCharUuid, ignoreCase = true)
        if (isSelected) {
            view.setBackgroundColor(Color.parseColor("#2606B6D4"))
        } else {
            view.setBackgroundColor(ContextCompat.getColor(context, R.color.background))
        }

        // 解析并展示特征属性
        val properties = characteristic.properties
        val propList = ArrayList<String>()
        var canWrite = false

        if ((properties and BluetoothGattCharacteristic.PROPERTY_READ) != 0) propList.add(context.getString(R.string.char_property_read))
        if ((properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
            propList.add(context.getString(R.string.char_property_write))
            canWrite = true
        }
        if ((properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            propList.add(context.getString(R.string.char_property_write_no_resp))
            canWrite = true
        }
        if ((properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) propList.add(context.getString(R.string.char_property_notify))
        if ((properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) propList.add(context.getString(R.string.char_property_indicate))

        binding.tvCharProperties.text = "属性: " + propList.joinToString(", ")

        // 显示或隐藏支持写入角标
        if (canWrite) {
            binding.tvWriteBadge.visibility = View.VISIBLE
        } else {
            binding.tvWriteBadge.visibility = View.GONE
        }

        return view
    }

    override fun isChildSelectable(groupPosition: Int, childPosition: Int): Boolean = true
}

/**
 * 轻量级结构化日志数据项
 */
private data class LogEntry(
    val timestamp: String,
    val message: String,
    val colorResName: String,
    var count: Int = 1
)

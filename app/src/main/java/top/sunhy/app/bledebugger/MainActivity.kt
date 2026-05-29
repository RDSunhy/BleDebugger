package top.sunhy.app.bledebugger

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import top.sunhy.app.bledebugger.databinding.ActivityMainBinding
import top.sunhy.app.bledebugger.databinding.ItemBleDeviceBinding
import top.sunhy.app.bledebugger.databinding.ItemHistoryBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@SuppressLint("MissingPermission")
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var isScanning = false
    private val scanHandler = Handler(Looper.getMainLooper())
    private val SCAN_PERIOD = 10000L // 10秒后自动停止扫描
    
    // 搜过的过滤设备名历史 DataStore 键 (上限 5 条)
    private val KEY_SEARCH_HISTORY = stringPreferencesKey("search_history")

    // 扫描到的设备数据 (UI 展示列表)
    private val scannedDevicesList = ArrayList<BleDeviceWrapper>()
    private lateinit var scannedAdapter: ScannedDevicesAdapter
    
    // 扫描结果的临时缓冲区 (线程安全)
    private val rawScanResults = HashMap<String, BleDeviceWrapper>()
    private var uiUpdatePending = false
    
    // 设备名称过滤器内容
    private var nameFilter = ""
    
    // 限流 UI 刷新任务，每 400ms 结合设备过滤词进行刷新同步
    private val uiUpdateRunnable = Runnable {
        uiUpdatePending = false
        scannedDevicesList.clear()
        val filter = nameFilter.trim()
        synchronized(rawScanResults) {
            if (filter.isEmpty()) {
                scannedDevicesList.addAll(rawScanResults.values)
            } else {
                scannedDevicesList.addAll(rawScanResults.values.filter {
                    it.name.contains(filter, ignoreCase = true)
                })
            }
        }
        scannedDevicesList.sortByDescending { it.rssi }
        scannedAdapter.notifyDataSetChanged()
        
        if (scannedDevicesList.isNotEmpty()) {
            binding.tvEmptyScanned.visibility = View.GONE
            binding.rvScannedDevices.visibility = View.VISIBLE
        } else {
            binding.tvEmptyScanned.visibility = View.VISIBLE
            binding.rvScannedDevices.visibility = View.GONE
        }
    }

    private fun triggerFilterRefresh() {
        if (!uiUpdatePending) {
            uiUpdatePending = true
            scanHandler.postDelayed(uiUpdateRunnable, 100L) // 搜索过滤时，采用防抖 100ms 快速反馈！
        }
    }

    // 历史连接设备数据
    private val historyList = ArrayList<HistoryItem>()
    private lateinit var historyAdapter: HistoryAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        // 解决 Android 经典底层 Bug：从安装器或 ADB 启动后，返回桌面再点击桌面图标时，
        // 系统会重新实例化 MainActivity，导致正在调试的连接页面被重置并退回主页。
        if (!isTaskRoot && intent.hasCategory(Intent.CATEGORY_LAUNCHER) && Intent.ACTION_MAIN == intent.action) {
            finish()
            return
        }
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 初始化 BleManager 单例
        BleManager.init(this)

        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = bluetoothManager.adapter

        setupRecyclerViews()
        setupListeners()
        setupFilterLogic()
    }

    override fun onResume() {
        super.onResume()
        loadHistory()
        updateGattStatusIndicator()
        checkSystemDiagnostics()
    }

    /**
     * 一站式运行环境与权限状态诊断 (蓝牙开关、通知权限、电池优化无限制白名单)。
     * 若有任何一项不满足，自动展开顶部诊断面板并引导用户一键去开启/授权，保障连接与后台运行的完美稳定性。
     */
    private fun checkSystemDiagnostics() {
        var hasWarning = false

        // 1. 检查手机蓝牙开关状态
        val btEnabled = bluetoothAdapter?.isEnabled ?: false
        if (btEnabled) {
            binding.layoutWarnBluetooth.visibility = View.GONE
        } else {
            binding.layoutWarnBluetooth.visibility = View.VISIBLE
            binding.btnFixBluetooth.setOnClickListener {
                try {
                    val enableBtIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
                    startActivity(enableBtIntent)
                } catch (e: Exception) {
                    Toast.makeText(this, "请手动在系统快捷面板中开启蓝牙！", Toast.LENGTH_SHORT).show()
                }
            }
            hasWarning = true
        }

        // 2. 检查通知权限 (仅 Android 13/API 33 以上系统需运行时授权)
        var notifyGranted = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifyGranted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }

        if (notifyGranted) {
            binding.layoutWarnNotification.visibility = View.GONE
        } else {
            binding.layoutWarnNotification.visibility = View.VISIBLE
            binding.btnFixNotification.setOnClickListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            hasWarning = true
        }

        // 3. 检查后台忽略电池优化状态
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        var batteryOptimizing = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val isIgnoring = powerManager.isIgnoringBatteryOptimizations(packageName)
            batteryOptimizing = !isIgnoring
        }

        if (!batteryOptimizing) {
            binding.layoutWarnBattery.visibility = View.GONE
        } else {
            binding.layoutWarnBattery.visibility = View.VISIBLE
            binding.btnFixBattery.setOnClickListener {
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (e: Exception) {
                    try {
                        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        startActivity(intent)
                    } catch (ex: Exception) {
                        Toast.makeText(this, "无法打开系统电池优化设置，请手动将其修改为“无限制”", Toast.LENGTH_LONG).show()
                    }
                }
            }
            hasWarning = true
        }

        // 4. 动态调整细线分割器 (Divider) 的显隐，防止布局悬空
        binding.divWarn1.visibility = if (binding.layoutWarnBluetooth.visibility == View.VISIBLE &&
            (binding.layoutWarnNotification.visibility == View.VISIBLE || binding.layoutWarnBattery.visibility == View.VISIBLE)) {
            View.VISIBLE
        } else {
            View.GONE
        }

        binding.divWarn2.visibility = if (binding.layoutWarnNotification.visibility == View.VISIBLE &&
            binding.layoutWarnBattery.visibility == View.VISIBLE) {
            View.VISIBLE
        } else {
            View.GONE
        }

        // 5. 最终决定诊断卡片是否显示
        if (hasWarning) {
            binding.cardDiagnostics.visibility = View.VISIBLE
        } else {
            binding.cardDiagnostics.visibility = View.GONE
        }
    }

    private fun setupRecyclerViews() {
        // 扫描结果列表
        scannedAdapter = ScannedDevicesAdapter(scannedDevicesList) { device ->
            connectDevice(device.address, device.name)
        }
        binding.rvScannedDevices.layoutManager = LinearLayoutManager(this)
        binding.rvScannedDevices.adapter = scannedAdapter

        // 历史记录列表
        historyAdapter = HistoryAdapter(historyList) { historyItem ->
            connectDevice(historyItem.address, historyItem.name)
        }
        binding.rvHistory.layoutManager = LinearLayoutManager(this)
        binding.rvHistory.adapter = historyAdapter

        // 绑定 ItemTouchHelper 实现极致流畅侧滑删除
        val swipeHandler = object : androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(
            0,
            androidx.recyclerview.widget.ItemTouchHelper.LEFT or androidx.recyclerview.widget.ItemTouchHelper.RIGHT
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = false

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val position = viewHolder.adapterPosition
                if (position != RecyclerView.NO_POSITION && position < historyList.size) {
                    val item = historyList[position]

                    // 1. 启动协程从 DataStore 异步物理删除
                    lifecycleScope.launch {
                        HistoryManager.deleteHistory(this@MainActivity, item.address)
                    }

                    // 2. 从内存列表中移除，并唤醒 notifyItemRemoved 滑出淡出动画！
                    historyList.removeAt(position)
                    historyAdapter.notifyItemRemoved(position)

                    Toast.makeText(this@MainActivity, "已移出历史记录: ${item.name}", Toast.LENGTH_SHORT).show()

                    // 3. 空白数据兜底视图切换
                    if (historyList.isEmpty()) {
                        binding.tvEmptyHistory.visibility = View.VISIBLE
                        binding.rvHistory.visibility = View.GONE
                    }
                }
            }
        }
        androidx.recyclerview.widget.ItemTouchHelper(swipeHandler).attachToRecyclerView(binding.rvHistory)
    }

    private fun setupListeners() {
        binding.btnScan.setOnClickListener {
            if (isScanning) {
                stopBleScan()
            } else {
                checkPermissionsAndScan()
            }
        }

        // 说明文档按钮点击监听，Intent 跳转
        binding.btnInfo.setOnClickListener {
            val intent = Intent(this, DocActivity::class.java)
            startActivity(intent)
        }
    }

    /**
     * 更新全局蓝牙连接指示灯
     */
    private fun updateGattStatusIndicator() {
        val state = BleManager.connectionState
        val colorRes = when (state) {
            android.bluetooth.BluetoothProfile.STATE_CONNECTED -> R.color.status_connected
            android.bluetooth.BluetoothProfile.STATE_CONNECTING -> R.color.status_scanning
            else -> R.color.text_muted
        }
        binding.viewStatusLight.backgroundTintList = ContextCompat.getColorStateList(this, colorRes)
    }

    /**
     * 响应式加载连接历史记录。基于 DataStore 冷流（Flow），实现自动感应重绘，100% 数据驱动 UI！
     */
    private fun loadHistory() {
        lifecycleScope.launch {
            HistoryManager.getHistoryFlow(this@MainActivity).collect { list ->
                historyList.clear()
                historyList.addAll(list)
                historyAdapter.notifyDataSetChanged()

                if (list.isEmpty()) {
                    binding.tvEmptyHistory.visibility = View.VISIBLE
                    binding.rvHistory.visibility = View.GONE
                } else {
                    binding.tvEmptyHistory.visibility = View.GONE
                    binding.rvHistory.visibility = View.VISIBLE
                }
            }
        }
    }

    /**
         * 蓝牙扫描与连接权限请求分发
         */
        private val requestScanPermissions = registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { permissions ->
            val scanGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (permissions[Manifest.permission.BLUETOOTH_SCAN] ?: false) &&
                (permissions[Manifest.permission.BLUETOOTH_CONNECT] ?: false)
            } else {
                permissions[Manifest.permission.ACCESS_FINE_LOCATION] ?: false
            }

            if (scanGranted) {
                startBleScan()
            } else {
                Toast.makeText(this, R.string.permission_denied, Toast.LENGTH_LONG).show()
            }
        }

        /**
         * 前台通知权限请求分发 (用于更新诊断面板状态，不触发扫描，防止缺失蓝牙权限导致崩溃)
         */
        private val requestNotificationPermission = registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { isGranted ->
            checkSystemDiagnostics() // 仅仅更新诊断卡片状态
            if (isGranted) {
                Toast.makeText(this, "通知权限已授予，后台运行更稳定！", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "通知权限已拒绝，前台保活服务将无法提醒", Toast.LENGTH_SHORT).show()
            }
        }

        private fun checkPermissionsAndScan() {
            val permissionsToRequest = ArrayList<String>()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                    permissionsToRequest.add(Manifest.permission.BLUETOOTH_SCAN)
                }
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                    permissionsToRequest.add(Manifest.permission.BLUETOOTH_CONNECT)
                }
            } else {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    permissionsToRequest.add(Manifest.permission.ACCESS_FINE_LOCATION)
                }
            }

            if (permissionsToRequest.isNotEmpty()) {
                Toast.makeText(this, R.string.permission_rationale, Toast.LENGTH_SHORT).show()
                requestScanPermissions.launch(permissionsToRequest.toTypedArray())
            } else {
                startBleScan()
            }
        }

    private fun startBleScan() {
        val adapter = bluetoothAdapter ?: return
        val scanner = adapter.bluetoothLeScanner ?: return

        synchronized(rawScanResults) {
            rawScanResults.clear()
        }
        scannedDevicesList.clear()
        scannedAdapter.notifyDataSetChanged()
        uiUpdatePending = false
        binding.tvEmptyScanned.visibility = View.VISIBLE
        binding.rvScannedDevices.visibility = View.GONE

        isScanning = true
        binding.pbScanning.visibility = View.VISIBLE
        binding.tvScanStatus.text = getString(R.string.scan_searching)
        binding.btnScan.text = getString(R.string.scan_stop)
        binding.btnScan.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_disconnected)

        // 开启 10 秒倒计时停止扫描
        scanHandler.removeCallbacksAndMessages(null)
        scanHandler.postDelayed({
            stopBleScan()
        }, SCAN_PERIOD)

        scanner.startScan(scanCallback)
    }

    private fun stopBleScan() {
        if (!isScanning) return
        isScanning = false
        scanHandler.removeCallbacksAndMessages(null)

        val adapter = bluetoothAdapter ?: return
        val scanner = adapter.bluetoothLeScanner
        scanner?.stopScan(scanCallback)

        binding.pbScanning.visibility = View.INVISIBLE
        binding.tvScanStatus.text = getString(R.string.scan_no_device)
        binding.btnScan.text = getString(R.string.scan_start)
        binding.btnScan.backgroundTintList = ContextCompat.getColorStateList(this, R.color.primary)

        if (scannedDevicesList.isEmpty()) {
            binding.tvEmptyScanned.visibility = View.VISIBLE
            binding.rvScannedDevices.visibility = View.GONE
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            val deviceName = device.name
            
            // 过滤掉未知设备、空白无名字的无效设备
            if (deviceName.isNullOrBlank() || deviceName.equals("unknown", ignoreCase = true)) {
                return
            }

            val mac = device.address
            val rssi = result.rssi

            synchronized(rawScanResults) {
                rawScanResults[mac] = BleDeviceWrapper(mac, deviceName, rssi)
            }

            // 限流防抖：若已有 UI 刷新在排队，直接合并数据，不频繁向主线程发 Post
            if (!uiUpdatePending) {
                uiUpdatePending = true
                scanHandler.postDelayed(uiUpdateRunnable, 400L)
            }
        }
    }

    private fun connectDevice(address: String, name: String) {
        stopBleScan()
        
        // 发起连接并跳转
        val intent = Intent(this, DeviceDetailActivity::class.java).apply {
            putExtra("device_address", address)
            putExtra("device_name", name)
        }
        startActivity(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        stopBleScan()
    }

    /**
     * 初始化名字过滤器输入框以及快捷候选标签逻辑
     */
    private fun setupFilterLogic() {
        // 首次加载渲染候选标签
        renderHistoryTags()

        // 监听清除 (❌) 按钮
        binding.btnFilterClear.setOnClickListener {
            binding.etFilterName.setText("")
            nameFilter = ""
            triggerFilterRefresh()
        }

        // 保存过滤历史记录候选词按钮
        binding.btnFilterSave.setOnClickListener {
            val query = binding.etFilterName.text.toString().trim()
            if (query.isNotEmpty()) {
                saveSearchHistory(query)
            }
        }

        // 输入框文本变化监听
        binding.etFilterName.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim() ?: ""
                nameFilter = query
                binding.btnFilterClear.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
                triggerFilterRefresh()
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        // 软键盘搜索回车动作监听
        binding.etFilterName.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val query = binding.etFilterName.text.toString().trim()
                if (query.isNotEmpty()) {
                    saveSearchHistory(query)
                }
                // 收起软键盘
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(binding.etFilterName.windowToken, 0)
                true
            } else {
                false
            }
        }
    }

    /**
     * 挂起函数：异步获取历史过滤词条
     */
    private suspend fun getSearchHistory(): ArrayList<String> {
        val prefs = dataStore.data.first()
        val raw = prefs[KEY_SEARCH_HISTORY] ?: ""
        if (raw.isEmpty()) return ArrayList()
        return ArrayList(raw.split("|||").filter { it.isNotBlank() })
    }

    /**
     * 保存过滤词条 (最多保存 5 条去重最新记录，基于协程异步写入)
     */
    private fun saveSearchHistory(query: String) {
        if (query.isBlank()) return
        lifecycleScope.launch {
            dataStore.edit { preferences ->
                val raw = preferences[KEY_SEARCH_HISTORY] ?: ""
                val history = deserializeSearchHistory(raw)
                history.remove(query)
                history.add(0, query)
                if (history.size > 5) {
                    history.removeAt(history.size - 1)
                }
                preferences[KEY_SEARCH_HISTORY] = history.joinToString("|||")
            }
            renderHistoryTags()
        }
    }

    /**
     * 删除过滤词条
     */
    private fun deleteSearchHistory(query: String) {
        lifecycleScope.launch {
            dataStore.edit { preferences ->
                val raw = preferences[KEY_SEARCH_HISTORY] ?: ""
                val history = deserializeSearchHistory(raw)
                history.remove(query)
                preferences[KEY_SEARCH_HISTORY] = history.joinToString("|||")
            }
            renderHistoryTags()
        }
    }

    private fun deserializeSearchHistory(raw: String): ArrayList<String> {
        if (raw.isEmpty()) return ArrayList()
        return ArrayList(raw.split("|||").filter { it.isNotBlank() })
    }

    /**
     * 动态渲染候选过滤词标签 (横向列表)
     */
    private fun renderHistoryTags() {
        lifecycleScope.launch {
            binding.layoutFilterTags.removeAllViews()
            val history = getSearchHistory()
            if (history.isEmpty()) {
                binding.svFilterHistory.visibility = View.GONE
                return@launch
            }
            binding.svFilterHistory.visibility = View.VISIBLE

            for (item in history) {
                val tagView = layoutInflater.inflate(R.layout.layout_filter_tag, binding.layoutFilterTags, false)
                val tvTagName = tagView.findViewById<TextView>(R.id.tv_tag_name)
                val btnTagDelete = tagView.findViewById<TextView>(R.id.btn_tag_delete)

                tvTagName.text = item
                tagView.setOnClickListener {
                    binding.etFilterName.setText(item)
                    nameFilter = item
                    // 光标移动到末尾
                    binding.etFilterName.setSelection(item.length)
                    triggerFilterRefresh()
                }

                btnTagDelete.setOnClickListener {
                    deleteSearchHistory(item)
                }

                binding.layoutFilterTags.addView(tagView)
            }
        }
    }
}

/**
 * 扫描到的设备包装类
 */
data class BleDeviceWrapper(
    val address: String,
    var name: String,
    var rssi: Int
)

/**
 * 搜索列表适配器
 */
class ScannedDevicesAdapter(
    private val items: List<BleDeviceWrapper>,
    private val onConnectClick: (BleDeviceWrapper) -> Unit
) : RecyclerView.Adapter<ScannedDevicesAdapter.ViewHolder>() {

    class ViewHolder(val binding: ItemBleDeviceBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemBleDeviceBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        holder.binding.tvDeviceName.text = item.name
        holder.binding.tvMacAddress.text = item.address
        holder.binding.tvRssi.text = "${item.rssi} dBm"

        holder.binding.btnConnect.setOnClickListener {
            onConnectClick(item)
        }
    }

    override fun getItemCount() = items.size
}

/**
 * 历史列表适配器
 */
class HistoryAdapter(
    private val items: List<HistoryItem>,
    private val onReconnectClick: (HistoryItem) -> Unit
) : RecyclerView.Adapter<HistoryAdapter.ViewHolder>() {

    class ViewHolder(val binding: ItemHistoryBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemHistoryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        holder.binding.tvDeviceName.text = item.name
        holder.binding.tvMacAddress.text = item.address
        
        val sdf = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        holder.binding.tvTime.text = "上次连接: ${sdf.format(Date(item.timestamp))}"

        holder.binding.btnReconnect.setOnClickListener {
            onReconnectClick(item)
        }
    }

    override fun getItemCount() = items.size
}

package top.sunhy.app.bledebugger

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat

/**
 * 蓝牙后台前台服务 (Foreground Service)
 * 配合 CPU WakeLock，保证屏幕熄灭、系统休眠时，蓝牙后台循环收发和 GATT 连接绝不断开。
 */
class BleForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    companion object {
        private const val TAG = "BleForegroundService"
        const val ACTION_START = "top.sunhy.app.bledebugger.action.START"
        const val ACTION_STOP = "top.sunhy.app.bledebugger.action.STOP"
        private const val CHANNEL_ID = "ble_debugger_service_channel"
        private const val NOTIFICATION_ID = 2026
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        
        // 工业级防御机制：在 onCreate 的最顶端，以纳秒级速度先挂起一个默认前台通知，
        // 100% 免疫和断绝系统抛出 ForegroundServiceDidNotStartInTimeException 的时序死锁！
        val defaultNotify = buildNotification("蓝牙设备", "正在初始化后台维持...")
        startForeground(NOTIFICATION_ID, defaultNotify)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        Log.d(TAG, "收到 Service 命令 action: $action")

        if (action == ACTION_START) {
            val deviceName = intent.getStringExtra("device_name") ?: "蓝牙设备"
            val deviceAddress = intent.getStringExtra("device_address") ?: ""
            
            // 启动前台通知，提升进程优先级为最高，防止系统在后台强杀应用进程
            val notification = buildNotification(deviceName, deviceAddress)
            startForeground(NOTIFICATION_ID, notification)

            // 获取 CPU WakeLock 锁，防止屏幕熄灭后 CPU 进入休眠导致 Handler/协程 定时器停摆
            acquireWakeLock()
        } else if (action == ACTION_STOP) {
            stopService()
        }

        return START_NOT_STICKY
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "BleDebugger::BackgroundWakeLock"
            )
            wakeLock?.acquire()
            Log.d(TAG, "CPU WakeLock 已成功获取，阻止后台 CPU 休眠")
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) {
                it.release()
                Log.d(TAG, "CPU WakeLock 已安全释放")
            }
        }
        wakeLock = null
    }

    private fun stopService() {
        Log.d(TAG, "正在停止前台服务并释放资源...")
        releaseWakeLock()
        stopForeground(true)
        stopSelf()
    }

    private fun buildNotification(deviceName: String, deviceAddress: String): Notification {
        // 点击通知可快速跳转回调试详情页
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("蓝牙调试助手后台运行中")
            .setContentText("正在维持与 [ $deviceName ] 的连接与数据循环传输...")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "蓝牙调试后台维持通道",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "用于保证蓝牙连接在后台不被系统休眠机制断开"
                setShowBadge(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopService()
    }
}

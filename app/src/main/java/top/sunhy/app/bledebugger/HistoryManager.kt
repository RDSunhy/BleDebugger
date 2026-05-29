package top.sunhy.app.bledebugger

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

// 全局扩展属性，确保 DataStore 在应用范围内全局唯一个单例实例，线程安全且避免重复创建
val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "ble_debugger_prefs")

/**
 * 历史记录数据项
 */
data class HistoryItem(
    val address: String,
    val name: String,
    val timestamp: Long
)

/**
 * 现代连接历史记录管理器 (基于 Jetpack Preferences DataStore 协程化设计)
 */
object HistoryManager {
    private val KEY_HISTORY = stringPreferencesKey("connection_history")
    private const val MAX_HISTORY_SIZE = 10

    /**
     * 挂起函数：异步保存设备连接记录。如果已存在，则更新时间戳并移到最前面。
     */
    suspend fun saveHistory(context: Context, address: String, name: String) {
        context.dataStore.edit { preferences ->
            val currentHistory = deserialize(preferences[KEY_HISTORY] ?: "").toMutableList()

            // 移除重复项
            currentHistory.removeAll { it.address == address }

            // 在最前面插入新纪录
            val cleanName = if (name.isBlank() || name == "null") "未知设备" else name
            currentHistory.add(0, HistoryItem(address, cleanName, System.currentTimeMillis()))

            // 限制大小
            val trimmedHistory = if (currentHistory.size > MAX_HISTORY_SIZE) {
                currentHistory.subList(0, MAX_HISTORY_SIZE)
            } else {
                currentHistory
            }

            preferences[KEY_HISTORY] = serialize(trimmedHistory)
        }
    }

    /**
     * 获取历史记录 Flow 冷流 (按时间降序排列，提供声明式响应收集支持)
     */
    fun getHistoryFlow(context: Context): Flow<List<HistoryItem>> {
        return context.dataStore.data.map { preferences ->
            val serialized = preferences[KEY_HISTORY] ?: ""
            deserialize(serialized)
        }
    }

    /**
     * 挂起函数：异步删除单条连接记录
     */
    suspend fun deleteHistory(context: Context, address: String) {
        context.dataStore.edit { preferences ->
            val currentHistory = deserialize(preferences[KEY_HISTORY] ?: "").toMutableList()
            val removed = currentHistory.removeAll { it.address == address }
            if (removed) {
                preferences[KEY_HISTORY] = serialize(currentHistory)
            }
        }
    }

    /**
     * 挂起函数：清空全部历史记录
     */
    suspend fun clearHistory(context: Context) {
        context.dataStore.edit { preferences ->
            preferences.remove(KEY_HISTORY)
        }
    }

    /**
     * 内部辅助方法：将历史列表序列化为 String
     */
    private fun serialize(history: List<HistoryItem>): String {
        return history.joinToString(";;") {
            "${it.address}|${it.name}|${it.timestamp}"
        }
    }

    /**
     * 内部辅助方法：将 String 反序列化为历史列表
     */
    private fun deserialize(serialized: String): List<HistoryItem> {
        if (serialized.isBlank()) return emptyList()
        return try {
            serialized.split(";;").mapNotNull { itemStr ->
                val parts = itemStr.split("|")
                if (parts.size >= 3) {
                    HistoryItem(
                        address = parts[0],
                        name = parts[1],
                        timestamp = parts[2].toLongOrNull() ?: 0L
                    )
                } else null
            }
        } catch (e: Exception) {
            emptyList()
        }
    }
}

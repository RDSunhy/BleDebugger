package top.sunhy.app.bledebugger

import java.util.Locale

/**
 * Hex 字符串与字节数组转换工具类
 */
object HexUtils {

    /**
     * 校验字符串是否为合法的 Hex 格式
     * - 长度必须为偶数
     * - 只能包含 0-9, a-f, A-F
     */
    fun isValidHex(hex: String): Boolean {
        val cleanHex = hex.replace(" ", "")
        if (cleanHex.length % 2 != 0) return false
        return cleanHex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }

    /**
     * 将 Hex 字符串转换为 ByteArray
     */
    fun hexToBytes(hex: String): ByteArray {
        val cleanHex = hex.replace(" ", "")
        val result = ByteArray(cleanHex.length / 2)
        for (i in 0 until cleanHex.length step 2) {
            val firstDigit = Character.digit(cleanHex[i], 16)
            val secondDigit = Character.digit(cleanHex[i + 1], 16)
            val octet = (firstDigit shl 4) + secondDigit
            result[i / 2] = octet.toByte()
        }
        return result
    }

    /**
     * 将 ByteArray 转换为带空格的 Hex 字符串，方便可视化展示
     * 例如: [0x67, 0x84] -> "67 84"
     */
    fun bytesToHex(bytes: ByteArray): String {
        val hexChars = CharArray(bytes.size * 3)
        val hexArray = "0123456789ABCDEF".toCharArray()
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hexChars[i * 3] = hexArray[v ushr 4]
            hexChars[i * 3 + 1] = hexArray[v and 0x0F]
            hexChars[i * 3 + 2] = ' '
        }
        return String(hexChars).trim()
    }
}

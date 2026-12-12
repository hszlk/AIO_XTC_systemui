package com.hszlk.sysuifix.util

import de.robv.android.xposed.XposedBridge
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 日志工具。
 *
 * 用 XposedBridge.log 输出(不写文件,避免开机早期访问外存储阻塞)。
 * 排查方式:adb logcat | findstr KeySetFix
 */
object Logger {

    private const val TAG = "KeySetFix"
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.getDefault())

    @Volatile
    var enabled: Boolean = true

    fun i(msg: String) {
        if (!enabled) return
        safeLog("[$TAG][${fmt.format(Date())}] $msg")
    }

    fun e(msg: String, t: Throwable? = null) {
        safeLog("[$TAG][${fmt.format(Date())}] ERROR: $msg")
        if (t != null) {
            safeLog("[$TAG] ${t.javaClass.name}: ${t.message}")
            safeLog(t.stackTraceToString())
        }
    }

    private fun safeLog(text: String) {
        try {
            XposedBridge.log(text)
        } catch (_: Throwable) {
            // XposedBridge 不可用时忽略
        }
    }
}

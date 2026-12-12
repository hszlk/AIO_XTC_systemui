package com.hszlk.sysuifix.ui

import android.os.SystemClock
import java.io.ByteArrayOutputStream

/** Explicit, bounded, read-only root diagnostics. Never writes configuration or proof. */
object DiagnosticsReader {
    data class Result(val output: String, val rootAvailable: Boolean, val error: String = "")
    private const val LIMIT = 192 * 1024
    private const val TIMEOUT_MS = 15_000L

    fun collect(): Result {
        var process: Process? = null
        val bytes = ByteArrayOutputStream()
        try {
            process = ProcessBuilder("su", "-c", SCRIPT).redirectErrorStream(true).start()
            val input = process.inputStream
            val buffer = ByteArray(4096)
            val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
            var done = false
            while (SystemClock.elapsedRealtime() < deadline && !Thread.currentThread().isInterrupted) {
                val available = input.available()
                if (available > 0) {
                    val count = input.read(buffer, 0, minOf(buffer.size, available))
                    if (count > 0) bytes.write(buffer, 0, count)
                    if (bytes.size() >= LIMIT) return result(bytes, "日志超过显示上限，请复制当前结果排查。")
                } else {
                    done = try { process.exitValue(); true } catch (_: IllegalThreadStateException) { false }
                    if (done) break
                    Thread.sleep(40L)
                }
            }
            return result(bytes, if (done) "" else "读取超时或已取消，请确认 root 授权后重试。")
        } catch (error: Exception) {
            return result(bytes, "无法读取：${error.javaClass.simpleName}。请允许 root 后重试。")
        } finally {
            process?.destroy()
            try { process?.inputStream?.close() } catch (_: Exception) { }
            try { process?.outputStream?.close() } catch (_: Exception) { }
        }
    }

    private fun result(bytes: ByteArrayOutputStream, error: String): Result {
        val output = bytes.toString("UTF-8")
        val complete = output.lineSequence().any { it.trim() == "__SYSUI_DIAGNOSTICS_DONE__" }
        return Result(output.replace("__SYSUI_DIAGNOSTICS_DONE__", ""),
            output.lineSequence().any { it.trim() == "root_uid=0" },
            if (error.isNotEmpty()) error else if (!complete) "未读取到完整结果，请检查授权后重试。" else "")
    }

    // Fixed command text only. UI content is never interpolated into a root shell.
    private val SCRIPT = """
        BB=/data/adb/magisk/busybox
        [ -x "${'$'}BB" ] || exit 1
        export PATH=/data/adb/magisk:/system/bin:/system/xbin
        [ "${'$'}("${'$'}BB" id -u)" = 0 ] || exit 1
        MOD=/data/adb/modules/XTCSystemUI_hszlk
        MARK=/data/system/xtc_sysui_fix
        section() { printf '\n@@%s@@\n' "${'$'}1"; }
        read_file() { [ ! -f "${'$'}1" ] || "${'$'}BB" head -c 8192 "${'$'}1"; }
        hash_file() { [ ! -f "${'$'}1" ] || "${'$'}BB" sha256sum "${'$'}1" 2>/dev/null | "${'$'}BB" cut -d' ' -f1; }
        BOOT=${'$'}("${'$'}BB" cat /proc/sys/kernel/random/boot_id)
        SERVER=${'$'}("${'$'}BB" pidof system_server)
        section meta
        echo root_uid=0
        echo sdk=${'$'}(/system/bin/getprop ro.build.version.sdk)
        echo boot_id=${'$'}BOOT
        echo system_server_pid=${'$'}SERVER
        INSTALLED=${'$'}(/system/bin/pm path com.hszlk.sysuifix 2>/dev/null | "${'$'}BB" sed -n 's/^package://p' | "${'$'}BB" head -n 1)
        INSTALLED_SHA=${'$'}(hash_file "${'$'}INSTALLED")
        echo installed_sha256=${'$'}INSTALLED_SHA
        echo module_sha256=${'$'}(hash_file "${'$'}MOD/sysuifix.apk")
        echo installed_path=${'$'}INSTALLED
        echo module_present=${'$'}([ -d "${'$'}MOD" ] && echo true || echo false)
        echo module_disabled=${'$'}([ -f "${'$'}MOD/disable" ] && echo true || echo false)
        echo module_removed=${'$'}([ -f "${'$'}MOD/remove" ] && echo true || echo false)
        section active
        read_file "${'$'}MARK/active"
        section injected
        read_file "${'$'}MARK/injected"
        section ready
        read_file "${'$'}MARK/mount-ready"
        section accepted
        read_file "${'$'}MARK/mount-accepted"
        section boot_status
        read_file "${'$'}MOD/boot-status"
        section config
        read_file "${'$'}MOD/lsp-configured"
        section logs
        printf '\n--- 本次 Hook 注册证明 ---\n'
        read_file "${'$'}MARK/injected"
        printf '\n--- 挂载握手证明 ---\n'
        read_file "${'$'}MARK/active"
        printf '\n--- 挂载确认 ---\n'
        read_file "${'$'}MARK/mount-ready"
        read_file "${'$'}MARK/mount-accepted"
        printf '\n--- 自动配置 ---\n'
        read_file "${'$'}MOD/lsp-configured"
        for FILE in boot-status lsp-install.log lsp-config.log boot-gate.log; do
          if [ -f "${'$'}MOD/${'$'}FILE" ]; then
            printf '\n--- %s ---\n' "${'$'}FILE"
            "${'$'}BB" tail -c 12288 "${'$'}MOD/${'$'}FILE"
          fi
        done
        for FILE in ${'$'}("${'$'}BB" ls -1t /data/adb/lspd/log/modules*.log 2>/dev/null | "${'$'}BB" head -n 2); do
          printf '\n--- LSPosed: %s ---\n' "${'$'}{FILE##*/}"
          "${'$'}BB" tail -c 131072 "${'$'}FILE" | "${'$'}BB" grep -E 'KeySetFix|sysuifix|Compatibility hooks|SystemUI mount' | "${'$'}BB" tail -n 100
        done
        printf '\n--- 最近系统日志 ---\n'
        /system/bin/logcat -d -t 500 -v threadtime 2>/dev/null | "${'$'}BB" grep -E 'KeySetFix|sysuifix|Compatibility hooks|SystemUI mount|Mount handshake' | "${'$'}BB" tail -n 100
        if [ "${'$'}BOOT" != "${'$'}("${'$'}BB" cat /proc/sys/kernel/random/boot_id)" ] ||
           [ "${'$'}SERVER" != "${'$'}("${'$'}BB" pidof system_server)" ] ||
           [ "${'$'}INSTALLED_SHA" != "${'$'}(hash_file "${'$'}INSTALLED")" ]; then
          echo '检查期间系统进程或 APK 发生变化，请重新检查。'
          exit 1
        fi
        echo __SYSUI_DIAGNOSTICS_DONE__
    """.trimIndent()
}

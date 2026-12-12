package com.hszlk.sysuifix.diagnostics

data class StatusSnapshot(
    val title: String,
    val detail: String,
    val injection: String,
    val mount: String,
    val evidence: String,
    val log: String,
    val success: Boolean,
    val supported: Boolean
)

/** Interprets read-only diagnostics. Installation or configuration alone is never activation proof. */
object StatusInterpreter {
    private const val HOOKS = "verifySignatures,compareSignatures,keySet"
    private val bootPattern = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val shaPattern = Regex("[0-9a-fA-F]{64}")
    private val sectionNames = setOf("meta", "injected", "active", "ready", "accepted", "boot_status", "config", "logs")

    fun interpret(output: String, rootAvailable: Boolean, error: String = ""): StatusSnapshot {
        val sections = splitSections(output)
        val meta = fields(sections.values["meta"])
        val sdk = meta.values["sdk"]?.toIntOrNull()?.takeIf { it > 0 }
        val logs = sections.values["logs"]?.trim().orEmpty().ifEmpty { "暂无可读取的日志。" }
        val boot = meta.values["boot_id"].orEmpty()
        val pid = meta.values["system_server_pid"].orEmpty()
        val installedSha = meta.values["installed_sha256"].orEmpty().lowercase()
        val payloadSha = meta.values["module_sha256"].orEmpty().lowercase()
        val evidence = buildString {
            append("Android SDK：").append(sdk ?: "未知")
            append("\nsystem_server PID：").append(pid.ifEmpty { "未知" })
            append("\n本次启动：").append(boot.ifEmpty { "未知" })
            append("\n已安装 APK SHA-256：").append(installedSha.ifEmpty { "未知" })
            if (payloadSha.isNotEmpty()) append("\n刷机模块 APK SHA-256：").append(payloadSha)
        }

        fun result(
            title: String,
            detail: String,
            injection: String = "无法确认",
            mount: String = "无法确认",
            success: Boolean = false,
            supported: Boolean = true
        ) = StatusSnapshot(title, detail, injection, mount, evidence, logs, success, supported)

        if (sdk != null && sdk < 30) {
            return result("W4 无需此模块", "此设备使用 W4 分支，不需要 LSPosed 修复与注入门控。", "无需注入", "不使用 LSP 门控", supported = false)
        }
        if (!rootAvailable) {
            return result("尚未取得读取权限", "允许 root 权限后点击刷新，才能读取本次开机的注入证明。" + error.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty())
        }
        if (error.isNotBlank()) {
            return result("读取未完成", "$error\n本次结果不完整，不能确认注入或挂载成功。")
        }
        if (!sections.valid || !meta.valid || sdk == null || !bootPattern.matches(boot) ||
            pid.toLongOrNull()?.let { it > 0 } != true || !shaPattern.matches(installedSha) ||
            (payloadSha.isNotEmpty() && !shaPattern.matches(payloadSha))) {
            return result("状态无法确认", "当前启动信息或 APK 校验值不完整，请刷新后查看日志。")
        }

        val active = fields(sections.values["active"])
        val injected = fields(sections.values["injected"])
        val ready = fields(sections.values["ready"])
        val accepted = fields(sections.values["accepted"])
        val status = fields(sections.values["boot_status"])
        val mountState = if (status.valid) status.values["state"].orEmpty() else ""
        val mountDescription = mountDescription(mountState)

        fun identityMatches(record: Fields) = record.valid && record.values["version"] == "3" &&
            record.values["boot_id"] == boot && record.values["pid"] == pid &&
            record.values["module_sha256"]?.lowercase() == installedSha

        // The deadline bounds the boot handshake. A completed handshake remains valid after it expires.
        fun proofMatches(record: Fields) = identityMatches(record) && record.values["hooks"] == HOOKS &&
            record.values["deadline_ms"]?.toLongOrNull()?.let { it > 0 } == true

        val registration = if (injected.present) injected else active
        if (!proofMatches(registration)) {
            val activeValues = registration.values
            val explanation = when {
                !registration.present -> "没有找到本次开机的注入证明。请检查 LSPosed 是否启用此模块及系统框架作用域。"
                !registration.valid -> "注入证明格式不完整，不能据此确认注入成功。"
                activeValues["boot_id"] != boot -> "找到的是以前开机的证明，本次开机尚未确认注入。"
                activeValues["pid"] != pid -> "系统进程已经变化，旧进程的证明不能代表当前注入状态。"
                activeValues["module_sha256"]?.lowercase() != installedSha -> "已安装 APK 与系统进程加载的版本不同；更新后需要重启再验证。"
                else -> "注入证明缺少当前版本要求的完整 hook 信息，不能确认注入成功。"
            }
            val title = if (registration.valid && activeValues["boot_id"] == boot && activeValues["pid"] == pid &&
                activeValues["module_sha256"]?.lowercase() != installedSha) "模块已更新，等待重启" else "尚未确认注入"
            return result(title, explanation, "未确认（本次开机）", mountDescription)
        }

        if (payloadSha.isNotEmpty() && payloadSha != installedSha) {
            return result("已注入，刷机模块版本不同", "当前 APK 的注入已确认，但刷机模块内的 APK 校验值不同。请使用同一版本的完整包并重启验证。", "已注入（本次开机）", "版本不一致，未确认挂载")
        }

        if (meta.values["module_present"] == "false") {
            return result("已注入，刷机模块不存在", "当前进程仍有注入证明，但未找到 SystemUI 刷机模块，无法确认挂载。", "已注入（本次开机）", "刷机模块不存在")
        }
        if (meta.values["module_disabled"] == "true" || meta.values["module_removed"] == "true") {
            return result("刷机模块已禁用或待移除", "当前进程可能仍保留本次注入或挂载，重启后将停止加载。请检查 Magisk 中的模块状态。", "已注入（本次开机）", "已禁用或待移除，不能确认继续挂载")
        }
        val mounted = status.valid && mountState == "mounted" && status.values["boot_id"] == boot &&
            status.values["pid"] == pid && identityMatches(ready) && proofMatches(accepted)
        if (mounted) {
            return result("注入与挂载成功", "已核对本次开机、当前系统进程及 APK 版本，挂载握手已完成。", "已注入（本次开机）", "已挂载（本次开机）", success = true)
        }

        val detail = when {
            mountState == "mounted" -> "注入已确认，但挂载记录、握手回执或当前进程信息不一致，不能确认本次挂载。"
            mountState.isNotEmpty() -> "注入已确认。挂载状态：$mountDescription。请查看下方日志。"
            else -> "注入已确认，尚未读取到完整的挂载握手结果。稍后刷新或重启后检查。"
        }
        return result("已注入，挂载未确认", detail, "已注入（本次开机）", if (mountState == "mounted") "记录不一致，未确认" else mountDescription)
    }

    private fun mountDescription(state: String): String = when (state) {
        "mounted" -> "存在挂载记录，待核对"
        "waiting_for_hook" -> "等待注入与挂载"
        "reboot_required" -> "需要重启"
        "lsp_configuration_failed" -> "LSPosed 自动配置失败"
        "hook_or_mount_not_ready" -> "注入握手或挂载未完成"
        "rollback_failed" -> "挂载回退失败"
        "prepare_failed" -> "启动准备失败"
        "tools_unavailable" -> "启动工具不可用"
        "" -> "未读取到挂载结果"
        else -> "未知状态：${state.take(80)}"
    }

    private data class Sections(val values: Map<String, String>, val valid: Boolean)
    private data class Fields(val values: Map<String, String>, val valid: Boolean, val present: Boolean)

    private fun splitSections(output: String): Sections {
        val values = linkedMapOf<String, StringBuilder>()
        var section: String? = null
        var valid = true
        for (line in output.lineSequence()) {
            val name = line.trim().takeIf { it.startsWith("@@") && it.endsWith("@@") }?.removeSurrounding("@@")
            if (name in sectionNames) {
                if (values.containsKey(name)) valid = false
                section = name
                values.getOrPut(name!!) { StringBuilder() }
            } else {
                section?.let { values.getValue(it).append(line).append('\n') }
            }
        }
        return Sections(values.mapValues { it.value.toString() }, valid)
    }

    private fun fields(content: String?): Fields {
        if (content.isNullOrBlank()) return Fields(emptyMap(), true, false)
        val values = linkedMapOf<String, String>()
        var valid = true
        for (raw in content.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val separator = line.indexOf('=')
            if (separator <= 0) {
                valid = false
                continue
            }
            val key = line.substring(0, separator)
            if (!key.matches(Regex("[a-z_][a-z0-9_]*")) || values.containsKey(key)) valid = false
            values[key] = line.substring(separator + 1).trim()
        }
        return Fields(values, valid, true)
    }
}

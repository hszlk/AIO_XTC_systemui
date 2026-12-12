package com.hszlk.sysuifix.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.hszlk.sysuifix.diagnostics.StatusInterpreter
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** User-facing diagnostics only; all hook registration remains in system_server. */
class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private var task: Future<*>? = null
    private lateinit var status: TextView
    private lateinit var detail: TextView
    private lateinit var injection: TextView
    private lateinit var mount: TextView
    private lateinit var evidence: TextView
    private lateinit var logs: TextView
    private lateinit var refresh: Button
    private var report = ""
    private var generation = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(Color.rgb(16, 19, 24))
        }
        setContentView(root)
        root.addView(text("sysui修复", 20, 0xffe6ebf2.toInt()).apply {
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(text("1.4 · 注入状态与日志", 12, 0xffa7b3c4.toInt()))
        val actions = LinearLayout(this)
        refresh = Button(this).apply {
            text = "检查状态"
            textSize = 12f
            setOnClickListener { collect() }
        }
        actions.addView(refresh, LinearLayout.LayoutParams(0, dp(44), 1f))
        actions.addView(Button(this).apply {
            text = "复制日志"
            textSize = 12f
            setOnClickListener {
                if (report.isEmpty()) {
                    Toast.makeText(this@MainActivity, "请先检查状态", Toast.LENGTH_SHORT).show()
                } else {
                    (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("sysui修复诊断", report))
                    Toast.makeText(this@MainActivity, "已复制状态与日志", Toast.LENGTH_SHORT).show()
                }
            }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        root.addView(actions)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply {
            isFillViewport = true
            addView(body)
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(0xff202833.toInt())
                cornerRadius = dp(16).toFloat()
            }
        }
        body.addView(card, LinearLayout.LayoutParams(-1, -2))
        status = text("尚未检查", 18, 0xffb6d3ff.toInt()).apply { typeface = Typeface.DEFAULT_BOLD }
        detail = text("点击“检查状态”，授权 root 后读取本次开机结果。", 13)
        injection = text("注入：未读取", 13)
        mount = text("挂载：未读取", 13)
        evidence = text("", 11, 0xffa7b3c4.toInt()).apply { setTextIsSelectable(true) }
        for (view in arrayOf(status, detail, injection, mount, evidence)) card.addView(view)
        body.addView(text("日志", 16).apply { setPadding(0, dp(12), 0, dp(6)) })
        logs = text("尚未读取。只读检查，不会修改作用域或激活标记。", 11, 0xffc4cddd.toInt()).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        body.addView(logs)
    }

    private fun collect() {
        if (task?.isDone == false) return
        refresh.isEnabled = false
        refresh.text = "读取中…"
        status.text = "正在读取"
        status.setTextColor(0xffb6d3ff.toInt())
        detail.text = "请允许 root 授权，最多等待 15 秒。"
        injection.text = "注入：读取中"
        mount.text = "挂载：读取中"
        evidence.text = ""
        logs.text = "正在读取本次状态与日志…"
        report = ""
        val request = ++generation
        task = worker.submit {
            val result = DiagnosticsReader.collect()
            val snapshot = StatusInterpreter.interpret(result.output, result.rootAvailable, result.error)
            runOnUiThread {
                if (request == generation && !isFinishing && !isDestroyed) {
                    status.text = snapshot.title
                    status.setTextColor(if (snapshot.success) 0xff93d7aa.toInt() else 0xffffd28b.toInt())
                    val checkedAt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date())
                    detail.text = "${snapshot.detail}\n检查时间：$checkedAt（手动刷新）"
                    injection.text = "注入：${snapshot.injection}"
                    mount.text = "挂载：${snapshot.mount}"
                    evidence.text = snapshot.evidence
                    logs.text = snapshot.log.ifBlank { "暂无相关日志。" }
                    report = "sysui修复 1.4\n检查时间：$checkedAt\n${snapshot.title}\n${snapshot.detail}\n" +
                        "${injection.text}\n${mount.text}\n${snapshot.evidence}\n\n${snapshot.log}"
                    refresh.isEnabled = true
                    refresh.text = "刷新状态"
                }
            }
        }
    }

    override fun onStop() {
        generation++
        task?.cancel(true)
        if (::refresh.isInitialized) {
            refresh.isEnabled = true
            refresh.text = "检查状态"
            if (status.text == "正在读取") {
                status.text = "读取已取消"
                detail.text = "返回后点击检查状态，重新读取本次开机结果。"
                injection.text = "注入：未确认"
                mount.text = "挂载：未确认"
            }
        }
        super.onStop()
    }

    override fun onDestroy() {
        task?.cancel(true)
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun text(value: String, size: Int, color: Int = 0xffe6ebf2.toInt()) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        setLineSpacing(dp(3).toFloat(), 1f)
        setPadding(0, dp(3), 0, dp(3))
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
}

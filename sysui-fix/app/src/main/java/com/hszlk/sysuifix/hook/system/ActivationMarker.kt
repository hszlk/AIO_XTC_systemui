package com.hszlk.sysuifix.hook.system

import android.os.Process
import android.os.SystemClock
import com.hszlk.sysuifix.util.Logger
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

object ActivationMarker {
    private const val DIR = "/data/system/xtc_sysui_fix"
    private const val PROOF = "$DIR/active"
    private const val INJECTED = "$DIR/injected"
    private const val READY = "$DIR/mount-ready"
    private const val VERSION = 3
    private const val WAIT_MS = 8000L

    fun remove() {
        try { File(PROOF).delete() } catch (_: Exception) { }
    }

    fun reset() {
        remove()
        try { File(INJECTED).delete() } catch (_: Exception) { }
    }

    private fun commit(path: String, content: String) {
        val temporary = File("$path.tmp")
        FileOutputStream(temporary).use {
            it.write(content.toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
        check(temporary.renameTo(File(path))) { "Cannot commit $path" }
    }

    fun publishAndAwaitMount(modulePath: String) {
        try {
            val bootId = File("/proc/sys/kernel/random/boot_id").readText().trim()
            require(bootId.matches(Regex("[0-9a-fA-F-]{36}")))
            val digest = MessageDigest.getInstance("SHA-256")
            File(modulePath).inputStream().use { input ->
                val bytes = ByteArray(16384)
                while (true) {
                    val count = input.read(bytes)
                    if (count < 0) break
                    digest.update(bytes, 0, count)
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            val pid = Process.myPid()
            val deadline = SystemClock.elapsedRealtime() + WAIT_MS
            val content = "version=$VERSION\nboot_id=$bootId\npid=$pid\nmodule_sha256=$sha\n" +
                    "hooks=verifySignatures,compareSignatures,keySet\ndeadline_ms=$deadline\n"
            val directory = File(DIR)
            if (!directory.isDirectory) check(directory.mkdirs())
            // Diagnostic registration evidence survives a failed mount handshake.
            // The shell gate only accepts active, never this persistent marker.
            try {
                commit(INJECTED, content)
            } catch (error: Exception) {
                Logger.e("Cannot retain injection diagnostics", error)
            }
            commit(PROOF, content)
            Logger.i("Compatibility hooks registered for boot=$bootId pid=$pid")

            while (SystemClock.elapsedRealtime() < deadline) {
                val ready = try { File(READY).readLines().toSet() } catch (_: Exception) { emptySet<String>() }
                if ("boot_id=$bootId" in ready && "pid=$pid" in ready
                        && "module_sha256=$sha" in ready) {
                    val acknowledgement = File("$DIR/mount-accepted.tmp")
                    FileOutputStream(acknowledgement).use {
                        it.write(content.toByteArray(Charsets.UTF_8))
                        it.fd.sync()
                    }
                    check(acknowledgement.renameTo(File("$DIR/mount-accepted")))
                    Logger.i("SystemUI mount confirmed before package scan")
                    return
                }
                Thread.sleep(40L)
            }
            remove()
            Logger.e("Mount handshake timed out, keeping the current SystemUI")
        } catch (error: Exception) {
            remove()
            Logger.e("Cannot publish compatibility hook proof", error)
        }
    }
}

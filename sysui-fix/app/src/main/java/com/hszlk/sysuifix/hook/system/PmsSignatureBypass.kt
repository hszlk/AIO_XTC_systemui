package com.hszlk.sysuifix.hook.system

import android.content.pm.PackageManager
import android.content.pm.Signature
import com.hszlk.sysuifix.util.Logger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.security.MessageDigest

/** Signature compatibility for the project's SystemUI on its supported watch ROMs. */
object PmsSignatureBypass {
    private const val TARGET_PACKAGE = "com.android.systemui"
    private const val OUR_CERT =
        "9fbe8ad68be555d0429653e0a8c858a7e93c2e6de94eb05ede03b577902986b0"

    fun install(lpparam: XC_LoadPackage.LoadPackageParam): Boolean {
        val installed = mutableListOf<XC_MethodHook.Unhook>()
        try {
            val utils = XposedHelpers.findClass(
                "com.android.server.pm.PackageManagerServiceUtils", lpparam.classLoader)
            val verify = XposedBridge.hookAllMethods(utils, "verifySignatures", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val target = param.args.firstOrNull() ?: return
                    val name = try {
                        XposedHelpers.getObjectField(target, "name") as? String
                    } catch (_: Throwable) {
                        try { XposedHelpers.callMethod(target, "getPackageName") as? String }
                        catch (_: Throwable) { null }
                    }
                    if (name != TARGET_PACKAGE) return
                    param.result = true
                }
            })
            installed.addAll(verify)
            check(verify.isNotEmpty()) { "verifySignatures is unavailable" }

            val compare = XposedBridge.hookAllMethods(utils, "compareSignatures", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val first = param.args.getOrNull(0) as? Array<*>
                    val second = param.args.getOrNull(1) as? Array<*>
                    if (usesProjectCertificate(first) || usesProjectCertificate(second)) {
                        param.result = PackageManager.SIGNATURE_MATCH
                    }
                }
            })
            installed.addAll(compare)
            check(compare.isNotEmpty()) { "compareSignatures is unavailable" }
            return true
        } catch (error: Throwable) {
            for (hook in installed) {
                try { hook.unhook() } catch (_: Throwable) { }
            }
            Logger.e("Cannot register SystemUI signature compatibility hooks", error)
            return false
        }
    }

    private fun usesProjectCertificate(signatures: Array<*>?): Boolean {
        if (signatures == null) return false
        for (entry in signatures) {
            val signature = entry as? Signature ?: continue
            try {
                val hash = MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                val hex = hash.joinToString("") { "%02x".format(it) }
                if (hex == OUR_CERT) return true
            } catch (error: Exception) {
                Logger.e("Cannot read signing certificate", error)
            }
        }
        return false
    }
}

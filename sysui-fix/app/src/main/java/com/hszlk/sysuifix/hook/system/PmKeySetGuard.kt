package com.hszlk.sysuifix.hook.system

import com.hszlk.sysuifix.util.Logger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * 安装/卸载崩溃守卫。
 *
 * 修复目标(Android 11 实测崩溃):
 *   *** FATAL EXCEPTION IN SYSTEM PROCESS: PackageManager
 *   java.lang.NullPointerException: pkg name: xxx does not have a corresponding entry in mPackages.
 *       at com.android.server.pm.KeySetManagerService.removeAppKeySetDataLPw(KeySetManagerService.java:577)
 *       at com.android.server.pm.PackageManagerService.commitReconciledScanResultLocked(...)
 *       at com.android.server.pm.PackageManagerService.commitPackagesLocked(...)
 *       at com.android.server.pm.PackageManagerService.installPackagesLI(...)
 *
 * 成因:安装请求按「替换旧包」处理,提交阶段要求先清理旧包的 KeySet 数据,
 * 但此时该包的 PackageSetting 已经不在 Settings.mPackages 里
 * (典型场景:第三方安装器「先卸载旧版、再装新版」的并发竞态,或上次崩溃遗留的脏状态)。
 * 旧版 AOSP 此处直接抛 NPE → system_server 崩溃 → 整机软重启,表现为「装 APK 就重启」。
 *
 * 修复策略:与上游新版本的判空保护对齐 —— 目标包不存在时跳过清理并记录日志,
 * 让安装流程继续完成,不再抛异常。
 */
object PmKeySetGuard {

    private const val TAG = "PmKeySetGuard"
    private const val KSM = "com.android.server.pm.KeySetManagerService"

    fun install(lpparam: XC_LoadPackage.LoadPackageParam): Boolean {
        try {
            val ksmCls = XposedHelpers.findClass(KSM, lpparam.classLoader)

            val hooks = XposedBridge.hookAllMethods(ksmCls, "removeAppKeySetDataLPw", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        // 只处理 (String packageName) 这个重载;(PackageSetting) 重载不会以同样方式抛 NPE
                        val pkgName = param.args.getOrNull(0) as? String ?: return
                        if (!isPackageMissing(param.thisObject, pkgName)) return

                        // 原方法此时必然抛 NPE:目标包已不存在,无 KeySet 数据可清理,直接跳过
                        param.result = null
                        Logger.i(
                            "$TAG: 拦截 removeAppKeySetDataLPw($pkgName):包已不在 mPackages 中" +
                                "(卸载/安装竞态或脏状态),跳过清理以避免 system_server 崩溃"
                        )
                    } catch (t: Throwable) {
                        Logger.e("$TAG: 处理 removeAppKeySetDataLPw 时出错", t)
                    }
                }
            })

            check(hooks.isNotEmpty()) { "KeySet cleanup method is missing" }
            Logger.i("$TAG: 已安装,目标 = $KSM.removeAppKeySetDataLPw")
            return true
        } catch (t: Throwable) {
            Logger.e("$TAG: 安装失败 ${t.javaClass.simpleName}", t)
            return false
        }
    }

    /**
     * 判断该包是否已从 PackageSettings 映射中移除。
     * 按优先级尝试多种字段布局,全部失败时保守返回 false(维持原行为,不做跳过)。
     */
    private fun isPackageMissing(ksm: Any?, pkgName: String): Boolean {
        if (ksm == null) return false

        // 1) KSM 自身持有的 mPackages(与错误信息中的 mPackages 对应)
        try {
            val direct = XposedHelpers.getObjectField(ksm, "mPackages") as? Map<*, *>
            if (direct != null) return !direct.containsKey(pkgName)
        } catch (_: Throwable) {
        }

        // 2) KSM -> mSettings -> mPackages(另一类字段布局)
        try {
            val settings = XposedHelpers.getObjectField(ksm, "mSettings")
            val packages = XposedHelpers.getObjectField(settings, "mPackages") as? Map<*, *>
            if (packages != null) return !packages.containsKey(pkgName)
        } catch (_: Throwable) {
        }

        return false
    }
}

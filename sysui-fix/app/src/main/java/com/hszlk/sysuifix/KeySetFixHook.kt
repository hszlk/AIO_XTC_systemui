package com.hszlk.sysuifix

import com.hszlk.sysuifix.hook.system.ActivationMarker
import com.hszlk.sysuifix.hook.system.PmKeySetGuard
import com.hszlk.sysuifix.hook.system.PmsSignatureBypass
import com.hszlk.sysuifix.util.Logger
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.callbacks.XC_LoadPackage

class KeySetFixHook : IXposedHookLoadPackage, IXposedHookZygoteInit {
    private var modulePath = ""

    override fun initZygote(startupParam: IXposedHookZygoteInit.StartupParam) {
        modulePath = startupParam.modulePath
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != "android"
                || (lpparam.processName != "system" && lpparam.processName != "android")) return

        ActivationMarker.reset()
        val signatures = PmsSignatureBypass.install(lpparam)
        val keySet = PmKeySetGuard.install(lpparam)
        if (!signatures || !keySet) {
            Logger.e("SystemUI compatibility hooks are incomplete")
            return
        }
        ActivationMarker.publishAndAwaitMount(modulePath)
    }
}

# sysui修复 1.4

配套 LSPosed 应用，包名 `com.hszlk.sysuifix`，versionCode 5 / versionName 1.4。
W4 不安装此应用；W5 的当前模块脚本负责安装、配置系统框架作用域和启动门控。

应用保留 KeySet 异常兼容、SystemUI 签名兼容 Hook，并提供本次启动的注入状态与
日志界面。状态采集需要 root 只读授权，检查 boot ID、system_server PID、APK
哈希及挂载握手；旧证明不能代表本次成功。退出界面取消采集，无后台轮询。

1.4 修复启动脚本误调用不存在的 `/vendor/bin/cat`、`rm`：核心工具显式使用
`/data/adb/magisk/busybox`，Android 工具使用绝对路径。独立 `injected` 证明仅供
诊断，挂载仍核对临时 `active`；挂载失败不会被通用的“需要重启”状态覆盖。
脚本仍依赖该 BusyBox 路径，保留工具不等于所有 root 框架下挂载已验收。

## 构建

需要 JDK 21、Android SDK 34 和 Gradle 8.9。把原有本地签名文件放到
`app/debug.keystore`，不要入库；SDK 位置通过 `ANDROID_HOME` 或忽略的
`local.properties` 指定。

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug
```

输出 `app/build/outputs/apk/debug/app-debug.apk`。原有安装需要同一证书；
打包器会核对 SystemUI 与配套 APK 的证书、包名和版本。

## 制作模块

先在仓库根构建 SystemUI APK，并准备 `inputs/module-template-v157.zip`，再执行：

```powershell
python sysui-fix/tools/build_mod.py --version 177 --systemui outputs/XTCSystemUI-v177.apk
```

默认输出 `outputs/XTCSystemUI-v177.zip`，也可通过 `--output` 指定路径。
打包器读取此目录的五份 `module/*.sh`、配套 APK 及 `LspActivate.java`，重新生成
激活 DEX，过滤模板里的 services.jar。模板和签名私钥不包含在仓库中。

W5 每次启动需要本次证明才能放行。更新配套 APK 不会更新已刷入的脚本；
脚本更新需要刷完整模块再重启。W5 1.4 的实际重启验收仍待完成。

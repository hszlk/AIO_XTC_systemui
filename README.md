# XTCSystemUI

面向 XTC W4（Android 8.1 / SDK 27）与 W5（Android 11 / SDK 30）的 SystemUI，
包名 `com.android.systemui`。两代共用 APK，保留各自的手势和设备兼容路径。

当前同步为 v176 工作区源码，配套应用为 **sysui修复 1.4**。SystemUI APK 本体从
v173 起未变；v174–v176 更新了安装器和配套应用。最近 v177 复编与 v173 APK
逐字节一致，详见 [当前状态](docs/CURRENT.md)。

现有功能包括玻璃、谷歌、原厂三种面板模式，流光 RGB 色散，亮度/音量液态水面与
传感器反馈，快捷应用与音乐控件，以及滑动、隐藏面板后的缓存和监听优化。

## 目录

| 路径 | 内容 |
| --- | --- |
| `src/main/java/` | 当前 116 个 SystemUI Java 文件 |
| `src/compile-stubs/` | 5 个隐藏 API 编译桩源码 |
| `config/` | 实际参与补丁编译的类清单、R8 规则 |
| `tests/` | 玻璃折射、水面波浪等回归检查 |
| `build.ps1`、`tools/apk-pack.ps1` | 当前 APK 构建、对齐和签名流程 |
| `inputs/` | 本地输入清单与哈希；二进制自行放置 |
| `sysui-fix/` | 配套 LSPosed 源码、模块脚本和当前打包器 |
| `analysis/`、`rebuild/`、`dist/` | 保留的历史资料、脚本和早期产物 |

旧版说明保存在 [README-v82.md](docs/archive/README-v82.md)，开发先读 [AGENTS.md](AGENTS.md)。

## SystemUI 构建

这不是 Gradle 全量源码工程。当前流程以本地保存的 v148 APK 资源和基础 JAR 为
输入，重新编译 `config/patch-classes.txt` 中的顶层类，再生成 DEX 写回 APK。
其余类继续使用基础 JAR；资源与 Manifest 保持输入版本。

需要 PowerShell 7、完整 JDK、Python 3.10+，以及 Android SDK：
`platforms;android-30`、`build-tools;30.0.3` 和 `build-tools;36.0.0`。
先按 [inputs/README.md](inputs/README.md) 准备本地输入，再执行：

```powershell
.\build.ps1 -Version 177 `
  -AndroidSdk "$env:LOCALAPPDATA\Android\Sdk" `
  -JavaHome "C:\path\to\jdk" `
  -Keystore "C:\private\XTCSystemUI.keystore"
```

脚本提示输入签名口令，也支持当前进程的 `XTC_KEYSTORE_PASSWORD`。输出为
`outputs/XTCSystemUI-v177.apk`；版本参数控制文件名，不改写原 Manifest 的版本。
原签名不匹配时构建会失败。私钥、厂商输入、SDK 本地配置和生成缓存不入库。

构建内运行玻璃回归。水面求解可单独检查：

```powershell
New-Item -ItemType Directory -Force outputs/water-tests | Out-Null
& "C:\path\to\jdk\bin\javac.exe" --release 8 -d outputs/water-tests `
  src/main/java/com/android/systemui/qs/WaterWaves.java tests/WaterWavesTest.java
& "C:\path\to\jdk\bin\java.exe" -cp outputs/water-tests com.android.systemui.qs.WaterWavesTest
```

## 配套应用和模块

[sysui-fix/README.md](sysui-fix/README.md) 说明配套应用和模块构建。配套应用使用
JDK 21、Gradle 8.9；SystemUI 本体仍使用根目录 PowerShell 构建。

W4 跳过配套 LSPosed 应用；W5 使用本次开机证明与挂载握手，失败时保留原系统界面。
当前打包器排除 services.jar。模块模板和两套原签名私钥需要保存在本地。

构建和桌面测试通过不等于实机验收。W4/W5、热更/重启、渲染与功耗需分别验证。

## 许可证

沿用仓库的 **AGPL-3.0**，见 [LICENSE](LICENSE)。

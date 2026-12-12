"""Rebuild a versioned Magisk package with the sysuifix auto-configuration module."""
from argparse import ArgumentParser
from copy import copy
from hashlib import sha1, sha256
from pathlib import Path
from tempfile import NamedTemporaryFile, TemporaryDirectory
from subprocess import run
import os
import re
import struct
import zlib
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parents[1]
SCRIPTS = ("customize.sh", "post-fs-data.sh", "service.sh", "boot-gate.sh", "lsp-common.sh")
APK_ENTRY = "system/priv-app/XTCSystemUI/XTCSystemUI.apk"


def excluded_entry(name):
    return name.startswith("jars/") or name.endswith("/services.jar")

SYSTEMUI_HASH = "b27b40a639d1599b1e2f3eaca2a0b972cfa89a086c2a821988d659e8dd5ac6a0"
SYSTEMUI_CERT = "9fbe8ad68be555d0429653e0a8c858a7e93c2e6de94eb05ede03b577902986b0"
LSP_CERT = "960ee686cd469cb3dde92f11e5802ca9aa79e8df0d919b5d74177b2231ea7db8"
REQUIRED = {
    APK_ENTRY, "META-INF/com/google/android/update-binary",
    "META-INF/com/google/android/updater-script", "module.prop", "version.txt", "known-apks.txt",
    "system/priv-app/XTCSystemUI/lib/arm/libmmkv.so",
    "system/priv-app/XTCSystemUI/lib/arm/libxtcSecurity.so",
    "system/priv-app/XTCSystemUI/oat/arm/XTCSystemUI.odex",
    "system/priv-app/XTCSystemUI/oat/arm/XTCSystemUI.vdex",
    "system/etc/permissions/android.software.xtc.screenrecordaudio.xml",
    "system/etc/selinux/plat_seapp_contexts", "system/bin/screenrecord",
    "system/lib/libaudiopolicyenginedefault.so", "system/lib/libaudiopolicymanagerdefault.so",
}


def command(args):
    result = run([str(arg) for arg in args], capture_output=True, encoding="utf-8", errors="replace")
    if result.returncode:
        raise ValueError("Tool failed: " + str(args[0]) + "\n" + result.stdout + result.stderr)
    return result.stdout


def sdk_path():
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        sdk = str(Path(os.environ["LOCALAPPDATA"]) / "Android/Sdk")
    return Path(sdk)


def verify_apk(path, package_name, version_code, certificate):
    sdk = sdk_path()
    tools = sdk / "build-tools/34.0.0"
    with ZipFile(path) as archive:
        if archive.testzip() is not None or len(archive.namelist()) != len(set(archive.namelist())):
            raise ValueError("APK integrity check failed: " + str(path))
        if package_name == "com.hszlk.sysuifix":
            if archive.read("assets/xposed_init").strip() != b"com.hszlk.sysuifix.KeySetFixHook":
                raise ValueError("LSPosed entry point does not match")
    info = command([tools / "aapt.exe", "dump", "badging", path])
    match = re.search(r"^package: name='([^']+)' versionCode='([^']+)'", info, re.MULTILINE)
    if not match or match.groups() != (package_name, str(version_code)):
        raise ValueError("Incorrect APK package or version: " + str(path))
    verification = command(["java", "-jar", tools / "lib/apksigner.jar",
                            "verify", "--print-certs", path])
    match = re.search(r"^Signer #1 certificate SHA-256 digest: (\w+)$",
                      verification, re.MULTILINE)
    if not match or match.group(1) != certificate:
        raise ValueError("APK signing certificate does not match: " + str(path))


def compile_activation():
    sdk = sdk_path()
    output = ROOT / "out/lspact-v3/dex/classes.dex"
    output.parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=ROOT / "out", prefix="activation-") as temporary:
        work = Path(temporary)
        classes = work / "classes"
        dex = work / "dex"
        classes.mkdir()
        dex.mkdir()
        android = sdk / "platforms/android-30/android.jar"
        command(["javac", "--release", "8", "-encoding", "UTF-8", "-cp", android,
                 "-d", classes, ROOT / "tools/LspActivate.java"])
        command(["java", "-cp", sdk / "build-tools/36.0.0/lib/d8.jar",
                 "com.android.tools.r8.D8", "--min-api", "27", "--lib", android,
                 "--output", dex, *classes.glob("*.class")])
        data = (dex / "classes.dex").read_bytes()
        if len(data) < 112 or data[:8] not in (b"dex\n035\0", b"dex\n037\0", b"dex\n038\0"):
            raise ValueError("Activation DEX header is invalid")
        if struct.unpack_from("<I", data, 32)[0] != len(data):
            raise ValueError("Activation DEX is truncated")
        if struct.unpack_from("<I", data, 8)[0] != (zlib.adler32(data[12:]) & 0xffffffff):
            raise ValueError("Activation DEX checksum does not match")
        if data[12:32] != sha1(data[32:]).digest() or b"LLspActivate;" not in data:
            raise ValueError("Activation DEX signature or entry is invalid")
        output.write_bytes(data)
        return data


def verify_template(archive):
    names = archive.namelist()
    if len(names) != len(set(names)) or archive.testzip() is not None:
        raise ValueError("Template ZIP integrity check failed")
    if not REQUIRED <= set(names):
        raise ValueError("Template is missing required entries: " + str(sorted(REQUIRED - set(names))))
    for name in REQUIRED:
        if not archive.read(name):
            raise ValueError("Template entry is empty: " + name)
    props = dict(line.split("=", 1) for line in archive.read("module.prop").decode("utf-8").splitlines()
                 if "=" in line)
    if any(props.get(k) != v for k, v in
           {"id": "XTCSystemUI_hszlk", "name": "XTCSystemUI", "version": "v157",
            "versionCode": "157"}.items()):
        raise ValueError("Expected the original v157 template metadata")
    if archive.read("version.txt").strip() != b"v157":
        raise ValueError("Template version.txt does not match")
    return props


def package(template, systemui, output, version=159, expected_hash=None):
    if not isinstance(version, int) or not 157 <= version <= 2147483647:
        raise ValueError("Module version must be an integer from 157 to 2147483647")
    systemui_bytes = systemui.read_bytes()
    digest = sha256(systemui_bytes).hexdigest()
    # Keep the original three-argument call pinned to its verified v159 APK.
    # New versions still have package/certificate checks, and callers may pin
    # the input to the digest emitted by the SystemUI build.
    if expected_hash is None and version == 159:
        expected_hash = SYSTEMUI_HASH
    if expected_hash is not None:
        expected_hash = expected_hash.lower()
        if not re.fullmatch(r"[0-9a-f]{64}", expected_hash):
            raise ValueError("Expected APK hash must be a SHA-256 digest")
        if digest != expected_hash:
            raise ValueError("SystemUI APK does not match the expected SHA-256 digest")
    lsp_path = ROOT / "app/build/outputs/apk/debug/app-debug.apk"
    verify_apk(systemui, "com.android.systemui", 18000, SYSTEMUI_CERT)
    verify_apk(lsp_path, "com.hszlk.sysuifix", 5, LSP_CERT)
    lsp = lsp_path.read_bytes()
    activate = compile_activation()
    with ZipFile(template) as base:
        props = verify_template(base)
        known = base.read("known-apks.txt").decode("ascii").splitlines()
        known.append(SYSTEMUI_HASH)
        known.append("79eaf6268efe7108458cc84999744326612d0281144426ae172f5b6189f3a5ee")
        known.append("f1b04c557863dd02f87feac0d059139da651bfe8dee69187b46835b3ca97b1e1")
        known.append("d085588a39f96c2d9b816dfe856926063c696ed4de9ada24561367b3ce101a89")
        known.append("618caed731f0202e0ad8058136d8179b8f8ba69edee43a84fd21dfee56bd3af3")
        known.append("e05db762b0b65420c441fd9dad075207314c66a97edf60bdfb66e2f2f8294ded")
        known.append("28acd70a58e384a3065c0892888374345d9927e5aabb933d8d335f84f424b403")
        known.append("b36ae125852143311dac046fd633b7042d201f1cb5570fced39c85511ed43117")
        known.append("7e82b3675d773014552a4f8099e1e2b409b855e16f24d072c100b43f9e8ee068")
        known.append("444a47fce539854cbcd9ca19f4427d1b5ba45e174769b37250954566b85367dd")
        known.append("f7ee2a692c8e803ab412b1f82d6c92ed4c2e5aedb2cc17636a65a88136f732ee")
        known.append("ab6445e4ec9ad6af5f7a06d047b82b3a5db3e18b0f7aa345a41e40ed7e3a921e")
        known.append("3ff98c78a104de682f078579c4f25e745d80e21fe456ddc1f76f3847ffde6b4a")
        known.append("84ac70cd6793ae96cc3456b8e3bcca850b79dbbdad26cd6a6b1a38ad57176593")
        known.append("3cc544cd7774b0e350874c86f21ff19dab4bd031afbaf7a7ed313b4686cad3cf")
        known.append(digest)
        props.update(version=f"v{version}", versionCode=str(version))
        prop = "".join(key + "=" + value + "\n" for key, value in props.items())
        changes = {
            APK_ENTRY: systemui_bytes,
            "module.prop": prop.encode("utf-8"),
            "version.txt": f"v{version}\n".encode("ascii"),
            "known-apks.txt": ("\n".join(dict.fromkeys(known)) + "\n").encode("ascii"),
            "systemui.sha256": (digest + "\n").encode("ascii"),
            "sysuifix.apk": lsp,
            "lsp_activate.dex": activate,
        }
        for name in SCRIPTS:
            changes[name] = (ROOT / "module" / name).read_bytes()
            if b"\r" in changes[name]:
                raise ValueError("Shell script has CRLF: " + name)
        ui_note = (
            "v176 修复 W5 启动脚本误调用 /vendor/bin 工具导致的挂载握手超时，核心工具改用固定 Magisk BusyBox。\n"
            "sysui修复 1.4 将 Hook 注册证明与临时挂载证明分开，挂载失败仍可显示本次注入结果；失败状态不再被需要重启覆盖。\n"
            "仍仅凭本次开机完整 active 证明放行挂载，保留 pending 及回退。SystemUI APK 与 v173 相同。\n"
            if version >= 176 else
            "v175 更新 sysui修复 1.3，增加可打开的注入状态与日志界面，支持手动刷新、选择和复制日志。\n"
            "分别核对本次开机的注入证明和挂载握手；旧证明、版本不符、读取不完整或模块禁用时不显示成功。\n"
            "保留 v174 目录、自动配置与挂载门控，SystemUI APK 与 v173 相同；W5 本版重启与 UI 仍待实机验收。\n"
            if version >= 175 else
            "v174 调整安装后的模块目录：SystemUI、lib 和配套 oat 统一保留在 system/priv-app/XTCSystemUI/，不再迁往 payload。\n"
            "W5 验证通过前 APK 使用 .pending 后缀，每次启动先隐藏，验证后恢复并挂载；失败则隐藏回退。\n"
            "激活工具使用独立临时目录并清理运行缓存，不在模块根目录生成 oat。SystemUI APK 与 v173 相同。\n"
            if version >= 174 else
            "v173 首次选择原厂模式时显示退出方法，5 秒后自动关闭，之后不再重复提示。\n"
            "长按亮度条左侧的自动亮度图标打开设置，再选择玻璃或谷歌即可退出原厂模式。\n"
            "保留 v172 玻璃滑动优化。W4 已热更启动，提示交互仍待实机验收；W5 未实测。\n"
            if version >= 173 else
            "v172 优化滑动时的玻璃取样：内部 RGB 快速路径、相同坐标合并取色，并保留邻近一屏的 W4 缓存，减少滑回时重建。\n"
            "保留柔和形变、流光色散及液态波浪；减少不透明按钮重绘和水面重复计算。\n"
            "编译、逐像素一致性、波浪回归及包校验通过；未实测本版帧率、内存或功耗。\n"
            if version >= 172 else
            "v171 亮度与音量水面加入左右传播、撞壁反弹和阻尼衰减；轻晃小波、强晃大波，静止时仅保留极小起伏。\n"
            "上下调节、页面移动及水位突然增减会激起冲击波；保留姿态倾斜和原版小球点击。\n"
            "编译、波浪/传感器模拟及包校验通过；v171 尚待实机效果验收。\n"
            if version >= 171 else
            "v170 亮度和音量使用连续水面动画，仅在可见、亮屏、非满空水位时运行。\n"
            "W4 已热更运行，尚未完成水面视觉与物理晃动验收。\n"
            if version == 170 else
            "v169 亮度条采用杯中水面，随加速度与陀螺仪姿态产生倾斜和衰减波浪；小球及其点击反馈恢复原版。\n"
            "传感器仅在亮度条可见、亮屏且处于中间水位时启用，缺少陀螺仪可退回加速度计。构建与模拟检查通过，尚待实机验收。\n"
            if version == 169 else
            "v168 撤回触摸水滴，改为小球与亮度条的杯中水面填充：静态弯月面，数值变化时短暂晃动。\n"
            "从 v166 备份恢复玻璃基线并保留流光渲染优化。编译、色散数值与包校验通过；v168 尚待实机验收。\n"
            if version == 168 else
            "v167 新增默认关闭的液态测试，仅用于小球与亮度条；采用 HTML 的球面折射、RGB 分色和弹簧反馈。\n"
            "流光保留柔和形变与 exe 色散，合并同帧更新并减少重复遮罩绘制。Z10/ND03 已热更验证；W4 与重启场景未验收。\n"
            if version == 167 else
            "v166 流光使用柔和玻璃形变，仅增加 GlassMirror.exe 的 RGB 分色取样；已在 Z10/ND03 热更查看效果。\n"
            if version == 166 else
            "v165 将流光折射与采样恢复至 v159 前版本，仅音乐卡片直角单独处理边缘冲突。\n"
            "保留谷歌热点图标和后台缓存/轮询优化。已通过旧版数值对比、回归、签名与资源校验；未实机验收。\n"
            if version == 165 else
            "v164 修复流光轮廓折射、谷歌热点图标，并清理窗口隐藏时的缓存与轮询。\n"
            "已完成编译、数值回归、原签名与资源一致性校验；v164 尚未实机验收，内存不作达标承诺。\n"
            if version == 164 else
            "v163 已在 Z10/ND03 热更验证展开、收起与缓存清理，未做 v163 重启验证。\n"
            "W5 收起后的 PSS 观察范围约 25–35 MiB，未达到 20 MiB；W4 内存和功耗仍待实测。\n"
            if version == 163 else
            "本版包含谷歌风格界面模式，已完成编译与包校验；本版界面尚未实机验收。\n"
            if version >= 160 else "界面效果仍需按目标机型验收。\n"
        )
        changes["INSTALL.txt"] = (
            f"XTCSystemUI v{version}\n\n"
            "W4 使用原来的 SystemUI 挂载方式，跳过 LSPosed APK 和配置组件。\n"
            "W5 自动安装 sysuifix 1.4 并配置 LSPosed 系统框架作用域。\n"
            "首次刷入后请重启。如果 boot-status 为 reboot_required，"
            "再重启一次让 LSPosed 读取配置。\n"
            "W5 仅当本次 system_server 已注册三项兼容 Hook 后挂载 SystemUI。"
            "失败时记录 boot-status 并保留当前系统界面。\n"
            "激活证明 /data/system/xtc_sysui_fix/active\n"
            "挂载确认 /data/system/xtc_sysui_fix/mount-ready\n"
            "配置结果 /data/adb/modules/XTCSystemUI_hszlk/lsp-configured\n"
            "状态 /data/adb/modules/XTCSystemUI_hszlk/boot-status\n"
            "LSP APK 单独位于包根 sysuifix.apk。\n"
            "SystemUI 及配套 oat 位于 system/priv-app/XTCSystemUI/；W5 待验证时 APK 后缀为 .apk.pending。\n"
            "v159 已在 Z10/ND03 完成全新安装、自动配置、重启激活及挂载验证。\n"
            + ui_note
        ).encode("utf-8")
        output.parent.mkdir(parents=True, exist_ok=True)
        with NamedTemporaryFile(dir=output.parent, suffix=".zip", delete=False) as temp:
            stage = Path(temp.name)
        try:
            with ZipFile(stage, "w", ZIP_DEFLATED, compresslevel=6) as result:
                for info in base.infolist():
                    name = info.filename
                    if excluded_entry(name):
                        continue
                    result.writestr(copy(info), changes.get(name, base.read(name)))
                for name in sorted(changes.keys() - set(base.namelist())):
                    info = ZipInfo(name)
                    info.create_system = 3
                    mode = 0o100755 if name.endswith(".sh") else 0o100644
                    info.external_attr = mode << 16
                    result.writestr(info, changes[name], compress_type=ZIP_DEFLATED)
            with ZipFile(stage) as result:
                if result.testzip() is not None or len(result.namelist()) != len(set(result.namelist())):
                    raise ValueError("ZIP integrity or duplicate entry failure")
                expected_names = {name for name in base.namelist() if not excluded_entry(name)} | changes.keys()
                if set(result.namelist()) != expected_names:
                    raise ValueError("Module entry list does not match the LSP package")
                if any(excluded_entry(name) for name in result.namelist()):
                    raise ValueError("Legacy services.jar payload remains in the LSP package")
                for name in result.namelist():
                    expected = changes[name] if name in changes else base.read(name)
                    if result.read(name) != expected:
                        raise ValueError("Package payload mismatch: " + name)
            stage.replace(output)
        finally:
            stage.unlink(missing_ok=True)
    print(output)
    print("SHA-256", sha256(output.read_bytes()).hexdigest())
    print("LSPosed APK SHA-256", sha256(lsp).hexdigest())
    print("SystemUI APK SHA-256", digest)


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--template", type=Path, required=True)
    parser.add_argument("--systemui", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--version", type=int, default=159)
    parser.add_argument("--expected-systemui-sha256")
    args = parser.parse_args()
    package(args.template, args.systemui, args.output, args.version, args.expected_systemui_sha256)

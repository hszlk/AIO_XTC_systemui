#!/system/bin/sh
SKIPUNZIP=1

SDK=$(getprop ro.build.version.sdk)
case "$SDK" in ''|*[!0-9]*) abort "! 无法读取系统 SDK" ;; esac
BB=/data/adb/magisk/busybox
ROOT=/data/adb/modules
ID=XTCSystemUI_hszlk
APP=system/priv-app/XTCSystemUI
APK=$APP/XTCSystemUI.apk
OAT=$APP/oat
RECORD_FEATURE=system/etc/permissions/android.software.xtc.screenrecordaudio.xml
LIVE=/$APK
META=META-INF/com/google/android
NEW=$MODPATH/$APK
unzip -o "$ZIPFILE" module.prop version.txt known-apks.txt post-fs-data.sh "$APP/*" "$META/*" \
  'system/etc/permissions/*' -d "$MODPATH" >/dev/null || abort "! 通用组件解压失败"
for f in "$APK" "$APP/lib/arm/libmmkv.so" "$APP/lib/arm/libxtcSecurity.so" \
  "$OAT/arm/XTCSystemUI.odex" "$OAT/arm/XTCSystemUI.vdex" \
  "$META/update-binary" "$META/updater-script" "$RECORD_FEATURE" known-apks.txt post-fs-data.sh; do
  [ -s "$MODPATH/$f" ] || abort "! 安装包缺少 $f"
done
if [ "$SDK" -ge 30 ]; then
  unzip -o "$ZIPFILE" sysuifix.apk lsp_activate.dex lsp-common.sh service.sh boot-gate.sh systemui.sha256 \
    'system/bin/*' 'system/etc/selinux/*' 'system/lib/*' \
    -d "$MODPATH" >/dev/null || abort "! W5 挂载文件解压失败"
  # Keep APK, native libraries and oat together in the standard app directory.
  # The pending extension prevents Magisk/PMS from loading the APK before proof.
  mv "$MODPATH/$APK" "$MODPATH/$APK.pending" || abort "! SystemUI 待激活暂存失败"
  for f in sysuifix.apk lsp_activate.dex boot-gate.sh lsp-common.sh service.sh systemui.sha256 \
    system/bin/screenrecord system/etc/selinux/plat_seapp_contexts \
    system/lib/libaudiopolicyenginedefault.so system/lib/libaudiopolicymanagerdefault.so; do
    [ -s "$MODPATH/$f" ] || abort "! 缺少 W5 组件 $f"
  done
fi
set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/post-fs-data.sh" 0 0 0755
if [ "$SDK" -ge 30 ]; then
  for script in service.sh boot-gate.sh; do
    set_perm "$MODPATH/$script" 0 0 0755
  done
  set_perm "$MODPATH/system/bin/screenrecord" 0 0 0755
  chcon -R u:object_r:system_file:s0 "$MODPATH/$APP" 2>/dev/null
fi

created_markers=
unlocked_dirs=
cancel_update() {
  local d
  for d in $created_markers; do rm -f "$d/disable"; done
  for d in $unlocked_dirs; do "$BB" chattr +i "$d"; done
  abort "$1"
}
disable_module() {
  local d="$1" flags
  [ -d "$d" ] || return 0
  [ ! -L "$d" ] && [ ! -L "$d/disable" ] || return 1
  flags=$("$BB" lsattr -d "$d" 2>/dev/null)
  case "${flags%% *}" in *i*)
    "$BB" chattr -i "$d" || return 1
    unlocked_dirs="$unlocked_dirs $d" ;;
  esac
  if [ ! -f "$d/disable" ]; then
    touch "$d/disable" || return 1
    created_markers="$created_markers $d"
  fi
  ui_print "- 已禁用 ${d##*/}"
}

reverted_update=false
revert_systemui_update() {
  local pkg=com.android.systemui paths result
  [ "${BOOTMODE:-false}" = true ] || return 0
  paths=$(pm path "$pkg" 2>/dev/null) || return 0
  case "$paths" in package:/data/app/*) ;; *) return 0 ;; esac
  [ -s "$LIVE" ] &&
    pm list packages -s "$pkg" 2>/dev/null | grep -Fxq "package:$pkg" ||
    cancel_update "! SystemUI 位于 /data/app，但无法确认预装版本，未执行卸载"

  # Do not pass --user: it would hide the system app instead of reverting it.
  result=$(pm uninstall -k "$pkg" 2>&1) ||
    cancel_update "! 无法卸载 SystemUI 更新版：$result"
  [ "$(pm path "$pkg" 2>/dev/null)" = "package:$LIVE" ] ||
    cancel_update "! 卸载后 SystemUI 未回到预期系统路径，请检查后再刷入"
  reverted_update=true
  ui_print "- 已卸载 SystemUI 更新版，已回到系统路径"
}

digest() { "$BB" sha256sum "$1" 2>/dev/null | cut -d' ' -f1; }
inode() { "$BB" stat -Lc '%d:%i' "$1" 2>/dev/null; }
in_global() { "$BB" nsenter -t 1 -m -- "$BB" "$@"; }
rollback_live() {
  in_global umount -l "$LIVE" && [ "$(inode "/proc/1/root$LIVE")" = "$prior_inode" ] ||
    cancel_update "! 热更挂载未能恢复，请重新启动设备"
}

# Verify the mount in the running SystemUI namespace. On W5 the Zygote
# namespace is deliberately different from the app's namespace.
hot_update() {
  local pid oldhash newhash prior_inode next_inode current n
  [ "${BOOTMODE:-false}" = true ] || return 1
  [ -x "$BB" ] || return 1
  [ "$(pm path com.android.systemui 2>/dev/null)" = "package:$LIVE" ] || return 1
  n=0
  while :; do
    pid=$(pidof com.android.systemui)
    case "$pid" in ''|*[!0-9]*) ;; *) break ;; esac
    [ "$reverted_update" = true ] && [ "$n" -lt 5 ] || return 1
    sleep 1
    n=$((n+1))
  done
  prior_inode=$(inode "/proc/1/root$LIVE")
  [ -n "$prior_inode" ] && [ "$prior_inode" = "$(inode "/proc/$pid/root$LIVE")" ] || return 1
  if [ "$prior_inode" != "$(inode "$ROOT/$ID/$APK")" ] &&
     [ "$prior_inode" != "$(inode "$ROOT/XTCSystemUI_HS/$APK")" ]; then
    "$BB" awk -v p="/adb/modules_update/$ID/$APK" -v t="$LIVE" \
      '$5==t {s=$4;sub(/(\\040\(deleted\)|\/\/deleted)$/,"",s);owned=(s==p || s=="/data" p)} END {exit !owned}' \
      /proc/1/mountinfo || return 1
  fi
  oldhash=$(digest "/proc/1/root$LIVE")
  newhash=$(digest "$NEW")
  [ -n "$oldhash" ] && [ -n "$newhash" ] &&
    grep -Fxq "$oldhash" "$MODPATH/known-apks.txt" &&
    grep -Fxq "$newhash" "$MODPATH/known-apks.txt" || return 1
  if [ "$oldhash" = "$newhash" ]; then
    ui_print "- 当前 SystemUI APK 已是本版"
    return 0
  fi
  next_inode=$(inode "$NEW")
  [ -n "$next_inode" ] && in_global mount -o bind "$NEW" "$LIVE" || return 1
  if [ "$(inode "/proc/$pid/root$LIVE")" != "$next_inode" ] ||
     [ "$(digest "/proc/1/root$LIVE")" != "$newhash" ]; then
    rollback_live
    return 1
  fi
  if [ "$(pidof com.android.systemui)" != "$pid" ] || ! kill "$pid"; then rollback_live; return 1; fi
  n=0
  while [ "$n" -lt 10 ]; do
    sleep 1
    current=$(pidof com.android.systemui)
    case "$current" in ''|*[!0-9]*) current= ;; esac
    if [ -n "$current" ] && [ "$current" != "$pid" ] &&
       [ "$(inode "/proc/$current/root$LIVE")" = "$next_inode" ]; then
      sleep 3
      if [ "$(pidof com.android.systemui)" = "$current" ]; then
        ui_print "- SystemUI 已热更，进程 $pid -> $current"
        return 0
      fi
      break
    fi
    n=$((n+1))
  done
  rollback_live
  current=$(pidof com.android.systemui)
  case "$current" in ''|*[!0-9]*) ;; *) kill "$current" ;; esac
  cancel_update "! 新进程未通过检查，已恢复原 APK，取消此次更新"
}

installed=false
for d in "$ROOT/$ID" "$ROOT/XTCSystemUI_HS"; do
  [ "$d" = "$MODPATH" ] || [ ! -f "$d/module.prop" ] || installed=true
done
for d in "$ROOT/XTCPatch_SystemUI" "${ROOT}_update/XTCPatch_SystemUI" \
         "$ROOT/XTCSystemUI_HS" "${ROOT}_update/XTCSystemUI_HS" \
         "$ROOT/xtc_sysui_w5" "${ROOT}_update/xtc_sysui_w5"; do
  disable_module "$d" || cancel_update "! 无法创建 $d/disable"
done
if [ "$SDK" -ge 30 ]; then
  revert_systemui_update
  . "$MODPATH/lsp-common.sh"
  if [ "${BOOTMODE:-false}" = true ]; then
    configure_lsp || :
  fi
  for d in $unlocked_dirs; do "$BB" chattr +i "$d"; done
  ui_print "- 已安装，重启后生效"
  ui_print "加入Q群1094804741同步最新"
  return 0
fi
revert_systemui_update
if [ "$installed" = true ] && hot_update; then
  [ "$SDK" -lt 30 ] || ui_print "- W5 框架挂载如有变化，将在重启后生效"
else
  ui_print "- 已安装，重启后生效"
fi
ui_print "加入Q群1094804741同步最新"

for d in $unlocked_dirs; do "$BB" chattr +i "$d"; done

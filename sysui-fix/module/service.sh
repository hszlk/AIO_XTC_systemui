#!/system/bin/sh
MODPATH=${0%/*}
BB=/data/adb/magisk/busybox
export PATH=/data/adb/magisk:/system/bin:/system/xbin
[ -x "$BB" ] || exit 1
[ "$(/system/bin/getprop ro.build.version.sdk)" -ge 30 ] || exit 0
. "$MODPATH/lsp-common.sh"
n=0
while [ "$n" -lt 120 ]; do
  [ ! -f "$MODPATH/disable" ] && [ ! -f "$MODPATH/remove" ] || exit 0
  /system/bin/service check package 2>/dev/null | "$BB" grep -q ': found$' && break
  "$BB" sleep 1
  n=$((n + 1))
done
[ "$n" -lt 120 ] || exit 0
n=0
while [ "$n" -lt 6 ]; do
  if configure_lsp; then
    if [ ! -f /data/system/xtc_sysui_fix/mount-ready ]; then
      state=$("$BB" sed -n 's/^state=//p' "$MODPATH/boot-status" 2>/dev/null | "$BB" head -n 1)
      case "$state" in
        prepare_failed|tools_unavailable|rollback_failed|hook_or_mount_not_ready) ;;
        *) printf 'state=reboot_required\n' > "$MODPATH/boot-status" ;;
      esac
    fi
    exit 0
  fi
  "$BB" sleep 5
  n=$((n + 1))
done
printf 'state=lsp_configuration_failed\n' > "$MODPATH/boot-status"
exit 1

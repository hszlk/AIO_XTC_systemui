#!/system/bin/sh
MODDIR=${0%/*}
MARKDIR=/data/system/xtc_sysui_fix
PROOF="$MARKDIR/active"
READY="$MARKDIR/mount-ready"
BB=/data/adb/magisk/busybox
export PATH=/data/adb/magisk:/system/bin:/system/xbin
[ -x "$BB" ] || { printf 'state=tools_unavailable\n' > "$MODDIR/boot-status"; exit 1; }
APP=/system/priv-app/XTCSystemUI
SOURCE="$MODDIR/system/priv-app/XTCSystemUI"
APK="$SOURCE/XTCSystemUI.apk"
PENDING="$APK.pending"
PUBLISHED=false
changed=
complete=false

field() {
  "$BB" sed -n "s/^$2=//p" "$1" 2>/dev/null | "$BB" head -n 1
}
digest() {
  "$BB" sha256sum "$1" 2>/dev/null | "$BB" cut -d' ' -f1
}
inode() {
  "$BB" stat -Lc '%d:%i' "$1" 2>/dev/null
}
current_boot() {
  "$BB" cat /proc/sys/kernel/random/boot_id
}
uptime_ms() {
  "$BB" awk '{printf "%.0f", $1 * 1000}' /proc/uptime
}
valid_proof() {
  [ ! -f "$MODDIR/disable" ] && [ ! -f "$MODDIR/remove" ] &&
  [ "$(field "$PROOF" version)" = 3 ] &&
  [ "$(field "$PROOF" boot_id)" = "$boot" ] &&
  [ "$(field "$PROOF" pid)" = "$pid" ] &&
  [ "$(field "$PROOF" module_sha256)" = "$module_sha" ] &&
  [ "$(field "$PROOF" hooks)" = verifySignatures,compareSignatures,keySet ] &&
  [ "$("$BB" pidof system_server)" = "$pid" ] || return 1
  deadline=$(field "$PROOF" deadline_ms)
  case "$deadline" in ''|*[!0-9]*) return 1 ;; esac
  [ "$(uptime_ms)" -lt "$deadline" ]
}
rollback() {
  [ "$complete" = true ] && return
  "$BB" rm -f "$READY" "$READY.tmp" "$MARKDIR/mount-accepted"
  failed=
  if [ "$PUBLISHED" = true ]; then
    if [ -e "$APK" ]; then
      "$BB" mv -f "$APK" "$PENDING" || failed=" publish"
    fi
    [ -s "$PENDING" ] && [ "$(digest "$PENDING")" = "$apk_sha" ] ||
      failed="$failed pending"
  fi
  for process in $changed; do
    if [ "$(inode "/proc/$process/root$APP")" = "$expected_inode" ]; then
      "$BB" nsenter -t "$process" -m -- "$BB" umount "$APP" 2>/dev/null ||
        failed="$failed $process"
    fi
  done
  if [ -n "$failed" ]; then
    printf 'state=rollback_failed\npids=%s\n' "$failed" > "$MODDIR/boot-status"
    return
  fi
  case "$(field "$MODDIR/boot-status" state)" in
    reboot_required|lsp_configuration_failed) ;;
    *) printf 'state=hook_or_mount_not_ready\n' > "$MODDIR/boot-status" ;;
  esac
}
trap rollback EXIT
trap 'exit 1' HUP INT TERM
[ -x "$BB" ] && [ -s "$PENDING" ] || exit 1
[ ! -e "$APK" ] || exit 1
module_sha=$(digest "$MODDIR/sysuifix.apk")
apk_sha=$(digest "$PENDING")
[ -n "$module_sha" ] && [ -n "$apk_sha" ] &&
  [ "$apk_sha" = "$("$BB" cat "$MODDIR/systemui.sha256")" ] || exit 1
boot=$(current_boot) || exit 1
[ -n "$boot" ] || exit 1
n=0
while [ "$n" -lt 450 ]; do
  [ ! -f "$MODDIR/disable" ] && [ ! -f "$MODDIR/remove" ] || exit 0
  pid=$("$BB" pidof system_server)
  case "$pid" in ''|*[!0-9]*) ;; *) valid_proof && break ;; esac
  "$BB" sleep 0.2
  n=$((n + 1))
done
[ "$n" -lt 450 ] && valid_proof || exit 1
PUBLISHED=true
"$BB" mv "$PENDING" "$APK" || exit 1
valid_proof || exit 1
expected_inode=$(inode "$SOURCE")
[ -n "$expected_inode" ] || exit 1
# PID 1 supplies later app namespaces. Existing Zygote and system_server
# namespaces also receive the same directory before PMS starts its scan.
for process in 1 $("$BB" pidof zygote zygote64) "$pid"; do
  [ -d "/proc/$process/root$APP" ] || exit 1
  if [ "$(inode "/proc/$process/root$APP")" != "$expected_inode" ]; then
    changed="$process $changed"
    "$BB" nsenter -t "$process" -m -- "$BB" mount --bind "$SOURCE" "$APP" || exit 1
  fi
  [ "$(inode "/proc/$process/root$APP")" = "$expected_inode" ] || exit 1
done
valid_proof || exit 1
printf 'version=3\nboot_id=%s\npid=%s\nmodule_sha256=%s\n' "$boot" "$pid" "$module_sha" > "$READY.tmp" || exit 1
"$BB" chown 1000:1000 "$READY.tmp" || exit 1
"$BB" chmod 0644 "$READY.tmp" || exit 1
/system/bin/restorecon "$READY.tmp" 2>/dev/null
"$BB" mv -f "$READY.tmp" "$READY" || exit 1
n=0
while [ "$n" -lt 25 ]; do
  [ ! -f "$MODDIR/disable" ] && [ ! -f "$MODDIR/remove" ] || exit 1
  if [ "$(field "$MARKDIR/mount-accepted" boot_id)" = "$boot" ] &&
      [ "$(field "$MARKDIR/mount-accepted" pid)" = "$pid" ] &&
      [ "$(field "$MARKDIR/mount-accepted" module_sha256)" = "$module_sha" ] &&
      [ "$("$BB" pidof system_server)" = "$pid" ]; then
    printf 'state=mounted\nboot_id=%s\npid=%s\n' "$boot" "$pid" > "$MODDIR/boot-status"
    complete=true
    exit 0
  fi
  "$BB" sleep 0.04
  n=$((n + 1))
done
exit 1

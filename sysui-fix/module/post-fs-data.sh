#!/system/bin/sh
MODDIR=${0%/*}
[ "$MODDIR" != "$0" ] && [ -d "$MODDIR" ] && [ ! -L "$MODDIR" ] || exit 0
BB=/data/adb/magisk/busybox
export PATH=/data/adb/magisk:/system/bin:/system/xbin
if [ ! -x "$BB" ]; then
  : > "$MODDIR/skip_mount"
  : > "$MODDIR/disable"
  printf 'state=tools_unavailable\n' > "$MODDIR/boot-status"
  exit 1
fi
"$BB" find "$MODDIR" -xdev -name .replace \( -type f -o -type l \) -exec "$BB" rm -f -- {} +
SDK=$(/system/bin/getprop ro.build.version.sdk)
case "$SDK" in ''|*[!0-9]*) exit 0 ;; esac
[ "$SDK" -ge 30 ] || exit 0
APP="$MODDIR/system/priv-app/XTCSystemUI"
expected=$("$BB" cat "$MODDIR/systemui.sha256" 2>/dev/null)
prepare_failed() {
  "$BB" touch "$MODDIR/skip_mount" "$MODDIR/disable"
  printf 'state=prepare_failed\n' > "$MODDIR/boot-status"
  exit 1
}
# post-fs-data runs before Magisk's automatic system mounts. Hide only the APK
# until this boot's hook proof; lib/oat and all other files keep their paths.
if [ -f "$APP/XTCSystemUI.apk" ]; then
  [ ! -e "$APP/XTCSystemUI.apk.pending" ] || prepare_failed
  actual=$("$BB" sha256sum "$APP/XTCSystemUI.apk" 2>/dev/null | "$BB" cut -d' ' -f1)
  [ -n "$expected" ] && [ "$actual" = "$expected" ] || prepare_failed
  "$BB" mv "$APP/XTCSystemUI.apk" "$APP/XTCSystemUI.apk.pending" || prepare_failed
fi
[ -s "$APP/XTCSystemUI.apk.pending" ] || prepare_failed
actual=$("$BB" sha256sum "$APP/XTCSystemUI.apk.pending" 2>/dev/null | "$BB" cut -d' ' -f1)
[ -n "$expected" ] && [ "$actual" = "$expected" ] || prepare_failed
MARKDIR=/data/system/xtc_sysui_fix
"$BB" mkdir -p "$MARKDIR" || exit 1
"$BB" chown 1000:1000 "$MARKDIR" || exit 1
"$BB" chmod 0750 "$MARKDIR" || exit 1
/system/bin/restorecon "$MARKDIR" 2>/dev/null
"$BB" rm -f "$MARKDIR/active" "$MARKDIR/injected" "$MARKDIR/mount-ready" "$MARKDIR/mount-accepted"
printf 'state=waiting_for_hook\n' > "$MODDIR/boot-status"
/system/bin/sh "$MODDIR/boot-gate.sh" > "$MODDIR/boot-gate.log" 2>&1 &

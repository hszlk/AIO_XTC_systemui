#!/bin/sh
set -eu
zip=$(realpath "$1")
base=$(mktemp -d /tmp/xtc155-test.XXXXXX)
case "$base" in /tmp/xtc155-test.??????) ;; *) exit 80 ;; esac
trap 'rm -rf -- "$base"' EXIT

busybox unzip -p "$zip" customize.sh |
  sed -e 's|^ROOT=.*|ROOT=$base/modules|' -e 's|^LIVE=.*|LIVE=$base/$APK|' \
  > "$base/customize.sh"
app=system/priv-app/XTCSystemUI/XTCSystemUI.apk
mkdir -p "$base/$(dirname "$app")"
printf 'stock apk\n' > "$base/$app"

ZIPFILE=$zip
MODPATH=$base/staged
getprop() { case "$1" in *.sdk) echo 27 ;; *) echo ND01 ;; esac; }
unzip() { busybox unzip "$@"; }
ui_print() { printf '%s\n' "$1"; }
abort() { printf '%s\n' "$1" >&2; exit 81; }
set_perm_recursive() { :; }
set_perm() { :; }
pm() {
  case "$*" in
    'path com.android.systemui')
      if [ "$fixture" = system ] || [ -f "$base/rolled-back" ]; then
        printf 'package:%s\n' "$base/$app"
      else
        printf 'package:/data/app/com.android.systemui-abc/base.apk\n'
      fi ;;
    'list packages -s com.android.systemui')
      printf 'package:com.android.systemui.theme.dark\n'
      if [ "$fixture" != non-system ]; then printf 'package:com.android.systemui\n'; fi ;;
    'uninstall -k com.android.systemui')
      printf '%s\n' "$*" >> "$base/commands"
      case "$fixture" in
        failure) echo 'Failure [test]'; return 1 ;;
        stuck) echo 'Success' ;;
        *) touch "$base/rolled-back"; echo 'Success' ;;
      esac ;;
    *) printf 'unexpected pm invocation: %s\n' "$*" >> "$base/commands"; return 1 ;;
  esac
}

mkdir -p "$MODPATH"
for fixture in system recovery non-system updated failure stuck; do
  rm -f "$base/rolled-back" "$base/commands"
  BOOTMODE=true
  [ "$fixture" != recovery ] || BOOTMODE=false
  status=0
  ( . "$base/customize.sh" ) > "$base/install.txt" 2>&1 || status=$?
  case "$fixture" in
    system|recovery) [ "$status" -eq 0 ] && [ ! -e "$base/commands" ] ;;
    non-system) [ "$status" -eq 81 ] && [ ! -e "$base/commands" ] ;;
    updated)
      [ "$status" -eq 0 ] && [ -f "$base/rolled-back" ] &&
        grep -Fq '已卸载 SystemUI 更新版' "$base/install.txt" ;;
    failure|stuck)
      [ "$status" -eq 81 ] && [ ! -e "$base/rolled-back" ] &&
        ! grep -Fq '已安装' "$base/install.txt" ;;
  esac || { cat "$base/install.txt"; exit 82; }
  case "$fixture" in
    updated|failure|stuck) [ "$(cat "$base/commands")" = 'uninstall -k com.android.systemui' ] ;;
  esac
  printf 'PASS %s\n' "$fixture"
done

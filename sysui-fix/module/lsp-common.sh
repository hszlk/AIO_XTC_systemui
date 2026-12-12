#!/system/bin/sh
FIXID=com.hszlk.sysuifix
LSDB=/data/adb/lspd/config/modules_config.db
BB=/data/adb/magisk/busybox
export PATH=/data/adb/magisk:/system/bin:/system/xbin
[ -x "$BB" ] || return 1

digest_file() {
  "$BB" sha256sum "$1" 2>/dev/null | "$BB" cut -d' ' -f1
}

run_lsp_activation() (
  # ART may create oat next to its input DEX. Keep that transient output away
  # from the module and from SystemUI's shipped oat directory.
  local runtime
  runtime=$("$BB" mktemp -d /data/local/tmp/xtc-lsp-activate.XXXXXX) || return 1
  case "$runtime" in /data/local/tmp/xtc-lsp-activate.*) ;; *) return 1 ;; esac
  trap '"$BB" rm -rf "$runtime"' EXIT
  trap 'exit 1' HUP INT TERM
  "$BB" chmod 0700 "$runtime" || return 1
  "$BB" cp "$MODPATH/lsp_activate.dex" "$runtime/lsp_activate.dex" || return 1
  CLASSPATH="$runtime/lsp_activate.dex" /system/bin/app_process /system/bin LspActivate "$@"
)

install_lsp_apk() (
  local size result install_status restore_enforcing=false
  size=$("$BB" wc -c < "$MODPATH/sysuifix.apk") || return 1

  restore_selinux() {
    if [ "$restore_enforcing" = true ]; then
      /system/bin/setenforce 1 && [ "$(/system/bin/getenforce)" = Enforcing ] || {
        printf '%s\n' "SELinux restore failed" >> "$MODPATH/lsp-install.log"
        return 1
      }
      restore_enforcing=false
    fi
  }
  trap 'restore_selinux' EXIT
  trap 'exit 1' HUP INT TERM

  # Binder must receive pipes, including stdout/stderr. Passing the module
  # logfile itself makes system_server write to an inaccessible system_file.
  if result=$("$BB" cat "$MODPATH/sysuifix.apk" | /system/bin/pm install -r -S "$size" 2>&1); then
    install_status=0
  else
    install_status=$?
  fi
  printf '%s\n' "$result" > "$MODPATH/lsp-install.log"

  if [ "$install_status" -ne 0 ] && [ "$(/system/bin/getenforce 2>/dev/null)" = Enforcing ]; then
    case "$result" in
      *"Failed transaction"*|*"avc: denied"*)
        restore_enforcing=true
        if /system/bin/setenforce 0 && [ "$(/system/bin/getenforce)" = Permissive ]; then
          if result=$("$BB" cat "$MODPATH/sysuifix.apk" | /system/bin/pm install -r -S "$size" 2>&1); then
            install_status=0
          else
            install_status=$?
          fi
          printf '%s\n' "$result" >> "$MODPATH/lsp-install.log"
        fi
        ;;
    esac
  fi
  restore_selinux || install_status=1
  if command -v ui_print >/dev/null 2>&1; then
    printf '%s\n' "$result" | while IFS= read -r line; do ui_print "$line"; done
  else
    printf '%s\n' "$result"
  fi
  return "$install_status"
)

configure_lsp() {
  local installed expected actual boot temp
  [ -s "$MODPATH/sysuifix.apk" ] && [ -s "$MODPATH/lsp_activate.dex" ] || return 1
  expected=$(digest_file "$MODPATH/sysuifix.apk")
  [ -n "$expected" ] || return 1
  installed=$(/system/bin/pm path "$FIXID" 2>/dev/null | "$BB" sed -n 's/^package://p' | "$BB" head -n 1)
  actual=$(digest_file "$installed")
  if [ "$actual" != "$expected" ]; then
    install_lsp_apk || return 1
    installed=$(/system/bin/pm path "$FIXID" 2>/dev/null | "$BB" sed -n 's/^package://p' | "$BB" head -n 1)
    [ "$(digest_file "$installed")" = "$expected" ] || return 1
  fi
  [ -s "$LSDB" ] || return 1
  boot=$("$BB" cat /proc/sys/kernel/random/boot_id) || return 1
  if [ -f "$MODPATH/lsp-configured" ] &&
      "$BB" grep -Fxq "module_sha256=$expected" "$MODPATH/lsp-configured" &&
      "$BB" grep -Fxq "apk_path=$installed" "$MODPATH/lsp-configured"; then
    if run_lsp_activation \
        check "$FIXID" "$installed" "$LSDB" > "$MODPATH/lsp-config.log" 2>&1; then
      return 0
    fi
  fi
  run_lsp_activation \
    configure "$FIXID" "$installed" "$LSDB" > "$MODPATH/lsp-config.log" 2>&1 || return 1
  "$BB" grep -q '^CONFIG_OK ' "$MODPATH/lsp-config.log" || return 1
  temp="$MODPATH/lsp-configured.tmp"
  printf 'module_sha256=%s\napk_path=%s\nboot_id=%s\n' "$expected" "$installed" "$boot" > "$temp" &&
    "$BB" mv -f "$temp" "$MODPATH/lsp-configured"
}

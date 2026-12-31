#!/usr/bin/env bash
set -euo pipefail

# ============================================================
# dev.sh - Yue Browser dev helper (interactive)
# ============================================================
# Interactive menu for build/install on device/emulator.
#
# Usage:
#   ./scripts/dev.sh                # interactive menu
#   ./scripts/dev.sh install debug  # install (builds if missing)
#   ./scripts/dev.sh build release  # build only
#   ./scripts/dev.sh build all      # build debug + release
# ============================================================

ANDROID_SDK="${ANDROID_SDK:-$HOME/Library/Android/sdk}"
export PATH="$ANDROID_SDK/cmdline-tools/latest/bin:$ANDROID_SDK/emulator:$ANDROID_SDK/platform-tools:$PATH"

PROJECT_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$PROJECT_ROOT"

APP_PACKAGE="com.yue.browser"
MAIN_ACTIVITY="com.yue.browser/com.yue.browser.MainActivity"
AVD_NAME="${AVD_NAME:-Medium_Phone}"

GREEN='\033[1;32m'; RED='\033[1;31m'; YELLOW='\033[1;33m'; BLUE='\033[1;34m'; CYAN='\033[1;36m'; BOLD='\033[1m'; NC='\033[0m'
log()  { echo -e "${BLUE}[dev]${NC} $1"; }
ok()   { echo -e "${GREEN}[ok]${NC} $1"; }
warn() { echo -e "${YELLOW}[warn]${NC} $1"; }
fail() { echo -e "${RED}[err]${NC} $1"; }
die()  { fail "$1"; exit 1; }

need_cmd() { command -v "$1" >/dev/null 2>&1 || die "'$1' not found. Make sure it is installed and in PATH."; }

apk_path_for() {
  case "$1" in
    debug)   echo "$PROJECT_ROOT/app/build/outputs/apk/debug/app-debug.apk" ;;
    release) echo "$PROJECT_ROOT/app/build/outputs/apk/release/app-release.apk" ;;
    *) die "Unknown variant: $1 (use debug|release)" ;;
  esac
}

gradle_task_for() {
  case "$1" in
    debug) echo "assembleDebug" ;;
    release) echo "assembleRelease" ;;
    *) die "Unknown variant: $1" ;;
  esac
}

build_variant() {
  local variant="$1"
  local task
  task="$(gradle_task_for "$variant")"
  if [ -x "./gradlew" ]; then
    log "Building $variant APK ($task)..."
    ./gradlew "$task"
  elif command -v gradle >/dev/null 2>&1; then
    warn "gradlew not found, using system gradle."
    gradle "$task"
  else
    die "gradlew/gradle not found."
  fi
  local apk
  apk="$(apk_path_for "$variant")"
  [ -f "$apk" ] || die "APK not found after build: $apk"
  ok "Build complete: $(basename "$apk") ($(du -h "$apk" | cut -f1))"
}

build_all() {
  build_variant debug
  build_variant release
}

apk_mtime() {
  local f="$1"
  if stat -f "%Sm" -t "%Y-%m-%d %H:%M:%S" "$f" >/dev/null 2>&1; then
    stat -f "%Sm" -t "%Y-%m-%d %H:%M:%S" "$f"
  else
    date -r "$f" "+%Y-%m-%d %H:%M:%S" 2>/dev/null || echo "unknown"
  fi
}

ensure_built() {
  local variant="$1"
  local apk
  apk="$(apk_path_for "$variant")"
  if [ -f "$apk" ]; then
    local mtime
    mtime="$(apk_mtime "$apk")"
    ok "APK found: $(basename "$apk") ($(du -h "$apk" | cut -f1), built: $mtime)"
  else
    warn "APK not found: $(basename "$apk")"
    log "Building first..."
    build_variant "$variant"
  fi
}

list_devices() {
  adb devices -l 2>/dev/null | awk 'NR>1 && $2=="device" {print}'
}

pick_device() {
  need_cmd adb
  local devices=()
  while IFS= read -r line; do
    [ -n "$line" ] && devices+=("$line")
  done < <(list_devices)

  if [ ${#devices[@]} -eq 0 ]; then
    fail "No connected device/emulator found."
    printf "Start emulator now? [y/N] " >&2
    read -r ans
    if [[ "${ans:-N}" =~ ^[Yy]$ ]]; then
      start_emulator || true
      while IFS= read -r line; do
        [ -n "$line" ] && devices+=("$line")
      done < <(list_devices)
    fi
  fi

  if [ ${#devices[@]} -eq 0 ]; then
    return 1
  fi

  if [ ${#devices[@]} -eq 1 ]; then
    local serial
    serial="$(echo "${devices[0]}" | awk '{print $1}')"
    log "Using device: ${devices[0]}" >&2
    echo "$serial"
    return 0
  fi

  echo "" >&2
  echo -e "${BOLD}Select device:${NC}" >&2
  local i=1
  for d in "${devices[@]}"; do
    echo -e "  ${CYAN}$i)${NC} $d" >&2
    i=$((i+1))
  done
  printf "Choose [1-%s]: " "${#devices[@]}" >&2
  read -r choice
  if ! [[ "$choice" =~ ^[0-9]+$ ]] || [ "$choice" -lt 1 ] || [ "$choice" -gt ${#devices[@]} ]; then
    fail "Invalid selection." >&2
    return 1
  fi
  local selected="${devices[$((choice-1))]}"
  echo "$selected" | awk '{print $1}'
}

install_apk_to_serial() {
  local variant="$1"
  local serial="$2"
  local apk
  apk="$(apk_path_for "$variant")"
  [ -f "$apk" ] || die "APK not found: $apk."
  log "Installing $(basename "$apk") to $serial..."
  adb -s "$serial" install -r "$apk"
  log "Launching app..."
  adb -s "$serial" shell am start -n "$MAIN_ACTIVITY" >/dev/null 2>&1 || \
    adb -s "$serial" shell monkey -p "$APP_PACKAGE" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 || true
  ok "Installed on $serial"
}

install_to_device() {
  local variant="$1"
  local serial
  serial="$(pick_device)" || exit 1
  install_apk_to_serial "$variant" "$serial"
}

pick_variant() {
  echo "" >&2
  echo -e "${BOLD}Select variant:${NC}" >&2
  echo -e "  ${CYAN}1)${NC} Debug" >&2
  echo -e "  ${CYAN}2)${NC} Release" >&2
  printf "Choose [1-2] (default 1): " >&2
  read -r choice
  choice="${choice:-1}"
  case "$choice" in
    1|debug|Debug) echo "debug" ;;
    2|release|Release) echo "release" ;;
    *) fail "Invalid selection." >&2; return 1 ;;
  esac
}

pick_build_target() {
  echo "" >&2
  echo -e "${BOLD}Select build target:${NC}" >&2
  echo -e "  ${CYAN}1)${NC} Debug" >&2
  echo -e "  ${CYAN}2)${NC} Release" >&2
  echo -e "  ${CYAN}3)${NC} Both (debug + release)" >&2
  printf "Choose [1-3] (default 1): " >&2
  read -r choice
  choice="${choice:-1}"
  case "$choice" in
    1|debug|Debug) echo "debug" ;;
    2|release|Release) echo "release" ;;
    3|all|both|Both) echo "all" ;;
    *) fail "Invalid selection." >&2; return 1 ;;
  esac
}

start_emulator() {
  need_cmd emulator
  need_cmd adb

  local running
  running=$(adb devices 2>/dev/null | awk 'NR>1 && $2=="device" && $1 ~ /^emulator-/{print $1}' | head -1 || true)
  if [ -n "$running" ]; then
    ok "Emulator already running: $running"
    return 0
  fi

  if ! emulator -list-avds 2>/dev/null | grep -qx "$AVD_NAME"; then
    warn "AVD '$AVD_NAME' not found. Available AVDs:"
    emulator -list-avds | sed 's/^/  - /' || true
    return 1
  fi

  log "Starting emulator: $AVD_NAME"
  nohup emulator -avd "$AVD_NAME" -no-boot-anim -dns-server 8.8.8.8 > /tmp/yue-emulator.log 2>&1 &

  log "Waiting for boot..."
  local i booted=""
  for i in $(seq 1 80); do
    if adb devices 2>/dev/null | grep -q "emulator"; then
      booted=$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)
      if [ "$booted" = "1" ]; then
        ok "Emulator ready."
        return 0
      fi
    fi
    sleep 3
  done
  fail "Emulator boot timeout. Check /tmp/yue-emulator.log"
  return 1
}

stop_emulator() {
  need_cmd adb
  local serials
  serials=$(adb devices 2>/dev/null | awk 'NR>1 && $2=="device" && $1 ~ /^emulator-/{print $1}' || true)
  if [ -z "$serials" ]; then
    warn "No running emulator found."
    return 0
  fi
  while IFS= read -r s; do
    [ -z "$s" ] && continue
    log "Stopping $s..."
    adb -s "$s" emu kill >/dev/null 2>&1 || true
  done <<< "$serials"
  ok "Emulator stopped."
}

menu() {
  echo ""
  echo -e "${BOLD}Yue Browser Dev${NC}"
  echo -e "  ${CYAN}1)${NC} Install (pick variant & device, uses existing APK / builds if missing)"
  echo -e "  ${CYAN}2)${NC} Build + Install (always rebuild, then install)"
  echo -e "  ${CYAN}3)${NC} Build (debug / release / both, no device needed)"
  echo -e "  ${CYAN}4)${NC} Start emulator"
  echo -e "  ${CYAN}5)${NC} Stop emulator"
  echo -e "  ${CYAN}6)${NC} Exit"
  printf "Choose [1-6]: "
  read -r choice
  case "$choice" in
    1)
      local variant serial
      variant="$(pick_variant)"
      serial="$(pick_device)" || die "No device selected."
      echo ""
      log "Plan: install $variant -> $serial"
      ensure_built "$variant"
      install_apk_to_serial "$variant" "$serial"
      ;;
    2)
      local variant serial
      variant="$(pick_variant)"
      serial="$(pick_device)" || die "No device selected."
      echo ""
      log "Plan: build $variant + install -> $serial"
      build_variant "$variant"
      install_apk_to_serial "$variant" "$serial"
      ;;
    3)
      local target; target="$(pick_build_target)"
      echo ""
      if [ "$target" = "all" ]; then
        log "Plan: build debug + release"
        build_all
      else
        log "Plan: build $target"
        build_variant "$target"
      fi
      ;;
    4) start_emulator ;;
    5) stop_emulator ;;
    6) exit 0 ;;
    *) fail "Invalid selection." ;;
  esac
}

cmd="${1:-menu}"
case "$cmd" in
  menu) menu ;;
  build)
    target="${2:-debug}"
    if [ "$target" = "all" ] || [ "$target" = "both" ]; then
      build_all
    else
      build_variant "$target"
    fi
    ;;
  install)
    variant="${2:-debug}"
    serial="$(pick_device)" || die "No device selected."
    echo ""
    log "Plan: install $variant -> $serial"
    ensure_built "$variant"
    install_apk_to_serial "$variant" "$serial"
    ;;
  run)
    variant="${2:-debug}"
    serial="$(pick_device)" || die "No device selected."
    echo ""
    log "Plan: build $variant + install -> $serial"
    build_variant "$variant"
    install_apk_to_serial "$variant" "$serial"
    ;;
  start-emulator) start_emulator ;;
  stop-emulator) stop_emulator ;;
  *) die "Unknown command: $cmd (use: menu|build|install|run|start-emulator|stop-emulator)" ;;
esac

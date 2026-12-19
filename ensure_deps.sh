#!/bin/bash
# ensure_deps.sh — يكتشف الأدوات الناقصة ويثبّتها تلقائياً بدل الاكتفاء بعبارة "missing".
# الاستخدام داخل سكربتك:
#     source ./ensure_deps.sh
#     need sshpass nmap curl          # يثبّت الناقص فقط
#     need_or_exit jq                 # يخرج برسالة واضحة إن تعذّر التثبيت
# يعمل مع: apk (Alpine/simpleTR) • apt • pkg (Termux) • dnf/yum • pacman • zypper • brew

_C_R=$'\033[1;31m'; _C_G=$'\033[1;32m'; _C_Y=$'\033[1;33m'; _C_C=$'\033[1;36m'; _C_0=$'\033[0m'
_i(){ printf '%s[*]%s %s\n' "$_C_C" "$_C_0" "$*"; }
_ok(){ printf '%s[+]%s %s\n' "$_C_G" "$_C_0" "$*"; }
_w(){ printf '%s[!]%s %s\n' "$_C_Y" "$_C_0" "$*"; }
_e(){ printf '%s[-]%s %s\n' "$_C_R" "$_C_0" "$*"; }

_sudo=""
[ "$(id -u 2>/dev/null)" != "0" ] && command -v sudo >/dev/null 2>&1 && _sudo="sudo"

_pm() {
  for m in apk pkg apt-get dnf yum pacman zypper brew; do command -v "$m" >/dev/null 2>&1 && { echo "$m"; return; }; done
}

# اسم الحزمة يختلف عن اسم الأمر أحياناً
_pkg_for() {
  local cmd="$1" pm="$2"
  case "$cmd" in
    ssh|scp|sftp|ssh-copy-id) case $pm in apk) echo openssh-client;; pkg) echo openssh;; apt-get) echo openssh-client;; pacman) echo openssh;; *) echo openssh-clients;; esac;;
    ssh-keygen) [ "$pm" = apk ] && echo openssh-keygen || _pkg_for ssh "$pm";;
    nc|netcat) case $pm in apk) echo netcat-openbsd;; apt-get) echo netcat-openbsd;; pkg) echo netcat-openbsd;; *) echo nmap-ncat;; esac;;
    dig|nslookup|host) case $pm in apk) echo bind-tools;; apt-get) echo dnsutils;; pkg) echo dnsutils;; pacman) echo bind;; *) echo bind-utils;; esac;;
    ifconfig|netstat|route) echo net-tools;;
    ip) [ "$pm" = pkg ] && echo iproute2 || echo iproute2;;
    ping) case $pm in apk) echo iputils;; apt-get) echo iputils-ping;; pkg) echo inetutils;; *) echo iputils;; esac;;
    python|python3) [ "$pm" = pkg ] && echo python || echo python3;;
    pip|pip3) case $pm in apk) echo py3-pip;; pkg) echo python-pip;; apt-get) echo python3-pip;; *) echo python3-pip;; esac;;
    node|nodejs) [ "$pm" = pkg ] && echo nodejs || echo nodejs;;
    *) echo "$cmd";;
  esac
}

_refreshed=0
_install_pkg() {
  local pm="$1" pkg="$2"
  case "$pm" in
    apk)     $_sudo apk add --no-cache "$pkg" ;;
    pkg)     [ $_refreshed = 0 ] && { pkg update -y >/dev/null 2>&1; _refreshed=1; }; pkg install -y "$pkg" ;;
    apt-get) [ $_refreshed = 0 ] && { $_sudo apt-get update -y >/dev/null 2>&1; _refreshed=1; }; $_sudo apt-get install -y "$pkg" ;;
    dnf|yum) $_sudo "$pm" install -y "$pkg" ;;
    pacman)  $_sudo pacman -Sy --noconfirm "$pkg" ;;
    zypper)  $_sudo zypper --non-interactive install "$pkg" ;;
    brew)    brew install "$pkg" ;;
    *)       return 1 ;;
  esac
}

# need cmd1 cmd2 ... : يثبّت الناقص فقط. يرجع 0 إن صار الجميع متوفراً.
need() {
  local missing=() c pm rc=0
  for c in "$@"; do command -v "$c" >/dev/null 2>&1 || missing+=("$c"); done
  [ ${#missing[@]} -eq 0 ] && return 0
  pm="$(_pm)"
  if [ -z "$pm" ]; then _e "لا يوجد مدير حزم معروف لتثبيت: ${missing[*]}"; return 1; fi
  _i "أدوات ناقصة: ${missing[*]}  (مدير الحزم: $pm)"
  for c in "${missing[@]}"; do
    local pkg; pkg="$(_pkg_for "$c" "$pm")"
    _i "تثبيت $pkg ..."
    _install_pkg "$pm" "$pkg" >/dev/null 2>&1 || _install_pkg "$pm" "$c" >/dev/null 2>&1
    hash -r 2>/dev/null
    if command -v "$c" >/dev/null 2>&1; then _ok "تم تثبيت $c"; else _e "تعذّر تثبيت $c"; rc=1; fi
  done
  return $rc
}

need_or_exit() { need "$@" || { _e "لا يمكن المتابعة بدون: $*"; exit 1; }; }

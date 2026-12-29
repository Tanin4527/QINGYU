#!/system/bin/sh
# QINGYU_DAEMON_VER=0.3.12-port-dyn
# DAEMON-45 加固：动态探测物理默认出口网卡（排除 lo/tun*/dummy*，要求 operstate=up 且有默认路由，
#   不写死任何具体网卡名），DoH 与直连 curl 加 --interface 绕开全局 TUN；通道顺序为
#   物理网卡 --interface + DoH 锁 IP → 127.0.0.1:${PROXY_PORT} 本机代理 → 无 --interface 兜底；
#   DEVICE_TOKEN 改走 chmod 600 的 $BASE/auth.hdr（curl -H @file），不进 curl 命令行；
#   remote.env 改逐行白名单解析（仅 RELAY_URL/DEVICE_TOKEN/PKG，绝不执行文件内容）；
#   响应临时文件回落改用 mktemp，不再用可预测的固定路径。
# DAEMON-72：kill/运行判定前核对 /proc/<pid>/cmdline（argv0 本应用内核 + -d/-f 精确指向本应用
#   配置目录），pid 文件数字与 pidof 结果只作候选、绝不直接当自家进程；非 loopback 的 http://
#   relay 一律拒绝（只允许 https，或 loopback http 调试）；wget 回退改走 chmod 600 的 WGETRC
#   文件传 Authorization（仅 GNU wget，busybox/toybox wget 无此能力则 fail-closed 不发送），
#   令牌不进任何命令行；ack/心跳 JSON 字段统一 json_escape；已处理 command id 持久化去重，
#   重试只重发 ack、不重复执行。
# DAEMON-50：4G/5G 蜂窝网卡 operstate 常为 unknown（rmnet_data* 等），iface_is_up 接受 up/unknown
#   （仍排除 lo/tun*/dummy*）；/proc/net/route 无默认物理网卡时（Android 分表路由）回退
#   ip route show default table all，再回退 ip route get 223.5.5.5 探测出口网卡。
# v0.3.12 动态端口：本机代理端口不再写死 127.0.0.1:7890（CFG-27 后默认监听 HTTP 7222 / SOCKS5 7221）：
#   - PROXY_PORT 优先读取 $BASE/proxy.port（仅接受 1..65535 纯数字），其次 $MIX_DIR/proxy.port（App 引擎启动时写入的实际 HTTP/mixed 端口），
#     再探测 7222（wifiHttpPort 默认值）是否在监听，最后回落 7890；
#   - local_proxy_listening() 按当前 PROXY_PORT 动态转 4 位十六进制查 /proc/net/tcp（grep -i 兼容大小写）+ ss 兜底。
# v0.3.10 加固：根治运营商 / 漫游网络的假 IPv4 DNS 污染（把 *.workers.dev 解析成 199.59.148.247 等 Twitter/X 段）：
#   - 纯 POSIX sh 直连 DoH JSON（223.5.5.5/resolve → 1.1.1.1/dns-query，IP 字面量不依赖系统 DNS）解析中继域名，
#     用 sed/awk/grep 提取第一个合法且非污染的 IPv4，缓存到 $BASE/relay.ip（TTL 600s，失败强制刷新）；
#   - curl 分支按序：curl --resolve 锁死干净 IP（完全绕开系统 DNS）→ 本机代理 127.0.0.1:7890 → 缓存 IP 失败清缓存重刷 DoH
#     再 --resolve 重试 → 兜底原有 curl -4；wget 回退不变。
# v0.3.5 加固：curl 优先 -4（仅 IPv4，绕开电信 IPv6 DNS 污染把 workers.dev 污染成 Facebook 黑洞 IPv6）；
# 失败且本机 mihomo 混合端口 127.0.0.1:7890 在监听时，自动改走本机代理（curl -x）重试一次。
# v0.3.4 加固：curl --connect-timeout / --max-time 硬超时 / wget -T 15，请求写临时文件 + 硬超时 20s 杀死客户端，
# 绝不让一次断网 / 切网 / 锁屏把主循环挂死；连续失败 3s 快速重试，恢复后记录中断时长。
# 轻羽 · 远程诊断常驻守护（Layer 2 · Magisk / KernelSU service.d 开机自启）
# 由轻羽 App「AI / MCP 远程连接 → 安装开机常驻守护」写入 /data/adb/service.d/99-qingyu-remote.sh（chmod 755）。
# 配置读取 /data/adb/qingyu/remote.env（chmod 600）：RELAY_URL / DEVICE_TOKEN / PKG
#
# 职责：
#   1. 开机即起（无需先打开 App；Magisk / KernelSU 在 late_start 阶段执行 service.d 脚本）
#   2. 每 ~10 秒直连中继心跳（POST $RELAY_URL/v1/device/heartbeat，Bearer $DEVICE_TOKEN）：
#      上报 daemonAlive / mihomoRunning / appServiceAlive / lastLogTail
#   3. App 的 QingyuRemoteService 不在时，用 am start-foreground-service 尝试复活它
#   4. App 进程不在时，直接以 root 处理白名单指令 restart_core / start_core / stop_core / logs
#      并 POST $RELAY_URL/v1/device/ack 回执（App 存活时交给 App 处理，避免重复执行）
#
# 用法：sh 99-qingyu-remote.sh [--start|--restart|--stop|--status|--daemon]
# （为便于在非 Android 环境测试，路径支持 QINGYU_BASE / QINGYU_SELF / QINGYU_APP_FILES 覆盖）

BASE="${QINGYU_BASE:-/data/adb/qingyu}"
SELF="${QINGYU_SELF:-/data/adb/service.d/99-qingyu-remote.sh}"
ENV_FILE="$BASE/remote.env"
PID_FILE="$BASE/remote-daemon.pid"
LOG_FILE="$BASE/remote-daemon.log"
CMDS_TMP="$BASE/cmds.tmp"
RESP_TMP="$BASE/http.resp.tmp"
IP_CACHE="$BASE/relay.ip"
DOH_OUT="$BASE/relay.ip.out"
IP_CACHE_TTL=600
DOH_SCHEME="https"
RELAY_SCHEME=""
RELAY_HOST=""
RELAY_PORT=""
DOH_FROM_CACHE="0"
APP_FILES="${QINGYU_APP_FILES:-/data/user/0/cc.tanin.qingyu/files}"
MIX_DIR="$APP_FILES/mihomo"
MIX_PID="$MIX_DIR/mihomo.pid"
MIX_LOG="$MIX_DIR/mihomo.log"
PKG="cc.tanin.qingyu"
SVC_REMOTE="$PKG/.core.remote.QingyuRemoteService"
SVC_VPN="$PKG/.core.vpn.QingyuVpnService"
ACTION_START_VPN="cc.tanin.qingyu.action.START_VPN"
ACTION_STOP_VPN="cc.tanin.qingyu.action.STOP_VPN"
RELAY_URL=""
DEVICE_TOKEN=""
WGET_CMD=""
PROXY_HOST="127.0.0.1"
PROXY_DEFAULT_PORT="7890"
PROXY_FALLBACK_PORT="7222"
PROXY_PORT="$PROXY_DEFAULT_PORT"
PROC_NET_TCP="${QINGYU_PROC_NET_TCP:-/proc/net/tcp}"
AUTH_HDR="$BASE/auth.hdr"
WGETRC_FILE="$BASE/wgetrc"
PROCESSED_CMDS_FILE="$BASE/processed-cmds"
PROC_DIR="${QINGYU_PROC_DIR:-/proc}"
PHYS_IFACE=""
NET_CLASS_DIR="${QINGYU_NET_CLASS_DIR:-/sys/class/net}"
PROC_NET_ROUTE="${QINGYU_PROC_NET_ROUTE:-/proc/net/route}"

PATH="/system/bin:/system/xbin:/vendor/bin:/data/adb/magisk:/data/adb/ksu/bin:$PATH"
export PATH

log() {
  echo "$(date '+%Y-%m-%d %H:%M:%S' 2>/dev/null) $*" >> "$LOG_FILE" 2>/dev/null
}

trim_log() {
  [ -f "$LOG_FILE" ] || return 0
  _sz=$(wc -c < "$LOG_FILE" 2>/dev/null | tr -d ' ')
  if [ -n "$_sz" ] && [ "$_sz" -gt 65536 ] 2>/dev/null; then
    tail -n 80 "$LOG_FILE" > "$LOG_FILE.tmp" 2>/dev/null && mv "$LOG_FILE.tmp" "$LOG_FILE" 2>/dev/null
  fi
}

is_numeric_pid() {
  # pid 必须是 >1 的纯数字（防 pid 文件被写成选项/路径后被 kill 误用）
  case "$1" in ''|*[!0-9]*) return 1 ;; esac
  [ "${#1}" -le 10 ] || return 1
  [ "$1" -gt 1 ] 2>/dev/null
}

read_pid() {
  [ -f "$PID_FILE" ] || return 1
  _p=$(cat "$PID_FILE" 2>/dev/null | tr -d ' \r\n')
  is_numeric_pid "$_p" || return 1
  echo "$_p"
}

pid_cmdline_tokens() {
  # pid_cmdline_tokens <pid>：把 /proc/<pid>/cmdline 的 NUL 分隔参数逐行输出（每行一个 argv）
  is_numeric_pid "$1" || return 1
  [ -r "$PROC_DIR/$1/cmdline" ] || return 1
  tr '\0' '\n' < "$PROC_DIR/$1/cmdline" 2>/dev/null
}

daemon_pid_verified() {
  # DAEMON-72：守护 pid 文件只作候选，必须核对 cmdline 里有本脚本路径才算自家守护，
  # 防 pid 复用后 --stop 误杀无关进程。cmdline 读不到一律 fail-closed（root 守护可读）。
  is_numeric_pid "$1" || return 1
  _dv_tokens=$(pid_cmdline_tokens "$1") || return 1
  [ -n "$_dv_tokens" ] || return 1
  if printf '%s\n' "$_dv_tokens" | grep -Fxq -- "$SELF" 2>/dev/null; then
    return 0
  fi
  printf '%s\n' "$_dv_tokens" | grep -Eq '(^|/)(99-qingyu-remote|qingyu_remote_daemon)\.sh$' 2>/dev/null
}

is_running() {
  _p=$(read_pid) || return 1
  daemon_pid_verified "$_p"
}

stop_daemon() {
  _p=$(read_pid) || { rm -f "$PID_FILE"; return 0; }
  if ! daemon_pid_verified "$_p"; then
    # pid 已被复用或无法核实身份：只清陈旧 pid 文件，绝不 kill 无关进程
    rm -f "$PID_FILE"
    return 0
  fi
  kill "$_p" 2>/dev/null || true
  _i=0
  while [ "$_i" -lt 10 ] && kill -0 "$_p" 2>/dev/null; do
    sleep 1 2>/dev/null || true
    _i=$((_i + 1))
  done
  if daemon_pid_verified "$_p"; then kill -9 "$_p" 2>/dev/null || true; fi
  rm -f "$PID_FILE"
}

trim_spaces() {
  # 去掉首尾空格 / Tab（逐行解析 env 用，不做任何求值）
  _ts_v="$1"
  while case "$_ts_v" in ' '*) true ;; *) false ;; esac; do _ts_v="${_ts_v# }"; done
  while case "$_ts_v" in *' ') true ;; *) false ;; esac; do _ts_v="${_ts_v% }"; done
  _ts_tab=$(printf '\t')
  while case "$_ts_v" in "$_ts_tab"*) true ;; *) false ;; esac; do _ts_v="${_ts_v#?}"; done
  while case "$_ts_v" in *"$_ts_tab") true ;; *) false ;; esac; do _ts_v="${_ts_v%?}"; done
  printf '%s' "$_ts_v"
}

load_env() {
  # DAEMON-45：逐行白名单解析 remote.env，仅接受 RELAY_URL / DEVICE_TOKEN / PKG 三个键，
  # 值只作字面字符串赋值（可带一对单/双引号），其余行一律忽略，绝不执行文件内容。
  [ -f "$ENV_FILE" ] || return 1
  RELAY_URL=""
  DEVICE_TOKEN=""
  PKG="cc.tanin.qingyu"
  while IFS= read -r _le_line || [ -n "$_le_line" ]; do
    _le_line=$(printf '%s' "$_le_line" | tr -d '\r')
    _le_line=$(trim_spaces "$_le_line")
    case "$_le_line" in
      ''|'#'*) continue ;;
      'export '*) _le_line=$(trim_spaces "${_le_line#export }") ;;
    esac
    case "$_le_line" in
      *=*) ;;
      *) continue ;;
    esac
    _le_key=$(trim_spaces "${_le_line%%=*}")
    _le_val=$(trim_spaces "${_le_line#*=}")
    case "$_le_val" in
      \"*\") _le_val="${_le_val#\"}"; _le_val="${_le_val%\"}" ;;
      \'*\') _le_val="${_le_val#\'}"; _le_val="${_le_val%\'}" ;;
    esac
    case "$_le_key" in
      RELAY_URL) RELAY_URL="$_le_val" ;;
      DEVICE_TOKEN) DEVICE_TOKEN="$_le_val" ;;
      PKG) PKG="$_le_val" ;;
      *) continue ;;
    esac
  done < "$ENV_FILE"
  case "$RELAY_URL" in ''|*[[:space:]]*) return 1 ;; esac
  case "$DEVICE_TOKEN" in ''|*[[:space:]]*) return 1 ;; esac
  case "$PKG" in ''|*[!A-Za-z0-9_.]*) PKG="cc.tanin.qingyu" ;; esac
  RELAY_URL="${RELAY_URL%/}"
  # DAEMON-72：只允许 https relay（loopback http 仅供本机调试），明文 http 一律拒绝，
  # 避免 Bearer 令牌与指令在网络上明文传输。
  relay_url_allowed || return 1
  SVC_REMOTE="$PKG/.core.remote.QingyuRemoteService"
  SVC_VPN="$PKG/.core.vpn.QingyuVpnService"
  write_auth_hdr || return 1
  return 0
}

write_auth_hdr() {
  # DAEMON-45：把 Authorization 头写进 chmod 600 的 $BASE/auth.hdr，curl 用 -H @file 读取，
  # DEVICE_TOKEN 不再出现在 curl 命令行参数里（ps 不可见）。
  case "$DEVICE_TOKEN" in ''|*[[:space:]]*) return 1 ;; esac
  mkdir -p "$BASE" 2>/dev/null || true
  _wa_old_umask=$(umask)
  umask 077
  printf 'Authorization: Bearer %s\n' "$DEVICE_TOKEN" > "$AUTH_HDR" 2>/dev/null
  _wa_rc=$?
  umask "$_wa_old_umask"
  [ "$_wa_rc" = "0" ] || return 1
  chmod 600 "$AUTH_HDR" 2>/dev/null || return 1
  return 0
}

pick_wget() {
  # DAEMON-72：curl 优先（Authorization 走 auth.hdr 文件）。无 curl 时只接受 GNU wget：
  # 它能从 chmod 600 的 WGETRC 文件读 Authorization 头，令牌不进命令行；
  # busybox/toybox wget 只能用 --header 把令牌写进 argv（ps 可见），一律 fail-closed 不发送。
  [ -n "$WGET_CMD" ] && return 0
  if command -v curl >/dev/null 2>&1; then WGET_CMD="curl"; return 0; fi
  if command -v wget >/dev/null 2>&1 && wget --version 2>/dev/null | head -n 1 | grep -q "GNU Wget"; then
    WGET_CMD="wget"
    return 0
  fi
  return 1
}

write_wgetrc() {
  # DAEMON-72：GNU wget 的 Authorization/Content-Type/Accept 写进 chmod 600 的 $BASE/wgetrc，
  # 经 WGETRC 环境变量（只含路径）传给 wget，令牌不出现在 wget 命令行参数里。
  case "$DEVICE_TOKEN" in ''|*[[:space:]]*) return 1 ;; esac
  mkdir -p "$BASE" 2>/dev/null || true
  _ww_old_umask=$(umask)
  umask 077
  printf 'header = Authorization: Bearer %s\nheader = Content-Type: application/json\nheader = Accept: application/json\n' "$DEVICE_TOKEN" > "$WGETRC_FILE" 2>/dev/null
  _ww_rc=$?
  umask "$_ww_old_umask"
  [ "$_ww_rc" = "0" ] || return 1
  chmod 600 "$WGETRC_FILE" 2>/dev/null || return 1
  return 0
}

run_with_timeout() {
  # run_with_timeout <seconds> <cmd...>：有 timeout 命令就用它兜底，防止 dumpsys 等系统调用卡死主循环
  _rt_sec="$1"
  shift
  if command -v timeout >/dev/null 2>&1; then
    timeout "$_rt_sec" "$@" 2>/dev/null
    return $?
  fi
  "$@"
}

# ---------------------------------------------------------------- v0.3.10 DoH 直连解析 + 锁死干净 IP

is_ipv4_literal() {
  # 严格四段 0..255 的 IPv4 字面量返回 0
  _lit_in="$1"
  case "$_lit_in" in
    ''|*[!0-9.]*|.*|*.|*..*) return 1 ;;
  esac
  _lit_n=0
  _lit_rest="$_lit_in"
  while [ -n "$_lit_rest" ]; do
    _lit_oct="${_lit_rest%%.*}"
    case "$_lit_rest" in
      *.*) _lit_rest="${_lit_rest#*.}" ;;
      *) _lit_rest="" ;;
    esac
    case "$_lit_oct" in
      ''|*[!0-9]*) return 1 ;;
    esac
    while [ "${#_lit_oct}" -gt 1 ] && [ "${_lit_oct#0}" != "$_lit_oct" ]; do
      _lit_oct="${_lit_oct#0}"
    done
    [ "${#_lit_oct}" -le 3 ] || return 1
    [ "$_lit_oct" -le 255 ] 2>/dev/null || return 1
    _lit_n=$((_lit_n + 1))
  done
  [ "$_lit_n" = "4" ]
}

is_poisoned_ipv4() {
  # 污染 / 无效 IPv4 返回 0；干净 IPv4 返回 1
  _po_ip="$1"
  is_ipv4_literal "$_po_ip" || return 0
  case "$_po_ip" in
    0.0.0.0|127.*) return 0 ;;
    199.59.148.*|199.59.149.*|199.59.150.*) return 0 ;;
    104.244.42.*|104.244.43.*|31.13.*|157.240.*|69.63.*|173.252.*) return 0 ;;
    59.24.3.173|59.24.4.173|243.185.187.39|46.82.174.68|78.16.49.15|8.7.198.45|37.61.54.158|93.46.8.89) return 0 ;;
  esac
  return 1
}

extract_relay_host() {
  # 从 $RELAY_URL 提取 RELAY_SCHEME / RELAY_HOST / RELAY_PORT（https 默认 443、http 默认 80；
  # 无 scheme 或未知 scheme 时 RELAY_SCHEME 为空，relay_url_allowed 会拒绝，绝不默认当 https）
  RELAY_SCHEME=""
  _er_rest="$RELAY_URL"
  case "$_er_rest" in
    https://*) RELAY_SCHEME="https"; _er_rest="${_er_rest#https://}" ;;
    http://*) RELAY_SCHEME="http"; _er_rest="${_er_rest#http://}" ;;
    *) RELAY_HOST=""; RELAY_PORT=""; return 1 ;;
  esac
  _er_rest="${_er_rest%%/*}"
  _er_rest="${_er_rest##*@}"
  case "$_er_rest" in
    \[*\]:*)
      RELAY_HOST="${_er_rest#\[}"
      RELAY_HOST="${RELAY_HOST%%]:*}"
      RELAY_PORT="${_er_rest##*]:}"
      ;;
    \[*\])
      RELAY_HOST="${_er_rest#\[}"
      RELAY_HOST="${RELAY_HOST%\]}"
      RELAY_PORT=""
      ;;
    *:*)
      RELAY_HOST="${_er_rest%%:*}"
      RELAY_PORT="${_er_rest##*:}"
      ;;
    *)
      RELAY_HOST="$_er_rest"
      RELAY_PORT=""
      ;;
  esac
  case "$RELAY_PORT" in
    ''|*[!0-9]*)
      if [ "$RELAY_SCHEME" = "http" ]; then RELAY_PORT=80; else RELAY_PORT=443; fi
      ;;
  esac
  [ -n "$RELAY_HOST" ]
}

is_loopback_host() {
  # loopback 主机：localhost / 127.0.0.0/8 / ::1（http 明文 relay 只允许这些本机地址）
  case "$1" in
    localhost|::1) return 0 ;;
    127.*) is_ipv4_literal "$1" ;;
    *) return 1 ;;
  esac
}

relay_url_allowed() {
  # DAEMON-72：relay 只允许 https://，或 loopback 的 http://（本机调试）；
  # 非 loopback http / 无 scheme / 其他 scheme 一律拒绝，令牌绝不明文上网。
  extract_relay_host 2>/dev/null || return 1
  case "$RELAY_SCHEME" in
    https) return 0 ;;
    http) is_loopback_host "$RELAY_HOST" ;;
    *) return 1 ;;
  esac
}

doh_json_ipv4_candidates() {
  # stdin 为 DoH JSON 响应；按出现顺序输出所有 data 字段是 IPv4 字面量的候选（每行一个，未过滤污染）
  tr ',' '\n' | sed -n 's/.*"data"[[:space:]]*:[[:space:]]*"\([0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*\)".*/\1/p'
}

is_physical_iface_name() {
  # 物理网卡名：排除 lo / tun* / dummy*，且只允许安全字符（防 --interface 参数注入）
  case "$1" in
    ''|lo|tun*|dummy*) return 1 ;;
    *[!A-Za-z0-9_.-]*) return 1 ;;
  esac
  return 0
}

iface_is_up() {
  # DAEMON-50：蜂窝网卡（rmnet_data* 等）operstate 常为 unknown 而非 up，同样视为可用；
  # lo / tun* / dummy* 即使 up/unknown 也排除（与 is_physical_iface_name 口径一致）。
  is_physical_iface_name "$1" || return 1
  _iu_state=$(cat "$NET_CLASS_DIR/$1/operstate" 2>/dev/null | tr -d ' \r\n')
  [ "$_iu_state" = "up" ] || [ "$_iu_state" = "unknown" ]
}

consider_default_iface() {
  # consider_default_iface <iface> <metric>：候选须为物理网卡且 up/unknown，保留 metric 最小者
  is_physical_iface_name "$1" || return 0
  iface_is_up "$1" || return 0
  case "$2" in ''|*[!0-9]*) _cd_metric=0 ;; *) _cd_metric="$2" ;; esac
  if [ -z "$PHYS_IFACE" ] || [ "$_cd_metric" -lt "$_cd_best_metric" ] 2>/dev/null; then
    PHYS_IFACE="$1"
    _cd_best_metric="$_cd_metric"
  fi
}

consider_ip_route_line() {
  # consider_ip_route_line <line> [default]：从 ip route 输出一行里取 dev/metric 喂 consider_default_iface。
  # 带 default 参数时只接受以 default 开头的行（跳过 unreachable default 等）；ip route get 的首行不带。
  _ci_dev=""
  _ci_metric=0
  _ci_prev=""
  _ci_first=1
  for _ci_tok in $1; do
    if [ "$_ci_first" = "1" ]; then
      _ci_first=0
      if [ "${2:-}" = "default" ] && [ "$_ci_tok" != "default" ]; then
        return 0
      fi
    fi
    case "$_ci_prev" in
      dev) _ci_dev="$_ci_tok" ;;
      metric) _ci_metric="$_ci_tok" ;;
    esac
    _ci_prev="$_ci_tok"
  done
  [ -n "$_ci_dev" ] && consider_default_iface "$_ci_dev" "$_ci_metric"
  return 0
}

detect_physical_iface() {
  # DAEMON-45：动态探测物理默认出口网卡（不写死具体网卡名）：默认路由里挑物理、up、metric 最小者。
  # DAEMON-50：operstate 接受 up/unknown（蜂窝）；优先读 /proc/net/route（Destination=00000000
  # 为默认路由），未找到默认物理网卡时（Android 分表路由下 /proc 可能为空/无默认行）继续回退
  # ip route show default table all（过滤非 tun/lo），仍无则 ip route get 223.5.5.5 探测。
  # 结果写入 PHYS_IFACE 并输出；无可用物理网卡时 PHYS_IFACE 为空（调用方走无 --interface 兜底）。
  PHYS_IFACE=""
  _cd_best_metric=999999
  if [ -r "$PROC_NET_ROUTE" ]; then
    while IFS= read -r _di_line || [ -n "$_di_line" ]; do
      # 列：Iface Destination Gateway Flags RefCnt Use Metric Mask ...
      set -- $_di_line
      [ "${2:-}" = "00000000" ] || continue
      consider_default_iface "$1" "${7:-0}"
    done < "$PROC_NET_ROUTE"
  fi
  if [ -z "$PHYS_IFACE" ] && command -v ip >/dev/null 2>&1; then
    _di_routes=$(ip route show default table all 2>/dev/null)
    while IFS= read -r _di_line || [ -n "$_di_line" ]; do
      [ -n "$_di_line" ] && consider_ip_route_line "$_di_line" default
    done <<EOF
$_di_routes
EOF
  fi
  if [ -z "$PHYS_IFACE" ] && command -v ip >/dev/null 2>&1; then
    _di_get=$(ip route get 223.5.5.5 2>/dev/null | head -n 1)
    [ -n "$_di_get" ] && consider_ip_route_line "$_di_get"
  fi
  [ -n "$PHYS_IFACE" ] && echo "$PHYS_IFACE"
  [ -n "$PHYS_IFACE" ]
}

doh_resolve_ip() {
  # doh_resolve_ip <host> [force]：先看 $BASE/relay.ip 缓存（TTL 600s），再依次用 IP 字面量调 DoH JSON
  # （223.5.5.5/resolve → 1.1.1.1/dns-query，不依赖系统 DNS），拿第一个干净 IPv4 写入缓存。
  # 成功：stdout 输出 IP（DOH_FROM_CACHE=1 表示来自缓存）并返回 0；失败：清掉缓存并返回 1。
  _dr_host="$1"
  _dr_force="${2:-}"
  DOH_FROM_CACHE="0"
  _dr_now=$(date +%s 2>/dev/null)
  case "$_dr_now" in ''|*[!0-9]*) _dr_now=0 ;; esac
  if [ "$_dr_force" != "force" ] && [ -f "$IP_CACHE" ]; then
    read -r _dr_cts _dr_cip _dr_crest < "$IP_CACHE" 2>/dev/null
    case "$_dr_cts" in ''|*[!0-9]*) _dr_cts=0 ;; esac
    if [ -n "$_dr_cip" ] && ! is_poisoned_ipv4 "$_dr_cip"; then
      if [ "$_dr_now" -gt 0 ] && [ "$_dr_cts" -gt 0 ] && [ $((_dr_now - _dr_cts)) -ge 0 ] && [ $((_dr_now - _dr_cts)) -lt "$IP_CACHE_TTL" ]; then
        DOH_FROM_CACHE="1"
        echo "$_dr_cip"
        return 0
      fi
    fi
  fi
  # DAEMON-45：先经物理网卡 --interface 直连 DoH（绕开全局 TUN），失败再无 --interface 兜底一轮
  detect_physical_iface >/dev/null 2>&1 || true
  for _dr_iface in "$PHYS_IFACE" ""; do
    for _dr_url in \
      "${DOH_SCHEME}://223.5.5.5/resolve?name=${_dr_host}&type=A" \
      "${DOH_SCHEME}://1.1.1.1/dns-query?name=${_dr_host}&type=A"; do
      if [ -n "$_dr_iface" ]; then
        _dr_body=$(curl -sS --interface "$_dr_iface" -H "Accept: application/dns-json" --connect-timeout 3 --max-time 5 "$_dr_url" 2>/dev/null)
      else
        _dr_body=$(curl -sS -H "Accept: application/dns-json" --connect-timeout 3 --max-time 5 "$_dr_url" 2>/dev/null)
      fi
      [ -n "$_dr_body" ] || continue
      _dr_ip=$(printf '%s' "$_dr_body" | doh_json_ipv4_candidates | while IFS= read -r _dr_cand || [ -n "$_dr_cand" ]; do
        if [ -n "$_dr_cand" ] && ! is_poisoned_ipv4 "$_dr_cand"; then
          echo "$_dr_cand"
          break
        fi
        _dr_cand=""
      done)
      if [ -n "$_dr_ip" ] && ! is_poisoned_ipv4 "$_dr_ip"; then
        if [ "$_dr_now" -gt 0 ]; then
          echo "$_dr_now $_dr_ip" > "$IP_CACHE" 2>/dev/null || true
        fi
        echo "$_dr_ip"
        return 0
      fi
    done
    # 无物理网卡时只有一轮（无 --interface），不要重复查
    [ -z "$PHYS_IFACE" ] && break
  done
  rm -f "$IP_CACHE" 2>/dev/null || true
  return 1
}

http_post() {
  # $1 = path（如 /v1/device/heartbeat）  $2 = JSON body → 标准输出为响应体
  # v0.3.10：
  # - curl 分支先对中继 host 做 DoH 直连解析，拿到干净 IPv4 就 --resolve 锁死（完全绕开系统 DNS）；
  # - 未拿到 / 失败且本机代理端口（PROXY_PORT 动态解析：proxy.port → 7222 → 7890）在监听 → 改走本机代理（-x）；
  # - 第 1 步用的是缓存 IP 且失败 → 清空缓存强制刷新 DoH，用新 IP 再 --resolve 重试一次；
  # - DAEMON-45 通道顺序：物理网卡 --interface + DoH 锁 IP → 127.0.0.1:${PROXY_PORT} 本机代理
  #   → 缓存失效刷新重试 → curl -4（带 --interface）→ 无 --interface 兜底；
  # - 响应写临时文件 + 硬超时杀死客户端本体，绝不挂死主循环；wget 回退保持 -T 15 -t 1
  #   （DAEMON-72：wget 仅 GNU 版且 Authorization 走 WGETRC 文件，不进命令行）。
  _path="$1"
  _body="$2"
  _url="${RELAY_URL}${_path}"
  # DAEMON-72：发送前再验一次 relay scheme（防 RELAY_URL 被绕过 load_env 直接注入）：
  # 非 loopback http 一律不发，令牌绝不明文传输。
  if ! relay_url_allowed; then
    log "拒绝不安全的 relay 地址（仅允许 https 或 loopback http），本次请求未发送"
    return 2
  fi
  pick_wget || return 127
  RESP_TMP="$BASE/http.resp.tmp"
  if ! ( : > "$RESP_TMP" ) 2>/dev/null; then
    # DAEMON-45：回落用 mktemp 生成不可预测的临时文件，不再用固定可预测路径
    _mt_tmp=$(mktemp "$BASE/qingyu-http.XXXXXX" 2>/dev/null) || _mt_tmp=$(mktemp 2>/dev/null) || _mt_tmp=""
    [ -n "$_mt_tmp" ] && RESP_TMP="$_mt_tmp"
  fi
  ( : > "$RESP_TMP" ) 2>/dev/null || true
  if [ "$WGET_CMD" = "curl" ]; then
    _done="0"
    _rc=1
    _tried_pin="0"
    _pin_cached="0"
    _pin_ip=""
    extract_relay_host 2>/dev/null || { RELAY_SCHEME=""; RELAY_HOST=""; RELAY_PORT=443; }
    if [ "$RELAY_SCHEME" = "https" ] && [ -n "$RELAY_HOST" ] && ! is_ipv4_literal "$RELAY_HOST"; then
      doh_resolve_ip "$RELAY_HOST" > "$DOH_OUT" 2>/dev/null
      _prc=$?
      _pin_ip=$(cat "$DOH_OUT" 2>/dev/null | tr -d ' \r\n')
      rm -f "$DOH_OUT" 2>/dev/null || true
      if [ "$_prc" = "0" ] && [ -n "$_pin_ip" ]; then
        _tried_pin="1"
        _pin_cached="$DOH_FROM_CACHE"
        ( : > "$RESP_TMP" ) 2>/dev/null || true
        curl_post pin "$_url" "$_body" "$_pin_ip"
        _rc=$?
        if [ "$_rc" = "0" ] && [ -s "$RESP_TMP" ]; then
          _done="1"
        else
          log "DoH 锁 IP 直连失败（ip=$_pin_ip cached=$_pin_cached rc=$_rc），尝试下一通道"
        fi
      fi
    fi
    if [ "$_done" != "1" ]; then
      resolve_proxy_port
      if local_proxy_listening; then
        log "直连失败（rc=$_rc），本机代理 ${PROXY_HOST}:${PROXY_PORT} 在监听，改走本机代理重试"
        ( : > "$RESP_TMP" ) 2>/dev/null || true
        curl_post proxy "$_url" "$_body"
        _rc=$?
        if [ "$_rc" = "0" ] && [ -s "$RESP_TMP" ]; then
          _done="1"
          log "已通过本机代理 ${PROXY_HOST}:${PROXY_PORT} 恢复心跳"
        fi
      fi
    fi
    if [ "$_done" != "1" ] && [ "$_tried_pin" = "1" ] && [ "$_pin_cached" = "1" ]; then
      log "缓存 IP 失败（ip=$_pin_ip），清空缓存强制刷新 DoH 后重试 --resolve"
      rm -f "$IP_CACHE" 2>/dev/null || true
      ( : > "$RESP_TMP" ) 2>/dev/null || true
      doh_resolve_ip "$RELAY_HOST" force > "$DOH_OUT" 2>/dev/null
      _prc2=$?
      _pin_ip2=$(cat "$DOH_OUT" 2>/dev/null | tr -d ' \r\n')
      rm -f "$DOH_OUT" 2>/dev/null || true
      if [ "$_prc2" = "0" ] && [ -n "$_pin_ip2" ]; then
        curl_post pin "$_url" "$_body" "$_pin_ip2"
        _rc=$?
        if [ "$_rc" = "0" ] && [ -s "$RESP_TMP" ]; then
          _done="1"
          log "DoH 刷新缓存 IP 重试成功（ip=$_pin_ip2）"
        fi
      fi
    fi
    if [ "$_done" != "1" ]; then
      ( : > "$RESP_TMP" ) 2>/dev/null || true
      curl_post ipv4 "$_url" "$_body"
      _rc=$?
      if [ "$_rc" = "0" ] && [ -s "$RESP_TMP" ]; then
        _done="1"
      elif [ -n "$PHYS_IFACE" ]; then
        # DAEMON-45：最后一档无 --interface 兜底（物理网卡探测/绑定异常时仍能走系统默认路由）
        log "带 --interface $PHYS_IFACE 直连失败（rc=$_rc），改无 --interface 兜底重试"
        ( : > "$RESP_TMP" ) 2>/dev/null || true
        curl_post ipv4-noiface "$_url" "$_body"
        _rc=$?
      fi
    fi
  else
    # DAEMON-72：GNU wget 回退，Authorization 只在 chmod 600 的 WGETRC 文件里，
    # 命令行只有 -T 15 -t 1 与 URL/body，ps 看不到令牌；--max-redirect=0 防重定向带头外泄。
    if write_wgetrc; then
      WGETRC="$WGETRC_FILE" $WGET_CMD -q -T 15 -t 1 --max-redirect=0 -O "$RESP_TMP" \
        --post-data "$_body" "$_url" 2>/dev/null &
      _hp=$!
      wait_http_proc "$_hp" 20
      _rc=$?
    else
      _rc=1
    fi
  fi
  cat "$RESP_TMP" 2>/dev/null
  rm -f "$RESP_TMP" 2>/dev/null
  return $_rc
}

proc_port_hex() {
  # proc_port_hex <port>：十进制端口 → /proc/net/tcp 的 4 位大写十六进制（如 7222 → 1C36，7890 → 1ED2）
  _ph_port="$1"
  _ph_hex=$(printf '%04X' "$_ph_port" 2>/dev/null)
  case "$_ph_hex" in
    ''|*[!0-9A-Fa-f]*) _ph_hex=$(awk -v p="$_ph_port" 'BEGIN { printf "%04X", p }' 2>/dev/null) ;;
  esac
  [ -n "$_ph_hex" ] || return 1
  echo "$_ph_hex" | tr 'a-f' 'A-F'
}

port_is_listening() {
  # port_is_listening <port>：检测本机 127.0.0.1:<port> 是否在 LISTEN。
  # /proc/net/tcp 中 127.0.0.1:7222 = 0100007F:1C36，状态 0A = LISTEN（grep -i 兼容大小写）。
  _pl_port="$1"
  case "$_pl_port" in ''|*[!0-9]*) return 1 ;; esac
  [ "$_pl_port" -ge 1 ] && [ "$_pl_port" -le 65535 ] 2>/dev/null || return 1
  _pl_hex=$(proc_port_hex "$_pl_port") || return 1
  if [ -r "$PROC_NET_TCP" ] && grep -qi "0100007F:${_pl_hex} 00000000:0000 0A" "$PROC_NET_TCP" 2>/dev/null; then
    return 0
  fi
  if command -v ss >/dev/null 2>&1 && ss -ltn 2>/dev/null | grep -Eq "127\.0\.0\.1:${_pl_port}([^0-9]|$)"; then
    return 0
  fi
  return 1
}

read_proxy_port_file() {
  # read_proxy_port_file <file>：读取代理端口文件，仅接受 1..65535 纯数字（忽略空白 / CR / 前导 0）
  _rp_file="$1"
  [ -f "$_rp_file" ] || return 1
  _rp_val=$(head -n 1 "$_rp_file" 2>/dev/null | tr -d ' \t\r\n')
  case "$_rp_val" in ''|*[!0-9]*) return 1 ;; esac
  while [ "${#_rp_val}" -gt 1 ] && [ "${_rp_val#0}" != "$_rp_val" ]; do
    _rp_val="${_rp_val#0}"
  done
  [ "${#_rp_val}" -le 5 ] || return 1
  [ "$_rp_val" -ge 1 ] && [ "$_rp_val" -le 65535 ] 2>/dev/null || return 1
  echo "$_rp_val"
}

resolve_proxy_port() {
  # v0.3.12：动态解析本机 mihomo HTTP/mixed 端口：
  #   1) $BASE/proxy.port（优先）  2) $MIX_DIR/proxy.port（App 引擎启动时写入，root 守护可读）
  #   3) 探测 7222（wifiHttpPort 默认值）是否在监听  4) 回落 7890
  _rpp_port=""
  if _rpp_port=$(read_proxy_port_file "$BASE/proxy.port"); then
    PROXY_PORT="$_rpp_port"
    return 0
  fi
  if _rpp_port=$(read_proxy_port_file "$MIX_DIR/proxy.port"); then
    PROXY_PORT="$_rpp_port"
    return 0
  fi
  if port_is_listening "$PROXY_FALLBACK_PORT"; then
    PROXY_PORT="$PROXY_FALLBACK_PORT"
    return 0
  fi
  PROXY_PORT="$PROXY_DEFAULT_PORT"
  return 0
}

local_proxy_listening() {
  # v0.3.12：按当前 PROXY_PORT 动态检测本机 mihomo HTTP/mixed 端口是否在监听（不再写死 7890）。
  port_is_listening "$PROXY_PORT"
}

wait_http_proc() {
  # wait_http_proc <pid> <max_seconds>：等客户端进程结束；超时 kill（TERM → KILL），返回其退出码（超时=124）
  _wp="$1"
  _wsec="$2"
  _wn=0
  _wrc=124
  while [ "$_wn" -lt "$_wsec" ]; do
    if ! kill -0 "$_wp" 2>/dev/null; then
      wait "$_wp" 2>/dev/null
      _wrc=$?
      break
    fi
    sleep 1 2>/dev/null || true
    _wn=$((_wn + 1))
  done
  if [ "$_wrc" = "124" ] && kill -0 "$_wp" 2>/dev/null; then
    kill "$_wp" 2>/dev/null || true
    sleep 1 2>/dev/null || true
    kill -9 "$_wp" 2>/dev/null || true
    wait "$_wp" 2>/dev/null || true
  fi
  return "$_wrc"
}

curl_post() {
  # curl_post <pin|proxy|ipv4|ipv4-noiface> <url> <body> [pin_ip]：后台 curl 写 $RESP_TMP，
  # 返回 curl 退出码（硬超时=124）。DAEMON-45：pin/ipv4 直连带动态物理网卡 --interface
  # （绕开全局 TUN），proxy 走 127.0.0.1 不绑网卡，ipv4-noiface 为无 --interface 兜底；
  # Authorization 一律走 chmod 600 的 auth.hdr（-H @file），不进命令行。
  _cmode="$1"
  _curl_url="$2"
  _curl_body="$3"
  _curl_pin="${4:-}"
  _cwait=14
  case "$_cmode" in
    pin)
      # v0.3.10：--resolve 锁死 DoH 拿到的干净 IP，完全绕开系统 DNS（cached=$DOH_FROM_CACHE）
      detect_physical_iface >/dev/null 2>&1 || true
      set -- curl -sS
      [ -n "$PHYS_IFACE" ] && set -- "$@" --interface "$PHYS_IFACE"
      set -- "$@" --resolve "${RELAY_HOST}:${RELAY_PORT}:${_curl_pin}" --connect-timeout 6 --max-time 12 -X POST
      ;;
    proxy)
      set -- curl -sS -x "http://${PROXY_HOST}:${PROXY_PORT}" --connect-timeout 4 --max-time 10 -X POST
      _cwait=12
      ;;
    ipv4-noiface)
      # DAEMON-45：无 --interface 兜底，走系统默认路由
      set -- curl -4 -sS --connect-timeout 6 --max-time 12 -X POST
      ;;
    *)
      # v0.3.5：默认 -4（仅 IPv4），绕开电信 IPv6 DNS 污染（workers.dev → Facebook 黑洞 IPv6）
      detect_physical_iface >/dev/null 2>&1 || true
      set -- curl -4 -sS
      [ -n "$PHYS_IFACE" ] && set -- "$@" --interface "$PHYS_IFACE"
      set -- "$@" --connect-timeout 6 --max-time 12 -X POST
      ;;
  esac
  if write_auth_hdr; then
    set -- "$@" -H "@$AUTH_HDR"
  fi
  set -- "$@" -H "Content-Type: application/json" \
    -H "Accept: application/json" \
    -H "User-Agent: QingYu-RootDaemon" \
    --data "$_curl_body" "$_curl_url"
  "$@" > "$RESP_TMP" 2>/dev/null &
  _cp=$!
  wait_http_proc "$_cp" "$_cwait"
  return $?
}

verified_mihomo_pid() {
  # DAEMON-72：核对 /proc/<pid>/cmdline 是否为本应用自己的 mihomo 内核，三件套缺一不可：
  #   1) argv0 basename 为 libmihomo.so（内置）或 mihomo（热更），且 argv0 路径含本应用包名段
  #      （$PKG 或 $PKG-… 安装目录段）或位于 $APP_FILES 之下；
  #   2) -d 参数精确等于 $MIX_DIR（本应用 files/mihomo 配置目录）；
  #   3) -f 参数精确等于 $MIX_DIR/config.yaml（-t 预检的 candidate 配置天然排除）。
  # 第三方内核（路径不含本包名、-d 指向自家目录）与仅在参数里提到 libmihomo.so 的进程都不匹配；
  # cmdline 读不到/为空一律 fail-closed（root 守护可读全部 cmdline）。
  is_numeric_pid "$1" || return 1
  _vm_tokens=$(pid_cmdline_tokens "$1") || return 1
  [ -n "$_vm_tokens" ] || return 1
  _vm_argv0=$(printf '%s\n' "$_vm_tokens" | head -n 1)
  case "${_vm_argv0##*/}" in
    libmihomo.so|mihomo) ;;
    *) return 1 ;;
  esac
  case "$_vm_argv0" in
    *"/$PKG/"*|*"/$PKG-"*/*|"$APP_FILES"/*) ;;
    *) return 1 ;;
  esac
  _vm_args=$(printf '%s\n' "$_vm_tokens" | awk '
    NR > 1 {
      if (prev == "-d") work = $0
      else if (prev == "-f") conf = $0
      else if (substr($0, 1, 3) == "-d=") work = substr($0, 4)
      else if (substr($0, 1, 3) == "-f=") conf = substr($0, 4)
    }
    { prev = $0 }
    END { print work; print conf }')
  _vm_work=$(printf '%s\n' "$_vm_args" | head -n 1)
  _vm_conf=$(printf '%s\n' "$_vm_args" | tail -n 1)
  [ "${_vm_work%/}" = "${MIX_DIR%/}" ] && [ "${_vm_conf%/}" = "${MIX_DIR%/}/config.yaml" ]
}

own_mihomo_pids() {
  # DAEMON-72：候选 pid 只来自 mihomo.pid 文件数字与 pidof/pgrep 结果，但每个候选都必须
  # 通过 verified_mihomo_pid 的 cmdline 核对才输出；任意 pidof libmihomo.so 不再直接当自家。
  _op_cands=""
  if [ -f "$MIX_PID" ]; then
    _op_file_pid=$(cat "$MIX_PID" 2>/dev/null | tr -d ' \r\n')
    is_numeric_pid "$_op_file_pid" && _op_cands="$_op_cands $_op_file_pid"
  fi
  if command -v pidof >/dev/null 2>&1; then
    _op_cands="$_op_cands $(pidof libmihomo.so 2>/dev/null) $(pidof mihomo 2>/dev/null)"
  fi
  if command -v pgrep >/dev/null 2>&1; then
    _op_cands="$_op_cands $(pgrep -f libmihomo.so 2>/dev/null)"
  fi
  if [ -z "$(printf '%s' "$_op_cands" | tr -d ' ')" ] && ! command -v pidof >/dev/null 2>&1 && ! command -v pgrep >/dev/null 2>&1; then
    # 无 pidof/pgrep 的极端环境才全量扫 /proc 数字目录（仍逐个核对 cmdline）
    for _op_dir in "$PROC_DIR"/[0-9]*; do
      [ -d "$_op_dir" ] && _op_cands="$_op_cands ${_op_dir##*/}"
    done
  fi
  _op_seen=" "
  for _op_pid in $_op_cands; do
    is_numeric_pid "$_op_pid" || continue
    case "$_op_seen" in *" $_op_pid "*) continue ;; esac
    _op_seen="$_op_seen$_op_pid "
    if verified_mihomo_pid "$_op_pid"; then echo "$_op_pid"; fi
  done
}

mihomo_pid() {
  _mp=$(own_mihomo_pids | head -n 1)
  is_numeric_pid "$_mp" || return 1
  echo "$_mp"
}

mihomo_running() {
  mihomo_pid >/dev/null 2>&1
}

kill_own_mihomo() {
  # kill_own_mihomo [signal]：只对刚通过 cmdline 核对的自家内核发信号（发信号前再核对一次，
  # 缩小 pid 复用窗口）；signal 为空=TERM，-9=KILL。
  _km_sig="${1:-}"
  for _km_pid in $(own_mihomo_pids); do
    verified_mihomo_pid "$_km_pid" || continue
    if [ -n "$_km_sig" ]; then
      kill "$_km_sig" "$_km_pid" 2>/dev/null || true
    else
      kill "$_km_pid" 2>/dev/null || true
    fi
  done
}

app_service_alive() {
  command -v dumpsys >/dev/null 2>&1 || return 1
  run_with_timeout 8 dumpsys activity services "$PKG" | grep -q "QingyuRemoteService"
}

app_installed() {
  command -v pm >/dev/null 2>&1 || return 1
  pm path "$PKG" >/dev/null 2>&1
}

revive_app_service() {
  app_installed || return 1
  command -v am >/dev/null 2>&1 || return 1
  am start-foreground-service -n "$SVC_REMOTE" >/dev/null 2>&1
}

# mihomo 日志尾部 5 行：脱敏（链接 / password=xx / secret=xx / token=xx / uuid=xx / 长十六进制）+ 单行化 +
# 去掉反斜杠与双引号（可直接嵌入 JSON），截断 400 字符
log_tail() {
  [ -f "$MIX_LOG" ] || { echo ""; return 0; }
  tail -n 5 "$MIX_LOG" 2>/dev/null | tr '\r\n' '  ' | tr -d '\\' | sed \
    -e 's/["]/ /g' \
    -e 's#[A-Za-z][A-Za-z0-9+.-]*://[^ ]*#[链接已脱敏]#g' \
    -e 's/password=[^ ]*/password=[已脱敏]/g' \
    -e 's/passwd=[^ ]*/passwd=[已脱敏]/g' \
    -e 's/secret=[^ ]*/secret=[已脱敏]/g' \
    -e 's/token=[^ ]*/token=[已脱敏]/g' \
    -e 's/uuid=[^ ]*/uuid=[已脱敏]/g' \
    -e 's/api_key=[^ ]*/api_key=[已脱敏]/g' \
    -e 's/[0-9a-fA-F]\{24,\}/[密钥已脱敏]/g' 2>/dev/null | cut -c 1-400 2>/dev/null
}

# 从心跳响应 JSON 中解析 commands 数组的顶层命令对象，输出 "id<TAB>type" 行（仅用 awk，兼容 toybox / busybox）
parse_cmds() {
  awk '
  { s = s $0 }
  END {
    i = index(s, "\"commands\"")
    if (i == 0) exit
    j = index(substr(s, i), "[")
    if (j == 0) exit
    p = i + j
    n = length(s)
    depth = 0
    instr = 0
    esc = 0
    obj = ""
    for (k = p; k <= n; k++) {
      c = substr(s, k, 1)
      if (instr) {
        obj = obj c
        if (esc) { esc = 0 }
        else if (c == "\\") { esc = 1 }
        else if (c == "\"") { instr = 0 }
        continue
      }
      if (c == "\"") { instr = 1; if (depth >= 1) obj = obj c; continue }
      if (c == "{") {
        depth++
        if (depth == 1) obj = "{"
        else obj = obj c
        continue
      }
      if (c == "}") {
        if (depth >= 1) {
          depth--
          obj = obj c
          if (depth == 0) {
            id = ""; ty = ""
            if (match(obj, /"id"[ \t]*:[ \t]*"[^"]*"/)) {
              t = substr(obj, RSTART, RLENGTH); sub(/.*:[ \t]*"/, "", t); sub(/"$/, "", t); id = t
            }
            if (match(obj, /"type"[ \t]*:[ \t]*"[^"]*"/)) {
              t = substr(obj, RSTART, RLENGTH); sub(/.*:[ \t]*"/, "", t); sub(/"$/, "", t); ty = t
            }
            if (id != "") print id "\t" ty
            obj = ""
          }
        }
        continue
      }
      if (depth >= 1) obj = obj c
      if (depth == 0 && c == "]") break
    }
  }'
}

json_escape() {
  # DAEMON-72：JSON 字符串转义 helper——反斜杠、双引号、换行/回车/Tab 统一转义，
  # ack/心跳所有字符串字段都经此嵌入，字段含引号/反斜杠也不会破坏 JSON 结构。
  printf '%s' "$1" | awk '
    BEGIN { ORS = "" }
    NR > 1 { printf "\\n" }
    {
      gsub(/\\/, "\\\\")
      gsub(/"/, "\\\"")
      gsub(/\r/, "\\r")
      gsub(/\t/, "\\t")
      printf "%s", $0
    }'
}

command_seen() {
  # DAEMON-72：command id 是否已处理过（持久化在 $BASE/processed-cmds，重启后仍有效）。
  # 文件里存 json_escape 后的 id（一行一个），含引号/反斜杠/换行的 id 也不会串行误判。
  [ -n "$1" ] && [ -f "$PROCESSED_CMDS_FILE" ] || return 1
  _cs_esc=$(json_escape "$1")
  grep -Fxq -- "$_cs_esc" "$PROCESSED_CMDS_FILE" 2>/dev/null
}

remember_command() {
  # DAEMON-72：把已处理 command id 持久化（只保留最近 64 条，chmod 600），
  # relay 重试同一 id 时只重发 ack、不重复执行。写失败不阻塞 ack（下次重试仍可能重复执行）。
  [ -n "$1" ] || return 1
  command_seen "$1" && return 0
  mkdir -p "$BASE" 2>/dev/null || true
  _rc_tmp=$(mktemp "$BASE/.processed-cmds.XXXXXX" 2>/dev/null) || return 1
  {
    [ -f "$PROCESSED_CMDS_FILE" ] && cat "$PROCESSED_CMDS_FILE" 2>/dev/null
    json_escape "$1"
    printf '\n'
  } | tail -n 64 > "$_rc_tmp" 2>/dev/null
  chmod 600 "$_rc_tmp" 2>/dev/null || true
  mv "$_rc_tmp" "$PROCESSED_CMDS_FILE" 2>/dev/null || { rm -f "$_rc_tmp" 2>/dev/null; return 1; }
  chmod 600 "$PROCESSED_CMDS_FILE" 2>/dev/null || true
  return 0
}

handle_root_commands() {
  # $1 = 心跳响应体；仅当 App 远程服务不在时调用（避免与 App 重复执行）
  # printf 而非 echo：避免 echo 解释响应里的反斜杠转义、改坏 command id
  printf '%s' "$1" | parse_cmds > "$CMDS_TMP" 2>/dev/null || return 0
  [ -s "$CMDS_TMP" ] || { rm -f "$CMDS_TMP"; return 0; }
  while IFS='	' read -r _cid _ctype; do
    [ -n "$_cid" ] || continue
    case "$_ctype" in
      restart_core|start_core|stop_core|logs) ;;
      *) continue ;;
    esac
    _now=$(date +%s 2>/dev/null)
    case "$_now" in ''|*[!0-9]*) _now=0 ;; esac
    if command_seen "$_cid"; then
      # DAEMON-72：同一 command id 已处理过（relay 重试/ack 丢失）：不重复执行，只重发 ack
      if mihomo_running; then _mr="true"; else _mr="false"; fi
      _dup_msg=$(json_escape "重复指令已忽略（id 已处理，未重复执行）")
      _dup_id=$(json_escape "$_cid")
      _body="{\"id\":\"$_dup_id\",\"status\":\"done\",\"ok\":true,\"source\":\"root-daemon\",\"message\":\"$_dup_msg\",\"result\":{\"mihomoRunning\":$_mr,\"duplicate\":true},\"at\":$_now}"
      http_post "/v1/device/ack" "$_body" >/dev/null 2>&1
      log "ack duplicate $_ctype id=$_cid（已去重，未重复执行）"
      continue
    fi
    _status="done"
    _ok="true"
    _msg=""
    _tail=""
    case "$_ctype" in
      logs)
        _tail=$(log_tail)
        _msg="mihomo 日志尾部（root 守护直读，已脱敏转义）"
        ;;
      stop_core)
        # DAEMON-72：只 kill cmdline 核对通过的自家内核（kill_own_mihomo 内再核对一次）
        kill_own_mihomo
        sleep 1 2>/dev/null || true
        if mihomo_running; then
          kill_own_mihomo -9
          sleep 1 2>/dev/null || true
        fi
        rm -f "$MIX_PID"
        command -v am >/dev/null 2>&1 && am start-service -n "$SVC_VPN" -a "$ACTION_STOP_VPN" >/dev/null 2>&1
        if mihomo_running; then
          _status="error"; _ok="false"; _msg="停止失败：mihomo 仍在运行"
        else
          _msg="内核已停止（root 守护直停）"
        fi
        ;;
      start_core|restart_core)
        if [ "$_ctype" = "restart_core" ]; then
          kill_own_mihomo
          sleep 1 2>/dev/null || true
          if mihomo_running; then
            kill_own_mihomo -9
            sleep 1 2>/dev/null || true
          fi
          rm -f "$MIX_PID"
        fi
        if mihomo_running; then
          _msg="内核已在运行"
        elif ! app_installed; then
          _status="error"; _ok="false"; _msg="未安装 $PKG，无法启动内核"
        elif ! command -v am >/dev/null 2>&1; then
          _status="error"; _ok="false"; _msg="am 不可用，无法启动内核"
        else
          am start-foreground-service -n "$SVC_VPN" -a "$ACTION_START_VPN" --es extra_run_mode root >/dev/null 2>&1
          sleep 4
          if mihomo_running; then
            _msg="内核已启动（root 守护拉起 VpnService）"
          else
            _status="error"; _ok="false"; _msg="启动请求已发出，但 4 秒内未见 mihomo 进程"
          fi
        fi
        ;;
    esac
    if mihomo_running; then _mr="true"; else _mr="false"; fi
    # DAEMON-72：ack 所有字符串字段统一 json_escape（id/message/日志尾部含引号/反斜杠也不破 JSON）
    _esc_tail=$(json_escape "$_tail")
    _esc_id=$(json_escape "$_cid")
    _esc_status=$(json_escape "$_status")
    _esc_msg=$(json_escape "$_msg")
    if [ "$_ctype" = "logs" ]; then
      _result="{\"lines\":[\"$_esc_tail\"],\"mihomoRunning\":$_mr}"
    else
      _result="{\"mihomoRunning\":$_mr}"
    fi
    _body="{\"id\":\"$_esc_id\",\"status\":\"$_esc_status\",\"ok\":$_ok,\"source\":\"root-daemon\",\"message\":\"$_esc_msg\",\"result\":$_result,\"at\":$_now}"
    # DAEMON-72：先持久化已处理 id 再发 ack——ack 丢失后 relay 重试只会重发 ack、不重复执行
    remember_command "$_cid" || log "记录已处理 command id 失败 id=$_cid（重试可能重复执行）"
    http_post "/v1/device/ack" "$_body" >/dev/null 2>&1
    log "ack $_ctype id=$_cid status=$_status msg=$_msg"
  done < "$CMDS_TMP"
  rm -f "$CMDS_TMP"
}

main_loop() {
  if is_running; then
    _cur=$(read_pid)
    [ "$_cur" != "$$" ] && exit 0
  fi
  mkdir -p "$BASE" 2>/dev/null || true
  echo "$$" > "$PID_FILE"
  trap 'rm -f "$PID_FILE"; log "守护收到终止信号，已退出 pid=$$"; exit 0' TERM INT HUP
  log "守护启动 pid=$$ ver=0.3.12-port-dyn"
  _fails=0
  _last_ok=$(date +%s 2>/dev/null)
  _env_warn=0
  # service.d 在 late_start 阶段运行：等系统开机完成（最多约 2 分钟）再开始心跳
  _w=0
  while [ "$_w" -lt 60 ]; do
    if ! command -v getprop >/dev/null 2>&1; then break; fi
    [ "$(getprop sys.boot_completed 2>/dev/null | tr -d ' \r\n')" = "1" ] && break
    sleep 2 2>/dev/null || sleep 1
    _w=$((_w + 1))
  done
  _tick=0
  while true; do
    if [ ! -f "$SELF" ]; then
      log "脚本已被移除，守护退出"
      break
    fi
    # v0.3.4：配置临时读不到不再退出（防止切网 / 存储抖动把守护弄死）；每 12 轮提醒一次
    if ! load_env; then
      _env_warn=$((_env_warn + 1))
      if [ $((_env_warn % 12)) -eq 1 ]; then log "读取 $ENV_FILE 失败，5 秒后重试（守护不退出）"; fi
      trim_log
      sleep 5 2>/dev/null || sleep 5
      continue
    fi
    _env_warn=0
    # 每 3 轮（约 30 秒）检查一次 App 远程前台服务，不在就尝试复活
    if [ $((_tick % 3)) -eq 0 ]; then
      if ! app_service_alive; then
        if revive_app_service; then log "已请求复活 App 远程服务"; fi
      fi
    fi
    _tick=$((_tick + 1))
    if mihomo_running; then _mr="true"; else _mr="false"; fi
    if app_service_alive; then _sa="true"; else _sa="false"; fi
    _tail=$(log_tail)
    _now=$(date +%s 2>/dev/null)
    case "$_now" in ''|*[!0-9]*) _now=0 ;; esac
    _esc_tail=$(json_escape "$_tail")
    _body="{\"source\":\"root-daemon\",\"daemonAlive\":true,\"daemonPid\":$$,\"runMode\":\"root\",\"mihomoRunning\":$_mr,\"appServiceAlive\":$_sa,\"lastLogTail\":\"$_esc_tail\",\"at\":$_now}"
    _resp=$(http_post "/v1/device/heartbeat" "$_body")
    _rc=$?
    _nap=10
    if [ "$_rc" = "0" ] && [ -n "$_resp" ]; then
      if [ "$_fails" -gt 0 ]; then
        log "心跳恢复（之前连续失败 $_fails 次，最后成功于 ${_last_ok:-未知}，本次 $_now）"
      else
        log "心跳成功 appServiceAlive=$_sa mihomoRunning=$_mr"
      fi
      _fails=0
      _last_ok="$_now"
      if [ "$_sa" = "false" ]; then
        handle_root_commands "$_resp"
      fi
    else
      _fails=$((_fails + 1))
      log "心跳失败 rc=$_rc（连续第 $_fails 次，3 秒后重试）"
      _nap=3
    fi
    trim_log
    sleep "$_nap" 2>/dev/null || sleep 3
  done
  rm -f "$PID_FILE"
  log "守护退出"
}

# 便于本地单测：QINGYU_DAEMON_LIB=1 时只加载函数与变量，不执行入口分发 / 主循环
if [ "${QINGYU_DAEMON_LIB:-0}" != "1" ]; then
case "$1" in
  --daemon)
    main_loop
    ;;
  --start|--restart)
    if [ "$1" = "--restart" ]; then
      stop_daemon
      sleep 1 2>/dev/null || true
    fi
    if is_running; then
      echo "守护已运行 pid=$(read_pid 2>/dev/null)"
      exit 0
    fi
    mkdir -p "$BASE" 2>/dev/null
    ( sh "$SELF" --daemon </dev/null >> "$LOG_FILE" 2>&1 & echo $! > "$PID_FILE" )
    echo "已启动守护"
    ;;
  --stop)
    stop_daemon
    echo "已停止守护"
    ;;
  --status)
    if is_running; then echo "running pid=$(read_pid 2>/dev/null)"; else echo "stopped"; fi
    ;;
  "")
    # 开机由 Magisk / KernelSU service.d 直接执行：前台跑主循环（系统已在后台拉起）
    main_loop
    ;;
  *)
    echo "用法: $0 [--start|--restart|--stop|--status|--daemon]"
    ;;
esac
fi

#!/system/bin/sh
# QINGYU_DAEMON_VER=0.3.4-hardened
# v0.3.4 加固：curl --connect-timeout 8 --max-time 15 / wget -T 15，请求写临时文件 + 硬超时 20s 杀死客户端，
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

read_pid() {
  [ -f "$PID_FILE" ] || return 1
  _p=$(cat "$PID_FILE" 2>/dev/null | tr -d ' \r\n')
  [ -n "$_p" ] || return 1
  echo "$_p"
}

is_running() {
  _p=$(read_pid) || return 1
  kill -0 "$_p" 2>/dev/null
}

stop_daemon() {
  _p=$(read_pid) || { rm -f "$PID_FILE"; return 0; }
  kill "$_p" 2>/dev/null || true
  _i=0
  while [ "$_i" -lt 10 ] && kill -0 "$_p" 2>/dev/null; do
    sleep 1 2>/dev/null || true
    _i=$((_i + 1))
  done
  if kill -0 "$_p" 2>/dev/null; then kill -9 "$_p" 2>/dev/null || true; fi
  rm -f "$PID_FILE"
}

load_env() {
  [ -f "$ENV_FILE" ] || return 1
  RELAY_URL=""
  DEVICE_TOKEN=""
  . "$ENV_FILE" 2>/dev/null || return 1
  [ -n "$RELAY_URL" ] && [ -n "$DEVICE_TOKEN" ] || return 1
  RELAY_URL="${RELAY_URL%/}"
  return 0
}

pick_wget() {
  [ -n "$WGET_CMD" ] && return 0
  if command -v curl >/dev/null 2>&1; then WGET_CMD="curl"; return 0; fi
  if [ -x /data/adb/magisk/busybox ]; then WGET_CMD="/data/adb/magisk/busybox wget"; return 0; fi
  if command -v wget >/dev/null 2>&1; then WGET_CMD="wget"; return 0; fi
  if command -v toybox >/dev/null 2>&1 && toybox wget --help >/dev/null 2>&1; then WGET_CMD="toybox wget"; return 0; fi
  return 1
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

http_post() {
  # $1 = path（如 /v1/device/heartbeat）  $2 = JSON body → 标准输出为响应体
  # v0.3.4：
  # - curl 带 --connect-timeout 8 --max-time 15；busybox / toybox wget 带 -T 15 -t 1；
  # - 响应写入 $RESP_TMP 文件（不走命令替换管道，避免被杀死的子进程占着管道把主循环挂死）；
  # - 直接后台启动客户端进程（不套子 shell），硬超时 20s 后 kill 的就是客户端本体。
  _path="$1"
  _body="$2"
  _url="${RELAY_URL}${_path}"
  pick_wget || return 127
  : > "$RESP_TMP" 2>/dev/null || RESP_TMP="/data/local/tmp/qingyu-http-$$.tmp"
  : > "$RESP_TMP" 2>/dev/null || true
  if [ "$WGET_CMD" = "curl" ]; then
    curl -sS --connect-timeout 8 --max-time 15 -X POST \
      -H "Authorization: Bearer $DEVICE_TOKEN" \
      -H "Content-Type: application/json" \
      -H "Accept: application/json" \
      -H "User-Agent: QingYu-RootDaemon" \
      --data "$_body" "$_url" > "$RESP_TMP" 2>/dev/null &
    _hp=$!
  else
    $WGET_CMD -q -T 15 -t 1 -O "$RESP_TMP" \
      --header "Authorization: Bearer $DEVICE_TOKEN" \
      --header "Content-Type: application/json" \
      --header "Accept: application/json" \
      --post-data "$_body" "$_url" 2>/dev/null &
    _hp=$!
  fi
  _n=0
  _rc=124
  while [ "$_n" -lt 20 ]; do
    if ! kill -0 "$_hp" 2>/dev/null; then
      wait "$_hp" 2>/dev/null
      _rc=$?
      break
    fi
    sleep 1 2>/dev/null || true
    _n=$((_n + 1))
  done
  if [ "$_rc" = "124" ] && kill -0 "$_hp" 2>/dev/null; then
    kill "$_hp" 2>/dev/null || true
    sleep 1 2>/dev/null || true
    kill -9 "$_hp" 2>/dev/null || true
    wait "$_hp" 2>/dev/null || true
  fi
  cat "$RESP_TMP" 2>/dev/null
  rm -f "$RESP_TMP" 2>/dev/null
  return $_rc
}

mihomo_pid() {
  [ -f "$MIX_PID" ] || return 1
  _mp=$(cat "$MIX_PID" 2>/dev/null | tr -d ' \r\n')
  [ -n "$_mp" ] || return 1
  kill -0 "$_mp" 2>/dev/null || return 1
  echo "$_mp"
}

mihomo_running() {
  mihomo_pid >/dev/null 2>&1 && return 0
  if command -v pidof >/dev/null 2>&1; then
    pidof libmihomo.so >/dev/null 2>&1 && return 0
  elif command -v pgrep >/dev/null 2>&1; then
    pgrep -f libmihomo.so >/dev/null 2>&1 && return 0
  fi
  return 1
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

handle_root_commands() {
  # $1 = 心跳响应体；仅当 App 远程服务不在时调用（避免与 App 重复执行）
  echo "$1" | parse_cmds > "$CMDS_TMP" 2>/dev/null || return 0
  [ -s "$CMDS_TMP" ] || { rm -f "$CMDS_TMP"; return 0; }
  while IFS='	' read -r _cid _ctype; do
    [ -n "$_cid" ] || continue
    case "$_ctype" in
      restart_core|start_core|stop_core|logs) ;;
      *) continue ;;
    esac
    _now=$(date +%s 2>/dev/null)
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
        _mp=$(mihomo_pid 2>/dev/null)
        [ -n "$_mp" ] && kill "$_mp" 2>/dev/null
        sleep 1 2>/dev/null || true
        if mihomo_running; then
          _mp=$(mihomo_pid 2>/dev/null)
          [ -n "$_mp" ] && kill -9 "$_mp" 2>/dev/null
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
          _mp=$(mihomo_pid 2>/dev/null)
          [ -n "$_mp" ] && kill "$_mp" 2>/dev/null
          sleep 1 2>/dev/null || true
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
    if [ "$_ctype" = "logs" ]; then
      _result="{\"lines\":[\"$_tail\"],\"mihomoRunning\":$_mr}"
    else
      _result="{\"mihomoRunning\":$_mr}"
    fi
    _body="{\"id\":\"$_cid\",\"status\":\"$_status\",\"ok\":$_ok,\"source\":\"root-daemon\",\"message\":\"$_msg\",\"result\":$_result,\"at\":$_now}"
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
  log "守护启动 pid=$$ ver=0.3.4-hardened"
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
    _body="{\"source\":\"root-daemon\",\"daemonAlive\":true,\"daemonPid\":$$,\"runMode\":\"root\",\"mihomoRunning\":$_mr,\"appServiceAlive\":$_sa,\"lastLogTail\":\"$_tail\",\"at\":$_now}"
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

#!/bin/sh
# v0.3.10 守护脚本本地单测（不联网、零依赖）：mock curl + QINGYU_DAEMON_LIB=1 只加载函数。
# 覆盖：extract_relay_host / is_poisoned_ipv4 / doh_resolve_ip（DoH JSON 提取 + 跳过污染 + 缓存 TTL + 端点回退）
#       / http_post 通道顺序（--resolve 锁 IP → 本机代理 → 缓存失效强制刷新重试 → curl -4 兜底）
#       / DAEMON-72：cmdline 核对 pid 身份、禁非 loopback http relay、wget 令牌走 WGETRC、
#         json_escape 与 command id 持久化去重。
set -u

TMP=$(mktemp -d 2>/dev/null || mktemp -d -t qydoh)
trap 'rm -rf "$TMP"' EXIT INT TERM

ROOT_DIR=$(cd "$(dirname "$0")/.." && pwd)
DAEMON="$ROOT_DIR/app/src/main/res/raw/qingyu_remote_daemon.sh"
[ -f "$DAEMON" ] || { echo "找不到守护脚本：$DAEMON"; exit 1; }

PASS=0
FAIL=0
ok() { PASS=$((PASS + 1)); }
bad() { FAIL=$((FAIL + 1)); echo "FAIL: $1"; }
eq() { # eq <name> <expected> <actual>
  if [ "$2" = "$3" ]; then ok "$1"; else bad "$1 (expected [$2] got [$3])"; fi
}
is_true() { if "$@"; then ok "$1"; else bad "$1"; fi; }

# ---------------------------------------------------------------- mock curl
MOCK_DIR="$TMP/mock"
BIN="$TMP/bin"
mkdir -p "$MOCK_DIR" "$BIN"
export MOCK_DIR
cat > "$BIN/curl" <<'MOCK'
#!/bin/sh
MOCK_DIR="${MOCK_DIR:?}"
printf '%s\n' "$*" >> "$MOCK_DIR/calls.log"
for _last in "$@"; do :; done
case "$*" in
  *"application/dns-json"*)
    case "$_last" in
      *"223.5.5.5"*) _f="$MOCK_DIR/doh_223" ;;
      *"1.1.1.1"*) _f="$MOCK_DIR/doh_cf" ;;
      *) _f="$MOCK_DIR/doh_none" ;;
    esac
    if [ -f "$_f" ]; then
      _rc=0
      [ -f "$_f.rc" ] && _rc=$(cat "$_f.rc")
      cat "$_f"
      exit "$_rc"
    fi
    exit 7
    ;;
esac
if [ -f "$MOCK_DIR/http_rules" ]; then
  while IFS='|' read -r _pat _r _body; do
    [ -n "$_pat" ] || continue
    case "$*" in
      $_pat)
        if [ "$_r" = "0" ]; then printf '%s' "$_body"; fi
        exit "$_r"
        ;;
    esac
  done < "$MOCK_DIR/http_rules"
fi
exit 7
MOCK
chmod +x "$BIN/curl"

# ---------------------------------------------------------------- mock ip（DAEMON-50 分表路由回退）
# 输出由 $MOCK_DIR/ip_route_default_all / ip_route_get 文件控制；文件不存在则失败（无路由）。
cat > "$BIN/ip" <<'MOCK'
#!/bin/sh
MOCK_DIR="${MOCK_DIR:?}"
printf 'ip %s\n' "$*" >> "$MOCK_DIR/ip_calls.log"
case "$*" in
  "route show default table all") _f="$MOCK_DIR/ip_route_default_all" ;;
  "route get 223.5.5.5") _f="$MOCK_DIR/ip_route_get" ;;
  *) exit 1 ;;
esac
[ -f "$_f" ] || exit 1
cat "$_f"
MOCK
chmod +x "$BIN/ip"

# ---------------------------------------------------------------- mock pidof/pgrep（DAEMON-72 候选 pid 来源）
# 输出由 $MOCK_DIR/pidof_libmihomo / pidof_mihomo / pgrep_libmihomo 文件控制，缺省无输出。
cat > "$BIN/pidof" <<'MOCK'
#!/bin/sh
MOCK_DIR="${MOCK_DIR:?}"
case "$1" in
  libmihomo.so) _f="$MOCK_DIR/pidof_libmihomo" ;;
  mihomo) _f="$MOCK_DIR/pidof_mihomo" ;;
  *) exit 1 ;;
esac
[ -f "$_f" ] || exit 1
cat "$_f"
MOCK
chmod +x "$BIN/pidof"
cat > "$BIN/pgrep" <<'MOCK'
#!/bin/sh
MOCK_DIR="${MOCK_DIR:?}"
[ -f "$MOCK_DIR/pgrep_libmihomo" ] || exit 1
cat "$MOCK_DIR/pgrep_libmihomo"
MOCK
chmod +x "$BIN/pgrep"

# ---------------------------------------------------------------- mock GNU wget（DAEMON-72 WGETRC 回退）
cat > "$BIN/wget" <<'MOCK'
#!/bin/sh
MOCK_DIR="${MOCK_DIR:?}"
if [ "$1" = "--version" ]; then echo "GNU Wget 1.21.4 built on linux-gnu."; exit 0; fi
printf '%s\n' "$*" >> "$MOCK_DIR/wget_calls.log"
printf 'WGETRC=%s\n' "${WGETRC:-}" >> "$MOCK_DIR/wget_calls.log"
_out=""
_prev=""
for _a in "$@"; do
  [ "$_prev" = "-O" ] && _out="$_a"
  _prev="$_a"
done
[ -n "$_out" ] && printf '{"ok":"wget"}' > "$_out"
exit 0
MOCK
chmod +x "$BIN/wget"

export PATH="$BIN:$PATH"
export QINGYU_DAEMON_LIB=1
export QINGYU_BASE="$TMP/base"
export QINGYU_SELF="$TMP/not-used.sh"
export QINGYU_APP_FILES="$TMP/appfiles"
export QINGYU_PROC_NET_TCP="$TMP/proc_net_tcp"
export QINGYU_PROC_NET_ROUTE="$TMP/proc_net_route"
export QINGYU_NET_CLASS_DIR="$TMP/net"
export QINGYU_PROC_DIR="$TMP/proc"
mkdir -p "$QINGYU_BASE" "$QINGYU_APP_FILES/mihomo" "$QINGYU_NET_CLASS_DIR" "$QINGYU_PROC_DIR"
: > "$QINGYU_PROC_NET_TCP"
: > "$QINGYU_PROC_NET_ROUTE"
. "$DAEMON"

reset_mock() {
  rm -f "$MOCK_DIR/calls.log" "$MOCK_DIR/http_rules" "$MOCK_DIR/doh_223" "$MOCK_DIR/doh_223.rc" \
        "$MOCK_DIR/doh_cf" "$MOCK_DIR/doh_cf.rc" "$IP_CACHE" "$DOH_OUT" "$TMP/doh.out" "$TMP/body.out" \
        "$BASE/proxy.port" "$MIX_DIR/proxy.port" "$BASE/auth.hdr" \
        "$MOCK_DIR/ip_calls.log" "$MOCK_DIR/ip_route_default_all" "$MOCK_DIR/ip_route_get" \
        "$MOCK_DIR/pidof_libmihomo" "$MOCK_DIR/pidof_mihomo" "$MOCK_DIR/pgrep_libmihomo" \
        "$MOCK_DIR/wget_calls.log" "$PROCESSED_CMDS_FILE" "$WGETRC_FILE" "$MIX_PID" "$PID_FILE"
  rm -rf "$QINGYU_NET_CLASS_DIR" "$QINGYU_PROC_DIR"
  mkdir -p "$QINGYU_NET_CLASS_DIR" "$QINGYU_PROC_DIR"
  PHYS_IFACE=""
  WGET_CMD=""
  : > "$MOCK_DIR/calls.log"
  : > "$QINGYU_PROC_NET_TCP"
  : > "$QINGYU_PROC_NET_ROUTE"
}
call_doh() {
  doh_resolve_ip "$@" > "$TMP/doh.out" 2>/dev/null
  DOH_RC=$?
  DOH_IP=$(cat "$TMP/doh.out" 2>/dev/null)
}

# ---------------------------------------------------------------- extract_relay_host
RELAY_URL="https://qingyu-relay.tanin4527.workers.dev"
extract_relay_host
eq "extract host" "qingyu-relay.tanin4527.workers.dev" "$RELAY_HOST"
eq "extract default port 443" "443" "$RELAY_PORT"
eq "extract scheme https" "https" "$RELAY_SCHEME"

RELAY_URL="https://qingyu-relay.tanin4527.workers.dev:8443/v1/x?a=1"
extract_relay_host
eq "extract host with port+path" "qingyu-relay.tanin4527.workers.dev" "$RELAY_HOST"
eq "extract explicit port" "8443" "$RELAY_PORT"

RELAY_URL="http://relay.example.com"
extract_relay_host
eq "extract scheme http" "http" "$RELAY_SCHEME"
eq "extract http default port" "80" "$RELAY_PORT"

# ---------------------------------------------------------------- is_poisoned_ipv4
for ip in 199.59.148.247 199.59.149.10 199.59.150.1 104.244.42.1 104.244.43.5 \
          31.13.70.36 157.240.1.35 69.63.176.13 173.252.100.1 \
          0.0.0.0 127.0.0.1 59.24.3.173 59.24.4.173 243.185.187.39 46.82.174.68 \
          78.16.49.15 8.7.198.45 37.61.54.158 93.46.8.89 \
          999.1.1.1 1.2.3 abc "" 1.2.3.4.5; do
  is_poisoned_ipv4 "$ip" && ok || bad "should be poisoned/invalid: [$ip]"
done
for ip in 104.21.51.58 172.67.221.170 140.82.112.3 1.1.1.1 223.5.5.5; do
  if is_poisoned_ipv4 "$ip"; then bad "should be clean: [$ip]"; else ok; fi
done

# ---------------------------------------------------------------- doh_resolve_ip
reset_mock
cat > "$MOCK_DIR/doh_223" <<'JSON'
{"Status":0,"Answer":[{"name":"qingyu-relay.tanin4527.workers.dev.","TTL":300,"type":1,"data":"199.59.148.247"},{"name":"qingyu-relay.tanin4527.workers.dev.","TTL":300,"type":1,"data":"104.21.51.58"}]}
JSON
call_doh "qingyu-relay.tanin4527.workers.dev"
eq "doh rc fresh" "0" "$DOH_RC"
eq "doh skips poisoned picks clean ip" "104.21.51.58" "$DOH_IP"
eq "doh fresh flag not cache" "0" "$DOH_FROM_CACHE"
if grep -q "^[0-9][0-9]* 104.21.51.58$" "$IP_CACHE" 2>/dev/null; then ok; else bad "doh cache file written"; fi
if grep -q "223.5.5.5/resolve?name=qingyu-relay.tanin4527.workers.dev&type=A" "$MOCK_DIR/calls.log"; then ok; else bad "doh first endpoint is 223.5.5.5"; fi

# 缓存命中：不再发任何 curl
: > "$MOCK_DIR/calls.log"
call_doh "qingyu-relay.tanin4527.workers.dev"
eq "doh cache hit rc" "0" "$DOH_RC"
eq "doh cache hit ip" "104.21.51.58" "$DOH_IP"
eq "doh cache hit flag" "1" "$DOH_FROM_CACHE"
eq "doh cache hit no curl" "0" "$(wc -l < "$MOCK_DIR/calls.log" | tr -d ' ')"

# 缓存过期（>600s）：重新查 DoH，取到新 IP 覆盖缓存
reset_mock
OLD_TS=$(( $(date +%s) - 700 ))
echo "$OLD_TS 104.21.51.58" > "$IP_CACHE"
cat > "$MOCK_DIR/doh_223" <<'JSON'
{"Status":0,"Answer":[{"name":"x","TTL":300,"type":1,"data":"172.67.221.170"}]}
JSON
call_doh "qingyu-relay.tanin4527.workers.dev"
eq "doh expired cache refreshes" "172.67.221.170" "$DOH_IP"
eq "doh expired cache fresh flag" "0" "$DOH_FROM_CACHE"

# 223 失败 → 回退 1.1.1.1/dns-query
reset_mock
echo "7" > "$MOCK_DIR/doh_223.rc"
cat > "$MOCK_DIR/doh_cf" <<'JSON'
{"Status":0,"Answer":[{"name":"x","type":1,"TTL":300,"data":"104.21.51.58"}]}
JSON
call_doh "qingyu-relay.tanin4527.workers.dev"
eq "doh fallback to 1.1.1.1 rc" "0" "$DOH_RC"
eq "doh fallback to 1.1.1.1 ip" "104.21.51.58" "$DOH_IP"
if grep -q "1.1.1.1/dns-query?name=qingyu-relay.tanin4527.workers.dev&type=A" "$MOCK_DIR/calls.log"; then ok; else bad "doh second endpoint 1.1.1.1"; fi

# DoH 全部只返回污染 IP → 失败，且清掉缓存
reset_mock
echo "0 104.21.51.58" > "$IP_CACHE"
cat > "$MOCK_DIR/doh_223" <<'JSON'
{"Status":0,"Answer":[{"name":"x","type":1,"TTL":300,"data":"199.59.148.247"}]}
JSON
cp "$MOCK_DIR/doh_223" "$MOCK_DIR/doh_cf"
call_doh "qingyu-relay.tanin4527.workers.dev"
eq "doh poison-only fails rc" "1" "$DOH_RC"
if [ -f "$IP_CACHE" ]; then bad "doh poison-only clears cache"; else ok; fi

# DoH 全失败（无响应）→ 失败
reset_mock
call_doh "qingyu-relay.tanin4527.workers.dev"
eq "doh all-down fails rc" "1" "$DOH_RC"
eq "doh all-down empty out" "" "$DOH_IP"

# ---------------------------------------------------------------- http_post 通道顺序
RELAY_URL="https://qingyu-relay.tanin4527.workers.dev"
export RELAY_URL
DEVICE_TOKEN=$(printf 'test-token-%s' placeholder)

# 1) DoH 锁 IP --resolve 成功
reset_mock
cat > "$MOCK_DIR/doh_223" <<'JSON'
{"Status":0,"Answer":[{"name":"x","type":1,"TTL":300,"data":"104.21.51.58"}]}
JSON
cat > "$MOCK_DIR/http_rules" <<'RULES'
*--resolve qingyu-relay.tanin4527.workers.dev:443:104.21.51.58*|0|{"ok":true}
*|7|
RULES
local_proxy_listening() { return 1; }
http_post "/v1/device/heartbeat" '{"a":1}' > "$TMP/body.out" 2>/dev/null
RC=$?
eq "http_post pin rc" "0" "$RC"
eq "http_post pin body" '{"ok":true}' "$(cat "$TMP/body.out")"
if grep -q -- "--resolve qingyu-relay.tanin4527.workers.dev:443:104.21.51.58" "$MOCK_DIR/calls.log"; then ok; else bad "http_post uses --resolve with clean ip"; fi
if grep -q -- "-4" "$MOCK_DIR/calls.log"; then bad "http_post pin should not fall to -4"; else ok; fi
if grep -q -- " -x " "$MOCK_DIR/calls.log"; then bad "http_post pin should not use proxy"; else ok; fi

# 2) --resolve 失败 → 本机代理成功（不刷新缓存）
reset_mock
OLD_TS=$(( $(date +%s) - 5 ))
echo "$OLD_TS 104.21.51.58" > "$IP_CACHE"
cat > "$MOCK_DIR/http_rules" <<'RULES'
*--resolve qingyu-relay.tanin4527.workers.dev:443:104.21.51.58*|7|
*-x http://127.0.0.1:7890*|0|{"ok":"proxy"}
*|7|
RULES
local_proxy_listening() { return 0; }
http_post "/v1/device/heartbeat" '{"a":1}' > "$TMP/body.out" 2>/dev/null
RC=$?
eq "http_post proxy rc" "0" "$RC"
eq "http_post proxy body" '{"ok":"proxy"}' "$(cat "$TMP/body.out")"
if grep -q -- "-x http://127.0.0.1:7890" "$MOCK_DIR/calls.log"; then ok; else bad "http_post proxy fallback"; fi

# 3) 缓存 IP 失败 → 无代理 → 清缓存强制刷新 DoH 拿新 IP → --resolve 重试成功
reset_mock
OLD_TS=$(( $(date +%s) - 5 ))
echo "$OLD_TS 104.21.51.58" > "$IP_CACHE"
cat > "$MOCK_DIR/doh_223" <<'JSON'
{"Status":0,"Answer":[{"name":"x","type":1,"TTL":300,"data":"172.67.221.170"}]}
JSON
cat > "$MOCK_DIR/http_rules" <<'RULES'
*--resolve qingyu-relay.tanin4527.workers.dev:443:104.21.51.58*|7|
*--resolve qingyu-relay.tanin4527.workers.dev:443:172.67.221.170*|0|{"ok":"fresh"}
*|7|
RULES
local_proxy_listening() { return 1; }
http_post "/v1/device/heartbeat" '{"a":1}' > "$TMP/body.out" 2>/dev/null
RC=$?
eq "http_post refresh rc" "0" "$RC"
eq "http_post refresh body" '{"ok":"fresh"}' "$(cat "$TMP/body.out")"
N_RESOLVE=$(grep -c -- "--resolve qingyu-relay.tanin4527.workers.dev:443:" "$MOCK_DIR/calls.log")
eq "http_post refresh retried resolve twice" "2" "$N_RESOLVE"
if grep -q "172.67.221.170" "$IP_CACHE"; then ok; else bad "http_post refresh updates cache"; fi
if grep -q -- "-4" "$MOCK_DIR/calls.log"; then bad "http_post refresh should not reach -4"; else ok; fi

# 4) 缓存 IP 失败 + 强制刷新也失败 + 无代理 → 兜底 curl -4
reset_mock
OLD_TS=$(( $(date +%s) - 5 ))
echo "$OLD_TS 104.21.51.58" > "$IP_CACHE"
cat > "$MOCK_DIR/doh_223" <<'JSON'
{"Status":0,"Answer":[{"name":"x","type":1,"TTL":300,"data":"199.59.148.247"}]}
JSON
cp "$MOCK_DIR/doh_223" "$MOCK_DIR/doh_cf"
cat > "$MOCK_DIR/http_rules" <<'RULES'
*--resolve*|7|
*-4 *|0|{"ok":"v4"}
*|7|
RULES
local_proxy_listening() { return 1; }
http_post "/v1/device/heartbeat" '{"a":1}' > "$TMP/body.out" 2>/dev/null
RC=$?
eq "http_post -4 fallback rc" "0" "$RC"
eq "http_post -4 fallback body" '{"ok":"v4"}' "$(cat "$TMP/body.out")"
if grep -q -- "^-4 " "$MOCK_DIR/calls.log"; then ok; else bad "http_post -4 final fallback"; fi

# 5) DoH 完全不可用 + 无代理 → 直接兜底 curl -4
reset_mock
cat > "$MOCK_DIR/http_rules" <<'RULES'
*-4 *|0|{"ok":"v4only"}
*|7|
RULES
local_proxy_listening() { return 1; }
http_post "/v1/device/heartbeat" '{"a":1}' > "$TMP/body.out" 2>/dev/null
RC=$?
eq "http_post doh-down -4 rc" "0" "$RC"
eq "http_post doh-down -4 body" '{"ok":"v4only"}' "$(cat "$TMP/body.out")"

# ---------------------------------------------------------------- v0.3.12 守护动态端口（proxy.port → 7222 → 7890）
reset_mock
eq "proc_port_hex 7222" "1C36" "$(proc_port_hex 7222)"
eq "proc_port_hex 7890" "1ED2" "$(proc_port_hex 7890)"
eq "proc_port_hex 65535" "FFFF" "$(proc_port_hex 65535)"

# read_proxy_port_file：仅接受 1..65535 纯数字
printf '7223\n' > "$TMP/p_valid"
eq "port file valid" "7223" "$(read_proxy_port_file "$TMP/p_valid")"
printf '  0080 \r\n' > "$TMP/p_pad"
eq "port file trims + strips leading zeros" "80" "$(read_proxy_port_file "$TMP/p_pad")"
printf 'abc\n' > "$TMP/p_alpha"
if read_proxy_port_file "$TMP/p_alpha" >/dev/null 2>&1; then bad "port file alpha rejected"; else ok; fi
printf '0\n' > "$TMP/p_zero"
if read_proxy_port_file "$TMP/p_zero" >/dev/null 2>&1; then bad "port file 0 rejected"; else ok; fi
printf '65536\n' > "$TMP/p_big"
if read_proxy_port_file "$TMP/p_big" >/dev/null 2>&1; then bad "port file 65536 rejected"; else ok; fi
printf '7890\n9999\n' > "$TMP/p_multi"
eq "port file first line only" "7890" "$(read_proxy_port_file "$TMP/p_multi")"
if read_proxy_port_file "$TMP/p_missing" >/dev/null 2>&1; then bad "port file missing rejected"; else ok; fi

# port_is_listening：按动态端口转十六进制 + grep -i 兼容大小写
printf '   0: 0100007F:1c36 00000000:0000 0A 00000000:00000000 00:00000000 00000000 0 0 0 0 0\n' > "$PROC_NET_TCP"
if port_is_listening 7222; then ok; else bad "port_is_listening 7222 (lowercase hex)"; fi
if port_is_listening 7223; then bad "port_is_listening 7223 false"; else ok; fi
printf '   0: 0100007F:1ED2 00000000:0000 0A 00000000:00000000 00:00000000 00000000 0 0 0 0 0\n' > "$PROC_NET_TCP"
if port_is_listening 7890; then ok; else bad "port_is_listening 7890"; fi
if port_is_listening 7222; then bad "port_is_listening 7222 after overwrite false"; else ok; fi
if port_is_listening 99999; then bad "port_is_listening out of range false"; else ok; fi
: > "$PROC_NET_TCP"

# resolve_proxy_port：优先 $BASE/proxy.port
reset_mock
printf '7333\n' > "$BASE/proxy.port"
resolve_proxy_port
eq "resolve prefers BASE/proxy.port" "7333" "$PROXY_PORT"

# 无效 $BASE/proxy.port → 其次 $MIX_DIR/proxy.port（App 引擎写入的私有副本）
printf 'abc\n' > "$BASE/proxy.port"
printf '7444\n' > "$MIX_DIR/proxy.port"
resolve_proxy_port
eq "resolve falls to MIX_DIR/proxy.port" "7444" "$PROXY_PORT"

# 都没有 → 探测 7222（wifiHttpPort 默认值）是否在监听
rm -f "$BASE/proxy.port" "$MIX_DIR/proxy.port"
printf '   0: 0100007F:1C36 00000000:0000 0A 00000000:00000000 00:00000000 00000000 0 0 0 0 0\n' > "$PROC_NET_TCP"
resolve_proxy_port
eq "resolve probes 7222 listening" "7222" "$PROXY_PORT"

# 7222 不在监听 → 回落 7890
: > "$PROC_NET_TCP"
resolve_proxy_port
eq "resolve falls back 7890" "7890" "$PROXY_PORT"

# local_proxy_listening 按动态 PROXY_PORT 检查（先恢复真实实现：前面的用例用同名桩覆盖了它）
local_proxy_listening() { port_is_listening "$PROXY_PORT"; }
printf '   0: 0100007F:1C36 00000000:0000 0A 00000000:00000000 00:00000000 00000000 0 0 0 0 0\n' > "$PROC_NET_TCP"
PROXY_PORT=7222
if local_proxy_listening; then ok; else bad "local_proxy_listening dynamic 7222"; fi
PROXY_PORT=7890
if local_proxy_listening; then bad "local_proxy_listening dynamic 7890 false"; else ok; fi
: > "$PROC_NET_TCP"

# http_post 走本机代理时用动态端口 7333（不再写死 7890）
reset_mock
printf '7333\n' > "$BASE/proxy.port"
cat > "$MOCK_DIR/doh_223" <<'JSON'
{"Status":0,"Answer":[{"name":"x","type":1,"TTL":300,"data":"104.21.51.58"}]}
JSON
cat > "$MOCK_DIR/http_rules" <<'RULES'
*--resolve qingyu-relay.tanin4527.workers.dev:443:104.21.51.58*|7|
*-x http://127.0.0.1:7333*|0|{"ok":"dyn"}
*|7|
RULES
local_proxy_listening() { return 0; }
http_post "/v1/device/heartbeat" '{"a":1}' > "$TMP/body.out" 2>/dev/null
RC=$?
eq "http_post dynamic proxy rc" "0" "$RC"
eq "http_post dynamic proxy body" '{"ok":"dyn"}' "$(cat "$TMP/body.out")"
if grep -q -- "-x http://127.0.0.1:7333" "$MOCK_DIR/calls.log"; then ok; else bad "http_post uses dynamic proxy port 7333"; fi
if grep -q -- "-x http://127.0.0.1:7890" "$MOCK_DIR/calls.log"; then bad "http_post must not hardcode 7890"; else ok; fi


# ---------------------------------------------------------------- DAEMON-45 物理网卡 / auth.hdr / env 白名单 / mktemp
# mock sysfs + /proc/net/route：tun/lo/dummy 即使 metric 最小也排除，down 的物理网卡排除，
# up 的物理网卡里取 metric 最小者（phys7 metric 50 胜 phys9 metric 100）
mock_iface() { # mock_iface <name> <operstate>
  mkdir -p "$QINGYU_NET_CLASS_DIR/$1"
  printf '%s\n' "$2" > "$QINGYU_NET_CLASS_DIR/$1/operstate"
}
mock_default_route() { # mock_default_route <iface> <metric>
  printf '%s\t00000000\t0101A8C0\t0003\t0\t0\t%s\t00000000\t0\t0\t0\n' "$1" "$2" >> "$QINGYU_PROC_NET_ROUTE"
}
setup_phys_ifaces() {
  reset_mock
  printf 'Iface\tDestination\tGateway\tFlags\tRefCnt\tUse\tMetric\tMask\tMTU\tWindow\tIRTT\n' > "$QINGYU_PROC_NET_ROUTE"
  mock_iface tun0 up;    mock_default_route tun0 0
  mock_iface lo up;      mock_default_route lo 0
  mock_iface dummy0 up;  mock_default_route dummy0 0
  mock_iface phys8 down; mock_default_route phys8 10
  mock_iface phys9 up;   mock_default_route phys9 100
  mock_iface phys7 up;   mock_default_route phys7 50
}
setup_phys_ifaces
detect_physical_iface >/dev/null 2>&1
eq "detect physical iface excludes tun/lo/dummy/down, lowest metric" "phys7" "$PHYS_IFACE"
if is_physical_iface_name tun0; then bad "tun0 not physical"; else ok; fi
if is_physical_iface_name "bad;name"; then bad "iface name injection rejected"; else ok; fi

# 无物理默认路由 → PHYS_IFACE 为空（走无 --interface 兜底）
reset_mock
printf 'Iface\tDestination\tGateway\tFlags\tRefCnt\tUse\tMetric\tMask\tMTU\tWindow\tIRTT\n' > "$QINGYU_PROC_NET_ROUTE"
mock_iface tun0 up; mock_default_route tun0 0
if detect_physical_iface >/dev/null 2>&1; then bad "detect no physical iface fails"; else ok; fi
eq "detect no physical iface empty" "" "$PHYS_IFACE"

# DAEMON-50 回归 1：蜂窝 rmnet_data0 operstate=unknown 视为可用；lo/tun*/dummy* 即使 unknown 仍排除
reset_mock
printf 'Iface\tDestination\tGateway\tFlags\tRefCnt\tUse\tMetric\tMask\tMTU\tWindow\tIRTT\n' > "$QINGYU_PROC_NET_ROUTE"
mock_iface tun0 unknown;       mock_default_route tun0 0
mock_iface lo unknown;         mock_default_route lo 0
mock_iface dummy0 unknown;     mock_default_route dummy0 0
mock_iface rmnet_data0 unknown; mock_default_route rmnet_data0 10
detect_physical_iface >/dev/null 2>&1
eq "DAEMON-50 rmnet_data0 unknown detected" "rmnet_data0" "$PHYS_IFACE"
if iface_is_up rmnet_data0; then ok; else bad "iface_is_up accepts unknown rmnet_data0"; fi
if iface_is_up tun0; then bad "iface_is_up excludes tun0 unknown"; else ok; fi
if iface_is_up lo; then bad "iface_is_up excludes lo unknown"; else ok; fi
if iface_is_up dummy0; then bad "iface_is_up excludes dummy0 unknown"; else ok; fi

# DAEMON-50 回归 2：空 /proc/net/route（Android 分表路由）回退 ip route show default table all，
# 过滤 tun/lo、跳过 unreachable 行，在物理网卡里取 metric 最小者
reset_mock
: > "$QINGYU_PROC_NET_ROUTE"
mock_iface tun0 up
mock_iface lo up
mock_iface rmnet_data0 unknown
mock_iface wlan0 up
cat > "$MOCK_DIR/ip_route_default_all" <<'ROUTES'
default dev tun0 table 100 proto static metric 0
default via 10.0.0.1 dev rmnet_data0 table 123 proto static metric 100
default via 192.168.1.1 dev wlan0 table main proto dhcp metric 600
unreachable default dev wlan0 table main proto static metric 0
ROUTES
detect_physical_iface >/dev/null 2>&1
eq "DAEMON-50 empty proc route falls back to ip route table all" "rmnet_data0" "$PHYS_IFACE"
if grep -q "^ip route show default table all$" "$MOCK_DIR/ip_calls.log"; then ok; else bad "fallback calls ip route show default table all"; fi

# DAEMON-50：table all 也无物理默认路由时，再回退 ip route get 223.5.5.5 的 dev
rm -f "$MOCK_DIR/ip_route_default_all"
printf '223.5.5.5 via 10.0.0.1 dev rmnet_data0 src 10.0.0.2 uid 0\n' > "$MOCK_DIR/ip_route_get"
detect_physical_iface >/dev/null 2>&1
eq "DAEMON-50 falls back to ip route get dev" "rmnet_data0" "$PHYS_IFACE"
if grep -q "^ip route get 223.5.5.5$" "$MOCK_DIR/ip_calls.log"; then ok; else bad "fallback calls ip route get 223.5.5.5"; fi

# DoH + pin 直连均带 --interface phys7；token 只进 auth.hdr（600），不进 curl 命令行
setup_phys_ifaces
RELAY_URL="https://qingyu-relay.tanin4527.workers.dev"
DEVICE_TOKEN=$(printf 'test-token-%s' placeholder)
cat > "$MOCK_DIR/doh_223" <<'JSON'
{"Status":0,"Answer":[{"name":"x","type":1,"TTL":300,"data":"104.21.51.58"}]}
JSON
cat > "$MOCK_DIR/http_rules" <<'RULES'
*--interface phys7*--resolve qingyu-relay.tanin4527.workers.dev:443:104.21.51.58*|0|{"ok":"iface-pin"}
*|7|
RULES
local_proxy_listening() { return 1; }
http_post "/v1/device/heartbeat" '{"a":1}' > "$TMP/body.out" 2>/dev/null
RC=$?
eq "http_post iface pin rc" "0" "$RC"
eq "http_post iface pin body" '{"ok":"iface-pin"}' "$(cat "$TMP/body.out")"
if grep -q -- "--interface phys7 .*application/dns-json" "$MOCK_DIR/calls.log"; then ok; else bad "doh uses --interface phys7"; fi
if grep -q -- "--interface phys7 --resolve" "$MOCK_DIR/calls.log"; then ok; else bad "pin uses --interface phys7"; fi
if grep -q "test-token-placeholder" "$MOCK_DIR/calls.log"; then bad "token must not be in curl argv"; else ok; fi
if grep -q -- "-H @$BASE/auth.hdr" "$MOCK_DIR/calls.log"; then ok; else bad "curl uses -H @auth.hdr"; fi
eq "auth.hdr content" "Authorization: Bearer test-token-placeholder" "$(cat "$BASE/auth.hdr")"
case "$(ls -l "$BASE/auth.hdr")" in
  -rw-------*) ok ;;
  *) bad "auth.hdr mode 600: $(ls -l "$BASE/auth.hdr")" ;;
esac

# 顺序：--interface pin 失败 → 无代理 → -4 带 --interface 失败 → 无 --interface 兜底成功
setup_phys_ifaces
cat > "$MOCK_DIR/doh_223" <<'JSON'
{"Status":0,"Answer":[{"name":"x","type":1,"TTL":300,"data":"104.21.51.58"}]}
JSON
cat > "$MOCK_DIR/http_rules" <<'RULES'
*--interface phys7*--resolve*|7|
*-4 *--interface phys7*|7|
*-4 *|0|{"ok":"noiface"}
*|7|
RULES
local_proxy_listening() { return 1; }
http_post "/v1/device/heartbeat" '{"a":1}' > "$TMP/body.out" 2>/dev/null
RC=$?
eq "http_post noiface fallback rc" "0" "$RC"
eq "http_post noiface fallback body" '{"ok":"noiface"}' "$(cat "$TMP/body.out")"
LAST_V4=$(grep -- "^-4 " "$MOCK_DIR/calls.log" | tail -n 1)
case "$LAST_V4" in
  *--interface*) bad "final fallback must not use --interface: $LAST_V4" ;;
  *) ok ;;
esac
eq "ipv4 tried with then without interface" "2" "$(grep -c -- '^-4 ' "$MOCK_DIR/calls.log")"

# load_env 逐行白名单：引号/export/注释/未知键/恶意行都不执行，仅三键生效
reset_mock
cat > "$ENV_FILE" <<EOF
# comment
RELAY_URL="https://relay.example.com/"
export DEVICE_TOKEN='$DEVICE_TOKEN'
PKG=com.example.app
EVIL=\$(touch $TMP/pwned)
touch $TMP/pwned2
PATH=/tmp/evil
EOF
if load_env; then ok; else bad "load_env whitelist rc"; fi
eq "load_env relay url stripped slash" "https://relay.example.com" "$RELAY_URL"
eq "load_env token" "test-token-placeholder" "$DEVICE_TOKEN"
eq "load_env pkg" "com.example.app" "$PKG"
eq "load_env svc follows pkg" "com.example.app/.core.remote.QingyuRemoteService" "$SVC_REMOTE"
if [ -e "$TMP/pwned" ] || [ -e "$TMP/pwned2" ]; then bad "load_env must not execute env file"; else ok; fi
eq "load_env writes auth.hdr" "Authorization: Bearer test-token-placeholder" "$(cat "$BASE/auth.hdr")"

# load_env 缺 token / 值含空白 → 失败
printf 'RELAY_URL=https://relay.example.com\n' > "$ENV_FILE"
if load_env; then bad "load_env missing token fails"; else ok; fi
printf 'RELAY_URL=https://relay.example.com\nDEVICE_TOKEN=bad token\n' > "$ENV_FILE"
if load_env; then bad "load_env token with space fails"; else ok; fi
rm -f "$ENV_FILE"
RELAY_URL="https://qingyu-relay.tanin4527.workers.dev"
DEVICE_TOKEN=$(printf 'test-token-%s' placeholder)
PKG="cc.tanin.qingyu"

# mktemp 回落：$BASE/http.resp.tmp 被目录占用时仍能完成请求，且源码无固定可预测回落路径
reset_mock
mkdir -p "$BASE/http.resp.tmp"
cat > "$MOCK_DIR/doh_223" <<'JSON'
{"Status":0,"Answer":[{"name":"x","type":1,"TTL":300,"data":"104.21.51.58"}]}
JSON
cat > "$MOCK_DIR/http_rules" <<'RULES'
*--resolve*|0|{"ok":"mktemp"}
*|7|
RULES
local_proxy_listening() { return 1; }
http_post "/v1/device/heartbeat" '{"a":1}' > "$TMP/body.out" 2>/dev/null
RC=$?
eq "http_post mktemp fallback rc" "0" "$RC"
eq "http_post mktemp fallback body" '{"ok":"mktemp"}' "$(cat "$TMP/body.out")"
rmdir "$BASE/http.resp.tmp"
if grep -q 'qingyu-http-\$\$' "$DAEMON"; then bad "daemon must not use predictable tmp fallback"; else ok; fi
if grep -q 'mktemp' "$DAEMON"; then ok; else bad "daemon uses mktemp"; fi
if grep -q -- '-H "Authorization' "$DAEMON"; then bad "daemon curl must not pass Authorization header inline"; else ok; fi

# ---------------------------------------------------------------- DAEMON-72 pid 身份核对
mock_proc() { # mock_proc <pid> <argv...>
  _mp_pid="$1"; shift
  mkdir -p "$QINGYU_PROC_DIR/$_mp_pid"
  : > "$QINGYU_PROC_DIR/$_mp_pid/cmdline"
  for _mp_arg in "$@"; do printf '%s\0' "$_mp_arg" >> "$QINGYU_PROC_DIR/$_mp_pid/cmdline"; done
}
reset_mock
RELAY_URL="https://qingyu-relay.tanin4527.workers.dev"
DEVICE_TOKEN=$(printf 'test-token-%s' placeholder)
PKG="cc.tanin.qingyu"
# 自家内核：argv0 含本包名段 + -d/-f 精确指向本应用配置目录
mock_proc 4242 "/data/app/~~x/cc.tanin.qingyu-abc/lib/arm64/libmihomo.so" -d "$MIX_DIR" -f "$MIX_DIR/config.yaml"
# 第三方内核：同名二进制但包名/配置目录都不是自家
mock_proc 4243 "/data/app/com.other.app/lib/arm64/libmihomo.so" -d "/data/user/0/com.other.app/files/mihomo" -f "/data/user/0/com.other.app/files/mihomo/config.yaml"
# 仅在参数里提到 libmihomo.so 的 grep 进程（argv0 不是内核）
mock_proc 4244 "/system/bin/grep" "libmihomo.so" -d "$MIX_DIR" -f "$MIX_DIR/config.yaml"
# 自家 -t 预检进程：-f 指向 candidate 配置，不能当正式内核
mock_proc 4245 "/data/app/~~x/cc.tanin.qingyu-abc/lib/arm64/libmihomo.so" -t -d "$MIX_DIR" -f "$MIX_DIR/config.yaml.candidate"
if verified_mihomo_pid 4242; then ok; else bad "verified own mihomo pid"; fi
if verified_mihomo_pid 4243; then bad "foreign mihomo rejected"; else ok; fi
if verified_mihomo_pid 4244; then bad "grep mentioning libmihomo rejected"; else ok; fi
if verified_mihomo_pid 4245; then bad "precheck candidate rejected"; else ok; fi
if verified_mihomo_pid 9999; then bad "missing proc rejected"; else ok; fi
if verified_mihomo_pid "abc"; then bad "non-numeric pid rejected"; else ok; fi
if verified_mihomo_pid "1"; then bad "pid 1 rejected"; else ok; fi

# pid 文件指向第三方 pid + pidof 也只报第三方 → 不算自家运行，mihomo_pid 无结果
echo "4243" > "$MIX_PID"
echo "4243" > "$MOCK_DIR/pidof_libmihomo"
if mihomo_running; then bad "foreign pidfile/pidof not running"; else ok; fi
if mihomo_pid >/dev/null 2>&1; then bad "foreign mihomo_pid empty"; else ok; fi
# pidof 同时报第三方与自家 → 只认自家
echo "4243 4242" > "$MOCK_DIR/pidof_libmihomo"
rm -f "$MIX_PID"
eq "mihomo_pid picks verified own" "4242" "$(mihomo_pid)"
if mihomo_running; then ok; else bad "own mihomo running"; fi
# pid 文件指向自家（无 pidof 输出）→ 运行
rm -f "$MOCK_DIR/pidof_libmihomo"
echo "4242" > "$MIX_PID"
eq "mihomo_pid from verified pidfile" "4242" "$(mihomo_pid)"
rm -f "$MIX_PID"

# kill_own_mihomo 绝不杀身份不符的真实进程，只杀核对通过的
sleep 30 & FOREIGN_SLEEP=$!
mock_proc "$FOREIGN_SLEEP" "/data/app/com.other.app/lib/arm64/libmihomo.so" -d "/data/other" -f "/data/other/config.yaml"
echo "$FOREIGN_SLEEP" > "$MIX_PID"
kill_own_mihomo -9
if kill -0 "$FOREIGN_SLEEP" 2>/dev/null; then ok; else bad "kill_own_mihomo must not kill foreign pid"; fi
kill "$FOREIGN_SLEEP" 2>/dev/null; wait "$FOREIGN_SLEEP" 2>/dev/null
sleep 30 & OWN_SLEEP=$!
mock_proc "$OWN_SLEEP" "/data/app/~~x/cc.tanin.qingyu-abc/lib/arm64/libmihomo.so" -d "$MIX_DIR" -f "$MIX_DIR/config.yaml"
echo "$OWN_SLEEP" > "$MIX_PID"
kill_own_mihomo
wait "$OWN_SLEEP" 2>/dev/null
if kill -0 "$OWN_SLEEP" 2>/dev/null; then bad "kill_own_mihomo kills verified own"; kill -9 "$OWN_SLEEP" 2>/dev/null; else ok; fi
rm -f "$MIX_PID"

# 守护自身 pid 文件同样核对 cmdline：身份不符的 --stop 不误杀
sleep 30 & DAEMON_SLEEP=$!
mock_proc "$DAEMON_SLEEP" "sleep" "30"
echo "$DAEMON_SLEEP" > "$PID_FILE"
if is_running; then bad "daemon pidfile foreign not running"; else ok; fi
stop_daemon
if kill -0 "$DAEMON_SLEEP" 2>/dev/null; then ok; else bad "stop_daemon must not kill foreign pid"; fi
if [ -f "$PID_FILE" ]; then bad "stop_daemon clears stale pidfile"; else ok; fi
mock_proc "$DAEMON_SLEEP" "sh" "$SELF" "--daemon"
echo "$DAEMON_SLEEP" > "$PID_FILE"
if is_running; then ok; else bad "daemon pidfile own running"; fi
kill "$DAEMON_SLEEP" 2>/dev/null; wait "$DAEMON_SLEEP" 2>/dev/null
rm -f "$PID_FILE"

# ---------------------------------------------------------------- DAEMON-72 禁非 loopback http relay
reset_mock
RELAY_URL="http://relay.example.com"
if relay_url_allowed; then bad "http non-loopback relay rejected"; else ok; fi
http_post "/v1/device/heartbeat" '{"a":1}' > "$TMP/body.out" 2>/dev/null
RC=$?
eq "http_post http non-loopback rc" "2" "$RC"
eq "http_post http non-loopback sends nothing" "0" "$(wc -l < "$MOCK_DIR/calls.log" | tr -d ' ')"
RELAY_URL="relay.example.com"
if relay_url_allowed; then bad "schemeless relay rejected"; else ok; fi
RELAY_URL="ftp://relay.example.com"
if relay_url_allowed; then bad "ftp relay rejected"; else ok; fi
for _u in "https://relay.example.com" "http://127.0.0.1:8080" "http://127.5.6.7" "http://localhost:8080" "http://[::1]:8080"; do
  RELAY_URL="$_u"
  if relay_url_allowed; then ok; else bad "relay allowed: $_u"; fi
done
# loopback http 可正常发（curl mock）
reset_mock
RELAY_URL="http://127.0.0.1:8080"
cat > "$MOCK_DIR/http_rules" <<'RULES'
*-4 *|0|{"ok":"loopback"}
*|7|
RULES
local_proxy_listening() { return 1; }
http_post "/v1/device/heartbeat" '{"a":1}' > "$TMP/body.out" 2>/dev/null
RC=$?
eq "http_post loopback http rc" "0" "$RC"
eq "http_post loopback http body" '{"ok":"loopback"}' "$(cat "$TMP/body.out")"
# load_env 拒绝非 loopback http，接受 loopback http
printf 'RELAY_URL=http://relay.example.com\nDEVICE_TOKEN=%s\n' "$DEVICE_TOKEN" > "$ENV_FILE"
if load_env; then bad "load_env http non-loopback fails"; else ok; fi
printf 'RELAY_URL=http://127.0.0.1:8080\nDEVICE_TOKEN=%s\n' "$DEVICE_TOKEN" > "$ENV_FILE"
if load_env; then ok; else bad "load_env loopback http ok"; fi
rm -f "$ENV_FILE"
RELAY_URL="https://qingyu-relay.tanin4527.workers.dev"
DEVICE_TOKEN=$(printf 'test-token-%s' placeholder)
PKG="cc.tanin.qingyu"

# ---------------------------------------------------------------- DAEMON-72 wget 回退令牌走 WGETRC
reset_mock
RELAY_URL="https://qingyu-relay.tanin4527.workers.dev"
WGET_CMD="wget"
http_post "/v1/device/heartbeat" '{"a":1}' > "$TMP/body.out" 2>/dev/null
RC=$?
eq "wget fallback rc" "0" "$RC"
eq "wget fallback body" '{"ok":"wget"}' "$(cat "$TMP/body.out")"
if grep -q "test-token-placeholder" "$MOCK_DIR/wget_calls.log"; then bad "token must not be in wget argv"; else ok; fi
if grep -q -- "-T 15" "$MOCK_DIR/wget_calls.log"; then ok; else bad "wget uses -T 15"; fi
if grep -q "^WGETRC=$BASE/wgetrc$" "$MOCK_DIR/wget_calls.log"; then ok; else bad "wget WGETRC env points to wgetrc file"; fi
eq "wgetrc auth header" "header = Authorization: Bearer test-token-placeholder" "$(head -n 1 "$BASE/wgetrc")"
case "$(ls -l "$BASE/wgetrc")" in
  -rw-------*) ok ;;
  *) bad "wgetrc mode 600: $(ls -l "$BASE/wgetrc")" ;;
esac
if grep -q -- '--header "Authorization' "$DAEMON"; then bad "daemon must not pass Authorization via wget --header"; else ok; fi
if grep -q 'GNU Wget' "$DAEMON"; then ok; else bad "pick_wget requires GNU wget"; fi
if grep -q 'busybox wget' "$DAEMON"; then bad "daemon must not use busybox wget fallback"; else ok; fi
WGET_CMD=""

# ---------------------------------------------------------------- DAEMON-72 json_escape + command id 去重
eq "json_escape plain" "abc" "$(json_escape 'abc')"
eq "json_escape quote" 'a\"b' "$(json_escape 'a"b')"
eq "json_escape backslash" 'a\\b' "$(json_escape 'a\b')"
eq "json_escape quote+backslash" 'a\"\\b' "$(json_escape 'a"\b')"
eq "json_escape newline tab" 'x\ny\tz' "$(json_escape "$(printf 'x\ny\tz')")"
reset_mock
if command_seen "cmd-1"; then bad "unseen command"; else ok; fi
remember_command "cmd-1"
if command_seen "cmd-1"; then ok; else bad "remembered command seen"; fi
if command_seen "cmd-2"; then bad "other command unseen"; else ok; fi
remember_command 'cmd"\\2'
if command_seen 'cmd"\\2'; then ok; else bad "escaped id remembered"; fi
case "$(ls -l "$PROCESSED_CMDS_FILE")" in
  -rw-------*) ok ;;
  *) bad "processed-cmds mode 600: $(ls -l "$PROCESSED_CMDS_FILE")" ;;
esac
# 只保留最近 64 条
_i=1
while [ "$_i" -le 70 ]; do remember_command "bulk-$_i"; _i=$((_i + 1)); done
eq "processed-cmds capped at 64" "64" "$(wc -l < "$PROCESSED_CMDS_FILE" | tr -d ' ')"
if command_seen "bulk-70"; then ok; else bad "latest command kept"; fi
if command_seen "bulk-1"; then bad "oldest command trimmed"; else ok; fi

# handle_root_commands：同一 id 第二次只重发 ack（duplicate），不重复执行；ack 字段转义
reset_mock
RELAY_URL="https://qingyu-relay.tanin4527.workers.dev"
: > "$TMP/ack.log"
echo "0" > "$TMP/logtail.count"
http_post() { printf '%s\n' "$2" >> "$TMP/ack.log"; return 0; }
log_tail() {
  _n=$(cat "$TMP/logtail.count"); _n=$((_n + 1)); echo "$_n" > "$TMP/logtail.count"
  printf 'tail "x" \\y'
}
RESP='{"ok":true,"commands":[{"id":"cmd\\1","type":"logs"}]}'
handle_root_commands "$RESP"
handle_root_commands "$RESP"
eq "dedup ack sent twice" "2" "$(wc -l < "$TMP/ack.log" | tr -d ' ')"
eq "dedup executed once" "1" "$(cat "$TMP/logtail.count")"
if grep -Fq '"duplicate":true' "$TMP/ack.log"; then ok; else bad "duplicate ack marked"; fi
if grep -Fq '"id":"cmd\\\\1"' "$TMP/ack.log"; then ok; else bad "ack id json-escaped"; fi
if grep -Fq 'tail \"x\" \\y' "$TMP/ack.log"; then ok; else bad "ack log tail json-escaped: $(cat "$TMP/ack.log")"; fi
if command_seen 'cmd\\1'; then ok; else bad "handled command persisted"; fi

echo "----------------------------------------"
echo "PASS=$PASS FAIL=$FAIL"
[ "$FAIL" = "0" ] || exit 1
exit 0

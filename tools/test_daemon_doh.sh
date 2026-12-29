#!/bin/sh
# v0.3.10 守护脚本本地单测（不联网、零依赖）：mock curl + QINGYU_DAEMON_LIB=1 只加载函数。
# 覆盖：extract_relay_host / is_poisoned_ipv4 / doh_resolve_ip（DoH JSON 提取 + 跳过污染 + 缓存 TTL + 端点回退）
#       / http_post 通道顺序（--resolve 锁 IP → 本机代理 → 缓存失效强制刷新重试 → curl -4 兜底）。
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

export PATH="$BIN:$PATH"
export QINGYU_DAEMON_LIB=1
export QINGYU_BASE="$TMP/base"
export QINGYU_SELF="$TMP/not-used.sh"
export QINGYU_APP_FILES="$TMP/appfiles"
export QINGYU_PROC_NET_TCP="$TMP/proc_net_tcp"
export QINGYU_PROC_NET_ROUTE="$TMP/proc_net_route"
export QINGYU_NET_CLASS_DIR="$TMP/net"
mkdir -p "$QINGYU_BASE" "$QINGYU_APP_FILES/mihomo" "$QINGYU_NET_CLASS_DIR"
: > "$QINGYU_PROC_NET_TCP"
: > "$QINGYU_PROC_NET_ROUTE"
. "$DAEMON"

reset_mock() {
  rm -f "$MOCK_DIR/calls.log" "$MOCK_DIR/http_rules" "$MOCK_DIR/doh_223" "$MOCK_DIR/doh_223.rc" \
        "$MOCK_DIR/doh_cf" "$MOCK_DIR/doh_cf.rc" "$IP_CACHE" "$DOH_OUT" "$TMP/doh.out" "$TMP/body.out" \
        "$BASE/proxy.port" "$MIX_DIR/proxy.port" "$BASE/auth.hdr" \
        "$MOCK_DIR/ip_calls.log" "$MOCK_DIR/ip_route_default_all" "$MOCK_DIR/ip_route_get"
  rm -rf "$QINGYU_NET_CLASS_DIR"
  mkdir -p "$QINGYU_NET_CLASS_DIR"
  PHYS_IFACE=""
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
eq "extract http default port" "443" "$RELAY_PORT"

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

echo "----------------------------------------"
echo "PASS=$PASS FAIL=$FAIL"
[ "$FAIL" = "0" ] || exit 1
exit 0

package cc.tanin.qingyu.core.loon

/**
 * 轻羽内置「默认配置模板」（v0.3.4，对齐 Loon 官方 example.conf 的思路：开箱即用、注释说明去哪填节点/订阅）。
 *
 * 这份模板本身就是一份**合法、可直接被 mihomo 加载运行**的 Clash / Mihomo YAML：
 * - 所有策略组都带有有效兜底成员（`DIRECT` / `REJECT` / 内置策略组），不会出现 mihomo 拒绝加载的空组；
 * - 末尾有 `MATCH,漏网之鱼` 兜底；
 * - DNS 使用 119.29.29.29 / 223.5.5.5（`default-nameserver` + 国内 DoH）+ `fake-ip` + 国外 DoH `fallback` + `GEOIP,CN` 回落；
 * - 策略组：`全球代理` / `自动选择` / `故障转移` / `流媒体` / `AI 服务` / `苹果服务` / `广告拦截` / `漏网之鱼`；
 * - 规则：局域网直连 → 广告拦截 → 苹果服务 → AI 服务 → 流媒体 → 国内常见域名直连 → `GEOIP,CN,DIRECT` → `MATCH,漏网之鱼`。
 *
 * 用户点「加载默认模板」后，它会通过 ProfileManager 保存成一个真实可编辑的配置档案（profile），
 * 可切换 / 重命名 / 删除 / 查看 YAML；把节点或订阅填进模板后即可连接使用。
 */
object DefaultTemplate {

    const val PROFILE_NAME = "轻羽默认模板"

    const val YAML: String = """# 轻羽默认配置模板（v0.3.4）· 结构对齐 Loon 官方 example.conf，可直接被 mihomo 加载运行
# ─────────────────────────────────────────────────────────────────────────────
# 怎么用：
#   1. 这是可编辑的默认模板，已保存为「轻羽默认模板」配置档案；
#   2. 添加自己的节点：在下面 proxies: 列表里按 Clash / Mihomo 格式追加节点；
#      （或导入订阅后，把 proxy-providers: 里的示例取消注释并改好链接，
#       再在「全球代理」「自动选择」「故障转移」等策略组的 use: 中加入订阅名）
#   3. 在「轻羽 → 仪表盘」点连接即可开始分流；策略组可在「策略」页实时切换。
# 注意：external-controller / secret / mixed-port / allow-lan / tun / sniffer 由轻羽运行时自动注入，
#       本模板里没有写这些字段（Root 模式自动直开 /dev/tun，免 Root 模式本机混合端口 7890）。
# ─────────────────────────────────────────────────────────────────────────────

# 分流模式：rule（规则分流，默认）/ global（全局代理）/ direct（全局直连）
mode: rule
log-level: info
ipv6: false

# ============================== 节点 ==============================
# 在这里添加你的节点（与 Clash / Mihomo 格式一致）。示例（取消注释并改成真实信息）：
# proxies:
#   - name: "香港-01"
#     type: ss
#     server: example.com
#     port: 443
#     cipher: aes-128-gcm
#     password: "password"
#     udp: true
proxies: []

# ============================== 订阅（proxy-providers）==============================
# 导入 Clash / Mihomo 订阅（或轻羽转换后的 Loon 配置）后，把下面示例取消注释并改成真实链接；
# 然后在「全球代理 / 自动选择 / 故障转移」等策略组的 use: 里填上下面的订阅名即可。
# proxy-providers:
#   "我的订阅":
#     type: http
#     url: "https://sub.example.com/clash.yaml"
#     path: ./providers/my_sub.yaml
#     interval: 86400
#     health-check:
#       enable: true
#       url: "http://www.gstatic.com/generate_204"
#       interval: 600

# ============================== 策略组 ==============================
# 每个组都有兜底成员（DIRECT / REJECT / 其他策略组），保证 mihomo 一定能加载。
# 添加节点后，把节点名追加到「全球代理」「自动选择」「故障转移」的 proxies: 列表中即可。
proxy-groups:
  - name: "全球代理"
    type: select
    proxies:
      - "自动选择"
      - "故障转移"
      - "DIRECT"

  - name: "自动选择"
    type: url-test
    url: "http://www.gstatic.com/generate_204"
    interval: 300
    tolerance: 50
    proxies:
      - "DIRECT"

  - name: "故障转移"
    type: fallback
    url: "http://www.gstatic.com/generate_204"
    interval: 300
    proxies:
      - "DIRECT"

  - name: "流媒体"
    type: select
    proxies:
      - "全球代理"
      - "DIRECT"

  - name: "AI 服务"
    type: select
    proxies:
      - "全球代理"
      - "DIRECT"

  - name: "苹果服务"
    type: select
    proxies:
      - "DIRECT"
      - "全球代理"

  - name: "广告拦截"
    type: select
    proxies:
      - "REJECT"
      - "DIRECT"

  - name: "漏网之鱼"
    type: select
    proxies:
      - "全球代理"
      - "DIRECT"

# ============================== DNS ==============================
# 国内 DoH（名称解析）+ 国外 DoH fallback（GEOIP 非 CN 时回落）+ Fake-IP
dns:
  enable: true
  ipv6: false
  enhanced-mode: fake-ip
  fake-ip-range: 198.18.0.1/16
  fake-ip-filter:
    - "*.lan"
    - "*.local"
    - "localhost.ptlogin2.qq.com"
    - "+.msftconnecttest.com"
    - "+.msftncsi.com"
    - "+.stun.*.*"
  default-nameserver:
    - "119.29.29.29"
    - "223.5.5.5"
  nameserver:
    - "https://doh.pub/dns-query"
    - "https://dns.alidns.com/dns-query"
  fallback:
    - "https://dns.google/dns-query"
    - "https://cloudflare-dns.com/dns-query"
  fallback-filter:
    geoip: true
    geoip-code: CN
    ipcidr:
      - "240.0.0.0/4"

# ============================== 规则 ==============================
# 顺序：局域网直连 → 广告拦截 → 苹果服务 → AI 服务 → 流媒体 → 国内直连 → GEOIP CN 直连 → 兜底
rules:
  # 局域网 / 保留地址直连
  - "DOMAIN-SUFFIX,local,DIRECT"
  - "DOMAIN-SUFFIX,lan,DIRECT"
  - "IP-CIDR,10.0.0.0/8,DIRECT,no-resolve"
  - "IP-CIDR,100.64.0.0/10,DIRECT,no-resolve"
  - "IP-CIDR,127.0.0.0/8,DIRECT,no-resolve"
  - "IP-CIDR,169.254.0.0/16,DIRECT,no-resolve"
  - "IP-CIDR,172.16.0.0/12,DIRECT,no-resolve"
  - "IP-CIDR,192.168.0.0/16,DIRECT,no-resolve"
  - "IP-CIDR,224.0.0.0/4,DIRECT,no-resolve"
  # 广告拦截
  - "DOMAIN-KEYWORD,doubleclick,广告拦截"
  - "DOMAIN-KEYWORD,googlesyndication,广告拦截"
  - "DOMAIN-KEYWORD,adservice,广告拦截"
  - "DOMAIN-SUFFIX,adservice.google.com,广告拦截"
  # 苹果服务
  - "DOMAIN-SUFFIX,apple.com,苹果服务"
  - "DOMAIN-SUFFIX,icloud.com,苹果服务"
  - "DOMAIN-SUFFIX,apple-dns.net,苹果服务"
  # AI 服务
  - "DOMAIN-SUFFIX,openai.com,AI 服务"
  - "DOMAIN-SUFFIX,chatgpt.com,AI 服务"
  - "DOMAIN-SUFFIX,anthropic.com,AI 服务"
  - "DOMAIN-SUFFIX,claude.ai,AI 服务"
  - "DOMAIN-SUFFIX,gemini.google.com,AI 服务"
  # 海外流媒体
  - "DOMAIN-SUFFIX,youtube.com,流媒体"
  - "DOMAIN-SUFFIX,netflix.com,流媒体"
  - "DOMAIN-SUFFIX,spotify.com,流媒体"
  - "DOMAIN-SUFFIX,disneyplus.com,流媒体"
  - "DOMAIN-SUFFIX,tiktokv.com,流媒体"
  # 国内常见域名直连
  - "DOMAIN-SUFFIX,cn,DIRECT"
  - "DOMAIN-SUFFIX,baidu.com,DIRECT"
  - "DOMAIN-SUFFIX,qq.com,DIRECT"
  - "DOMAIN-SUFFIX,weixin.qq.com,DIRECT"
  - "DOMAIN-SUFFIX,taobao.com,DIRECT"
  - "DOMAIN-SUFFIX,aliyun.com,DIRECT"
  - "DOMAIN-SUFFIX,bilibili.com,DIRECT"
  - "DOMAIN-SUFFIX,bytedance.com,DIRECT"
  # 国内 IP 直连（GEOIP CN）
  - "GEOIP,CN,DIRECT"
  # 兜底：其余流量走「漏网之鱼」
  - "MATCH,漏网之鱼"
"""
}

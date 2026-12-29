# sing-box JSON Golden Fixtures（FIX-77）

本目录为后续 sing-box 配置适配（adapter / LossReport）准备脱敏样本。
本单 `filesTouched` 白名单仅包含本文件，因此 5 份样本以带文件名的
`json` 代码块形式内嵌于此；后续工位扩白名单后，可按标题文件名逐字
拆分为独立 `.json` 文件，内容无需改动。

## 脱敏与使用约定

- 全部域名使用 `example.com` / `example.invalid`，IP 使用文档保留段
  （`192.0.2.0/24`、`198.51.100.0/24`、`203.0.113.0/24`）或回环地址。
- UUID、密码、公钥、short_id 等均为明显的 example 占位值，禁止替换为
  真实订阅、真实节点或任何真实凭证后提交。
- 5 份样本均为合法 JSON；第 5 份含适配层预计不支持的字段（语义层面
  不支持，JSON 本身合法），用于验证 LossReport 必须逐项上报、不得静默丢弃。
- 字段形态按 sing-box 较新版本（新式 DNS server `type` 写法、route
  `action` 写法）编写；旧式 `address` DNS、`block`/`dns` outbound 等
  已弃用形态不在样本内，如需覆盖应另加样本并标注版本。

## 覆盖矩阵

| 样本 | 覆盖点 |
| --- | --- |
| `01-minimal-direct.json` | 最小配置：log、DNS（udp/https）、mixed 入站、direct、route final |
| `02-mainstream-outbounds.json` | selector/urltest 组、Shadowsocks 2022、VMess+WS+TLS、VLESS+Reality+Vision、Trojan、Hysteria2、TUIC |
| `03-dns-and-route-rules.json` | DNS servers（udp/https/tls）、DNS rules、route rules（sniff / hijack-dns / rule_set / 进程 / 端口 / 私网）、远程与本地 rule_set |
| `04-tun-inbound.json` | TUN 入站、auto_route、strict_route、default_domain_resolver、cache_file、clash_api |
| `05-unsupported-lossreport.json` | 不支持字段探针：endpoints、services、plugin、httpupgrade、brutal、fakeip、平台字段、未知顶层字段 |

---

## 01-minimal-direct.json

最小可解析基线：无代理节点，全部直连。适配层应无损往返。

```json
{
  "log": {
    "level": "info",
    "timestamp": true
  },
  "dns": {
    "servers": [
      {
        "type": "udp",
        "tag": "dns-local",
        "server": "192.0.2.53",
        "server_port": 53
      },
      {
        "type": "https",
        "tag": "dns-remote",
        "server": "dns.example.com",
        "server_port": 443,
        "path": "/dns-query",
        "tls": {
          "enabled": true,
          "server_name": "dns.example.com"
        }
      }
    ],
    "final": "dns-local",
    "strategy": "prefer_ipv4"
  },
  "inbounds": [
    {
      "type": "mixed",
      "tag": "mixed-in",
      "listen": "127.0.0.1",
      "listen_port": 7890
    }
  ],
  "outbounds": [
    {
      "type": "direct",
      "tag": "direct"
    }
  ],
  "route": {
    "rules": [
      {
        "ip_is_private": true,
        "outbound": "direct"
      }
    ],
    "final": "direct",
    "auto_detect_interface": true
  }
}
```

## 02-mainstream-outbounds.json

主流协议 outbounds + selector/urltest 策略组。所有凭证均为占位值。

```json
{
  "log": {
    "level": "warn",
    "timestamp": true
  },
  "dns": {
    "servers": [
      {
        "type": "https",
        "tag": "dns-remote",
        "server": "dns.example.com",
        "server_port": 443,
        "path": "/dns-query",
        "detour": "proxy",
        "tls": {
          "enabled": true,
          "server_name": "dns.example.com"
        }
      },
      {
        "type": "udp",
        "tag": "dns-local",
        "server": "192.0.2.53",
        "server_port": 53
      }
    ],
    "rules": [
      {
        "domain_suffix": ["example.invalid"],
        "server": "dns-local"
      }
    ],
    "final": "dns-remote",
    "strategy": "ipv4_only"
  },
  "inbounds": [
    {
      "type": "mixed",
      "tag": "mixed-in",
      "listen": "127.0.0.1",
      "listen_port": 7890
    }
  ],
  "outbounds": [
    {
      "type": "selector",
      "tag": "proxy",
      "outbounds": ["auto", "ss-example", "vmess-example", "vless-example", "trojan-example", "hy2-example", "tuic-example", "direct"],
      "default": "auto"
    },
    {
      "type": "urltest",
      "tag": "auto",
      "outbounds": ["ss-example", "vmess-example", "vless-example", "trojan-example", "hy2-example", "tuic-example"],
      "url": "https://www.example.com/generate_204",
      "interval": "3m",
      "tolerance": 50
    },
    {
      "type": "shadowsocks",
      "tag": "ss-example",
      "server": "ss.example.com",
      "server_port": 8388,
      "method": "2022-blake3-aes-128-gcm",
      "password": "example-ss-password",
      "network": "tcp"
    },
    {
      "type": "vmess",
      "tag": "vmess-example",
      "server": "vmess.example.com",
      "server_port": 443,
      "uuid": "00000000-0000-4000-8000-000000000001",
      "security": "auto",
      "alter_id": 0,
      "transport": {
        "type": "ws",
        "path": "/example-ws",
        "headers": {
          "Host": "vmess.example.com"
        },
        "max_early_data": 2048,
        "early_data_header_name": "Sec-WebSocket-Protocol"
      },
      "tls": {
        "enabled": true,
        "server_name": "vmess.example.com",
        "utls": {
          "enabled": true,
          "fingerprint": "chrome"
        }
      }
    },
    {
      "type": "vless",
      "tag": "vless-example",
      "server": "vless.example.com",
      "server_port": 443,
      "uuid": "00000000-0000-4000-8000-000000000002",
      "flow": "xtls-rprx-vision",
      "packet_encoding": "xudp",
      "tls": {
        "enabled": true,
        "server_name": "www.example.com",
        "utls": {
          "enabled": true,
          "fingerprint": "chrome"
        },
        "reality": {
          "enabled": true,
          "public_key": "example-reality-public-key-placeholder",
          "short_id": "0123456789abcdef"
        }
      }
    },
    {
      "type": "trojan",
      "tag": "trojan-example",
      "server": "trojan.example.com",
      "server_port": 443,
      "password": "example-trojan-password",
      "tls": {
        "enabled": true,
        "server_name": "trojan.example.com"
      }
    },
    {
      "type": "hysteria2",
      "tag": "hy2-example",
      "server": "hy2.example.com",
      "server_port": 443,
      "password": "example-hy2-password",
      "obfs": {
        "type": "salamander",
        "password": "example-obfs-password"
      },
      "tls": {
        "enabled": true,
        "server_name": "hy2.example.com",
        "alpn": ["h3"]
      }
    },
    {
      "type": "tuic",
      "tag": "tuic-example",
      "server": "tuic.example.com",
      "server_port": 443,
      "uuid": "00000000-0000-4000-8000-000000000003",
      "password": "example-tuic-password",
      "congestion_control": "bbr",
      "udp_relay_mode": "native",
      "tls": {
        "enabled": true,
        "server_name": "tuic.example.com",
        "alpn": ["h3"]
      }
    },
    {
      "type": "direct",
      "tag": "direct"
    }
  ],
  "route": {
    "rules": [
      {
        "action": "sniff"
      },
      {
        "protocol": "dns",
        "action": "hijack-dns"
      },
      {
        "ip_is_private": true,
        "outbound": "direct"
      },
      {
        "domain_suffix": ["example.invalid"],
        "outbound": "direct"
      }
    ],
    "final": "proxy",
    "auto_detect_interface": true
  }
}
```

## 03-dns-and-route-rules.json

DNS 与 route 规则面：多种 DNS server 类型、DNS 分流、rule_set
（远程/本地）、进程名、端口、网络类型与 reject 动作。

```json
{
  "log": {
    "level": "info"
  },
  "dns": {
    "servers": [
      {
        "type": "udp",
        "tag": "dns-local",
        "server": "192.0.2.53",
        "server_port": 53
      },
      {
        "type": "https",
        "tag": "dns-remote",
        "server": "dns.example.com",
        "server_port": 443,
        "path": "/dns-query",
        "detour": "proxy",
        "tls": {
          "enabled": true,
          "server_name": "dns.example.com"
        }
      },
      {
        "type": "tls",
        "tag": "dns-tls",
        "server": "dot.example.com",
        "server_port": 853,
        "tls": {
          "enabled": true,
          "server_name": "dot.example.com"
        }
      }
    ],
    "rules": [
      {
        "domain": ["exact.example.invalid"],
        "server": "dns-local"
      },
      {
        "domain_suffix": ["example.invalid"],
        "server": "dns-local"
      },
      {
        "domain_keyword": ["example-keyword"],
        "server": "dns-tls"
      },
      {
        "rule_set": ["geosite-example"],
        "server": "dns-local"
      },
      {
        "query_type": ["A", "AAAA"],
        "server": "dns-remote"
      }
    ],
    "final": "dns-remote",
    "strategy": "prefer_ipv4",
    "disable_cache": false,
    "independent_cache": true
  },
  "inbounds": [
    {
      "type": "mixed",
      "tag": "mixed-in",
      "listen": "127.0.0.1",
      "listen_port": 7890
    }
  ],
  "outbounds": [
    {
      "type": "selector",
      "tag": "proxy",
      "outbounds": ["vless-example", "direct"],
      "default": "vless-example"
    },
    {
      "type": "vless",
      "tag": "vless-example",
      "server": "vless.example.com",
      "server_port": 443,
      "uuid": "00000000-0000-4000-8000-000000000002",
      "tls": {
        "enabled": true,
        "server_name": "vless.example.com"
      }
    },
    {
      "type": "direct",
      "tag": "direct"
    }
  ],
  "route": {
    "rules": [
      {
        "action": "sniff",
        "timeout": "300ms"
      },
      {
        "protocol": "dns",
        "action": "hijack-dns"
      },
      {
        "inbound": ["mixed-in"],
        "process_name": ["example-app"],
        "outbound": "direct"
      },
      {
        "network": "udp",
        "port": [443],
        "action": "reject",
        "method": "drop"
      },
      {
        "ip_cidr": ["192.0.2.0/24", "198.51.100.0/24", "203.0.113.0/24"],
        "outbound": "direct"
      },
      {
        "rule_set": ["geosite-example", "geoip-example"],
        "outbound": "direct"
      },
      {
        "domain_suffix": ["example.com"],
        "port_range": ["8000:9000"],
        "outbound": "proxy"
      },
      {
        "ip_is_private": true,
        "outbound": "direct"
      }
    ],
    "rule_set": [
      {
        "type": "remote",
        "tag": "geosite-example",
        "format": "binary",
        "url": "https://example.com/rules/geosite-example.srs",
        "download_detour": "proxy",
        "update_interval": "24h"
      },
      {
        "type": "local",
        "tag": "geoip-example",
        "format": "binary",
        "path": "geoip-example.srs"
      }
    ],
    "final": "proxy",
    "auto_detect_interface": true,
    "default_domain_resolver": {
      "server": "dns-local",
      "strategy": "prefer_ipv4"
    }
  }
}
```

## 04-tun-inbound.json

TUN 入站形态（Android / 桌面通用字段）+ experimental 段。

```json
{
  "log": {
    "level": "info",
    "timestamp": true
  },
  "dns": {
    "servers": [
      {
        "type": "https",
        "tag": "dns-remote",
        "server": "dns.example.com",
        "server_port": 443,
        "path": "/dns-query",
        "detour": "proxy",
        "tls": {
          "enabled": true,
          "server_name": "dns.example.com"
        }
      },
      {
        "type": "udp",
        "tag": "dns-local",
        "server": "192.0.2.53",
        "server_port": 53
      }
    ],
    "final": "dns-remote"
  },
  "inbounds": [
    {
      "type": "tun",
      "tag": "tun-in",
      "interface_name": "tun-example",
      "address": ["172.19.0.1/30", "fdfe:dcba:9876::1/126"],
      "mtu": 9000,
      "auto_route": true,
      "strict_route": true,
      "stack": "mixed",
      "endpoint_independent_nat": true
    }
  ],
  "outbounds": [
    {
      "type": "selector",
      "tag": "proxy",
      "outbounds": ["hy2-example", "direct"],
      "default": "hy2-example"
    },
    {
      "type": "hysteria2",
      "tag": "hy2-example",
      "server": "hy2.example.com",
      "server_port": 443,
      "password": "example-hy2-password",
      "tls": {
        "enabled": true,
        "server_name": "hy2.example.com",
        "alpn": ["h3"]
      }
    },
    {
      "type": "direct",
      "tag": "direct"
    }
  ],
  "route": {
    "rules": [
      {
        "action": "sniff"
      },
      {
        "protocol": "dns",
        "action": "hijack-dns"
      },
      {
        "ip_is_private": true,
        "outbound": "direct"
      }
    ],
    "final": "proxy",
    "auto_detect_interface": true,
    "default_domain_resolver": "dns-local"
  },
  "experimental": {
    "cache_file": {
      "enabled": true,
      "path": "cache-example.db",
      "store_fakeip": true
    },
    "clash_api": {
      "external_controller": "127.0.0.1:9090",
      "secret": "example-clash-api-secret",
      "default_mode": "rule"
    }
  }
}
```

## 05-unsupported-lossreport.json

LossReport 探针：JSON 合法，但包含适配层预计无法无损映射的字段。
适配层导入本样本时，下表每一行都应产生一条 LossReport 记录
（`core/adapter/LossReport.kt` 的 `LossItem`），不得静默丢弃；
severity 为预期分级（`UNSUPPORTED` / `DROPPED` / `APPROXIMATED`）。
若某项后续已支持，应同步更新本表并在测试中改为断言无损。

| 字段路径 | 预期 severity | 不支持原因 |
| --- | --- | --- |
| `endpoints[]`（wireguard / tailscale） | `UNSUPPORTED` | IR 无 endpoint 概念 |
| `services[]`（derp） | `UNSUPPORTED` | IR 无 service 概念 |
| `dns.servers[]` 中 `type: "fakeip"` | `DROPPED` | fakeip 地址池语义无法映射 |
| `dns.client_subnet` | `DROPPED` | ECS 子网提示无对应字段 |
| `inbounds[].platform.http_proxy` | `DROPPED` | 平台专属字段 |
| `outbounds[]` shadowsocks `plugin` / `plugin_opts` | `UNSUPPORTED` | plugin 形态未建模 |
| `outbounds[]` vmess `transport.type: "httpupgrade"` | `UNSUPPORTED` | transport 类型未建模 |
| `outbounds[]` hysteria2 `up_mbps` / `down_mbps`（brutal） | `APPROXIMATED` | 节点可用，brutal 拥塞参数无对应字段 |
| `outbounds[].multiplex`（含 brutal） | `APPROXIMATED` | 节点可用，multiplex 未建模 |
| `route.rules[].process_path_regex` | `DROPPED` | 进程路径正则无对应规则类型 |
| `route.rules[].wifi_ssid` | `DROPPED` | Wi-Fi 条件无对应规则类型 |
| `experimental.clash_api.external_ui` | `DROPPED` | 外部 UI 下载语义不迁移 |
| `x-qingyu-unknown-example-field` | `DROPPED` | 未知顶层字段，必须上报而非忽略 |

```json
{
  "log": {
    "level": "debug"
  },
  "x-qingyu-unknown-example-field": true,
  "dns": {
    "servers": [
      {
        "type": "fakeip",
        "tag": "dns-fakeip",
        "inet4_range": "198.18.0.0/15",
        "inet6_range": "fc00::/18"
      },
      {
        "type": "https",
        "tag": "dns-remote",
        "server": "dns.example.com",
        "server_port": 443,
        "path": "/dns-query",
        "detour": "proxy",
        "tls": {
          "enabled": true,
          "server_name": "dns.example.com"
        }
      }
    ],
    "final": "dns-fakeip",
    "client_subnet": "203.0.113.0/24"
  },
  "endpoints": [
    {
      "type": "wireguard",
      "tag": "wg-example",
      "address": ["172.16.0.2/32"],
      "private_key": "example-wireguard-private-key-placeholder",
      "peers": [
        {
          "address": "wg.example.com",
          "port": 51820,
          "public_key": "example-wireguard-public-key-placeholder",
          "allowed_ips": ["0.0.0.0/0"],
          "persistent_keepalive_interval": 25
        }
      ]
    },
    {
      "type": "tailscale",
      "tag": "ts-example",
      "auth_key": "example-tailscale-auth-key-placeholder",
      "hostname": "example-host"
    }
  ],
  "services": [
    {
      "type": "derp",
      "tag": "derp-example",
      "listen": "127.0.0.1",
      "listen_port": 8443,
      "tls": {
        "enabled": true,
        "server_name": "derp.example.com"
      }
    }
  ],
  "inbounds": [
    {
      "type": "tun",
      "tag": "tun-in",
      "address": ["172.19.0.1/30"],
      "auto_route": true,
      "platform": {
        "http_proxy": {
          "enabled": true,
          "server": "127.0.0.1",
          "server_port": 7890
        }
      }
    }
  ],
  "outbounds": [
    {
      "type": "selector",
      "tag": "proxy",
      "outbounds": ["ss-plugin-example", "vmess-upgrade-example", "hy2-brutal-example", "direct"],
      "default": "ss-plugin-example"
    },
    {
      "type": "shadowsocks",
      "tag": "ss-plugin-example",
      "server": "ss.example.com",
      "server_port": 8388,
      "method": "aes-128-gcm",
      "password": "example-ss-password",
      "plugin": "obfs-local",
      "plugin_opts": "obfs=http;obfs-host=www.example.com"
    },
    {
      "type": "vmess",
      "tag": "vmess-upgrade-example",
      "server": "vmess.example.com",
      "server_port": 443,
      "uuid": "00000000-0000-4000-8000-000000000001",
      "security": "auto",
      "transport": {
        "type": "httpupgrade",
        "path": "/example-upgrade",
        "host": "vmess.example.com"
      },
      "tls": {
        "enabled": true,
        "server_name": "vmess.example.com"
      }
    },
    {
      "type": "hysteria2",
      "tag": "hy2-brutal-example",
      "server": "hy2.example.com",
      "server_port": 443,
      "password": "example-hy2-password",
      "up_mbps": 100,
      "down_mbps": 200,
      "tls": {
        "enabled": true,
        "server_name": "hy2.example.com",
        "alpn": ["h3"]
      }
    },
    {
      "type": "vless",
      "tag": "vless-mux-example",
      "server": "vless.example.com",
      "server_port": 443,
      "uuid": "00000000-0000-4000-8000-000000000002",
      "multiplex": {
        "enabled": true,
        "protocol": "h2mux",
        "max_connections": 4,
        "brutal": {
          "enabled": true,
          "up_mbps": 50,
          "down_mbps": 100
        }
      },
      "tls": {
        "enabled": true,
        "server_name": "vless.example.com"
      }
    },
    {
      "type": "direct",
      "tag": "direct"
    }
  ],
  "route": {
    "rules": [
      {
        "process_path_regex": ["^/usr/bin/example-.*$"],
        "outbound": "direct"
      },
      {
        "wifi_ssid": ["ExampleWiFi"],
        "outbound": "direct"
      },
      {
        "ip_is_private": true,
        "outbound": "direct"
      }
    ],
    "final": "proxy",
    "auto_detect_interface": true
  },
  "experimental": {
    "clash_api": {
      "external_controller": "127.0.0.1:9090",
      "external_ui": "example-ui",
      "secret": "example-clash-api-secret"
    }
  }
}
```

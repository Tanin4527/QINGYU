package cc.tanin.qingyu

import cc.tanin.qingyu.core.net.ExitProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * IP-137 单元测试：ExitProbe 的 JSON 解析、国旗与国家-城市格式化、异常兜底。
 *
 * 夹具 IP 一律使用 RFC 5737 / RFC 3849 文档保留段（203.0.113.0/24、
 * 198.51.100.0/24、2001:db8::/32），不冒充真实出口；生产代码零演示数据。
 */
class ExitProbeTest {

    // ============================================================ ipapi 解析

    @Test fun parseIpapiHongKongFormatsFlagCountryCity() {
        val geo = ExitProbe.parseIpapi(
            """
            {"ip":"203.0.113.10","version":"IPv4","city":"Hong Kong",
             "region":"Kowloon City","country_code":"HK","country_name":"Hong Kong",
             "org":"Example Telecom","asn":"AS64500"}
            """.trimIndent(),
        )!!
        assertEquals("203.0.113.10", geo.ip)
        assertEquals("HK", geo.countryCode)
        assertEquals("AS64500", geo.asn)
        assertEquals("Example Telecom", geo.isp)
        // 城市与国家同名（香港）时改用地区：🇭🇰 香港-九龙
        assertEquals(
            "🇭🇰 香港-九龙",
            ExitProbe.formatLocation(geo.countryCode, geo.countryName, geo.city, geo.region),
        )
    }

    @Test fun parseIpapiSplitsAsnPrefixedOrgAndKeepsIpv6() {
        val geo = ExitProbe.parseIpapi(
            """
            {"ip":"2001:db8::1","city":"San Jose","region":"California",
             "country_code":"US","country_name":"United States",
             "org":"AS64501 Example Cloud LLC"}
            """.trimIndent(),
        )!!
        assertEquals("2001:db8::1", geo.ip)
        assertEquals("AS64501", geo.asn)
        assertEquals("Example Cloud LLC", geo.isp)
        assertEquals(
            "🇺🇸 美国-圣何塞",
            ExitProbe.formatLocation(geo.countryCode, geo.countryName, geo.city, geo.region),
        )
    }

    @Test fun parseIpapiErrorAndMalformedReturnNull() {
        assertNull(ExitProbe.parseIpapi("""{"error":true,"reason":"RateLimited"}"""))
        assertNull(ExitProbe.parseIpapi("not json"))
        assertNull(ExitProbe.parseIpapi(""))
        assertNull(ExitProbe.parseIpapi("""[1,2,3]"""))
    }

    @Test fun parseIpapiDropsInvalidIpButKeepsLocation() {
        val geo = ExitProbe.parseIpapi(
            """{"ip":"999.1.2.3","city":"Tokyo","country_code":"JP","country_name":"Japan"}""",
        )!!
        assertNull(geo.ip)
        assertEquals("JP", geo.countryCode)
        assertTrue(geo.hasLocation)
    }

    // ============================================================ ipwho 解析

    @Test fun parseIpwhoReadsPurityFlagsAndNumericAsn() {
        val info = ExitProbe.parseIpwho(
            """
            {"success":true,"ip":"198.51.100.23","type":"IPv4","country":"Japan",
             "country_code":"JP","region":"Tokyo","city":"Tokyo",
             "connection":{"asn":64502,"isp":"Example ISP","org":"Example Org"},
             "security":{"anonymous":false,"proxy":true,"vpn":true,"tor":false,"hosting":true}}
            """.trimIndent(),
        )!!
        assertEquals("198.51.100.23", info.geo.ip)
        assertEquals("AS64502", info.geo.asn)
        assertEquals("Example ISP", info.geo.isp)
        assertEquals(true, info.purity.proxy)
        assertEquals(false, info.purity.tor)
        assertEquals("检出标记：代理、VPN、机房/托管", info.purity.label)
    }

    @Test fun parseIpwhoFailureAndMissingSecurityAreHonest() {
        assertNull(ExitProbe.parseIpwho("""{"success":false,"message":"Invalid IP"}"""))
        val info = ExitProbe.parseIpwho(
            """{"success":true,"ip":"203.0.113.7","country_code":"SG","country":"Singapore","city":"Singapore"}""",
        )!!
        // 无 security 字段：标记全为未知，文案诚实「暂不可用」，不得当作纯净。
        assertFalse(info.purity.hasAnyData)
        assertEquals(ExitProbe.UNAVAILABLE_LABEL, info.purity.label)
    }

    @Test fun purityCleanFlagsLabelDoesNotOverclaim() {
        val purity = ExitProbe.Purity(proxy = false, vpn = false, tor = false)
        assertEquals("未检出代理/VPN/Tor 标记", purity.label)
    }

    // ============================================================ ipify / IP 校验

    @Test fun parseIpifyValidatesAddress() {
        assertEquals("203.0.113.99", ExitProbe.parseIpify("""{"ip":"203.0.113.99"}"""))
        assertEquals("2001:db8::99", ExitProbe.parseIpify("""{"ip":"2001:db8::99"}"""))
        assertNull(ExitProbe.parseIpify("""{"ip":"not-an-ip"}"""))
        assertNull(ExitProbe.parseIpify("""{}"""))
        assertNull(ExitProbe.parseIpify("garbage"))
    }

    @Test fun ipValidationRejectsMalformedAddresses() {
        assertTrue(ExitProbe.isValidIpv4("192.168.1.1"))
        assertFalse(ExitProbe.isValidIpv4("256.1.1.1"))
        assertFalse(ExitProbe.isValidIpv4("01.2.3.4"))
        assertFalse(ExitProbe.isValidIpv4("1.2.3"))
        assertTrue(ExitProbe.isValidIpv6("::1"))
        assertTrue(ExitProbe.isValidIpv6("2001:db8:85a3::8a2e:370:7334"))
        assertTrue(ExitProbe.isValidIpv6("::ffff:192.0.2.1"))
        assertFalse(ExitProbe.isValidIpv6("2001:db8:::1"))
        assertFalse(ExitProbe.isValidIpv6("12345::1"))
        assertFalse(ExitProbe.isValidIpv6("192.168.1.1"))
        assertFalse(ExitProbe.isValidIpv6(null))
    }

    // ============================================================ 国旗 / 地区格式化

    @Test fun flagEmojiFromCountryCode() {
        assertEquals("🇭🇰", ExitProbe.flagEmoji("HK"))
        assertEquals("🇺🇸", ExitProbe.flagEmoji("us"))
        assertEquals("", ExitProbe.flagEmoji("USA"))
        assertEquals("", ExitProbe.flagEmoji("H1"))
        assertEquals("", ExitProbe.flagEmoji(null))
    }

    @Test fun formatLocationFallbacks() {
        // 只有国家代码
        assertEquals("🇯🇵 日本", ExitProbe.formatLocation("JP", null, null, null))
        // 未收录国家回落上游英文名 + 未收录城市原样显示
        assertEquals(
            "🇫🇮 芬兰-Helsinki",
            ExitProbe.formatLocation("FI", "Finland", "Helsinki", null),
        )
        // 无国家只有城市（城市名仍走中文映射）
        assertEquals("东京", ExitProbe.formatLocation(null, null, "Tokyo", null))
        // 城市缺失用地区
        assertEquals(
            "🇺🇸 美国-California",
            ExitProbe.formatLocation("US", "United States", null, "California"),
        )
        // 全部缺失诚实降级
        assertEquals(
            ExitProbe.UNAVAILABLE_LABEL,
            ExitProbe.formatLocation(null, null, null, null),
        )
        assertEquals(
            ExitProbe.UNAVAILABLE_LABEL,
            ExitProbe.formatLocation("", " ", "", ""),
        )
    }

    // ============================================================ probe 全流程（假 Fetcher）

    private fun fakeLan() = listOf(
        ExitProbe.LanInterface("tun0", "198.51.100.2", isVirtual = true),
        ExitProbe.LanInterface("wlan0", "192.168.1.23"),
        ExitProbe.LanInterface("wlan0", "192.168.1.23"),
        ExitProbe.LanInterface("eth0", "192.168.1.24"),
    )

    @Test fun probeCombinesGeoIpv6AndPurity() {
        val requestedTimeouts = mutableListOf<Int>()
        val fetcher = ExitProbe.Fetcher { url, timeoutMs ->
            requestedTimeouts += timeoutMs
            when (url) {
                ExitProbe.GEO_URL ->
                    """{"ip":"203.0.113.10","city":"Hong Kong","region":"Kowloon City",""" +
                        """"country_code":"HK","country_name":"Hong Kong",""" +
                        """"org":"Example Telecom","asn":"AS64500"}"""
                ExitProbe.IPV6_URL -> """{"ip":"2001:db8::10"}"""
                ExitProbe.PURITY_URL ->
                    """{"success":true,"ip":"203.0.113.10","country_code":"HK",""" +
                        """"security":{"proxy":false,"vpn":false,"tor":false,"hosting":false}}"""
                else -> throw AssertionError("unexpected url $url")
            }
        }
        val result = ExitProbe.probe(fetcher = fetcher, lanProvider = { fakeLan() })
        assertEquals(ExitProbe.Status.AVAILABLE, result.status)
        assertEquals("203.0.113.10", result.publicIpv4)
        assertEquals("2001:db8::10", result.publicIpv6)
        assertEquals("🇭🇰 香港-九龙", result.locationLabel)
        assertEquals("AS64500 · Example Telecom", result.ispLabel)
        assertEquals("未检出代理/VPN/Tor 标记", result.purityLabel)
        // LAN：wlan0 在前、tun0 靠后、重复项去重
        assertEquals(listOf("wlan0", "eth0", "tun0"), result.lanInterfaces.map { it.name })
        assertTrue(requestedTimeouts.all { it in 1..ExitProbe.MAX_TIMEOUT_MS })
        assertTrue(result.errors.isEmpty())
    }

    @Test fun probeOfflineDegradesToUnavailableButKeepsLan() {
        val fetcher = ExitProbe.Fetcher { _, _ -> throw IOException("offline") }
        val result = ExitProbe.probe(fetcher = fetcher, lanProvider = { fakeLan() })
        assertEquals(ExitProbe.Status.UNAVAILABLE, result.status)
        assertNull(result.publicIpv4)
        assertNull(result.publicIpv6)
        assertNull(result.primaryPublicIp)
        assertEquals(ExitProbe.UNAVAILABLE_LABEL, result.locationLabel)
        assertEquals(ExitProbe.UNAVAILABLE_LABEL, result.purityLabel)
        assertEquals(ExitProbe.UNAVAILABLE_LABEL, result.ispLabel)
        assertEquals(3, result.lanInterfaces.size)
        assertTrue(result.errors.isNotEmpty())
    }

    @Test fun probePartialWhenOnlyIpv4Reachable() {
        val fetcher = ExitProbe.Fetcher { url, _ ->
            when (url) {
                ExitProbe.IPV4_URL -> """{"ip":"198.51.100.8"}"""
                else -> throw IOException("blocked")
            }
        }
        val result = ExitProbe.probe(fetcher = fetcher, lanProvider = { emptyList() })
        assertEquals(ExitProbe.Status.PARTIAL, result.status)
        assertEquals("198.51.100.8", result.publicIpv4)
        assertNull(result.publicIpv6)
        assertEquals(ExitProbe.UNAVAILABLE_LABEL, result.locationLabel)
    }

    @Test fun probeTotalBudgetNeverExceedsFiveSeconds() {
        var now = 0L
        val slices = mutableListOf<Int>()
        // 每个子请求都挂满分给它的全部预算再超时，验证总耗时仍 <= 5s。
        val fetcher = ExitProbe.Fetcher { _, timeoutMs ->
            slices += timeoutMs
            now += timeoutMs
            throw IOException("timeout")
        }
        val result = ExitProbe.probe(
            timeoutMs = 60_000, // 传入超限值也必须被钳制到 5s
            fetcher = fetcher,
            lanProvider = { emptyList() },
            clock = { now },
        )
        assertEquals(ExitProbe.Status.UNAVAILABLE, result.status)
        assertTrue("slices=$slices", slices.all { it <= ExitProbe.MAX_TIMEOUT_MS })
        assertTrue("total=${slices.sum()}", slices.sum() <= ExitProbe.MAX_TIMEOUT_MS)
        assertEquals(ExitProbe.MAX_TIMEOUT_MS.toLong(), now)
    }

    @Test fun probeLanFailureDoesNotBreakResult() {
        val fetcher = ExitProbe.Fetcher { url, _ ->
            when (url) {
                ExitProbe.GEO_URL ->
                    """{"ip":"203.0.113.5","city":"Tokyo","country_code":"JP","country_name":"Japan"}"""
                else -> throw IOException("blocked")
            }
        }
        val result = ExitProbe.probe(
            fetcher = fetcher,
            lanProvider = { throw SecurityException("denied") },
        )
        assertEquals(ExitProbe.Status.AVAILABLE, result.status)
        assertTrue(result.lanInterfaces.isEmpty())
        assertTrue(result.errors.any { it.startsWith("lan:") })
    }

    @Test fun sortLanInterfacesPrioritizesWlanEthTun() {
        val sorted = ExitProbe.sortLanInterfaces(fakeLan())
        assertEquals(listOf("wlan0", "eth0", "tun0"), sorted.map { it.name })
        assertEquals("wlan0 · 192.168.1.23", sorted.first().label)
    }
}

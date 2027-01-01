package cc.tanin.qingyu

import cc.tanin.qingyu.core.adapter.FormatSniffer
import cc.tanin.qingyu.core.adapter.ImportOptions
import cc.tanin.qingyu.core.adapter.LossSeverity
import cc.tanin.qingyu.core.adapter.SourceFormat
import cc.tanin.qingyu.core.adapter.engine.MihomoAdapter
import cc.tanin.qingyu.core.adapter.importer.UriImporter
import cc.tanin.qingyu.core.model.ProxyGroupType
import cc.tanin.qingyu.core.model.ProxySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * A-02：FormatSniffer 确定性识别（YAML / sing-box JSON / Loon INI / QX /
 * URI 列表 / Base64 订阅，未知明确报错）与 UriImporter 映射到 IR
 * （不支持协议 / 缺字段 / 坏行全部进 LossReport，零静默丢失）。
 * 样例一律使用 example.com 占位，不含真实凭据。
 */
class FormatSnifferAndUriImporterTest {

    private val uuid = "11111111-2222-3333-4444-555555555555"
    private val importer = UriImporter()

    private fun b64(text: String): String =
        Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    private fun ssUri(name: String = "HK-SS"): String =
        "ss://${b64("aes-256-gcm:password")}@example.com:8388#$name"

    private fun vmessUri(): String {
        val json = "{\"v\":\"2\",\"ps\":\"JP-VMess\",\"add\":\"jp.example.com\",\"port\":\"443\"," +
            "\"id\":\"$uuid\",\"aid\":\"64\",\"scy\":\"auto\",\"net\":\"ws\",\"host\":\"jp.example.com\"," +
            "\"path\":\"/ws\",\"tls\":\"tls\",\"sni\":\"jp.example.com\",\"alpn\":\"h2,http/1.1\",\"fp\":\"chrome\"}"
        return "vmess://${b64(json)}"
    }

    private fun vlessUri(name: String = "DE-VLESS"): String =
        "vless://$uuid@de.example.com:443?encryption=none&headerType=none&security=reality&pbk=examplePublicKey" +
            "&sid=abcd&flow=xtls-rprx-vision&type=tcp&sni=www.example.com&fp=chrome#$name"

    // ---------------------------------------------------------- FormatSniffer

    @Test
    fun sniffMihomoYaml() {
        val yaml = """
            mixed-port: 7890
            proxies:
              - name: HK-1
                type: ss
                server: example.com
                port: 8388
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val result = FormatSniffer.sniff(yaml)
        assertEquals(SourceFormat.MIHOMO_YAML, result.format)
        assertTrue(result.isKnown)
    }

    @Test
    fun sniffSingBoxJson() {
        val strong = """{"log":{"level":"info"},"inbounds":[],"outbounds":[{"type":"direct","tag":"direct"}]}"""
        assertEquals(SourceFormat.SING_BOX_JSON, FormatSniffer.sniff(strong).format)

        val weakCombo = """{"dns":{"servers":[]},"route":{"rules":[]}}"""
        assertEquals(SourceFormat.SING_BOX_JSON, FormatSniffer.sniff(weakCombo).format)
    }

    @Test
    fun sniffGenericJsonIsUnknownWithExplicitError() {
        val result = FormatSniffer.sniff("""{"foo":1,"bar":[2,3]}""")
        assertEquals(SourceFormat.UNKNOWN, result.format)
        assertFalse(result.isKnown)
        assertEquals("format.json-unknown", result.errorCode)
        assertTrue(result.errorMessage.isNotBlank())
    }

    @Test
    fun sniffLoonIniSectionsAndBareProxyLines() {
        val conf = """
            [General]
            proxy-test-url = http://www.example.com/generate_204
            [Proxy]
            HK = Shadowsocks, example.com, 8388, aes-256-gcm, "password"
            [Rule]
            FINAL,DIRECT
        """.trimIndent()
        assertEquals(SourceFormat.LOON_INI, FormatSniffer.sniff(conf).format)

        val bare = "HK = Shadowsocks, example.com, 8388, aes-256-gcm, \"password\""
        assertEquals(SourceFormat.LOON_INI, FormatSniffer.sniff(bare).format)
    }

    @Test
    fun sniffQuantumultXLinesAndSections() {
        val line = "shadowsocks=example.com:8388, method=aes-256-gcm, password=password, tag=HK-QX"
        assertEquals(SourceFormat.QUANTUMULT_X, FormatSniffer.sniff(line).format)

        val conf = "[general]\n[server_local]\n$line\n[filter_local]\nfinal, direct"
        assertEquals(SourceFormat.QUANTUMULT_X, FormatSniffer.sniff(conf).format)
    }

    @Test
    fun sniffUriListMixedProtocols() {
        val text = listOf(ssUri(), vmessUri(), vlessUri(), "# comment", "").joinToString("\n")
        val result = FormatSniffer.sniff(text)
        assertEquals(SourceFormat.URI_LIST, result.format)
    }

    @Test
    fun sniffBase64SubscriptionVariants() {
        val plain = listOf(ssUri(), vlessUri()).joinToString("\n")

        val standard = FormatSniffer.sniff(b64(plain))
        assertEquals(SourceFormat.BASE64_SUBSCRIPTION, standard.format)
        assertEquals(SourceFormat.URI_LIST, standard.innerFormat)
        assertEquals(plain, standard.decodedText)

        // URL-safe、无填充、含换行折叠。
        val urlSafe = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(plain.toByteArray(Charsets.UTF_8))
        val folded = urlSafe.chunked(40).joinToString("\n")
        val foldedResult = FormatSniffer.sniff(folded)
        assertEquals(SourceFormat.BASE64_SUBSCRIPTION, foldedResult.format)
        assertEquals(SourceFormat.URI_LIST, foldedResult.innerFormat)
    }

    @Test
    fun sniffBase64OfYamlKeepsInnerFormat() {
        val result = FormatSniffer.sniff(b64("proxies:\n  - name: HK-1\n"))
        assertEquals(SourceFormat.BASE64_SUBSCRIPTION, result.format)
        assertEquals(SourceFormat.MIHOMO_YAML, result.innerFormat)
        assertFalse(importer.canImport(b64("proxies:\n  - name: HK-1\n")))
    }

    @Test
    fun sniffUnknownInputsReturnExplicitErrors() {
        val empty = FormatSniffer.sniff("  \n ")
        assertEquals(SourceFormat.UNKNOWN, empty.format)
        assertEquals("format.empty", empty.errorCode)

        val garbage = FormatSniffer.sniff("hello world, this is not a config")
        assertEquals(SourceFormat.UNKNOWN, garbage.format)
        assertEquals("format.unknown", garbage.errorCode)
        assertTrue(garbage.errorMessage.isNotBlank())

        // 通用 YAML（无 Clash 顶层键）不猜测。
        assertEquals(SourceFormat.UNKNOWN, FormatSniffer.sniff("foo: bar\nbaz: qux").format)

        // 订阅 URL 本身不是节点 URI 列表。
        assertEquals(
            SourceFormat.UNKNOWN,
            FormatSniffer.sniff("https://example.com/sub?token=placeholder").format,
        )

        // hint 不单独作为判定依据。
        assertEquals(SourceFormat.UNKNOWN, FormatSniffer.sniff("hello world", "config.yaml").format)
    }

    // ------------------------------------------------------------ UriImporter

    @Test
    fun importMapsMainstreamProtocolsToIr() {
        val text = listOf(
            ssUri(),
            vmessUri(),
            vlessUri(),
            "trojan://password@sg.example.com:443?sni=sg.example.com&alpn=h2,http/1.1&allowInsecure=1#SG-Trojan",
            "hysteria2://password@us.example.com:443?sni=us.example.com&obfs=salamander" +
                "&obfs-password=obfspassword&mport=20000-30000#US-Hy2",
            "tuic://$uuid:password@kr.example.com:443?sni=kr.example.com" +
                "&congestion_control=bbr&udp_relay_mode=native#KR-TUIC",
            "socks5://user:password@proxy.example.com:1080#SOCKS",
            "http://user:password@proxy.example.com:8080#HTTP",
        ).joinToString("\n")

        val result = importer.importConfig(text)
        assertTrue(result.isSuccess)
        assertEquals("uri-list", result.sourceFormat)
        assertTrue("losses: ${result.lossReport.items}", result.lossReport.isEmpty)

        val proxies = result.config!!.proxies
        assertEquals(8, proxies.size)

        val ss = proxies[0] as ProxySpec.Shadowsocks
        assertEquals("example.com", ss.server)
        assertEquals(8388, ss.port)
        assertEquals("aes-256-gcm", ss.cipher)

        val vmess = proxies[1] as ProxySpec.Vmess
        assertEquals(uuid, vmess.uuid)
        assertEquals("ws", vmess.transport.network)
        assertEquals("/ws", vmess.transport.path)
        assertEquals(64, vmess.alterId)
        assertEquals(listOf("h2", "http/1.1"), vmess.tls.alpn)
        assertEquals("chrome", vmess.tls.fingerprint)
        assertTrue(vmess.tls.enabled)
        assertEquals("jp.example.com", vmess.tls.serverName)

        val vless = proxies[2] as ProxySpec.Vless
        assertEquals("xtls-rprx-vision", vless.flow)
        assertEquals("examplePublicKey", vless.tls.realityPublicKey)
        assertEquals("abcd", vless.tls.realityShortId)
        assertEquals("chrome", vless.tls.fingerprint)

        val trojan = proxies[3] as ProxySpec.Trojan
        assertTrue(trojan.tls.enabled)
        assertTrue(trojan.tls.skipCertVerify)
        assertEquals(listOf("h2", "http/1.1"), trojan.tls.alpn)

        val hy2 = proxies[4] as ProxySpec.Hysteria2
        assertEquals("salamander", hy2.obfs)
        assertEquals("20000-30000", hy2.ports)

        val tuic = proxies[5] as ProxySpec.Tuic
        assertEquals(uuid, tuic.uuid)
        assertEquals("bbr", tuic.congestionControl)
        assertEquals("native", tuic.udpRelayMode)

        val socks = proxies[6] as ProxySpec.Socks5
        assertEquals("user", socks.username)
        assertEquals(1080, socks.port)

        val http = proxies[7] as ProxySpec.Http
        assertEquals(8080, http.port)
    }

    @Test
    fun importBase64SubscriptionEndToEnd() {
        val plain = listOf(ssUri(), vlessUri()).joinToString("\n")
        val result = importer.importConfig(b64(plain), ImportOptions(sourceName = "airport-a"))
        assertTrue(result.isSuccess)
        assertEquals("base64-subscription", result.sourceFormat)
        assertEquals("airport-a", result.config!!.metadata.name)
        assertEquals(2, result.config!!.proxies.size)
        assertTrue(importer.canImport(b64(plain)))
    }

    @Test
    fun importMixedPlainAndBase64Lines() {
        val trojanLine = "trojan://password@sg.example.com:443?sni=sg.example.com#SG-Trojan"
        val text = ssUri() + "\n" + b64(trojanLine) + "\n# trailing comment"
        val result = importer.importConfig(text)
        assertTrue(result.isSuccess)
        assertEquals(2, result.config!!.proxies.size)
        assertTrue(result.lossReport.isEmpty)
    }

    @Test
    fun importUnsupportedAndMissingFieldsGoToLossReport() {
        val ssrBody = b64(
            "example.com:8388:origin:aes-256-cfb:plain:${b64("password")}/?remarks=${b64("SSR-Node")}",
        )
        val text = listOf(
            ssUri(),
            "naive://password@example.com:443#Naive-Node",
            "anytls://password@example.com:443#AnyTLS-Node",
            "ssr://$ssrBody",
            "vless://@example.com:443#NoUuid",
            "ss://${b64("password")}@example.com:8388#NoCipher",
            "tuic://password@example.com:443#TuicNoUuid",
        ).joinToString("\n")

        val result = importer.importConfig(text)
        assertNotNull(result.config)
        // ss + AnyTLS + SSR + TUIC(近似导入)；naive / 缺 uuid / 缺 cipher 被丢弃并记录。
        assertEquals(4, result.config!!.proxies.size)
        assertEquals(1, result.config!!.proxies.filterIsInstance<ProxySpec.AnyTls>().size)
        assertEquals(1, result.config!!.proxies.filterIsInstance<ProxySpec.ShadowsocksR>().size)

        val codes = result.lossReport.items.map { it.code }
        assertTrue(codes.contains("proxy.protocol-unsupported"))
        assertEquals(
            2,
            result.lossReport.items.count {
                it.code == "proxy.missing-field" && it.severity == LossSeverity.DROPPED
            },
        )
        assertTrue(
            result.lossReport.items.any {
                it.severity == LossSeverity.UNSUPPORTED && it.sourceItem.contains("naive")
            },
        )
        assertTrue(
            result.lossReport.items.any {
                it.severity == LossSeverity.APPROXIMATED && it.sourceItem.contains("TuicNoUuid")
            },
        )
    }

    @Test
    fun importBadLinesAndUnmappedOptionsAreReportedWithoutSecrets() {
        val text = listOf(
            ssUri(),
            "this is not a uri line with secretpassword123",
            "vless://$uuid@de.example.com:443?security=tls&encryption=secretvalue123#DE",
        ).joinToString("\n")

        val result = importer.importConfig(text)
        assertNotNull(result.config)
        assertEquals(2, result.config!!.proxies.size)

        val lossText = result.lossReport.items.joinToString(" ") {
            "${it.code} ${it.sourceItem} ${it.reason}"
        }
        assertTrue(lossText.contains("import.unrecognized-line"))
        assertTrue(lossText.contains("proxy.unmapped-options"))
        assertTrue(lossText.contains("encryption"))
        assertFalse(lossText.contains("secretpassword123"))
        assertFalse(lossText.contains("secretvalue123"))
    }

    @Test
    fun importDuplicateNamesAreRenamedDeterministically() {
        val text = listOf(ssUri("HK"), ssUri("HK"), ssUri("HK")).joinToString("\n")
        val result = importer.importConfig(text)
        assertEquals(
            listOf("HK", "HK 2", "HK 3"),
            result.config!!.proxies.map { it.name },
        )
        assertEquals(2, result.lossReport.items.count { it.code == "proxy.duplicate-name" })
    }

    @Test
    fun importStrictModeUpgradesLossToValidationError() {
        val text = ssUri() + "\ngarbage line here"
        val relaxed = importer.importConfig(text)
        assertTrue(relaxed.isSuccess)

        val strict = importer.importConfig(text, ImportOptions(strict = true))
        assertNotNull(strict.config)
        assertFalse(strict.isSuccess)
        assertEquals("import.strict-loss", strict.validation.errors.single().code)
    }

    @Test
    fun importRejectsOtherFormatsAndEmptyResults() {
        val yaml = importer.importConfig("proxies:\n  - name: HK-1\n")
        assertNull(yaml.config)
        assertEquals("import.unsupported-format", yaml.validation.errors.single().code)
        assertFalse(importer.canImport("proxies:\n  - name: HK-1\n"))

        val onlyUnsupported = importer.importConfig("naive://password@example.com:443#Naive")
        assertNull(onlyUnsupported.config)
        assertEquals("import.no-proxies", onlyUnsupported.validation.errors.single().code)
        assertEquals(1, onlyUnsupported.lossReport.items.size)

        val empty = importer.importConfig("")
        assertNull(empty.config)
        assertEquals("format.empty", empty.validation.errors.single().code)
    }

    // ------------------------------------------------- URI-120 回归

    @Test
    fun sniffEveryUriProtocolSingleAndMultiLine() {
        val singles = listOf(
            ssUri(),
            vmessUri(),
            vlessUri(),
            "trojan://password@sg.example.com:443?sni=sg.example.com#SG-Trojan",
            "hysteria2://password@us.example.com:443?sni=us.example.com#US-Hy2",
            "hy2://password@us.example.com:443?sni=us.example.com#US-Hy2-Alias",
            "tuic://$uuid:password@kr.example.com:443?sni=kr.example.com#KR-TUIC",
            "socks5://user:password@proxy.example.com:1080#SOCKS",
            "socks5://proxy.example.com:1080#SOCKS-NoAuth",
            "http://user:password@proxy.example.com:8080#HTTP",
            "http://proxy.example.com:8080#HTTP-NoAuth",
            "https://proxy.example.com:8443#HTTPS-NoAuth",
        )
        for (line in singles) {
            assertEquals(line, SourceFormat.URI_LIST, FormatSniffer.sniff(line).format)
        }
        val multi = FormatSniffer.sniff(singles.joinToString("\n"))
        assertEquals(SourceFormat.URI_LIST, multi.format)

        // 带路径 / 查询串的 http(s) URL 是订阅地址，不是节点 URI。
        assertEquals(
            SourceFormat.UNKNOWN,
            FormatSniffer.sniff("https://example.com:8443/sub?token=placeholder").format,
        )
        // 无凭据又无显式端口的 socks5 无法与普通主机名区分，不猜测。
        assertEquals(
            SourceFormat.UNKNOWN,
            FormatSniffer.sniff("socks5://proxy.example.com#SOCKS").format,
        )
    }

    @Test
    fun sniffSurgeWeightedKeysBeatSharedKeys() {
        // dns-server / skip-proxy 是 Loon·Surge 共用键（零权重），
        // 不得把带 Surge 专有键的配置抢判成 Loon。
        val surge = """
            [General]
            loglevel = notify
            bypass-system = true
            allow-wifi-access = false
            internet-test-url = http://www.example.com/generate_204
            proxy-test-url = http://www.example.com/generate_204
            dns-server = 223.5.5.5
            skip-proxy = 127.0.0.1, localhost
            [Proxy]
            HK = Shadowsocks, example.com, 8388, aes-256-gcm, "password"
            [Rule]
            FINAL,DIRECT
        """.trimIndent()
        val result = FormatSniffer.sniff(surge)
        assertEquals(SourceFormat.SURGE_INI, result.format)
        assertEquals("surge", result.format.id)

        val surgeSections = """
            [General]
            dns-server = 223.5.5.5
            [URL Rewrite]
            ^https://example.com/ad reject
            [Rule]
            %APPEND% FINAL,DIRECT
        """.trimIndent()
        assertEquals(SourceFormat.SURGE_INI, FormatSniffer.sniff(surgeSections).format)
    }

    @Test
    fun sniffLoonMarkersOutweighSurgeTestUrlKeys() {
        // 只有 proxy-test-url（+2）不足以判 Surge，仍按 Loon（向后兼容）。
        val loon = """
            [General]
            proxy-test-url = http://www.example.com/generate_204
            resource-parser = https://example.com/parser.js
            dns-server = 223.5.5.5
            skip-proxy = 127.0.0.1
            [Remote Proxy]
            sub = https://example.com/sub
            [Proxy]
            HK = Shadowsocks, example.com, 8388, aes-256-gcm, "password"
        """.trimIndent()
        assertEquals(SourceFormat.LOON_INI, FormatSniffer.sniff(loon).format)
    }

    @Test
    fun importAddsDefaultGroupsAndMatchRule() {
        val text = listOf(ssUri(), "hy2://password@us.example.com:443?sni=us.example.com#US-Hy2")
            .joinToString("\n")
        val result = importer.importConfig(text)
        assertTrue(result.isSuccess)
        val config = result.config!!
        assertEquals(listOf("HK-SS", "US-Hy2"), config.proxies.map { it.name })

        assertEquals(2, config.proxyGroups.size)
        val select = config.proxyGroups[0]
        assertEquals("节点选择", select.name)
        assertEquals(ProxyGroupType.SELECT, select.type)
        assertEquals(listOf("自动选择", "HK-SS", "US-Hy2", "DIRECT"), select.proxies)

        val auto = config.proxyGroups[1]
        assertEquals("自动选择", auto.name)
        assertEquals(ProxyGroupType.URL_TEST, auto.type)
        assertEquals(listOf("HK-SS", "US-Hy2"), auto.proxies)
        assertTrue(auto.url.isNotBlank())
        assertTrue(auto.intervalSeconds > 0)

        assertEquals(1, config.rules.size)
        assertEquals("MATCH", config.rules.single().type)
        assertEquals("节点选择", config.rules.single().policy)

        // 经 MihomoAdapter 序列化合法：无校验错误，含默认组与兜底规则。
        val adapter = MihomoAdapter()
        assertTrue(adapter.validate(config).errors.toString(), adapter.validate(config).isValid)
        val rendered = adapter.render(config)
        assertTrue(rendered.validation.errors.toString(), rendered.isSuccess)
        val yaml = rendered.content!!
        assertTrue(yaml.contains("proxy-groups:"))
        assertTrue(yaml.contains("type: url-test"))
        assertTrue(yaml.contains("- \"MATCH,节点选择\""))
    }

    @Test
    fun importBase64UrlSafeNoPaddingAlsoGetsDefaultGroups() {
        val plain = listOf(ssUri("HK"), ssUri("HK"), "garbage line").joinToString("\n")
        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(plain.toByteArray(Charsets.UTF_8))
        val result = importer.importConfig(encoded)
        assertTrue(result.isSuccess)
        val config = result.config!!
        // 重名加 ` 2` 后缀，坏行进 LossReport 不中断整份订阅。
        assertEquals(listOf("HK", "HK 2"), config.proxies.map { it.name })
        assertTrue(result.lossReport.items.any { it.code == "import.unrecognized-line" })
        assertTrue(result.lossReport.items.any { it.code == "proxy.duplicate-name" })
        // 策略组成员引用去重后的节点名。
        assertEquals(listOf("HK", "HK 2"), config.proxyGroups[1].proxies)
        assertEquals("MATCH", config.rules.single().type)
    }

    @Test
    fun importNodeNamedLikeDefaultGroupOrBuiltinIsRenamed() {
        val text = listOf(ssUri("节点选择"), ssUri("自动选择"), ssUri("DIRECT")).joinToString("\n")
        val result = importer.importConfig(text)
        assertTrue(result.isSuccess)
        assertEquals(
            listOf("节点选择 2", "自动选择 2", "DIRECT 2"),
            result.config!!.proxies.map { it.name },
        )
        // 节点 / 策略组共用命名空间无重名，MihomoAdapter 校验无错误。
        assertTrue(MihomoAdapter().validate(result.config!!).isValid)
    }
}

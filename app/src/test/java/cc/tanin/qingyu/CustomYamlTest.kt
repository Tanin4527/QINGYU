package cc.tanin.qingyu

import cc.tanin.qingyu.core.engine.CustomYaml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomYamlTest {

    private val sample = """
        # 机场 Clash YAML 示例
        port: 7890
        mixed-port: 7890
        external-controller: 0.0.0.0:9090
        proxies:
          - name: HK 01
            type: ss
            server: a.example.com
            port: 443
          - name: JP 01
            type: vmess
            server: b.example.com
            port: 443
        proxy-groups:
          - name: PROXY
            type: select
            proxies:
              - HK 01
              - JP 01
        rules:
          - DOMAIN-SUFFIX,openai.com,PROXY
          - MATCH,DIRECT
        dns:
          enable: true
          nameserver:
            - 223.5.5.5
    """.trimIndent()

    @Test fun analyzeCountsStructure() {
        val s = CustomYaml.analyze(sample)
        assertTrue(s.exists)
        assertEquals(2, s.proxies)
        assertEquals(1, s.groups)
        assertEquals(2, s.rules)
        assertTrue(s.hasDns)
        assertTrue(s.bytes > 0)
        assertTrue(s.lines > 10)
    }

    @Test fun analyzeBlankIsEmpty() {
        val s = CustomYaml.analyze("   \n\n ")
        assertFalse(s.exists)
        assertEquals(0, s.lines)
        assertEquals(0, s.proxies)
    }
}

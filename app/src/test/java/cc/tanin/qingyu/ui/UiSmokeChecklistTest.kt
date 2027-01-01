package cc.tanin.qingyu.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QA-179：云端自动验收底座清单校验（纯 JVM 单测，不依赖 Android SDK / 模拟器）。
 *
 * 校验三件事：
 * 1) `.github/workflows/ui-smoke.yml` 具备 workflow_dispatch、KVM、API 35 模拟器、
 *    debug APK 安装启动、screencap 截图、`dumpsys gfxinfo cc.tanin.qingyu framestats` 与 artifact 上传；
 * 2) `docs/qa-automation.md` 写清 Roborazzi 三联图（改前/改后/差异）、单 PR ≤300 行 / 20KB、
 *    以及 S20 Tailscale + Termux SSH / 无线 ADB 防断联硬约束；
 * 3) 三个文件不含硬编码密钥、真实 IP 或私钥。
 */
class UiSmokeChecklistTest {

    private val workflowPath = ".github/workflows/ui-smoke.yml"
    private val docsPath = "docs/qa-automation.md"
    private val testPath = "app/src/test/java/cc/tanin/qingyu/ui/UiSmokeChecklistTest.kt"

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, workflowPath).isFile) return dir
            dir = dir.parentFile
        }
        throw AssertionError("找不到仓库根目录（从 ${System.getProperty("user.dir")} 向上）")
    }

    private fun read(path: String): String {
        val f = File(repoRoot(), path)
        assertTrue("缺少文件：$path", f.isFile)
        return f.readText(Charsets.UTF_8)
    }

    private fun assertContainsAll(label: String, text: String, needles: List<String>) {
        val missing = needles.filterNot { text.contains(it) }
        assertTrue("$label 缺少关键项：$missing", missing.isEmpty())
    }

    // ------------------------------------------------------------ workflow

    @Test
    fun workflowDeclaresManualTriggerAndLeastPrivilege() {
        val yml = read(workflowPath)
        assertContainsAll(
            "ui-smoke.yml",
            yml,
            listOf(
                "workflow_dispatch:",
                "runs-on: ubuntu-latest",
                "permissions:",
                "contents: read",
                "/dev/kvm",
            ),
        )
        assertFalse("冒烟工作流不应声明写权限或 push 触发", yml.contains("contents: write"))
    }

    @Test
    fun workflowRunsApi35EmulatorWithKvm() {
        val yml = read(workflowPath)
        assertContainsAll(
            "ui-smoke.yml",
            yml,
            listOf(
                "reactivecircus/android-emulator-runner@v2",
                "api-level: 35",
                "target: google_apis",
                "arch: x86_64",
                "disable-animations: true",
                "platforms;android-35",
            ),
        )
    }

    @Test
    fun workflowBuildsDebugApkAndCapturesScreensAndGfxinfo() {
        val yml = read(workflowPath)
        assertContainsAll(
            "ui-smoke.yml",
            yml,
            listOf(
                "gradle :app:assembleDebug",
                "app/build/outputs/apk/debug/app-debug.apk",
                "adb install -r",
                "cc.tanin.qingyu",
                "am start",
                "screencap",
                "dumpsys gfxinfo cc.tanin.qingyu framestats",
                "actions/upload-artifact@v4",
                "if: always()",
                "01-dashboard",
                "02-policy",
                "03-settings",
                "04-nodes",
                "05-rules",
            ),
        )
    }

    // ------------------------------------------------------------ docs

    @Test
    fun docsCoversRoborazziThreePanelRoute() {
        val doc = read(docsPath)
        assertContainsAll(
            "qa-automation.md",
            doc,
            listOf(
                "Roborazzi",
                "改前",
                "改后",
                "差异",
                "recordRoborazziDebug",
                "verifyRoborazziDebug",
                "compare",
                "artifact",
            ),
        )
    }

    @Test
    fun docsCoversPrSizeBudget() {
        val doc = read(docsPath)
        assertContainsAll(
            "qa-automation.md",
            doc,
            listOf(
                "300 行",
                "20KB",
                "filesTouched",
                "拆单",
            ),
        )
    }

    @Test
    fun docsCoversS20AntiDisconnectRules() {
        val doc = read(docsPath)
        assertContainsAll(
            "qa-automation.md",
            doc,
            listOf(
                "Tailscale",
                "Termux",
                "无线 ADB",
                "100.64.0.0/10",
                "route-exclude-address",
                "bypass-tun",
                "exclude-package",
                "60 秒",
                "看门狗",
                "<S20_TAILSCALE_IP>",
                "<TS_AUTHKEY>",
            ),
        )
    }

    // ------------------------------------------------------------ no secrets / no real IPs

    @Test
    fun filesContainNoHardcodedSecrets() {
        val patterns = listOf(
            Regex("ghp_[A-Za-z0-9]{20,}"),
            Regex("github_pat_[A-Za-z0-9_]{20,}"),
            Regex("sk-[A-Za-z0-9]{20,}"),
            Regex("tskey-[A-Za-z0-9_-]{10,}"),
            Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----"),
        )
        for (path in listOf(workflowPath, docsPath, testPath)) {
            val text = read(path)
            for (p in patterns) {
                val hit = p.find(text)
                assertFalse("$path 疑似含硬编码密钥：${hit?.value?.take(20)}", hit != null)
            }
        }
    }

    @Test
    fun filesContainNoRealIpAddresses() {
        // 只允许文档里的保留/内网网段与回环占位；任何其它 IPv4 都视为泄漏的真实地址
        val allowed = setOf(
            "100.64.0.0",
            "192.168.0.0",
            "10.0.0.0",
            "172.16.0.0",
            "127.0.0.1",
            "0.0.0.0",
        )
        val ipv4 = Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b")
        for (path in listOf(workflowPath, docsPath, testPath)) {
            val text = read(path)
            val bad = ipv4.findAll(text).map { it.value }.filter { it !in allowed }.toList()
            assertTrue("$path 出现未允许的 IPv4 地址：$bad", bad.isEmpty())
        }
    }
}

package cc.tanin.qingyu

import cc.tanin.qingyu.core.net.GithubAsset
import cc.tanin.qingyu.core.net.GithubRelease
import cc.tanin.qingyu.core.net.UpdateManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Beta 预览版内置更新通道（v0.4.0-preview.uiN）单测：
 * ui 序号解析 / 严格大于比较 / 只挑非 draft 的 Pre-release 且带 APK / 优先 coexist 或 beta 资产。
 */
class UpdateManagerBetaChannelTest {

    private fun apk(name: String) = GithubAsset(
        name = name,
        browser_download_url = "https://github.com/Tanin4527/QINGYU/releases/download/v0.4.0-preview.ui3/$name",
        size = 1024L,
    )

    private fun release(
        tag: String,
        prerelease: Boolean = true,
        draft: Boolean = false,
        assets: List<GithubAsset> = listOf(apk("qingyu-beta-ui3-coexist.apk")),
    ) = GithubRelease(
        tag_name = tag,
        name = "轻羽 Beta $tag",
        prerelease = prerelease,
        draft = draft,
        assets = assets,
    )

    @Test fun parseBetaPreviewUiNumberFromPreviewTags() {
        assertEquals(1, UpdateManager.parseBetaPreviewUi("v0.4.0-preview.ui1"))
        assertEquals(3, UpdateManager.parseBetaPreviewUi("v0.4.0-preview.ui3"))
        assertEquals(10, UpdateManager.parseBetaPreviewUi("v0.4.0-preview.ui10"))
        assertEquals(42, UpdateManager.parseBetaPreviewUi("  v0.4.0-preview.ui42  "))
        assertNull(UpdateManager.parseBetaPreviewUi("v0.4.0-preview.ui"))
        assertNull(UpdateManager.parseBetaPreviewUi("v0.4.0-preview.ui3x"))
        assertNull(UpdateManager.parseBetaPreviewUi("v0.4.0-preview.ui-1"))
        assertNull(UpdateManager.parseBetaPreviewUi("v0.4.0-beta4"))
        assertNull(UpdateManager.parseBetaPreviewUi("v0.3.38"))
        assertNull(UpdateManager.parseBetaPreviewUi(""))
    }

    @Test fun betaPreviewComparisonRequiresStrictlyNewerUiNumber() {
        assertTrue(UpdateManager.isNewerBetaPreview("v0.4.0-preview.ui4", "v0.4.0-preview.ui3"))
        assertTrue(UpdateManager.isNewerBetaPreview("v0.4.0-preview.ui10", "v0.4.0-preview.ui3"))
        assertFalse(UpdateManager.isNewerBetaPreview("v0.4.0-preview.ui3", "v0.4.0-preview.ui3"))
        assertFalse(UpdateManager.isNewerBetaPreview("v0.4.0-preview.ui2", "v0.4.0-preview.ui3"))
        assertFalse(UpdateManager.isNewerBetaPreview("v0.4.0-preview.ui1", "v0.4.0-preview.ui3"))
        assertFalse(UpdateManager.isNewerBetaPreview("v0.3.38", "v0.4.0-preview.ui3"))
        assertFalse(UpdateManager.isNewerBetaPreview("v0.4.0", "v0.4.0-preview.ui3"))
        assertFalse(UpdateManager.isNewerBetaPreview("v0.4.0-preview.ui4", "not-a-preview-tag"))
    }

    @Test fun latestBetaPreviewIgnoresDraftStableAndNonApkReleases() {
        val releases = listOf(
            release("v0.4.0-preview.ui5", draft = true),
            release("v0.3.38", prerelease = false),
            release("v0.4.0-preview.ui6", assets = emptyList()),
            release("v0.4.0-beta4", assets = listOf(apk("qingyu-release-0.4.0-beta4.apk"))),
            release("v0.4.0-preview.ui2"),
            release("v0.4.0-preview.ui3"),
            release("v0.4.0-preview.ui1"),
        )
        val latest = UpdateManager.pickLatestBetaPreview(releases)
        assertNotNull(latest)
        assertEquals("v0.4.0-preview.ui3", latest?.tag_name)
    }

    @Test fun latestBetaPreviewUsesNumericUiOrder() {
        val releases = listOf(
            release("v0.4.0-preview.ui9"),
            release("v0.4.0-preview.ui10"),
            release("v0.4.0-preview.ui2"),
        )
        assertEquals("v0.4.0-preview.ui10", UpdateManager.pickLatestBetaPreview(releases)?.tag_name)
    }

    @Test fun latestBetaPreviewReturnsNullWhenNoUsablePreviewExists() {
        val releases = listOf(
            release("v0.4.0", prerelease = false),
            release("v0.4.0-preview.ui3", draft = true),
            release(
                "v0.4.0-preview.ui4",
                assets = listOf(
                    GithubAsset(name = "notes.txt", browser_download_url = "https://example.com/notes.txt"),
                ),
            ),
        )
        assertNull(UpdateManager.pickLatestBetaPreview(releases))
        assertNull(UpdateManager.pickLatestBetaPreview(emptyList()))
    }

    @Test fun betaApkAssetPrefersCoexistThenBetaOverOtherApks() {
        val picked = UpdateManager.pickBetaApkAsset(
            listOf(
                apk("qingyu-debug.apk"),
                apk("qingyu-release-0.4.0.apk"),
                apk("qingyu-beta-ui3.apk"),
                apk("qingyu-beta-ui3-coexist.apk"),
            )
        )
        assertEquals("qingyu-beta-ui3-coexist.apk", picked?.name)

        val betaOnly = UpdateManager.pickBetaApkAsset(
            listOf(apk("qingyu-debug.apk"), apk("qingyu-beta-ui3.apk"))
        )
        assertEquals("qingyu-beta-ui3.apk", betaOnly?.name)

        val fallback = UpdateManager.pickBetaApkAsset(
            listOf(apk("qingyu-debug.apk"), apk("qingyu-release-0.4.0.apk"))
        )
        assertEquals("qingyu-release-0.4.0.apk", fallback?.name)
        assertNull(UpdateManager.pickBetaApkAsset(emptyList()))
    }

    @Test fun betaPreviewReleaseRequiresPrereleasePreviewTagAndApk() {
        assertTrue(UpdateManager.isBetaPreviewRelease(release("v0.4.0-preview.ui3")))
        assertFalse(UpdateManager.isBetaPreviewRelease(release("v0.4.0-preview.ui3", draft = true)))
        assertFalse(UpdateManager.isBetaPreviewRelease(release("v0.4.0-preview.ui3", prerelease = false)))
        assertFalse(UpdateManager.isBetaPreviewRelease(release("v0.3.38")))
        assertFalse(UpdateManager.isBetaPreviewRelease(release("v0.4.0-preview.ui3", assets = emptyList())))
    }

    @Test fun buildConfigWiresBetaChannelToUi3() {
        assertTrue(UpdateManager.isBetaChannel())
        assertEquals("v0.4.0-preview.ui3", UpdateManager.currentBetaPreviewTag())
        // ui3 自身不算更新（点了检查应显示「已是最新预览版」）；远端 ui4 才提示更新
        assertFalse(UpdateManager.isNewerBetaPreview("v0.4.0-preview.ui3", UpdateManager.currentBetaPreviewTag()))
        assertTrue(UpdateManager.isNewerBetaPreview("v0.4.0-preview.ui4", UpdateManager.currentBetaPreviewTag()))
    }
}

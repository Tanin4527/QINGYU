package cc.tanin.qingyu

import cc.tanin.qingyu.core.net.UpdateManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateVersionOrderTest {
    @Test fun prereleasesUpgradeToLaterBuildsAndStableRelease() {
        val ordered = listOf(
            "v0.3.38",
            "v0.4.0-alpha1",
            "v0.4.0-beta1",
            "v0.4.0-beta2",
            "v0.4.0-beta10",
            "v0.4.0-rc1",
            "v0.4.0",
            "v0.4.1-beta1",
            "v0.4.1",
        )
        for (i in ordered.indices) {
            for (j in ordered.indices) {
                val result = UpdateManager.isNewerVersion(ordered[i], ordered[j])
                if (i > j) {
                    assertTrue("${ordered[i]} should be newer than ${ordered[j]}", result)
                } else {
                    assertFalse("${ordered[i]} should not be newer than ${ordered[j]}", result)
                }
            }
        }
    }

    @Test fun equivalentVersionsAndBuildMetadataDoNotTriggerUpdates() {
        assertFalse(UpdateManager.isNewerVersion("v0.4", "0.4.0"))
        assertFalse(UpdateManager.isNewerVersion("v0.4.0+build2", "0.4.0+build1"))
        assertFalse(UpdateManager.isNewerVersion("v0.4.0-beta.1", "0.4.0-beta1"))
        assertTrue(UpdateManager.isNewerVersion("v0.4.0", "0.4.0-beta.1+build1"))
        assertFalse(UpdateManager.isNewerVersion("", "0.4.0-beta1"))
    }
}

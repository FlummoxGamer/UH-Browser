package app.harvester.companion.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateLaunchPromptPolicyTest {

    @Test
    fun shouldShowSheet_respectsAutoCheckSkippedAndDuplicateGuards() {
        assertTrue(
            UpdateLaunchPromptPolicy.shouldShowSheet(
                manifestVersionCode = 290,
                installedVersionCode = 289,
                autoCheckEnabled = true,
                isVersionSkipped = false,
                promptedVersionCode = 0,
                isReadyForVersion = false,
                userInitiated = false,
            ),
        )

        // Respects auto-check OFF unless already downloaded & ready to install
        assertFalse(
            UpdateLaunchPromptPolicy.shouldShowSheet(
                manifestVersionCode = 290,
                installedVersionCode = 289,
                autoCheckEnabled = false,
                isVersionSkipped = false,
                promptedVersionCode = 0,
                isReadyForVersion = false,
                userInitiated = false,
            ),
        )
        assertTrue(
            UpdateLaunchPromptPolicy.shouldShowSheet(
                manifestVersionCode = 290,
                installedVersionCode = 289,
                autoCheckEnabled = false,
                isVersionSkipped = true,
                promptedVersionCode = 0,
                isReadyForVersion = true,
                userInitiated = false,
            ),
        )

        // Skips older/equal, skipped versions, user-initiated manual checks, and already-prompted launches
        assertFalse(
            UpdateLaunchPromptPolicy.shouldShowSheet(
                manifestVersionCode = 289,
                installedVersionCode = 289,
                autoCheckEnabled = true,
                isVersionSkipped = false,
                promptedVersionCode = 0,
                isReadyForVersion = true,
                userInitiated = false,
            ),
        )
        assertFalse(
            UpdateLaunchPromptPolicy.shouldShowSheet(
                manifestVersionCode = 290,
                installedVersionCode = 289,
                autoCheckEnabled = true,
                isVersionSkipped = true,
                promptedVersionCode = 0,
                isReadyForVersion = false,
                userInitiated = false,
            ),
        )
        assertFalse(
            UpdateLaunchPromptPolicy.shouldShowSheet(
                manifestVersionCode = 290,
                installedVersionCode = 289,
                autoCheckEnabled = true,
                isVersionSkipped = false,
                promptedVersionCode = 290,
                isReadyForVersion = false,
                userInitiated = false,
            ),
        )
        assertFalse(
            UpdateLaunchPromptPolicy.shouldShowSheet(
                manifestVersionCode = 290,
                installedVersionCode = 289,
                autoCheckEnabled = true,
                isVersionSkipped = false,
                promptedVersionCode = 0,
                isReadyForVersion = false,
                userInitiated = true,
            ),
        )
        assertFalse(
            UpdateLaunchPromptPolicy.shouldShowSheet(
                manifestVersionCode = 290,
                installedVersionCode = 289,
                autoCheckEnabled = true,
                isVersionSkipped = false,
                promptedVersionCode = 0,
                isReadyForVersion = false,
                userInitiated = false,
                isAlreadyShowingSameVersion = true,
            ),
        )
    }

    @Test
    fun manifestCandidateUrls_includesDirectJsDelivrAndProxyMirrors() {
        UpdateMirrorResolver.clearDeadMirrors()
        val devUrls = UpdateMirrorResolver.manifestCandidateUrls(UpdateChannel.DEV)
        assertTrue(devUrls.any { it.startsWith("https://raw.githubusercontent.com/") && it.endsWith("version-dev.json") })
        assertTrue(devUrls.any { it.startsWith("https://cdn.jsdelivr.net/gh/") && it.endsWith("version-dev.json") })
        assertTrue(devUrls.any { it.startsWith("https://gh-proxy.com/") })
        assertTrue(devUrls.any { it.startsWith("https://mirror.ghproxy.com/") })
    }
}

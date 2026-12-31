package app.harvester.companion.update

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPOutputStream

class UpdateAndDeltaEngineTest {

    private val shaA = "a".repeat(64)
    private val shaB = "b".repeat(64)
    private val shaC = "c".repeat(64)
    private val patchSha = "d".repeat(64)

    @Test
    fun parseManifestJson_readsMultiBaseDeltaPatchesAndLegacyFallback() {
        val json = """
            {
              "versionCode": 273,
              "versionName": "3.1.2-dev",
              "apkUrlArm64": "https://example.com/arm64.apk",
              "apkSizeBytes": 120000000,
              "sha256": "$shaA",
              "deltaPatchesArm64": [
                {
                  "fromVersionCode": 272,
                  "fromSha256": "$shaA",
                  "patchUrl": "https://example.com/from-272.uhp1",
                  "patchSizeBytes": 4000000,
                  "patchSha256": "$patchSha"
                },
                {
                  "fromVersionCode": 271,
                  "fromSha256": "$shaB",
                  "patchUrl": "https://example.com/from-271.uhp1",
                  "patchSizeBytes": 6000000,
                  "patchSha256": "$patchSha"
                },
                {
                  "fromVersionCode": 270,
                  "fromSha256": "$shaC",
                  "patchUrl": "https://example.com/from-270.uhp1",
                  "patchSizeBytes": 7500000,
                  "patchSha256": "$patchSha"
                }
              ]
            }
        """.trimIndent()

        val manifest = UpdateManifestClient.parseManifestJson(json, UpdateChannel.DEV, preferArm32Override = false)
        assertNotNull(manifest)
        assertEquals(3, manifest!!.allDeltaCandidates().size)

        // User skipped build 272 and is on build 271 -> still matches!
        val eval271 = UpdateDeltaMatcher.evaluate(
            manifestVersionCode = 273,
            manifestChannel = UpdateChannel.DEV,
            defaultChannel = UpdateChannel.DEV,
            installedVersionCode = 271,
            candidates = manifest.allDeltaCandidates(),
            baseShaVerifier = { it == shaB },
        )
        assertTrue(eval271.eligible)
        assertEquals(271, eval271.matchedPatch?.fromVersionCode)
        assertEquals("https://example.com/from-271.uhp1", eval271.matchedPatch?.patchUrl)

        // User on older build 265 -> explains 3-build window clearly
        val eval265 = UpdateDeltaMatcher.evaluate(
            manifestVersionCode = 273,
            manifestChannel = UpdateChannel.DEV,
            defaultChannel = UpdateChannel.DEV,
            installedVersionCode = 265,
            candidates = manifest.allDeltaCandidates(),
            baseShaVerifier = { true },
        )
        assertFalse(eval265.eligible)
        assertTrue(eval265.reason.contains("b265"))
        assertTrue(eval265.reason.contains("b272"))

        // User on build 272 with modified/unofficial APK -> explains SHA mismatch clearly
        val evalMismatch = UpdateDeltaMatcher.evaluate(
            manifestVersionCode = 273,
            manifestChannel = UpdateChannel.DEV,
            defaultChannel = UpdateChannel.DEV,
            installedVersionCode = 272,
            candidates = manifest.allDeltaCandidates(),
            baseShaVerifier = { false },
        )
        assertFalse(evalMismatch.eligible)
        assertTrue(evalMismatch.reason.contains("differs"))
    }

    @Test
    fun deltaPatcher_reconstructsTargetBytesExactlyFromUhp1Patch() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "uh_delta_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val oldApk = File(tempDir, "old.apk")
            val patchFile = File(tempDir, "delta.uhp1")
            val outApk = File(tempDir, "new.apk")

            val oldBytes = "HEADER_BYTES_0123456789_OLD_PAYLOAD_END".toByteArray(Charsets.UTF_8)
            oldApk.writeBytes(oldBytes)

            val insertedLiteral = "_NEW_PATCHED_CONTENT_".toByteArray(Charsets.UTF_8)
            val expectedNew = oldBytes.copyOfRange(0, 12) + insertedLiteral + oldBytes.copyOfRange(oldBytes.size - 4, oldBytes.size)

            val compressedLit = ByteArrayOutputStream().use { bos ->
                GZIPOutputStream(bos).use { it.write(insertedLiteral) }
                bos.toByteArray()
            }

            DataOutputStream(FileOutputStream(patchFile)).use { dos ->
                dos.writeBytes("UHP1")
                dos.writeLong(expectedNew.size.toLong())
                dos.writeLong(3L) // 3 ops: COPY, GZIP_LITERAL, COPY
                // Op 1: copy first 12 bytes
                dos.writeByte(1)
                dos.writeLong(0L)
                dos.writeLong(12L)
                // Op 2: literal
                dos.writeByte(2)
                dos.writeInt(compressedLit.size)
                dos.writeLong(insertedLiteral.size.toLong())
                dos.write(compressedLit)
                // Op 3: copy last 4 bytes
                dos.writeByte(1)
                dos.writeLong((oldBytes.size - 4).toLong())
                dos.writeLong(4L)
            }

            val result = UpdateDeltaPatcher.applyPatch(oldApk, patchFile, outApk) {}
            assertTrue(result.isSuccess)
            assertArrayEquals(expectedNew, outApk.readBytes())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun mirrorResolver_dropsDeadGhfastAndSkipsDnsFailedProxy() {
        val rawGitHubApk = "https://github.com/FlummoxGamer/UH-Browser/releases/download/v3.1.17/uh-browser.apk"
        val legacyGhfastUrl = "https://ghfast.top/$rawGitHubApk"

        val candidatesFromLegacy = UpdateMirrorResolver.apkCandidateUrls(legacyGhfastUrl)
        assertTrue(candidatesFromLegacy.none { it.contains("ghfast.top", ignoreCase = true) })
        assertTrue(candidatesFromLegacy.contains(rawGitHubApk))
        assertTrue(candidatesFromLegacy.any { it.startsWith("https://gh-proxy.com/") })

        val manifestUrls = UpdateMirrorResolver.manifestCandidateUrls(UpdateChannel.DEV)
        assertTrue(manifestUrls.none { it.contains("ghfast.top", ignoreCase = true) })
        assertTrue(manifestUrls.first().startsWith("https://raw.githubusercontent.com/"))

        try {
            val dnsMarked = UpdateMirrorResolver.reportMirrorFailure(
                "https://mirror.ghproxy.com/$rawGitHubApk",
                java.net.UnknownHostException("Unable to resolve host"),
            )
            assertTrue(dnsMarked)
            assertTrue(UpdateMirrorResolver.isMirrorSkipped("https://mirror.ghproxy.com/$rawGitHubApk"))
        } finally {
            UpdateMirrorResolver.clearDeadMirrors()
        }
    }
}

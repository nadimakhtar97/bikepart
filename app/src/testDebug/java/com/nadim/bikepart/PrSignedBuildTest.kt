package com.nadim.bikepart

import com.nadim.bikepart.prbuilds.PrBuildInfo
import com.nadim.bikepart.prbuilds.PrSignedBuild
import com.nadim.bikepart.updates.InstalledApp
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PrSignedBuildTest {
    private val head = "a".repeat(40)
    private val base = "b".repeat(40)
    private val merge = "c".repeat(40)
    private val signer = "d".repeat(64)
    private val hash = "e".repeat(64)
    private val info = PrBuildInfo(252, head, true, base, 42, 1, "completed", "success")
    private val installed = InstalledApp("com.nadim.bikepart.debug", 100, "1.0", 37, setOf(signer))

    private fun manifest(code: Long = 101, certificate: String = signer, commit: String = head,
                         channel: String = "pr-test-signed") = """
        {"formatVersion":1,"channel":"$channel","packageId":"com.nadim.bikepart.debug","pullRequest":252,
        "headSha":"$commit","baseSha":"$base","testedMergeSha":"$merge","runId":42,"runAttempt":1,
        "apkFileName":"app-debug.apk","versionCode":$code,"versionName":"1.0-pr-252-cccccccccccc","minSdk":33,
        "sizeBytes":12345,"sha256":"$hash","signerSha256":"$certificate"}
    """.trimIndent()

    @Test fun acceptsOnlyMatchingNewerDedicatedBuild() {
        assertNotNull(PrSignedBuild.candidate(info, installed, manifest()))
        assertNull(PrSignedBuild.candidate(info, installed, manifest(code = 100)))
        assertNull(PrSignedBuild.candidate(info, installed, manifest(certificate = hash)))
        assertNull(PrSignedBuild.candidate(info, installed, manifest(commit = base)))
        assertNull(PrSignedBuild.candidate(info, installed, manifest(channel = "pr-test-manual")))
        assertNull(PrSignedBuild.candidate(info.copy(conclusion = "failure"), installed, manifest()))
        assertNull(PrSignedBuild.candidate(info, installed.copy(packageId = "com.nadim.bikepart"), manifest()))
    }
}

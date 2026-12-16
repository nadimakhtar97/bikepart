package com.nadim.bikepart.sync

import org.junit.Assert.assertEquals
import kotlinx.coroutines.runBlocking
import org.junit.Test
import timber.log.Timber

class SetupTraceTest {
    @Test fun deniedHeadHasOneSearchableWarning() = runBlocking {
        val lines = mutableListOf<String>()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                assertEquals(null, tag)
                lines += "$priority: $message"
                assertEquals(null, t)
            }
        }
        Timber.plant(tree)
        try {
            val session = PhoneSetupSession()
            val marker = VerifiedShop("private-dataset", "private-epoch")
            session.start(PhoneSetup.NeedsSetup, marker, false) {
                SetupStage.PublicHeads.logFailure(SetupReadReason.Denied)
            }
            session.start(PhoneSetup.NeedsSetup, marker, false) { error("duplicate") }
            session.start(PhoneSetup.NeedsSetup, marker, true) {}
        } finally {
            Timber.uproot(tree)
        }
        assertEquals(listOf(
            "3: at=PhoneSetupSession.start step=download outcome=started",
            "5: at=PhoneSetupDownloader.readHeads step=public_heads outcome=failed reason=read_denied",
            "3: at=PhoneSetupSession.start step=download outcome=retry",
        ), lines)
    }
}

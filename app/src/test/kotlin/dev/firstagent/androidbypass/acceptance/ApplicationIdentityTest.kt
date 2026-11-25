package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class ApplicationIdentityTest {
    @Test
    fun applicationIdMatchesApprovedIdentity() {
        assertEquals("io.github.firstagentdev.byezapret", BuildConfig.APPLICATION_ID)
    }
}

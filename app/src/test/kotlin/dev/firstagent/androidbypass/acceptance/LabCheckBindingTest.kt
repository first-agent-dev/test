package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.LabCheckBinding
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I07-16.3 (INV11.24, adversarial CZ-01): the `:lab` bind/unbind pairing of the engine service.
 * A failed bind registers nothing, so no unbind may follow it — an unregistered unbind throws
 * and takes the `:engine` process down. A successful bind ends with exactly one unbind.
 */
class LabCheckBindingTest {

    @Test
    fun failedBindNeverReachesUnbind() {
        val binding = LabCheckBinding()
        assertTrue("first claim starts the check", binding.claim())
        assertFalse("a second claim while checking is refused", binding.claim())
        binding.bound(false)
        assertFalse("failed bind: nothing registered, no unbind", binding.end())
        assertFalse("already ended", binding.end())

        assertTrue(binding.claim())
        binding.bound(true)
        assertTrue("successful bind: exactly one unbind", binding.end())
        assertFalse("no second unbind", binding.end())
    }
}

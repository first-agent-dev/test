package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.HevVpnConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HevVpnConfigTest {
    @Test
    fun usesFixedVpnAddressesAndExistingLocalByeDpiSocksEndpoint() {
        val yaml = HevVpnConfig.yaml()

        assertTrue(yaml.contains("address: ${HevVpnConfig.IPV4_ADDRESS}"))
        assertTrue(yaml.contains("address: ${HevVpnConfig.IPV6_ADDRESS}"))
        assertTrue(yaml.contains("address: ${HevVpnConfig.SOCKS_HOST}"))
        assertTrue(yaml.contains("port: ${HevVpnConfig.SOCKS_PORT}"))
        assertTrue(yaml.contains("address: ${HevVpnConfig.IPV4_DNS}"))
        assertTrue(yaml.contains("network: ${HevVpnConfig.IPV4_DNS_NETWORK}"))
    }

    @Test
    fun doesNotAcceptOrReferenceUserControlledCommandsOrFilesystemPaths() {
        val yaml = HevVpnConfig.yaml()

        assertFalse(yaml.contains("post-up-script"))
        assertFalse(yaml.contains("pre-down-script"))
        assertFalse(yaml.contains("pid-file"))
        assertFalse(yaml.contains("log-file"))
        assertFalse(yaml.contains("${'$'}HOME"))
        assertFalse(yaml.contains("${'$'}("))
    }
}

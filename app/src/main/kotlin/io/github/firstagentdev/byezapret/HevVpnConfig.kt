package io.github.firstagentdev.byezapret

/** Fixed, app-owned HEV configuration; no imported text or filesystem paths enter native code. */
internal object HevVpnConfig {
    const val IPV4_ADDRESS = "10.203.0.1"
    const val IPV4_DNS = "10.203.0.2"
    const val IPV4_DNS_NETWORK = "198.18.0.0"
    const val IPV4_DNS_NETMASK = "255.254.0.0"
    const val IPV6_ADDRESS = "fd66:6279:657a::1"
    const val MTU = 1500
    const val SOCKS_HOST = "127.0.0.1"
    const val SOCKS_PORT = 1080

    fun yaml(): String = """
        tunnel:
          mtu: $MTU
          ipv4:
            address: $IPV4_ADDRESS
          ipv6:
            address: $IPV6_ADDRESS
        socks5:
          address: $SOCKS_HOST
          port: $SOCKS_PORT
          udp: udp
        mapdns:
          address: $IPV4_DNS
          port: 53
          network: $IPV4_DNS_NETWORK
          netmask: $IPV4_DNS_NETMASK
          cache-size: 4096
        misc:
          log-level: error
    """.trimIndent()
}

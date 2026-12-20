package com.killswitch.sheer

/**
 * The engine settings that Tor mode switches on, as plain data (no Android types), so tools/TorRouteTest.kt can check them on a normal JVM.
 * [value] is a Boolean, an Int or a String, which is what the engine's preference calls accept.
 *
 * Fail closed: until Tor says it is connected, the proxy points at a port nobody listens on, so a page cannot load directly.
 * The engine is told never to fall back to a direct connection, and the name lookups go through the proxy too.
 */
object TorRoute {
    class Pref(val name: String, val value: Any)

    /** Nobody listens here. With this proxy set, every connection fails instead of leaking out directly. */
    const val DEAD_PORT = 1

    private fun lockdown(): List<Pref> = listOf(
        // Only SOCKS5, and the proxy looks the names up, so the network never sees which sites are asked for.
        Pref("network.proxy.type", 1),
        Pref("network.proxy.socks_version", 5),
        Pref("network.proxy.socks_remote_dns", true),
        Pref("network.proxy.socks5_remote_dns", true),
        Pref("network.proxy.failover_direct", false),
        // Nothing that opens a direct connection by itself.
        Pref("network.trr.mode", 5),
        Pref("network.http.http3.enable", false),
        Pref("network.dns.disablePrefetch", true),
        Pref("network.prefetch-next", false),
        Pref("network.predictor.enabled", false),
        Pref("network.http.speculative-parallel-limit", 0),
        Pref("network.captive-portal-service.enabled", false),
        Pref("network.connectivity-service.enabled", false),
        Pref("media.peerconnection.enabled", false),
        // Less for a page to tell sites about this phone.
        Pref("privacy.resistFingerprinting", true),
        Pref("network.http.referer.XOriginPolicy", 2),
        Pref("geo.enabled", false),
        Pref("dom.webnotifications.enabled", false),
    )

    private fun proxy(port: Int): List<Pref> = listOf(Pref("network.proxy.socks", "127.0.0.1"), Pref("network.proxy.socks_port", port))

    /** Tor is connected and listens on [port]. */
    fun connected(port: Int): List<Pref>? = if (port in 1..65535 && port != DEAD_PORT) proxy(port) + lockdown() else null

    /** Tor mode is on but Tor is not (yet) connected: the same lockdown, with a proxy that cannot connect. */
    fun closed(): List<Pref> = proxy(DEAD_PORT) + lockdown()

    /** Every preference name this object can set, to clear them when Tor mode goes off. */
    fun names(): List<String> = (proxy(DEAD_PORT) + lockdown()).map { it.name }
}

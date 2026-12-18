package com.devxrohan.nuvora

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

internal enum class DnsEndpoint(val label: String, val address: String) {
    Cloudflare("Cloudflare", "https://cloudflare-dns.com/dns-query"),
    Google("Google", "https://dns.google/dns-query"),
    AdGuard("AdGuard", "https://dns.adguard.com/dns-query"),
    DnsWatch("DNS.WATCH", "https://resolver2.dns.watch/dns-query"),
    Quad9("Quad9", "https://dns.quad9.net/dns-query"),
    DnsSb("DNS.SB", "https://doh.dns.sb/dns-query"),
    CanadianShield("Canadian Shield", "https://private.canadianshield.cira.ca/dns-query"),
    Custom("Custom", ""),
}

internal data class AppDnsSettings(
    val enabled: Boolean = false,
    val provider: DnsEndpoint = DnsEndpoint.Cloudflare,
    val customUrl: String = "",
) {
    fun endpoint(): HttpUrl? = if (!enabled) null
        else validDnsEndpoint(if (provider == DnsEndpoint.Custom) customUrl else provider.address)
}

internal fun validDnsEndpoint(text: String): HttpUrl? = text.trim().toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
}

internal class FallbackDns(
    private val encrypted: Dns,
    private val system: Dns = Dns.SYSTEM,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) : Dns {
    private val failures = LinkedHashMap<String, Long>(16, .75f, true)
    private var consecutive = 0
    private var blockedUntil = Long.MIN_VALUE

    override fun lookup(hostname: String): List<InetAddress> {
        // Single-label and mDNS names belong to the user's local resolver.
        if ('.' !in hostname || hostname.endsWith(".local", true) || hostname.endsWith(".localhost", true)) {
            return system.lookup(hostname)
        }
        val now = clock()
        val bypass = synchronized(this) { now < blockedUntil || now < (failures[hostname] ?: Long.MIN_VALUE) }
        if (!bypass) {
            try {
                val results = encrypted.lookup(hostname)
                if (results.isNotEmpty()) {
                    synchronized(this) {
                        failures.remove(hostname)
                        consecutive = 0
                        blockedUntil = Long.MIN_VALUE
                    }
                    return results
                }
            } catch (_: UnknownHostException) { }
            synchronized(this) {
                val failedAt = clock()
                failures[hostname] = failedAt + 60_000
                if (failures.size > 128) failures.remove(failures.keys.first())
                if (++consecutive >= 3) {
                    blockedUntil = failedAt + 30_000
                    consecutive = 0
                }
            }
        }
        return system.lookup(hostname)
    }
}

internal object NetworkResolver : Dns {
    private val bootstrapClient by lazy {
        OkHttpClient.Builder().callTimeout(2, TimeUnit.SECONDS).followRedirects(false)
            .retryOnConnectionFailure(false).build()
    }
    @Volatile private var delegate: Dns = Dns.SYSTEM

    fun configure(settings: AppDnsSettings) {
        val endpoint = settings.endpoint()
        delegate = if (endpoint == null) Dns.SYSTEM else FallbackDns(
            DnsOverHttps.Builder().client(bootstrapClient).url(endpoint).includeIPv6(true).build(),
        )
    }

    override fun lookup(hostname: String): List<InetAddress> = delegate.lookup(hostname)

    fun builder(): OkHttpClient.Builder = OkHttpClient.Builder().dns(this)
}

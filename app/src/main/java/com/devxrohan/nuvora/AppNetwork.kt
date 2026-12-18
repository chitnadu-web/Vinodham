package com.devxrohan.nuvora

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

internal object AppNetwork : okhttp3.Dns by NetworkResolver {
    fun configure(settings: AppDnsSettings) = NetworkResolver.configure(settings)
    fun builder(): OkHttpClient.Builder = NetworkResolver.builder()

    @Volatile private var repositoryCache: okhttp3.Cache? = null

    @Synchronized
    fun repositoryClient(context: android.content.Context, timeout: Long): OkHttpClient {
        val cache = repositoryCache ?: okhttp3.Cache(java.io.File(context.cacheDir, "repository-metadata"),
            16L * 1024 * 1024).also { repositoryCache = it }
        return builder().cache(cache).callTimeout(timeout, TimeUnit.SECONDS).build()
    }
}

internal class AutomaticRepositoryBackoff {
    private val failures = android.util.LruCache<String, Long>(96)

    fun ready(address: String): Boolean =
        (failures.get(address) ?: 0L) <= android.os.SystemClock.elapsedRealtime()

    fun result(address: String, success: Boolean) {
        if (success) failures.remove(address)
        else failures.put(address, android.os.SystemClock.elapsedRealtime() + 120_000L)
    }
}

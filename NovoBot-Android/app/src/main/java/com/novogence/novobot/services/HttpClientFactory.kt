package com.novogence.novobot.services

import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

object HttpClientFactory {
    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun create(
        timeoutSeconds: Double = 120.0,
        allowSelfSignedTLS: Boolean = false,
        connectTimeoutSeconds: Double? = null
    ): OkHttpClient {
        val readSec = timeoutSeconds.toLong().coerceAtLeast(10L)
        val connectSec = connectTimeoutSeconds?.toLong()?.coerceAtLeast(2L) ?: minOf(readSec, 30L)
        val builder = baseClient.newBuilder()
            .connectTimeout(connectSec, TimeUnit.SECONDS)
            .readTimeout(readSec, TimeUnit.SECONDS)
            .writeTimeout(maxOf(30L, readSec / 2), TimeUnit.SECONDS)

        if (allowSelfSignedTLS) {
            applyTrustAllTLS(builder)
        }
        return builder.build()
    }

    @Suppress("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun applyTrustAllTLS(builder: OkHttpClient.Builder) {
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
        builder.sslSocketFactory(sslContext.socketFactory, trustManager)
        builder.hostnameVerifier { _, _ -> true }
    }
}

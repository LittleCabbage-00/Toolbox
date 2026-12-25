package com.example.cryptoapp.Browser

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import java.io.IOException

/** Captured WebView credentials are valid only for the explicitly authorized request URL. */
internal object CredentialScope {
    fun sameOrigin(a: HttpUrl, b: HttpUrl): Boolean =
        a.scheme == b.scheme && a.host == b.host && a.port == b.port

    fun referer(value: String, destination: HttpUrl): String? {
        val source = value.toHttpUrlOrNull() ?: return null
        if (source.isHttps && !destination.isHttps) return null
        val clean = source.newBuilder().username("").password("").fragment(null)
        if (!sameOrigin(source, destination)) clean.encodedPath("/").query(null)
        return clean.build().toString()
    }

    fun origin(value: String): String? {
        if (value == "null") return value
        val parsed = value.toHttpUrlOrNull() ?: return null
        return parsed.newBuilder().username("").password("").encodedPath("/").query(null)
            .fragment(null).build().toString().removeSuffix("/")
    }

    fun scope(builder: Request.Builder, url: HttpUrl): Request.Builder =
        builder.tag(HttpUrl::class.java, url)

    val interceptor = Interceptor { chain ->
        val request = chain.request()
        val authorized = request.tag(HttpUrl::class.java)
        if (authorized?.isHttps == true && !request.url.isHttps) throw IOException("Unsafe redirect")
        val outgoing = if (authorized != request.url) {
            request.newBuilder().removeHeader("Cookie").removeHeader("Authorization")
                .removeHeader("Proxy-Authorization").removeHeader("Referer").removeHeader("Origin").build()
        } else request
        chain.proceed(outgoing)
    }
}

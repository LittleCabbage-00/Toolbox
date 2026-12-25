package com.example.cryptoapp.Browser

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class CredentialScopeTest {
    @Test fun crossOriginRefererDropsPathAndQuery() {
        assertEquals("https://page.example/", CredentialScope.referer(
            "https://user:password@page.example/watch?token=secret#fragment",
            "https://cdn.example/video".toHttpUrl()))
    }

    @Test fun secureRefererNeverDowngrades() {
        assertNull(CredentialScope.referer("https://page.example/watch",
            "http://page.example/video".toHttpUrl()))
    }

    @Test fun sameOriginRefererDropsUserinfoAndFragment() {
        assertEquals("https://page.example/watch?mode=video", CredentialScope.referer(
            "https://user:password@page.example/watch?mode=video#fragment",
            "https://page.example/video".toHttpUrl()))
    }
}

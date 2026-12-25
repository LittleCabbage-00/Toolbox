package com.example.cryptoapp.Utils

import java.security.MessageDigest

object MessageDigestUtils {
    /**
     * MD5 hash of a string.
     */
    fun md5(str: String): ByteArray? {
        val digest = MessageDigest.getInstance("MD5")
        return digest.digest(str.toByteArray())
    }
}
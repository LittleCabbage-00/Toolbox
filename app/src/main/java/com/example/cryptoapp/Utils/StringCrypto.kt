package com.example.cryptoapp.Utils

import android.os.Build
import androidx.annotation.RequiresApi
import java.util.*
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class StringCrypto(_password: String, _useMD5:Boolean=true, _useUrlSafe:Boolean=true) {
    private val useUrlSafe = _useUrlSafe
    // Use MD5 based on the parameter.
    private val passByteArray = if (_useMD5) MessageDigestUtils.md5(_password) else _password.toByteArray()
    // Initialize encryption/decryption mode.
    private val keySpec: SecretKeySpec = SecretKeySpec(passByteArray,"AES")

    // Encrypt.
    @RequiresApi(Build.VERSION_CODES.O)
    fun encrypt(input:String): String{
        // Create cipher object.
        val cipher = Cipher.getInstance("AES")
        cipher.init(Cipher.ENCRYPT_MODE,keySpec)
        // Encrypt.
        val encrypt = cipher.doFinal(input.toByteArray())
        val encoder = if (useUrlSafe) Base64.getUrlEncoder() else Base64.getEncoder()
        return encoder.encodeToString(encrypt)
    }

    // Decrypt.
    @RequiresApi(Build.VERSION_CODES.O)
    fun decrypt(input:String): String {
        // Create cipher object.
        val cipher = Cipher.getInstance("AES")
        cipher.init(Cipher.DECRYPT_MODE,keySpec)
        // Ciphertext is stored as Base64; decode before actual AES decryption.
        val decoder = if (useUrlSafe) Base64.getUrlDecoder() else Base64.getDecoder()
        val encrypt = cipher.doFinal(decoder.decode(input))
        return String(encrypt)
    }
}

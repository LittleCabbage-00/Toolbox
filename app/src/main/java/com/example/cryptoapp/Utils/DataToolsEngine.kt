package com.example.cryptoapp.Utils

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.UUID

/** Common text/developer data tools. This performs encoding and format conversion, not encryption. */
object DataToolsEngine {
    enum class Operation(private val titleProvider: () -> String, private val hintProvider: () -> String) {
        BASE64_ENCODE({ L10n.textOr(R.string.l10n_base64_encode, "Base64 encode") }, { L10n.textOr(R.string.l10n_enter_plain_text, "Enter plain text") }),
        BASE64_DECODE({ L10n.textOr(R.string.l10n_base64_decode, "Base64 decode") }, { L10n.textOr(R.string.l10n_enter_base64_text, "Enter Base64 text") }),
        URL_ENCODE({ L10n.textOr(R.string.l10n_url_parameter_encode, "URL parameter encode") }, { L10n.textOr(R.string.l10n_enter_text_for_a_url_parameter, "Enter text for a URL parameter") }),
        URL_DECODE({ L10n.textOr(R.string.l10n_url_parameter_decode, "URL parameter decode") }, { L10n.textOr(R.string.l10n_enter_an_encoded_url_parameter, "Enter an encoded URL parameter") }),
        HEX_ENCODE({ L10n.textOr(R.string.l10n_text_to_hex, "Text to hex") }, { L10n.textOr(R.string.l10n_enter_plain_text, "Enter plain text") }),
        HEX_DECODE({ L10n.textOr(R.string.l10n_hex_to_text, "Hex to text") }, { L10n.textOr(R.string.l10n_enter_hexadecimal_bytes_e_g_e4bda0e5a5bd, "Enter hexadecimal bytes, e.g. e4bda0e5a5bd") }),
        JSON_FORMAT({ L10n.textOr(R.string.l10n_format_json, "Format JSON") }, { L10n.textOr(R.string.l10n_enter_a_json_object_or_array, "Enter a JSON object or array") }),
        JSON_MINIFY({ L10n.textOr(R.string.l10n_minify_json, "Minify JSON") }, { L10n.textOr(R.string.l10n_enter_a_json_object_or_array, "Enter a JSON object or array") }),
        TIMESTAMP_TO_DATE({ L10n.textOr(R.string.l10n_timestamp_to_date, "Timestamp to date") }, { L10n.textOr(R.string.l10n_enter_a_timestamp_in_seconds_or_milliseconds, "Enter a timestamp in seconds or milliseconds") }),
        DATE_TO_TIMESTAMP({ L10n.textOr(R.string.l10n_date_to_timestamp, "Date to timestamp") }, { L10n.textOr(R.string.l10n_format_yyyy_mm_dd_hh_mm_ss, "Format: yyyy-MM-dd HH:mm:ss") }),
        UUID_GENERATE({ L10n.textOr(R.string.l10n_generate_uuid, "Generate UUID") }, { L10n.textOr(R.string.l10n_no_input_required, "No input required") }),
        PASSWORD_GENERATE({ L10n.textOr(R.string.l10n_generate_secure_password, "Generate secure password") }, { L10n.textOr(R.string.l10n_enter_length_default_20_range_8_128, "Enter length (default 20, range 8–128)") });

        val title: String get() = titleProvider()
        val hint: String get() = hintProvider()
    }

    private val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val secureRandom = SecureRandom()
    private val passwordGroups = listOf(
        "ABCDEFGHJKLMNPQRSTUVWXYZ", "abcdefghijkmnopqrstuvwxyz", "23456789", "!@#%+-_="
    )
    private val passwordChars = passwordGroups.joinToString("")

    fun transform(operation: Operation, input: String, zoneId: ZoneId = ZoneId.systemDefault()): String = when (operation) {
        Operation.BASE64_ENCODE -> Base64.getEncoder().encodeToString(input.toByteArray(Charsets.UTF_8))
        Operation.BASE64_DECODE -> String(Base64.getDecoder().decode(input.trim()), Charsets.UTF_8)
        Operation.URL_ENCODE -> URLEncoder.encode(input, Charsets.UTF_8.name())
        Operation.URL_DECODE -> URLDecoder.decode(input, Charsets.UTF_8.name())
        Operation.HEX_ENCODE -> input.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        Operation.HEX_DECODE -> decodeHex(input)
        Operation.JSON_FORMAT -> json(input, 2)
        Operation.JSON_MINIFY -> json(input, 0)
        Operation.TIMESTAMP_TO_DATE -> {
            val raw = input.trim().toLong()
            val millis = if (kotlin.math.abs(raw) < 100_000_000_000L) raw * 1000 else raw
            dateFormat.format(LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), zoneId))
        }
        Operation.DATE_TO_TIMESTAMP -> LocalDateTime.parse(input.trim(), dateFormat)
            .atZone(zoneId).toInstant().toEpochMilli().toString()
        Operation.UUID_GENERATE -> UUID.randomUUID().toString()
        Operation.PASSWORD_GENERATE -> generatePassword(input.trim().toIntOrNull() ?: 20)
    }

    private fun decodeHex(value: String): String {
        val clean = value.replace(Regex("\\s|0x"), "")
        require(clean.length % 2 == 0 && clean.matches(Regex("[0-9a-fA-F]*"))) { L10n.textOr(R.string.l10n_hex_must_contain_an_even_number_of_hexadecimal_chara, "Hex must contain an even number of hexadecimal characters") }
        val bytes = ByteArray(clean.length / 2) { index -> clean.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
        return String(bytes, Charsets.UTF_8)
    }

    private fun json(value: String, indent: Int): String = value.trim().let {
        when {
            it.startsWith("{") -> JSONObject(it).toString(indent)
            it.startsWith("[") -> JSONArray(it).toString(indent)
            else -> error(L10n.textOr(R.string.l10n_enter_a_json_object_or_array_507, "Enter a JSON object or array"))
        }
    }

    private fun generatePassword(length: Int): String {
        require(length in 8..128) { L10n.textOr(R.string.l10n_password_length_must_be_between_8_and_128, "Password length must be between 8 and 128") }
        val characters = mutableListOf<Char>()
        passwordGroups.forEach { group -> characters += group[secureRandom.nextInt(group.length)] }
        repeat(length - characters.size) { characters += passwordChars[secureRandom.nextInt(passwordChars.length)] }
        // Fisher–Yates shuffle keeps the four required character groups from always appearing in fixed positions.
        for (index in characters.lastIndex downTo 1) {
            val other = secureRandom.nextInt(index + 1)
            val temporary = characters[index]
            characters[index] = characters[other]
            characters[other] = temporary
        }
        return characters.joinToString("")
    }
}

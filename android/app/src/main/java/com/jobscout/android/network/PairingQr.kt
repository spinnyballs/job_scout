package com.jobscout.android.network

import java.net.URLDecoder

/**
 * What the QR code on the PC's Phone sync page holds, read back. The PC draws it in
 * desktop/app/pairing_qr.py; change both together. It looks like:
 *
 *     jobscout://pair?v=1&code=123456&port=8765&hosts=192.168.1.50,10.0.0.2
 *
 * [urls] lists the PC's addresses in the PC's order of preference; try each until one answers.
 */
data class PairingQr(val code: String, val urls: List<String>) {

    companion object {
        private const val PREFIX = "jobscout://pair"
        private const val SUPPORTED_VERSION = 1
        private const val DEFAULT_PORT = 8765
        private val HOST = Regex("^[A-Za-z0-9.-]{1,253}$")

        /** Reads a scanned QR code. Throws [IllegalArgumentException] with a message for the user. */
        fun parse(raw: String?): PairingQr {
            val text = raw?.trim().orEmpty()
            require(text.startsWith(PREFIX, ignoreCase = true)) {
                "That QR code isn't from Job Scout. On your PC open You > Phone sync and choose Show QR code."
            }
            val query = text.substring(PREFIX.length).removePrefix("/").let {
                require(it.startsWith("?")) { "That Job Scout QR code is missing its details. Show it again on your PC." }
                it.substring(1)
            }
            val params = query.split('&')
                .mapNotNull { part ->
                    val eq = part.indexOf('=')
                    if (eq <= 0) null else decode(part.substring(0, eq)) to decode(part.substring(eq + 1))
                }
                .toMap()

            val version = params["v"]?.toIntOrNull() ?: SUPPORTED_VERSION
            require(version <= SUPPORTED_VERSION) {
                "That QR code is from a newer Job Scout on your PC. Update the app on this phone, or type the address and code instead."
            }
            val code = params["code"].orEmpty().filter(Char::isDigit)
            require(code.length == 6) { "That Job Scout QR code has no pairing code. Show it again on your PC." }
            val port = params["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_PORT
            val hosts = params["hosts"].orEmpty()
                .split(',')
                .map { it.trim() }
                .filter { it.matches(HOST) }
                .distinct()
            require(hosts.isNotEmpty()) {
                "That Job Scout QR code has no address for your PC. Check that the PC is on Wi-Fi, then show it again."
            }
            return PairingQr(code = code, urls = hosts.map { "http://$it:$port" })
        }

        private fun decode(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
    }
}

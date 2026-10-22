package com.bikenfc.app

import java.io.IOException
import java.nio.charset.StandardCharsets

internal class ProtocolException(val response: String) : IOException(response)

internal data class OtaCredentials(
    val ssid: String,
    val password: String
)

internal data class FirmwareInfo(
    val protocolVersion: String,
    val firmwareVersion: String,
)

internal object OtaProtocol {
    private val otaResponseRegex = Regex("^OK\\s+OTA_UPDATE\\s+SSID=(\\S+)\\s+PASSWORD=(\\S+)$")
    private val firmwareVersionRegex = Regex("\\d+\\.\\d+\\.\\d+(?:[-+][A-Za-z0-9.-]+)?")

    fun parseHelloResponse(response: String): FirmwareInfo {
        val fields = response.trim().split(Regex("\\s+"))
        if (fields.size != 5 || fields[0] != "OK" || fields[1] != "HELLO") {
            throw ProtocolException("ERR MALFORMED_HELLO")
        }
        val protocolVersion = fields[2]
        val firmwareVersion = fields[3]
        if (protocolVersion.isBlank() || !firmwareVersionRegex.matches(firmwareVersion) || fields[4] !in setOf("0", "1")) {
            throw ProtocolException("ERR MALFORMED_HELLO")
        }
        return FirmwareInfo(protocolVersion, firmwareVersion)
    }

    fun parseOtaResponse(response: String): OtaCredentials {
        val trimmed = response.trim()
        if (trimmed.startsWith("ERR ")) {
            throw ProtocolException(trimmed)
        }
        val match = otaResponseRegex.matchEntire(trimmed)
            ?: throw ProtocolException("ERR MALFORMED")

        val ssid = match.groupValues[1]
        val password = match.groupValues[2]

        if (ssid.isBlank() || password.length < 8) {
            throw ProtocolException("ERR INVALID_CREDENTIALS")
        }

        return OtaCredentials(ssid = ssid, password = password)
    }

    fun multipartPrefix(boundary: String, fileName: String): ByteArray {
        val safeFileName = fileName.replace(Regex("[\\r\\n\"]"), "")
        return (
            "--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"firmware\"; filename=\"$safeFileName\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n"
            ).toByteArray(StandardCharsets.UTF_8)
    }

    fun multipartSuffix(boundary: String): ByteArray =
        "\r\n--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8)
}

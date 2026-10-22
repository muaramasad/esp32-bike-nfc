package com.bikenfc.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class OtaProtocolTest {
    @Test
    fun parsesFirmwareAndProtocolVersionsFromHello() {
        val firmware = OtaProtocol.parseHelloResponse("OK HELLO 1 1.2.3 0")

        assertEquals("1", firmware.protocolVersion)
        assertEquals("1.2.3", firmware.firmwareVersion)
    }

    @Test
    fun rejectsMalformedHelloVersion() {
        assertThrows(ProtocolException::class.java) {
            OtaProtocol.parseHelloResponse("OK HELLO 1 unknown 0")
        }
    }

    @Test
    fun parsesCredentialsFromDeviceResponse() {
        val credentials = OtaProtocol.parseOtaResponse(
            "OK OTA_UPDATE SSID=beat-secure-ota PASSWORD=ABCD2345EFGH"
        )

        assertEquals("beat-secure-ota", credentials.ssid)
        assertEquals("ABCD2345EFGH", credentials.password)
    }

    @Test
    fun rejectsMalformedResponse() {
        assertThrows(ProtocolException::class.java) {
            OtaProtocol.parseOtaResponse("OK OTA_UPDATE SSID=beat-secure-ota")
        }
    }

    @Test
    fun preservesControllerErrorResponse() {
        val exception = assertThrows(ProtocolException::class.java) {
            OtaProtocol.parseOtaResponse("ERR MUST_CHANGE")
        }

        assertEquals("ERR MUST_CHANGE", exception.response)
    }

    @Test
    fun buildsMultipartFirmwarePartAndClosingBoundary() {
        val boundary = "test-boundary"
        val prefix = OtaProtocol.multipartPrefix(boundary, "release.bin").toString(Charsets.UTF_8)
        val suffix = OtaProtocol.multipartSuffix(boundary).toString(Charsets.UTF_8)

        assertEquals(
            "--test-boundary\r\n" +
                "Content-Disposition: form-data; name=\"firmware\"; filename=\"release.bin\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n",
            prefix,
        )
        assertEquals("\r\n--test-boundary--\r\n", suffix)
    }

    @Test
    fun stripsHeaderInjectionCharactersFromMultipartFilename() {
        val prefix = OtaProtocol.multipartPrefix("boundary", "bad\r\n\"name.bin").toString(Charsets.UTF_8)

        assertEquals(true, prefix.contains("filename=\"badname.bin\""))
        assertEquals(false, prefix.contains("\r\n\"name.bin"))
    }

    @Test
    fun allowsOnlyForwardOtaStageTransitions() {
        assertEquals(true, OtaTransitions.allows(null, OtaStage.CONNECTING))
        assertEquals(true, OtaTransitions.allows(OtaStage.CONNECTING, OtaStage.UPLOADING))
        assertEquals(true, OtaTransitions.allows(OtaStage.UPLOADING, OtaStage.INSTALLING))
        assertEquals(true, OtaTransitions.allows(OtaStage.INSTALLING, OtaStage.SUCCESS))
        assertEquals(true, OtaTransitions.allows(OtaStage.CONNECTING, OtaStage.CANCELLED))
        assertEquals(false, OtaTransitions.allows(OtaStage.UPLOADING, OtaStage.CONNECTING))
        assertEquals(false, OtaTransitions.allows(OtaStage.SUCCESS, OtaStage.FAILURE))
    }
}
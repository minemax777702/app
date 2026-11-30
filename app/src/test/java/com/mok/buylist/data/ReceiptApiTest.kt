package com.mok.buylist.data

import org.junit.Assert.*
import org.junit.Test
import java.net.URLDecoder

class ReceiptApiTest {
    private val raw = "t=20261129T1707&s=406.85&fn=1234567890123456&i=123&fp=456&n=1"
    private val response = """{"code":1,"data":{"json":{"fiscalDriveNumber":"1234567890123456",
        "fiscalDocumentNumber":123,"fiscalSign":456,"operationType":1,"totalSum":40685,
        "items":[{"name":"Креветки","itemsQuantityMeasure":11,"quantity":0.832,"price":48900,"sum":40685}]}}}"""

    @Test fun requestEncodesQrAndTokenSeparately() {
        val qr = checkNotNull(parseFiscalQr(raw))
        val form = receiptApiForm(qr, "token+&=")
        val params = form.split("&").associate { field ->
            val pair = field.split("=", limit = 2)
            pair[0] to URLDecoder.decode(pair[1], "UTF-8")
        }
        assertEquals(raw, params["qrraw"])
        assertEquals("token+&=", params["token"])
        assertEquals(2, params.size)
        assertEquals(40685L, qr.total)
    }

    @Test fun verifiesReceiptIdentityAndAmount() {
        val qr = checkNotNull(parseFiscalQr(raw))
        assertEquals(40685L, parseReceiptApiResponse(response, qr).total)
        val otherAmount = checkNotNull(parseFiscalQr(raw.replace("s=406.85", "s=406.86")))
        assertTrue(runCatching { parseReceiptApiResponse(response, otherAmount) }.isFailure)
        assertTrue(runCatching { parseReceiptApiResponse(response.replace("\"fiscalSign\":456", "\"fiscalSign\":789"), qr) }.isFailure)
        assertTrue(runCatching { parseReceiptApiResponse(response.replace("\"fiscalDocumentNumber\":123", "\"fiscalDocumentNumber\":124"), qr) }.isFailure)
        assertTrue(runCatching { parseReceiptApiResponse(response.replace("\"totalSum\":40685", "\"totalSum\":40686"), qr) }.isFailure)
        assertTrue(runCatching { parseReceiptApiResponse("""{"code":401}""", qr) }.isFailure)
        assertTrue(runCatching { parseReceiptApiResponse("""{"code":2}""", qr) }.isFailure)
        assertNull(parseFiscalQr(raw.replace("n=1", "n=2")))
        assertNull(parseFiscalQr(raw + "&fp=1"))
    }
}

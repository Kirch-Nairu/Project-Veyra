package com.kirjane.veyra

import com.kirjane.veyra.scanner.*
import com.kirjane.veyra.remote.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class ContractsTest {
    @Test fun barcodeAndModelValidation() {
        assertTrue(catalogBarcode("012345678905"))
        assertFalse(catalogBarcode("ABC-100"))
        assertFalse(validIdentifier(" "))
        assertFalse(validIdentifier("a\nb"))
        assertTrue(validIdentifier("Sony ABC-100"))
    }
    @Test fun generatedBarcodeDecodes() {
        val matrix = MultiFormatWriter().encode("012345678905", BarcodeFormat.UPC_A, 400, 120)
        val bytes = ByteArray(matrix.width * matrix.height) { index ->
            if (matrix[index % matrix.width, index / matrix.width]) 0 else 255.toByte()
        }
        val decoded = decodeLuminance(bytes, matrix.width, matrix.height)
        assertTrue(decoded == "012345678905" || decoded == "0012345678905")
    }
    @Test fun browserEncoding() {
        val url = searchUrl("A&B #/?", true).toHttpUrl()
        assertEquals("A&B #/? price Philippines", url.queryParameter("q"))
        assertEquals("https", url.scheme)
        assertEquals("A&B #/? specifications", searchUrl("A&B #/?", false).toHttpUrl().queryParameter("q"))
    }
    @Test fun catalogParsingIsTruthful() {
        val missing = parseProduct("""{"status":0}""", 123)
        assertFalse(missing.found)
        val found = parseProduct("""{"status":1,"product":{"product_name":"Test label","brands":"Test maker"}}""", 123)
        assertTrue(found.found)
        assertEquals("Test label", found.name)
        assertEquals("", found.quantity)
        assertEquals(123L, found.fetchedAt)
    }
    @Test fun privateAddressesOnly() {
        assertTrue(localIpv4("192.168.1.2"))
        assertTrue(localIpv4("172.31.2.3"))
        assertFalse(localIpv4("172.32.2.3"))
        assertFalse(localIpv4("8.8.8.8"))
        assertFalse(localIpv4("192.168.1.2/path"))
        assertFalse(localIpv4("192.168.001.2"))
        assertFalse(localIpv4("127.0.0.1"))
    }
    @Test fun discoveryRejectsMismatchedSender() {
        val response = "HTTP/1.1 200 OK\r\nST: roku:ecp\r\nLOCATION: http://192.168.1.2:8060/\r\n"
        assertEquals("192.168.1.2", rokuLocation(response, "192.168.1.2"))
        assertNull(rokuLocation(response, "192.168.1.3"))
    }
}

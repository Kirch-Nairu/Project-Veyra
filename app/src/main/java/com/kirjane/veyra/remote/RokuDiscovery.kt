package com.kirjane.veyra.remote

import android.content.Context
import android.hardware.ConsumerIrManager
import android.net.wifi.WifiManager
import com.kirjane.veyra.storage.Television
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import android.util.Xml
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

fun localIpv4(value: String): Boolean {
    val parts = value.split(".")
    if (parts.size != 4 || parts.any { it.isEmpty() || it.length > 3 || it.any { c -> c !in '0'..'9' } || (it.toIntOrNull() ?: 256) !in 0..255 || (it.length > 1 && it.startsWith('0')) }) return false
    val (a,b) = parts.map { it.toInt() }
    return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
}

fun rokuLocation(response: String, sender: String): String? {
    if (!localIpv4(sender)) return null
    val location = response.lineSequence().firstOrNull { it.substringBefore(':').trim().equals("location", true) }
        ?.substringAfter(':')?.trim() ?: return null
    val st = response.lineSequence().firstOrNull { it.substringBefore(':').trim().equals("st", true) }?.substringAfter(':')?.trim()
    return sender.takeIf { st.equals("roku:ecp", true) && location.trimEnd('/') == "http://$sender:8060" }
}

class RokuDiscovery(private val context: Context) {
    private val client = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).proxy(java.net.Proxy.NO_PROXY).build()
    fun hasInfrared(): Boolean = runCatching { context.getSystemService(ConsumerIrManager::class.java)?.hasIrEmitter() == true }.getOrDefault(false)

    suspend fun verify(address: String): Television = withContext(Dispatchers.IO) {
        require(localIpv4(address)) { "Enter a private IPv4 address, e.g. 192.168.1.20." }
        client.newCall(Request.Builder().url("http://$address:8060/query/device-info").build()).execute().use { response ->
            check(response.isSuccessful) { "Device query rejected (HTTP ${response.code})." }
            val body = response.body ?: error("Empty response.")
            val xml = body.source().apply { request(128 * 1024L + 1) }
            check(xml.buffer.size <= 128 * 1024L) { "Device response too large." }
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            parser.setInput(xml.buffer.clone().inputStream(), "UTF-8")
            var root = false
            var name = ""
            var model = ""
            var isTv = false
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG) {
                    if (parser.depth == 1) root = parser.name == "device-info"
                    when (parser.name) {
                        "friendly-device-name", "user-device-name" -> name = parser.nextText()
                        "model-name" -> model = parser.nextText()
                        "is-tv" -> isTv = parser.nextText() == "true"
                    }
                }
                parser.next()
            }
            check(root && model.isNotBlank()) { "Not a recognized Roku device response." }
            Television(address, name.ifBlank { model }.take(80), isTv)
        }
    }

    suspend fun discover(): List<Television> = withContext(Dispatchers.IO) {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wifi?.createMulticastLock("veyra-discovery")
        val addresses = linkedSetOf<String>()
        try {
            lock?.acquire()
            DatagramSocket().use { socket ->
                socket.soTimeout = 250
                val message = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: roku:ecp\r\n\r\n".toByteArray(Charsets.US_ASCII)
                socket.send(DatagramPacket(message, message.size, InetAddress.getByName("239.255.255.250"), 1900))
                val end = System.nanoTime() + 2_500_000_000L
                while (System.nanoTime() < end && addresses.size < 6) {
                    ensureActive()
                    val packet = DatagramPacket(ByteArray(4096), 4096)
                    try {
                        socket.receive(packet)
                        rokuLocation(String(packet.data, 0, packet.length, Charsets.US_ASCII), packet.address.hostAddress.orEmpty())?.let { addresses.add(it) }
                    } catch (_: SocketTimeoutException) { }
                }
            }
        } finally { if (lock?.isHeld == true) lock.release() }
        addresses.mapNotNull { address ->
            ensureActive()
            try { verify(address) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
        }
    }
}

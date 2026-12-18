package com.kirjane.veyra.scanner

import com.kirjane.veyra.storage.LocalStore
import com.kirjane.veyra.storage.Product
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

fun validIdentifier(raw: String): Boolean = raw.isNotBlank() && raw.length <= 120 && raw.none { it.isISOControl() }
fun catalogBarcode(value: String): Boolean = value.length in setOf(8, 12, 13, 14) && value.all { it in '0'..'9' }
fun searchUrl(value: String, prices: Boolean): String =
    "https://www.google.com/search".toHttpUrl().newBuilder()
        .addQueryParameter("q", value + if (prices) " price Philippines" else " specifications").build().toString()

sealed interface Lookup {
    data class Available(val product: Product, val cached: Boolean) : Lookup
    data object Unknown : Lookup
    data object Manual : Lookup
    data class Unavailable(val reason: String) : Lookup
}
fun parseProduct(body: String, now: Long): Product {
    val root = Json.parseToJsonElement(body).jsonObject
    val fields = root["product"] as? JsonObject
    val found = (root["status"] as? JsonPrimitive)?.intOrNull == 1 && fields != null
    fun field(key: String) = (fields?.get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    return Product(field("product_name"), field("brands"), field("quantity"), found, now)
}
class ProductLookup(private val store: LocalStore) {
    private val http = OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS).followRedirects(false).build()
    suspend fun lookup(id: String): Lookup = withContext(Dispatchers.IO) {
        if (!catalogBarcode(id)) return@withContext Lookup.Manual
        store.cached(id)?.let { return@withContext if (it.found) Lookup.Available(it, true) else Lookup.Unknown }
        try {
            val url = "https://world.openfoodfacts.org/api/v2/product/".toHttpUrl().newBuilder()
                .addPathSegment(id).addQueryParameter("fields", "product_name,brands,quantity").build()
            val request = Request.Builder().url(url).header("User-Agent", "Veyra/0.1.0 (https://github.com/Kirch-Nairu/Project-Veyra)").build()
            http.newCall(request).execute().use { response ->
                if (response.code == 404) return@withContext Lookup.Unknown
                if (!response.isSuccessful) return@withContext Lookup.Unavailable("Catalog unavailable (HTTP ${response.code}).")
                val product = parseProduct(response.body?.string() ?: throw IOException("Empty response"), System.currentTimeMillis())
                store.cache(id, product)
                if (product.found) Lookup.Available(product, false) else Lookup.Unknown
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { Lookup.Unavailable("Catalog not reachable. You can search in your browser when online.") }
    }
}

package com.kirjane.veyra.storage

import android.content.Context
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable data class Product(val name: String = "", val brand: String = "", val quantity: String = "", val found: Boolean = false, val fetchedAt: Long = 0)
@Serializable data class Scan(val identifier: String, val scannedAt: Long)
@Serializable data class Television(val address: String, val name: String, val isTv: Boolean = false)

class LocalStore(context: Context) {
    private val app = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }
    val preferences = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val scans = File(app.filesDir, "scan_history.json")
    private val remotes = File(app.filesDir, "saved_remotes.json")
    private val cache = File(app.cacheDir, "product_lookup").apply { mkdirs() }
    var recoveryNotice = false
        private set

    private inline fun <reified T> read(file: File, fallback: T): T {
        if (!file.exists() && !File(file.path + ".bak").exists()) return fallback
        return try { json.decodeFromString<T>(AtomicFile(file).readFully().decodeToString()) }
        catch (_: Exception) {
            recoveryNotice = true
            // Retain malformed bytes before allowing subsequent writes.
            file.takeIf { it.exists() }?.copyTo(File(file.path + ".corrupt." + System.currentTimeMillis()))
            fallback
        }
    }
    private inline fun <reified T> write(file: File, value: T) {
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try { stream.write(json.encodeToString(value).encodeToByteArray()); atomic.finishWrite(stream) }
        catch (e: Exception) { atomic.failWrite(stream); throw e }
    }
    @Synchronized fun history(): List<Scan> = read(scans, emptyList<Scan>())
    @Synchronized fun addScan(id: String): List<Scan> = (listOf(Scan(id, System.currentTimeMillis())) + history().filterNot { it.identifier == id }).take(50).also { write(scans, it) }
    @Synchronized fun clearHistory() { write(scans, emptyList<Scan>()) }
    @Synchronized fun devices(): List<Television> = read(remotes, emptyList<Television>())
    @Synchronized fun saveDevice(device: Television): List<Television> = (listOf(device) + devices().filterNot { it.address == device.address }).take(30).also { write(remotes, it) }
    @Synchronized fun removeDevice(address: String): List<Television> = devices().filterNot { it.address == address }.also { write(remotes, it) }
    @Synchronized fun cached(id: String): Product? = read<Product?>(File(cache, id), null)?.takeIf { System.currentTimeMillis() - it.fetchedAt in 0..86_400_000 }
    @Synchronized fun cache(id: String, product: Product) {
        write(File(cache, id), product)
        cache.listFiles()?.sortedByDescending { it.lastModified() }?.drop(100)?.forEach { it.delete() }
    }
}

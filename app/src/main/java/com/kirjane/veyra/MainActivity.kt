package com.kirjane.veyra

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kirjane.veyra.remote.*
import com.kirjane.veyra.scanner.*
import com.kirjane.veyra.storage.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.DateFormat
import java.util.Date

private val mint = Color(0xFF80E5CF)
private val dark = darkColorScheme(primary = mint, onPrimary = Color(0xFF10362F), background = Color(0xFF101317), surface = Color(0xFF101317), surfaceVariant = Color(0xFF1D232B))
private val light = lightColorScheme(primary = Color(0xFF14695A), background = Color(0xFFF3F5F7), surface = Color(0xFFF3F5F7), surfaceVariant = Color(0xFFE4E9ED))
enum class Screen(val label: String) { Home("Home"), Scanner("Scanner"), Remote("Remote") }

data class VeyraState(
    val screen: Screen = Screen.Home, val history: List<Scan> = emptyList(), val devices: List<Television> = emptyList(),
    val identifier: String = "", val lookup: Lookup? = null, val busy: Boolean = false,
    val discovered: List<Television> = emptyList(), val selected: Television? = null,
    val remoteBusy: Boolean = false, val notice: String = "", val theme: String = "System"
)

class VeyraViewModel(app: Application) : AndroidViewModel(app) {
    private val store = LocalStore(app)
    private val catalog = ProductLookup(store)
    private val roku = RokuDiscovery(app)
    val state = MutableStateFlow(VeyraState(history = store.history(), devices = store.devices(), theme = store.preferences.getString("theme", "System") ?: "System"))
    val infrared = roku.hasInfrared()
    private var lookupJob: Job? = null
    private var remoteJob: Job? = null
    private fun edit(change: (VeyraState) -> VeyraState) { state.value = change(state.value) }
    fun navigate(screen: Screen) {
        if (screen != Screen.Remote) { remoteJob?.cancel(); edit { it.copy(remoteBusy = false) } }
        if (screen != Screen.Scanner) { lookupJob?.cancel(); edit { it.copy(busy = false) } }
        edit { it.copy(screen = screen, notice = "") }
    }
    fun selectTheme(theme: String) { store.preferences.edit().putString("theme", theme).apply(); edit { it.copy(theme = theme) } }
    fun lookup(raw: String) {
        val id = raw.trim()
        if (!validIdentifier(id)) { edit { it.copy(notice = "Enter a valid barcode or model, up to 120 characters.") }; return }
        lookupJob?.cancel()
        edit { it.copy(screen = Screen.Scanner, identifier = id, lookup = null, busy = true, notice = "") }
        lookupJob = viewModelScope.launch {
            try {
                val history = withContext(Dispatchers.IO) { store.addScan(id) }
                edit { it.copy(history = history) }
                val outcome = catalog.lookup(id)
                ensureActive()
                edit { it.copy(lookup = outcome, busy = false) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { edit { it.copy(busy = false, notice = "Could not save or look up this identifier.") } }
        }
    }
    fun clearHistory() = viewModelScope.launch {
        try { withContext(Dispatchers.IO) { store.clearHistory() }; edit { it.copy(history = emptyList()) } }
        catch (_: Exception) { edit { it.copy(notice = "History could not be cleared.") } }
    }
    fun discover() = remoteAction {
        val found = roku.discover()
        edit { it.copy(discovered = found, notice = if (found.isEmpty()) "No compatible Roku response. Try a local IP address." else "Select a device to save it.") }
    }
    fun verify(address: String) = remoteAction {
        val device = roku.verify(address.trim())
        val devices = withContext(Dispatchers.IO) { store.saveDevice(device) }
        edit { it.copy(selected = device, devices = devices, notice = "Device information received. Control is not verified.") }
    }
    fun select(device: Television) = verify(device.address)
    fun remove(device: Television) = viewModelScope.launch {
        try { val devices = withContext(Dispatchers.IO) { store.removeDevice(device.address) }; edit { it.copy(devices = devices, selected = it.selected?.takeUnless { d -> d.address == device.address }) } }
        catch (_: Exception) { edit { it.copy(notice = "Could not remove device.") } }
    }
    private fun remoteAction(action: suspend () -> Unit) {
        remoteJob?.cancel()
        edit { it.copy(remoteBusy = true, notice = "", selected = null) }
        remoteJob = viewModelScope.launch {
            try { action(); ensureActive(); edit { it.copy(remoteBusy = false) } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { edit { it.copy(remoteBusy = false, notice = e.message?.takeIf { m -> m.startsWith("Enter") || m.startsWith("Device") || m.startsWith("Not a") } ?: "Device not reachable. Check your Wi-Fi and TV settings.") } }
        }
    }
    fun report(message: String) = edit { it.copy(notice = message) }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { VeyraApp() }
    }
}

@Composable fun VeyraApp(model: VeyraViewModel = viewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val isDark = when (state.theme) { "Dark" -> true; "Light" -> false; else -> isSystemInDarkTheme() }
    MaterialTheme(colorScheme = if (isDark) dark else light) {
        BackHandler(state.screen != Screen.Home) { model.navigate(Screen.Home) }
        Scaffold(
            bottomBar = {
                NavigationBar {
                    Screen.entries.forEach { screen ->
                        NavigationBarItem(selected = state.screen == screen, onClick = { model.navigate(screen) },
                            icon = { Icon(when(screen) { Screen.Home -> Icons.Default.Home; Screen.Scanner -> Icons.Default.Search; Screen.Remote -> Icons.Default.Settings }, contentDescription = null) },
                            label = { Text(screen.label) })
                    }
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("veyra.", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.primary)
                when (state.screen) {
                    Screen.Home -> Home(state, model)
                    Screen.Scanner -> Scanner(state, model)
                    Screen.Remote -> Remote(state, model)
                }
                if (state.notice.isNotBlank()) Text(state.notice, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable private fun Home(state: VeyraState, model: VeyraViewModel) {
    Text("Scan it. Know it.\nControl it.", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
    FeatureCard("Scanner", "Scan a barcode or look up a product model.") { model.navigate(Screen.Scanner) }
    FeatureCard("Remote", "Find and save compatible devices on your network.") { model.navigate(Screen.Remote) }
    Text("Recent scans", style = MaterialTheme.typography.titleLarge)
    if (state.history.isEmpty()) Text("Your scanned items will appear here.")
    state.history.take(5).forEach { scan ->
        TextButton(onClick = { model.lookup(scan.identifier) }) { Text(scan.identifier) }
    }
    Text("Appearance", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("System", "Light", "Dark").forEach { mode -> FilterChip(selected = state.theme == mode, onClick = { model.selectTheme(mode) }, label = { Text(mode) }) }
    }
}

@Composable private fun FeatureCard(title: String, description: String, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text(description, style = MaterialTheme.typography.bodyMedium)
            Text("Open →", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable private fun Scanner(state: VeyraState, model: VeyraViewModel) {
    val context = LocalContext.current
    var input by remember { mutableStateOf(state.identifier) }
    var camera by remember { mutableStateOf(false) }
    var clearConfirm by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        camera = granted; if (!granted) model.report("Camera permission denied. Manual entry remains available.")
    }
    Text("Product scanner", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    if (camera) BarcodeCamera(onBarcode = { camera = false; input = it; model.lookup(it) }, onClose = { camera = false })
    else Button(onClick = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) camera = true
        else launcher.launch(Manifest.permission.CAMERA)
    }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Open camera") }
    OutlinedTextField(value = input, onValueChange = { input = it }, label = { Text("Barcode or model") }, singleLine = true,
        modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { camera = false; model.lookup(input) }))
    Button(onClick = { camera = false; model.lookup(input) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Look up product") }
    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (state.identifier.isNotBlank() && !state.busy) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(state.identifier, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                when (val lookup = state.lookup) {
                    is Lookup.Available -> {
                        val p = lookup.product
                        Text(p.name.ifBlank { "Product name not listed" }, style = MaterialTheme.typography.titleMedium)
                        if (p.brand.isNotBlank()) Text("Brand: ${p.brand}")
                        if (p.quantity.isNotBlank()) Text("Quantity: ${p.quantity}")
                        Text("Open Food Facts • ODbL" + if (lookup.cached) " • Cached" else "")
                        Text(DateFormat.getDateTimeInstance().format(Date(p.fetchedAt)), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { openWeb(context, "https://world.openfoodfacts.org/terms-of-use", model) }) { Text("Source and license") }
                    }
                    Lookup.Unknown -> Text("No product found in the catalog.")
                    Lookup.Manual -> Text("No catalog lookup for this model. Search the web below.")
                    is Lookup.Unavailable -> Text(lookup.reason)
                    null -> Text("Search available online.")
                }
                OutlinedButton(onClick = { openWeb(context, searchUrl(state.identifier, true), model) }, modifier = Modifier.fillMaxWidth()) { Text("Search Philippine prices") }
                OutlinedButton(onClick = { openWeb(context, searchUrl(state.identifier, false), model) }, modifier = Modifier.fillMaxWidth()) { Text("Search specifications") }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Scan history", style = MaterialTheme.typography.titleLarge)
        TextButton(onClick = { clearConfirm = true }, enabled = state.history.isNotEmpty()) { Text("Clear") }
    }
    if (state.history.isEmpty()) Text("No scans yet.")
    state.history.forEach { scan -> TextButton(onClick = { input = scan.identifier; model.lookup(input) }) { Text(scan.identifier) } }
    if (clearConfirm) AlertDialog(onDismissRequest = { clearConfirm = false }, title = { Text("Clear scan history?") },
        text = { Text("All recent scans on this phone will be removed.") }, confirmButton = { TextButton(onClick = { model.clearHistory(); clearConfirm = false }) { Text("Clear history") } },
        dismissButton = { TextButton(onClick = { clearConfirm = false }) { Text("Cancel") } })
}

@Composable private fun Remote(state: VeyraState, model: VeyraViewModel) {
    val context = LocalContext.current
    var address by remember { mutableStateOf("") }
    Text("TV remote", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    Text("Connect your phone and TV to the same Wi-Fi network.")
    Button(onClick = { model.discover() }, enabled = !state.remoteBusy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Find Roku devices") }
    OutlinedTextField(value = address, onValueChange = { address = it }, label = { Text("Local TV IP address") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedButton(onClick = { model.verify(address) }, enabled = !state.remoteBusy, modifier = Modifier.fillMaxWidth()) { Text("Check and save device") }
    if (state.remoteBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
    state.discovered.forEach { device -> TextButton(onClick = { model.select(device) }, enabled = !state.remoteBusy) { Text("${device.name} · ${device.address}") } }
    Text("Saved devices", style = MaterialTheme.typography.titleLarge)
    if (state.devices.isEmpty()) Text("No saved devices.")
    state.devices.forEach { device ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { model.select(device) }, modifier = Modifier.weight(1f), enabled = !state.remoteBusy) { Text("${device.name} · ${device.address}") }
            TextButton(onClick = { model.remove(device) }) { Text("Remove") }
        }
    }
    state.selected?.let { device ->
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(18.dp)) {
            Text(device.name, style = MaterialTheme.typography.titleLarge)
            Text("Device responded to information query. Remote command support not established.")
        } }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Remote control", style = MaterialTheme.typography.titleLarge)
            Text("Roku restricts third-party mobile ECP commands. Use the official Roku remote app for control.")
            OutlinedButton(onClick = { openWeb(context, "https://www.roku.com/mobile-app", model) }) { Text("Official Roku app") }
            Text(if (model.infrared) "Infrared transmitter detected; no verified command profiles are bundled." else "This phone has no infrared transmitter.")
        }
    }
}
private fun openWeb(context: android.content.Context, url: String, model: VeyraViewModel) {
    try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    catch (_: Exception) { model.report("No browser is available to open the link.") }
}

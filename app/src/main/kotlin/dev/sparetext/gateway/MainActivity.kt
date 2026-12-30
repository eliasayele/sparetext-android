package dev.sparetext.gateway

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

private const val HOSTED = "https://sparetext.dev"

private val Light = lightColorScheme(
    primary = Color(0xFF1E5B58), onPrimary = Color.White, background = Color(0xFFFCFCFC), surface = Color(0xFFFCFCFC),
    onBackground = Color(0xFF171A1A), onSurface = Color(0xFF171A1A), onSurfaceVariant = Color(0xFF555B5B), error = Color(0xFFB83232),
    outlineVariant = Color(0xFFE4E6E6), surfaceContainerHigh = Color.White,
)
private val Dark = darkColorScheme(
    primary = Color(0xFF5FB3A9), onPrimary = Color(0xFF0B2422), background = Color(0xFF0F1110), surface = Color(0xFF0F1110),
    onBackground = Color(0xFFECEDEB), onSurface = Color(0xFFECEDEB), onSurfaceVariant = Color(0xFFA6ABA8), error = Color(0xFFF07171),
    outlineVariant = Color(0xFF2C302E), surfaceContainerHigh = Color(0xFF191B1A),
)

/** Material's sizes with ordinary letter spacing, which reads better on a small screen. */
private val Words = Typography().run {
    copy(bodyLarge = bodyLarge.copy(letterSpacing = 0.sp), bodyMedium = bodyMedium.copy(letterSpacing = 0.sp), titleMedium = titleMedium.copy(letterSpacing = 0.sp))
}

class MainActivity : ComponentActivity() {
    private val scanned = MutableStateFlow<PairLink?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) read(intent)
        val gateway = Gateway.of(this)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, typography = Words) {
                Surface(Modifier.fillMaxSize()) {
                    val link by gateway.store.link.collectAsStateWithLifecycle()
                    val pairLink by scanned.collectAsStateWithLifecycle()
                    when (val l = link) {
                        null -> Connect(gateway, pairLink)
                        else -> Home(gateway, l)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        read(intent)
    }

    private fun read(intent: Intent) {
        intent.dataString?.let(Pairing::parse)?.let { scanned.value = it }
    }
}

@Composable
private fun page(): PaddingValues {
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    return PaddingValues(start = 20.dp, end = 20.dp, top = insets.calculateTopPadding() + 24.dp, bottom = insets.calculateBottomPadding() + 24.dp)
}

@Composable
private fun Connect(gateway: Gateway, scanned: PairLink?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var server by rememberSaveable { mutableStateOf(HOSTED) }
    var code by rememberSaveable { mutableStateOf("") }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    // A scanned code fills the form. The person still taps Connect, so a link alone can't pair the phone.
    LaunchedEffect(scanned) {
        if (scanned != null) {
            server = scanned.server
            code = scanned.code
        }
    }

    fun connect() {
        val address = Pairing.cleanServer(server)
        if (address == null) {
            problem = "That server address doesn't look right. It starts with https://"
            return
        }
        busy = true
        problem = null
        scope.launch {
            problem = try {
                gateway.pair(address, code)
                null
            } catch (e: ApiException) {
                e.message
            } catch (e: IOException) {
                "The server can't be reached. Check the address and the phone's internet."
            } catch (e: SerializationException) {
                "That address answered, but it isn't a gateway server."
            }
            busy = false
        }
    }

    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = page(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { Text("Connect this phone", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold) }
        item {
            Text(
                "Scan the QR code from your dashboard with this phone's camera, or type the code here.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item {
            OutlinedTextField(
                value = code,
                onValueChange = { code = it.uppercase().take(12) },
                label = { Text("Code") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (code.isNotBlank() && !busy) connect() }),
            )
        }
        item {
            OutlinedTextField(
                value = server,
                onValueChange = { server = it },
                label = { Text("Server") },
                supportingText = { Text("Sparetext's own, or yours if it speaks the same protocol.") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            )
        }
        problem?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        item {
            Button(onClick = ::connect, enabled = code.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (busy) "Connecting" else "Connect")
            }
        }
        item {
            TextButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$HOSTED/signup"))) }) {
                Text("Make a free account")
            }
        }
    }
}

@Composable
private fun Home(gateway: Gateway, link: Link) {
    val scope = rememberCoroutineScope()
    val on by gateway.store.on.collectAsStateWithLifecycle()
    val online by gateway.online.collectAsStateWithLifecycle()
    val change by gateway.store.changes.collectAsStateWithLifecycle()
    val recent by produceState<List<Row>?>(null, change) { value = withContext(Dispatchers.IO) { gateway.store.recent() } }
    var leaving by rememberSaveable { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = page()) {
        item {
            Text(
                when {
                    !on -> "Paused"
                    online == false -> "Offline"
                    else -> "Ready"
                },
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "${link.deviceName.ifBlank { Build.MODEL }} on ${link.server.substringAfter("://")}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
            )
        }
        item {
            Row(
                Modifier.fillMaxWidth().toggleable(value = on, role = Role.Switch) {
                    gateway.store.setOn(it)
                    if (it) gateway.startService() else gateway.sync()
                }.padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 16.dp)) {
                    Text("Send and receive", style = MaterialTheme.typography.titleMedium)
                    Text(if (on) "This phone sends and receives by itself." else "New texts wait on the server.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = on, onCheckedChange = null)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        item { Permissions(gateway) }
        item {
            Text("Recent", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 24.dp, bottom = 4.dp))
            if (recent?.isEmpty() == true) {
                Text("Texts this phone sends and receives show here.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
            }
        }
        items(recent.orEmpty(), key = { it.id }) { RecentRow(it) }
        item {
            TextButton(onClick = { leaving = true }, modifier = Modifier.padding(top = 16.dp)) {
                Text("Disconnect this phone", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            title = { Text("Disconnect this phone?") },
            text = { Text("It stops sending and receiving for ${link.server.substringAfter("://")}. You can connect it again with a new code.") },
            confirmButton = {
                TextButton(onClick = {
                    leaving = false
                    scope.launch { gateway.unpair() }
                }) { Text("Disconnect", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RecentRow(row: Row) {
    val now = remember(row) { System.currentTimeMillis() }
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(row.number, maxLines = 1)
            Text(
                row.error ?: if (row.inbound) "From them" else "From you",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(row.status.replaceFirstChar(Char::uppercase), color = if (row.status == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            Text(
                if (now - row.at < DateUtils.MINUTE_IN_MILLIS) "Just now" else DateUtils.getRelativeTimeSpanString(row.at, now, DateUtils.MINUTE_IN_MILLIS).toString(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

/** What Android still has to allow. Nothing shows once all of it is. */
@SuppressLint("BatteryLife")
@Composable
private fun Permissions(gateway: Gateway) {
    val context = LocalContext.current
    fun missing() = buildList {
        add(Manifest.permission.SEND_SMS)
        add(Manifest.permission.RECEIVE_SMS)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    fun saver() = !context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    var needed by remember { mutableStateOf(missing()) }
    var asleep by remember { mutableStateOf(saver()) }
    var refused by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        needed = missing()
        asleep = saver()
        onPauseOrDispose {}
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        needed = missing()
        refused = needed.isNotEmpty()
        gateway.sync()
    }

    if (needed.isNotEmpty()) {
        Ask("Allow texts", "To send what your code asks for, and to pass on what this phone receives.", if (refused) "Open settings" else "Allow") {
            // After a second no Android stops asking, and only its settings can change the answer.
            if (refused) {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            } else {
                ask.launch(needed.toTypedArray())
            }
        }
    }
    if (asleep) {
        Ask("Keep running while the phone sleeps", "Without this, Android can hold a text back until you pick the phone up.", "Allow") {
            context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
        }
    }
}

@Composable
private fun Ask(title: String, why: String, button: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
        Button(onClick = onClick) { Text(button) }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

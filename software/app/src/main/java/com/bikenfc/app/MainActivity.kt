package com.bikenfc.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/* ------------------------------------------------------------------ */
/* Theme: Brand Red Palette                                            */
/* ------------------------------------------------------------------ */

internal val BrandRed = Color(0xFFD32F2F)
internal val BrandRedSoft = Color(0xFFFFEBEE)
internal val Ok = Color(0xFF2E7D32)
internal val OkSoft = Color(0xFFE8F5E9)

private val BeatColors = lightColorScheme(
    primary = BrandRed,
    onPrimary = Color.White,
    primaryContainer = BrandRedSoft,
    onPrimaryContainer = Color(0xFF8E1B1B),
    background = Color(0xFFF8F8F8),
    surface = Color.White,
    onSurface = Color(0xFF1C1B1F),
    onSurfaceVariant = Color(0xFF6B6B6B),
    outlineVariant = Color(0xFFE6E6E6),
    error = BrandRed,
)

@Composable
fun BeatSecureTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = BeatColors, content = content)

/* ------------------------------------------------------------------ */
/* Shared UI Components                                                */
/* ------------------------------------------------------------------ */

/** Single place where the BLE/Bluetooth device + link state is shown. */
@Composable
fun ConnectionChip(deviceName: String, connected: Boolean, modifier: Modifier = Modifier) {
    val dot = if (connected) Ok else BrandRed
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(if (connected) OkSoft else BrandRedSoft)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Text(
            deviceName,
            style = MaterialTheme.typography.labelLarge,
            color = dot,
            maxLines = 1,
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                title.uppercase(),
                style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.2.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold,
            )
            content()
        }
    }
}

/* ------------------------------------------------------------------ */
/* Navigation Tabs & Bottom Bar                                       */
/* ------------------------------------------------------------------ */

enum class BeatTab(val label: String, val icon: ImageVector) {
    Relay("Relay", Icons.Default.PowerSettingsNew),
    Cards("NFC", Icons.Default.CreditCard),
    Oil("Oil", Icons.Default.Build),
    Trip("Trip", Icons.Default.DirectionsBike),
    About("About", Icons.Default.Info),
}

@Composable
fun BeatBottomBar(selected: BeatTab, onSelect: (BeatTab) -> Unit) {
    NavigationBar(containerColor = Color.White, tonalElevation = 0.dp) {
        BeatTab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                icon = { Icon(tab.icon, contentDescription = null) },
                label = { Text(tab.label) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = BrandRed,
                    selectedTextColor = BrandRed,
                    indicatorColor = BrandRedSoft,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    }
}

/* ------------------------------------------------------------------ */
/* Screens                                                             */
/* ------------------------------------------------------------------ */

@Composable
fun LoginScreen(
    deviceName: String,
    connected: Boolean,
    username: String,
    password: String,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onSignIn: () -> Unit,
    onSignInOffline: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    errorMessage: String? = null,
) {
    var showPassword by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val canSubmit = username.isNotBlank() && password.isNotBlank() && !isLoading

    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                ConnectionChip(deviceName, connected)
            }

            Spacer(Modifier.height(48.dp))

            Box(
                Modifier.size(80.dp).clip(CircleShape).background(BrandRedSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.Shield, null, tint = BrandRed, modifier = Modifier.size(44.dp))
            }
            Spacer(Modifier.height(16.dp))
            Text("Honda Beat Secure", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "Sign in to manage ignition and NFC cards",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(32.dp))

            SectionCard("Account") {
                OutlinedTextField(
                    value = username,
                    onValueChange = onUsernameChange,
                    label = { Text("Username") },
                    leadingIcon = { Icon(Icons.Default.Person, null) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Down) }),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = onPasswordChange,
                    label = { Text("Password") },
                    leadingIcon = { Icon(Icons.Default.Lock, null) },
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (showPassword) "Hide password" else "Show password",
                            )
                        }
                    },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    singleLine = true,
                    isError = errorMessage != null,
                    supportingText = errorMessage?.let { { Text(it) } },
                    shape = RoundedCornerShape(14.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus(); if (canSubmit) onSignIn() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = onSignIn,
                    enabled = canSubmit,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                    } else {
                        Text("Connect & Sign In (Online)", fontWeight = FontWeight.SemiBold)
                    }
                }
                OutlinedButton(
                    onClick = onSignInOffline,
                    enabled = canSubmit,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Icon(Icons.Default.OfflinePin, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Sign In Offline", fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(Modifier.height(8.dp))

            TextButton(onClick = onDisconnect) {
                Icon(Icons.Default.BluetoothDisabled, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Disconnect / change device")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    deviceName: String,
    connected: Boolean,
    relayOn: Boolean,
    relayStatusText: String,
    nfcReady: Boolean,
    registeredCards: Int,
    maxCards: Int,
    masterCards: Int,
    maxMasterCards: Int,
    onToggleRelay: () -> Unit,
    onRefresh: () -> Unit,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
    isRefreshing: Boolean = false,
) {
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { ConnectionChip(deviceName, connected) },
                actions = {
                    IconButton(onClick = onLogout) {
                        Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = "Log out")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SectionCard("Ignition control") {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    RelayButton(on = relayOn, enabled = connected, onClick = onToggleRelay)
                    Spacer(Modifier.height(20.dp))
                    StatusPill(text = relayStatusText, active = relayOn)
                }
            }

            SectionCard("System status") {
                StatusRow(
                    icon = Icons.Default.Nfc,
                    label = "NFC reader",
                    value = if (nfcReady) "Ready" else "Not ready",
                    valueColor = if (nfcReady) Ok else BrandRed,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                CountRow(Icons.Default.CreditCard, "Registered cards", registeredCards, maxCards)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                CountRow(Icons.Default.VerifiedUser, "Master cards", masterCards, maxMasterCards)

                OutlinedButton(
                    onClick = onRefresh,
                    enabled = !isRefreshing,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("Refresh status")
                }
            }
        }
    }
}

@Composable
private fun AboutScreen(
    deviceName: String,
    connected: Boolean,
    firmwareVersion: String?,
    protocolVersion: String?,
    appVersion: String,
    onOtaUpdate: () -> Unit,
    otaEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ConnectionChip(deviceName, connected)
        SectionCard("Controller") {
            StatusRow(
                icon = Icons.Default.Memory,
                label = "Firmware version",
                value = firmwareVersion ?: if (connected) "Unknown" else "Not connected",
                valueColor = if (firmwareVersion != null) Ok else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            StatusRow(
                icon = Icons.Default.Code,
                label = "Protocol version",
                value = protocolVersion ?: if (connected) "Unknown" else "Not connected",
                valueColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            OutlinedButton(
                onClick = onOtaUpdate,
                enabled = otaEnabled,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                Icon(Icons.Default.SystemUpdateAlt, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Update firmware")
            }
        }
        SectionCard("Application") {
            StatusRow(
                icon = Icons.Default.PhoneAndroid,
                label = "App version",
                value = appVersion,
                valueColor = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun RelayButton(on: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val container by animateColorAsState(if (on) BrandRed else Color.White, label = "relayContainer")
    val content by animateColorAsState(if (on) Color.White else BrandRed, label = "relayContent")

    Surface(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        },
        enabled = enabled,
        shape = CircleShape,
        color = container,
        contentColor = content,
        border = BorderStroke(3.dp, if (enabled) BrandRed else MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = if (on) 12.dp else 2.dp,
        modifier = Modifier.size(176.dp),
    ) {
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Default.PowerSettingsNew, null, Modifier.size(56.dp))
            Spacer(Modifier.height(8.dp))
            Text(
                if (on) "RELAY ON" else "TURN ON",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun StatusPill(text: String, active: Boolean) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) BrandRedSoft else MaterialTheme.colorScheme.background)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (active) BrandRed else Ok))
        Text(text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun StatusRow(icon: ImageVector, label: String, value: String, valueColor: Color) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(value, color = valueColor, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun CountRow(icon: ImageVector, label: String, count: Int, max: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text("$count / $max", fontWeight = FontWeight.SemiBold)
        }
        LinearProgressIndicator(
            progress = { if (max > 0) count / max.toFloat() else 0f },
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)),
            color = BrandRed,
            trackColor = BrandRedSoft,
            strokeCap = StrokeCap.Round,
        )
    }
}

/* ------------------------------------------------------------------ */
/* App Activity                                                       */
/* ------------------------------------------------------------------ */

private enum class AppScreen {
    DEVICE_SELECT,
    LOGIN,
    CHANGE_CREDENTIALS,
    HOME_RELAY,
    REGISTERED_CARDS,
    OIL_TRACKER,
    TRIP_TRACKER,
    ABOUT,
    ENROLL_CARD
}

private data class OtaUiState(
    val stage: OtaStage,
    val progress: Int,
    val fileName: String,
    val message: String? = null,
)

@Composable
private fun OtaStatusDialog(
    state: OtaUiState,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    val terminal = state.stage in setOf(OtaStage.SUCCESS, OtaStage.FAILURE, OtaStage.CANCELLED)
    val title = when (state.stage) {
        OtaStage.CONNECTING -> "Connecting to controller"
        OtaStage.UPLOADING -> "Uploading firmware"
        OtaStage.INSTALLING -> "Installing firmware"
        OtaStage.SUCCESS -> "Update complete"
        OtaStage.FAILURE -> "Update failed"
        OtaStage.CANCELLED -> "Update cancelled"
    }
    val detail = state.message ?: when (state.stage) {
        OtaStage.CONNECTING -> "Joining the controller's temporary Wi-Fi network. Approve the Android connection prompt if it appears."
        OtaStage.UPLOADING -> "Sending ${state.fileName} to the controller. Keep the app open."
        OtaStage.INSTALLING -> "The file was sent. Waiting for the controller to verify and install it."
        OtaStage.SUCCESS -> "The controller is rebooting. Reconnect over Bluetooth after it starts again."
        OtaStage.FAILURE -> "The update could not be confirmed. The controller may still be in OTA mode until it times out."
        OtaStage.CANCELLED -> "The app stopped the transfer. The controller may remain in OTA mode until it times out or reboots."
    }

    AlertDialog(
        onDismissRequest = { if (terminal) onDismiss() },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(detail)
                when (state.stage) {
                    OtaStage.CONNECTING, OtaStage.INSTALLING ->
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    OtaStage.UPLOADING -> {
                        LinearProgressIndicator(
                            progress = { state.progress / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text("${state.progress}%", style = MaterialTheme.typography.labelMedium)
                    }
                    else -> Unit
                }
            }
        },
        confirmButton = {
            if (terminal) {
                TextButton(onClick = onDismiss) { Text("Done") }
            } else {
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
        },
    )
}

class MainActivity : ComponentActivity() {
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var client: BluetoothSppClient? = null
    private var connected = false
    private var authenticated = false
    private var isOfflineMode by mutableStateOf(false)
    private var selectedDeviceAddress by mutableStateOf<String?>(null)
    private var mustChangePassword = false
    private var currentUsername = ""
    private var firmwareVersion by mutableStateOf<String?>(null)
    private var firmwareProtocolVersion by mutableStateOf<String?>(null)
    private var enrollmentActive = false
    private var enrollmentEndsAt = 0L
    private var relayActive = false
    private var relayEndsAt = 0L
    private val otaWorker: ExecutorService = Executors.newSingleThreadExecutor()
    private var otaUploader: OtaNetworkUploader? = null
    @Volatile private var otaCommandTask: java.util.concurrent.Future<*>? = null
    @Volatile private var otaSessionActive = false
    private var pendingOtaUri by mutableStateOf<Uri?>(null)
    private var pendingOtaName by mutableStateOf("")
    private var otaPermissionUri: Uri? = null
    private var otaSettingsUri: Uri? = null

    // Reactive Compose State
    private var currentScreen by mutableStateOf(AppScreen.DEVICE_SELECT)
    private var connectionStatusText by mutableStateOf("Disconnected")
    private var connectedDeviceName by mutableStateOf<String?>(null)
    private var selectedDeviceIndexState by mutableIntStateOf(0)
    private val bondedDevicesState = mutableStateListOf<BluetoothDevice>()
    private val cardsState = mutableStateListOf<CardRecord>()

    private var loginUsername by mutableStateOf("")
    private var loginPassword by mutableStateOf("")

    private var nfcReaderStatus by mutableStateOf("Waiting...")
    private var cardsCountText by mutableStateOf("0")
    private var mastersCountText by mutableStateOf("0")
    private var relayStatusText by mutableStateOf("Ready to arm ignition")
    private var relaySecondsLeft by mutableIntStateOf(0)
    private var enrollmentSecondsLeft by mutableIntStateOf(15)
    private var isBusyState by mutableStateOf(false)
    private var otaUiState by mutableStateOf<OtaUiState?>(null)

    private val otaFilePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onOtaFileSelected(uri)
    }

    private val otaPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val uri = otaPermissionUri
        otaPermissionUri = null
        if (uri == null) return@registerForActivityResult
        if (results.values.all { it }) {
            startOtaCommand(uri)
        } else {
            setOtaState(OtaStage.FAILURE, 0, "Wi-Fi permission was denied. Allow it to connect to the controller.")
        }
    }

    private val otaSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val uri = otaSettingsUri
        otaSettingsUri = null
        if (uri == null) return@registerForActivityResult
        if (Settings.System.canWrite(this)) {
            checkOtaPermissionAndStart(uri)
        } else {
            setOtaState(OtaStage.FAILURE, 0, "Allow Honda Beat Secure to modify system settings, then retry.")
        }
    }

    // Dialog state for master removal confirmation
    private var showMasterAuthDialog by mutableStateOf(false)
    private var cardPendingRemoval by mutableStateOf<CardRecord?>(null)

    private val relayCountdownRunnable = object : Runnable {
        override fun run() {
            if (!relayActive) return
            val remainingMs = (relayEndsAt - System.currentTimeMillis()).coerceAtLeast(0)
            val seconds = ((remainingMs + 999) / 1000).toInt()
            relaySecondsLeft = seconds

            if (seconds <= 0) {
                relayActive = false
                relayStatusText = "Ready to arm ignition"
                refreshController()
                return
            }

            relayStatusText = "⚡ Relay Active (${seconds}s remaining)"
            mainHandler.postDelayed(this, 1000)
        }
    }

    private val autoRefreshRunnable = object : Runnable {
        override fun run() {
            if (authenticated && connected) {
                refreshController(silent = true)
                mainHandler.postDelayed(this, 3000)
            }
        }
    }

    private fun startAutoRefresh() {
        mainHandler.removeCallbacks(autoRefreshRunnable)
        mainHandler.postDelayed(autoRefreshRunnable, 3000)
    }

    private fun stopAutoRefresh() {
        mainHandler.removeCallbacks(autoRefreshRunnable)
    }

    private lateinit var oilTrackerRepository: OilTrackerRepository
    private lateinit var tripRepository: TripRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )
        super.onCreate(savedInstanceState)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true
        oilTrackerRepository = OilTrackerRepository(this)
        tripRepository = TripRepository(this)
        bluetoothAdapter = getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
        refreshBondedDevices()

        setContent {
            BeatSecureTheme {
                HondaBeatApp()
            }
        }
    }

    override fun onDestroy() {
        otaUploader?.cancel()
        otaCommandTask?.cancel(true)
        otaWorker.shutdownNow()
        closeConnection()
        worker.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == BLUETOOTH_PERMISSION_REQUEST) {
            val hasConnect = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
            if (hasConnect) {
                refreshBondedDevices()
            } else {
                showMessage("Bluetooth permission is required to connect to the ESP32.")
            }
        }
    }

    @Composable
    private fun HondaBeatApp() {
        val selectedTab = when (currentScreen) {
            AppScreen.REGISTERED_CARDS -> BeatTab.Cards
            AppScreen.OIL_TRACKER -> BeatTab.Oil
            AppScreen.TRIP_TRACKER -> BeatTab.Trip
            AppScreen.ABOUT -> BeatTab.About
            else -> BeatTab.Relay
        }

        Scaffold(
            bottomBar = {
                if (currentScreen in setOf(AppScreen.HOME_RELAY, AppScreen.REGISTERED_CARDS, AppScreen.OIL_TRACKER, AppScreen.TRIP_TRACKER, AppScreen.ABOUT)) {
                    BeatBottomBar(selected = selectedTab) { tab ->
                        currentScreen = when (tab) {
                            BeatTab.Relay -> AppScreen.HOME_RELAY
                            BeatTab.Cards -> AppScreen.REGISTERED_CARDS
                            BeatTab.Oil -> AppScreen.OIL_TRACKER
                            BeatTab.Trip -> AppScreen.TRIP_TRACKER
                            BeatTab.About -> AppScreen.ABOUT
                        }
                    }
                }
            }
        ) { paddingValues ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(paddingValues)
            ) {
                when (currentScreen) {
                    AppScreen.DEVICE_SELECT -> DeviceSelectScreen()
                    AppScreen.LOGIN -> LoginScreen(
                        deviceName = connectedDeviceName ?: "Connected",
                        connected = connected,
                        username = loginUsername,
                        password = loginPassword,
                        onUsernameChange = { loginUsername = it },
                        onPasswordChange = { loginPassword = it },
                        onSignIn = { login(loginUsername, loginPassword) },
                        onSignInOffline = { loginOffline(loginUsername, loginPassword) },
                        onDisconnect = {
                            closeConnection()
                            currentScreen = AppScreen.DEVICE_SELECT
                        },
                        isLoading = isBusyState
                    )
                    AppScreen.CHANGE_CREDENTIALS -> ChangeCredentialsScreen()
                    AppScreen.HOME_RELAY -> HomeScreen(
                        deviceName = connectedDeviceName ?: "honda-beat-secure-BT",
                        connected = connected,
                        relayOn = relayActive || relaySecondsLeft > 0,
                        relayStatusText = relayStatusText,
                        nfcReady = !nfcReaderStatus.contains("Not Ready") && (nfcReaderStatus.contains("Ready") || nfcReaderStatus.contains("🟢")),
                        registeredCards = cardsCountText.toIntOrNull() ?: cardsState.size,
                        maxCards = 20,
                        masterCards = mastersCountText.toIntOrNull() ?: cardsState.count { it.isMaster },
                        maxMasterCards = MAX_MASTER_CARDS,
                        onToggleRelay = { turnOnRelay() },
                        onRefresh = { refreshController() },
                        onLogout = { logout() },
                        isRefreshing = isBusyState
                    )
                    AppScreen.REGISTERED_CARDS -> RegisteredCardsScreen()
                    AppScreen.OIL_TRACKER -> OilTrackerScreen(
                        repository = oilTrackerRepository,
                        deviceName = connectedDeviceName ?: "honda-beat-secure-BT",
                        connected = connected,
                        onUpdateOdometerOnEsp32 = { newKm -> updateOdometerOnEsp32(newKm) },
                    )
                    AppScreen.TRIP_TRACKER -> TripScreen(
                        repository = tripRepository,
                        deviceName = connectedDeviceName ?: "honda-beat-secure-BT",
                        connected = connected,
                    )
                    AppScreen.ABOUT -> AboutScreen(
                        deviceName = connectedDeviceName ?: "honda-beat-secure-BT",
                        connected = connected,
                        firmwareVersion = firmwareVersion,
                        protocolVersion = firmwareProtocolVersion,
                        appVersion = "0.1.5",
                        onOtaUpdate = { otaFilePicker.launch(arrayOf("application/octet-stream", "application/*", "*/*")) },
                        otaEnabled = authenticated && !mustChangePassword && connected && otaUiState == null,
                    )
                    AppScreen.ENROLL_CARD -> EnrollCardScreen()
                }

                if (showMasterAuthDialog && cardPendingRemoval != null) {
                    MasterRemovalAuthDialog(
                        card = cardPendingRemoval!!,
                        onDismiss = { showMasterAuthDialog = false },
                        onConfirm = { username, password ->
                            showMasterAuthDialog = false
                            val target = cardPendingRemoval
                            cardPendingRemoval = null
                            if (target != null) removeCard(target, username, password)
                        }
                    )
                }

                pendingOtaUri?.let { uri ->
                    AlertDialog(
                        onDismissRequest = {
                            pendingOtaUri = null
                            pendingOtaName = ""
                        },
                        title = { Text("Install firmware update?") },
                        text = {
                            Text("Selected file: $pendingOtaName. The controller will temporarily disconnect Bluetooth, install this firmware, and reboot.")
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                pendingOtaUri = null
                                checkOtaPermissionAndStart(uri)
                            }) { Text("Continue") }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                pendingOtaUri = null
                                pendingOtaName = ""
                            }) { Text("Cancel") }
                        },
                    )
                }

                otaUiState?.let { state ->
                    OtaStatusDialog(
                        state = state,
                        onCancel = { cancelOta() },
                        onDismiss = {
                            otaUiState = null
                            otaSessionActive = false
                            if (!connected) currentScreen = AppScreen.DEVICE_SELECT
                        },
                    )
                }
            }
        }
    }

    // --- Page 1: Select Device Screen ---
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun DeviceSelectScreen() {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                ConnectionChip(
                    deviceName = if (connected) (connectedDeviceName ?: "Connected") else "Disconnected",
                    connected = connected
                )
            }

            Spacer(Modifier.height(16.dp))

            Box(
                Modifier.size(80.dp).clip(CircleShape).background(BrandRedSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.Bluetooth, null, tint = BrandRed, modifier = Modifier.size(44.dp))
            }
            Text("Honda Beat Secure", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "Pair and connect to your bike's ESP32 controller",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(16.dp))

            SectionCard("Paired Bluetooth Devices") {
                Text(connectionStatusText, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)

                var expanded by remember { mutableStateOf(false) }

                val options = if (bondedDevicesState.isEmpty()) {
                    listOf("No paired Bluetooth devices")
                } else {
                    bondedDevicesState.map {
                        val name = try { it.name } catch (_: SecurityException) { null } ?: "Unnamed device"
                        "$name (${it.address})"
                    }
                }

                ExposedDropdownMenuBox(
                    expanded = expanded,
                    onExpandedChange = { expanded = !expanded }
                ) {
                    OutlinedTextField(
                        value = options.getOrElse(selectedDeviceIndexState) { "" },
                        onValueChange = {},
                        readOnly = true,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surface,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                            focusedBorderColor = BrandRed,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                        )
                    )
                    ExposedDropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false }
                    ) {
                        options.forEachIndexed { index, selectionOption ->
                            DropdownMenuItem(
                                text = { Text(selectionOption) },
                                onClick = {
                                    selectedDeviceIndexState = index
                                    expanded = false
                                }
                            )
                        }
                    }
                }

                OutlinedButton(
                    onClick = {
                        startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Icon(Icons.Default.Settings, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("BT Settings")
                }

                OutlinedButton(
                    onClick = { refreshBondedDevices() },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Refresh")
                }

                Button(
                    onClick = {
                        if (selectedDeviceIndexState in bondedDevicesState.indices) {
                            connectSelectedDevice(bondedDevicesState[selectedDeviceIndexState])
                        } else {
                            showMessage("Select a valid Bluetooth device.")
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = BrandRed)
                ) {
                    Text("Connect & Sign In (Online)", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = {
                        if (selectedDeviceIndexState in bondedDevicesState.indices) {
                            val dev = bondedDevicesState[selectedDeviceIndexState]
                            selectedDeviceAddress = dev.address
                            val name = try { dev.name } catch (_: SecurityException) { null } ?: dev.address
                            connectedDeviceName = name
                            oilTrackerRepository.setDeviceScope(dev.address)
                            tripRepository.setDeviceScope(dev.address)
                        }
                        currentScreen = AppScreen.LOGIN
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Icon(Icons.Default.OfflinePin, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Sign In Offline", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    // --- Page 3: Change Credentials Screen ---
    @Composable
    private fun ChangeCredentialsScreen() {
        var newUsernameText by remember { mutableStateOf("") }
        var newPasswordText by remember { mutableStateOf("") }
        var confirmPasswordText by remember { mutableStateOf("") }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            ConnectionChip(
                deviceName = connectedDeviceName ?: "Connected",
                connected = connected
            )

            SectionCard("Security Action Required") {
                Text(
                    "Default passcode detected. Choose a new username and password to secure your bike.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = newUsernameText,
                    onValueChange = { newUsernameText = it },
                    label = { Text("New Username (3-16 chars)") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = newPasswordText,
                    onValueChange = { newPasswordText = it },
                    label = { Text("New Password (8+ chars)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = confirmPasswordText,
                    onValueChange = { confirmPasswordText = it },
                    label = { Text("Confirm New Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Button(
                    onClick = { changeCredentials(newUsernameText, newPasswordText, confirmPasswordText) },
                    enabled = !isBusyState,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = BrandRed)
                ) {
                    Text("Save Credentials & Continue", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    // --- Page 5: Registered Cards Screen ---
    @Composable
    private fun RegisteredCardsScreen() {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        "NFC CARDS",
                        style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.2.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text("${cardsState.size} / 20 Registered", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Button(
                    onClick = { beginEnrollment() },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = BrandRed)
                ) {
                    Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Enroll Card")
                }
            }

            if (cardsState.isEmpty()) {
                SectionCard("Registered Cards") {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)
                    ) {
                        Icon(Icons.Default.CreditCard, null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("No NFC tags registered yet", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("Enroll your first tag to create the master key.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    }
                }
            } else {
                val masterCount = cardsState.count { it.isMaster }
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(cardsState) { card ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Icon(Icons.Default.Nfc, null, tint = BrandRed, modifier = Modifier.size(24.dp))
                                        Text(formatUid(card.uid), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                    }
                                    if (card.isMaster) {
                                        Surface(
                                            color = BrandRedSoft,
                                            shape = RoundedCornerShape(50)
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Icon(Icons.Default.VerifiedUser, null, tint = BrandRed, modifier = Modifier.size(14.dp))
                                                Text("MASTER", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = BrandRed)
                                            }
                                        }
                                    }
                                }

                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    val masterButtonText = if (card.isMaster) "Demote Master" else "Make Master"
                                    OutlinedButton(
                                        onClick = {
                                            if (!card.isMaster && masterCount >= MAX_MASTER_CARDS) {
                                                showMessage("At most two master cards are allowed.")
                                            } else if (card.isMaster && masterCount <= 1) {
                                                showMessage("Add another master before demoting the only master.")
                                            } else {
                                                updateMaster(card, !card.isMaster)
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                    ) {
                                        Text(masterButtonText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                                    }

                                    OutlinedButton(
                                        onClick = {
                                            if (card.isMaster && masterCount <= 1) {
                                                showMessage("Add another master before removing the only master.")
                                            } else if (card.isMaster) {
                                                cardPendingRemoval = card
                                                showMasterAuthDialog = true
                                            } else {
                                                removeCard(card, null, null)
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, BrandRed.copy(alpha = 0.5f))
                                    ) {
                                        Icon(Icons.Default.Delete, null, tint = BrandRed, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Delete", style = MaterialTheme.typography.bodySmall, color = BrandRed)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // --- Page 6: Add New Card Screen (Enrollment) ---
    @Composable
    private fun EnrollCardScreen() {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            ConnectionChip(
                deviceName = connectedDeviceName ?: "Connected",
                connected = connected
            )

            Spacer(Modifier.height(16.dp))

            SectionCard("Enroll New NFC Card") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Box(
                        Modifier.size(80.dp).clip(CircleShape).background(BrandRedSoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.Nfc, null, tint = BrandRed, modifier = Modifier.size(44.dp))
                    }
                    Text("${enrollmentSecondsLeft}s", style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold, color = BrandRed)
                    Text(
                        "Hold tag close to the NFC antenna...",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )

                    OutlinedButton(
                        onClick = { cancelEnrollment() },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, BrandRed),
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Text("Cancel Enrollment", color = BrandRed, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    // Master Removal Re-authentication Modal Dialog
    @Composable
    private fun MasterRemovalAuthDialog(
        card: CardRecord,
        onDismiss: () -> Unit,
        onConfirm: (String, CharArray) -> Unit
    ) {
        var username by remember { mutableStateOf(currentUsername) }
        var password by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Confirm Master Removal") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Re-enter password to remove master tag (${formatUid(card.uid)}).")
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("Username") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp)
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(14.dp)
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { onConfirm(username, password.toCharArray()) },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = BrandRed)
                ) {
                    Text("Confirm")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            }
        )
    }

    // --- Bluetooth & Controller Backend Methods ---
    private fun refreshBondedDevices() {
        if (!hasBluetoothPermission()) return
        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) {
            connectionStatusText = "Bluetooth is turned off."
            return
        }
        try {
            val list = adapter.bondedDevices.sortedBy { it.name?.lowercase().orEmpty() }
            bondedDevicesState.clear()
            bondedDevicesState.addAll(list)

            val espIndex = list.indexOfFirst { device ->
                val name = try { device.name } catch (_: SecurityException) { null }
                name == ESP32_DEVICE_NAME
            }
            if (espIndex >= 0) {
                selectedDeviceIndexState = espIndex
            } else if (list.isNotEmpty()) {
                selectedDeviceIndexState = 0
            }

            connectionStatusText = if (list.isEmpty()) {
                "Pair honda-beat-secure-BT in Bluetooth settings first."
            } else {
                "${list.size} paired device(s) found."
            }
        } catch (_: SecurityException) {
            showMessage("Bluetooth permission missing.")
        }
    }

    private fun connectSelectedDevice(device: BluetoothDevice) {
        if (!hasBluetoothPermission()) return
        closeConnection()
        authenticated = false
        val deviceName = try { device.name } catch (_: SecurityException) { null } ?: device.address
        connectionStatusText = "Connecting to $deviceName..."

        val newClient = BluetoothSppClient(
            onEvent = { event -> mainHandler.post { handleEvent(event) } },
            onDisconnected = { mainHandler.post { handleDisconnection() } }
        )
        client = newClient
        worker.execute {
            try {
                try {
                    bluetoothAdapter?.cancelDiscovery()
                } catch (_: SecurityException) {}
                newClient.connect(device)
                connected = true
                oilTrackerRepository.setDeviceScope(device.address)
                tripRepository.setDeviceScope(device.address)
                val hello = newClient.command("HELLO").firstOrNull().orEmpty()
                val deviceFirmware = try {
                    OtaProtocol.parseHelloResponse(hello)
                } catch (_: ProtocolException) {
                    throw IOException("Incompatible firmware response: $hello")
                }
                mainHandler.post {
                    connectedDeviceName = deviceName
                    firmwareVersion = deviceFirmware.firmwareVersion
                    firmwareProtocolVersion = deviceFirmware.protocolVersion
                    connectionStatusText = "Connected to $deviceName"
                    currentScreen = AppScreen.LOGIN
                    showMessage("Connected to $deviceName.")
                }
            } catch (exception: Exception) {
                newClient.close()
                connected = false
                if (client === newClient) client = null
                mainHandler.post {
                    connectionStatusText = "Connection failed."
                    showMessage(connectionError(exception))
                }
            }
        }
    }

    private fun login(username: String, passwordText: String) {
        if (!connected) {
            showMessage("Connect to controller first, or use Sign In Offline.")
            return
        }
        val password = passwordText.toCharArray()
        if (username.isBlank() || password.isEmpty()) {
            password.fill('\u0000')
            showMessage("Enter username and password.")
            return
        }
        isBusyState = true
        worker.execute {
            try {
                val authResponse = authenticate(username, password)
                password.fill('\u0000')
                mainHandler.post {
                    isBusyState = false
                    currentUsername = username
                    authenticated = authResponse == "OK AUTH AUTHED" || authResponse == "OK AUTH LIMITED"
                    when (authResponse) {
                        "OK AUTH LIMITED" -> {
                            mustChangePassword = true
                            currentScreen = AppScreen.CHANGE_CREDENTIALS
                            showMessage("Default passcode detected. Change password to continue.")
                        }
                        "OK AUTH AUTHED" -> {
                            mustChangePassword = false
                            isOfflineMode = false
                            cacheCredentialsLocally(username, passwordText)
                            currentScreen = AppScreen.HOME_RELAY
                            refreshController()
                        }
                        else -> showMessage(responseMessage(authResponse))
                    }
                }
            } catch (exception: Exception) {
                password.fill('\u0000')
                mainHandler.post {
                    isBusyState = false
                    showMessage(connectionError(exception))
                }
            }
        }
    }

    private fun loginOffline(username: String, passwordText: String) {
        val deviceScope = selectedDeviceAddress ?: "global"
        val prefs = getSharedPreferences("auth_cache_$deviceScope", MODE_PRIVATE)
        val cachedHashHex = prefs.getString("cached_hash", null)
        val cachedSaltHex = prefs.getString("cached_salt", null)
        val cachedUser = prefs.getString("cached_user", "admin")

        val password = passwordText.toCharArray()
        try {
            if (cachedHashHex != null && cachedSaltHex != null) {
                val salt = with(FirmwareAuthentication) { cachedSaltHex.fromHex() }
                val expectedHash = with(FirmwareAuthentication) { cachedHashHex.fromHex() }
                val actualHash = FirmwareAuthentication.deriveVerifier(password, salt, 10000)
                try {
                    if (username == cachedUser && actualHash.contentEquals(expectedHash)) {
                        authenticated = true
                        isOfflineMode = true
                        currentUsername = username
                        currentScreen = AppScreen.HOME_RELAY
                        showMessage("Signed in (Offline Mode).")
                    } else {
                        showMessage("Incorrect username or password.")
                    }
                } finally {
                    actualHash.fill(0)
                }
            } else {
                if (username == "admin" && passwordText == "admin") {
                    authenticated = true
                    isOfflineMode = true
                    currentUsername = "admin"
                    currentScreen = AppScreen.HOME_RELAY
                    showMessage("Signed in (Offline Mode). Connect via Bluetooth when near your bike.")
                } else {
                    showMessage("Incorrect username or password. Connect via Bluetooth to sync credentials.")
                }
            }
        } finally {
            password.fill('\u0000')
        }
    }

    private fun cacheCredentialsLocally(username: String, passwordText: String) {
        val deviceScope = selectedDeviceAddress ?: "global"
        val prefs = getSharedPreferences("auth_cache_$deviceScope", MODE_PRIVATE)
        val salt = FirmwareAuthentication.randomSalt()
        val hash = FirmwareAuthentication.deriveVerifier(passwordText.toCharArray(), salt, 10000)
        try {
            prefs.edit()
                .putString("cached_user", username)
                .putString("cached_salt", FirmwareAuthentication.toHex(salt))
                .putString("cached_hash", FirmwareAuthentication.toHex(hash))
                .apply()
        } finally {
            hash.fill(0)
        }
    }

    private fun changeCredentials(newUsername: String, newPasswordText: String, confirmPasswordText: String) {
        if (!connected || !mustChangePassword) return
        val newPassword = newPasswordText.toCharArray()
        val confirmation = confirmPasswordText.toCharArray()

        if (!newUsername.matches(Regex("[A-Za-z0-9_.-]{3,16}"))) {
            newPassword.fill('\u0000')
            confirmation.fill('\u0000')
            showMessage("Username must be 3-16 letters, numbers or underscores.")
            return
        }
        if (newPassword.size < 8 || newPassword.concatToString() == "admin") {
            newPassword.fill('\u0000')
            confirmation.fill('\u0000')
            showMessage("Password must be 8+ characters and not admin.")
            return
        }
        if (!newPassword.contentEquals(confirmation)) {
            newPassword.fill('\u0000')
            confirmation.fill('\u0000')
            showMessage("Passwords do not match.")
            return
        }
        confirmation.fill('\u0000')

        isBusyState = true
        worker.execute {
            try {
                val challenge = requestChallenge()
                val salt = FirmwareAuthentication.randomSalt()
                val actualVerifier = FirmwareAuthentication.deriveVerifier(newPassword, salt, challenge.iterations)
                try {
                    val oldVerifier = FirmwareAuthentication.deriveVerifier("admin".toCharArray(), challenge.salt, challenge.iterations)
                    val reauthProof = try {
                        FirmwareAuthentication.proof(oldVerifier, challenge.nonce, currentUsername, "REAUTH")
                    } finally {
                        oldVerifier.fill(0)
                    }
                    val reauth = client!!.command("REAUTH $currentUsername $reauthProof").first()
                    if (reauth != "OK REAUTH 60") throw ProtocolException(reauth)
                    val setCredential = client!!.command(
                        "SETCRED $newUsername ${FirmwareAuthentication.toHex(salt)} " +
                            FirmwareAuthentication.toHex(actualVerifier)
                    ).first()
                    if (setCredential != "OK SETCRED") throw ProtocolException(setCredential)
                } finally {
                    actualVerifier.fill(0)
                    salt.fill(0)
                }
                mainHandler.post {
                    isBusyState = false
                    currentUsername = newUsername
                    mustChangePassword = false
                    authenticated = true
                    currentScreen = AppScreen.HOME_RELAY
                    showMessage("Credentials changed successfully.")
                    refreshController()
                }
            } catch (exception: Exception) {
                newPassword.fill('\u0000')
                mainHandler.post {
                    isBusyState = false
                    showMessage(if (exception is ProtocolException) responseMessage(exception.response) else connectionError(exception))
                }
            } finally {
                newPassword.fill('\u0000')
            }
        }
    }

    private fun onOtaFileSelected(uri: Uri) {
        val fileName = queryDisplayName(uri)
        if (!fileName.endsWith(".bin", ignoreCase = true)) {
            showMessage("Choose a compiled .bin firmware file.")
            return
        }
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            showMessage("The selected firmware file is no longer available. Choose it again.")
            return
        }
        pendingOtaUri = uri
        pendingOtaName = fileName
    }

    private fun queryDisplayName(uri: Uri): String =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index)?.takeIf { it.isNotBlank() }
                    ?.let { return@use it }
            }
            "firmware.bin"
        } ?: "firmware.bin"

    private fun checkOtaPermissionAndStart(uri: Uri) {
        if (!authenticated || mustChangePassword || !connected || client == null) {
            setOtaState(OtaStage.FAILURE, 0, "Sign in to the controller before starting a firmware update.")
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && !Settings.System.canWrite(this)) {
            otaSettingsUri = uri
            otaSettingsLauncher.launch(
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))
            )
            return
        }
        val missing = if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) {
                arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            } else {
                emptyArray()
            }
        } else if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        } else {
            emptyArray()
        }
        if (missing.isNotEmpty()) {
            otaPermissionUri = uri
            otaPermissionLauncher.launch(missing)
        } else {
            startOtaCommand(uri)
        }
    }

    private fun startOtaCommand(uri: Uri) {
        if (!authenticated || mustChangePassword || !connected) return
        val activeClient = client ?: return
        val fileName = queryDisplayName(uri)
        otaSessionActive = true
        stopAutoRefresh()
        setOtaState(OtaStage.CONNECTING, 0, "Requesting the protected update network.")
        otaCommandTask = worker.submit {
            try {
                val response = activeClient.command("OTA_UPDATE").firstOrNull().orEmpty()
                val credentials = OtaProtocol.parseOtaResponse(response)
                mainHandler.post {
                    if (otaUiState?.stage == OtaStage.FAILURE) return@post
                    connected = false
                    authenticated = false
                    activeClient.close()
                    if (client === activeClient) client = null
                    val uploader = OtaNetworkUploader(
                        context = this,
                        executor = otaWorker,
                        onStage = { stage, progress, message ->
                            mainHandler.post { setOtaState(stage, progress, message, fileName) }
                        },
                    )
                    otaUploader = uploader
                    uploader.start(uri, credentials)
                }
            } catch (exception: Exception) {
                mainHandler.post {
                    if (otaUiState?.stage == OtaStage.CANCELLED) return@post
                    otaSessionActive = false
                    val message = if (exception is ProtocolException) {
                        responseMessage(exception.response)
                    } else {
                        authenticated = false
                        connected = false
                        if (client === activeClient) {
                            activeClient.close()
                            client = null
                        }
                        "Could not start OTA. The controller may have disconnected before confirming the update network."
                    }
                    setOtaState(OtaStage.FAILURE, 0, message, fileName)
                }
            }
        }
    }

    private fun setOtaState(
        stage: OtaStage,
        progress: Int,
        message: String?,
        fileName: String = pendingOtaName,
    ) {
        if (!OtaTransitions.allows(otaUiState?.stage, stage)) return
        otaUiState = OtaUiState(stage, progress, fileName, message)
        if (stage == OtaStage.SUCCESS || stage == OtaStage.FAILURE || stage == OtaStage.CANCELLED) {
            otaSessionActive = false
            otaUploader = null
        }
    }

    private fun cancelOta() {
        otaCommandTask?.cancel(true)
        otaUploader?.cancel()
        otaUploader = null
        if (otaSessionActive && connected) closeConnection()
        setOtaState(
            OtaStage.CANCELLED,
            0,
            "The transfer was stopped. The controller may stay in update mode until its OTA timeout expires.",
        )
    }

    private fun refreshController(silent: Boolean = false) {
        if (!authenticated || !connected) return
        if (!silent) isBusyState = true
        worker.execute {
            try {
                val statusLines = client!!.command("STATUS")
                val listLines = client!!.command("LIST", listResponse = true)
                val odoLines = try { client!!.command("GETODO") } catch (_: Exception) { null }
                if (statusLines.firstOrNull()?.startsWith("ERR ") == true) throw ProtocolException(statusLines.first())
                if (listLines.firstOrNull()?.startsWith("ERR ") == true) throw ProtocolException(listLines.first())
                val parsedCards = parseCardList(listLines)
                val status = statusLines.firstOrNull().orEmpty()
                val odoValue = odoLines?.firstOrNull()?.let { OilCalculator.parseOdometerResponse(it) }

                mainHandler.post {
                    if (!silent) isBusyState = false
                    updateStatusMetrics(status)
                    if (odoValue != null && odoValue >= 0) {
                        oilTrackerRepository.currentOdometerKm = odoValue
                    }
                    cardsState.clear()
                    cardsState.addAll(parsedCards)
                    startAutoRefresh()
                }
            } catch (exception: Exception) {
                mainHandler.post {
                    if (!silent) {
                        isBusyState = false
                        showMessage(if (exception is ProtocolException) responseMessage(exception.response) else connectionError(exception))
                    }
                }
            }
        }
    }

    private fun updateOdometerOnEsp32(newKm: Int) {
        if (!authenticated || !connected) return
        worker.execute {
            try {
                client?.command("SETODO $newKm")
            } catch (_: Exception) {}
        }
    }

    private fun turnOnRelay() {
        if (!authenticated || !connected) return
        isBusyState = true
        worker.execute {
            try {
                val response = client!!.command("RELAYON").first()
                mainHandler.post {
                    isBusyState = false
                    if (response.startsWith("OK")) {
                        showMessage("Relay turned ON successfully!")
                        refreshController()
                    } else {
                        showMessage(responseMessage(response))
                    }
                }
            } catch (exception: Exception) {
                mainHandler.post {
                    isBusyState = false
                    showMessage(connectionError(exception))
                }
            }
        }
    }

    private fun beginEnrollment() {
        if (!authenticated || !connected) return
        isBusyState = true
        worker.execute {
            try {
                val response = client!!.command("ENROLL").first()
                mainHandler.post {
                    isBusyState = false
                    if (response.startsWith("OK ENROLL")) {
                        enrollmentActive = true
                        enrollmentEndsAt = System.currentTimeMillis() + 15_000
                        currentScreen = AppScreen.ENROLL_CARD
                        updateEnrollmentCountdown()
                    } else {
                        showMessage(responseMessage(response))
                    }
                }
            } catch (exception: Exception) {
                mainHandler.post {
                    isBusyState = false
                    showMessage(connectionError(exception))
                }
            }
        }
    }

    private fun updateEnrollmentCountdown() {
        if (!enrollmentActive) return
        val seconds = (((enrollmentEndsAt - System.currentTimeMillis()).coerceAtLeast(0) + 999) / 1000).toInt()
        enrollmentSecondsLeft = seconds
        if (seconds <= 0) {
            enrollmentActive = false
            currentScreen = AppScreen.REGISTERED_CARDS
            showMessage("Enrollment timed out.")
            return
        }
        mainHandler.postDelayed({ updateEnrollmentCountdown() }, 1000)
    }

    private fun cancelEnrollment() {
        if (!enrollmentActive || !connected) return
        worker.execute {
            try {
                val response = client!!.command("CANCEL").first()
                mainHandler.post {
                    if (response == "OK CANCEL") {
                        enrollmentActive = false
                        currentScreen = AppScreen.REGISTERED_CARDS
                        showMessage("Enrollment cancelled.")
                    } else {
                        showMessage(responseMessage(response))
                    }
                }
            } catch (exception: Exception) {
                mainHandler.post { showMessage(connectionError(exception)) }
            }
        }
    }

    private fun updateMaster(card: CardRecord, makeMaster: Boolean) {
        worker.execute {
            try {
                val response = client!!.command("SETMASTER ${card.uid} ${if (makeMaster) 1 else 0}").first()
                if (response != "OK SETMASTER") throw ProtocolException(response)
                mainHandler.post { refreshController() }
            } catch (exception: Exception) {
                mainHandler.post {
                    showMessage(if (exception is ProtocolException) responseMessage(exception.response) else connectionError(exception))
                }
            }
        }
    }

    private fun removeCard(card: CardRecord, username: String?, password: CharArray?) {
        worker.execute {
            try {
                if (username != null && password != null) {
                    val challenge = requestChallenge()
                    val verifier = FirmwareAuthentication.deriveVerifier(password, challenge.salt, challenge.iterations)
                    val proof = FirmwareAuthentication.proof(verifier, challenge.nonce, username, "REAUTH")
                    verifier.fill(0)
                    val reauth = client!!.command("REAUTH $username $proof").first()
                    if (reauth != "OK REAUTH 60") throw ProtocolException(reauth)
                }
                password?.fill('\u0000')
                val response = client!!.command("REMOVE ${card.uid}").first()
                if (response != "OK REMOVE") throw ProtocolException(response)
                mainHandler.post { refreshController() }
            } catch (exception: Exception) {
                password?.fill('\u0000')
                mainHandler.post {
                    showMessage(if (exception is ProtocolException) responseMessage(exception.response) else connectionError(exception))
                }
            }
        }
    }

    private fun requestChallenge(): Challenge {
        val response = client!!.command("CHALLENGE").first()
        val fields = response.split(' ')
        if (fields.size != 5 || fields[0] != "OK" || fields[1] != "CHALLENGE") {
            throw ProtocolException(response)
        }
        return try {
            Challenge(
                iterations = fields[2].toInt(),
                salt = with(FirmwareAuthentication) { fields[3].fromHex() },
                nonce = with(FirmwareAuthentication) { fields[4].fromHex() }
            )
        } catch (_: IllegalArgumentException) {
            throw ProtocolException("ERR MALFORMED")
        }
    }

    private fun authenticate(username: String, password: CharArray): String {
        val challenge = requestChallenge()
        val verifier = FirmwareAuthentication.deriveVerifier(password, challenge.salt, challenge.iterations)
        return try {
            val proof = FirmwareAuthentication.proof(verifier, challenge.nonce, username, "AUTH")
            client!!.command("AUTH $username $proof").first()
        } finally {
            verifier.fill(0)
        }
    }

    private fun parseCardList(lines: List<String>): List<CardRecord> {
        val header = lines.firstOrNull() ?: throw IOException("Malformed card-list response")
        if (!header.startsWith("OK LIST ") || lines.lastOrNull() != "END LIST") {
            throw IOException("Malformed card-list response")
        }
        val expectedCount = header.removePrefix("OK LIST ").toIntOrNull() ?: throw IOException("Malformed card-list count")
        val parsedCards = lines.drop(1).dropLast(1).map { line ->
            val match = Regex("^CARD ([0-9A-Fa-f]{8}|[0-9A-Fa-f]{14}) MASTER=([01])$").matchEntire(line)
                ?: throw IOException("Malformed card record")
            CardRecord(match.groupValues[1].uppercase(), match.groupValues[2] == "1")
        }
        if (parsedCards.size != expectedCount) throw IOException("Incomplete card-list response")
        return parsedCards
    }

    private fun handleEvent(event: String) {
        when {
            event.startsWith("EVT ENROLL OK ") -> {
                enrollmentActive = false
                showMessage("Tag enrolled: ${formatUid(event.substringAfterLast(' '))}")
                if (currentScreen == AppScreen.ENROLL_CARD) {
                    currentScreen = AppScreen.REGISTERED_CARDS
                }
                refreshController()
            }
            event == "EVT ENROLL DUPLICATE" -> {
                enrollmentActive = false
                if (currentScreen == AppScreen.ENROLL_CARD) {
                    currentScreen = AppScreen.REGISTERED_CARDS
                }
                showMessage("This card is already registered.")
            }
            event == "EVT ENROLL FULL" -> {
                enrollmentActive = false
                if (currentScreen == AppScreen.ENROLL_CARD) {
                    currentScreen = AppScreen.REGISTERED_CARDS
                }
                showMessage("Card list is full (20).")
            }
            event == "EVT ENROLL TIMEOUT" -> {
                enrollmentActive = false
                if (currentScreen == AppScreen.ENROLL_CARD) {
                    currentScreen = AppScreen.REGISTERED_CARDS
                }
                showMessage("Enrollment window timed out.")
            }
            event == "EVT SESSION_END IDLE" -> {
                authenticated = false
                stopAutoRefresh()
                currentScreen = AppScreen.LOGIN
                showMessage("Session expired. Please sign in again.")
            }
            else -> {
                // Any other controller event (e.g. NFC card scanned or relay status updated on hardware)
                refreshController(silent = true)
            }
        }
    }

    private fun handleDisconnection() {
        if (!connected && client == null) return
        connected = false
        if (otaSessionActive) {
            client?.close()
            client = null
            return
        }
        authenticated = false
        firmwareVersion = null
        firmwareProtocolVersion = null
        enrollmentActive = false
        relayActive = false
        stopAutoRefresh()
        mainHandler.removeCallbacks(relayCountdownRunnable)
        client?.close()
        client = null
        currentScreen = AppScreen.DEVICE_SELECT
        showMessage("Controller disconnected.")
    }

    private fun logout() {
        relayActive = false
        stopAutoRefresh()
        mainHandler.removeCallbacks(relayCountdownRunnable)
        val activeClient = client
        if (activeClient != null && connected) {
            worker.execute {
                try {
                    activeClient.command("LOGOUT")
                } catch (_: Exception) {}
                mainHandler.post {
                    authenticated = false
                    currentScreen = AppScreen.LOGIN
                    showMessage("Signed out.")
                }
            }
        }
    }

    private fun closeConnection() {
        connected = false
        authenticated = false
        firmwareVersion = null
        firmwareProtocolVersion = null
        stopAutoRefresh()
        mainHandler.removeCallbacks(relayCountdownRunnable)
        client?.close()
        client = null
    }

    private fun hasBluetoothPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val hasConnect = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        val hasScan = checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        if (hasConnect && hasScan) return true

        val permissions = mutableListOf<String>()
        if (!hasConnect) permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (!hasScan) permissions.add(Manifest.permission.BLUETOOTH_SCAN)

        requestPermissions(permissions.toTypedArray(), BLUETOOTH_PERMISSION_REQUEST)
        return false
    }

    private fun updateStatusMetrics(status: String) {
        if (!status.startsWith("OK STATUS ")) return
        val raw = status.removePrefix("OK STATUS ")

        val nfcValue = Regex("NFC=(\\S+)").find(raw)?.groupValues?.get(1)?.uppercase() ?: ""
        val nfcNotReady = nfcValue.isEmpty() ||
            nfcValue in listOf("0", "FAULT", "ERR", "ERROR", "NOT_READY", "OFF", "FALSE") ||
            nfcValue.startsWith("0") || nfcValue.contains("FAULT") || nfcValue.contains("ERR")
        val nfcReady = !nfcNotReady

        val cardsCount = Regex("CARDS=(\\d+)").find(raw)?.groupValues?.get(1) ?: "0"
        val mastersCount = Regex("MASTERS=(\\d+)").find(raw)?.groupValues?.get(1) ?: "0"
        val armedMs = Regex("ARMED_MS=(\\d+)").find(raw)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val relayOn = raw.contains("RELAY=1") || raw.contains("RELAY=ON") || raw.contains("RELAY=TRUE") || raw.contains("RELAY=ACTIVE") || raw.contains("RELAY=ARMED") || raw.contains("RELAY=HIGH")

        nfcReaderStatus = if (nfcReady) "🟢 Ready" else "🔴 Not Ready ($nfcValue)"
        cardsCountText = cardsCount
        mastersCountText = mastersCount

        mainHandler.removeCallbacks(relayCountdownRunnable)
        if (relayOn || armedMs > 0) {
            relayActive = true
            relayEndsAt = System.currentTimeMillis() + if (armedMs > 0) armedMs.toLong() else 10000L
            relayCountdownRunnable.run()
        } else {
            relayActive = false
            relaySecondsLeft = 0
            relayStatusText = "Ready to arm ignition"
        }
    }

    private fun responseMessage(response: String): String {
        val code = response.substringAfter("ERR ", response)
        return when {
            code.startsWith("BAD_CREDENTIALS") -> "Incorrect username or password."
            code.startsWith("LOCKED") -> "Too many attempts. Wait before trying again."
            code.startsWith("MUST_CHANGE") -> "Change default passcode before continuing."
            code.startsWith("REAUTH_REQUIRED") -> "Re-enter passcode and retry."
            code.startsWith("DEFAULT_CREDENTIAL") -> "Choose a password other than admin."
            code.startsWith("DUPLICATE") -> "This card is already registered."
            code.startsWith("FULL") -> "The card list is full (20)."
            code.startsWith("MASTER_LIMIT") -> "At most two master cards are allowed."
            code.startsWith("LAST_MASTER") -> "Add another master before removing this one."
            code.startsWith("NOT_FOUND") -> "Card not found. Refresh list."
            code.startsWith("NFC_NOT_READY") || code.startsWith("NFC_FAULT") -> "NFC reader not responding."
            code.startsWith("STORAGE") -> "Controller could not save change."
            code.startsWith("UNAUTH") -> "Session expired. Sign in again."
            code.startsWith("BAD_ARG") -> "Value rejected by controller."
            else -> "Controller error: $response"
        }
    }

    private fun connectionError(exception: Exception): String = when (exception) {
        is ProtocolException -> responseMessage(exception.response)
        else -> exception.message?.takeIf { it.isNotBlank() }
            ?.let { "Bluetooth error: $it" }
            ?: "Cannot connect. Ensure ignition is ON and device is paired."
    }

    private fun formatUid(uid: String): String =
        uid.uppercase().chunked(2).joinToString(":")

    private fun showMessage(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private data class Challenge(
        val iterations: Int,
        val salt: ByteArray,
        val nonce: ByteArray
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as Challenge

            if (iterations != other.iterations) return false
            if (!salt.contentEquals(other.salt)) return false
            if (!nonce.contentEquals(other.nonce)) return false

            return true
        }

        override fun hashCode(): Int {
            var result = iterations
            result = 31 * result + salt.contentHashCode()
            result = 31 * result + nonce.contentHashCode()
            return result
        }
    }


    companion object {
        private const val ESP32_DEVICE_NAME = "honda-beat-secure-BT"
        private const val BLUETOOTH_PERMISSION_REQUEST = 1001
        private const val MAX_MASTER_CARDS = 2
    }
}

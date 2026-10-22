package com.bikenfc.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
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

private val BrandRed = Color(0xFFD32F2F)
private val BrandRedSoft = Color(0xFFFFEBEE)
private val Ok = Color(0xFF2E7D32)
private val OkSoft = Color(0xFFE8F5E9)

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
    Cards("NFC cards", Icons.Default.CreditCard),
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
                        Text("Sign In", fontWeight = FontWeight.SemiBold)
                    }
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
    ENROLL_CARD
}

class MainActivity : ComponentActivity() {
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var client: BluetoothSppClient? = null
    private var connected = false
    private var authenticated = false
    private var mustChangePassword = false
    private var currentUsername = ""
    private var enrollmentActive = false
    private var enrollmentEndsAt = 0L
    private var relayActive = false
    private var relayEndsAt = 0L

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
        bluetoothAdapter = getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
        refreshBondedDevices()

        setContent {
            BeatSecureTheme {
                HondaBeatApp()
            }
        }
    }

    override fun onDestroy() {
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
        val selectedTab = if (currentScreen == AppScreen.REGISTERED_CARDS) BeatTab.Cards else BeatTab.Relay

        Scaffold(
            bottomBar = {
                if (currentScreen == AppScreen.HOME_RELAY || currentScreen == AppScreen.REGISTERED_CARDS) {
                    BeatBottomBar(selected = selectedTab) { tab ->
                        currentScreen = when (tab) {
                            BeatTab.Relay -> AppScreen.HOME_RELAY
                            BeatTab.Cards -> AppScreen.REGISTERED_CARDS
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
                    Text("Connect to Controller", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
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
                val hello = newClient.command("HELLO").firstOrNull().orEmpty()
                if (!hello.startsWith("OK HELLO 1 ")) {
                    throw IOException("Incompatible firmware response: $hello")
                }
                mainHandler.post {
                    connectedDeviceName = deviceName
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
            showMessage("Connect to controller first.")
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

    private fun refreshController(silent: Boolean = false) {
        if (!authenticated || !connected) return
        if (!silent) isBusyState = true
        worker.execute {
            try {
                val statusLines = client!!.command("STATUS")
                val listLines = client!!.command("LIST", listResponse = true)
                if (statusLines.firstOrNull()?.startsWith("ERR ") == true) throw ProtocolException(statusLines.first())
                if (listLines.firstOrNull()?.startsWith("ERR ") == true) throw ProtocolException(listLines.first())
                val parsedCards = parseCardList(listLines)
                val status = statusLines.firstOrNull().orEmpty()
                mainHandler.post {
                    if (!silent) isBusyState = false
                    updateStatusMetrics(status)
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
        authenticated = false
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

    private class ProtocolException(val response: String) : IOException(response)

    companion object {
        private const val ESP32_DEVICE_NAME = "honda-beat-secure-BT"
        private const val BLUETOOTH_PERMISSION_REQUEST = 1001
        private const val MAX_MASTER_CARDS = 2
    }
}

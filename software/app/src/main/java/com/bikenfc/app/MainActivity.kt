package com.bikenfc.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

// Color Palette Definition - Honda Racing Red Light Theme
private val HondaRed = Color(0xFFD32F2F)
private val SoftRedTint = Color(0xFFFFEBEE)
private val OffWhiteBg = Color(0xFFFAFAFA)
private val SurfaceWhite = Color(0xFFFFFFFF)
private val BorderGray = Color(0xFFE0E0E0)
private val TextPrimary = Color(0xFF212121)
private val TextSecondary = Color(0xFF757575)
private val EmeraldGreen = Color(0xFF2E7D32)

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

    private var bluetoothAdapter: android.bluetooth.BluetoothAdapter? = null
    private var client: BluetoothSppClient? = null
    private var connected = false
    private var authenticated = false
    private var mustChangePassword = false
    private var currentUsername = ""
    private var enrollmentActive = false
    private var enrollmentEndsAt = 0L
    private var relayActive = false
    private var relayEndsAt = 0L

    // Compose Reactive State Variables
    private var currentScreen by mutableStateOf(AppScreen.DEVICE_SELECT)
    private var connectionStatusText by mutableStateOf("Disconnected")
    private var connectedDeviceName by mutableStateOf<String?>(null)
    private var selectedDeviceIndexState by mutableIntStateOf(0)
    private val bondedDevicesState = mutableStateListOf<android.bluetooth.BluetoothDevice>()
    private val cardsState = mutableStateListOf<CardRecord>()

    private var nfcReaderStatus by mutableStateOf("Waiting...")
    private var cardsCountText by mutableStateOf("0")
    private var mastersCountText by mutableStateOf("0")
    private var relayStatusText by mutableStateOf("Ready to arm ignition")
    private var relaySecondsLeft by mutableIntStateOf(0)
    private var enrollmentSecondsLeft by mutableIntStateOf(30)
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        bluetoothAdapter = getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
        refreshBondedDevices()

        setContent {
            HondaBeatTheme {
                HondaBeatApp()
            }
        }
    }

    override fun onDestroy() {
        closeConnection()
        worker.shutdownNow()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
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
    private fun HondaBeatTheme(content: @Composable () -> Unit) {
        val colorScheme = lightColorScheme(
            primary = HondaRed,
            onPrimary = Color.White,
            primaryContainer = SoftRedTint,
            onPrimaryContainer = HondaRed,
            background = OffWhiteBg,
            onBackground = TextPrimary,
            surface = SurfaceWhite,
            onSurface = TextPrimary,
            outline = BorderGray
        )
        MaterialTheme(colorScheme = colorScheme, content = content)
    }

    @Composable
    private fun HondaBeatApp() {
        Scaffold(
            bottomBar = {
                if (currentScreen == AppScreen.HOME_RELAY || currentScreen == AppScreen.REGISTERED_CARDS) {
                    BottomNavBar(currentScreen = currentScreen) { screen ->
                        currentScreen = screen
                    }
                }
            }
        ) { paddingValues ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(OffWhiteBg)
                    .padding(paddingValues)
            ) {
                when (currentScreen) {
                    AppScreen.DEVICE_SELECT -> DeviceSelectScreen()
                    AppScreen.LOGIN -> LoginScreen()
                    AppScreen.CHANGE_CREDENTIALS -> ChangeCredentialsScreen()
                    AppScreen.HOME_RELAY -> HomeRelayScreen()
                    AppScreen.REGISTERED_CARDS -> RegisteredCardsScreen()
                    AppScreen.ENROLL_CARD -> EnrollCardScreen()
                }

                // Master Removal Credential Re-authentication Modal Dialog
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
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Honda Beat Secure", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = HondaRed)
            Text("Pair and connect to your bike's ESP32 controller.", fontSize = 14.sp, color = TextSecondary)

            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceWhite),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderGray),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("PAIRED BLUETOOTH DEVICES", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = TextSecondary)
                    Text(connectionStatusText, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextPrimary)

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
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = SurfaceWhite,
                                unfocusedContainerColor = SurfaceWhite,
                                focusedBorderColor = HondaRed,
                                unfocusedBorderColor = BorderGray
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

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { refreshBondedDevices() },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Refresh List", color = TextPrimary)
                        }
                        OutlinedButton(
                            onClick = {
                                startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("BT Settings", color = TextPrimary)
                        }
                    }
                }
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
                    .height(50.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = HondaRed)
            ) {
                Text("Connect to Controller", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
    }

    // --- Page 2: Login Screen ---
    @Composable
    private fun LoginScreen() {
        var usernameText by remember { mutableStateOf("") }
        var passwordText by remember { mutableStateOf("") }
        var passwordVisible by remember { mutableStateOf(false) }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            AssistChip(
                onClick = {},
                label = { Text("🟢 ${connectedDeviceName ?: "Connected"}", color = HondaRed) },
                colors = AssistChipDefaults.assistChipColors(containerColor = SoftRedTint)
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("🛡️", fontSize = 48.sp)
                Text("Honda Beat Secure", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                Text("Sign in to manage ignition & NFC cards", fontSize = 14.sp, color = TextSecondary)
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceWhite),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderGray),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("ACCOUNT CREDENTIALS", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = TextSecondary)

                    OutlinedTextField(
                        value = usernameText,
                        onValueChange = { usernameText = it },
                        label = { Text("Username") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = HondaRed,
                            unfocusedBorderColor = BorderGray
                        )
                    )

                    OutlinedTextField(
                        value = passwordText,
                        onValueChange = { passwordText = it },
                        label = { Text("Password") },
                        singleLine = true,
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Text(if (passwordVisible) "👁️" else "🙈")
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = HondaRed,
                            unfocusedBorderColor = BorderGray
                        )
                    )

                    Button(
                        onClick = { login(usernameText, passwordText) },
                        enabled = !isBusyState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = HondaRed)
                    ) {
                        Text("Sign In", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            OutlinedButton(
                onClick = {
                    closeConnection()
                    currentScreen = AppScreen.DEVICE_SELECT
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Disconnect / Change Device", color = TextPrimary)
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
            Text("Security Action Required", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = HondaRed)
            Text(
                "Default passcode detected. Choose a new username and password to secure your bike.",
                fontSize = 14.sp,
                color = TextSecondary
            )

            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceWhite),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderGray),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = newUsernameText,
                        onValueChange = { newUsernameText = it },
                        label = { Text("New Username (3-16 chars)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = newPasswordText,
                        onValueChange = { newPasswordText = it },
                        label = { Text("New Password (8+ chars)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = confirmPasswordText,
                        onValueChange = { confirmPasswordText = it },
                        label = { Text("Confirm New Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Button(
                        onClick = { changeCredentials(newUsernameText, newPasswordText, confirmPasswordText) },
                        enabled = !isBusyState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = HondaRed)
                    ) {
                        Text("Save Credentials & Continue", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    // --- Page 4: Home / Relay Control Screen ---
    @Composable
    private fun HomeRelayScreen() {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                AssistChip(
                    onClick = {},
                    label = { Text("🟢 ${connectedDeviceName ?: "Connected"}", color = HondaRed) },
                    colors = AssistChipDefaults.assistChipColors(containerColor = SoftRedTint)
                )
                OutlinedButton(onClick = { logout() }, shape = RoundedCornerShape(10.dp)) {
                    Text("Log Out", color = TextPrimary)
                }
            }

            // Hero Power Button Centerpiece
            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceWhite),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderGray),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("IGNITION CONTROL", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = TextSecondary)

                    val buttonColor = if (relayActive || relaySecondsLeft > 0) EmeraldGreen else HondaRed

                    Button(
                        onClick = { turnOnRelay() },
                        enabled = !isBusyState,
                        modifier = Modifier.size(160.dp),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = buttonColor)
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("⚡", fontSize = 28.sp)
                            Text("TURN ON", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Text("RELAY", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Text(
                        text = relayStatusText,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (relayActive || relaySecondsLeft > 0) EmeraldGreen else TextPrimary,
                        textAlign = TextAlign.Center
                    )
                }
            }

            // Metrics Summary Card
            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceWhite),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderGray),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("SYSTEM STATUS", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = TextSecondary)
                    Text("NFC Reader: $nfcReaderStatus", fontSize = 14.sp, color = TextPrimary)
                    Text("Registered Cards: $cardsCountText / 20", fontSize = 14.sp, color = TextPrimary)
                    Text("Master Cards: $mastersCountText / 2", fontSize = 14.sp, color = TextPrimary)

                    Spacer(modifier = Modifier.height(4.dp))
                    OutlinedButton(
                        onClick = { refreshController() },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Refresh Status", color = TextPrimary)
                    }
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
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("NFC Cards", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                Button(
                    onClick = { beginEnrollment() },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = HondaRed)
                ) {
                    Text("+ Enroll Card")
                }
            }

            if (cardsState.isEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = SurfaceWhite),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BorderGray),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("No NFC tags registered yet.", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text("Enroll your first tag to create the master key.", fontSize = 12.sp, color = TextSecondary)
                    }
                }
            } else {
                val masterCount = cardsState.count { it.isMaster }
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(cardsState) { card ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = SurfaceWhite),
                            border = androidx.compose.foundation.BorderStroke(1.dp, BorderGray),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(formatUid(card.uid), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                                    if (card.isMaster) {
                                        AssistChip(
                                            onClick = {},
                                            label = { Text("MASTER", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = HondaRed) },
                                            colors = AssistChipDefaults.assistChipColors(containerColor = SoftRedTint)
                                        )
                                    }
                                }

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
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Text(masterButtonText, fontSize = 12.sp, color = TextPrimary)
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
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Text("Delete", fontSize = 12.sp, color = HondaRed)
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
            Text("Enroll New NFC Card", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
            Text("Tap a new card against your bike's reader.", fontSize = 14.sp, color = TextSecondary)

            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceWhite),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderGray),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text("🎴", fontSize = 56.sp)
                    Text("${enrollmentSecondsLeft}s", fontSize = 36.sp, fontWeight = FontWeight.Bold, color = HondaRed)
                    Text(
                        "Hold tag close to the NFC antenna...",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        textAlign = TextAlign.Center
                    )

                    OutlinedButton(
                        onClick = { cancelEnrollment() },
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Cancel Enrollment", color = HondaRed)
                    }
                }
            }
        }
    }

    // Navigation Bottom Bar
    @Composable
    private fun BottomNavBar(currentScreen: AppScreen, onSelect: (AppScreen) -> Unit) {
        NavigationBar(
            containerColor = SurfaceWhite,
            contentColor = HondaRed
        ) {
            NavigationBarItem(
                selected = currentScreen == AppScreen.HOME_RELAY,
                onClick = { onSelect(AppScreen.HOME_RELAY) },
                icon = { Text("⚡", fontSize = 18.sp) },
                label = { Text("Home / Relay") },
                colors = NavigationBarItemDefaults.colors(indicatorColor = SoftRedTint)
            )
            NavigationBarItem(
                selected = currentScreen == AppScreen.REGISTERED_CARDS,
                onClick = { onSelect(AppScreen.REGISTERED_CARDS) },
                icon = { Text("🎴", fontSize = 18.sp) },
                label = { Text("NFC Cards") },
                colors = NavigationBarItemDefaults.colors(indicatorColor = SoftRedTint)
            )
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
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { onConfirm(username, password.toCharArray()) },
                    colors = ButtonDefaults.buttonColors(containerColor = HondaRed)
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

    private fun connectSelectedDevice(device: android.bluetooth.BluetoothDevice) {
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
                val authResponse = authenticate(username, password, "AUTH")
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

    private fun refreshController() {
        if (!authenticated || !connected) return
        isBusyState = true
        worker.execute {
            try {
                val statusLines = client!!.command("STATUS")
                val listLines = client!!.command("LIST", listResponse = true)
                if (statusLines.firstOrNull()?.startsWith("ERR ") == true) throw ProtocolException(statusLines.first())
                if (listLines.firstOrNull()?.startsWith("ERR ") == true) throw ProtocolException(listLines.first())
                val parsedCards = parseCardList(listLines)
                val status = statusLines.firstOrNull().orEmpty()
                mainHandler.post {
                    isBusyState = false
                    updateStatusMetrics(status)
                    cardsState.clear()
                    cardsState.addAll(parsedCards)
                }
            } catch (exception: Exception) {
                mainHandler.post {
                    isBusyState = false
                    showMessage(if (exception is ProtocolException) responseMessage(exception.response) else connectionError(exception))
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
                    if (response == "OK ENROLL 30") {
                        enrollmentActive = true
                        enrollmentEndsAt = System.currentTimeMillis() + 30_000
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
                if (password != null) password.fill('\u0000')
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

    private fun authenticate(username: String, password: CharArray, purpose: String): String {
        val challenge = requestChallenge()
        val verifier = FirmwareAuthentication.deriveVerifier(password, challenge.salt, challenge.iterations)
        return try {
            val proof = FirmwareAuthentication.proof(verifier, challenge.nonce, username, purpose)
            client!!.command("$purpose $username $proof").first()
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
                currentScreen = AppScreen.LOGIN
                showMessage("Session expired. Please sign in again.")
            }
        }
    }

    private fun handleDisconnection() {
        if (!connected && client == null) return
        connected = false
        authenticated = false
        enrollmentActive = false
        relayActive = false
        mainHandler.removeCallbacks(relayCountdownRunnable)
        client?.close()
        client = null
        currentScreen = AppScreen.DEVICE_SELECT
        showMessage("Controller disconnected.")
    }

    private fun logout() {
        relayActive = false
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
        val relayOn = raw.contains("RELAY=1") || raw.contains("RELAY=ON")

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
    )

    private class ProtocolException(val response: String) : IOException(response)

    companion object {
        private const val ESP32_DEVICE_NAME = "honda-beat-secure-BT"
        private const val BLUETOOTH_PERMISSION_REQUEST = 1001
        private const val MAX_MASTER_CARDS = 2
    }
}

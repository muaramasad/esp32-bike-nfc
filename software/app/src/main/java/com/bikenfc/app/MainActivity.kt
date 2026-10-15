package com.bikenfc.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bondedDevices = mutableListOf<BluetoothDevice>()
    private val cards = mutableListOf<CardRecord>()

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var client: BluetoothSppClient? = null
    private var connected = false
    private var authenticated = false
    private var mustChangePassword = false
    private var currentUsername = ""
    private var enrollmentActive = false
    private var enrollmentEndsAt = 0L

    private lateinit var deviceSpinner: Spinner
    private lateinit var connectionStatus: TextView
    private lateinit var usernameInput: EditText
    private lateinit var passwordInput: EditText
    private lateinit var loginButton: Button
    private lateinit var changeCredentialsPanel: LinearLayout
    private lateinit var newUsernameInput: EditText
    private lateinit var newPasswordInput: EditText
    private lateinit var confirmPasswordInput: EditText
    private lateinit var changeCredentialsButton: Button
    private lateinit var managementPanel: LinearLayout
    private lateinit var controllerStatus: TextView
    private lateinit var enrollmentStatus: TextView
    private lateinit var cardList: LinearLayout
    private lateinit var refreshButton: Button
    private lateinit var enrollButton: Button
    private lateinit var cancelEnrollmentButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        bluetoothAdapter = getSystemService(BluetoothManager::class.java)?.adapter
        buildInterface()
        refreshBondedDevices()
    }

    override fun onDestroy() {
        closeConnection()
        worker.shutdownNow()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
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

    private fun buildInterface() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }
        val scroll = ScrollView(this).apply {
            addView(content)
            isFillViewport = true
        }
        setContentView(scroll)

        content.addView(text("Honda Beat Secure", 24f, true))
        content.addView(text("Pair the ESP32 in Android Bluetooth settings first.", 14f))
        connectionStatus = text("Disconnected", 14f, true)
        content.addView(connectionStatus, spaced())

        deviceSpinner = Spinner(this)
        content.addView(deviceSpinner, spaced())
        val deviceButtons = row()
        deviceButtons.addView(button("Refresh paired devices") { refreshBondedDevices() }, weight())
        deviceButtons.addView(button("Bluetooth settings") {
            startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
        }, weight())
        content.addView(deviceButtons, spaced())
        content.addView(button("Connect") { connectSelectedDevice() }, spaced())

        content.addView(sectionTitle("Login"))
        usernameInput = input("Username")
        passwordInput = input("Password", password = true)
        content.addView(usernameInput, spaced())
        content.addView(passwordInput, spaced())
        loginButton = button("Login") { login() }
        content.addView(loginButton, spaced())

        changeCredentialsPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        changeCredentialsPanel.addView(sectionTitle("Change default credentials"))
        changeCredentialsPanel.addView(text(
            "Choose a new username and password before managing cards. " +
                "The password must contain at least 8 characters and cannot be admin.",
            14f
        ))
        newUsernameInput = input("New username (3-16 characters)")
        newPasswordInput = input("New password (8 or more characters)", password = true)
        confirmPasswordInput = input("Confirm new password", password = true)
        changeCredentialsPanel.addView(newUsernameInput, spaced())
        changeCredentialsPanel.addView(newPasswordInput, spaced())
        changeCredentialsPanel.addView(confirmPasswordInput, spaced())
        changeCredentialsButton = button("Save new credentials") { changeCredentials() }
        changeCredentialsPanel.addView(changeCredentialsButton, spaced())
        content.addView(changeCredentialsPanel, spaced())

        managementPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        managementPanel.addView(sectionTitle("Controller"))
        controllerStatus = text("Not loaded", 14f)
        managementPanel.addView(controllerStatus, spaced())
        val actionButtons = row()
        refreshButton = button("Refresh") { refreshController() }
        enrollButton = button("Enroll card") { beginEnrollment() }
        actionButtons.addView(refreshButton, weight())
        actionButtons.addView(enrollButton, weight())
        managementPanel.addView(actionButtons, spaced())
        cancelEnrollmentButton = button("Cancel enrollment") { cancelEnrollment() }
        cancelEnrollmentButton.visibility = View.GONE
        managementPanel.addView(cancelEnrollmentButton, spaced())
        enrollmentStatus = text("", 14f, true)
        managementPanel.addView(enrollmentStatus, spaced())
        managementPanel.addView(sectionTitle("Registered cards"))
        cardList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        managementPanel.addView(cardList)
        managementPanel.addView(button("Log out") { logout() }, spaced())
        content.addView(managementPanel, spaced())
    }

    private fun refreshBondedDevices() {
        if (!hasBluetoothPermission()) return
        val adapter = bluetoothAdapter
        if (adapter == null) {
            showMessage("This phone does not support Bluetooth.")
            return
        }
        if (!adapter.isEnabled) {
            connectionStatus.text = "Bluetooth is turned off."
            return
        }
        try {
            bondedDevices.clear()
            bondedDevices.addAll(adapter.bondedDevices.sortedBy {
                it.name?.lowercase().orEmpty()
            })
            val labels = bondedDevices.map { device ->
                "${device.name ?: "Unnamed device"}  (${device.address})"
            }
            deviceSpinner.adapter = ArrayAdapter(
                this,
                android.R.layout.simple_spinner_dropdown_item,
                labels.ifEmpty { listOf("No paired Bluetooth devices") }
            )
            if (bondedDevices.isEmpty()) {
                connectionStatus.text =
                    "Pair honda-beat-secure-BT in Android Bluetooth settings first."
            } else {
                val espIndex = bondedDevices.indexOfFirst {
                    it.name == ESP32_DEVICE_NAME
                }
                if (espIndex >= 0) deviceSpinner.setSelection(espIndex)
                connectionStatus.text = "${bondedDevices.size} paired device(s) available."
            }
        } catch (exception: SecurityException) {
            showMessage("Bluetooth permission is missing. Grant it and retry.")
        }
    }

    private fun connectSelectedDevice() {
        if (!hasBluetoothPermission()) return
        val index = deviceSpinner.selectedItemPosition
        if (index !in bondedDevices.indices) {
            showMessage("Pair honda-beat-secure-BT in Android Bluetooth settings first.")
            return
        }
        closeConnection()
        authenticated = false
        val device = bondedDevices[index]
        val deviceName = try { device.name } catch (_: SecurityException) { null } ?: device.address
        connectionStatus.text = "Connecting to $deviceName..."
        val newClient = BluetoothSppClient(
            onEvent = { event -> mainHandler.post { handleEvent(event) } },
            onDisconnected = { mainHandler.post { handleDisconnection() } }
        )
        client = newClient
        worker.execute {
            try {
                try {
                    bluetoothAdapter?.cancelDiscovery()
                } catch (_: SecurityException) {
                    // Ignore if BLUETOOTH_SCAN permission is missing or not granted.
                }
                newClient.connect(device)
                connected = true
                val hello = newClient.command("HELLO").firstOrNull().orEmpty()
                if (!hello.startsWith("OK HELLO 1 ")) {
                    throw IOException("Incompatible firmware response: $hello")
                }
                mainHandler.post {
                    connectionStatus.text = "Connected to $deviceName"
                    showMessage("Connected. Log in to manage registered cards.")
                }
            } catch (exception: Exception) {
                newClient.close()
                connected = false
                if (client === newClient) client = null
                mainHandler.post {
                    connectionStatus.text = "Connection failed."
                    showMessage(connectionError(exception))
                }
            }
        }
    }

    private fun login() {
        if (!connected) {
            showMessage("Connect to the ESP32 first.")
            return
        }
        val username = usernameInput.text.toString().trim()
        val password = passwordInput.text.toString().toCharArray()
        if (username.isEmpty() || password.isEmpty()) {
            password.fill('\u0000')
            showMessage("Enter your username and password.")
            return
        }
        setBusy(true)
        worker.execute {
            try {
                val authResponse = authenticate(username, password, "AUTH")
                password.fill('\u0000')
                mainHandler.post {
                    setBusy(false)
                    currentUsername = username
                    authenticated = authResponse == "OK AUTH AUTHED" ||
                        authResponse == "OK AUTH LIMITED"
                    when (authResponse) {
                        "OK AUTH LIMITED" -> {
                            mustChangePassword = true
                            changeCredentialsPanel.visibility = View.VISIBLE
                            managementPanel.visibility = View.GONE
                            loginButton.isEnabled = false
                            showMessage("Change the default credentials to continue.")
                        }
                        "OK AUTH AUTHED" -> {
                            mustChangePassword = false
                            passwordInput.text.clear()
                            showManagement()
                            refreshController()
                        }
                        else -> showMessage(responseMessage(authResponse))
                    }
                }
            } catch (exception: Exception) {
                password.fill('\u0000')
                mainHandler.post {
                    setBusy(false)
                    showMessage(connectionError(exception))
                }
            }
        }
    }

    private fun changeCredentials() {
        if (!connected || !mustChangePassword) return
        val newUsername = newUsernameInput.text.toString().trim()
        val newPassword = newPasswordInput.text.toString().toCharArray()
        val confirmation = confirmPasswordInput.text.toString().toCharArray()
        if (!newUsername.matches(Regex("[A-Za-z0-9_.-]{3,16}"))) {
            newPassword.fill('\u0000')
            confirmation.fill('\u0000')
            showMessage("Username must be 3-16 letters, numbers, dots, dashes or underscores.")
            return
        }
        if (newPassword.size < 8 || newPassword.concatToString() == "admin") {
            newPassword.fill('\u0000')
            confirmation.fill('\u0000')
            showMessage("Choose a password of at least 8 characters, not admin.")
            return
        }
        if (!newPassword.contentEquals(confirmation)) {
            newPassword.fill('\u0000')
            confirmation.fill('\u0000')
            showMessage("The password confirmation does not match.")
            return
        }
        confirmation.fill('\u0000')
        val oldUsername = currentUsername
        val oldPassword = passwordInput.text.toString().toCharArray()
        if (oldPassword.isEmpty()) {
            newPassword.fill('\u0000')
            showMessage("Log in again before changing credentials.")
            return
        }
        setBusy(true)
        worker.execute {
            try {
                val challenge = requestChallenge()
                val salt = FirmwareAuthentication.randomSalt()
                val actualVerifier = FirmwareAuthentication.deriveVerifier(
                    newPassword, salt, challenge.iterations
                )
                try {
                    val oldVerifier = FirmwareAuthentication.deriveVerifier(
                        oldPassword, challenge.salt, challenge.iterations
                    )
                    val reauthProof = try {
                        FirmwareAuthentication.proof(
                            oldVerifier, challenge.nonce, oldUsername, "REAUTH"
                        )
                    } finally {
                        oldVerifier.fill(0)
                    }
                    val reauth = client!!.command("REAUTH $oldUsername $reauthProof").first()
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
                    setBusy(false)
                    newPasswordInput.text.clear()
                    confirmPasswordInput.text.clear()
                    passwordInput.text.clear()
                    currentUsername = newUsername
                    mustChangePassword = false
                    authenticated = true
                    changeCredentialsPanel.visibility = View.GONE
                    loginButton.isEnabled = true
                    showManagement()
                    showMessage("Credentials changed.")
                    refreshController()
                }
            } catch (exception: Exception) {
                newPassword.fill('\u0000')
                oldPassword.fill('\u0000')
                mainHandler.post {
                    setBusy(false)
                    showMessage(if (exception is ProtocolException) {
                        responseMessage(exception.response)
                    } else connectionError(exception))
                }
            } finally {
                newPassword.fill('\u0000')
                oldPassword.fill('\u0000')
            }
        }
    }

    private fun showManagement() {
        managementPanel.visibility = View.VISIBLE
        changeCredentialsPanel.visibility = View.GONE
        loginButton.isEnabled = false
    }

    private fun refreshController() {
        if (!authenticated || !connected) return
        setBusy(true)
        worker.execute {
            try {
                val statusLines = client!!.command("STATUS")
                val listLines = client!!.command("LIST", listResponse = true)
                if (statusLines.firstOrNull()?.startsWith("ERR ") == true) {
                    throw ProtocolException(statusLines.first())
                }
                if (listLines.firstOrNull()?.startsWith("ERR ") == true) {
                    throw ProtocolException(listLines.first())
                }
                val parsedCards = parseCardList(listLines)
                val status = statusLines.firstOrNull().orEmpty()
                mainHandler.post {
                    setBusy(false)
                    controllerStatus.text = formatStatus(status)
                    cards.clear()
                    cards.addAll(parsedCards)
                    renderCards()
                }
            } catch (exception: Exception) {
                mainHandler.post {
                    setBusy(false)
                    showMessage(if (exception is ProtocolException) {
                        responseMessage(exception.response)
                    } else connectionError(exception))
                }
            }
        }
    }

    private fun beginEnrollment() {
        if (!authenticated || !connected) return
        setBusy(true)
        worker.execute {
            try {
                val response = client!!.command("ENROLL").first()
                mainHandler.post {
                    setBusy(false)
                    if (response == "OK ENROLL 30") {
                        enrollmentActive = true
                        enrollmentEndsAt = System.currentTimeMillis() + 30_000
                        cancelEnrollmentButton.visibility = View.VISIBLE
                        enrollmentStatus.text = "Enrollment active: tap a new card within 30 seconds."
                        updateEnrollmentCountdown()
                    } else {
                        showMessage(responseMessage(response))
                    }
                }
            } catch (exception: Exception) {
                mainHandler.post {
                    setBusy(false)
                    showMessage(connectionError(exception))
                }
            }
        }
    }

    private fun updateEnrollmentCountdown() {
        if (!enrollmentActive) return
        val seconds = ((enrollmentEndsAt - System.currentTimeMillis()).coerceAtLeast(0) + 999) / 1000
        enrollmentStatus.text = "Enrollment active: tap a new card within ${seconds}s."
        if (seconds == 0L) {
            enrollmentActive = false
            cancelEnrollmentButton.visibility = View.GONE
            enrollmentStatus.text = "Waiting for controller timeout..."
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
                        cancelEnrollmentButton.visibility = View.GONE
                        enrollmentStatus.text = "Enrollment cancelled."
                    } else {
                        showMessage(responseMessage(response))
                    }
                }
            } catch (exception: Exception) {
                mainHandler.post { showMessage(connectionError(exception)) }
            }
        }
    }

    private fun renderCards() {
        cardList.removeAllViews()
        val masterCount = cards.count { it.isMaster }
        if (cards.isEmpty()) {
            cardList.addView(text("No cards are registered. Enroll your first card to create the first master.", 14f))
            return
        }
        cards.forEach { card ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(10))
                setBackgroundColor(0xFFF0F0F0.toInt())
            }
            item.addView(text(
                "${formatUid(card.uid)}${if (card.isMaster) "  • MASTER" else ""}",
                16f,
                card.isMaster
            ))
            val actions = row()
            val masterButton = button(if (card.isMaster) "Unset master" else "Make master") {
                if (!card.isMaster && masterCount >= MAX_MASTER_CARDS) {
                    showMessage("At most two master cards are allowed.")
                } else if (card.isMaster && masterCount <= 1) {
                    showMessage("Add another master before demoting the only master.")
                } else {
                    updateMaster(card, !card.isMaster)
                }
            }
            val removeButton = button("Remove") {
                if (card.isMaster && masterCount <= 1) {
                    showMessage("Add another master before removing the only master.")
                } else {
                    confirmRemove(card)
                }
            }
            actions.addView(masterButton, weight())
            actions.addView(removeButton, weight())
            item.addView(actions, spaced())
            cardList.addView(item, spaced())
        }
    }

    private fun updateMaster(card: CardRecord, makeMaster: Boolean) {
        worker.execute {
            try {
                val response = client!!.command(
                    "SETMASTER ${card.uid} ${if (makeMaster) 1 else 0}"
                ).first()
                if (response != "OK SETMASTER") throw ProtocolException(response)
                mainHandler.post { refreshController() }
            } catch (exception: Exception) {
                mainHandler.post {
                    showMessage(if (exception is ProtocolException) {
                        responseMessage(exception.response)
                    } else connectionError(exception))
                }
            }
        }
    }

    private fun confirmRemove(card: CardRecord) {
        AlertDialog.Builder(this)
            .setTitle("Remove card?")
            .setMessage("Remove NFC card ${formatUid(card.uid)} from this controller?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ ->
                if (card.isMaster) promptMasterRemovalCredentials(card)
                else removeCard(card, null, null)
            }
            .show()
    }

    private fun promptMasterRemovalCredentials(card: CardRecord) {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val userField = input("Username")
        userField.setText(currentUsername)
        val passField = input("Password", password = true)
        form.addView(userField, spaced())
        form.addView(passField, spaced())
        AlertDialog.Builder(this)
            .setTitle("Confirm master removal")
            .setMessage("Re-enter your credentials to remove a master card.")
            .setView(form)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Confirm") { _, _ ->
                val username = userField.text.toString().trim()
                val password = passField.text.toString().toCharArray()
                passField.text.clear()
                removeCard(card, username, password)
            }
            .show()
    }

    private fun removeCard(card: CardRecord, username: String?, password: CharArray?) {
        worker.execute {
            try {
                if (username != null && password != null) {
                    val challenge = requestChallenge()
                    val verifier = FirmwareAuthentication.deriveVerifier(
                        password, challenge.salt, challenge.iterations
                    )
                    val proof = FirmwareAuthentication.proof(
                        verifier, challenge.nonce, username, "REAUTH"
                    )
                    verifier.fill(0)
                    val reauth = client!!.command("REAUTH $username $proof").first()
                    if (reauth != "OK REAUTH 60") throw ProtocolException(reauth)
                }
                if (password != null) password.fill('\u0000')
                val response = client!!.command("REMOVE ${card.uid}").first()
                if (response != "OK REMOVE") throw ProtocolException(response)
                mainHandler.post {
                    passphraseClear()
                    refreshController()
                }
            } catch (exception: Exception) {
                password?.fill('\u0000')
                mainHandler.post {
                    passphraseClear()
                    showMessage(if (exception is ProtocolException) {
                        responseMessage(exception.response)
                    } else connectionError(exception))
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
        } catch (exception: IllegalArgumentException) {
            throw ProtocolException("ERR MALFORMED")
        }
    }

    private fun authenticate(username: String, password: CharArray, purpose: String): String {
        val challenge = requestChallenge()
        val verifier = FirmwareAuthentication.deriveVerifier(
            password, challenge.salt, challenge.iterations
        )
        return try {
            val proof = FirmwareAuthentication.proof(
                verifier, challenge.nonce, username, purpose
            )
            client!!.command("$purpose $username $proof").first()
        } finally {
            verifier.fill(0)
        }
    }

    private fun parseCardList(lines: List<String>): List<CardRecord> {
        val header = lines.firstOrNull()
            ?: throw IOException("Malformed card-list response")
        if (!header.startsWith("OK LIST ") || lines.lastOrNull() != "END LIST") {
            throw IOException("Malformed card-list response")
        }
        val expectedCount = header.removePrefix("OK LIST ").toIntOrNull()
            ?: throw IOException("Malformed card-list count")
        val parsedCards = lines.drop(1).dropLast(1).map { line ->
            val match = Regex("^CARD ([0-9A-Fa-f]{8}|[0-9A-Fa-f]{14}) MASTER=([01])$")
                .matchEntire(line) ?: throw IOException("Malformed card record")
            CardRecord(match.groupValues[1].uppercase(), match.groupValues[2] == "1")
        }
        if (parsedCards.size != expectedCount) throw IOException("Incomplete card-list response")
        return parsedCards
    }

    private fun handleEvent(event: String) {
        when {
            event.startsWith("EVT ENROLL OK ") -> {
                enrollmentActive = false
                cancelEnrollmentButton.visibility = View.GONE
                enrollmentStatus.text = "Card enrolled successfully."
                showMessage("Card enrolled: ${formatUid(event.substringAfterLast(' '))}")
                refreshController()
            }
            event == "EVT ENROLL DUPLICATE" -> {
                enrollmentActive = false
                cancelEnrollmentButton.visibility = View.GONE
                enrollmentStatus.text = "Enrollment rejected."
                showMessage("This card is already registered.")
            }
            event == "EVT ENROLL FULL" -> {
                enrollmentActive = false
                cancelEnrollmentButton.visibility = View.GONE
                enrollmentStatus.text = "Enrollment ended."
                showMessage("The card list is full (20).")
            }
            event == "EVT ENROLL TIMEOUT" -> {
                enrollmentActive = false
                cancelEnrollmentButton.visibility = View.GONE
                enrollmentStatus.text = "Enrollment timed out."
            }
            event == "EVT SESSION_END IDLE" -> {
                authenticated = false
                managementPanel.visibility = View.GONE
                loginButton.isEnabled = true
                showMessage("Your controller session expired. Log in again.")
            }
        }
    }

    private fun handleDisconnection() {
        if (!connected && client == null) return
        connected = false
        authenticated = false
        enrollmentActive = false
        client?.close()
        client = null
        managementPanel.visibility = View.GONE
        changeCredentialsPanel.visibility = View.GONE
        loginButton.isEnabled = true
        connectionStatus.text = "Disconnected. Card list may be out of date."
        enrollmentStatus.text = ""
    }

    private fun logout() {
        val activeClient = client
        if (activeClient != null && connected) {
            worker.execute {
                try {
                    activeClient.command("LOGOUT")
                } catch (_: Exception) {
                    // The socket is closed below; logout is best effort on a lost link.
                }
                mainHandler.post {
                    authenticated = false
                    managementPanel.visibility = View.GONE
                    loginButton.isEnabled = true
                    passwordInput.text.clear()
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
        val hasConnect = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
        val hasScan = checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED
        if (hasConnect && hasScan) return true

        val permissions = mutableListOf<String>()
        if (!hasConnect) permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (!hasScan) permissions.add(Manifest.permission.BLUETOOTH_SCAN)

        requestPermissions(
            permissions.toTypedArray(),
            BLUETOOTH_PERMISSION_REQUEST
        )
        return false
    }

    private fun setBusy(busy: Boolean) {
        loginButton.isEnabled = !busy && !authenticated
        changeCredentialsButton.isEnabled = !busy
        refreshButton.isEnabled = !busy
        enrollButton.isEnabled = !busy
        connectionStatus.alpha = if (busy) 0.6f else 1f
    }

    private fun responseMessage(response: String): String {
        val code = response.substringAfter("ERR ", response)
        return when {
            code.startsWith("BAD_CREDENTIALS") -> "Incorrect username or password."
            code.startsWith("LOCKED") -> "Too many attempts. Wait before trying again."
            code.startsWith("MUST_CHANGE") -> "Change the default credentials before continuing."
            code.startsWith("REAUTH_REQUIRED") -> "Re-enter your credentials and try again."
            code.startsWith("DEFAULT_CREDENTIAL") -> "Choose a password other than admin."
            code.startsWith("DUPLICATE") -> "This card is already registered."
            code.startsWith("FULL") -> "The card list is full (20)."
            code.startsWith("MASTER_LIMIT") -> "At most two master cards are allowed."
            code.startsWith("LAST_MASTER") -> "Add another master before removing or demoting this one."
            code.startsWith("NOT_FOUND") -> "This card is no longer registered. Refresh the list."
            code.startsWith("NFC_NOT_READY") || code.startsWith("NFC_FAULT") ->
                "The NFC reader is not responding."
            code.startsWith("STORAGE") -> "The controller could not save the change."
            code.startsWith("UNAUTH") -> "Your session is not authenticated. Log in again."
            code.startsWith("BAD_ARG") -> "The controller rejected the supplied value."
            code.startsWith("LOCKED") -> "Too many attempts. Try again later."
            else -> "Controller error: $response"
        }
    }

    private fun connectionError(exception: Exception): String = when (exception) {
        is ProtocolException -> responseMessage(exception.response)
        else -> exception.message?.takeIf { it.isNotBlank() }
            ?.let { "Bluetooth error: $it" }
            ?: "Cannot connect. Ensure the ignition is ON and the device is paired."
    }

    private fun formatStatus(status: String): String {
        if (!status.startsWith("OK STATUS ")) return status
        return status.removePrefix("OK STATUS ")
            .replace(" NFC=", "\nNFC: ")
            .replace(" ENROLL=", "\nEnrollment: ")
            .replace(" CARDS=", "\nCards: ")
            .replace(" MASTERS=", "\nMaster cards: ")
            .replace(" MUST_CHANGE=", "\nCredential change required: ")
            .replace(" ARMED_MS=", "\nStarter window remaining (ms): ")
            .replace("RELAY=", "Relay: ")
    }

    private fun formatUid(uid: String): String =
        uid.uppercase().chunked(2).joinToString(":")

    private fun passphraseClear() {
        passwordInput.text.clear()
    }

    private fun showMessage(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun input(hintText: String, password: Boolean = false): EditText =
        EditText(this).apply {
            hint = hintText
            isSingleLine = true
            inputType = if (password) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT
            }
        }

    private fun text(value: String, size: Float, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun sectionTitle(value: String): TextView =
        text(value, 18f, true).apply { setPadding(0, dp(18), 0, dp(6)) }

    private fun button(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            setOnClickListener { action() }
        }

    private fun row(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
    }

    private fun spaced(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) }

    private fun weight(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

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

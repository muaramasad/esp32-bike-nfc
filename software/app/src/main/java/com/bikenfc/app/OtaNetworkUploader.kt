package com.bikenfc.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.net.Uri
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean

internal enum class OtaStage {
    CONNECTING,
    UPLOADING,
    INSTALLING,
    SUCCESS,
    FAILURE,
    CANCELLED
}

internal object OtaTransitions {
    fun allows(from: OtaStage?, to: OtaStage): Boolean = when (from) {
        null -> true
        OtaStage.CONNECTING -> to in setOf(OtaStage.CONNECTING, OtaStage.UPLOADING, OtaStage.FAILURE, OtaStage.CANCELLED)
        OtaStage.UPLOADING -> to in setOf(OtaStage.UPLOADING, OtaStage.INSTALLING, OtaStage.FAILURE, OtaStage.CANCELLED)
        OtaStage.INSTALLING -> to in setOf(OtaStage.INSTALLING, OtaStage.SUCCESS, OtaStage.FAILURE, OtaStage.CANCELLED)
        OtaStage.SUCCESS, OtaStage.FAILURE, OtaStage.CANCELLED -> false
    }
}

internal class OtaNetworkUploader(
    context: Context,
    private val executor: ExecutorService,
    private val onStage: (OtaStage, Int, String?) -> Unit
) {
    private val appContext = context.applicationContext
    private val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
    private val wifi = appContext.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val terminal = AtomicBoolean(false)
    private val uploadStarted = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val networkTimeout = Runnable {
        finish(OtaStage.FAILURE, "Timed out waiting for the controller Wi-Fi connection.")
    }
    @Volatile private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var connection: HttpURLConnection? = null
    @Volatile private var otaNetworkId = -1
    @Volatile private var previousNetworkId = -1
    @Volatile private var previousProcessNetwork: Network? = null

    fun start(uri: Uri, credentials: OtaCredentials) {
        onStage(OtaStage.CONNECTING, 0, null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            requestSpecifierNetwork(uri, credentials)
        } else {
            executor.execute { connectLegacyWifiAndUpload(uri, credentials) }
        }
    }

    fun cancel() {
        if (!terminal.compareAndSet(false, true)) return
        connection?.disconnect()
        releaseNetwork()
        restoreLegacyWifi()
        onStage(OtaStage.CANCELLED, 0, null)
    }

    private fun requestSpecifierNetwork(uri: Uri, credentials: OtaCredentials) {
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(credentials.ssid)
            .setWpa2Passphrase(credentials.password)
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (terminal.get() || !uploadStarted.compareAndSet(false, true)) return
                mainHandler.removeCallbacks(networkTimeout)
                executor.execute { upload(uri, network) }
            }

            override fun onUnavailable() {
                mainHandler.removeCallbacks(networkTimeout)
                finish(OtaStage.FAILURE, "Wi-Fi connection was declined or unavailable.")
            }
        }
        callback = networkCallback
        mainHandler.postDelayed(networkTimeout, WIFI_CONNECT_TIMEOUT_MS)
        try {
            connectivity.requestNetwork(request, networkCallback)
        } catch (exception: Exception) {
            finish(OtaStage.FAILURE, exception.message ?: "Could not request the ESP32 Wi-Fi network.")
        }
    }

    @Suppress("DEPRECATION")
    private fun connectLegacyWifiAndUpload(uri: Uri, credentials: OtaCredentials) {
        try {
            if (!wifi.isWifiEnabled) {
                throw IOException("Turn on Wi-Fi to connect to the controller.")
            }

            previousNetworkId = wifi.connectionInfo.networkId
            previousProcessNetwork = connectivity.boundNetworkForProcess
            val configuration = WifiConfiguration().apply {
                SSID = "\"${credentials.ssid}\""
                preSharedKey = "\"${credentials.password}\""
                allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK)
            }
            otaNetworkId = wifi.addNetwork(configuration)
            if (otaNetworkId < 0 || !wifi.enableNetwork(otaNetworkId, true) || !wifi.reconnect()) {
                throw IOException("Could not join the ESP32 Wi-Fi network.")
            }

            val deadline = SystemClock.elapsedRealtime() + WIFI_CONNECT_TIMEOUT_MS
            while (!terminal.get() && SystemClock.elapsedRealtime() < deadline) {
                val connectedSsid = wifi.connectionInfo.ssid?.removeSurrounding("\"")
                if (connectedSsid == credentials.ssid) {
                    val otaNetwork = connectivity.allNetworks.firstOrNull { network ->
                        connectivity.getNetworkCapabilities(network)
                            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                    } ?: throw IOException("Connected Wi-Fi network is not available to the app.")
                    connectivity.bindProcessToNetwork(otaNetwork)
                    upload(uri, null)
                    return
                }
                Thread.sleep(250)
            }
            if (!terminal.get()) throw IOException("Timed out connecting to the ESP32 Wi-Fi network.")
        } catch (exception: InterruptedException) {
            Thread.currentThread().interrupt()
            if (!terminal.get()) finish(OtaStage.FAILURE, "Wi-Fi connection was interrupted.")
        } catch (exception: Exception) {
            if (!terminal.get()) finish(OtaStage.FAILURE, exception.message ?: "Could not connect to ESP32 Wi-Fi.")
        }
    }

    private fun upload(uri: Uri, network: Network?) {
        if (terminal.get()) return
        var uploadConnection: HttpURLConnection? = null
        var requestSent = false
        try {
            val fileName = queryFileName(uri)
            if (!fileName.endsWith(".bin", ignoreCase = true)) {
                throw IOException("Choose a compiled .bin firmware file.")
            }
            val fileSize = appContext.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
                ?: -1L
            if (fileSize < 0) throw IOException("The selected file provider did not report the firmware size.")

            val boundary = "----BeatSecure${UUID.randomUUID()}"
            val prefix = OtaProtocol.multipartPrefix(boundary, fileName)
            val suffix = OtaProtocol.multipartSuffix(boundary)
            val requestLength = prefix.size.toLong() + fileSize + suffix.size

            onStage(OtaStage.UPLOADING, 0, null)
            uploadConnection = (network?.openConnection(URL(OTA_URL)) ?: URL(OTA_URL).openConnection()) as HttpURLConnection
            connection = uploadConnection
            uploadConnection.connectTimeout = CONNECT_TIMEOUT_MS
            uploadConnection.readTimeout = READ_TIMEOUT_MS
            uploadConnection.requestMethod = "POST"
            uploadConnection.doOutput = true
            uploadConnection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            uploadConnection.setRequestProperty("Connection", "close")
            uploadConnection.setFixedLengthStreamingMode(requestLength)

            uploadConnection.outputStream.use { output ->
                output.write(prefix)
                appContext.contentResolver.openInputStream(uri)?.use { input ->
                    copyFirmware(input, output, fileSize)
                } ?: throw IOException("Could not read the selected firmware file.")
                output.write(suffix)
            }

            requestSent = true
            onStage(OtaStage.INSTALLING, 100, null)
            val responseCode = uploadConnection.responseCode
            val responseBody = readResponse(uploadConnection, responseCode)
            if (responseCode !in 200..299 || !responseBody.contains("Firmware installed", ignoreCase = true)) {
                throw IOException(responseBody.ifBlank { "ESP32 rejected the firmware update (HTTP $responseCode)." })
            }
            finish(OtaStage.SUCCESS, "Firmware installed. The controller is rebooting; reconnect over Bluetooth shortly.")
        } catch (exception: Exception) {
            if (!terminal.get()) {
                val message = if (requestSent) {
                    "No installation confirmation was received, so the update result is unknown. Reconnect to the controller after it reboots or exits update mode."
                } else {
                    exception.message ?: "Firmware upload failed before completion."
                }
                finish(OtaStage.FAILURE, message)
            }
        } finally {
            uploadConnection?.disconnect()
            connection = null
            releaseNetwork()
            restoreLegacyWifi()
        }
    }

    private fun copyFirmware(input: InputStream, output: java.io.OutputStream, totalSize: Long) {
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        var copied = 0L
        while (!terminal.get()) {
            val count = input.read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
            copied += count
            onStage(OtaStage.UPLOADING, ((copied * 100) / totalSize).toInt().coerceIn(0, 100), null)
        }
        if (terminal.get()) throw IOException("Upload cancelled.")
        if (copied != totalSize) throw IOException("Firmware file size changed during upload.")
    }

    private fun queryFileName(uri: Uri): String {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) return cursor.getString(index) ?: "firmware.bin"
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "firmware.bin"
    }

    private fun readResponse(http: HttpURLConnection, responseCode: Int): String {
        val stream = if (responseCode in 200..299) http.inputStream else http.errorStream
        return stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
    }

    private fun finish(stage: OtaStage, message: String?) {
        if (!terminal.compareAndSet(false, true)) return
        mainHandler.removeCallbacks(networkTimeout)
        releaseNetwork()
        restoreLegacyWifi()
        onStage(stage, if (stage == OtaStage.SUCCESS) 100 else 0, message)
    }

    private fun releaseNetwork() {
        val currentCallback = callback ?: return
        callback = null
        try {
            connectivity.unregisterNetworkCallback(currentCallback)
        } catch (_: IllegalArgumentException) {
            // The callback may already have been released by Android.
        }
    }

    @Suppress("DEPRECATION")
    private fun restoreLegacyWifi() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q || otaNetworkId < 0) return
        try {
            connectivity.bindProcessToNetwork(previousProcessNetwork)
            previousProcessNetwork = null
            wifi.disableNetwork(otaNetworkId)
            wifi.removeNetwork(otaNetworkId)
            if (previousNetworkId >= 0) wifi.enableNetwork(previousNetworkId, true)
            wifi.reconnect()
        } catch (_: SecurityException) {
            // Android may revoke legacy Wi-Fi configuration access.
        }
        otaNetworkId = -1
    }

    companion object {
        private const val OTA_URL = "http://192.168.4.1/update"
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 90_000
        private const val WIFI_CONNECT_TIMEOUT_MS = 60_000L
        private const val COPY_BUFFER_SIZE = 8192
    }
}
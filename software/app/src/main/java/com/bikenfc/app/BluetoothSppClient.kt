package com.bikenfc.app

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal data class CardRecord(val uid: String, val isMaster: Boolean)

internal class BluetoothSppClient(
    private val onEvent: (String) -> Unit,
    private val onDisconnected: () -> Unit
) {
    private val serialPortUuid: UUID =
        UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private val responseQueue = LinkedBlockingQueue<String>()
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var closed = false
    private var input: BufferedInputStream? = null
    private var output: BufferedOutputStream? = null

    @Throws(IOException::class)
    fun connect(device: BluetoothDevice) {
        val newSocket = try {
            device.createRfcommSocketToServiceRecord(serialPortUuid)
        } catch (exception: SecurityException) {
            throw IOException("Bluetooth permission missing: ${exception.message}", exception)
        }
        socket = newSocket
        try {
            newSocket.connect()
        } catch (exception: SecurityException) {
            throw IOException("Bluetooth permission missing: ${exception.message}", exception)
        }
        input = BufferedInputStream(newSocket.inputStream)
        output = BufferedOutputStream(newSocket.outputStream)
        Thread(::readLoop, "esp32-spp-reader").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    @Throws(IOException::class)
    fun command(command: String, listResponse: Boolean = false): List<String> {
        val writer = output ?: throw IOException("Bluetooth is not connected")
        writer.write((command + "\n").toByteArray(StandardCharsets.US_ASCII))
        writer.flush()

        val lines = mutableListOf<String>()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (true) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw IOException("Controller response timed out")
            val line = responseQueue.poll(remaining, TimeUnit.NANOSECONDS)
                ?: throw IOException("Controller response timed out")
            if (line == DISCONNECTED) throw IOException("Bluetooth connection closed")
            if (line.startsWith("EVT ")) {
                onEvent(line)
                continue
            }
            lines += line
            if (!listResponse || line == "END LIST" || line.startsWith("ERR ")) {
                return lines
            }
        }
    }

    fun close() {
        closed = true
        try {
            socket?.close()
        } catch (_: IOException) {
            // Closing an already-closed RFCOMM socket is harmless.
        }
        socket = null
        input = null
        output = null
    }

    private fun readLoop() {
        try {
            val reader = input ?: return
            val lineBuffer = StringBuilder()
            while (!closed) {
                val next = reader.read()
                if (next < 0) break
                if (next == '\r'.code) continue
                if (next == '\n'.code) {
                    val line = lineBuffer.toString()
                    lineBuffer.setLength(0)
                    if (line.startsWith("EVT ")) {
                        onEvent(line)
                    } else {
                        responseQueue.put(line)
                    }
                } else if (lineBuffer.length < MAX_LINE_LENGTH) {
                    lineBuffer.append(next.toChar())
                } else {
                    lineBuffer.setLength(0)
                    responseQueue.put("ERR TOO_LONG")
                }
            }
        } catch (_: IOException) {
            // Reported below through the disconnected event.
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            if (!closed) {
                responseQueue.offer(DISCONNECTED)
                onDisconnected()
            }
        }
    }

    companion object {
        private const val MAX_LINE_LENGTH = 512
        private const val DISCONNECTED = "\u0000DISCONNECTED"
    }
}

internal object FirmwareAuthentication {
    fun deriveVerifier(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun proof(verifier: ByteArray, nonce: ByteArray, username: String, purpose: String): String {
        val message = nonce + ":$username:$purpose".toByteArray(StandardCharsets.US_ASCII)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(verifier, "HmacSHA256"))
        return toHex(mac.doFinal(message))
    }

    fun randomSalt(): ByteArray = ByteArray(16).also {
        java.security.SecureRandom().nextBytes(it)
    }

    fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02X".format(it) }

    fun String.fromHex(): ByteArray {
        require(length % 2 == 0 && all { it.isDigit() || it.uppercaseChar() in 'A'..'F' })
        return chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}

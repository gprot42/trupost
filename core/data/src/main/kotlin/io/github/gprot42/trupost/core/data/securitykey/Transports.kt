package io.github.gprot42.trupost.core.data.securitykey

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.nfc.tech.IsoDep
import io.github.gprot42.trupost.core.crypto.card.CardTransport
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A security key held to the phone: ISO-DEP over NFC. */
internal class NfcCardTransport(private val tag: IsoDep) : CardTransport {
    init {
        tag.connect()
        // RSA operations on the card's own small processor can take a couple of seconds.
        tag.timeout = TIMEOUT_MS
    }

    override fun transceive(command: ByteArray): ByteArray = tag.transceive(command)

    override fun close() {
        runCatching { tag.close() }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000
    }
}

/**
 * A security key plugged into the phone, which acts as its own smartcard reader (USB CCID class). YubiKey,
 * Nitrokey and the like all work this way. The key is powered on once and then sent whole commands
 * (XfrBlock), the way these keys expect.
 */
internal class UsbCcidTransport private constructor(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val bulkIn: UsbEndpoint,
    private val bulkOut: UsbEndpoint,
) : CardTransport {
    private var sequence: Byte = 0

    private fun powerOn() {
        exchange(PC_TO_RDR_ICC_POWER_ON, ByteArray(0))
    }

    override fun transceive(command: ByteArray): ByteArray = exchange(PC_TO_RDR_XFR_BLOCK, command)

    /** One CCID message out and its answer back, waiting through "time extension" replies while the key works. */
    private fun exchange(type: Byte, data: ByteArray): ByteArray {
        val seq = sequence++
        val header = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN)
            .put(type).putInt(data.size).put(SLOT).put(seq).put(0).put(0).put(0).array()
        val out = header + data
        if (connection.bulkTransfer(bulkOut, out, out.size, TIMEOUT_MS) != out.size) throw IOException("USB write failed")
        while (true) {
            val reply = read()
            val status = reply[STATUS_OFFSET].toInt() and 0xFF
            when (status shr 6) {
                0 -> return reply.copyOfRange(HEADER, reply.size)
                TIME_EXTENSION -> continue
                else -> throw IOException("security key error (CCID status %02X, error %02X)".format(status, reply[ERROR_OFFSET]))
            }
        }
    }

    /** One whole reply, which may arrive in several USB packets. */
    private fun read(): ByteArray {
        val buffer = ByteArray(MAX_MESSAGE)
        var got = connection.bulkTransfer(bulkIn, buffer, buffer.size, TIMEOUT_MS)
        if (got < HEADER) throw IOException("USB read failed")
        val length = ByteBuffer.wrap(buffer, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
        while (got < HEADER + length) {
            // The offset form of bulkTransfer needs Android 9; this works on 8 too.
            val chunk = ByteArray(buffer.size - got)
            val more = connection.bulkTransfer(bulkIn, chunk, chunk.size, TIMEOUT_MS)
            if (more <= 0) throw IOException("USB read failed")
            System.arraycopy(chunk, 0, buffer, got, more)
            got += more
        }
        return buffer.copyOf(HEADER + length)
    }

    override fun close() {
        runCatching { exchange(PC_TO_RDR_ICC_POWER_OFF, ByteArray(0)) }
        runCatching { connection.releaseInterface(usbInterface) }
        connection.close()
    }

    companion object {
        private const val CCID_CLASS = 0x0B
        private const val HEADER = 10
        private const val STATUS_OFFSET = 7
        private const val ERROR_OFFSET = 8
        private const val TIME_EXTENSION = 2
        private const val SLOT: Byte = 0
        private const val TIMEOUT_MS = 10_000
        private const val MAX_MESSAGE = 65_546
        private const val PC_TO_RDR_ICC_POWER_ON: Byte = 0x62
        private const val PC_TO_RDR_ICC_POWER_OFF: Byte = 0x63
        private const val PC_TO_RDR_XFR_BLOCK: Byte = 0x6F

        /** The smartcard interface of a plugged-in device, if it has one. */
        fun cardInterface(device: UsbDevice): UsbInterface? =
            (0 until device.interfaceCount).map(device::getInterface).firstOrNull { it.interfaceClass == CCID_CLASS }

        /** Opens and powers on the key; the app must already have permission for [device]. */
        @Suppress("ThrowsCount") // each missing piece is reported as itself
        fun open(manager: UsbManager, device: UsbDevice): UsbCcidTransport {
            val usbInterface = cardInterface(device) ?: throw IOException("not a smartcard device")
            val endpoints = (0 until usbInterface.endpointCount).map(usbInterface::getEndpoint)
                .filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
            val bulkIn = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: throw IOException("no USB input")
            val bulkOut = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: throw IOException("no USB output")
            val connection = manager.openDevice(device) ?: throw IOException("couldn't open the USB device")
            if (!connection.claimInterface(usbInterface, true)) {
                connection.close()
                throw IOException("the USB device is busy")
            }
            return UsbCcidTransport(connection, usbInterface, bulkIn, bulkOut).also {
                try {
                    it.powerOn()
                } catch (e: IOException) {
                    it.close()
                    throw e
                }
            }
        }
    }
}

package app.aetherfiles.core.nearby

import android.app.Activity
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.cardemulation.HostApduService
import android.nfc.tech.IsoDep
import android.os.Bundle
import java.io.ByteArrayOutputStream

/**
 * Tap to pair. The receiver acts as an NFC card serving its private code; the sender
 * reads it in reader mode while Send waits for a receiver. The application ID is part of
 * the wire protocol: changing it stops pairing with devices already in use.
 */
object TapToPair {
    /** Proprietary application ID, fixed by the protocol; must match nearby_tap_service.xml. */
    private val AID = byteArrayOf(0xF0.toByte()) + "NEARVOLT".toByteArray()
    private val SELECT = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, AID.size.toByte()) + AID + byteArrayOf(0x00)
    private const val READ_TIMEOUT_MS = 2_000
    private const val MAX_TICKET_BYTES = 16 * 1024
    private const val FLAGS = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
        NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS

    @Volatile
    internal var served: ByteArray? = null
        private set

    fun serve(ticket: String?) {
        served = ticket?.toByteArray()
    }

    fun isAvailable(activity: Activity): Boolean = NfcAdapter.getDefaultAdapter(activity)?.isEnabled == true

    /** Reads codes from tapped devices until [stopReading]. Reader mode ends when the activity pauses. */
    fun startReading(activity: Activity, onTicket: (String) -> Unit) {
        runCatching {
            NfcAdapter.getDefaultAdapter(activity)?.enableReaderMode(activity, { tag -> read(tag)?.let(onTicket) }, FLAGS, null)
        }
    }

    fun stopReading(activity: Activity) {
        runCatching { NfcAdapter.getDefaultAdapter(activity)?.disableReaderMode(activity) }
    }

    private fun read(tag: Tag): String? = runCatching {
        IsoDep.get(tag)?.use { iso ->
            iso.connect()
            iso.timeout = READ_TIMEOUT_MS
            if (!ok(iso.transceive(SELECT))) return@use null
            val ticket = ByteArrayOutputStream()
            while (true) {
                val offset = ticket.size()
                // READ BINARY addresses 16 bits; a card that never stops answering must not grow this forever.
                if (offset > MAX_TICKET_BYTES) return@use null
                val response = iso.transceive(byteArrayOf(0x00, 0xB0.toByte(), (offset shr 8).toByte(), offset.toByte(), 0x00))
                if (!ok(response) || response.size == 2) break
                ticket.write(response, 0, response.size - 2)
            }
            ticket.toString(Charsets.UTF_8.name()).takeIf { it.isNotEmpty() }
        }
    }.getOrNull()

    private fun ok(response: ByteArray) =
        response.size >= 2 && response[response.size - 2] == 0x90.toByte() && response[response.size - 1] == 0x00.toByte()
}

/** Serves the code in chunks: SELECT, then READ BINARY with the offset in P1 and P2. */
class TapTicketService : HostApduService() {
    override fun processCommandApdu(apdu: ByteArray, extras: Bundle?): ByteArray {
        val ticket = TapToPair.served ?: return NOT_FOUND
        return when {
            apdu.size >= 4 && apdu[1] == 0xA4.toByte() -> OK
            apdu.size >= 4 && apdu[1] == 0xB0.toByte() -> {
                val offset = ((apdu[2].toInt() and 0xFF) shl 8) or (apdu[3].toInt() and 0xFF)
                val start = offset.coerceAtMost(ticket.size)
                ticket.copyOfRange(start, (start + CHUNK).coerceAtMost(ticket.size)) + OK
            }
            else -> UNKNOWN
        }
    }

    override fun onDeactivated(reason: Int) = Unit

    private companion object {
        const val CHUNK = 240
        val OK = byteArrayOf(0x90.toByte(), 0x00)
        val NOT_FOUND = byteArrayOf(0x6A, 0x82.toByte())
        val UNKNOWN = byteArrayOf(0x6D, 0x00)
    }
}

package app.aetherfiles.core.nearby

import android.app.Activity
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.cardemulation.HostApduService
import android.nfc.tech.IsoDep
import android.os.Bundle
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * Tap to pair. The receiver acts as an NFC card serving its private code; the sender
 * reads it in reader mode while Send waits for a receiver. The application ID is part of
 * the wire protocol: changing it stops pairing with devices already in use.
 */
object TapToPair {
    /** Proprietary application ID, fixed by the protocol; must match nearby_tap_service.xml. */
    internal val AID = byteArrayOf(0xF0.toByte()) + "NEARVOLT".toByteArray()
    private val SELECT = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, AID.size.toByte()) + AID + byteArrayOf(0x00)
    private const val READ_TIMEOUT_MS = 2_000
    private const val MAX_TICKET_BYTES = 16 * 1024
    private const val TAP_DEBOUNCE_MS = 1_500L
    private const val FLAGS = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
        NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS

    private val lastReadAtMs = AtomicLong(0L)

    @Volatile
    internal var served: ByteArray? = null
        private set

    fun serve(ticket: String?) {
        served = ticket?.toByteArray(Charsets.UTF_8)
    }

    fun isAvailable(activity: Activity): Boolean = NfcAdapter.getDefaultAdapter(activity)?.isEnabled == true

    /** Reads codes from tapped devices until [stopReading]. Reader mode ends when the activity pauses. */
    fun startReading(activity: Activity, onTicket: (String) -> Unit) {
        runCatching {
            NfcAdapter.getDefaultAdapter(activity)?.enableReaderMode(
                activity,
                { tag ->
                    val now = SystemClock.elapsedRealtime()
                    val previous = lastReadAtMs.get()
                    if (now - previous < TAP_DEBOUNCE_MS) return@enableReaderMode
                    val ticket = read(tag) ?: return@enableReaderMode
                    if (lastReadAtMs.compareAndSet(previous, SystemClock.elapsedRealtime())) {
                        onTicket(ticket)
                    }
                },
                FLAGS,
                null,
            )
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
                if (!ok(response)) return@use null
                if (response.size == 2) break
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
    /** Snapshot taken on SELECT so a mid-tap hybrid ticket update can't corrupt chunk boundaries. */
    private var sessionTicket: ByteArray? = null

    override fun processCommandApdu(apdu: ByteArray, extras: Bundle?): ByteArray {
        return when {
            isSelectOurAid(apdu) -> {
                val snapshot = TapToPair.served ?: return NOT_FOUND
                sessionTicket = snapshot
                OK
            }
            apdu.size >= 4 && apdu[1] == 0xB0.toByte() -> {
                val ticket = sessionTicket ?: return NOT_FOUND
                val offset = ((apdu[2].toInt() and 0xFF) shl 8) or (apdu[3].toInt() and 0xFF)
                val start = offset.coerceAtMost(ticket.size)
                ticket.copyOfRange(start, (start + CHUNK).coerceAtMost(ticket.size)) + OK
            }
            else -> UNKNOWN
        }
    }

    override fun onDeactivated(reason: Int) {
        sessionTicket = null
    }

    private fun isSelectOurAid(apdu: ByteArray): Boolean {
        if (apdu.size < 5 || apdu[1] != 0xA4.toByte() || apdu[2] != 0x04.toByte()) return false
        val lc = apdu[4].toInt() and 0xFF
        if (lc != TapToPair.AID.size || apdu.size < 5 + lc) return false
        return apdu.copyOfRange(5, 5 + lc).contentEquals(TapToPair.AID)
    }

    private companion object {
        const val CHUNK = 240
        val OK = byteArrayOf(0x90.toByte(), 0x00)
        val NOT_FOUND = byteArrayOf(0x6A, 0x82.toByte())
        val UNKNOWN = byteArrayOf(0x6D, 0x00)
    }
}

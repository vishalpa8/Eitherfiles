package app.aetherfiles.core.nearby

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Wi-Fi Direct for devices that aren't on the same network. The receiver creates the
 * group itself and puts its name, password and channel in the code, so the sender
 * joins directly: no device search and no confirmation pop-up.
 */
@Singleton
@SuppressLint("MissingPermission") // Callers check the nearby-devices permission first.
class WifiDirectLink @Inject constructor(@ApplicationContext private val context: Context) {
    private val manager = context.getSystemService(WifiP2pManager::class.java)
    private val channel by lazy { manager?.initialize(context, Looper.getMainLooper(), null) }

    /**
     * Creates a group this device owns. Files go straight through it, so a 5 GHz channel
     * matters: the router's channel if it is a usable 5 GHz one (the radio then never
     * hops), else any 5 GHz channel, else the router's 2.4 GHz channel, else Android's pick.
     * Null before Android 10, which can't name a group: those devices use the shared network.
     */
    suspend fun createGroup(): WifiGroup? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) createNamedGroup() else null

    /** Joins the receiver's group; returns the receiver's address in it once the link is up, or null. */
    suspend fun join(group: WifiGroup): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) joinNamedGroup(group) else null

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun createNamedGroup(): WifiGroup? {
        val manager = manager ?: return null
        val channel = channel ?: return null
        if (!clear(manager, channel)) return null
        val name = PREFIX + random(4)
        val passphrase = random(12)
        val router = routerFrequency()
        val attempts = buildList<WifiP2pConfig.Builder.() -> Unit> {
            if (router != null && router >= FIVE_GHZ) add { setGroupOperatingFrequency(router) }
            add { setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ) }
            if (router != null && router < FIVE_GHZ) add { setGroupOperatingFrequency(router) }
            add { setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_AUTO) }
        }
        val created = attempts.any { extra ->
            manager.perform("create a group") { createGroup(channel, config(name, passphrase, extra), it) }
        }
        if (!created) return null
        repeat(GROUP_POLLS) {
            val group = groupInfo(manager, channel)
            if (group != null && group.isGroupOwner) return WifiGroup(group.networkName, group.passphrase, group.frequency)
            delay(POLL_MS)
        }
        return null
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun joinNamedGroup(group: WifiGroup): String? {
        val manager = manager ?: return null
        val channel = channel ?: return null
        val config = config(group.ssid, group.passphrase) { setGroupOperatingFrequency(group.frequency) }
        if (!clear(manager, channel)) return null
        var joined = manager.perform("join ${group.ssid}") { connect(channel, config, it) }
        if (!joined) {
            // Android can still be settling after a group closes; one more try covers it.
            delay(SETTLE_MS)
            joined = manager.perform("join ${group.ssid} again") { connect(channel, config, it) }
        }
        if (!joined) return null
        repeat(JOIN_POLLS) {
            val info = withTimeoutOrNull(ANSWER_MS) {
                suspendCancellableCoroutine<WifiP2pInfo?> { c -> manager.requestConnectionInfo(channel) { c.resume(it) } }
            }
            val owner = info?.groupOwnerAddress?.hostAddress
            if (info?.groupFormed == true && owner != null) return owner
            delay(POLL_MS)
        }
        return null
    }

    fun removeGroup() {
        channel?.let { manager?.removeGroup(it, null) }
    }

    /** Android keeps a group after the app that made it stops; removes one this app left behind. */
    suspend fun removeLeftover() {
        val manager = manager ?: return
        val channel = channel ?: return
        val group = groupInfo(manager, channel) ?: return
        if (group.networkName.startsWith(PREFIX)) removeAndWait(manager, channel)
    }

    /** Closes the group unless the sender came through it, so an unused group doesn't run through a transfer. */
    suspend fun removeGroupIfUnused(senderAddress: String?) {
        val manager = manager ?: return
        val channel = channel ?: return
        val group = groupInfo(manager, channel) ?: return
        val joined = if (senderAddress.isNullOrEmpty()) group.clientList.isNotEmpty() else senderAddress.startsWith(WIFI_DIRECT_SUBNET)
        if (!joined) removeGroup()
    }

    /** One group at a time: this app's leftover goes first; another app's group means no Wi-Fi Direct. */
    private suspend fun clear(manager: WifiP2pManager, channel: WifiP2pManager.Channel): Boolean {
        val group = groupInfo(manager, channel) ?: return true
        if (!group.networkName.startsWith(PREFIX)) {
            Log.i(TAG, "another app's Wi-Fi Direct group is active")
            return false
        }
        return removeAndWait(manager, channel)
    }

    /** Android reports a removal before it's done; new requests fail until the group is really gone. */
    private suspend fun removeAndWait(manager: WifiP2pManager, channel: WifiP2pManager.Channel): Boolean {
        manager.perform("remove the old group") { removeGroup(channel, it) }
        repeat(REMOVE_POLLS) {
            if (groupInfo(manager, channel) == null) return true
            delay(POLL_MS)
        }
        return false
    }

    private suspend fun groupInfo(manager: WifiP2pManager, channel: WifiP2pManager.Channel): WifiP2pGroup? =
        withTimeoutOrNull(ANSWER_MS) {
            suspendCancellableCoroutine { c -> manager.requestGroupInfo(channel) { c.resume(it) } }
        }

    /** The router's channel, if a group may share it: radar (DFS) and 6 GHz channels are off limits. */
    @Suppress("DEPRECATION") // connectionInfo is the only way to read the frequency without a network callback.
    private fun routerFrequency(): Int? =
        context.getSystemService(WifiManager::class.java)?.connectionInfo?.frequency
            ?.takeIf { it in 2_400..2_500 || it in 5_150..5_250 || it in 5_735..5_895 }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun config(name: String, passphrase: String, extra: WifiP2pConfig.Builder.() -> Unit) =
        WifiP2pConfig.Builder().setNetworkName(name).setPassphrase(passphrase).apply(extra).build()

    /** Android sometimes never answers, so every request has a time limit; "busy" is asked again. */
    private suspend fun WifiP2pManager.perform(
        what: String,
        action: WifiP2pManager.(WifiP2pManager.ActionListener) -> Unit,
    ): Boolean {
        repeat(BUSY_TRIES) { attempt ->
            val reason = withTimeoutOrNull(ANSWER_MS) {
                suspendCancellableCoroutine { continuation ->
                    action(object : WifiP2pManager.ActionListener {
                        override fun onSuccess() = continuation.resume(SUCCESS)
                        override fun onFailure(reason: Int) = continuation.resume(reason)
                    })
                }
            }
            when {
                reason == SUCCESS -> return true
                reason == WifiP2pManager.BUSY && attempt < BUSY_TRIES - 1 -> delay(BUSY_WAIT_MS)
                else -> {
                    Log.i(TAG, "couldn't $what (reason ${reason ?: "no answer"})")
                    return false
                }
            }
        }
        return false
    }

    private fun random(length: Int): String {
        val random = SecureRandom()
        return String(CharArray(length) { ALPHABET[random.nextInt(ALPHABET.length)] })
    }

    private companion object {
        const val TAG = "AetherNearby"

        /** Every group this app makes is named this way, so its leftovers can be told apart. */
        const val PREFIX = "DIRECT-AF-"
        const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
        const val FIVE_GHZ = 5_000
        const val ANSWER_MS = 5_000L
        const val POLL_MS = 200L
        const val SETTLE_MS = 1_000L
        const val GROUP_POLLS = 25
        const val JOIN_POLLS = 75
        const val REMOVE_POLLS = 15
        const val BUSY_TRIES = 4
        const val BUSY_WAIT_MS = 500L

        /** Not one of Android's failure reasons, which start at 0. */
        const val SUCCESS = -1
    }
}

package app.aetherfiles.core.nearby

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
@SuppressLint("MissingPermission") // Callers and hasPermission() check the nearby-devices permission first.
class WifiDirectLink @Inject constructor(@ApplicationContext private val context: Context) {
    private val manager = context.getSystemService(WifiP2pManager::class.java)
    private val channelLock = Any()
    private val p2pMutex = Mutex()

    @Volatile
    private var channelRef: WifiP2pManager.Channel? = null

    /** True only when this app created or joined the currently active P2P group. */
    @Volatile
    private var ownedGroup = false

    private fun getChannel(): WifiP2pManager.Channel? {
        val mgr = manager ?: return null
        channelRef?.let { return it }
        return synchronized(channelLock) {
            channelRef ?: runCatching {
                mgr.initialize(context, Looper.getMainLooper()) {
                    synchronized(channelLock) {
                        channelRef = null
                    }
                }
            }.getOrNull()?.also { channelRef = it }
        }
    }

    private fun hasDirectPermission(): Boolean {
        val required = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return required.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    /**
     * Creates a group this device owns. Files go straight through it, so a 5 GHz channel
     * matters: the router's channel if it is a usable 5 GHz one (the radio then never
     * hops), else any 5 GHz channel, else the router's 2.4 GHz channel, else Android's pick.
     * Null before Android 10, which can't name a group: those devices use the shared network.
     */
    suspend fun createGroup(): WifiGroup? = p2pMutex.withLock {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasDirectPermission()) closingIfCancelled { createNamedGroup() } else null
    }

    /** Joins the receiver's group; returns the receiver's address in it once the link is up, or null. */
    suspend fun join(group: WifiGroup): String? = p2pMutex.withLock {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasDirectPermission()) closingIfCancelled { joinNamedGroup(group) } else null
    }

    /** Whether this device is still in [group], as its owner or a member. */
    suspend fun isIn(group: WifiGroup): Boolean = p2pMutex.withLock {
        val manager = manager ?: return@withLock false
        val channel = getChannel() ?: return@withLock false
        hasDirectPermission() && groupInfo(manager, channel)?.networkName == group.ssid
    }

    /**
     * Brings back a group this device owned that went down mid-transfer, under the same name, password
     * and channel, so the sender's code still fits and it can join again without a new scan.
     */
    suspend fun recreate(group: WifiGroup): Boolean = p2pMutex.withLock {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasDirectPermission() &&
            isValidWifiGroup(group) && closingIfCancelled { createNamedGroup(group) } != null
    }

    /**
     * Android carries on with a create or join it has accepted even when the person cancels while it
     * is still settling, which would leave a group running with nobody using it.
     */
    private suspend fun <T> closingIfCancelled(block: suspend () -> T): T = try {
        block()
    } catch (cancel: CancellationException) {
        withContext(NonCancellable) {
            val manager = manager
            val channel = getChannel()
            if (manager != null && channel != null) runCatching { removeAndWait(manager, channel) }
            ownedGroup = false
        }
        throw cancel
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun createNamedGroup(same: WifiGroup? = null): WifiGroup? {
        val manager = manager ?: return null
        val channel = getChannel() ?: return null
        if (!clear(manager, channel)) return null
        val name = same?.ssid ?: (PREFIX + random(4))
        val passphrase = same?.passphrase ?: random(12)
        val router = routerFrequency()
        val attempts = buildList<WifiP2pConfig.Builder.() -> Unit> {
            if (same != null && isValidFrequency(same.frequency)) add { setGroupOperatingFrequency(same.frequency) }
            if (router != null && router >= FIVE_GHZ) add { setGroupOperatingFrequency(router) }
            add { setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ) }
            if (router != null && router < FIVE_GHZ) add { setGroupOperatingFrequency(router) }
            add { setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_AUTO) }
        }
        val created = attempts.any { extra ->
            val cfg = runCatching { config(name, passphrase, extra) }.getOrNull() ?: return@any false
            manager.perform("create a group") { createGroup(channel, cfg, it) }
        }
        if (!created) return null
        repeat(GROUP_POLLS) {
            val group = groupInfo(manager, channel)
            val ssid = group?.networkName
            val pass = group?.passphrase
            val freq = group?.frequency ?: 0
            if (group != null && group.isGroupOwner && !ssid.isNullOrEmpty() && !pass.isNullOrEmpty() && freq > 0) {
                ownedGroup = true
                return WifiGroup(ssid, pass, freq)
            }
            delay(POLL_MS)
        }
        // Clean up orphaned group if polling timed out after createGroup succeeded.
        removeAndWait(manager, channel)
        ownedGroup = false
        return null
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun joinNamedGroup(group: WifiGroup): String? {
        if (!isValidWifiGroup(group)) {
            Log.i(TAG, "ignoring invalid Wi-Fi Direct group parameters in ticket")
            return null
        }
        val manager = manager ?: return null
        val channel = getChannel() ?: return null
        val cfg = runCatching {
            config(group.ssid, group.passphrase) {
                if (isValidFrequency(group.frequency)) {
                    setGroupOperatingFrequency(group.frequency)
                }
            }
        }.getOrNull() ?: return null
        if (!clear(manager, channel)) return null
        var joined = manager.perform("join ${group.ssid}") { connect(channel, cfg, it) }
        if (!joined) {
            // Android can still be settling after a group closes; one more try covers it.
            delay(SETTLE_MS)
            joined = manager.perform("join ${group.ssid} again") { connect(channel, cfg, it) }
        }
        if (!joined) return null
        repeat(JOIN_POLLS) {
            val info = withTimeoutOrNull(ANSWER_MS) {
                suspendCancellableCoroutine<WifiP2pInfo?> { c ->
                    runCatching { manager.requestConnectionInfo(channel) { c.resume(it) } }
                        .onFailure { c.resume(null) }
                }
            }
            val owner = info?.groupOwnerAddress?.hostAddress
            if (info?.groupFormed == true && owner != null) {
                ownedGroup = true
                return owner
            }
            delay(POLL_MS)
        }
        removeAndWait(manager, channel)
        ownedGroup = false
        return null
    }

    fun removeGroup() {
        if (!ownedGroup || !hasDirectPermission()) return
        ownedGroup = false
        runCatching {
            getChannel()?.let { manager?.removeGroup(it, null) }
        }
    }

    /** Android keeps a group after the app that made it stops; removes one this app left behind. */
    suspend fun removeLeftover() = p2pMutex.withLock {
        if (!hasDirectPermission()) return@withLock
        val manager = manager ?: return@withLock
        val channel = getChannel() ?: return@withLock
        val group = groupInfo(manager, channel) ?: return@withLock
        if (group.networkName?.startsWith(PREFIX) == true) {
            removeAndWait(manager, channel)
            ownedGroup = false
        }
    }

    /** Closes the group unless the sender came through it, so an unused group doesn't run through a transfer. */
    suspend fun removeGroupIfUnused(senderAddress: String?) = p2pMutex.withLock {
        if (!ownedGroup || !hasDirectPermission()) return@withLock
        val manager = manager ?: return@withLock
        val channel = getChannel() ?: return@withLock
        val group = groupInfo(manager, channel) ?: return@withLock
        if (group.networkName?.startsWith(PREFIX) != true) return@withLock
        val joined = group.clientList.isNotEmpty() || senderAddress?.startsWith(WIFI_DIRECT_SUBNET) == true
        if (!joined) {
            removeAndWait(manager, channel)
            ownedGroup = false
        }
    }

    /** One group at a time: this app's leftover goes first; another app's group means no Wi-Fi Direct. */
    private suspend fun clear(manager: WifiP2pManager, channel: WifiP2pManager.Channel): Boolean {
        val group = groupInfo(manager, channel) ?: return true
        if (group.networkName?.startsWith(PREFIX) != true) {
            Log.i(TAG, "another app's Wi-Fi Direct group is active")
            return false
        }
        val cleared = removeAndWait(manager, channel)
        if (cleared) ownedGroup = false
        return cleared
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
            suspendCancellableCoroutine { c ->
                runCatching { manager.requestGroupInfo(channel) { c.resume(it) } }
                    .onFailure { c.resume(null) }
            }
        }

    /** The router's channel, if a group may share it: radar (DFS) and 6 GHz channels are off limits. */
    @Suppress("DEPRECATION") // connectionInfo is the only way to read the frequency without a network callback.
    private fun routerFrequency(): Int? =
        runCatching {
            context.getSystemService(WifiManager::class.java)?.connectionInfo?.frequency
                ?.takeIf(::isValidFrequency)
        }.getOrNull()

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
                    runCatching {
                        action(object : WifiP2pManager.ActionListener {
                            override fun onSuccess() {
                                if (continuation.isActive) continuation.resume(SUCCESS)
                            }

                            override fun onFailure(reason: Int) {
                                if (continuation.isActive) continuation.resume(reason)
                            }
                        })
                    }.onFailure {
                        if (continuation.isActive) continuation.resume(WifiP2pManager.ERROR)
                    }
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

    internal companion object {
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

        private val VALID_SSID_REGEX = Regex("^DIRECT-[A-Za-z0-9]{2}.*")

        internal fun isValidWifiGroup(group: WifiGroup): Boolean {
            val ssidBytes = group.ssid.toByteArray(Charsets.UTF_8)
            if (ssidBytes.size !in 9..32 || !VALID_SSID_REGEX.matches(group.ssid)) return false
            if (group.passphrase.length !in 8..63) return false
            if (group.passphrase.any { it.code !in 0x20..0x7E }) return false
            return true
        }

        internal fun isValidFrequency(freq: Int): Boolean =
            freq in 2_400..2_500 || freq in 5_150..5_250 || freq in 5_735..5_895
    }
}

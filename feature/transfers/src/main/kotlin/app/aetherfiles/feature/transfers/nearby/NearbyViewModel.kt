package app.aetherfiles.feature.transfers.nearby

import androidx.lifecycle.ViewModel
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.nearby.NearbyController
import app.aetherfiles.core.nearby.NearbyState
import app.aetherfiles.core.nearby.NearbySwitch
import app.aetherfiles.core.nearby.StagedFiles
import app.aetherfiles.core.storage.local.LocalStorageProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** How the nearby screen was opened: to start sending, to start receiving, or to look at the open connection. */
enum class NearbyEntry { SEND, RECEIVE, VIEW }

@HiltViewModel
class NearbyViewModel @Inject constructor(private val controller: NearbyController) : ViewModel() {
    val state: StateFlow<NearbyState> = controller.state

    val receiveFolder: StorageReference
        get() = controller.receiveDir.let { StorageReference(LocalStorageProvider.PROVIDER_ID, it.path, it.path) }

    fun requiredPermissions(): List<String> = controller.requiredPermissions()

    fun directLinkPermissions(): List<String> = controller.directLinkPermissions()

    suspend fun switchesOff(): List<NearbySwitch> = controller.switchesOff()

    fun startReceiving() {
        controller.startReceiving()
    }

    fun prepareToSend() = controller.prepareToSend()

    fun connect(ticket: String) {
        controller.connect(ticket)
    }

    fun answer(accept: Boolean) = controller.answer(accept)

    fun cancelBatch(id: Int) = controller.cancelBatch(id)

    fun cancelAll() = controller.cancelAll()

    fun skipFile(batch: Int, file: Int) = controller.skipFile(batch, file)

    fun unstage(files: StagedFiles) = controller.unstage(files)

    fun disconnect() {
        controller.disconnect()
    }

    fun dismiss() = controller.dismiss()

    fun clearNotice() = controller.clearNotice()
}

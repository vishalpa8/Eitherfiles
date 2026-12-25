package app.aetherfiles.feature.transfers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.model.ConflictDecision
import app.aetherfiles.core.model.ConflictPrompt
import app.aetherfiles.core.model.OperationJournalRecord
import app.aetherfiles.core.model.OperationProgress
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.model.OperationType
import app.aetherfiles.core.nearby.NearbyController
import app.aetherfiles.core.nearby.NearbyState
import app.aetherfiles.core.operations.FileOperationEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class TransfersUiState(
    val activeOperations: List<OperationProgress> = emptyList(),
    val pendingOperations: List<OperationJournalRecord> = emptyList(),
    val pendingConflict: ConflictPrompt? = null,
    val recoveredCount: Int = 0,
    val nearby: NearbyState = NearbyState(),
)

@HiltViewModel
class TransfersViewModel @Inject constructor(
    private val operationEngine: FileOperationEngine,
    nearbyController: NearbyController,
) : ViewModel() {

    val uiState: StateFlow<TransfersUiState> = combine(
        operationEngine.activeOperations,
        operationEngine.observeHistory(100),
        operationEngine.pendingConflict,
        operationEngine.recoveredCount,
        nearbyController.state,
    ) { active, records, conflict, recovered, nearby ->
        val visibleActive = active.filter { it.type != OperationType.TRASH }
        val activeIds = active.map { it.operationId }.toSet()
        // Only show paused / failed / partial-failure transfers that can be resumed, retried, or dismissed.
        // Completed and cancelled transfers are never stored as history.
        val actionable = records.filter { rec ->
            rec.id !in activeIds && rec.type != OperationType.TRASH && rec.status in setOf(
                OperationStatus.PAUSED,
                OperationStatus.FAILED,
                OperationStatus.PARTIAL_FAILURE,
            )
        }
        TransfersUiState(
            activeOperations = visibleActive,
            pendingOperations = actionable,
            pendingConflict = conflict,
            recoveredCount = recovered,
            nearby = nearby,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = TransfersUiState(),
    )

    fun pauseOperation(operationId: String) {
        operationEngine.pauseOperation(operationId)
    }

    fun resumeOperation(operationId: String) {
        operationEngine.resumeOperation(operationId)
    }

    fun retryOperation(operationId: String) {
        operationEngine.retryOperation(operationId)
    }

    fun cancelOperation(operationId: String) {
        operationEngine.cancelOperation(operationId)
    }

    fun dismissRecoveryBanner() {
        operationEngine.dismissRecoveryBanner()
    }

    fun resolveConflict(decision: ConflictDecision) {
        operationEngine.resolveConflict(decision)
    }
}

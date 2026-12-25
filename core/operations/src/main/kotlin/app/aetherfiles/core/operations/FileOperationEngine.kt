package app.aetherfiles.core.operations

import app.aetherfiles.core.model.ChecksumAlgorithm
import app.aetherfiles.core.model.ClipboardMode
import app.aetherfiles.core.model.ConflictDecision
import app.aetherfiles.core.model.ConflictPrompt
import app.aetherfiles.core.model.ConflictResolution
import app.aetherfiles.core.model.FileClipboard
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.FileOperation
import app.aetherfiles.core.model.OperationItemFailure
import app.aetherfiles.core.model.OperationItemRecord
import app.aetherfiles.core.model.OperationJournalRecord
import app.aetherfiles.core.model.OperationPriority
import app.aetherfiles.core.model.OperationProgress
import app.aetherfiles.core.model.OperationResult
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.model.OperationType
import app.aetherfiles.core.model.StorageProvider
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.storage.local.LocalStorageProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.PriorityQueue
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Phase 2 UI-independent File Operation Engine.
 *
 * Guarantees:
 * - Persistent Room-backed operation & item journals.
 * - Priority-ordered, bounded-concurrency execution queue.
 * - Cooperative Pause & Resume with byte-offset resumption on seekable local transfers
 *   (validated by source fingerprint) and safe file-level restart on non-seekable SAF/MediaStore.
 * - Crash / process-death recovery surfacing interrupted operations cleanly on startup.
 * - Optional SHA-256 / SHA-512 integrity verification prior to atomic publish and before
 *   deleting any moved source.
 * - Integrated Recycle Bin support alongside explicit permanent deletion.
 */
@Singleton
class FileOperationEngine(
    private val providerLookup: ProviderLookup,
    private val journalStore: OperationJournalStore,
    private val checksumCalculator: ChecksumCalculator,
    private val recycleBinManager: RecycleBinManager,
    private val bufferBytesProvider: suspend () -> Int,
    private val defaultChecksumProvider: suspend () -> ChecksumAlgorithm = { ChecksumAlgorithm.NONE },
    private val maxConcurrencyProvider: suspend () -> Int = { 2 },
    private val notificationSink: TransferNotificationSink = NoOpTransferNotificationSink,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val changeNotifier: FileChangeNotifier = FileChangeNotifier(),
) {
    @Inject
    constructor(
        providerLookup: ProviderLookup,
        journalStore: OperationJournalStore,
        checksumCalculator: ChecksumCalculator,
        recycleBinManager: RecycleBinManager,
        notificationSink: TransferNotificationSink,
        changeNotifier: FileChangeNotifier,
    ) : this(
        changeNotifier = changeNotifier,
        providerLookup = providerLookup,
        journalStore = journalStore,
        checksumCalculator = checksumCalculator,
        recycleBinManager = recycleBinManager,
        bufferBytesProvider = { FAST_BUFFER_BYTES },
        defaultChecksumProvider = { ChecksumAlgorithm.NONE },
        maxConcurrencyProvider = { MAX_CONCURRENT_JOBS },
        notificationSink = notificationSink,
        ioDispatcher = Dispatchers.IO,
    )

    private val copier = BufferedStreamCopier()
    private val engineScope = CoroutineScope(
        SupervisorJob() + ioDispatcher + CoroutineExceptionHandler { _, err ->
            runCatching { android.util.Log.w("FileOperationEngine", "Operation failed", err) }
        },
    )

    private val queueMutex = Mutex()
    private val sequenceGen = AtomicLong(0L)
    private val pendingQueue = PriorityQueue<QueuedTask>(
        compareByDescending<QueuedTask> { it.priority.weight }.thenBy { it.sequence },
    )
    private var runningCount = 0

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val pauseFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val conflictMutex = Mutex()
    private var pendingConflictDeferred: CompletableDeferred<ConflictDecision>? = null

    private val _activeOperations = MutableStateFlow<List<OperationProgress>>(emptyList())
    val activeOperations: StateFlow<List<OperationProgress>> = _activeOperations.asStateFlow()

    private val _pendingConflict = MutableStateFlow<ConflictPrompt?>(null)
    val pendingConflict: StateFlow<ConflictPrompt?> = _pendingConflict.asStateFlow()

    private val _clipboard = MutableStateFlow<FileClipboard?>(null)
    val clipboard: StateFlow<FileClipboard?> = _clipboard.asStateFlow()

    private val _recoveredCount = MutableStateFlow(0)
    val recoveredCount: StateFlow<Int> = _recoveredCount.asStateFlow()

    fun observeHistory(limit: Int = 100): Flow<List<OperationJournalRecord>> =
        journalStore.observeRecent(limit)

    fun setClipboard(mode: ClipboardMode, entries: List<FileEntry>) {
        _clipboard.value = if (entries.isEmpty()) null else FileClipboard(mode, entries)
    }

    fun clearClipboard() {
        _clipboard.value = null
    }

    fun resolveConflict(decision: ConflictDecision) {
        val deferred = pendingConflictDeferred
        pendingConflictDeferred = null
        _pendingConflict.value = null
        deferred?.complete(decision)
    }

    fun pauseOperation(operationId: String) {
        pauseFlags.computeIfAbsent(operationId) { AtomicBoolean(false) }.set(true)
    }

    fun cancelOperation(operationId: String) {
        pauseFlags.remove(operationId)
        val active = activeJobs[operationId]
        if (active != null) {
            active.cancel(CancellationException("Cancelled by user"))
        } else {
            // Cancel a queued or paused operation cleanly in the journal and clean up temp files.
            engineScope.launch {
                val removedQueued = queueMutex.withLock {
                    pendingQueue.removeIf { it.operationId == operationId }
                }
                val record = journalStore.getRecord(operationId)
                if (removedQueued || record != null) {
                    cleanupTempFilesForOperation(operationId)
                    journalStore.deleteRecord(operationId)
                    _activeOperations.update { list -> list.filterNot { it.operationId == operationId } }
                }
            }
        }
    }

    suspend fun clearHistory() {
        journalStore.clearFinishedHistory()
    }

    fun dismissRecoveryBanner() {
        _recoveredCount.value = 0
    }

    /**
     * Inspects Room journal after an app restart or process termination.
     * Interrupted Copy/Move jobs are transitioned to PAUSED with a clear recovery note
     * instead of being silently dropped; non-resumable jobs are marked FAILED with explanation.
     */
    suspend fun recoverInterruptedOperations(): Int = withContext(ioDispatcher) {
        journalStore.clearFinishedHistory()
        val inFlight = journalStore.getInFlightRecords()
        var recovered = 0
        val now = System.currentTimeMillis()
        for (record in inFlight) {
            if (activeJobs.containsKey(record.id)) continue
            if (record.type == OperationType.TRASH) {
                journalStore.deleteRecord(record.id)
                continue
            }
            val canResume = record.type == OperationType.COPY || record.type == OperationType.MOVE
            val nextStatus = if (canResume) OperationStatus.PAUSED else OperationStatus.FAILED
            val note = if (canResume) {
                "Interrupted by app restart — tap Resume to continue."
            } else {
                "Interrupted before completion due to app restart."
            }
            journalStore.updateProgress(
                operationId = record.id,
                status = nextStatus,
                completedItems = record.completedItems,
                totalItems = record.totalItems,
                completedBytes = record.completedBytes,
                totalBytes = record.totalBytes,
                errorMessage = if (canResume) null else note,
                recoveryMessage = if (canResume) note else null,
                updatedAtEpochMs = now,
            )
            if (canResume) recovered++
        }
        _recoveredCount.value = recovered
        recovered
    }

    /**
     * Enqueues a priority-scheduled operation into the bounded background queue.
     */
    fun enqueue(
        operation: FileOperation,
        onComplete: ((OperationResult) -> Unit)? = null,
    ): String {
        val operationId = UUID.randomUUID().toString()
        val priority = priorityOf(operation)
        val now = System.currentTimeMillis()

        val task = QueuedTask(
            operationId = operationId,
            priority = priority,
            sequence = sequenceGen.incrementAndGet(),
            runner = { executeInternal(operation, operationId) },
            onComplete = onComplete,
        )

        engineScope.launch {
            if (operation !is FileOperation.Trash) publishProgress(
                OperationProgress(
                    operationId = operationId,
                    type = typeOf(operation),
                    status = OperationStatus.QUEUED,
                    priority = priority,
                    checksumAlgorithm = checksumOf(operation) ?: defaultChecksumProvider(),
                    title = titleOf(operation),
                    currentItemName = "Queued...",
                    completedItems = 0,
                    totalItems = itemCountHint(operation),
                    completedBytes = 0L,
                    totalBytes = 0L,
                    bytesPerSecond = 0L,
                    startedAtEpochMs = now,
                    updatedAtEpochMs = now,
                ),
            )
            queueMutex.withLock { pendingQueue.add(task) }
            pumpQueue()
        }
        return operationId
    }

    /**
     * Resumes a PAUSED operation (either manually paused or recovered after process death)
     * from its persisted Room journal items, resuming seekable local temp files by byte offset.
     */
    fun resumeOperation(
        operationId: String,
        onComplete: ((OperationResult) -> Unit)? = null,
    ): Boolean {
        if (activeJobs.containsKey(operationId)) return false
        engineScope.launch {
            val record = journalStore.getRecord(operationId) ?: return@launch
            if (!record.isResumable) return@launch
            pauseFlags.remove(operationId)
            val task = QueuedTask(
                operationId = operationId,
                priority = record.priority,
                sequence = sequenceGen.incrementAndGet(),
                runner = { executeResumeOrRetry(record, isRetry = false) },
                onComplete = onComplete,
            )
            queueMutex.withLock { pendingQueue.add(task) }
            pumpQueue()
        }
        return true
    }

    /**
     * Retries a FAILED, PARTIAL_FAILURE, or CANCELLED Copy/Move operation from its journal.
     */
    fun retryOperation(
        operationId: String,
        onComplete: ((OperationResult) -> Unit)? = null,
    ): Boolean {
        if (activeJobs.containsKey(operationId)) return false
        engineScope.launch {
            val record = journalStore.getRecord(operationId) ?: return@launch
            if (!record.isRetryable) return@launch
            pauseFlags.remove(operationId)
            val task = QueuedTask(
                operationId = operationId,
                priority = record.priority,
                sequence = sequenceGen.incrementAndGet(),
                runner = { executeResumeOrRetry(record, isRetry = true) },
                onComplete = onComplete,
            )
            queueMutex.withLock { pendingQueue.add(task) }
            pumpQueue()
        }
        return true
    }

    /**
     * Direct synchronous suspension execution for callers and deterministic tests.
     */
    suspend fun execute(
        operation: FileOperation,
        operationId: String = UUID.randomUUID().toString(),
    ): OperationResult = withContext(ioDispatcher) {
        executeInternal(operation, operationId)
    }

    /**
     * Deterministic suspend version of resume for tests and callers awaiting completion.
     */
    suspend fun resumeOperationAndAwait(operationId: String): OperationResult = withContext(ioDispatcher) {
        val record = journalStore.getRecord(operationId)
            ?: return@withContext OperationResult(
                operationId = operationId,
                status = OperationStatus.FAILED,
                succeededCount = 0,
                skippedCount = 0,
                failedItems = emptyList(),
                message = "Operation record not found.",
            )
        pauseFlags.remove(operationId)
        executeResumeOrRetry(record, isRetry = false)
    }

    suspend fun retryOperationAndAwait(operationId: String): OperationResult = withContext(ioDispatcher) {
        val record = journalStore.getRecord(operationId)
            ?: return@withContext OperationResult(
                operationId = operationId,
                status = OperationStatus.FAILED,
                succeededCount = 0,
                skippedCount = 0,
                failedItems = emptyList(),
                message = "Operation record not found.",
            )
        pauseFlags.remove(operationId)
        executeResumeOrRetry(record, isRetry = true)
    }

    private suspend fun pumpQueue() {
        val maxConcurrent = runCatching { maxConcurrencyProvider() }.getOrDefault(2).coerceIn(1, 4)
        val toStart = mutableListOf<QueuedTask>()
        queueMutex.withLock {
            while (runningCount < maxConcurrent && pendingQueue.isNotEmpty()) {
                val next = pendingQueue.poll() ?: break
                runningCount++
                toStart += next
            }
        }
        for (task in toStart) {
            val job = engineScope.launch {
                try {
                    val result = task.runner()
                    task.onComplete?.invoke(result)
                } finally {
                    activeJobs.remove(task.operationId)
                    pauseFlags.remove(task.operationId)
                    _activeOperations.update { list -> list.filterNot { it.operationId == task.operationId } }
                    queueMutex.withLock { runningCount = (runningCount - 1).coerceAtLeast(0) }
                    pumpQueue()
                }
            }
            activeJobs[task.operationId] = job
        }
    }

    private suspend fun executeInternal(
        operation: FileOperation,
        operationId: String,
    ): OperationResult = try {
        dispatch(operation, operationId)
    } finally {
        // Recycle Bin moves report their own changes.
        if (operation !is FileOperation.Trash) changeNotifier.notifyChanged(affectedDirectories(operation))
    }

    private fun affectedDirectories(operation: FileOperation): List<StorageReference?> = when (operation) {
        is FileOperation.CreateFolder -> listOf(operation.parent)
        is FileOperation.CreateFile -> listOf(operation.parent)
        is FileOperation.Rename -> listOf(operation.target.parentReference)
        is FileOperation.Delete -> operation.targets.map { it.parentReference }
        is FileOperation.Trash -> operation.targets.map { it.parentReference }
        is FileOperation.Copy -> listOf(operation.destinationDirectory)
        is FileOperation.Move -> operation.sources.map { it.parentReference } + operation.destinationDirectory
    }

    private suspend fun dispatch(
        operation: FileOperation,
        operationId: String,
    ): OperationResult = when (operation) {
        is FileOperation.CreateFolder -> executeCreateFolder(operationId, operation)
        is FileOperation.CreateFile -> executeCreateFile(operationId, operation)
        is FileOperation.Rename -> executeRename(operationId, operation)
        is FileOperation.Delete -> executeDelete(operationId, operation)
        is FileOperation.Trash -> recycleBinManager.moveToTrash(operation.targets, operationId)
        is FileOperation.Copy -> executeTransfer(
            operationId = operationId,
            type = OperationType.COPY,
            sources = operation.sources,
            destinationDirectory = operation.destinationDirectory,
            defaultConflict = operation.defaultConflict,
            priority = operation.priority,
            checksumAlgorithm = operation.checksumAlgorithm ?: defaultChecksumProvider(),
            deleteSourceAfterVerify = false,
            existingItemsBySource = emptyMap(),
        )
        is FileOperation.Move -> executeTransfer(
            operationId = operationId,
            type = OperationType.MOVE,
            sources = operation.sources,
            destinationDirectory = operation.destinationDirectory,
            defaultConflict = operation.defaultConflict,
            priority = operation.priority,
            checksumAlgorithm = operation.checksumAlgorithm ?: defaultChecksumProvider(),
            deleteSourceAfterVerify = true,
            existingItemsBySource = emptyMap(),
        )
    }

    private suspend fun executeResumeOrRetry(
        record: OperationJournalRecord,
        isRetry: Boolean,
    ): OperationResult {
        val destRef = record.destinationReference
            ?: return OperationResult(
                operationId = record.id,
                status = OperationStatus.FAILED,
                succeededCount = 0,
                skippedCount = 0,
                failedItems = emptyList(),
                message = "Missing destination reference for recovery.",
            )

        val persistedItems = journalStore.getItemsForOperation(record.id)
        val remainingSources = mutableListOf<FileEntry>()
        val existingMap = mutableMapOf<String, OperationItemRecord>()
        val folders = persistedItems.filter { it.isDirectory }

        for (item in persistedItems) {
            existingMap[item.sourceReference.stableKey] = item
            if (item.status == OperationStatus.COMPLETED) continue
            // A file inside a journalled folder is picked up when that folder is walked again; resuming it
            // on its own would land it in the destination root and copy the folder a second time.
            if (folders.any { isUnder(item.sourceReference, it.sourceReference) }) continue
            val provider = runCatching { providerLookup.providerFor(item.sourceReference.providerId) }.getOrNull()
                ?: continue
            val stat = provider.stat(item.sourceReference).getOrNull()
            if (stat != null) {
                remainingSources += stat.entry
            } else {
                journalStore.upsertItem(
                    item.copy(
                        status = OperationStatus.FAILED,
                        errorMessage = "Source item disappeared before resume.",
                        updatedAtEpochMs = System.currentTimeMillis(),
                    ),
                )
            }
        }

        if (remainingSources.isEmpty()) {
            val allDone = persistedItems.isNotEmpty() && persistedItems.all { it.status == OperationStatus.COMPLETED }
            val finalStatus = if (allDone) OperationStatus.COMPLETED else OperationStatus.FAILED
            val msg = if (allDone) null else "No remaining source files available to ${if (isRetry) "retry" else "resume"}."
            persistFinish(
                operationId = record.id,
                status = finalStatus,
                completedItems = record.completedItems,
                totalItems = record.totalItems,
                completedBytes = record.completedBytes,
                totalBytes = record.totalBytes,
                errorMessage = msg,
            )
            return OperationResult(
                operationId = record.id,
                status = finalStatus,
                succeededCount = record.completedItems,
                skippedCount = 0,
                failedItems = emptyList(),
                message = msg,
            )
        }

        val effectiveConflict = if (record.conflictPolicy == ConflictResolution.ASK) {
            ConflictResolution.KEEP_BOTH
        } else {
            record.conflictPolicy
        }

        return executeTransfer(
            operationId = record.id,
            type = record.type,
            sources = remainingSources,
            destinationDirectory = destRef,
            defaultConflict = effectiveConflict,
            priority = record.priority,
            checksumAlgorithm = record.checksumAlgorithm,
            deleteSourceAfterVerify = record.type == OperationType.MOVE,
            existingItemsBySource = existingMap,
            initialCompletedItems = persistedItems.count { it.status == OperationStatus.COMPLETED },
            initialCompletedBytes = persistedItems.filter { it.status == OperationStatus.COMPLETED }.sumOf { it.completedBytes },
        )
    }

    private suspend fun executeCreateFolder(
        operationId: String,
        op: FileOperation.CreateFolder,
    ): OperationResult {
        val now = System.currentTimeMillis()
        val title = "Create folder \"${op.name}\""
        persistStart(operationId, OperationType.CREATE_FOLDER, OperationPriority.HIGH, ChecksumAlgorithm.NONE, ConflictResolution.ASK, title, op.name, op.parent, 1, 0L, now)
        val provider = providerLookup.providerFor(op.parent.providerId)
        return provider.createDirectory(op.parent, op.name).fold(
            onSuccess = { created ->
                persistFinish(operationId, OperationStatus.COMPLETED, 1, 1, 0L, 0L, null)
                OperationResult(operationId, OperationStatus.COMPLETED, 1, 0, emptyList(), listOf(created.reference))
            },
            onFailure = { error ->
                val msg = error.message ?: "Failed to create folder."
                persistFinish(operationId, OperationStatus.FAILED, 0, 1, 0L, 0L, msg)
                OperationResult(operationId, OperationStatus.FAILED, 0, 0, listOf(OperationItemFailure(op.parent, op.name, msg)), message = msg)
            },
        )
    }

    private suspend fun executeCreateFile(
        operationId: String,
        op: FileOperation.CreateFile,
    ): OperationResult {
        val now = System.currentTimeMillis()
        val title = "Create file \"${op.name}\""
        persistStart(operationId, OperationType.CREATE_FILE, OperationPriority.HIGH, ChecksumAlgorithm.NONE, ConflictResolution.ASK, title, op.name, op.parent, 1, 0L, now)
        val provider = providerLookup.providerFor(op.parent.providerId)
        return provider.createFile(op.parent, op.name, op.mimeType).fold(
            onSuccess = { created ->
                persistFinish(operationId, OperationStatus.COMPLETED, 1, 1, 0L, 0L, null)
                OperationResult(operationId, OperationStatus.COMPLETED, 1, 0, emptyList(), listOf(created.reference))
            },
            onFailure = { error ->
                val msg = error.message ?: "Failed to create file."
                persistFinish(operationId, OperationStatus.FAILED, 0, 1, 0L, 0L, msg)
                OperationResult(operationId, OperationStatus.FAILED, 0, 0, listOf(OperationItemFailure(op.parent, op.name, msg)), message = msg)
            },
        )
    }

    private suspend fun executeRename(
        operationId: String,
        op: FileOperation.Rename,
    ): OperationResult {
        val now = System.currentTimeMillis()
        val title = "Rename \"${op.target.name}\" to \"${op.newName}\""
        persistStart(operationId, OperationType.RENAME, OperationPriority.HIGH, ChecksumAlgorithm.NONE, ConflictResolution.ASK, title, op.target.name, null, 1, 0L, now)
        val provider = providerLookup.providerFor(op.target.reference.providerId)
        return provider.rename(op.target.reference, op.newName).fold(
            onSuccess = { renamed ->
                persistFinish(operationId, OperationStatus.COMPLETED, 1, 1, 0L, 0L, null)
                OperationResult(operationId, OperationStatus.COMPLETED, 1, 0, emptyList(), listOf(renamed.reference))
            },
            onFailure = { error ->
                val msg = error.message ?: "Rename failed."
                persistFinish(operationId, OperationStatus.FAILED, 0, 1, 0L, 0L, msg)
                OperationResult(operationId, OperationStatus.FAILED, 0, 0, listOf(OperationItemFailure(op.target.reference, op.target.name, msg)), message = msg)
            },
        )
    }

    private suspend fun executeDelete(
        operationId: String,
        op: FileOperation.Delete,
    ): OperationResult {
        val now = System.currentTimeMillis()
        val total = op.targets.size
        val title = if (total == 1) "Delete \"${op.targets.first().name}\"" else "Delete $total items"
        persistStart(
            operationId = operationId,
            type = OperationType.DELETE,
            priority = OperationPriority.NORMAL,
            checksumAlgorithm = ChecksumAlgorithm.NONE,
            conflictPolicy = ConflictResolution.ASK,
            title = title,
            sourceSummary = summarizeEntries(op.targets),
            destinationReference = null,
            totalItems = total,
            totalBytes = op.targets.sumOf { it.sizeBytes },
            startedAtMs = now,
        )

        var succeeded = 0
        val failures = mutableListOf<OperationItemFailure>()

        try {
            op.targets.forEachIndexed { index, entry ->
                publishProgress(
                    OperationProgress(
                        operationId = operationId,
                        type = OperationType.DELETE,
                        status = OperationStatus.RUNNING,
                        title = title,
                        currentItemName = entry.name,
                        completedItems = index,
                        totalItems = total,
                        completedBytes = 0L,
                        totalBytes = 0L,
                        bytesPerSecond = 0L,
                        canPause = false,
                        startedAtEpochMs = now,
                        updatedAtEpochMs = System.currentTimeMillis(),
                    ),
                )
                val provider = providerLookup.providerFor(entry.reference.providerId)
                provider.delete(entry.reference).fold(
                    onSuccess = {
                        succeeded++
                        journalStore.upsertItem(
                            OperationItemRecord(
                                operationId = operationId,
                                sourceReference = entry.reference,
                                destinationReference = null,
                                itemName = entry.name,
                                isDirectory = entry.isDirectory,
                                expectedBytes = entry.sizeBytes,
                                completedBytes = entry.sizeBytes,
                                status = OperationStatus.COMPLETED,
                            ),
                        )
                    },
                    onFailure = { err ->
                        val reason = err.message ?: "Unable to delete ${entry.name}"
                        failures += OperationItemFailure(entry.reference, entry.name, reason)
                        journalStore.upsertItem(
                            OperationItemRecord(
                                operationId = operationId,
                                sourceReference = entry.reference,
                                destinationReference = null,
                                itemName = entry.name,
                                isDirectory = entry.isDirectory,
                                expectedBytes = entry.sizeBytes,
                                completedBytes = 0L,
                                status = OperationStatus.FAILED,
                                errorMessage = reason,
                            ),
                        )
                    },
                )
            }

            val finalStatus = resolveFinalStatus(succeeded, skipped = 0, failures = failures)
            val errMsg = failures.firstOrNull()?.reason
            persistFinish(operationId, finalStatus, succeeded, total, 0L, 0L, errMsg)
            return OperationResult(operationId, finalStatus, succeeded, 0, failures, message = errMsg)
        } catch (cancel: CancellationException) {
            persistFinish(operationId, OperationStatus.CANCELLED, succeeded, total, 0L, 0L, "Cancelled by user")
            throw cancel
        }
    }

    private suspend fun executeTransfer(
        operationId: String,
        type: OperationType,
        sources: List<FileEntry>,
        destinationDirectory: StorageReference,
        defaultConflict: ConflictResolution,
        priority: OperationPriority,
        checksumAlgorithm: ChecksumAlgorithm,
        deleteSourceAfterVerify: Boolean,
        existingItemsBySource: Map<String, OperationItemRecord>,
        initialCompletedItems: Int = 0,
        initialCompletedBytes: Long = 0L,
    ): OperationResult {
        val startedAt = System.currentTimeMillis()
        val verb = if (deleteSourceAfterVerify) "Move" else "Copy"
        val title = if (sources.size == 1) "$verb \"${sources.first().name}\"" else "$verb ${sources.size} items"
        val dstProvider = providerLookup.providerFor(destinationDirectory.providerId)

        val dstCaps = dstProvider.capabilitiesOf(destinationDirectory)
        if (!dstCaps.canCreateChild && !dstCaps.canWrite) {
            val reason = "Destination folder does not allow writing files."
            persistStart(operationId, type, priority, checksumAlgorithm, defaultConflict, title, summarizeEntries(sources), destinationDirectory, sources.size, 0L, startedAt)
            persistFinish(operationId, OperationStatus.FAILED, 0, sources.size, 0L, 0L, reason)
            return OperationResult(
                operationId = operationId,
                status = OperationStatus.FAILED,
                succeededCount = 0,
                skippedCount = 0,
                failedItems = sources.map { OperationItemFailure(it.reference, it.name, reason) },
                message = reason,
            )
        }

        val estimate = estimateWork(sources)
        val totalItems = (initialCompletedItems + estimate.itemCount).coerceAtLeast(sources.size)
        val totalBytes = initialCompletedBytes + estimate.totalBytes

        persistStart(
            operationId = operationId,
            type = type,
            priority = priority,
            checksumAlgorithm = checksumAlgorithm,
            conflictPolicy = defaultConflict,
            title = title,
            sourceSummary = summarizeEntries(sources),
            destinationReference = destinationDirectory,
            totalItems = totalItems,
            totalBytes = totalBytes,
            startedAtMs = startedAt,
        )

        // Pre-register top-level sources in the item journal so process death at ANY point can recover them.
        val journal = mutableMapOf<String, OperationItemRecord>()
        if (existingItemsBySource.isEmpty()) {
            for (src in sources) {
                val record = OperationItemRecord(
                    operationId = operationId,
                    sourceReference = src.reference,
                    destinationReference = destinationDirectory,
                    itemName = src.name,
                    isDirectory = src.isDirectory,
                    expectedBytes = src.sizeBytes,
                    completedBytes = 0L,
                    status = OperationStatus.QUEUED,
                    sourceFingerprint = fingerprintOf(src),
                )
                val rowId = journalStore.upsertItem(record)
                journal[src.reference.stableKey] = if (rowId > 0L) record.copy(rowId = rowId) else record
            }
        }

        val bufferSize = runCatching { bufferBytesProvider() }.getOrDefault(BufferedStreamCopier.DEFAULT_BUFFER_BYTES)
        val pauseFlag = pauseFlags.computeIfAbsent(operationId) { AtomicBoolean(false) }
        val state = TransferCounters(
            durable = deleteSourceAfterVerify,
            resuming = existingItemsBySource.isNotEmpty(),
            resumeItems = existingItemsBySource,
            topLevelKeys = sources.mapTo(HashSet()) { it.reference.stableKey },
            journal = journal,
            operationId = operationId,
            type = type,
            priority = priority,
            checksumAlgorithm = checksumAlgorithm,
            title = title,
            totalItems = totalItems,
            totalBytes = totalBytes,
            startedAtMs = startedAt,
            stickyConflict = defaultConflict.takeIf { it != ConflictResolution.ASK },
            completedItems = initialCompletedItems,
            completedBytes = initialCompletedBytes,
            pauseFlag = pauseFlag,
        )

        try {
            for (source in sources) {
                if (pauseFlag.get()) throw OperationPausedException(state.completedBytes)

                val srcProvider = providerLookup.providerFor(source.reference.providerId)
                if (source.isDirectory && isDescendant(srcProvider, source.reference, destinationDirectory)) {
                    val reason = "Cannot ${verb.lowercase()} '${source.name}' into itself or a subfolder."
                    state.failures += OperationItemFailure(source.reference, source.name, reason)
                    saveItemState(
                        state = state,
                        source = source,
                        destination = destinationDirectory,
                        completedBytes = 0L,
                        status = OperationStatus.FAILED,
                        errorMessage = reason,
                    )
                    continue
                }

                transferTopLevelEntry(
                    srcProvider = srcProvider,
                    dstProvider = dstProvider,
                    source = source,
                    targetDirectory = destinationDirectory,
                    deleteSourceAfterVerify = deleteSourceAfterVerify,
                    bufferSize = bufferSize,
                    existingItem = existingItemsBySource[source.reference.stableKey],
                    state = state,
                )
            }

            val finalStatus = resolveFinalStatus(state.succeededItems, state.skippedItems, state.failures)
            val errMsg = state.failures.firstOrNull()?.reason
            persistFinish(
                operationId = operationId,
                status = finalStatus,
                completedItems = state.completedItems,
                totalItems = state.totalItems,
                completedBytes = state.completedBytes,
                totalBytes = state.totalBytes,
                errorMessage = errMsg,
            )
            return OperationResult(
                operationId = operationId,
                status = finalStatus,
                succeededCount = state.succeededItems,
                skippedCount = state.skippedItems,
                failedItems = state.failures,
                createdReferences = state.createdReferences,
                verifiedChecksums = state.verifiedChecksums,
                message = errMsg,
            )
        } catch (_: OperationPausedException) {
            persistPause(
                operationId = operationId,
                completedItems = state.completedItems,
                totalItems = state.totalItems,
                completedBytes = state.completedBytes,
                totalBytes = state.totalBytes,
            )
            return OperationResult(
                operationId = operationId,
                status = OperationStatus.PAUSED,
                succeededCount = state.succeededItems,
                skippedCount = state.skippedItems,
                failedItems = state.failures,
                createdReferences = state.createdReferences,
                verifiedChecksums = state.verifiedChecksums,
                message = "Paused by user",
            )
        } catch (cancel: CancellationException) {
            cleanupTempFilesForOperation(operationId)
            persistFinish(
                operationId = operationId,
                status = OperationStatus.CANCELLED,
                completedItems = state.completedItems,
                totalItems = state.totalItems,
                completedBytes = state.completedBytes,
                totalBytes = state.totalBytes,
                errorMessage = "Cancelled by user",
            )
            throw cancel
        }
    }

    private suspend fun transferTopLevelEntry(
        srcProvider: StorageProvider,
        dstProvider: StorageProvider,
        source: FileEntry,
        targetDirectory: StorageReference,
        deleteSourceAfterVerify: Boolean,
        bufferSize: Int,
        existingItem: OperationItemRecord?,
        state: TransferCounters,
    ) {
        if (alreadyTransferred(dstProvider, source, targetDirectory, state)) {
            if (deleteSourceAfterVerify) srcProvider.delete(source.reference)
            saveItemState(state = state, source = source, destination = targetDirectory, completedBytes = source.sizeBytes, status = OperationStatus.COMPLETED)
            return
        }
        val targetDecision = resolveTargetName(dstProvider, source, targetDirectory, state) ?: return
        val (targetName, replaceExisting) = targetDecision

        // Same-volume native atomic move (skip if checksum verification was explicitly requested on a single file
        // only when moving across providers; on same FileStore an atomic rename preserves identical inode/blocks).
        if (deleteSourceAfterVerify &&
            srcProvider.providerId == dstProvider.providerId &&
            state.checksumAlgorithm == ChecksumAlgorithm.NONE
        ) {
            val nativeAttempt = srcProvider.moveNative(
                source = source.reference,
                targetParent = targetDirectory,
                targetName = targetName,
                replace = replaceExisting,
            )
            if (nativeAttempt != null) {
                nativeAttempt.fold(
                    onSuccess = { moved ->
                        state.completedItems++
                        state.succeededItems++
                        state.completedBytes += source.sizeBytes
                        state.createdReferences += moved.reference
                        emitProgress(state, source.name)
                        saveItemState(
                            state = state,
                            source = source,
                            destination = moved.reference,
                            completedBytes = source.sizeBytes,
                            status = OperationStatus.COMPLETED,
                        )
                        return
                    },
                    onFailure = { /* Fall through to verified streaming copy-then-delete */ },
                )
            }
        }

        val verified = transferRecursive(
            srcProvider = srcProvider,
            dstProvider = dstProvider,
            source = source,
            targetDirectory = targetDirectory,
            resolvedTargetName = targetName,
            replaceExisting = replaceExisting,
            bufferSize = bufferSize,
            existingItem = existingItem,
            state = state,
        )

        if (deleteSourceAfterVerify && verified) {
            srcProvider.delete(source.reference).onFailure { err ->
                state.failures += OperationItemFailure(
                    sourceReference = source.reference,
                    itemName = source.name,
                    reason = "Copied safely, but failed to remove original: ${err.message}",
                )
            }
        }
    }

    private suspend fun transferRecursive(
        srcProvider: StorageProvider,
        dstProvider: StorageProvider,
        source: FileEntry,
        targetDirectory: StorageReference,
        resolvedTargetName: String,
        replaceExisting: Boolean,
        bufferSize: Int,
        existingItem: OperationItemRecord?,
        state: TransferCounters,
    ): Boolean {
        if (state.pauseFlag.get()) throw OperationPausedException(state.completedBytes)

        if (source.isDirectory) {
            emitProgress(state, source.name)
            val existingDirRef = dstProvider.resolveChild(targetDirectory, resolvedTargetName)
            val targetSubDir = if (existingDirRef != null && dstProvider.exists(existingDirRef)) {
                existingDirRef
            } else {
                val created = dstProvider.createDirectory(targetDirectory, resolvedTargetName)
                if (created.isFailure) {
                    val reason = created.exceptionOrNull()?.message ?: "Failed to create folder '$resolvedTargetName'"
                    state.failures += OperationItemFailure(source.reference, source.name, reason)
                    return false
                }
                created.getOrThrow().reference
            }

            state.createdReferences += targetSubDir
            val childrenResult = srcProvider.listChildren(source.reference, showHidden = true)
            if (childrenResult.isFailure) {
                val reason = childrenResult.exceptionOrNull()?.message ?: "Cannot list '${source.name}'"
                state.failures += OperationItemFailure(source.reference, source.name, reason)
                return false
            }

            var allChildrenVerified = true
            for (child in childrenResult.getOrThrow()) {
                if (alreadyTransferred(dstProvider, child, targetSubDir, state)) continue
                val childDecision = resolveTargetName(dstProvider, child, targetSubDir, state)
                if (childDecision == null) {
                    allChildrenVerified = false
                    continue
                }
                val ok = transferRecursive(
                    srcProvider = srcProvider,
                    dstProvider = dstProvider,
                    source = child,
                    targetDirectory = targetSubDir,
                    resolvedTargetName = childDecision.first,
                    replaceExisting = childDecision.second,
                    bufferSize = bufferSize,
                    existingItem = state.resumeItems[child.reference.stableKey],
                    state = state,
                )
                if (!ok) allChildrenVerified = false
            }

            if (allChildrenVerified) {
                state.completedItems++
                state.succeededItems++
                emitProgress(state, source.name)
                saveItemState(
                    state = state,
                    source = source,
                    destination = targetSubDir,
                    completedBytes = 0L,
                    status = OperationStatus.COMPLETED,
                )
            }
            return allChildrenVerified
        }

        return transferSingleFile(
            srcProvider = srcProvider,
            dstProvider = dstProvider,
            source = source,
            targetDirectory = targetDirectory,
            targetName = resolvedTargetName,
            replaceExisting = replaceExisting,
            bufferSize = bufferSize,
            existingItem = existingItem,
            state = state,
        )
    }

    private suspend fun transferSingleFile(
        srcProvider: StorageProvider,
        dstProvider: StorageProvider,
        source: FileEntry,
        targetDirectory: StorageReference,
        targetName: String,
        replaceExisting: Boolean,
        bufferSize: Int,
        existingItem: OperationItemRecord?,
        state: TransferCounters,
    ): Boolean {
        emitProgress(state, source.name)
        return if (dstProvider.providerId == LocalStorageProvider.PROVIDER_ID) {
            transferToLocalDestination(
                srcProvider = srcProvider,
                source = source,
                targetDirectory = targetDirectory,
                targetName = targetName,
                replaceExisting = replaceExisting,
                bufferSize = bufferSize,
                existingItem = existingItem,
                state = state,
            )
        } else {
            transferToGenericProviderDestination(
                srcProvider = srcProvider,
                dstProvider = dstProvider,
                source = source,
                targetDirectory = targetDirectory,
                targetName = targetName,
                replaceExisting = replaceExisting,
                bufferSize = bufferSize,
                state = state,
            )
        }
    }

    private suspend fun transferToLocalDestination(
        srcProvider: StorageProvider,
        source: FileEntry,
        targetDirectory: StorageReference,
        targetName: String,
        replaceExisting: Boolean,
        bufferSize: Int,
        existingItem: OperationItemRecord?,
        state: TransferCounters,
    ): Boolean {
        val dstDir = File(targetDirectory.id)
        val finalFile = File(dstDir, targetName)
        val currentFingerprint = fingerprintOf(source)

        // Check if we can safely resume from an existing partial temp file (local -> local only,
        // matching source fingerprint, valid partial length).
        val existingTemp = existingItem?.tempReference?.let(::File)
        val canResumeByteOffset = srcProvider.providerId == LocalStorageProvider.PROVIDER_ID &&
            existingTemp != null &&
            existingTemp.exists() &&
            existingItem.sourceFingerprint == currentFingerprint &&
            existingTemp.length() in 1L until source.sizeBytes

        val tempFile = if (canResumeByteOffset) {
            existingTemp
        } else {
            // Delete any stale temp file before starting cleanly from byte 0.
            existingTemp?.let { runCatching { Files.deleteIfExists(it.toPath()) } }
            File(dstDir, ".aetherpart-${UUID.randomUUID()}")
        }
        val startOffset = if (canResumeByteOffset) tempFile.length() else 0L
        if (startOffset > 0L) {
            state.completedBytes += startOffset
            emitProgress(state, source.name)
        }

        // Persist tempReference & fingerprint BEFORE streaming so process death mid-copy can resume!
        saveItemState(
            state = state,
            source = source,
            destination = StorageReference(LocalStorageProvider.PROVIDER_ID, finalFile.absolutePath),
            completedBytes = startOffset,
            status = OperationStatus.RUNNING,
            tempReference = tempFile.absolutePath,
            sourceFingerprint = currentFingerprint,
        )

        var bytesOnDisk = startOffset
        var sourceDigestHex: String? = null

        return try {
            val algorithm = state.checksumAlgorithm
            if (srcProvider.providerId == LocalStorageProvider.PROVIDER_ID) {
                val srcFile = File(source.reference.id)
                bytesOnDisk = copier.copyLocalResumable(
                    sourceFile = srcFile,
                    tempFile = tempFile,
                    startOffset = startOffset,
                    bufferBytes = bufferSize,
                    syncOnComplete = state.durable,
                    shouldPause = { state.pauseFlag.get() },
                ) { delta ->
                    state.completedBytes += delta
                    emitProgress(state, source.name)
                }
                if (algorithm != ChecksumAlgorithm.NONE) {
                    sourceDigestHex = checksumCalculator.computeForFile(srcFile, algorithm, bufferSize)
                }
            } else {
                val digest = algorithm.jcaName?.let { MessageDigest.getInstance(it) }
                srcProvider.openInputStream(source.reference).getOrThrow().use { inStream ->
                    FileOutputStream(tempFile).use { outStream ->
                        bytesOnDisk = copier.copy(
                            input = inStream,
                            output = outStream,
                            bufferBytes = bufferSize,
                            digest = digest,
                            shouldPause = { state.pauseFlag.get() },
                        ) { delta ->
                            state.completedBytes += delta
                            emitProgress(state, source.name)
                        }
                        if (state.durable) outStream.fd.sync()
                    }
                }
                sourceDigestHex = digest?.let { ChecksumCalculator.toHex(it.digest()) }
            }

            // 1. Verify byte length before publishing.
            val writtenLength = tempFile.length()
            if (writtenLength != bytesOnDisk || (source.sizeBytes > 0L && writtenLength != source.sizeBytes)) {
                throw IOException(
                    "Destination verification failed for '${source.name}' " +
                        "(expected ${source.sizeBytes} bytes, wrote $writtenLength bytes).",
                )
            }

            // 2. Optional cryptographic integrity verification before publishing.
            var verifiedDigest: String? = null
            if (algorithm != ChecksumAlgorithm.NONE && sourceDigestHex != null) {
                val destDigest = checksumCalculator.computeForFile(tempFile, algorithm, bufferSize)
                if (!destDigest.equals(sourceDigestHex, ignoreCase = true)) {
                    throw IOException(
                        "${algorithm.label} checksum mismatch for '${source.name}' " +
                            "(source=$sourceDigestHex, dest=$destDigest).",
                    )
                }
                verifiedDigest = destDigest
                state.verifiedChecksums[source.reference.stableKey] = destDigest
            }

            // 3. Publish atomically to final filename.
            val publishedPath = try {
                if (replaceExisting) {
                    Files.move(
                        tempFile.toPath(),
                        finalFile.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } else {
                    Files.move(tempFile.toPath(), finalFile.toPath(), StandardCopyOption.ATOMIC_MOVE)
                }
            } catch (_: AtomicMoveNotSupportedException) {
                if (replaceExisting) {
                    Files.move(tempFile.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } else {
                    Files.move(tempFile.toPath(), finalFile.toPath())
                }
            }

            if (source.lastModifiedEpochMs > 0L) {
                runCatching { publishedPath.toFile().setLastModified(source.lastModifiedEpochMs) }
            }

            val publishedRef = StorageReference(
                providerId = LocalStorageProvider.PROVIDER_ID,
                id = publishedPath.toFile().absolutePath,
                displayPath = publishedPath.toFile().absolutePath,
            )
            state.completedItems++
            state.succeededItems++
            state.createdReferences += publishedRef
            emitProgress(state, source.name)
            saveItemState(
                state = state,
                source = source,
                destination = publishedRef,
                completedBytes = writtenLength,
                status = OperationStatus.COMPLETED,
                tempReference = null,
                sourceFingerprint = currentFingerprint,
                verifiedChecksum = verifiedDigest,
            )
            true
        } catch (paused: OperationPausedException) {
            // Preserve temp file & exact offset on disk for resumable continuation!
            saveItemState(
                state = state,
                source = source,
                destination = StorageReference(LocalStorageProvider.PROVIDER_ID, finalFile.absolutePath),
                completedBytes = paused.bytesCopied,
                status = OperationStatus.PAUSED,
                tempReference = tempFile.absolutePath,
                sourceFingerprint = currentFingerprint,
            )
            throw paused
        } catch (cancel: CancellationException) {
            runCatching { Files.deleteIfExists(tempFile.toPath()) }
            throw cancel
        } catch (error: Throwable) {
            runCatching { Files.deleteIfExists(tempFile.toPath()) }
            val reason = error.message ?: "Failed writing '${source.name}'"
            state.failures += OperationItemFailure(source.reference, source.name, reason)
            saveItemState(
                state = state,
                source = source,
                destination = StorageReference(LocalStorageProvider.PROVIDER_ID, finalFile.absolutePath),
                completedBytes = bytesOnDisk,
                status = OperationStatus.FAILED,
                tempReference = null,
                sourceFingerprint = currentFingerprint,
                errorMessage = reason,
            )
            false
        }
    }

    private suspend fun transferToGenericProviderDestination(
        srcProvider: StorageProvider,
        dstProvider: StorageProvider,
        source: FileEntry,
        targetDirectory: StorageReference,
        targetName: String,
        replaceExisting: Boolean,
        bufferSize: Int,
        state: TransferCounters,
    ): Boolean {
        var createdRef: StorageReference? = null
        var bytesCopied = 0L

        return try {
            val existingRef = dstProvider.resolveChild(targetDirectory, targetName)
            val destinationRef = if (existingRef != null && dstProvider.exists(existingRef)) {
                if (!replaceExisting) throw IOException("Target '$targetName' already exists.")
                existingRef
            } else {
                val created = dstProvider.createFile(
                    parent = targetDirectory,
                    name = targetName,
                    mimeType = source.mimeType ?: "application/octet-stream",
                ).getOrThrow()
                createdRef = created.reference
                created.reference
            }

            val algorithm = state.checksumAlgorithm
            val digest = algorithm.jcaName?.let { MessageDigest.getInstance(it) }

            srcProvider.openInputStream(source.reference).getOrThrow().use { inStream ->
                dstProvider.openOutputStream(destinationRef, append = false).getOrThrow().use { outStream ->
                    bytesCopied = copier.copy(
                        input = inStream,
                        output = outStream,
                        bufferBytes = bufferSize,
                        digest = digest,
                        shouldPause = { state.pauseFlag.get() },
                    ) { delta ->
                        state.completedBytes += delta
                        emitProgress(state, source.name)
                    }
                }
            }

            if (source.sizeBytes > 0L && bytesCopied != source.sizeBytes) {
                throw IOException("Incomplete write for '${source.name}' ($bytesCopied / ${source.sizeBytes} bytes).")
            }

            var verifiedDigest: String? = null
            if (algorithm != ChecksumAlgorithm.NONE && digest != null) {
                val expectedHex = ChecksumCalculator.toHex(digest.digest())
                val actualHex = dstProvider.openInputStream(destinationRef).getOrThrow().use { destIn ->
                    checksumCalculator.compute(destIn, algorithm, bufferSize)
                }
                if (!actualHex.equals(expectedHex, ignoreCase = true)) {
                    throw IOException("${algorithm.label} checksum mismatch on destination for '${source.name}'.")
                }
                verifiedDigest = actualHex
                state.verifiedChecksums[source.reference.stableKey] = actualHex
            }

            state.completedItems++
            state.succeededItems++
            state.createdReferences += destinationRef
            emitProgress(state, source.name)
            saveItemState(
                state = state,
                source = source,
                destination = destinationRef,
                completedBytes = bytesCopied,
                status = OperationStatus.COMPLETED,
                verifiedChecksum = verifiedDigest,
            )
            true
        } catch (paused: OperationPausedException) {
            // Non-seekable provider (e.g., SAF): clean up partial output and mark for safe file-level restart.
            createdRef?.let { runCatching { dstProvider.delete(it) } }
            saveItemState(
                state = state,
                source = source,
                destination = targetDirectory,
                completedBytes = 0L,
                status = OperationStatus.PAUSED,
                tempReference = null,
            )
            throw paused
        } catch (cancel: CancellationException) {
            createdRef?.let { runCatching { dstProvider.delete(it) } }
            throw cancel
        } catch (error: Throwable) {
            createdRef?.let { runCatching { dstProvider.delete(it) } }
            val reason = error.message ?: "Failed transferring '${source.name}'"
            state.failures += OperationItemFailure(source.reference, source.name, reason)
            saveItemState(
                state = state,
                source = source,
                destination = createdRef ?: targetDirectory,
                completedBytes = bytesCopied,
                status = OperationStatus.FAILED,
                errorMessage = reason,
            )
            false
        }
    }

    private suspend fun resolveTargetName(
        dstProvider: StorageProvider,
        source: FileEntry,
        targetDirectory: StorageReference,
        state: TransferCounters,
    ): Pair<String, Boolean>? {
        val candidateRef = dstProvider.resolveChild(targetDirectory, source.name)
        val hasCollision = candidateRef != null && dstProvider.exists(candidateRef)
        if (!hasCollision) return source.name to false

        val existingMeta = dstProvider.stat(candidateRef).getOrNull()?.entry
        // Resuming: the folder at the destination is the one this job started, so continue filling it.
        if (state.resuming && source.isDirectory && existingMeta?.isDirectory == true) return source.name to false
        val resolution = state.stickyConflict ?: requestConflictDecision(
            operationId = state.operationId,
            source = source,
            existing = existingMeta ?: source.copy(reference = candidateRef),
        ).let { decision ->
            if (decision.applyToAll && decision.resolution != ConflictResolution.RENAME) {
                state.stickyConflict = decision.resolution
            }
            val customName = decision.customName
            if (decision.resolution == ConflictResolution.RENAME && !customName.isNullOrBlank()) {
                val validated = FileFormatters.validateFileName(customName).getOrNull()
                if (validated != null) return validated to false
            }
            decision.resolution
        }

        return when (resolution) {
            ConflictResolution.SKIP -> {
                state.skippedItems++
                state.completedItems++
                emitProgress(state, source.name)
                null
            }
            ConflictResolution.REPLACE -> {
                if (candidateRef == source.reference) {
                    computeUniqueName(dstProvider, targetDirectory, source) to false
                } else {
                    source.name to true
                }
            }
            ConflictResolution.KEEP_BOTH,
            ConflictResolution.ASK,
            ConflictResolution.RENAME,
            -> computeUniqueName(dstProvider, targetDirectory, source) to false
        }
    }

    private suspend fun computeUniqueName(
        dstProvider: StorageProvider,
        targetDirectory: StorageReference,
        source: FileEntry,
    ): String {
        val existingNames = dstProvider.listChildren(targetDirectory, showHidden = true)
            .getOrDefault(emptyList())
            .map { it.name }
            .toSet()
        return FileFormatters.generateUniqueName(source.name, source.isDirectory, existingNames)
    }

    private suspend fun requestConflictDecision(
        operationId: String,
        source: FileEntry,
        existing: FileEntry,
    ): ConflictDecision = conflictMutex.withLock {
        val deferred = CompletableDeferred<ConflictDecision>()
        pendingConflictDeferred = deferred
        _pendingConflict.value = ConflictPrompt(operationId, source, existing)
        try {
            deferred.await()
        } finally {
            if (pendingConflictDeferred === deferred) {
                pendingConflictDeferred = null
                _pendingConflict.value = null
            }
        }
    }

    private suspend fun cleanupTempFilesForOperation(operationId: String) {
        val items = journalStore.getItemsForOperation(operationId)
        for (item in items) {
            item.tempReference?.let { path ->
                runCatching { Files.deleteIfExists(File(path).toPath()) }
            }
        }
    }

    /**
     * Journals one item. Small files inside a folder are not journalled: they cost two database
     * writes each, and a resume walks their folder again and keeps whatever already arrived intact
     * (see [alreadyTransferred]). Top-level items and files big enough to resume mid-way always are.
     */
    private suspend fun saveItemState(
        state: TransferCounters,
        source: FileEntry,
        destination: StorageReference?,
        completedBytes: Long,
        status: OperationStatus,
        tempReference: String? = null,
        sourceFingerprint: String? = fingerprintOf(source),
        verifiedChecksum: String? = null,
        errorMessage: String? = null,
    ) {
        val key = source.reference.stableKey
        val existing = state.journal[key] ?: state.resumeItems[key]
        if (existing == null && key !in state.topLevelKeys && source.sizeBytes < JOURNAL_MIN_BYTES) return
        val record = OperationItemRecord(
            rowId = existing?.rowId ?: 0L,
            operationId = state.operationId,
            sourceReference = source.reference,
            destinationReference = destination,
            itemName = source.name,
            isDirectory = source.isDirectory,
            expectedBytes = source.sizeBytes,
            completedBytes = completedBytes,
            status = status,
            tempReference = tempReference,
            sourceFingerprint = sourceFingerprint,
            verifiedChecksum = verifiedChecksum ?: existing?.verifiedChecksum,
            retryCount = if (status == OperationStatus.FAILED) (existing?.retryCount ?: 0) + 1 else (existing?.retryCount ?: 0),
            errorMessage = errorMessage,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        val rowId = journalStore.upsertItem(record)
        state.journal[key] = if (record.rowId == 0L && rowId > 0L) record.copy(rowId = rowId) else record
    }

    /**
     * On resume / retry, a file already at the destination with the same size (and, on local storage,
     * the same modified time we stamped on it) arrived before the interruption: count it, don't redo it.
     */
    private suspend fun alreadyTransferred(
        dstProvider: StorageProvider,
        source: FileEntry,
        targetDirectory: StorageReference,
        state: TransferCounters,
    ): Boolean {
        if (!state.resuming || source.isDirectory) return false
        val ref = dstProvider.resolveChild(targetDirectory, source.name) ?: return false
        val existing = dstProvider.stat(ref).getOrNull()?.entry ?: return false
        if (existing.isDirectory || existing.sizeBytes != source.sizeBytes) return false
        val checkTime = dstProvider.providerId == LocalStorageProvider.PROVIDER_ID &&
            source.lastModifiedEpochMs > 0L && existing.lastModifiedEpochMs > 0L
        if (checkTime && abs(existing.lastModifiedEpochMs - source.lastModifiedEpochMs) > MTIME_TOLERANCE_MS) return false
        if (state.resumeItems[source.reference.stableKey]?.status != OperationStatus.COMPLETED) {
            state.completedItems++
            state.succeededItems++
            state.completedBytes += source.sizeBytes
        }
        state.createdReferences += existing.reference
        return true
    }

    private fun isUnder(child: StorageReference, parent: StorageReference): Boolean {
        if (child.providerId != parent.providerId || child == parent) return false
        fun under(path: String, root: String) = root.isNotEmpty() && path.startsWith(root.trimEnd('/') + "/")
        return under(child.id, parent.id) || under(child.displayPath, parent.displayPath)
    }

    private fun fingerprintOf(entry: FileEntry): String = "${entry.sizeBytes}:${entry.lastModifiedEpochMs}"

    private fun isDescendant(
        provider: StorageProvider,
        sourceDir: StorageReference,
        candidateDir: StorageReference,
    ): Boolean {
        if (sourceDir == candidateDir) return true
        if (provider is LocalStorageProvider) {
            return provider.isSameOrDescendant(sourceDir, candidateDir)
        }
        if (sourceDir.providerId == candidateDir.providerId) {
            val normalizedSrc = sourceDir.displayPath.trimEnd('/')
            val normalizedDst = candidateDir.displayPath.trimEnd('/')
            if (normalizedSrc.isNotEmpty() &&
                (normalizedDst == normalizedSrc || normalizedDst.startsWith("$normalizedSrc/"))
            ) {
                return true
            }
        }
        return false
    }

    private suspend fun estimateWork(sources: List<FileEntry>): WorkEstimate {
        var count = 0
        var bytes = 0L
        val stack = ArrayDeque(sources)
        while (stack.isNotEmpty() && count < MAX_PRECOUNT_ITEMS) {
            val entry = stack.removeFirst()
            count++
            if (entry.isDirectory) {
                val provider = providerLookup.providerFor(entry.reference.providerId)
                val children = provider.listChildren(entry.reference, showHidden = true).getOrDefault(emptyList())
                stack.addAll(children)
            } else {
                bytes += entry.sizeBytes.coerceAtLeast(0L)
            }
        }
        return WorkEstimate(itemCount = count, totalBytes = bytes)
    }

    private suspend fun persistStart(
        operationId: String,
        type: OperationType,
        priority: OperationPriority,
        checksumAlgorithm: ChecksumAlgorithm,
        conflictPolicy: ConflictResolution,
        title: String,
        sourceSummary: String,
        destinationReference: StorageReference?,
        totalItems: Int,
        totalBytes: Long,
        startedAtMs: Long,
    ) {
        val progress = OperationProgress(
            operationId = operationId,
            type = type,
            status = OperationStatus.RUNNING,
            priority = priority,
            checksumAlgorithm = checksumAlgorithm,
            title = title,
            currentItemName = null,
            completedItems = 0,
            totalItems = totalItems,
            completedBytes = 0L,
            totalBytes = totalBytes,
            bytesPerSecond = 0L,
            canPause = type == OperationType.COPY || type == OperationType.MOVE,
            startedAtEpochMs = startedAtMs,
            updatedAtEpochMs = startedAtMs,
        )
        publishProgress(progress)
        journalStore.upsertRecord(
            OperationJournalRecord(
                id = operationId,
                type = type,
                status = OperationStatus.RUNNING,
                priority = priority,
                checksumAlgorithm = checksumAlgorithm,
                conflictPolicy = conflictPolicy,
                title = title,
                sourceSummary = sourceSummary,
                destinationSummary = destinationReference?.displayPath,
                destinationReference = destinationReference,
                totalItems = totalItems,
                completedItems = 0,
                totalBytes = totalBytes,
                completedBytes = 0L,
                errorMessage = null,
                recoveryMessage = null,
                createdAtEpochMs = startedAtMs,
                updatedAtEpochMs = startedAtMs,
            ),
        )
    }

    private suspend fun persistPause(
        operationId: String,
        completedItems: Int,
        totalItems: Int,
        completedBytes: Long,
        totalBytes: Long,
    ) {
        _activeOperations.update { list -> list.filterNot { it.operationId == operationId } }
        val now = System.currentTimeMillis()
        journalStore.updateProgress(
            operationId = operationId,
            status = OperationStatus.PAUSED,
            completedItems = completedItems,
            totalItems = totalItems,
            completedBytes = completedBytes,
            totalBytes = totalBytes,
            errorMessage = null,
            recoveryMessage = "Paused — tap Resume to continue.",
            updatedAtEpochMs = now,
        )
        journalStore.getRecord(operationId)?.let(notificationSink::onFinished)
    }

    private suspend fun persistFinish(
        operationId: String,
        status: OperationStatus,
        completedItems: Int,
        totalItems: Int,
        completedBytes: Long,
        totalBytes: Long,
        errorMessage: String?,
    ) {
        _activeOperations.update { list -> list.filterNot { it.operationId == operationId } }
        journalStore.updateProgress(
            operationId = operationId,
            status = status,
            completedItems = completedItems,
            totalItems = totalItems,
            completedBytes = completedBytes,
            totalBytes = totalBytes,
            errorMessage = errorMessage,
            recoveryMessage = null,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        journalStore.getRecord(operationId)?.let(notificationSink::onFinished)
        // Do not store finished/cancelled transfer history; only retain paused/failed items for resume/retry.
        if (status == OperationStatus.COMPLETED || status == OperationStatus.CANCELLED) {
            journalStore.deleteRecord(operationId)
        }
    }

    private fun emitProgress(state: TransferCounters, currentName: String) {
        val now = System.currentTimeMillis()
        if (now - state.lastEmitMs < EMIT_INTERVAL_MS) return
        state.lastEmitMs = now
        val elapsedSec = ((now - state.startedAtMs).coerceAtLeast(1L)) / 1000.0
        val bps = (state.completedBytes / elapsedSec).toLong().coerceAtLeast(0L)
        publishProgress(
            OperationProgress(
                operationId = state.operationId,
                type = state.type,
                status = OperationStatus.RUNNING,
                priority = state.priority,
                checksumAlgorithm = state.checksumAlgorithm,
                title = state.title,
                currentItemName = currentName,
                completedItems = state.completedItems,
                totalItems = state.totalItems,
                completedBytes = state.completedBytes,
                totalBytes = state.totalBytes,
                bytesPerSecond = bps,
                canPause = state.type == OperationType.COPY || state.type == OperationType.MOVE,
                startedAtEpochMs = state.startedAtMs,
                updatedAtEpochMs = now,
            ),
        )
    }

    private fun publishProgress(progress: OperationProgress) {
        _activeOperations.update { list ->
            val filtered = list.filterNot { it.operationId == progress.operationId }
            listOf(progress) + filtered
        }
        notificationSink.onProgress(progress)
    }

    private fun resolveFinalStatus(
        succeeded: Int,
        skipped: Int,
        failures: List<OperationItemFailure>,
    ): OperationStatus = when {
        failures.isEmpty() -> OperationStatus.COMPLETED
        succeeded > 0 || skipped > 0 -> OperationStatus.PARTIAL_FAILURE
        else -> OperationStatus.FAILED
    }

    private fun priorityOf(op: FileOperation): OperationPriority = when (op) {
        is FileOperation.Copy -> op.priority
        is FileOperation.Move -> op.priority
        else -> OperationPriority.HIGH
    }

    private fun typeOf(op: FileOperation): OperationType = when (op) {
        is FileOperation.Copy -> OperationType.COPY
        is FileOperation.Move -> OperationType.MOVE
        is FileOperation.Delete -> OperationType.DELETE
        is FileOperation.Trash -> OperationType.TRASH
        is FileOperation.Rename -> OperationType.RENAME
        is FileOperation.CreateFolder -> OperationType.CREATE_FOLDER
        is FileOperation.CreateFile -> OperationType.CREATE_FILE
    }

    private fun checksumOf(op: FileOperation): ChecksumAlgorithm? = when (op) {
        is FileOperation.Copy -> op.checksumAlgorithm
        is FileOperation.Move -> op.checksumAlgorithm
        else -> ChecksumAlgorithm.NONE
    }

    private fun titleOf(op: FileOperation): String = when (op) {
        is FileOperation.Copy -> if (op.sources.size == 1) "Copy \"${op.sources.first().name}\"" else "Copy ${op.sources.size} items"
        is FileOperation.Move -> if (op.sources.size == 1) "Move \"${op.sources.first().name}\"" else "Move ${op.sources.size} items"
        is FileOperation.Delete -> if (op.targets.size == 1) "Delete \"${op.targets.first().name}\"" else "Delete ${op.targets.size} items"
        is FileOperation.Trash -> if (op.targets.size == 1) "Recycle \"${op.targets.first().name}\"" else "Recycle ${op.targets.size} items"
        is FileOperation.Rename -> "Rename \"${op.target.name}\""
        is FileOperation.CreateFolder -> "Create folder \"${op.name}\""
        is FileOperation.CreateFile -> "Create file \"${op.name}\""
    }

    private fun itemCountHint(op: FileOperation): Int = when (op) {
        is FileOperation.Copy -> op.sources.size
        is FileOperation.Move -> op.sources.size
        is FileOperation.Delete -> op.targets.size
        is FileOperation.Trash -> op.targets.size
        else -> 1
    }

    private fun summarizeEntries(entries: List<FileEntry>): String = when {
        entries.isEmpty() -> ""
        entries.size == 1 -> entries.first().name
        else -> "${entries.first().name} and ${entries.size - 1} more"
    }

    private data class QueuedTask(
        val operationId: String,
        val priority: OperationPriority,
        val sequence: Long,
        val runner: suspend () -> OperationResult,
        val onComplete: ((OperationResult) -> Unit)?,
    )

    private data class WorkEstimate(
        val itemCount: Int,
        val totalBytes: Long,
    )

    private class TransferCounters(
        val operationId: String,
        val type: OperationType,
        val priority: OperationPriority,
        val checksumAlgorithm: ChecksumAlgorithm,
        val title: String,
        val totalItems: Int,
        val totalBytes: Long,
        val startedAtMs: Long,
        var stickyConflict: ConflictResolution?,
        var completedItems: Int = 0,
        var succeededItems: Int = 0,
        var skippedItems: Int = 0,
        var completedBytes: Long = 0L,
        val pauseFlag: AtomicBoolean,
        /** Moves delete the source afterwards, so their copies are forced to disk first. */
        val durable: Boolean,
        val resuming: Boolean,
        val resumeItems: Map<String, OperationItemRecord>,
        val topLevelKeys: Set<String>,
        val journal: MutableMap<String, OperationItemRecord>,
        var lastEmitMs: Long = 0L,
        val failures: MutableList<OperationItemFailure> = mutableListOf(),
        val createdReferences: MutableList<StorageReference> = mutableListOf(),
        val verifiedChecksums: MutableMap<String, String> = mutableMapOf(),
    )

    private companion object {
        const val MAX_PRECOUNT_ITEMS = 25_000
        const val FAST_BUFFER_BYTES = 1024 * 1024
        const val MAX_CONCURRENT_JOBS = 4
        const val JOURNAL_MIN_BYTES = 16L * 1024 * 1024
        const val MTIME_TOLERANCE_MS = 2_000L
        const val EMIT_INTERVAL_MS = 150L
    }
}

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
import app.aetherfiles.core.model.runSuspendCatching
import app.aetherfiles.core.storage.local.LocalStorageProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
import java.util.Locale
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

    /** Operations queued or running; a second Resume or Retry tap must not run the same journal twice. */
    private val scheduledIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Cancelled before they reached the queue; dropped instead of started when they get there. */
    private val cancelledBeforeStart: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val pauseFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val conflictMutex = Mutex()
    private val conflictStateLock = Any()

    private data class ActiveConflict(
        val operationId: String,
        val promptId: String,
        val deferred: CompletableDeferred<ConflictDecision>,
    )

    private var activeConflict: ActiveConflict? = null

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

    fun resolveConflict(decision: ConflictDecision, promptId: String? = null) {
        val target = synchronized(conflictStateLock) {
            val current = activeConflict ?: return
            if (promptId != null && current.promptId != promptId) return
            activeConflict = null
            _pendingConflict.value = null
            current
        }
        target.deferred.complete(decision)
    }

    fun pauseOperation(operationId: String) {
        pauseFlags.computeIfAbsent(operationId) { AtomicBoolean(false) }.set(true)
        val blocked = synchronized(conflictStateLock) {
            val current = activeConflict
            if (current != null && current.operationId == operationId) {
                activeConflict = null
                _pendingConflict.value = null
                current
            } else {
                null
            }
        }
        blocked?.deferred?.completeExceptionally(OperationPausedException(0L))
    }

    /** Pauses every running copy and move; each keeps its journal and resumes where it stopped. */
    fun pauseAllTransfers() {
        _activeOperations.value
            .filter { it.type == OperationType.COPY || it.type == OperationType.MOVE }
            .forEach { pauseOperation(it.operationId) }
    }

    fun cancelOperation(operationId: String) {
        pauseFlags.remove(operationId)
        val active = activeJobs[operationId]
        if (active != null) {
            active.cancel(CancellationException("Cancelled by user"))
            return
        }
        // Coordinate under queueMutex so we never delete a running job's journal or temp files.
        engineScope.launch {
            var runningJob: Job? = null
            val removedQueued = queueMutex.withLock {
                runningJob = activeJobs[operationId]
                if (runningJob != null) {
                    false
                } else {
                    val removed = pendingQueue.removeIf { it.operationId == operationId }
                    if (removed) {
                        scheduledIds.remove(operationId)
                        cancelledBeforeStart.remove(operationId)
                    } else if (operationId in scheduledIds) {
                        cancelledBeforeStart += operationId
                    }
                    removed
                }
            }
            if (runningJob != null) {
                runningJob.cancel(CancellationException("Cancelled by user"))
                return@launch
            }
            val shouldCleanupJournal = removedQueued || operationId !in scheduledIds
            if (shouldCleanupJournal) {
                val record = journalStore.getRecord(operationId)
                if (removedQueued || record != null) {
                    val touched = record?.let { journalledDirectories(it) }.orEmpty()
                    cleanupTempFilesForOperation(operationId)
                    journalStore.deleteRecord(operationId)
                    changeNotifier.notifyChanged(touched)
                    _activeOperations.update { list -> list.filterNot { it.operationId == operationId } }
                    notificationSink.onRemoved(operationId)
                }
            }
        }
    }

    suspend fun clearHistory() {
        journalStore.clearFinishedHistory()
    }

    /** True while [operationId] is queued or running. */
    fun isScheduled(operationId: String): Boolean = operationId in scheduledIds

    fun dismissRecoveryBanner() {
        _recoveredCount.value = 0
    }

    /**
     * Inspects Room journal after an app restart or process termination.
     * Interrupted Copy/Move jobs are transitioned to PAUSED with a clear recovery note
     * instead of being silently dropped; non-resumable jobs are marked FAILED with explanation.
     */
    suspend fun recoverInterruptedOperations(): Int = withContext(ioDispatcher) {
        val now = System.currentTimeMillis()
        // Failed and partly failed transfers stay retryable for a while; only old ones are dropped.
        journalStore.pruneFinishedHistory(olderThanEpochMs = now - FINISHED_HISTORY_RETENTION_MS)
        val inFlight = journalStore.getInFlightRecords()
        var recovered = 0
        for (record in inFlight) {
            if (activeJobs.containsKey(record.id) || record.id in scheduledIds) continue
            if (record.type == OperationType.TRASH) {
                journalStore.deleteRecord(record.id)
                continue
            }
            val canResume = record.type == OperationType.COPY || record.type == OperationType.MOVE
            // The process died before the job could report what it had already moved.
            changeNotifier.notifyChanged(journalledDirectories(record))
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

        scheduledIds += operationId
        engineScope.launch {
            val queued = queueMutex.withLock {
                if (cancelledBeforeStart.remove(operationId)) {
                    scheduledIds.remove(operationId)
                    false
                } else {
                    pendingQueue.add(task)
                    true
                }
            }
            if (!queued) return@launch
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
    ): Boolean = scheduleFromJournal(operationId, isRetry = false, onComplete = onComplete)

    /**
     * Retries a FAILED, PARTIAL_FAILURE, or CANCELLED Copy/Move operation from its journal.
     */
    fun retryOperation(
        operationId: String,
        onComplete: ((OperationResult) -> Unit)? = null,
    ): Boolean = scheduleFromJournal(operationId, isRetry = true, onComplete = onComplete)

    private fun scheduleFromJournal(
        operationId: String,
        isRetry: Boolean,
        onComplete: ((OperationResult) -> Unit)?,
    ): Boolean {
        if (!scheduledIds.add(operationId)) return false
        engineScope.launch {
            val record = journalStore.getRecord(operationId)
            val allowed = record != null && if (isRetry) record.isRetryable else record.isResumable
            if (!allowed) {
                scheduledIds.remove(operationId)
                cancelledBeforeStart.remove(operationId)
                return@launch
            }
            pauseFlags.remove(operationId)
            val task = QueuedTask(
                operationId = operationId,
                priority = record.priority,
                sequence = sequenceGen.incrementAndGet(),
                // Read again when the task starts: an earlier run may have advanced the journal meanwhile.
                runner = {
                    val latest = journalStore.getRecord(operationId) ?: record
                    executeResumeOrRetry(latest, isRetry = isRetry)
                },
                onComplete = onComplete,
            )
            val queued = queueMutex.withLock {
                if (cancelledBeforeStart.remove(operationId)) {
                    scheduledIds.remove(operationId)
                    false
                } else {
                    pendingQueue.add(task)
                    true
                }
            }
            if (!queued) {
                discardCancelled(operationId)
                return@launch
            }
            val now = System.currentTimeMillis()
            publishProgress(
                OperationProgress(
                    operationId = operationId,
                    type = record.type,
                    status = OperationStatus.QUEUED,
                    priority = record.priority,
                    checksumAlgorithm = record.checksumAlgorithm,
                    title = record.title,
                    currentItemName = "Queued...",
                    completedItems = record.completedItems,
                    totalItems = record.totalItems,
                    completedBytes = record.completedBytes,
                    totalBytes = record.totalBytes,
                    bytesPerSecond = 0L,
                    canPause = record.type == OperationType.COPY || record.type == OperationType.MOVE,
                    startedAtEpochMs = now,
                    updatedAtEpochMs = now,
                ),
            )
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
        scheduledIds += operationId
        try {
            executeInternal(operation, operationId)
        } finally {
            scheduledIds.remove(operationId)
            pauseFlags.remove(operationId)
            _activeOperations.update { list -> list.filterNot { it.operationId == operationId } }
        }
    }

    /**
     * Deterministic suspend version of resume for tests and callers awaiting completion.
     */
    suspend fun resumeOperationAndAwait(operationId: String): OperationResult =
        runFromJournalAndAwait(operationId, isRetry = false)

    suspend fun retryOperationAndAwait(operationId: String): OperationResult =
        runFromJournalAndAwait(operationId, isRetry = true)

    private suspend fun runFromJournalAndAwait(operationId: String, isRetry: Boolean): OperationResult =
        withContext(ioDispatcher) {
            fun failed(message: String) = OperationResult(
                operationId = operationId,
                status = OperationStatus.FAILED,
                succeededCount = 0,
                skippedCount = 0,
                failedItems = emptyList(),
                message = message,
            )
            if (!scheduledIds.add(operationId)) return@withContext failed("This transfer is already running.")
            try {
                val record = journalStore.getRecord(operationId) ?: return@withContext failed("Operation record not found.")
                pauseFlags.remove(operationId)
                executeResumeOrRetry(record, isRetry = isRetry)
            } finally {
                scheduledIds.remove(operationId)
                pauseFlags.remove(operationId)
            }
        }

    private suspend fun pumpQueue() {
        val maxConcurrent = runCatching { maxConcurrencyProvider() }.getOrDefault(2).coerceIn(1, 4)
        val toStart = mutableListOf<Job>()
        val dropped = mutableListOf<String>()
        queueMutex.withLock {
            while (runningCount < maxConcurrent && pendingQueue.isNotEmpty()) {
                val task = pendingQueue.poll() ?: break
                if (cancelledBeforeStart.remove(task.operationId)) {
                    dropped += task.operationId
                    continue
                }
                runningCount++
                val started = AtomicBoolean(false)
                // Registered while still under the queue lock: a Cancel that no longer finds the task
                // in the queue always finds its job, instead of missing it and letting it run.
                val job = engineScope.launch(start = CoroutineStart.LAZY) {
                    started.set(true)
                    val result = task.runner()
                    // Release scheduling guards before invoking onComplete so an immediate Resume/Retry tap succeeds.
                    activeJobs.remove(task.operationId)
                    pauseFlags.remove(task.operationId)
                    scheduledIds.remove(task.operationId)
                    task.onComplete?.invoke(result)
                }
                activeJobs[task.operationId] = job
                // Not a finally block: a job cancelled before it starts never runs its body, but must
                // still free its slot, or the queue stops starting work.
                job.invokeOnCompletion { cause ->
                    // engineScope is never cancelled, so this cleanup always runs to the end.
                    engineScope.launch {
                        if (cause is CancellationException && !started.get()) discardCancelled(task.operationId)
                        // Ended without a final record: its "Queued" or progress notification must not stay up.
                        if (cause != null) notificationSink.onRemoved(task.operationId)
                        activeJobs.remove(task.operationId)
                        pauseFlags.remove(task.operationId)
                        scheduledIds.remove(task.operationId)
                        _activeOperations.update { list -> list.filterNot { it.operationId == task.operationId } }
                        queueMutex.withLock { runningCount = (runningCount - 1).coerceAtLeast(0) }
                        pumpQueue()
                    }
                }
                toStart += job
            }
        }
        for (operationId in dropped) {
            discardCancelled(operationId)
            scheduledIds.remove(operationId)
            _activeOperations.update { list -> list.filterNot { it.operationId == operationId } }
            notificationSink.onRemoved(operationId)
        }
        toStart.forEach { it.start() }
    }

    /** Clears the journal of an operation cancelled before it ran, as a Cancel of a paused one does. */
    private suspend fun discardCancelled(operationId: String) {
        if (journalStore.getRecord(operationId) == null) return
        cleanupTempFilesForOperation(operationId)
        journalStore.deleteRecord(operationId)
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
            changeNotifier.notifyChanged(journalledDirectories(record, persistedItems))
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

        val effectiveConflict = record.conflictPolicy

        val affectedDirs = buildList {
            addAll(journalledDirectories(record, persistedItems))
            if (record.type == OperationType.MOVE) {
                remainingSources.mapNotNullTo(this) { it.parentReference }
            }
        }
        return try {
            executeTransfer(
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
        } finally {
            changeNotifier.notifyChanged(affectedDirs)
        }
    }

    /** Folders a journalled copy or move may have changed: its destination, and for a move the sources' local folders. */
    private suspend fun journalledDirectories(
        record: OperationJournalRecord,
        items: List<OperationItemRecord>? = null,
    ): List<StorageReference> = buildList {
        record.destinationReference?.let(::add)
        if (record.type == OperationType.MOVE) {
            val sources = items ?: runSuspendCatching { journalStore.getItemsForOperation(record.id) }.getOrDefault(emptyList())
            sources.mapNotNullTo(this) { item ->
                item.sourceReference.takeIf { it.providerId == LocalStorageProvider.PROVIDER_ID }
                    ?.let { File(it.id).parent }
                    ?.let { StorageReference(LocalStorageProvider.PROVIDER_ID, it, it) }
            }
        }
    }.distinctBy { it.stableKey }

    private suspend fun executeCreateFolder(
        operationId: String,
        op: FileOperation.CreateFolder,
    ): OperationResult {
        val now = System.currentTimeMillis()
        val title = "Create folder \"${op.name}\""
        persistStart(operationId, OperationType.CREATE_FOLDER, OperationPriority.HIGH, ChecksumAlgorithm.NONE, ConflictResolution.ASK, title, op.name, op.parent, 1, 0L, now)
        return try {
            val provider = providerLookup.providerFor(op.parent.providerId)
            provider.createDirectory(op.parent, op.name.trim()).fold(
                onSuccess = { created ->
                    persistFinish(operationId, OperationStatus.COMPLETED, 1, 1, 0L, 0L, null)
                    OperationResult(operationId, OperationStatus.COMPLETED, 1, 0, emptyList(), listOf(created.reference))
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    val msg = error.message ?: "Failed to create folder."
                    persistFinish(operationId, OperationStatus.FAILED, 0, 1, 0L, 0L, msg)
                    OperationResult(operationId, OperationStatus.FAILED, 0, 0, listOf(OperationItemFailure(op.parent, op.name, msg)), message = msg)
                },
            )
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
                persistFinish(operationId, OperationStatus.CANCELLED, 0, 1, 0L, 0L, "Cancelled by user")
            }
            throw cancel
        } catch (error: Exception) {
            val msg = error.message ?: "Failed to create folder."
            withContext(NonCancellable) {
                persistFinish(operationId, OperationStatus.FAILED, 0, 1, 0L, 0L, msg)
            }
            OperationResult(operationId, OperationStatus.FAILED, 0, 0, listOf(OperationItemFailure(op.parent, op.name, msg)), message = msg)
        }
    }

    private suspend fun executeCreateFile(
        operationId: String,
        op: FileOperation.CreateFile,
    ): OperationResult {
        val now = System.currentTimeMillis()
        val title = "Create file \"${op.name}\""
        persistStart(operationId, OperationType.CREATE_FILE, OperationPriority.HIGH, ChecksumAlgorithm.NONE, ConflictResolution.ASK, title, op.name, op.parent, 1, 0L, now)
        return try {
            val provider = providerLookup.providerFor(op.parent.providerId)
            provider.createFile(op.parent, op.name.trim(), op.mimeType).fold(
                onSuccess = { created ->
                    persistFinish(operationId, OperationStatus.COMPLETED, 1, 1, 0L, 0L, null)
                    OperationResult(operationId, OperationStatus.COMPLETED, 1, 0, emptyList(), listOf(created.reference))
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    val msg = error.message ?: "Failed to create file."
                    persistFinish(operationId, OperationStatus.FAILED, 0, 1, 0L, 0L, msg)
                    OperationResult(operationId, OperationStatus.FAILED, 0, 0, listOf(OperationItemFailure(op.parent, op.name, msg)), message = msg)
                },
            )
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
                persistFinish(operationId, OperationStatus.CANCELLED, 0, 1, 0L, 0L, "Cancelled by user")
            }
            throw cancel
        } catch (error: Exception) {
            val msg = error.message ?: "Failed to create file."
            withContext(NonCancellable) {
                persistFinish(operationId, OperationStatus.FAILED, 0, 1, 0L, 0L, msg)
            }
            OperationResult(operationId, OperationStatus.FAILED, 0, 0, listOf(OperationItemFailure(op.parent, op.name, msg)), message = msg)
        }
    }

    private suspend fun executeRename(
        operationId: String,
        op: FileOperation.Rename,
    ): OperationResult {
        val now = System.currentTimeMillis()
        val title = "Rename \"${op.target.name}\" to \"${op.newName}\""
        persistStart(operationId, OperationType.RENAME, OperationPriority.HIGH, ChecksumAlgorithm.NONE, ConflictResolution.ASK, title, op.target.name, null, 1, 0L, now)
        return try {
            val provider = providerLookup.providerFor(op.target.reference.providerId)
            provider.rename(op.target.reference, op.newName.trim()).fold(
                onSuccess = { renamed ->
                    persistFinish(operationId, OperationStatus.COMPLETED, 1, 1, 0L, 0L, null)
                    OperationResult(operationId, OperationStatus.COMPLETED, 1, 0, emptyList(), listOf(renamed.reference))
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    val msg = error.message ?: "Rename failed."
                    persistFinish(operationId, OperationStatus.FAILED, 0, 1, 0L, 0L, msg)
                    OperationResult(operationId, OperationStatus.FAILED, 0, 0, listOf(OperationItemFailure(op.target.reference, op.target.name, msg)), message = msg)
                },
            )
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
                persistFinish(operationId, OperationStatus.CANCELLED, 0, 1, 0L, 0L, "Cancelled by user")
            }
            throw cancel
        } catch (error: Exception) {
            val msg = error.message ?: "Rename failed."
            withContext(NonCancellable) {
                persistFinish(operationId, OperationStatus.FAILED, 0, 1, 0L, 0L, msg)
            }
            OperationResult(operationId, OperationStatus.FAILED, 0, 0, listOf(OperationItemFailure(op.target.reference, op.target.name, msg)), message = msg)
        }
    }

    /** Removes folders bottom-up with rmdir, which refuses one that has anything in it, and only 0-byte files. */
    private suspend fun deleteIfStillEmpty(provider: StorageProvider, entry: FileEntry): Result<Unit> = runSuspendCatching {
        val notEmpty = IOException("\"${entry.name}\" isn't empty any more, so it was kept.")
        if (entry.isDirectory) {
            for (child in provider.listChildren(entry.reference, showHidden = true).getOrThrow()) {
                currentCoroutineContext().ensureActive()
                if (!child.isDirectory) throw notEmpty
                deleteIfStillEmpty(provider, child).getOrThrow()
            }
            provider.deleteEmptyDirectory(entry.reference).getOrElse { throw notEmpty }
        } else {
            val current = provider.stat(entry.reference).getOrThrow().entry
            if (current.isDirectory || current.sizeBytes != 0L) throw notEmpty
            provider.delete(entry.reference).getOrThrow()
        }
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
                currentCoroutineContext().ensureActive()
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
                val deleted = if (op.onlyIfEmpty) deleteIfStillEmpty(provider, entry) else provider.delete(entry.reference)
                deleted.fold(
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
                        if (err is CancellationException) throw err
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
            withContext(NonCancellable) {
                persistFinish(operationId, OperationStatus.CANCELLED, succeeded, total, 0L, 0L, "Cancelled by user")
            }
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
        val journal = mutableMapOf<String, JournalSlot>()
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
                journal[src.reference.stableKey] = JournalSlot(rowId = rowId.coerceAtLeast(0L), retryCount = 0, verifiedChecksum = null)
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
            bufferSize = bufferSize,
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
        // A tree bigger than the quick count is counted to the end alongside the copy, so the bar
        // doesn't sit at 100% for most of a large job.
        val fullCount = if (!estimate.truncated) null else engineScope.launch {
            val full = estimateWork(sources, limit = Int.MAX_VALUE)
            state.totalItems = maxOf(state.totalItems, initialCompletedItems + full.itemCount)
            state.totalBytes = maxOf(state.totalBytes, initialCompletedBytes + full.totalBytes)
        }

        try {
            for (source in sources) {
                if (pauseFlag.get()) throw OperationPausedException(state.completedBytes)

                val srcProvider = providerLookup.providerFor(source.reference.providerId)
                if (source.isDirectory && isDescendant(srcProvider, source.reference, destinationDirectory)) {
                    val reason = "Cannot ${verb.lowercase()} '${source.name}' into itself or a subfolder."
                    state.recordFailure(OperationItemFailure(source.reference, source.name, reason))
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
                failedCount = state.failureCount,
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
                failedCount = state.failureCount,
                createdReferences = state.createdReferences,
                verifiedChecksums = state.verifiedChecksums,
                message = "Paused by user",
            )
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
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
            }
            throw cancel
        } catch (error: Exception) {
            // Something outside the per-item handling failed (a full disk can fail the journal itself):
            // the job still ends as Failed instead of staying "Running" with no result.
            val reason = plainIoReason(error.message ?: "$verb failed.")
            withContext(NonCancellable) {
                runCatching {
                    persistFinish(
                        operationId = operationId,
                        status = OperationStatus.FAILED,
                        completedItems = state.completedItems,
                        totalItems = state.totalItems,
                        completedBytes = state.completedBytes,
                        totalBytes = state.totalBytes,
                        errorMessage = reason,
                    )
                }
            }
            return OperationResult(
                operationId = operationId,
                status = OperationStatus.FAILED,
                succeededCount = state.succeededItems,
                skippedCount = state.skippedItems,
                failedItems = state.failures,
                failedCount = state.failureCount,
                createdReferences = state.createdReferences,
                verifiedChecksums = state.verifiedChecksums,
                message = reason,
            )
        } finally {
            fullCount?.cancel()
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
        // Resuming: the folder this job created (or chose with Keep Both) keeps receiving the rest,
        // never a same-named folder of the user's.
        val journaledFolder = existingItem
            ?.takeIf { source.isDirectory && it.isDirectory }
            ?.destinationReference
            ?.takeIf { it.stableKey != targetDirectory.stableKey && dstProvider.exists(it) }
        if (journaledFolder != null) {
            transferDirectoryInto(srcProvider, dstProvider, source, journaledFolder, state)
            return
        }
        if (!source.isDirectory) {
            val arrived = findTransferredCopy(srcProvider, dstProvider, source, targetDirectory, state)
            if (arrived != null) {
                if (deleteSourceAfterVerify && !removeMovedSource(srcProvider, source, state)) return
                saveItemState(state = state, source = source, destination = arrived, completedBytes = source.sizeBytes, status = OperationStatus.COMPLETED)
                return
            }
        }
        val targetDecision = resolveTargetName(dstProvider, source, targetDirectory, state) ?: return
        val (targetName, replaceExisting) = targetDecision

        if (tryNativeMove(srcProvider, dstProvider, source, targetDirectory, targetName, replaceExisting, state)) return

        transferRecursive(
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
    }

    /**
     * A same-volume rename for moves without checksum verification: nothing is copied, so there is
     * nothing to verify. Returns false when the provider can't rename across these folders.
     */
    private suspend fun tryNativeMove(
        srcProvider: StorageProvider,
        dstProvider: StorageProvider,
        source: FileEntry,
        targetDirectory: StorageReference,
        targetName: String,
        replaceExisting: Boolean,
        state: TransferCounters,
    ): Boolean {
        if (!state.durable || srcProvider.providerId != dstProvider.providerId) return false
        if (state.checksumAlgorithm != ChecksumAlgorithm.NONE) return false
        val moved = srcProvider.moveNative(
            source = source.reference,
            targetParent = targetDirectory,
            targetName = targetName,
            replace = replaceExisting,
        )?.getOrNull() ?: return false
        state.completedItems++
        state.succeededItems++
        state.completedBytes += source.sizeBytes
        state.recordCreated(moved.reference)
        emitProgress(state, source.name)
        saveItemState(
            state = state,
            source = source,
            destination = moved.reference,
            completedBytes = source.sizeBytes,
            status = OperationStatus.COMPLETED,
        )
        return true
    }

    /**
     * Deletes one moved file after its copy was verified. A file that changed since it was read
     * (another app still writing it) is kept, since the copy no longer matches it.
     */
    /**
     * The length a copy must have. A move from a provider that lists no size (common for cloud ones)
     * asks it again, so a stream that ended early isn't taken for the whole file before the source goes.
     */
    private suspend fun expectedSourceSize(srcProvider: StorageProvider, source: FileEntry, state: TransferCounters): Long? {
        if (source.sizeBytes > 0L) return source.sizeBytes
        if (!state.durable) return null
        return srcProvider.stat(source.reference).getOrNull()?.entry?.sizeBytes?.takeIf { it > 0L }
    }

    private suspend fun removeMovedSource(
        srcProvider: StorageProvider,
        source: FileEntry,
        state: TransferCounters,
    ): Boolean {
        val now = srcProvider.stat(source.reference).getOrNull()?.entry
        if (now != null && fingerprintOf(now) != fingerprintOf(source)) {
            failMoveCleanup(state, source, "'${source.name}' changed while it was being moved, so the original was kept.")
            return false
        }
        return withContext(NonCancellable) { srcProvider.delete(source.reference) }.fold(
            onSuccess = { true },
            onFailure = { err ->
                failMoveCleanup(state, source, "Copied safely, but couldn't remove the original: ${err.message}")
                false
            },
        )
    }

    /** Removes a moved folder only once it is empty; anything added to it during the move stays. */
    private suspend fun removeMovedFolder(
        srcProvider: StorageProvider,
        folder: FileEntry,
        state: TransferCounters,
    ): Boolean = srcProvider.deleteEmptyDirectory(folder.reference).fold(
        onSuccess = { true },
        onFailure = { err ->
            failMoveCleanup(
                state,
                folder,
                "Moved the contents of '${folder.name}', but kept the original folder: ${err.message}",
            )
            false
        },
    )

    private suspend fun failMoveCleanup(state: TransferCounters, source: FileEntry, reason: String) {
        state.recordFailure(OperationItemFailure(source.reference, source.name, reason))
        saveItemState(
            state = state,
            source = source,
            destination = null,
            completedBytes = source.sizeBytes,
            status = OperationStatus.FAILED,
            errorMessage = reason,
        )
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
            if (srcProvider is LocalStorageProvider && Files.isSymbolicLink(File(source.reference.id).toPath())) {
                val reason = if (state.durable) {
                    "Skipped moving folder symlink '${source.name}' to avoid deleting the target directory's contents."
                } else {
                    "Skipped folder symlink '${source.name}' to avoid following symbolic links."
                }
                state.recordFailure(OperationItemFailure(source.reference, source.name, reason))
                saveItemState(state, source, targetDirectory, 0L, OperationStatus.FAILED, errorMessage = reason)
                return false
            }
            emitProgress(state, source.name)
            val existingDirRef = dstProvider.resolveChild(targetDirectory, resolvedTargetName)
                ?.takeIf { dstProvider.exists(it) }
            val targetSubDir = if (existingDirRef != null) {
                if (dstProvider.stat(existingDirRef).getOrNull()?.entry?.isDirectory == false) {
                    val reason = "A file named '$resolvedTargetName' is already where the folder '${source.name}' would go."
                    state.recordFailure(OperationItemFailure(source.reference, source.name, reason))
                    saveItemState(state, source, targetDirectory, 0L, OperationStatus.FAILED, errorMessage = reason)
                    return false
                }
                existingDirRef
            } else {
                val created = dstProvider.createDirectory(targetDirectory, resolvedTargetName)
                if (created.isFailure) {
                    val reason = created.exceptionOrNull()?.message ?: "Failed to create folder '$resolvedTargetName'"
                    state.recordFailure(OperationItemFailure(source.reference, source.name, reason))
                    return false
                }
                created.getOrThrow().reference
            }
            if (source.reference.stableKey in state.topLevelKeys) {
                // Remembered so a resume fills this exact folder, even when Keep Both named it "Photos (1)".
                saveItemState(state, source, targetSubDir, 0L, OperationStatus.RUNNING)
            }
            return transferDirectoryInto(srcProvider, dstProvider, source, targetSubDir, state)
        }

        val copied = transferSingleFile(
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
        // Each moved file goes only after its own copy is verified, never a whole folder at the end.
        return copied && (!state.durable || removeMovedSource(srcProvider, source, state))
    }

    /** Copies (or moves) the children of [source] into [targetSubDir], then completes the folder itself. */
    private suspend fun transferDirectoryInto(
        srcProvider: StorageProvider,
        dstProvider: StorageProvider,
        source: FileEntry,
        targetSubDir: StorageReference,
        state: TransferCounters,
    ): Boolean {
        state.recordCreated(targetSubDir)
        // A folder link pointing back up the tree would otherwise be walked (and copied) forever.
        val loopKey = (srcProvider as? LocalStorageProvider)
            ?.let { runCatching { File(source.reference.id).canonicalPath }.getOrNull() }
        if (loopKey != null && !state.openFolders.add(loopKey)) {
            val reason = "Skipped '${source.name}': it links back to a folder that is already being copied."
            state.recordFailure(OperationItemFailure(source.reference, source.name, reason))
            return false
        }
        try {
            val childrenResult = srcProvider.listChildren(source.reference, showHidden = true)
            if (childrenResult.isFailure) {
                val reason = childrenResult.exceptionOrNull()?.message ?: "Cannot list '${source.name}'"
                state.recordFailure(OperationItemFailure(source.reference, source.name, reason))
                return false
            }

            var allChildrenDone = true
            for (child in childrenResult.getOrThrow()) {
                if (state.pauseFlag.get()) throw OperationPausedException(state.completedBytes)
                if (!transferChild(srcProvider, dstProvider, child, targetSubDir, state)) allChildrenDone = false
            }
            if (!allChildrenDone) return false
            if (state.durable && !removeMovedFolder(srcProvider, source, state)) return false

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
            return true
        } finally {
            loopKey?.let(state.openFolders::remove)
        }
    }

    private suspend fun transferChild(
        srcProvider: StorageProvider,
        dstProvider: StorageProvider,
        child: FileEntry,
        targetSubDir: StorageReference,
        state: TransferCounters,
    ): Boolean {
        if (!child.isDirectory) {
            val arrived = findTransferredCopy(srcProvider, dstProvider, child, targetSubDir, state)
            if (arrived != null) return !state.durable || removeMovedSource(srcProvider, child, state)
        }
        val (name, replace) = resolveTargetName(dstProvider, child, targetSubDir, state) ?: return !state.durable
        if (tryNativeMove(srcProvider, dstProvider, child, targetSubDir, name, replace, state)) return true
        return transferRecursive(
            srcProvider = srcProvider,
            dstProvider = dstProvider,
            source = child,
            targetDirectory = targetSubDir,
            resolvedTargetName = name,
            replaceExisting = replace,
            bufferSize = state.bufferSize,
            existingItem = state.resumeItems[child.reference.stableKey],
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
                existingItem = existingItem,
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
        val existingTemp = existingItem?.tempReference?.takeIf { it.startsWith("/") }?.let(::File)
        val canResumeByteOffset = srcProvider.providerId == LocalStorageProvider.PROVIDER_ID &&
            existingTemp != null &&
            existingTemp.exists() &&
            existingItem.sourceFingerprint == currentFingerprint &&
            existingTemp.length() in 1L..source.sizeBytes &&
            // The length alone can't show the partial file was left intact; its last bytes must match too.
            copier.prefixTailMatches(File(source.reference.id), existingTemp, existingTemp.length(), RESUME_CHECK_BYTES)
        existingItem?.tempReference?.takeIf { !it.startsWith("/") }?.let { deleteTempReference(it) }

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
            ensureFreeSpace(dstDir, source.sizeBytes - startOffset, source.name)
            if (replaceExisting && finalFile.isDirectory) {
                throw IOException("A folder named '$targetName' is already where the file '${source.name}' would go.")
            }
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
                            state.sessionBytes += delta
                            emitProgress(state, source.name)
                        }
                        if (state.durable) outStream.fd.sync()
                    }
                }
                sourceDigestHex = digest?.let { ChecksumCalculator.toHex(it.digest()) }
            }

            // 1. Verify byte length before publishing.
            val writtenLength = tempFile.length()
            val expectedLength = expectedSourceSize(srcProvider, source, state)
            if (writtenLength != bytesOnDisk || (expectedLength != null && writtenLength != expectedLength)) {
                throw IOException(
                    "Destination verification failed for '${source.name}' " +
                        "(expected ${expectedLength ?: source.sizeBytes} bytes, wrote $writtenLength bytes).",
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
                state.recordChecksum(source.reference.stableKey, destDigest)
            }

            // 3. Publish under the final name.
            val publishedPath = if (replaceExisting) {
                try {
                    Files.move(
                        tempFile.toPath(),
                        finalFile.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(tempFile.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } else {
                publishWithoutOverwrite(tempFile, dstDir, targetName, source.isDirectory)
            }

            if (source.lastModifiedEpochMs > 0L) {
                runCatching { publishedPath.toFile().setLastModified(source.lastModifiedEpochMs) }
            }
            if (state.durable) syncDirectory(dstDir)

            val publishedRef = StorageReference(
                providerId = LocalStorageProvider.PROVIDER_ID,
                id = publishedPath.toFile().absolutePath,
                displayPath = publishedPath.toFile().absolutePath,
            )
            state.completedItems++
            state.succeededItems++
            state.recordCreated(publishedRef)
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
            state.recordFailure(OperationItemFailure(source.reference, source.name, reason))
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
        existingItem: OperationItemRecord?,
        state: TransferCounters,
    ): Boolean {
        var createdRef: StorageReference? = null
        var bytesCopied = 0L
        var existingDeleted = false

        return try {
            existingItem?.tempReference?.let { deleteTempReference(it) }
            val existingRef = dstProvider.resolveChild(targetDirectory, targetName)?.takeIf { dstProvider.exists(it) }
            if (existingRef != null && !replaceExisting) throw IOException("Target '$targetName' already exists.")
            if (existingRef != null && dstProvider.stat(existingRef).getOrNull()?.entry?.isDirectory == true) {
                throw IOException("A folder named '$targetName' is already where the file '${source.name}' would go.")
            }
            // Written under a hidden name first: a failure or crash never truncates the file being
            // replaced, and never leaves a partial file that looks finished.
            val temp = dstProvider.createFile(
                parent = targetDirectory,
                name = ".aetherpart-${UUID.randomUUID()}",
                mimeType = source.mimeType ?: "application/octet-stream",
            ).getOrThrow()
            createdRef = temp.reference
            val destinationRef = temp.reference
            saveItemState(
                state = state,
                source = source,
                destination = targetDirectory,
                completedBytes = 0L,
                status = OperationStatus.RUNNING,
                tempReference = encodeTempReference(temp.reference),
            )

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
                        state.sessionBytes += delta
                        emitProgress(state, source.name)
                    }
                    // A move deletes the source next; a USB drive pulled right after must still hold the copy.
                    // Pipe-backed providers can't sync, which is harmless.
                    if (state.durable) (outStream as? FileOutputStream)?.let { runCatching { it.fd.sync() } }
                }
            }

            val expectedLength = expectedSourceSize(srcProvider, source, state)
            if (expectedLength != null && bytesCopied != expectedLength) {
                throw IOException("Incomplete write for '${source.name}' ($bytesCopied / $expectedLength bytes).")
            }
            // The provider must report the size we wrote; some only fail when the data reaches storage.
            val storedSize = dstProvider.stat(destinationRef).getOrNull()?.entry?.sizeBytes
            if (storedSize != null && bytesCopied > 0L && storedSize != bytesCopied) {
                throw IOException("Destination verification failed for '${source.name}' (stored $storedSize of $bytesCopied bytes).")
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
                state.recordChecksum(source.reference.stableKey, actualHex)
            }

            // Publish atomically under NonCancellable: once existingRef is deleted, cancellation must
            // NEVER delete the verified replacement temp file.
            val published = withContext(NonCancellable) {
                if (existingRef != null) {
                    dstProvider.delete(existingRef).getOrElse { err ->
                        throw IOException("Couldn't replace '$targetName': ${err.message}")
                    }
                    existingDeleted = true
                }
                dstProvider.rename(destinationRef, targetName).getOrElse { err ->
                    if (existingDeleted) {
                        // The old file is already gone; keep the verified copy under its temporary name.
                        createdRef = null
                        throw IOException("Copied '${source.name}', but couldn't name it '$targetName' (${err.message}). It was kept as ${temp.name}.")
                    }
                    throw err
                }
            }
            createdRef = null

            state.completedItems++
            state.succeededItems++
            state.recordCreated(published.reference)
            emitProgress(state, source.name)
            saveItemState(
                state = state,
                source = source,
                destination = published.reference,
                completedBytes = bytesCopied,
                status = OperationStatus.COMPLETED,
                tempReference = null,
                verifiedChecksum = verifiedDigest,
            )
            true
        } catch (paused: OperationPausedException) {
            // Non-seekable provider (e.g., SAF): clean up partial output and mark for safe file-level restart.
            if (!existingDeleted) {
                createdRef?.let { withContext(NonCancellable) { runCatching { dstProvider.delete(it) } } }
            }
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
            if (!existingDeleted) {
                createdRef?.let { withContext(NonCancellable) { runCatching { dstProvider.delete(it) } } }
            }
            throw cancel
        } catch (error: Throwable) {
            if (!existingDeleted) {
                createdRef?.let { runCatching { dstProvider.delete(it) } }
            }
            val reason = error.message ?: "Failed transferring '${source.name}'"
            state.recordFailure(OperationItemFailure(source.reference, source.name, reason))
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
                if (validated != null) {
                    val unique = computeUniqueName(dstProvider, targetDirectory, source.copy(name = validated))
                    return unique to false
                }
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
                // Replacing an item with itself (also through another path to it) would delete it,
                // replacing what this job just wrote would lose that file, whose source a move already
                // deleted, and replacing another item of this job would lose it before it is copied.
                if (candidateRef.stableKey == source.reference.stableKey ||
                    isSamePhysicalItem(source.reference, candidateRef) ||
                    state.wroteItem(candidateRef) ||
                    state.isJobSource(candidateRef)
                ) {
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

    /** Probes `name (1)`, `name (2)`, … directly; listing a folder of a million files per conflict would stall. */
    private suspend fun computeUniqueName(
        dstProvider: StorageProvider,
        targetDirectory: StorageReference,
        source: FileEntry,
    ): String {
        suspend fun isTaken(name: String): Boolean =
            dstProvider.resolveChild(targetDirectory, name)?.let { dstProvider.exists(it) } == true
        if (!isTaken(source.name)) return source.name
        val dot = if (source.isDirectory) -1 else source.name.lastIndexOf('.')
        val stem = if (dot > 0) source.name.substring(0, dot) else source.name
        val ext = if (dot > 0) source.name.substring(dot) else ""
        var counter = 1
        while (true) {
            val candidate = FileFormatters.numberedName(stem, counter, ext)
            if (!isTaken(candidate)) return candidate
            counter++
        }
    }

    private fun isSamePhysicalItem(a: StorageReference, b: StorageReference): Boolean {
        if (a.providerId != LocalStorageProvider.PROVIDER_ID || b.providerId != LocalStorageProvider.PROVIDER_ID) return false
        return runCatching { Files.isSameFile(File(a.id).toPath(), File(b.id).toPath()) }.getOrDefault(false)
    }

    /**
     * Moves a finished temp file to [name] without ever replacing what is there: when another job or
     * app took the name in the meantime, the file is published as `name (n)` instead.
     *
     * POSIX `rename(2)` overwrites an existing target, and Java's `Files.move` without
     * `REPLACE_EXISTING` only does a non-atomic existence check before calling `rename(2)`. We
     * serialize publishes in-process and prefer `Files.createLink` (atomic `EEXIST` in the kernel)
     * whenever the filesystem supports hard links, falling back to a guarded move on FAT32/FUSE.
     */
    private fun publishWithoutOverwrite(tempFile: File, dstDir: File, name: String, isDirectory: Boolean): java.nio.file.Path {
        val tempPath = tempFile.toPath()
        val dot = if (isDirectory) -1 else name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        synchronized(PUBLISH_LOCK) {
            var candidate = name
            var counter = 0
            var canHardLink = !isDirectory
            while (true) {
                val targetPath = File(dstDir, candidate).toPath()
                if (canHardLink) {
                    try {
                        Files.createLink(targetPath, tempPath)
                        runCatching { Files.deleteIfExists(tempPath) }
                        return targetPath
                    } catch (_: java.nio.file.FileAlreadyExistsException) {
                        // Taken; advance to the next numbered name below.
                    } catch (_: UnsupportedOperationException) {
                        canHardLink = false
                        continue
                    } catch (_: SecurityException) {
                        canHardLink = false
                        continue
                    } catch (_: IOException) {
                        // FAT32 / FUSE / sdcardfs reject link(2); fall back to the locked move.
                        canHardLink = false
                        continue
                    }
                } else {
                    if (!Files.exists(targetPath, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        try {
                            return Files.move(tempPath, targetPath)
                        } catch (_: java.nio.file.FileAlreadyExistsException) {
                            // Another process claimed this name; advance below.
                        }
                    }
                }
                counter++
                if (counter > MAX_PUBLISH_ATTEMPTS) throw IOException("Couldn't find a free name for '$name'.")
                candidate = FileFormatters.numberedName(stem, counter, ext)
            }
        }
    }

    private fun ensureFreeSpace(dir: File, neededBytes: Long, itemName: String) {
        if (neededBytes <= 0L) return
        // 0 means the size couldn't be read; the write itself then reports a full disk.
        val usable = runCatching { dir.usableSpace }.getOrDefault(0L)
        if (usable in 1 until neededBytes) {
            throw IOException(
                "Not enough free space for '$itemName': needs ${FileFormatters.formatBytes(neededBytes)}, " +
                    "${FileFormatters.formatBytes(usable)} free.",
            )
        }
    }

    /** Best effort: makes a published name survive power loss before the moved original is deleted. */
    private fun syncDirectory(dir: File) {
        runCatching {
            val fd = android.system.Os.open(dir.absolutePath, android.system.OsConstants.O_RDONLY, 0)
            try {
                android.system.Os.fsync(fd)
            } finally {
                android.system.Os.close(fd)
            }
        }
    }

    private fun encodeTempReference(reference: StorageReference): String =
        "$TEMP_REF_PREFIX${reference.providerId}|${reference.id}"

    /** Removes a leftover temp file: a local path, or a provider document written by an earlier run. */
    private suspend fun deleteTempReference(tempReference: String) {
        withContext(NonCancellable) {
            if (tempReference.startsWith(TEMP_REF_PREFIX)) {
                val body = tempReference.removePrefix(TEMP_REF_PREFIX)
                val providerId = body.substringBefore('|')
                val id = body.substringAfter('|', missingDelimiterValue = "")
                if (id.isEmpty()) return@withContext
                val provider = runCatching { providerLookup.providerFor(providerId) }.getOrNull() ?: return@withContext
                val ref = StorageReference(providerId, id)
                if (provider.exists(ref)) runCatching { provider.delete(ref) }
            } else {
                runCatching { Files.deleteIfExists(File(tempReference).toPath()) }
            }
        }
    }

    private suspend fun requestConflictDecision(
        operationId: String,
        source: FileEntry,
        existing: FileEntry,
    ): ConflictDecision = conflictMutex.withLock {
        if (pauseFlags[operationId]?.get() == true) {
            throw OperationPausedException(0L)
        }
        val prompt = ConflictPrompt(operationId, source, existing)
        val deferred = CompletableDeferred<ConflictDecision>()
        val active = ActiveConflict(operationId, prompt.promptId, deferred)
        synchronized(conflictStateLock) {
            if (pauseFlags[operationId]?.get() == true) {
                throw OperationPausedException(0L)
            }
            activeConflict = active
            _pendingConflict.value = prompt
        }
        try {
            deferred.await()
        } finally {
            synchronized(conflictStateLock) {
                if (activeConflict === active) {
                    activeConflict = null
                    _pendingConflict.value = null
                }
            }
        }
    }

    private suspend fun cleanupTempFilesForOperation(operationId: String) {
        val items = journalStore.getItemsForOperation(operationId)
        for (item in items) {
            item.tempReference?.let { deleteTempReference(it) }
        }
    }

    /**
     * Journals one item. Small files inside a folder are not journalled unless they carry a temp
     * reference or need pause/failure tracking: otherwise a resume walks their folder again and
     * keeps whatever already arrived intact (see [findTransferredCopy]).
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
        val existing = state.journal[key] ?: state.resumeItems[key]?.let { JournalSlot(it.rowId, it.retryCount, it.verifiedChecksum) }
        val needsPersistence = tempReference != null ||
            status == OperationStatus.PAUSED ||
            status == OperationStatus.FAILED
        if (existing == null && !needsPersistence && key !in state.topLevelKeys && source.sizeBytes < JOURNAL_MIN_BYTES) return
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
        state.journal[key] = JournalSlot(
            rowId = if (record.rowId == 0L && rowId > 0L) rowId else record.rowId,
            retryCount = record.retryCount,
            verifiedChecksum = record.verifiedChecksum,
        )
    }

    /**
     * On resume / retry, finds the copy of [source] that arrived before the interruption, so it is
     * counted rather than copied again. Same name and size only nominate a candidate: the journal must
     * show this job published it there, or its bytes must equal the source's. Name and size alone
     * could match a different file of the user's, and a move would then delete the only original.
     */
    private suspend fun findTransferredCopy(
        srcProvider: StorageProvider,
        dstProvider: StorageProvider,
        source: FileEntry,
        targetDirectory: StorageReference,
        state: TransferCounters,
    ): StorageReference? {
        if (!state.resuming || source.isDirectory) return null
        val ref = dstProvider.resolveChild(targetDirectory, source.name) ?: return null
        val existing = dstProvider.stat(ref).getOrNull()?.entry ?: return null
        if (existing.isDirectory || existing.sizeBytes != source.sizeBytes) return null
        if (isSamePhysicalItem(source.reference, existing.reference)) return null

        val journaled = state.resumeItems[source.reference.stableKey]
        val publishedByThisJob = journaled?.status == OperationStatus.COMPLETED &&
            journaled.destinationReference?.stableKey == existing.reference.stableKey &&
            (state.checksumAlgorithm == ChecksumAlgorithm.NONE || !journaled.verifiedChecksum.isNullOrEmpty())
        val mtimeMatches = dstProvider.providerId == LocalStorageProvider.PROVIDER_ID &&
            state.checksumAlgorithm == ChecksumAlgorithm.NONE &&
            source.lastModifiedEpochMs > 0L && existing.lastModifiedEpochMs > 0L &&
            abs(existing.lastModifiedEpochMs - source.lastModifiedEpochMs) <= MTIME_TOLERANCE_MS
        // A copy without checksum verification can trust the timestamp it stamped; a move or
        // checksum-verified transfer compares bytes.
        val proven = publishedByThisJob ||
            (!state.durable && mtimeMatches) ||
            sameContent(srcProvider, source.reference, dstProvider, existing.reference, state.bufferSize)
        if (!proven) return null

        if (journaled?.status != OperationStatus.COMPLETED) {
            state.completedItems++
            state.succeededItems++
            state.completedBytes += source.sizeBytes
        }
        state.recordCreated(existing.reference)
        return existing.reference
    }

    private suspend fun sameContent(
        srcProvider: StorageProvider,
        source: StorageReference,
        dstProvider: StorageProvider,
        destination: StorageReference,
        bufferSize: Int,
    ): Boolean = runSuspendCatching {
        srcProvider.openInputStream(source).getOrThrow().use { a ->
            dstProvider.openInputStream(destination).getOrThrow().use { b ->
                copier.streamsEqual(a, b, bufferSize)
            }
        }
    }.getOrDefault(false)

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

    private suspend fun estimateWork(sources: List<FileEntry>, limit: Int = MAX_PRECOUNT_ITEMS): WorkEstimate {
        var count = 0
        var bytes = 0L
        // Depth first: the stack holds one folder's listing per level, not a whole level of the tree.
        val stack = ArrayDeque(sources.asReversed())
        val visitedDirs = HashSet<String>()
        while (stack.isNotEmpty() && count < limit) {
            currentCoroutineContext().ensureActive()
            val entry = stack.removeLast()
            count++
            if (entry.isDirectory) {
                val provider = providerLookup.providerFor(entry.reference.providerId)
                if (provider is LocalStorageProvider) {
                    val path = File(entry.reference.id).toPath()
                    if (Files.isSymbolicLink(path)) continue
                    val canonical = runCatching { path.toFile().canonicalPath }.getOrNull()
                    if (canonical != null && !visitedDirs.add(canonical)) continue
                } else {
                    if (!visitedDirs.add(entry.reference.stableKey)) continue
                }
                val children = provider.listChildren(entry.reference, showHidden = true).getOrDefault(emptyList())
                stack.addAll(children)
            } else {
                bytes += entry.sizeBytes.coerceAtLeast(0L)
            }
        }
        return WorkEstimate(itemCount = count, totalBytes = bytes, truncated = stack.isNotEmpty())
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
        val nowNs = System.nanoTime()
        if (state.lastEmitMonoNs != 0L && nowNs - state.lastEmitMonoNs < EMIT_INTERVAL_NS) return
        state.lastEmitMonoNs = nowNs
        val now = System.currentTimeMillis()
        val elapsedSec = ((nowNs - state.startedMonoNs).coerceAtLeast(1_000_000L)) / 1_000_000_000.0
        val bps = (state.sessionBytes / elapsedSec).toLong().coerceAtLeast(0L)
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
                totalItems = maxOf(state.totalItems, state.completedItems),
                completedBytes = state.completedBytes,
                totalBytes = maxOf(state.totalBytes, state.completedBytes),
                bytesPerSecond = bps,
                canPause = state.type == OperationType.COPY || state.type == OperationType.MOVE,
                startedAtEpochMs = state.startedAtMs,
                updatedAtEpochMs = now,
            ),
        )
    }

    private fun publishProgress(progress: OperationProgress) {
        _activeOperations.update { list ->
            val idx = list.indexOfFirst { it.operationId == progress.operationId }
            if (idx >= 0) {
                list.toMutableList().apply { set(idx, progress) }
            } else {
                listOf(progress) + list
            }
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
        val truncated: Boolean,
    )

    /** What a later write of the same journal row needs; the whole record would cost far more per file. */
    private data class JournalSlot(
        val rowId: Long,
        val retryCount: Int,
        val verifiedChecksum: String?,
    )

    private class TransferCounters(
        val operationId: String,
        val type: OperationType,
        val priority: OperationPriority,
        val checksumAlgorithm: ChecksumAlgorithm,
        val title: String,
        @Volatile var totalItems: Int,
        @Volatile var totalBytes: Long,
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
        val journal: MutableMap<String, JournalSlot>,
        val bufferSize: Int,
        /** Canonical paths of the local folders being walked right now, to stop at folder links that loop. */
        val openFolders: MutableSet<String> = HashSet(),
        val startedMonoNs: Long = System.nanoTime(),
        var lastEmitMonoNs: Long = 0L,
        var sessionBytes: Long = 0L,
    ) {
        // A job over millions of files keeps only the first entries of each list, so they can't fill the heap.
        val failures: MutableList<OperationItemFailure> = mutableListOf()
        var failureCount: Int = 0
            private set
        val createdReferences: MutableList<StorageReference> = mutableListOf()
        val verifiedChecksums: MutableMap<String, String> = mutableMapOf()

        /**
         * Everything this job wrote, case-folded because shared storage, SD cards and many SAF
         * providers ignore case: two sources named `IMG.jpg` and `img.jpg` land on one name.
         */
        private val written: MutableSet<String> = ConcurrentHashMap.newKeySet()

        fun recordFailure(failure: OperationItemFailure) {
            failureCount++
            if (failures.size < MAX_REPORTED_ITEMS) failures += failure.copy(reason = plainIoReason(failure.reason))
        }

        fun recordCreated(reference: StorageReference) {
            written += reference.stableKey.lowercase(Locale.ROOT)
            if (createdReferences.size < MAX_REPORTED_ITEMS) createdReferences += reference
        }

        fun wroteItem(reference: StorageReference): Boolean = reference.stableKey.lowercase(Locale.ROOT) in written

        private val sourceKeys: Set<String> by lazy { topLevelKeys.mapTo(HashSet()) { it.lowercase(Locale.ROOT) } }

        fun isJobSource(reference: StorageReference): Boolean = reference.stableKey.lowercase(Locale.ROOT) in sourceKeys

        fun recordChecksum(sourceKey: String, hex: String) {
            if (verifiedChecksums.size < MAX_REPORTED_ITEMS) verifiedChecksums[sourceKey] = hex
        }
    }

    private companion object {
        const val MAX_REPORTED_ITEMS = 1_000
        const val MAX_PRECOUNT_ITEMS = 25_000
        const val FAST_BUFFER_BYTES = 1024 * 1024
        const val MAX_CONCURRENT_JOBS = 4
        const val JOURNAL_MIN_BYTES = 16L * 1024 * 1024
        const val MTIME_TOLERANCE_MS = 2_000L
        const val EMIT_INTERVAL_NS = 150L * 1_000_000L
        const val RESUME_CHECK_BYTES = 8L * 1024 * 1024
        const val MAX_PUBLISH_ATTEMPTS = 10_000
        const val TEMP_REF_PREFIX = "ref:"
        const val FINISHED_HISTORY_RETENTION_MS = 30L * 24 * 60 * 60 * 1000
        val PUBLISH_LOCK = Any()
    }
}

/**
 * The system's errno text, as said to someone copying to an SD card or USB drive. FAT32 drives
 * refuse files over 4 GB (EFBIG) and names with characters such as `:` or `?` (EINVAL).
 */
internal fun plainIoReason(reason: String): String = when {
    reason.contains("EFBIG") || reason.contains("File too large", ignoreCase = true) ->
        "The file is larger than 4 GB, which this drive can't store. Format the drive as exFAT, or copy the file somewhere else."
    reason.contains("ENOSPC") || reason.contains("No space left", ignoreCase = true) ->
        "There isn't enough free space at the destination."
    reason.contains("EROFS") || reason.contains("Read-only file system", ignoreCase = true) ->
        "The destination is read-only."
    reason.contains("ENAMETOOLONG") || reason.contains("File name too long", ignoreCase = true) ->
        "The name or folder path is too long for the destination."
    reason.contains("EINVAL") || reason.contains("Invalid argument", ignoreCase = true) ->
        "The destination drive doesn't accept this name. Remove characters like : * ? \" < > | and try again."
    else -> reason
}

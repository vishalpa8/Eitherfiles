package app.aetherfiles.feature.browser

import app.aetherfiles.core.archive.ArchiveEngine
import app.aetherfiles.core.database.preferences.AppPreferencesRepository
import app.aetherfiles.core.indexing.FileIndexer
import app.aetherfiles.core.indexing.IndexedSearch
import app.aetherfiles.core.pdf.PdfEngine
import app.aetherfiles.core.model.AppPreferences
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.FileCapabilities
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.PermissionState
import app.aetherfiles.core.model.SortDirection
import app.aetherfiles.core.model.SortField
import app.aetherfiles.core.model.SortSpec
import app.aetherfiles.core.model.StorageLocation
import app.aetherfiles.core.model.StorageProvider
import app.aetherfiles.core.model.StorageProviderType
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.operations.FileOperationEngine
import app.aetherfiles.core.operations.LocalSearchEngine
import app.aetherfiles.core.operations.ProviderLookup
import app.aetherfiles.core.operations.ToolJobRunner
import app.aetherfiles.core.storage.StorageRegistry
import app.aetherfiles.core.storage.permissions.PermissionCoordinator
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val rootRef = StorageReference("local", "/storage", "/storage")

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun sortingFilteringAndMultiSelection_defaultLatestFirstAndGlobalHiddenSync() = runTest {
        val docsDir = entry("Docs", isDir = true, size = 0L, cat = FileCategory.FOLDERS, modifiedMs = 1_000L)
        val olderPdf = entry("alpha.pdf", isDir = false, size = 100L, cat = FileCategory.DOCUMENTS, modifiedMs = 2_000L)
        val newerJpg = entry("zeta.jpg", isDir = false, size = 5000L, cat = FileCategory.IMAGES, modifiedMs = 9_000L)
        val vm = viewModel(listOf(olderPdf, newerJpg, docsDir))
        advanceUntilIdle()

        // Default sort: folders first, latest modified first (newest on top)
        assertEquals(listOf("Docs", "zeta.jpg", "alpha.pdf"), vm.uiState.value.primaryPane.visibleEntries.map { it.name })

        // Sort by name ascending without folders first
        vm.updateSort(SortSpec(SortField.NAME, SortDirection.ASCENDING, foldersFirst = false))
        assertEquals(listOf("alpha.pdf", "Docs", "zeta.jpg"), vm.uiState.value.primaryPane.visibleEntries.map { it.name })

        // In-folder name search shows an immediate local match before the nested scan
        vm.updateFolderQuery(PaneId.PRIMARY, "alph")
        assertEquals(listOf("alpha.pdf"), vm.uiState.value.primaryPane.visibleEntries.map { it.name })

        // Clear filter and test multi-selection
        vm.clearCurrentFolderFilter(PaneId.PRIMARY)
        assertEquals(3, vm.uiState.value.primaryPane.visibleEntries.size)
        vm.toggleSelection(PaneId.PRIMARY, olderPdf)
        vm.toggleSelection(PaneId.PRIMARY, newerJpg)
        assertTrue(vm.uiState.value.primaryPane.hasSelection)
        assertEquals(2, vm.uiState.value.primaryPane.selectedEntries.size)

        vm.clearSelection(PaneId.PRIMARY)
        assertFalse(vm.uiState.value.primaryPane.hasSelection)
    }

    @Test
    fun largeFolder_sortsInBackground_andTheLastSortChoiceWins() = runTest {
        val vm = viewModel(numberedFiles(LARGE))
        vm.uiState.first { it.primaryPane.visibleEntries.size == LARGE }

        vm.updateSort(SortSpec(SortField.NAME, SortDirection.ASCENDING, foldersFirst = false))
        vm.updateSort(SortSpec(SortField.NAME, SortDirection.DESCENDING, foldersFirst = false))
        val shown = vm.uiState.first { it.primaryPane.visibleEntries.first().name == name(LARGE - 1) }.primaryPane.visibleEntries
        advanceUntilIdle()

        assertEquals(LARGE, shown.size)
        assertEquals(name(0), shown.last().name)
        assertEquals(shown, vm.uiState.value.primaryPane.visibleEntries)
    }

    @Test
    fun largeFolder_queryNarrowsToMatches_andClearingRestoresEverything() = runTest {
        val vm = viewModel(numberedFiles(LARGE))
        vm.uiState.first { it.primaryPane.visibleEntries.size == LARGE }

        vm.updateFolderQuery(PaneId.PRIMARY, "file_0420")
        val matches = vm.uiState.first { it.primaryPane.visibleEntries.size == 10 }.primaryPane.visibleEntries
        assertTrue(matches.all { it.name.startsWith("file_0420") })

        vm.clearCurrentFolderFilter(PaneId.PRIMARY)
        vm.uiState.first { it.primaryPane.visibleEntries.size == LARGE && !it.primaryPane.folderFilter.isActive }
    }

    private fun viewModel(children: List<FileEntry>): BrowserViewModel {
        val fakeProvider = mockk<StorageProvider>(relaxed = true) {
            coEvery { listChildren(rootRef, any()) } returns Result.success(children)
            coEvery { listChildren(match { it != rootRef }, any()) } returns Result.success(emptyList())
            coEvery { capabilitiesOf(rootRef) } returns FileCapabilities.FULL_LOCAL
            coEvery { getBreadcrumbs(rootRef) } returns emptyList()
        }

        val registry = mockk<StorageRegistry>(relaxed = true) {
            coEvery { listAllLocations() } returns listOf(
                StorageLocation(
                    id = "internal",
                    providerId = "local",
                    providerType = StorageProviderType.LOCAL,
                    label = "Internal Storage",
                    subtitle = "/storage",
                    rootReference = rootRef,
                    totalBytes = 1000L,
                    availableBytes = 500L,
                    isPrimary = true,
                    capabilities = FileCapabilities.FULL_LOCAL,
                ),
            )
            coEvery { listMediaCategoryLocations() } returns emptyList()
            every { providerFor(any<StorageReference>()) } returns fakeProvider
            every { observeFavorites() } returns flowOf(emptyList())
        }

        val engine = mockk<FileOperationEngine>(relaxed = true) {
            every { clipboard } returns MutableStateFlow(null)
            every { activeOperations } returns MutableStateFlow(emptyList())
            every { pendingConflict } returns MutableStateFlow(null)
        }

        val permissions = mockk<PermissionCoordinator>(relaxed = true) {
            val state = MutableStateFlow(
                PermissionState(
                    hasAllFilesAccess = true,
                    hasLegacyStoragePermission = true,
                    hasMediaImages = true,
                    hasMediaVideo = true,
                    hasMediaAudio = true,
                    hasNotifications = true,
                    grantedSafTreesCount = 0,
                    androidApiLevel = 37,
                ),
            )
            every { this@mockk.state } returns state
            every { refresh() } returns state.value
        }

        val prefs = mockk<AppPreferencesRepository>(relaxed = true) {
            every { preferences } returns flowOf(AppPreferences())
            every { recentSearches } returns flowOf(emptyList())
        }
        val searchEngine = LocalSearchEngine(ProviderLookup { fakeProvider })

        val indexer = mockk<FileIndexer>(relaxed = true)
        val indexedSearch = mockk<IndexedSearch> {
            coEvery { search(any(), any(), any(), any(), any()) } returns null
            coEvery { searchWithStatus(any(), any(), any(), any(), any()) } returns null
            coEvery { children(any(), any()) } returns null
        }

        val archiveEngine = mockk<ArchiveEngine>(relaxed = true)
        val pdfEngine = mockk<PdfEngine>(relaxed = true)

        return BrowserViewModel(registry, engine, searchEngine, permissions, prefs, indexer, indexedSearch, archiveEngine, pdfEngine, FileChangeNotifier(), ToolJobRunner(FileChangeNotifier()))
    }

    private fun name(index: Int) = "file_${index.toString().padStart(5, '0')}.txt"

    /** Files named in order but modified in reverse, so name order and the default newest-first order disagree. */
    private fun numberedFiles(count: Int) = List(count) { i ->
        entry(name(i), isDir = false, size = i.toLong(), cat = FileCategory.DOCUMENTS, modifiedMs = (count - i) * 1_000L)
    }

    private fun entry(
        name: String,
        isDir: Boolean,
        size: Long,
        cat: FileCategory,
        modifiedMs: Long,
    ) = FileEntry(
        reference = StorageReference("local", "/storage/$name", "/storage/$name"),
        name = name,
        parentReference = rootRef,
        isDirectory = isDir,
        sizeBytes = size,
        lastModifiedEpochMs = modifiedMs,
        mimeType = null,
        extension = if (isDir) "" else name.substringAfterLast('.', ""),
        category = cat,
        isHidden = false,
        capabilities = FileCapabilities.FULL_LOCAL,
    )

    private companion object {
        const val LARGE = 5_000
    }
}

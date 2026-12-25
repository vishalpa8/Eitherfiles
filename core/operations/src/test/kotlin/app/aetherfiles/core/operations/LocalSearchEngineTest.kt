package app.aetherfiles.core.operations

import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FilterSpec
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.storage.local.LocalRootDiscoverer
import app.aetherfiles.core.storage.local.LocalRootInfo
import app.aetherfiles.core.storage.local.LocalStorageProvider
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalSearchEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var rootDir: File
    private lateinit var localProvider: LocalStorageProvider
    private lateinit var searchEngine: LocalSearchEngine
    private lateinit var rootRef: StorageReference

    @Before
    fun setUp() {
        rootDir = tempFolder.newFolder("search_root")
        localProvider = LocalStorageProvider(
            LocalRootDiscoverer {
                listOf(LocalRootInfo("root", "Root", rootDir.absolutePath, rootDir, isPrimary = true, isRemovable = false))
            },
        )
        searchEngine = LocalSearchEngine(ProviderLookup { localProvider })
        rootRef = StorageReference(LocalStorageProvider.PROVIDER_ID, rootDir.absolutePath, rootDir.absolutePath)

        File(rootDir, "Budget_2026.pdf").writeBytes(ByteArray(2048))
        File(rootDir, "holiday_photo.jpg").writeBytes(ByteArray(8192))
        val sub = File(rootDir, "Invoices").apply { mkdirs() }
        File(sub, "march_invoice.pdf").writeBytes(ByteArray(4096))
        File(sub, ".hidden_invoice.pdf").writeBytes(ByteArray(1024))
    }

    @Test
    fun search_matchesRecursivelyByQueryExtensionSizeAndHiddenFlag() = runTest {
        val pdfs = searchEngine.search(
            roots = listOf(rootRef),
            filter = FilterSpec(extension = "pdf", showHidden = false),
        ).last()
        assertTrue(pdfs.isComplete)
        assertEquals(setOf("Budget_2026.pdf", "march_invoice.pdf"), pdfs.matches.map { it.name }.toSet())

        val withHidden = searchEngine.search(
            roots = listOf(rootRef),
            filter = FilterSpec(query = "invoice", showHidden = true),
        ).last()
        assertEquals(
            setOf("Invoices", "march_invoice.pdf", ".hidden_invoice.pdf"),
            withHidden.matches.map { it.name }.toSet(),
        )

        val largeImages = searchEngine.search(
            roots = listOf(rootRef),
            filter = FilterSpec(category = FileCategory.IMAGES, minSizeBytes = 5000L),
        ).last()
        assertEquals(listOf("holiday_photo.jpg"), largeImages.matches.map { it.name })
    }
}

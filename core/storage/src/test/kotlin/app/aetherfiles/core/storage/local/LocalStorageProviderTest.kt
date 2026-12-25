package app.aetherfiles.core.storage.local

import app.aetherfiles.core.database.dao.FileIndexDao
import app.aetherfiles.core.database.entity.IndexedSubfolder
import app.aetherfiles.core.model.StorageReference
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalStorageProviderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var rootDir: File
    private lateinit var rootDiscoverer: LocalRootDiscoverer
    private lateinit var provider: LocalStorageProvider
    private lateinit var rootRef: StorageReference

    @Before
    fun setUp() {
        rootDir = tempFolder.newFolder("internal")
        rootDiscoverer = LocalRootDiscoverer {
            listOf(
                LocalRootInfo(
                    id = "test_internal",
                    label = "Test Storage",
                    subtitle = rootDir.absolutePath,
                    directory = rootDir,
                    isPrimary = true,
                    isRemovable = false,
                ),
            )
        }
        provider = LocalStorageProvider(rootDiscoverer = rootDiscoverer)
        rootRef = StorageReference(LocalStorageProvider.PROVIDER_ID, rootDir.absolutePath, rootDir.absolutePath)
    }

    @Test
    fun listChildren_countsFolderItemsLive_honouringHiddenFiles() = runTest {
        val docs = File(rootDir, "Docs").apply { mkdir() }
        File(docs, "a.txt").writeText("a")
        File(docs, ".secret").writeText("s")
        File(docs, "Sub").mkdir()

        val withoutHidden = provider.listChildren(rootRef, showHidden = false).getOrThrow().single()
        val withHidden = provider.listChildren(rootRef, showHidden = true).getOrThrow().single()

        assertEquals(2, withoutHidden.childCount)
        assertEquals(3, withHidden.childCount)
    }

    @Test
    fun listChildren_takesCountsFromTheIndexOnlyWhileItsListingIsCurrent() = runTest {
        val settled = File(rootDir, "Settled").apply { mkdir() }
        File(settled, "x.txt").writeText("x")
        val changed = File(rootDir, "Changed").apply { mkdir() }
        File(changed, "y.txt").writeText("y")
        settled.setLastModified(1_000_000L)
        changed.setLastModified(2_000_000L)
        val index = mockk<FileIndexDao> {
            coEvery { subfolders(rootDir.absolutePath, false) } returns listOf(
                IndexedSubfolder(settled.absolutePath, syncedMtimeMs = 1_000_000L, childCount = 42),
                IndexedSubfolder(changed.absolutePath, syncedMtimeMs = 1_500_000L, childCount = 42),
            )
        }

        val entries = LocalStorageProvider(rootDiscoverer, index)
            .listChildren(rootRef, showHidden = false)
            .getOrThrow()
            .associateBy { it.name }

        assertEquals(42, entries.getValue("Settled").childCount)
        assertEquals(1, entries.getValue("Changed").childCount)
    }

    @Test
    fun listChildren_listsLargeFoldersFully_withoutReadingEverySubfolder() = runTest {
        repeat(300) { File(rootDir, "dir$it").mkdir() }
        File(rootDir, "dir7/inner.txt").writeText("i")

        val entries = provider.listChildren(rootRef, showHidden = false).getOrThrow()

        assertEquals(300, entries.size)
        assertEquals((0 until 300).map { "dir$it" }.toSet(), entries.map { it.name }.toSet())
        assertTrue(entries.all { it.isDirectory && it.childCount == null })
    }

    @Test
    fun createListRenameAndDelete_handlesUnicodeHiddenAndEmptyDirs() = runTest {
        val folder = provider.createDirectory(rootRef, "Projects_日本語").getOrThrow()
        val emptySub = provider.createDirectory(folder.reference, "EmptyDir").getOrThrow()
        val file = provider.createFile(folder.reference, "résumé.txt").getOrThrow()
        provider.createFile(folder.reference, ".hidden_file").getOrThrow()

        // Hidden file excluded by default
        val visible = provider.listChildren(folder.reference, showHidden = false).getOrThrow()
        assertEquals(setOf("EmptyDir", "résumé.txt"), visible.map { it.name }.toSet())

        // Hidden file included when requested
        val all = provider.listChildren(folder.reference, showHidden = true).getOrThrow()
        assertTrue(all.any { it.name == ".hidden_file" && it.isHidden })

        // Rename file
        val renamed = provider.rename(file.reference, "final_résumé.txt").getOrThrow()
        assertEquals("final_résumé.txt", renamed.name)
        assertFalse(provider.exists(file.reference))
        assertTrue(provider.exists(renamed.reference))

        // Breadcrumbs start from root label
        val crumbs = provider.getBreadcrumbs(emptySub.reference)
        assertEquals(listOf("Test Storage", "Projects_日本語", "EmptyDir"), crumbs.map { it.label })

        // Descendant detection
        assertTrue(provider.isSameOrDescendant(folder.reference, emptySub.reference))
        assertTrue(provider.isSameOrDescendant(folder.reference, folder.reference))
        assertFalse(provider.isSameOrDescendant(emptySub.reference, folder.reference))

        // Recursive delete removes non-empty folder cleanly
        provider.delete(folder.reference).getOrThrow()
        assertFalse(provider.exists(folder.reference))
    }

    @Test
    fun moveNative_movesWithinSameVolumeAtomically() = runTest {
        val destDir = provider.createDirectory(rootRef, "Dest").getOrThrow()
        val srcFile = File(rootDir, "payload.bin").apply { writeBytes(ByteArray(4096) { it.toByte() }) }
        val srcRef = StorageReference(LocalStorageProvider.PROVIDER_ID, srcFile.absolutePath, srcFile.absolutePath)

        val moved = provider.moveNative(srcRef, destDir.reference, "payload.bin", replace = false)!!.getOrThrow()
        assertFalse(srcFile.exists())
        assertTrue(File(moved.reference.id).exists())
        assertEquals(4096L, File(moved.reference.id).length())
    }
}

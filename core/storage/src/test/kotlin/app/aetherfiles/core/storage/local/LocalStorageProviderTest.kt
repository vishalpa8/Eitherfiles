package app.aetherfiles.core.storage.local

import app.aetherfiles.core.model.StorageReference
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
    private lateinit var provider: LocalStorageProvider
    private lateinit var rootRef: StorageReference

    @Before
    fun setUp() {
        rootDir = tempFolder.newFolder("internal")
        provider = LocalStorageProvider(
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
            },
        )
        rootRef = StorageReference(LocalStorageProvider.PROVIDER_ID, rootDir.absolutePath, rootDir.absolutePath)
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

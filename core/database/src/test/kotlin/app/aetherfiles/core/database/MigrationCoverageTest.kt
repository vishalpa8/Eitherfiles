package app.aetherfiles.core.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** An update must be able to open every database an older release could have left behind. */
class MigrationCoverageTest {

    private val schemaDir = File("schemas/${AetherDatabase::class.java.name}")

    @Test
    fun everyVersionStepHasAMigration() {
        for (from in 1 until AetherDatabase.VERSION) {
            val steps = AetherDatabase.ALL_MIGRATIONS.count { it.startVersion == from && it.endVersion == from + 1 }
            assertEquals("Migration from $from to ${from + 1} is missing from ALL_MIGRATIONS", 1, steps)
        }
        assertTrue(AetherDatabase.ALL_MIGRATIONS.all { it.endVersion <= AetherDatabase.VERSION })
    }

    @Test
    fun everyVersionHasACommittedSchema() {
        for (version in 1..AetherDatabase.VERSION) {
            assertTrue("Schema $version.json is missing; build once and commit it", File(schemaDir, "$version.json").isFile)
        }
        val newest = schemaDir.listFiles().orEmpty().mapNotNull { it.nameWithoutExtension.toIntOrNull() }.maxOrNull()
        assertEquals("AetherDatabase.VERSION is behind the newest schema", AetherDatabase.VERSION, newest)
    }
}

package app.aetherfiles.core.database

import androidx.sqlite.db.SupportSQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/** Migration 3 to 4 must turn a version 3 database into exactly the exported version 4 schema. */
class Migration3To4Test {

    private val schemaDir = File("schemas/${AetherDatabase::class.java.name}")

    private val executed: List<String> by lazy {
        val statements = mutableListOf<String>()
        val db = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL") statements += normalize(args[0] as String)
            null
        } as SupportSQLiteDatabase
        AetherDatabase.MIGRATION_3_4.migrate(db)
        statements
    }

    @Test
    fun onlyFileIndexChanges() {
        assertEquals(entitiesBeforeFileIndex(3), entitiesBeforeFileIndex(4))
    }

    @Test
    fun addsNewColumnsWithTheirDeclaredDefinition() {
        val old = fileIndex(3).values("columnName").toSet()
        val createTable = fileIndex(4).values("createSql").first { it.startsWith("CREATE TABLE") }
        val added = fileIndex(4).values("columnName").filterNot { it in old }
        assertTrue(added.isNotEmpty())
        added.forEach { column ->
            val definition = Regex("`$column` ([^,]+)").find(createTable)!!.groupValues[1]
            assertTrue(
                "Missing ADD COLUMN for $column",
                normalize("ALTER TABLE file_index ADD COLUMN $column $definition") in executed,
            )
        }
    }

    @Test
    fun createsEveryNewIndexAndDropsEveryRemovedOne() {
        val oldNames = fileIndex(3).values("name").toSet()
        val newNames = fileIndex(4).values("name").toSet()
        fileIndex(4).values("createSql")
            .filter { it.startsWith("CREATE INDEX") }
            .filter { Regex("`(index_[^`]+)`").find(it)!!.groupValues[1] !in oldNames }
            .forEach { sql ->
                val expected = normalize(sql.replace("\${TABLE_NAME}", "file_index"))
                assertTrue("Missing: $expected", expected in executed)
            }
        (oldNames - newNames).forEach { name ->
            assertTrue("Index $name is not dropped", normalize("DROP INDEX IF EXISTS $name") in executed)
        }
    }

    private fun schema(version: Int) = File(schemaDir, "$version.json").readText()

    private fun entitiesBeforeFileIndex(version: Int): String {
        val json = schema(version)
        return json.substring(json.indexOf("\"entities\""), json.indexOf(FILE_INDEX_MARKER))
    }

    private fun fileIndex(version: Int): String {
        val json = schema(version)
        val start = json.indexOf(FILE_INDEX_MARKER)
        val end = listOf("\"tableName\"", "\"views\"", "\"setupQueries\"")
            .map { json.indexOf(it, start + FILE_INDEX_MARKER.length) }
            .filter { it >= 0 }
            .minOrNull() ?: json.length
        return json.substring(start, end)
    }

    private fun String.values(key: String): List<String> =
        Regex("\"$key\": \"((?:[^\"\\\\]|\\\\.)*)\"").findAll(this).map { it.groupValues[1] }.toList()

    private fun normalize(sql: String) = sql.replace("`", "").replace(Regex("\\s+"), " ").trim()

    private companion object {
        const val FILE_INDEX_MARKER = "\"tableName\": \"file_index\""
    }
}

package com.republicate.skorm.jdbc

import com.republicate.skorm.*
import com.republicate.skorm.core.CoreProcessor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A table without a primary key is read and inserted into; what needs a key to find its row says so. */
class KeylessEntityTest {

    private class Db(processor: CoreProcessor) : Database("logs", processor), MutableDatabase {
        override val readOnly: Database by lazy { this }
    }
    private class Sch(db: Database) : Schema("logs", db), MutableSchema
    private class Ent(schema: Schema) : Entity("line", schema), MutableEntity {
        init { addField(Field("label", "varchar")) }
        override fun new() = MutableInstanceImpl(this)
    }

    @Test
    fun whatNeedsAKeyIsRefusedByName() = runTest {
        val connector = JdbcConnector("jdbc:h2:mem:keyless;DB_CLOSE_DELAY=-1").apply { initialize() }
        connector.mutate(null, "CREATE SCHEMA logs")
        connector.mutate(null, "CREATE TABLE logs.line (label varchar(20))")
        val db = Db(CoreProcessor(connector))
        val line = Ent(Sch(db))
        db.initialize()
        line.new().apply { put("label", "one") }.insert()
        val row = line.browse().first() as MutableInstanceImpl
        row.put("label", "two")
        for (operation in listOf<suspend () -> Any?>({ row.update() }, { row.delete() }, { row.refresh() }, { line.fetch("one") })) {
            val refused = assertFailsWith<SkormException> { operation() }
            assertEquals(true, refused.message?.startsWith("logs.line has no primary key"), refused.message)
        }
        assertEquals("one", line.browse().first()["label"])
        db.close()
    }
}

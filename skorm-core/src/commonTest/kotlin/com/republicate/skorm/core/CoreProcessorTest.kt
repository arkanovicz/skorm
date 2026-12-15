package com.republicate.skorm.core

import com.republicate.skorm.*
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CoreProcessorTest {

    private open class NoConnector : Connector {
        override val config = Configuration()
        override fun getMetaInfos() = object : MetaInfos {
            override val identifierQuoteChar = '"'
            override val identifierInternalCase = 'L'
            override val strictColumnTypes = false
            override val columnMarkers = false
            override fun castType(type: String) = type
        }
        override fun query(schema: String, query: String, vararg params: Any?) = throw UnsupportedOperationException()
        override fun mutate(schema: String, query: String, vararg params: Any?): Long = throw UnsupportedOperationException()
        override fun begin(schema: String) = throw UnsupportedOperationException()
        override fun close() {}
    }

    /** the mappers are live state: a database handed to a template must not reconfigure them */
    @Test
    fun configureRefusedOnceInitialized() {
        val processor = CoreProcessor(NoConnector())
        processor.configure(mapOf())
        processor.initialize()
        assertFailsWith<SkormException> { processor.configure(mapOf()) }
        assertFailsWith<SkormException> { processor.readOnly.configure(mapOf()) }
    }

    private class Db(processor: CoreProcessor) : Database("store", processor), MutableDatabase {
        override val readOnly: Database by lazy { this }
    }
    private class Sch(db: Database) : Schema("main", db), MutableSchema
    private class Ent(name: String, schema: Schema, vararg fields: Field) : Entity(name, schema), MutableEntity {
        init { fields.forEach { addField(it) } }
        override fun new() = MutableInstanceImpl(this)
    }

    /** neither `() VALUES ()` nor `DEFAULT VALUES` is understood everywhere: a column is given its default */
    @Test
    fun insertWithoutAnyColumn() = runTest {
        val statements = mutableListOf<String>()
        val db = Db(CoreProcessor(object : NoConnector() {
            override fun mutate(schema: String, query: String, vararg params: Any?): Long {
                statements.add(query)
                return 1L
            }
        }))
        val schema = Sch(db)
        val key = Field("id", "serial", isPrimary = true, isGenerated = true)
        val story = Ent("story", schema, key, Field("title", "varchar"))
        val ticket = Ent("ticket", schema, key)
        db.initialize()
        story.new().insert()
        ticket.new().insert()
        assertEquals(listOf(
            """INSERT INTO main."story" ("title") VALUES (DEFAULT);""",
            """INSERT INTO main."ticket" ("id") VALUES (DEFAULT);"""
        ), statements)
    }
}

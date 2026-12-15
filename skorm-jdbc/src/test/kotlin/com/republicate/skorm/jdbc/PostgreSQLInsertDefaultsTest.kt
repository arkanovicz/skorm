package com.republicate.skorm.jdbc

import com.republicate.skorm.*
import com.republicate.skorm.core.CoreProcessor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.PostgreSQLContainer
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** An instance that sets no column inserts a row of defaults. On PostgreSQL: H2 takes the `() VALUES ()` others refuse. */
class PostgreSQLInsertDefaultsTest {

    private class Db(processor: CoreProcessor) : Database("store", processor), MutableDatabase {
        override val readOnly: Database by lazy { this }
    }
    private class Sch(db: Database) : Schema("news", db), MutableSchema
    private class Ent(name: String, schema: Schema, vararg fields: Field) : Entity(name, schema), MutableEntity {
        init { fields.forEach { addField(it) } }
        override fun new() = MutableInstanceImpl(this)
    }

    @Test
    fun aRowOfDefaults() {
        assumeTrue(System.getenv("SKORM_SKIP_PG_TESTS") == null, "SKORM_SKIP_PG_TESTS set")
        assumeTrue(System.getenv("DOCKER_HOST") != null || java.io.File("/var/run/docker.sock").exists(), "no Docker on this host")
        DockerClientFactory.instance().client()
        PostgreSQLContainer("postgres:16-alpine").use { pg ->
            pg.start()
            val connector = JdbcConnector(pg.jdbcUrl, pg.username, pg.password)
            connector.initialize()
            connector.mutate(null, "CREATE SCHEMA news")
            connector.mutate(null, "CREATE TABLE news.story (story_id serial PRIMARY KEY, title varchar(200), priority integer NOT NULL DEFAULT 7)")
            connector.mutate(null, "CREATE TABLE news.ticket (ticket_id serial PRIMARY KEY)")
            connector.mutate(null, "CREATE TABLE news.line (label varchar(20) DEFAULT 'none')")
            val db = Db(CoreProcessor(connector))
            val schema = Sch(db)
            val story = Ent("story", schema, Field("storyId", "serial", isPrimary = true, isGenerated = true), Field("title", "varchar"), Field("priority", "integer"))
            val ticket = Ent("ticket", schema, Field("ticketId", "serial", isPrimary = true, isGenerated = true))
            val line = Ent("line", schema, Field("label", "varchar"))
            db.initialize()
            runBlocking {
                val first = story.new().apply { insert() }
                val second = story.new().apply { insert() }
                assertEquals(listOf(1L, 2L), listOf(first, second).map { it.getLong("storyId") })
                first.refresh()
                assertNull(first["title"])
                assertEquals(7, first["priority"])

                // nothing but its key
                assertEquals(1L, ticket.new().apply { insert() }.getLong("ticketId"))

                // no key at all
                line.new().insert()
                assertEquals("none", line.browse().first()["label"])
            }
            db.close()
        }
    }
}

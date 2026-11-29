package com.republicate.skorm.jdbc

import com.republicate.skorm.Connector
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.PreparedStatement
import javax.sql.DataSource
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.Test

/** A statement is released once per use: whoever was given it next keeps it. */
class StatementReleaseTest {

    private val connector = JdbcConnector("jdbc:h2:mem:release;DB_CLOSE_DELAY=-1").apply { initialize() }

    @AfterTest
    fun close() = connector.close()

    private val two = "SELECT X FROM SYSTEM_RANGE(1, 2)"

    @Test
    fun aReaderClosingLateLeavesTheNextOneAlone() {
        val first = connector.query(null, two)
        while (first.values.hasNext()) first.values.next()
        val second = connector.query(null, two)
        assertTrue(second.values.hasNext())
        second.values.next()
        first.close()
        assertTrue(second.values.hasNext(), "the first reader's close took the second one's rows")
        second.close()
    }

    @Test
    fun aReaderFailingAfterItsCloseLeavesTheNextOneAlone() {
        val first = connector.query(null, two)
        first.close()
        val second = connector.query(null, two)
        assertTrue(second.values.hasNext())
        second.values.next()
        assertFails { first.values.hasNext() }
        assertTrue(second.values.hasNext(), "the first reader's error took the second one's rows")
        second.close()
    }

    private fun Connector.session() = query("", "SELECT SESSION_ID()").use { it.values.next()[0] }

    private fun aTransactionKeepsItsConnection(failing: (Connector) -> Unit) {
        val first = connector.begin(null)
        val session = first.session()
        assertFails { failing(first) }
        val second = connector.begin(null)
        assertNotEquals(session, second.session(), "two transactions on one connection")
        second.rollback()
        first.rollback()
        // and the counter is back to zero, not below: the connection can still be held
        val third = connector.begin(null)
        val fourth = connector.begin(null)
        assertNotEquals(third.session(), fourth.session(), "a later transaction shares its connection")
        third.rollback()
        fourth.rollback()
    }

    @Test
    fun aQueryParameterThatDoesNotBindLeavesTheTransactionItsConnection() =
        aTransactionKeepsItsConnection { it.query("", "SELECT CAST(? AS INT)", 1, 2) }

    @Test
    fun aMutationParameterThatDoesNotBindLeavesTheTransactionItsConnection() =
        aTransactionKeepsItsConnection { it.mutate("", "SET @X = CAST(? AS INT)", 1, 2) }

    private fun usage(): IntArray = JdbcConnector::class.java.getDeclaredField("statementPool")
        .apply { isAccessible = true }.get(connector).let { (it as StatementPool).usageStats }

    private val bomb = object : AbstractList<Int>() {
        override val size = 1
        override fun get(index: Int): Int = throw IllegalStateException("not a value")
    }

    @Test
    fun aFailedQueryGivesItsStatementBack() {
        repeat(3) { assertFails { connector.query(null, "SELECT 1 / CAST(? AS INT)", 0) } }
        assertEquals(listOf(0, 1), usage().toList(), "statements in use, prepared")
    }

    @Test
    fun aParameterTheDriverRefusesGivesTheStatementBack() {
        repeat(3) { assertFails { connector.query(null, "SELECT CAST(? AS INT)", 1, 2) } }
        assertEquals(listOf(0, 1), usage().toList(), "statements in use, prepared")
    }

    @Test
    fun aParameterThatThrowsGivesTheStatementBack() {
        repeat(3) { assertFails { connector.query(null, "SELECT CAST(? AS INT)", bomb) } }
        assertEquals(listOf(0, 1), usage().toList(), "statements in use, prepared")
    }

    private fun streamSession(): Any? = connector.stream(null, "SELECT SESSION_ID()").use { it.values.next()[0] }

    @Test
    fun aFailedStreamGivesItsConnectionBack() {
        val session = streamSession()
        assertFails { connector.stream(null, "SELECT 1 / CAST(? AS INT)", 0).use { it.values.hasNext() } }
        assertEquals(session, streamSession(), "after a failed query")
        assertFails { connector.stream(null, "SELECT CAST(? AS INT)", bomb) }
        assertEquals(session, streamSession(), "after a parameter that throws")
    }

    /** Like DuckDB's driver: a failed execution closes the statement. */
    private class ClosingDataSource(private val inner: DataSource) : DataSource by inner {
        override fun getConnection(): java.sql.Connection = proxy(inner.connection, java.sql.Connection::class.java) { it, _ ->
            if (it is PreparedStatement) proxy(it, PreparedStatement::class.java) { result, failed -> result.also { _ -> if (failed) it.close() } } else it
        }

        private fun <T> proxy(target: T, type: Class<T>, after: (Any?, Boolean) -> Any?): T =
            type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                val result = try {
                    method.invoke(target, *(args ?: emptyArray()))
                } catch (e: InvocationTargetException) {
                    after(null, true)
                    throw e.targetException
                }
                after(result, false)
            })
    }

    @Test
    fun aStatementTheDriverClosedIsNotUsedAgain() {
        JdbcConnector(ClosingDataSource(BasicDataSource("jdbc:h2:mem:closing;DB_CLOSE_DELAY=-1"))).use { connector ->
            connector.initialize()
            assertFails { connector.query(null, "SELECT 1 / CAST(? AS INT)", 0) }
            connector.query(null, "SELECT 1 / CAST(? AS INT)", 1).use { assertTrue(it.values.hasNext()) }
            connector.mutate(null, "CREATE TABLE K (ID INT PRIMARY KEY)")
            connector.mutate(null, "INSERT INTO K VALUES (?)", 1)
            assertFails { connector.mutate(null, "INSERT INTO K VALUES (?)", 1) }
            assertEquals(1, connector.mutate(null, "INSERT INTO K VALUES (?)", 2))
        }
    }

    @Test
    fun aConnectionWhoseSchemaIsMissingIsClosed() {
        val opened = mutableListOf<java.sql.Connection>()
        val inner = BasicDataSource("jdbc:h2:mem:missing;DB_CLOSE_DELAY=-1")
        val source = object : DataSource by inner {
            override fun getConnection(): java.sql.Connection = inner.connection.also { opened.add(it) }
        }
        JdbcConnector(source).use { connector ->
            connector.initialize()
            repeat(3) { assertFails { connector.query("missing", "SELECT 1") } }
            assertEquals(3, opened.size)
            assertTrue(opened.all { it.isClosed }, "${opened.count { !it.isClosed }} connections left open")
        }
    }
}

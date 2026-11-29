package com.republicate.skorm.jdbc

import com.republicate.skorm.Connector
import kotlin.test.AfterTest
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
}

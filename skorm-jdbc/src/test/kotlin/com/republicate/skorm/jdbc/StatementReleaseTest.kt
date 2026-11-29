package com.republicate.skorm.jdbc

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFails
import kotlin.test.assertTrue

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
}

package com.republicate.skorm.jdbc

import com.republicate.skorm.ValuesFiltering
import com.republicate.skorm.core.CoreProcessor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReadFilterTest {

    @Test
    fun aFilterMayReturnNull() {
        ValuesFiltering["blankToNull"] = { it?.toString()?.ifBlank { null } }
        val processor = CoreProcessor(JdbcConnector("jdbc:h2:mem:read_filter"))
        processor.configure(mapOf("filter" to mapOf("read" to mapOf("text" to "blankToNull"))))
        assertNull(processor.downstreamFilter("text", " "))
        assertEquals("x", processor.downstreamFilter("text", "x"))
        assertEquals(" ", processor.downstreamFilter("varchar", " "))
    }
}

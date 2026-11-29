package com.republicate.skorm

import kotlin.test.Test
import kotlin.test.assertEquals

/** A value that is neither a row nor a map is the parameter itself, on every target. */
class PositionalParametersTest {

    private fun match(params: Set<String>, vararg values: Any?) = NullableStringAttribute("attr", params).matchParamValues(*values)

    @Test
    fun aValueIsTheParameter() {
        assertEquals(mapOf<String, Any?>("dudeId" to 5L), match(setOf("dudeId"), 5L))
        assertEquals(mapOf<String, Any?>("dudeId" to 5), match(setOf("dudeId"), 5))
        assertEquals(mapOf<String, Any?>("code" to "fr"), match(setOf("code"), "fr"))
        assertEquals(mapOf<String, Any?>("ids" to listOf(1, 2)), match(setOf("ids"), listOf(1, 2)))
    }

    @Test
    fun aPropertyOfTheValueIsNot() {
        assertEquals(mapOf<String, Any?>("length" to "fr"), match(setOf("length"), "fr"))
    }

    @Test
    fun valuesGoInOrder() {
        assertEquals(mapOf<String, Any?>("bookId" to 1, "since" to "now"), match(linkedSetOf("bookId", "since"), 1, "now"))
    }

    @Test
    fun aMapIsSearchedFirst() {
        assertEquals(mapOf<String, Any?>("bookId" to 1, "dudeId" to 5L), match(linkedSetOf("bookId", "dudeId"), mapOf("bookId" to 1), 5L))
    }
}

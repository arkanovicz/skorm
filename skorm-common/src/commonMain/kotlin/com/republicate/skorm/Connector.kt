package com.republicate.skorm

import kotlin.jvm.JvmName
import kotlin.jvm.JvmOverloads

/** A result set: [values] fetch rows on demand, [close] alone releases what backs them: every reader closes, rows exhausted or not. */
class QueryResult @JvmOverloads constructor(
    val names: Array<String>,
    val values: Iterator<Array<Any?>>,
    val types: Array<String> = emptyArray(),
    private val closer: () -> Unit = {}
) : AutoCloseable {
    private var closed = false
    /** once: the closer releases a pooled connection, and releasing twice hands it to two readers */
    override fun close() {
        if (closed) return
        closed = true
        closer()
    }
    operator fun component1() = names
    operator fun component2() = values
    operator fun component3() = types
}

interface MetaInfos {
    val identifierQuoteChar: Char
    val identifierInternalCase: Char // 'U'ppercase, 'L'owercase, 'S'ensitive
    @Suppress("INAPPLICABLE_JVM_NAME")
    @get:JvmName("isStrictColumnTypes")
    val strictColumnTypes: Boolean
    @Suppress("INAPPLICABLE_JVM_NAME")
    @get:JvmName("hasColumnMarkers")
    val columnMarkers: Boolean
    /** the engine's name for a kddl type, to cast a parameter to it */
    fun castType(type: String): String
}

interface Connector: Configurable, AutoCloseable {
    // meta
    @Throws(SkormException::class)
    fun getMetaInfos(): MetaInfos

    // queries
    @Throws(SkormException::class)
    fun query(schema: String, query: String, vararg params: Any?): QueryResult

    /** A query expected to return many rows: fetched as the reader goes when the connector can, and closed by the reader. */
    @Throws(SkormException::class)
    fun stream(schema: String, query: String, vararg params: Any?): QueryResult = query(schema, query, *params)

    // mutations
    @Throws(SkormException::class)
    fun mutate(schema: String, query: String, vararg params: Any?): Long

    // transactions
    @Throws(SkormException::class)
    fun begin(schema: String): TransactionConnector
}

open class ScopedConnector(val connector: Connector, val schema: String) {

    // queries
    @Throws(SkormException::class)
    fun query(query: String, vararg params: Any?) = connector.query(schema, query, *params)

    // mutations
    @Throws(SkormException::class)
    fun mutate(query: String, vararg params: Any?) = connector.mutate(schema, query, *params)

    // transactions
    @Throws(SkormException::class)
    fun begin() = connector.begin(schema)
}

interface TransactionConnector: Connector {
    @Throws(SkormException::class)
    fun commit()

    @Throws(SkormException::class)
    fun rollback()
}

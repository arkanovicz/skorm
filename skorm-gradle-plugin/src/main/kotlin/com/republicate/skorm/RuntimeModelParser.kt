package com.republicate.skorm

import com.republicate.skorm.model.RMCompositeType
import com.republicate.skorm.model.RMDatabase
import com.republicate.skorm.model.RMEntityRef
import com.republicate.skorm.model.RMField
import com.republicate.skorm.model.RMItem
import com.republicate.skorm.model.RMSchema
import com.republicate.skorm.model.RMSimpleType
import com.republicate.skorm.parser.ksqlLexer
import com.republicate.skorm.parser.ksqlParser
import org.antlr.v4.kotlinruntime.BaseErrorListener
import org.antlr.v4.kotlinruntime.CharStream
import org.antlr.v4.kotlinruntime.CommonTokenStream
import org.antlr.v4.kotlinruntime.RecognitionException
import org.antlr.v4.kotlinruntime.Recognizer

/** Parses [ksql], failing on the first syntax error: a model must not generate from a recovered, truncated tree. */
fun parseRuntimeModel(ksql: CharStream, source: String = "ksql"): RMDatabase {
    val strict = object : BaseErrorListener() {
        override fun syntaxError(recognizer: Recognizer<*, *>, offendingSymbol: Any?, line: Int, charPositionInLine: Int, msg: String, e: RecognitionException?) {
            throw SkormException("$source: line $line:$charPositionInLine $msg")
        }
    }
    val lexer = ksqlLexer(ksql).apply { removeErrorListeners(); addErrorListener(strict) }
    val tokenStream = CommonTokenStream(lexer)
    val parser = ksqlParser(tokenStream).apply { removeErrorListeners(); addErrorListener(strict) }
    val root = parser.database()
    return digestAST(root, tokenStream)
}

private fun digestAST(databaseContext: ksqlParser.DatabaseContext, tokens: CommonTokenStream): RMDatabase {
    val database = RMDatabase(databaseContext.name?.text ?: nullerr())
    for (schemaContext in databaseContext.schema()) {
        val schema = RMSchema(schemaContext.name?.text ?: nullerr())
        database.schemas.add(schema)
        for (itemContext in schemaContext.item()) {
            val name = itemContext.name?.text ?: nullerr()
            val item = RMItem(name)
            schema.items.add(item)
            item.receiver = itemContext.receiver?.text
            item.doc = tokens.getHiddenTokensToLeft(itemContext.start!!.tokenIndex)?.lastOrNull()?.text
            item.arguments = itemContext.arguments()?.argument()?.map {
                Pair(it.name!!.text!!, (it.simple_type()?.text ?: it.enumType?.text)?.let { t -> t + (if (it.multiple != null) "*" else "") + (if (it.optional != null) "?" else "") } ?: "Any?")
            }?.toSet() ?: setOf()
            // itemContext.findArguments()?.LABEL()?.map { it.text }?.toSet()
            item.action = itemContext.attr_type!!.text!!.startsWith("mut")
            item.transaction = item.action && itemContext.sql_spec().queries != null
            val type = itemContext.type()
            when {
                type?.simple_type() != null -> item.type = RMSimpleType(type.simple_type()?.text ?: nullerr())
                type?.json_object_type() != null -> item.type = RMSimpleType(type.json_object_type()?.text ?: nullerr())
                type?.out_entity() != null -> entityRef(type.out_entity()!!.entity_name()).let { item.type = RMSimpleType(it.table, it) }
                type?.complex_type() != null -> {
                    val composite = type.complex_type()?.complex_type_spec() ?: nullerr()
                    item.type = RMCompositeType(name.withCapital()).also { itemType ->
                        itemType.parent = composite.entity?.let { entityRef(it) }
                        composite.composite_field().mapTo(itemType.fields) { RMField(it.name!!.text!!, it.simple_type().text, it.optional != null) }
                    }
                }
            }
            val qualif = itemContext.qualifier()
            item.nullable = qualif?.QM() != null
            item.multiple = qualif?.ST() != null
            // a block's statements, without its braces: to the query parser `{` opens a parameter
            item.sql = itemContext.sql_spec().query?.text?.trim()
                ?: itemContext.sql_spec().queries?.sql()?.joinToString("\n") { it.text.trim() + ";" }
                ?: nullerr()
        }
    }
    return database
}

private fun entityRef(ctx: ksqlParser.Entity_nameContext) = RMEntityRef(ctx.schemaName?.text, ctx.name?.text ?: nullerr())

private fun nullerr(): Nothing {
    throw Error("unexpected null value")
}

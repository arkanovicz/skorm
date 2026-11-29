package com.republicate.skorm

import com.republicate.kddl.ASTDatabase
import com.republicate.kddl.ASTEnum
import com.republicate.kddl.ASTField
import com.republicate.kddl.ASTForeignKey
import com.republicate.kddl.ASTSchema
import com.republicate.kddl.ASTTable
import com.republicate.kddl.DBObject
import com.republicate.kddl.FieldType
import com.republicate.kddl.SemanticException
import com.republicate.kddl.postgresql.PostgreSQLFormatter
import org.atteo.evo.inflector.English
import java.util.*

// what kddl itself applies to every identifier it writes; no dialect overrides it
private val sqlNames = PostgreSQLFormatter(quoted = false, uppercase = false)

/** The name as it is in the database: a model is spelled as its author likes, kddl writes its SQL in snake. */
fun sqlName(modelName: String): String = sqlNames.transform(modelName)

/**
 * The generator names nothing after `name`, the author's spelling, but after this one: SQL takes it as is,
 * and a Kotlin name derived from it is the one the runtime derives from the column.
 */
val DBObject.sqlName: String get() = sqlName(name)

/** A schema, or a table, by its name spelled either way: a ksql file names them as it likes too (`BookAuthor`, `book_author`). */
fun ASTDatabase.schemaNamed(name: String): ASTSchema? = sqlName(name).let { wanted -> schemas.values.find { it.sqlName == wanted } }
fun ASTSchema.tableNamed(name: String): ASTTable? = sqlName(name).let { wanted -> tables.values.find { it.sqlName == wanted } }

@Suppress("unused")
class KotlinTool {
    companion object {
        private val enInflector = English(English.MODE.ENGLISH_CLASSICAL)
    }

    /** Kotlin type name for a field's value. */
    fun type(field: ASTField): String = when (val t = field.type) {
        is FieldType.NamedEnum -> pascal(t.enum.sqlName)
        is FieldType.InlineEnum -> field.alias ?: pascal(field.sqlName)
        is FieldType.Primitive -> kotlinType(t)
    }

    private fun kotlinType(type: FieldType.Primitive): String {
        // stored in the next wider type: the property of the declared width would overflow
        if (type.unsigned) throw SemanticException("unsupported type: $type (no unsigned properties yet; use a wider signed type)")
        return kotlinType(type.base)
    }

    private fun kotlinType(base: String): String = when (base.lowercase(Locale.ROOT)) {
        "boolean" -> "Boolean"
        "char", "text", "varchar" -> "String" // TODO streams for "text"
        "date" -> "LocalDate"
        "timestamp" -> "LocalDateTime"
        "timestamptz" -> "Instant"
        "time" -> "LocalTime"
        // java.time.OffsetTime is JVM-only and kotlinx-datetime has no counterpart
        "timetz" -> throw SemanticException("unsupported type: timetz (no multiplatform offset time yet; use time or timestamptz)")
        // kddl normalizes spellings: one name per type
        "tinyint" -> "Byte"
        "smallint" -> "Short"
        "integer", "serial" -> "Int"
        "bigint", "bigserial" -> "Long"
        "float" -> "Float"
        "double" -> "Double"
        "money", "numeric" -> "Double" // TODO
        "blob" -> "ByteArray"
        "uuid" -> "Uuid"
        "json", "jsonb" -> "Json"
        else -> throw SemanticException("unsupported type: $base")
    }

    /** Velocity helper: getter method name for a field, based on its Kotlin type. */
    fun getter(field: ASTField): String = when (val t = field.type) {
        is FieldType.NamedEnum, is FieldType.InlineEnum -> "getString"
        is FieldType.Primitive -> if (t.base.equals("blob", ignoreCase = true)) "getBytes" else "get${kotlinType(t)}"
    }

    /** Enum class declarations to emit for a schema:
     *  - one per [ASTEnum] referenced by [FieldType.NamedEnum] fields (deduped by identity)
     *  - one per [FieldType.InlineEnum] field (still per-field — collision policy revisited in a future kddl milestone)
     */
    fun enumDecls(schema: ASTSchema): List<EnumDecl> {
        val named = LinkedHashSet<ASTEnum>()
        val inline = mutableListOf<EnumDecl>()
        for (table in schema.tables.values) {
            for (field in table.fields.values) {
                when (val t = field.type) {
                    is FieldType.NamedEnum -> named.add(t.enum)
                    is FieldType.InlineEnum -> inline.add(EnumDecl(field.alias ?: pascal(field.sqlName), t.values))
                    is FieldType.Primitive -> {}
                }
            }
        }
        return named.map { EnumDecl(pascal(it.sqlName), it.values) } + inline
    }

    /** Enum class name to reference from the getter/setter of an enum-typed [field]. */
    fun enumName(field: ASTField): String = when (val t = field.type) {
        is FieldType.NamedEnum -> pascal(t.enum.sqlName)
        is FieldType.InlineEnum -> field.alias ?: pascal(field.sqlName)
        is FieldType.Primitive -> throw IllegalArgumentException("not an enum field: ${field.name}")
    }

    fun isEnum(type: FieldType) = type is FieldType.NamedEnum || type is FieldType.InlineEnum

    data class EnumDecl(val name: String, val values: List<String>)

    fun camel(identifier: String) = IdentifiersMapping.snakeToCamel(identifier)

    fun snake(identifier: String) = IdentifiersMapping.camelToSnake(identifier)

    fun pascal(identifier: String) = IdentifiersMapping.snakeToPascal(identifier)

//    fun propertyType(property: GeneratePropertiesCodeTask.ObjectProperty): String {
//        return when (property.type) {
//            SCALAR -> "Any?"
//            ROW -> "${pascal(property.entity!!)}${if (property.nullable) "?" else ""}"
//            ROWSET -> "Sequence<${property.entity?.let {pascal(it)} ?: "Instance"}>"
//        }
//    }

    fun plural(str: String): String = enInflector.getPlural(str)

    /** [source] replaces the target table in FROM when it is read joined with its descendants. */
    fun foreignKeyForwardQuery(fk: ASTForeignKey, source: String? = null): String {
        val targetPk = fk.towards.getPrimaryKey().also {
            if (it.isEmpty()) throw IllegalStateException("Foreign key target table '${fk.towards.name}' has no primary key")
            if (it.size != fk.fields.size) throw IllegalStateException("Foreign key column count (${fk.fields.size}) doesn't match target primary key size (${it.size}) for FK to '${fk.towards.name}'")
        }
        return "SELECT * FROM ${source ?: "${fk.towards.schema.sqlName}.${fk.towards.sqlName}"} WHERE ${
            targetPk.zip(fk.fields).joinToString(" AND ") {
                "${fk.towards.sqlName}.${it.first.sqlName} = {${it.second.sqlName}}"
            }
        };"
    }

    fun foreignKeyReverseQuery(fk: ASTForeignKey, source: String? = null): String {
        val targetPk = fk.towards.getPrimaryKey().also {
            if (it.isEmpty()) throw IllegalStateException("Foreign key target table '${fk.towards.name}' has no primary key")
            if (fk.fields.size != it.size) throw IllegalStateException("Foreign key column count (${fk.fields.size}) doesn't match target primary key size (${it.size}) for FK from '${fk.from.name}'")
        }
        return "SELECT * FROM ${source ?: "${fk.from.schema.sqlName}.${fk.from.sqlName}"} WHERE ${
            fk.fields.zip(targetPk).joinToString(" AND ") {
                "${fk.from.sqlName}.${it.first.sqlName} = {${it.second.sqlName}}"
            }
        };"
    }

    fun joinTableQuery(join: ASTTable, reverse: Boolean = false, towardsSource: String? = null): String {
        join.foreignKeys.also {
            if (it.isEmpty()) throw IllegalStateException("Join table '${join.name}' has no foreign keys")
            if (it.size < 2) throw IllegalStateException("Join table '${join.name}' needs at least 2 foreign keys, found ${it.size}")
        }
        val fromFk = if (reverse) join.foreignKeys.last() else join.foreignKeys.first()
        val towardsFk = if (reverse) join.foreignKeys.first() else join.foreignKeys.last()
        val from = fromFk.towards
        val towards = towardsFk.towards
        val joinTable = fromFk.from
        assert(joinTable == towardsFk.from)
        val towardsPk = towards.getPrimaryKey().also {
            if (it.isEmpty()) throw IllegalStateException("Join target table '${towards.name}' has no primary key")
        }
        val fromPk = from.getPrimaryKey().also {
            if (it.isEmpty()) throw IllegalStateException("Join source table '${from.name}' has no primary key")
        }
        val towardsRows = towardsSource?.let { "(SELECT * FROM $it)" } ?: "${towards.schema.sqlName}.${towards.sqlName}"
        return "SELECT towards_table.* FROM ${joinTable.schema.sqlName}.${joinTable.sqlName} AS join_table JOIN $towardsRows AS towards_table ON ${
            towardsPk.zip(towardsFk.fields).joinToString(" AND ") {
                "towards_table.${it.first.sqlName} = join_table.${it.second.sqlName}"
            }
        } WHERE ${
            fromFk.fields.zip(fromPk).joinToString(" AND ") {
                "join_table.${it.first.sqlName} = {${it.second.sqlName}}"
            }
        };"
    }

    fun fieldNames(fields: Set<ASTField>) = fields.joinToString(",") { "\"${it.sqlName}\"" }

    fun names(fields: Collection<String>) = fields.joinToString(",") { "\"$it\"" }

    // deprecated
    // fun arguments(fields: Set<String>) = fields.joinToString(",") { "${it}: Any?" }

    fun typedArguments(fields: Collection<Pair<String, String?>>) = fields.joinToString(", ") {
        "${it.first}: ${it.second ?: "Any?"}"
    }

    fun values(fields: Collection<Pair<String, String?>>) = fields.joinToString(",") { it.first }

    // pass args by name so binding is order-independent. Key is the mapped (camel) param
    // name to match query params after identifier mapping; value is the raw arg.
    fun namedValues(fields: Collection<Pair<String, String?>>) =
        fields.joinToString(", ", prefix = "mapOf(", postfix = ")") { "\"${camel(it.first)}\" to ${it.first}" }

    fun capitalize(str: String) = str.replaceFirstChar { it.uppercase() }

    fun decapitalize(str: String) = str.replaceFirstChar { it.lowercase() }

    // only consider single-field keys
    fun isJoinTable(table: ASTTable) =
        table.foreignKeys.size == 2 && table.foreignKeys.flatMap { it.fields }.toSet() == table.fields.values.toSet()

    fun attributeName(column: String) = camel(column.removeSuffix("_id"))

    fun isUniqueFkDest(fk: ASTForeignKey) =
        !fk.from.foreignKeys.filter { it != fk }.map { it -> it.towards }.contains(fk.towards)
}



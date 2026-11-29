package com.republicate.skorm.resolve

/**
 * Everything the templates print, derived once. A template iterates and prints; it derives nothing,
 * so an accessor and its registrations cannot disagree on a name, a type or a direction.
 */
class ResolvedModel(
    /** the database name as declared, `example` */
    val name: String,
    /** `ExampleDatabase`, or `MutableExampleDatabase` for the mutable half */
    val databaseClass: String,
    /** the schemas this kddl schema owns: an imported one is its owner's to generate */
    val schemas: List<ResolvedSchema>,
    /** the databases of the kddl schemas this one imports */
    val imports: List<ImportedDatabase>,
    /** foreign-key and many-to-many navigations, in emission order */
    val joins: List<JoinAttribute>,
    /** ksql attributes, in declaration order, the mutations only in the mutable half; empty without a ksql file */
    val attributes: List<QueryAttribute>,
    /** whether this is the mutable half: the classes extending the read-only ones, with the writes */
    val mutable: Boolean,
    /** the read-only database class the mutable half extends, `ExampleDatabase`; null in the read-only half */
    val base: String?,
    /** the mutable half, hung on the read-only one; null when only the read-only half is generated */
    val mutableTwin: ResolvedModel?
) {
    /** the halves to emit registrations for: this one, then the mutable twin when there is one */
    val halves: List<ResolvedModel> get() = listOfNotNull(this, mutableTwin)

    /** whether a ksql attribute of either half names this simple type */
    fun uses(type: String) = halves.any { half -> half.attributes.any { type in it.types } }
}

/** The database of an imported kddl schema: a property of the importer's database, created with it when absent. */
class ImportedDatabase(
    /** `arkad`, for `import 'arkad.kddl'` */
    val base: String,
    /** `arkad`: the property holding it */
    val property: String,
    /** `com.republicate.arkad.model`, where its generated code is */
    val destPackage: String,
    /** `com.republicate.arkad.model.ArkadDatabase`; in the mutable half the mutable one, when its kddl schema generated one */
    val databaseClass: String,
    /** whether [databaseClass] is a mutable database: the mutable half then overrides the property, and can create its schemas */
    val mutable: Boolean
)

class ResolvedSchema(
    val name: String,
    /** `BookshelfSchema`, `MutableBookshelfSchema` in the mutable half */
    val className: String,
    /** `bookshelf` */
    val objectName: String,
    /** the read-only schema class the mutable one extends, `ExampleDatabase.BookshelfSchema`; null in the read-only half */
    val base: String?,
    val enums: List<EnumDecl>,
    val entities: List<ResolvedEntity>,
    /** the ksql attributes declared on the schema itself: members of its class */
    val attributes: List<QueryAttribute>
)

class EnumDecl(val name: String, val values: List<String>)

class ResolvedEntity(
    val tableName: String,
    /** `Book`, `MutableBook` in the mutable half: the row interface, whose companion is the entity */
    val className: String,
    /** `BookImpl`, `MutableBookImpl`: the class behind the interface */
    val implClass: String,
    /** `book` */
    val objectName: String,
    /** the read-only row interface the mutable one extends, `ExampleDatabase.BookshelfSchema.Book`; null in the read-only half */
    val base: String?,
    /** the key columns, in declaration order: the typed `fetch`, and the typed `new` when a caller gives them */
    val key: List<ResolvedField>,
    /** every column the entity's rows carry: inherited first, then its own */
    val fields: List<ResolvedField>,
    /** the columns declared on this table, which its class declares (inherited ones come from the superclass) */
    val ownFields: List<ResolvedField>,
    /** `ExampleDatabase.MainSchema.Person` for `table vip : person`, null for a table without a parent */
    val parentClass: String?,
    /** `ExampleDatabase.MainSchema.PersonImpl`: what the impl class extends for a subtype, null for a table without a parent */
    val parentImplClass: String?,
    /**
     * What a table with descendants reads from, its descendants' base tables LEFT JOINed on the key:
     * `main.person LEFT JOIN main.base_vip USING (person_id)`. Null for a table without descendants.
     */
    val source: String?,
    /** kind value to subclass, for every descendant: `vip` → `ExampleDatabase.MainSchema.Vip` */
    val kinds: List<Pair<String, String>>,
    /** the value of `kind` for this table's own rows, when it belongs to a hierarchy: `vip` */
    val kindValue: String?,
    /** the navigations declared on this entity: members of its class */
    val joins: List<JoinAttribute>,
    /** the ksql attributes declared on this entity: members of its class */
    val attributes: List<QueryAttribute>
) {
    val hasPrimaryKey get() = key.isNotEmpty()
    /**
     * Whether a caller gives the key at birth, `MutableCountry.new(code)`: declared rather than generated.
     * A hierarchy's rows are not born this way yet: the root's `new(kind, key…)` is pending.
     */
    val naturalKey get() = key.isNotEmpty() && key.none { it.generated } && kindValue == null
}

class ResolvedField(
    /** `title` — the mapped property name */
    val name: String,
    /** the kddl type as declared, e.g. `varchar(100)` */
    val rawType: String,
    /** `String`, `Int`, `Genre`… */
    val kotlinType: String,
    val nullable: Boolean,
    val primaryKey: Boolean,
    val generated: Boolean,
    /** a `var` in the generated class: neither a key nor a hierarchy's `kind`, which the database maintains */
    val writable: Boolean,
    /** `getString`, `getInt`, `getBytes`… */
    val getter: String,
    /** the enum class to convert through, when the field is an enum */
    val enumClass: String?
) {
    /** the property name as written in Kotlin: backticked when it is a keyword */
    val identifier get() = Collisions.identifier(name)
}

/** One navigation: its accessor and both registrations. */
class JoinAttribute(
    /** printed as the comment above the accessor: `forward foreign key`… */
    val label: String,
    /** `bookshelf` — the schema object holding the owning entity */
    val ownerSchema: String,
    /** `book` — the owning entity's name, for `entity("book")` */
    val ownerEntity: String,
    /** `ExampleDatabase.BookshelfSchema.Book` — the accessor's receiver */
    val receiverClass: String,
    /** `tags` */
    val name: String,
    /** `ExampleDatabase.BookshelfSchema.Tag` — the row class returned and registered */
    val targetClass: String,
    val nullable: Boolean,
    val multiple: Boolean,
    /** the core registration's SQL */
    val sql: String,
    /** the client registration's parameter names */
    val params: List<String>
) {
    /** the name as written in Kotlin: backticked when it is a keyword */
    val identifier get() = Collisions.identifier(name)
    /** `Flow<…Tag>`, `…Dude?` */
    val returnType get() = if (multiple) "Flow<$targetClass>" else if (nullable) "$targetClass?" else targetClass
    val verb get() = if (multiple) "query" else "retrieve"
    val registration get() = if (multiple) "rowSetAttribute" else if (nullable) "nullableRowAttribute" else "rowAttribute"
}

/** One ksql attribute or mutation: its accessor, its registrations, and the composite class it may declare. */
class QueryAttribute(
    /** `Book.currentBorrower`, `bookshelf.booksCount` — printed in comments */
    val qualifiedName: String,
    val name: String,
    /** the lines of the accessor's KDoc, from the `/** */` before the declaration; empty without one */
    val doc: List<String>,
    /** `bookshelf` */
    val schema: String,
    /** `ExampleDatabase.BookshelfSchema.Book`, or the schema class when the receiver is the schema */
    val receiverClass: String,
    /** `.entity("book").instanceAttributes`, empty for a schema-level attribute */
    val registrationPath: String,
    /** declared arguments, in order: name to Kotlin type */
    val arguments: List<Pair<String, String>>,
    /** `retrieve`, `query`, `eval`, `perform` */
    val verb: String,
    /** the rows are entities: the mutable half returns their mutable twins, so it redeclares the accessor */
    val entityRows: Boolean,
    /** `<Genre?>`, empty for mutations */
    val generics: String,
    /** ` as CurrentBorrower?`, or empty */
    val cast: String,
    /** `rowSetAttribute<CurrentBorrower>`, `scalarAttribute<Int>`, `mutationAttribute`… */
    val coreRegistration: String,
    /** the client's counterpart, which does not always match core */
    val clientRegistration: String,
    /** `::CurrentBorrower`, `ExampleDatabase.BookshelfSchema.Dude::new`, or null when the row needs no factory */
    val factory: String?,
    val sql: String,
    /** the parameter names the SQL binds, in order */
    val params: List<String>,
    val composite: CompositeClass?,
    /** the simple types it names: arguments, value, composite fields */
    val types: Collection<String>
)

class CompositeClass(
    /** `CurrentBorrower` */
    val className: String,
    /** `ExampleDatabase.BookshelfSchema.DudeImpl` or `Json.MutableObject`: composites are read-only rows */
    val parentClass: String,
    val fields: List<CompositeField>
)

class CompositeField(val name: String, val type: String, val nullable: Boolean) {
    val identifier get() = Collisions.identifier(name)
}

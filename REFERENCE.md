# Skorm reference

[Gradle plugin](#gradle-plugin) ·
[Read-only and mutable](#read-only-and-mutable) ·
[Rows](#rows) ·
[Transactions](#transactions) ·
[Configuration](#configuration) ·
[REST](#rest) ·
[Without generated code](#without-generated-code) ·
[kddl](#kddl) ·
[ksql](#ksql) ·
[Importing a kddl schema](#importing-a-kddl-schema)

## Gradle plugin

- `model`: the kddl model. Alternatively `datasource`, a JDBC URL to reverse-engineer it from. Exactly one of them.
- `attributes`: the ksql file. Optional.
- `destPackage`: package of the generated code.
- `dialect`: `postgresql` or `hypersql` (H2, HSQLDB), required to emit the creation script.
- `core`, `client`: force the server or client code on or off. By default they follow the Kotlin targets.
- `readOnly`: generate the read-only half alone.
- `imports`: where to find [imported kddl schemas](#importing-a-kddl-schema).
- `outputDirectory`: `build/generated-src` by default.

The `generateSkormCode` task writes, and adds to the matching source sets:

```
build/generated-src/
├── common/kotlin       row interfaces and their impl classes, navigations, attribute accessors
├── core/kotlin         server-side attribute registrations
├── core/resources      database creation script
└── client/kotlin       REST client attribute registrations
```

A kddl model may `include 'other.kddl'`, relative to itself. Editing an included file reruns the generation.

## Read-only and mutable

Code that must not write, a render or a user-edited template, is handed a database that cannot:

```
ExampleDatabase                          MutableExampleDatabase : ExampleDatabase, MutableDatabase
  BookshelfSchema                          MutableBookshelfSchema : BookshelfSchema, MutableSchema
    interface Book : Instance                interface MutableBook : Book, MutableInstance
      companion object : Entity               companion object : Entity, MutableEntity
      val title; fun author(); fun tags()      override var title; override fun tags(): Flow<MutableTag>
      fun currentBorrower()                    fun lend(dude_id: Long)        // ksql mutations
    open class BookImpl : InstanceImpl, Book   open class MutableBookImpl : MutableInstanceImpl, MutableBook
```

- **Companions** are the entities. `Book.fetch(id)` reads through the read-only database, `MutableBook.fetch(id)` through the mutable one.
- **Creating** a row goes through `MutableBook.new()`. A key is never set: the insert generates it, or `new` takes it,
  as in `MutableCountry.new("fr")`.
- **One processor** serves both halves: constructing the mutable database builds its read-only sibling, `mutableDb.readOnly`.
- **Reflection** does not get around it: a read-only database sees its processor through a `ReadOnlyProcessor`,
  whose `perform` throws.

An application that never writes constructs `ExampleDatabase` alone.

## Rows

Many rows come as a cold `Flow`: nothing runs until it is collected. Collect it once, inside the
transaction it was queried in. Over JDBC, rows are streamed `jdbc.fetchSize` at a time (1000 by default).

Functions are `suspend`. Each navigation and query has a blocking twin, on the impl class or the schema:
`BookImpl.tagsBlocking()`, which reflection sees as `tags()`, so a template engine can call it. A twin parks its thread, so render off the event loop:
`withContext(Dispatchers.IO) { template.merge(…) }`.

## Transactions

`database.transaction { … }` commits on exit, and rolls back then rethrows on any throw. With several
schemas, name the one to start in: `transaction("schema") { … }`.

- Nested blocks on the same database join the enclosing transaction.
- A transaction holds one connection: no parallel coroutines inside the block.
- Collect row flows before the block exits.
- Not available over REST. A multi-statement mutation, `mut x = { …; …; }`, runs in one transaction.

## Configuration

Hooks:

+ [identifiers mapping](#identifiers-mapping) (snake to camel, lowercase, ...)
+ [values filtering](#values-filtering) (trim, parse json, ...)
+ fields filtering (planned)

### Identifiers mapping

```kotlin
database.configure(mapOf(
    "core" to mapOf(
        "mapping" to mapOf(
            "read" to "snake_to_camel",   // DB columns: user_name → Kotlin: userName
            "write" to "camel_to_snake"   // Kotlin: userName → DB columns: user_name
        )
    )
))
```

These are the defaults, and written names are then quoted in the database's own case. A value may chain several mappers, separated by commas: `snake_to_camel`, `camel_to_snake`,
`snake_to_pascal`, `pascal_to_snake`, `lowercase`, `uppercase`, or your own (`IdentifiersMapping["name"] = { … }`).

### Values filtering

Filters apply to the values read, by SQL type. `lowercase`, `uppercase` and `parseJson` are provided.

```kotlin
ValuesFiltering["trim"] = { it?.toString()?.trim() }   // stock filters: lowercase, uppercase, parseJson
database.configure(mapOf(
    "core" to mapOf(
        "filter" to mapOf(
            "read" to mapOf(
                "text" to "trim"
            )
        )
    )
))
```

`json` and `jsonb` columns are parsed by default. `filter.write` is accepted but not applied yet.

### JDBC connector

```kotlin
database.configure(mapOf(
    "core" to mapOf(            // the processor's settings
        "jdbc" to mapOf(        // its connector's
            "url" to "jdbc:postgresql://localhost:5432/mydb",
            "login" to "dbuser",
            "password" to "secret"
        )
    )
))
```

### Read connector

`CoreProcessor(connector, readConnector)` runs the reads of the read-only database on the second connector.
Give it a SELECT-only role, and the database itself guarantees the read-only half.

It is configured under `core.read` (`core.read.jdbc.url`, …), or like the first connector if that is absent.
Inside a transaction of the mutable database, the read-only one reads on the transaction's connection.

## REST

On the server:

```kotlin
route("/api/example") {                         // the client's base URL, then the database's name
    rest(MutableExampleDatabase.bookshelf)      // ExampleDatabase.bookshelf: no write routes
}
```

On the client:

```kotlin
val database = MutableExampleDatabase(ApiClient("https://example.com/api"))
database.initialize()
```

The server needs a JSON converter: see the bookshelf's
[Server.kt](examples/bookshelf/src/jvmMain/kotlin/com/republicate/skorm/bookshelf/Server.kt).

## Without generated code

When the schema is only known at runtime:

```kotlin
// Navigate the model: a mutable database's entities hand out mutable rows
val schema = database.schema("todos")
val taskEntity = schema.entity("task")

// CRUD operations
val task = taskEntity.new() as MutableInstance
task.put("title", "Learn skorm")      // the typed write; a row is not a MutableMap, so no task["title"] = …
task.put("completed", false)
task.insert()

val fetched = taskEntity.fetch(task["taskId"]!!) as MutableInstance?
fetched?.let {
    it.put("completed", true)
    it.update()
}

taskEntity.browse().collect { println(it["title"]) }
```

## kddl

The syntax is documented by the [kddl project](https://github.com/arkanovicz/kddl). Names may be written in
snake or camel: the database gets `first_name`, Kotlin gets `firstName`.

### Types

| kddl | Kotlin |
|---|---|
| `varchar(n)`, `char(n)`, `text` | `String` |
| `tinyint`, `smallint`, `integer`, `bigint` | `Byte`, `Short`, `Int`, `Long` |
| `serial`, `bigserial` | `Int`, `Long` |
| `float`, `double` | `Float`, `Double` |
| `numeric(p,s)`, `money` | `Double`, for now |
| `boolean` | `Boolean` |
| `date`, `time`, `timestamp` | `LocalDate`, `LocalTime`, `LocalDateTime` (kotlinx-datetime) |
| `timestamptz` | `kotlin.time.Instant` |
| `enum(…)`, or a declared enum | an enum class |
| `uuid`, `json`, `jsonb`, `blob` | `Uuid`, `Json`, `Json`, `ByteArray` |

Unsigned integers and `timetz` are not supported yet.

### Links

```
book *-- author      // Book.author() and Author.books()
borrowing -> book    // Borrowing.book() only: a chevron restricts to the reference
book *-* tag         // Book.tags() and Tag.books(), through a join table

table book {
  donor -- dude?     // Book.donor() and Dude.donorBooks()
  editor -> dude?    // Book.editor() only
}
```

When two links reach the same table, as here, the collection takes the field's name: `donorBooks()`, not `books()`.

## ksql

```
database <name> {
  schema <name> {
    attr [Entity.]name[(params)]: ReturnType = SQL;
    mut [Entity.]name[(params)] = SQL;
    mut [Entity.]name[(params)] = { SQL; SQL; ... }
  }
}
```

`attr` declares a query, `mut` a mutation. Each becomes a member function of its schema, or of its entity's rows
(for a mutation, the mutable ones).
A `/** … */` comment before a declaration becomes the function's KDoc.

### Return types

| Syntax | Returns |
|---|---|
| `Type` | a value |
| `Entity` | a row of the entity |
| `(field: Type, …)` | an object |
| `(Entity, field: Type, …)` | a row of the entity, with extra fields |
| `Json.Object` | a row as it comes, untyped |

`?` makes any of them nullable, `*` makes it a `Flow`. A composite's field takes its own `?`.

A type is `Int`, `Long`, `Float`, `Double`, `Boolean`, `Char`, `String`, `LocalDate`, `LocalTime`, `LocalDateTime` or
`Instant`. An entity of another schema is qualified: `main.Person`.

### Parameters

`{name}` is a parameter. On an entity, the row's own fields are available. Declare the others in the signature,
with a type or an enum of the model: `?` makes one nullable, `*` makes it a list.

A list binds as a SQL array, for `= ANY({ids})`. It needs an engine that has them: PostgreSQL, H2 or HSQLDB.
Where the engine cannot type a null, cast it: `{dude_id}::int IS NULL`. Over REST, list and null arguments
are not carried yet.

### Examples

```
attr booksCount: Int =
  SELECT count(*) FROM book;

attr booksAmong(ids: Int*): Book* =
  SELECT * FROM book WHERE book_id = ANY({ids}) ORDER BY book_id;

attr Author.titles: String* =
  SELECT title FROM book WHERE author_id = {author_id} ORDER BY title;

// the row is a CurrentBorrower: a Dude, with a borrowingDate
attr Book.currentBorrower: (Dude, borrowing_date: LocalDate)? =
  SELECT dude.*, borrowing_date FROM borrowing
    JOIN dude USING (dude_id)
    WHERE book_id = {book_id} AND restitution_date IS NULL;

mut Book.lend(dude_id: Long) =
  INSERT INTO borrowing (dude_id, book_id, borrowing_date)
    VALUES ({dude_id}, {book_id}, now());

mut newBookBy(author_name: String, title: String) = {
  INSERT INTO author (name) VALUES ({author_name});
  INSERT INTO book (title, author_id, genre)
    SELECT {title}, author_id, 'novel' FROM author WHERE name = {author_name};
}
```

## Importing a kddl schema

A module can link to the tables of another, in the same physical database, and get the other module's own
classes back from the navigations:

```
import 'bookshelf.kddl'

database club {
  schema club {
    table review {
      *review_id serial
      book -> bookshelf.book        // a link to an imported table
      stars integer
    }
  }
}
```

```kotlin
dependencies { implementation(project(":bookshelf")) }   // or the artifact of the module that owns it

skorm {
    model.set(file("src/main/model/club.kddl"))
    destPackage.set("com.republicate.skorm.club")
    dialect.set("hypersql")
    imports.from(configurations.runtimeClasspath)        // directories and jars where imported kddl schemas are found
}
```

```kotlin
val club = MutableClubDatabase(CoreProcessor(JdbcConnector()))
club.configure(config)
club.initialize()                 // brings up the bookshelf's database too, on the same processor
club.createMissingSchemas()       // the bookshelf's schema first, then the club's, each only if it is not there

val book: MutableBook = review.book()        // the bookshelf's own class
club.transaction { /* writes to both, one transaction */ }
```

What the importer gets:

- Nothing generated for the imported schemas, neither classes nor DDL.
- One-way links, returning the owner's classes.
- A many-to-many through a join table of its own (`*member_id --> member`, `*book_id -> bookshelf.book`),
  navigable from its side only.
- The imported database as a property bearing its name, `club.example`. Configuring and initializing the importer covers both.
- ksql attributes returning imported entities (`bookshelf.Book*`), but none declared on them.

The owner has nothing to do: its jar ships its kddl schema, its schema info and its creation script
(`META-INF/kddl/bookshelf.kddl`, `META-INF/skorm/bookshelf.properties` and `.sql`). An importer needs the first
two on `imports`, and the owner's classes on its classpath.

Migrate in the order of creation: imported kddl schemas first.

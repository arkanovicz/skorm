# Skorm

*Schema-first object-relational mapping in Kotlin, on the server and in the browser.*

[Skorm](https://github.com/arkanovicz/skorm) and [Kroom](https://github.com/arkanovicz/kroom) share
one philosophy: separate the **logic** of an application from its **machinery**. Whoever designs the
application expresses its operating principles, without having to deal with the complexity of the
technical layers:

- what the data is: its schema, in [kddl](https://github.com/arkanovicz/kddl);
- how it is queried and changed: its queries and mutations, in ksql (Skorm);
- how the application reacts: its states, events and decisions, in Kotlin (Kroom).

Either library works without the other.

With Skorm, you declare tables and links in kddl, queries and mutations in plain SQL. The build
generates typed Kotlin: a type per table, a function per link, query and mutation. No annotations,
no SQL in your code.

The model is reentrant: links, queries and mutations chain freely.

The same code runs over JDBC on the server and over REST in the browser. Immutability is structural:
the read-only half of the model has no writes to call.

## Concepts

A **database** holds **schemas**, a schema holds **entities** (tables or views), an entity holds
**instances** (rows). All of them only read; their `Mutable` twins add the writes.

An entity fetches its instances: `fetch(key)`, `browse()`. A mutable instance writes itself: `insert()`,
`update()`, `delete()`.

A **link** between two entities becomes functions on their instances: `book.author()`, `author.books()`.

An **attribute** is a query or a mutation:

| Attribute | Returns | Verb |
|---|---|---|
| `ScalarAttribute` | a value | `eval` |
| `ScalarSetAttribute` | a `Flow` of values | `harvest` |
| `RowAttribute`, `NullableRowAttribute` | a row | `retrieve` |
| `RowSetAttribute` | a `Flow` of rows | `query` |
| `MutationAttribute` | the number of changed rows, or the generated key | `perform` |

A `Flow` is Kotlin's asynchronous stream: `collect { … }` reads it, element by element.

A **processor** runs the attributes: `CoreProcessor` through a connector (JDBC), `ApiClient` through REST.

All of it is **reentrant**: every instance can in turn be navigated, queried and, when mutable, changed.

```kotlin
val book = MutableBook.fetch(1)!!
book.lend(aliceId)                                  // a mutation
book.currentBorrower()?.name                        // a query: the row it returns is a Dude
book.author().titles()                              // a link, then a query
book.author().books().collect { it.restitute() }    // two links, then a mutation on each row
```

## Quick Start

Let's create a simple todo list application.

### 1. Define your schema (`todo.kddl`)

```
database todo_app {
  schema todos {
    table task {
      *task_id serial
      title varchar(200)
      completed boolean = false
    }
  }
}
```

### 2. Add custom queries and mutations (`todo.ksql`, optional)

```
database todo_app {
  schema todos {
    attr pendingCount: Int =
      SELECT count(*) FROM task WHERE completed = false;

    mut Task.toggle =
      UPDATE task SET completed = NOT completed WHERE task_id = {task_id};
  }
}
```

### 3. Configure the Gradle plugin (`build.gradle.kts`)

```kotlin
plugins {
    kotlin("multiplatform") version "2.4.0"
    id("com.republicate.skorm") version "0.35"
}

skorm {
    model.set(file("src/commonMain/model/todo.kddl"))
    attributes.set(file("src/commonMain/model/todo.ksql"))    // optional
    destPackage.set("com.example.todo")
    dialect.set("hypersql")                                   // H2 and HSQLDB; or "postgresql"
    // readOnly.set(true)                                     // only the read-only half, for a build that never writes
}

kotlin {
    jvm()
    sourceSets {
        commonMain.dependencies {
            implementation("com.republicate.skorm:skorm-common:0.35")
        }
        // the JVM backend
        jvmMain.dependencies {
            implementation("com.republicate.skorm:skorm-core:0.35")
            implementation("com.republicate.skorm:skorm-jdbc:0.35")
            runtimeOnly("com.h2database:h2:2.5.252")
        }
        // a JS or wasm client takes com.republicate.skorm:skorm-api-client:0.35
    }
}
```

That is the whole build: the plugin adds the generated code to your source sets.

### 4. Use the generated code

```kotlin
// Initialize database (JVM): the mutable one, since we insert below
val database = MutableTodoAppDatabase(CoreProcessor(JdbcConnector()))
database.configure(mapOf(
    "core" to mapOf(
        "jdbc" to mapOf(
            "url" to "jdbc:h2:mem:todo",
            "login" to "sa"
        )
    )
))
database.initialize()   // registers the entities, the navigations and the ksql attributes (pendingCount, toggle)
database.createMissingSchemas()   // runs the generated creation script when the schema is not there yet

// Create a task
val task = MutableTask.new().apply {
    title = "Learn skorm"
    completed = false
    insert()
}

// Fetch and update
val fetched = MutableTask.fetch(task.taskId)
fetched?.let {
    it.completed = true
    it.update()
}

// Browse all tasks, read-only rows through the read-only sibling
Task.browse().collect { println(it.title) }
```

## Transactions

Every operation inside the block joins the transaction, with no handle to pass around.

```kotlin
database.transaction {        // or transaction("schema") { ... } for multi-schema databases
    task.update()
    MutableTask.new().apply { title = "follow-up"; insert() }
}                             // commit on exit; rollback (and rethrow) on any throw
```

There are no client-side transactions over REST: declare the statements as one mutation, `mut x = { …; …; }`.

## Going further

- [REFERENCE.md](REFERENCE.md): plugin options, configuration, ksql syntax, importing a kddl schema.
- [kddl](https://github.com/arkanovicz/kddl): the model syntax.
- [examples/bookshelf](examples/bookshelf): a JVM server and a JS client on one model.
- [examples/club](examples/club): a kddl schema importing the bookshelf's.

## Disclaimer

Versions 0.7 and upwards have been co-authored with AI agents.

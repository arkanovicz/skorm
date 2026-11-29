package com.republicate.skorm

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Generated inheritance, end to end: a consumer built with TestKit generates and compiles `Vip : Person`,
 * then its own test runs against a Testcontainers PostgreSQL — HyperSQL has no table inheritance.
 * Skipped only where there is no Docker at all; a Docker present but unreachable fails, loudly.
 */
class InheritanceTest {

    @TempDir
    lateinit var dir: File

    @Test
    fun `rows of a hierarchy come back as their kind, and a subtype answers to its parent's navigations`() {
        assumeTrue(System.getenv("SKORM_SKIP_PG_TESTS") == null, "SKORM_SKIP_PG_TESTS set")
        assumeTrue(System.getenv("DOCKER_HOST") != null || File("/var/run/docker.sock").exists(), "no Docker on this host")

        val skorm = File("..").canonicalFile.invariantSeparatorsPath
        dir.resolve("settings.gradle.kts").writeText("""
            rootProject.name = "inheritance"
            pluginManagement {
                repositories { gradlePluginPortal(); mavenCentral(); mavenLocal() }
                includeBuild("$skorm")
            }
            dependencyResolutionManagement { repositories { mavenCentral(); mavenLocal() } }
            includeBuild("$skorm")
        """.trimIndent())
        dir.resolve("src/main/model").mkdirs()
        dir.resolve("src/test/kotlin").mkdirs()
        dir.resolve("build.gradle.kts").writeText("""
            plugins {
                kotlin("jvm") version "2.4.0"
                id("com.republicate.skorm")
            }
            kotlin {
                jvmToolchain(21)
                compilerOptions { apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_2) } // the stack's: Instant is experimental there
            }
            skorm {
                model.set(file("src/main/model/inh.kddl"))
                attributes.set(file("src/main/model/inh.ksql"))
                destPackage.set("inh.model")
                dialect.set("postgresql")
            }
            dependencies {
                implementation("com.republicate.skorm:skorm-common")
                implementation("com.republicate.skorm:skorm-core")
                implementation("com.republicate.skorm:skorm-jdbc")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
                implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.7.1")
                implementation("io.github.oshai:kotlin-logging:8.0.4")
                runtimeOnly("org.postgresql:postgresql:42.7.4")
                runtimeOnly("org.slf4j:slf4j-simple:2.0.16")
                testImplementation(kotlin("test"))
                testImplementation("org.testcontainers:postgresql:${System.getProperty("testcontainers.version")}")
            }
            tasks.test {
                useJUnitPlatform()
                testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
            }
        """.trimIndent())
        dir.resolve("src/main/model/inh.kddl").writeText("""
            database inh {
              schema main {
                table person {
                  name varchar(50)
                  seen timestamptz?
                }
                table vip : person { since date }
                table address {
                  city varchar(50)
                  owner -- person
                }
                table country {
                  *code char(2)                    // a natural key: given at birth, MutableCountry.new(code)
                  label varchar(50)
                  meta jsonb?                      // a Json value, bound as text and read back as Json
                }
                table identity {
                  *service enum('google', 'email') // a composite key with an enum part
                  *external_id varchar(100)
                  owner -- person
                }
                table line {
                  *line_id bigserial              // generated like a serial, read back on insert
                  text varchar(50)
                }
                table student {                    // links between tables keyed alike: kddl names the columns
                  *id serial
                  name varchar(20)
                }
                table course {
                  *id serial
                  title varchar(20)
                }
                table lesson {
                  *id serial
                  topic varchar(20)
                }
                student *-* course
                lesson *-- course
              }
              schema club {                        // a second schema: its ksql types name main's tables qualified
                table team {
                  name varchar(20)
                }
                team *-- main.person               // column person_id: the captain
              }
            }
        """.trimIndent())
        dir.resolve("src/main/model/inh.ksql").writeText("""
            database inh {
              schema main {
                attr lastSeen: Instant? =
                  SELECT max(seen) FROM person;
                attr seenSince(since: Instant): Int =
                  SELECT count(*) FROM person WHERE seen >= {since};
                /** Persons, all of them without an id: `persons/*`. */
                attr seenBy(person_id: Int?): Int =
                  SELECT count(*) FROM person WHERE {person_id}::int IS NULL OR person_id = {person_id};
                attr named(names: String*): Int =
                  SELECT count(*) FROM person WHERE name = ANY({names});
                attr identities(services: Service*): Int =
                  SELECT count(*) FROM identity WHERE service = ANY({services});
              }
              schema club {
                attr Team.others: main.Person* =
                  SELECT * FROM main.person WHERE person_id <> {person_id} ORDER BY name;
                attr Team.captain: (main.Person, team: String) =
                  SELECT person.*, team.name AS team FROM club.team JOIN main.person USING (person_id) WHERE team.name = {name};
              }
            }
        """.trimIndent())
        dir.resolve("src/test/kotlin/InheritanceCheck.kt").writeText("""
            @file:OptIn(kotlin.time.ExperimentalTime::class)

            import com.republicate.kson.Json
            import com.republicate.kson.toJsonObject
            import com.republicate.skorm.core.CoreProcessor
            import com.republicate.skorm.core.mutationAttribute
            import com.republicate.skorm.jdbc.JdbcConnector
            import inh.model.*
            import kotlinx.coroutines.runBlocking
            import kotlinx.coroutines.flow.*
            import kotlinx.datetime.LocalDate
            import kotlin.time.Instant
            import org.testcontainers.containers.PostgreSQLContainer
            import kotlin.test.Test
            import kotlin.test.assertEquals
            import kotlin.test.assertIs
            import kotlin.test.assertIsNot

            typealias Person = InhDatabase.MainSchema.Person
            typealias Vip = InhDatabase.MainSchema.Vip
            typealias Address = InhDatabase.MainSchema.Address
            typealias PersonKind = InhDatabase.MainSchema.PersonKind
            typealias Country = InhDatabase.MainSchema.Country
            typealias Identity = InhDatabase.MainSchema.Identity
            typealias Service = InhDatabase.MainSchema.Service
            typealias MutablePerson = MutableInhDatabase.MutableMainSchema.MutablePerson
            typealias MutableVip = MutableInhDatabase.MutableMainSchema.MutableVip
            typealias MutableAddress = MutableInhDatabase.MutableMainSchema.MutableAddress
            typealias MutableCountry = MutableInhDatabase.MutableMainSchema.MutableCountry
            typealias MutableIdentity = MutableInhDatabase.MutableMainSchema.MutableIdentity
            typealias MutableLine = MutableInhDatabase.MutableMainSchema.MutableLine
            typealias Student = InhDatabase.MainSchema.Student
            typealias Course = InhDatabase.MainSchema.Course
            typealias MutableStudent = MutableInhDatabase.MutableMainSchema.MutableStudent
            typealias MutableCourse = MutableInhDatabase.MutableMainSchema.MutableCourse
            typealias MutableLesson = MutableInhDatabase.MutableMainSchema.MutableLesson
            typealias MutableStudentCourse = MutableInhDatabase.MutableMainSchema.MutableStudentCourse
            typealias Team = InhDatabase.ClubSchema.Team
            typealias MutableTeam = MutableInhDatabase.MutableClubSchema.MutableTeam

            class InheritanceCheck {
                @Test
                fun check() {
                    PostgreSQLContainer("postgres:16-alpine").use { pg ->
                        pg.start()
                        val db = MutableInhDatabase(CoreProcessor(JdbcConnector()))
                        db.configure(mapOf("core" to mapOf("jdbc" to mapOf(
                            "url" to pg.jdbcUrl, "login" to pg.username, "password" to pg.password))).toJsonObject())
                        db.initialize()
                        db.mutationAttribute("create", InheritanceCheck::class.java.getResource("/META-INF/skorm/inh.sql")!!.readText())
                        runBlocking {
                            db.perform("create")
                            val seen = Instant.parse("2026-11-02T07:34:56.123456Z")
                            val alice = MutablePerson.new().apply { name = "Alice"; this.seen = seen }.also { it.insert() }
                            val bob = MutableVip.new().apply { name = "Bob"; since = LocalDate(2020, 1, 1) }.also { it.insert() }
                            MutableAddress.new().apply { city = "Paris"; owner = bob.personId }.insert()

                            // browse through the mutable database: every row as its kind, a Vip complete with its own columns
                            val all = MutablePerson.browse().toList()
                            assertEquals(2, all.size)
                            val bobRow = all.single { it.name == "Bob" }
                            assertIs<MutableVip>(bobRow)
                            assertEquals(PersonKind.vip, bobRow.kind)
                            assertEquals(LocalDate(2020, 1, 1), bobRow.since)
                            assertIsNot<Vip>(all.single { it.name == "Alice" })
                            // a new row knows its kind, and so does its fetched twin
                            assertEquals(PersonKind.person, alice.kind)
                            assertEquals(PersonKind.vip, bob.kind)
                            assertEquals(PersonKind.person, MutablePerson.fetch(alice.personId)!!.kind)
                            // a timestamptz is an Instant, both ways
                            assertEquals(seen, MutablePerson.fetch(alice.personId)!!.seen)
                            assertEquals(seen, db.main.lastSeen())
                            assertEquals(1, db.main.seenSince(seen))
                            assertEquals(0, db.main.seenSince(Instant.parse("2026-11-02T07:34:57Z")))
                            // a nullable argument: null reaches the engine, where the cast types it
                            assertEquals(2, db.main.seenBy(null))
                            assertEquals(1, db.main.seenBy(alice.personId))

                            // fetch, and a navigation to a hierarchy member
                            assertIs<MutableVip>(MutablePerson.fetch(bob.personId))
                            assertIs<MutableVip>(MutableAddress.browse().first().owner())

                            // an inherited navigation, asked of a Vip: registered on person, found from vip
                            assertEquals(listOf("Paris"), bob.addresses().map { it.city }.toList())

                            // the read-only sibling reads the same rows as read-only types: a Vip, but nothing mutable
                            assertIs<InhDatabase>(db.readOnly)
                            val readOnlyBob = Person.fetch(bob.personId)!!
                            assertIs<Vip>(readOnlyBob)
                            assertIsNot<com.republicate.skorm.MutableInstance>(readOnlyBob)
                            assertEquals(listOf("Paris"), readOnlyBob.addresses().map { it.city }.toList())
                            assertEquals(2, Person.browse().count())

                            // a natural key is given to new(), typed, and fetch() takes it typed as well
                            val meta = Json.parse("[{\"id\":\"tea\",\"count\":2}]")!!
                            MutableCountry.new("fr").apply { label = "France"; this.meta = meta }.insert()
                            assertEquals("France", Country.fetch("fr")!!.label)
                            // a jsonb column takes a Json value and gives one back
                            val fetchedMeta = Country.fetch("fr")!!.meta
                            assertIs<Json.Array>(fetchedMeta)
                            assertEquals(meta.toString(), fetchedMeta.toString())
                            MutableIdentity.new(Service.google, "alice@gmail").apply { owner = alice.personId }.insert()
                            assertEquals(alice.personId, Identity.fetch(Service.google, "alice@gmail")!!.owner)
                            assertEquals(Service.google, MutableIdentity.fetch(Service.google, "alice@gmail")!!.service)
                            // a list argument: a SQL array, untyped so that the native enum column types it
                            assertEquals(2, db.main.named(listOf("Alice", "Bob", "Nobody")))
                            assertEquals(0, db.main.named(emptyList()))
                            assertEquals(1, db.main.identities(listOf(Service.google)))
                            assertEquals(0, db.main.identities(listOf(Service.email)))
                            // a bigserial key is generated: read back on insert
                            val line = MutableLine.new().apply { text = "hello" }.also { it.insert() }
                            assertEquals("hello", MutableLine.fetch(line.lineId)!!.text)

                            // links between tables keyed alike: columns course_id, student_id, as kddl names them
                            val carol = MutableStudent.new().apply { name = "Carol" }.also { it.insert() }
                            val dave = MutableStudent.new().apply { name = "Dave" }.also { it.insert() }
                            val maths = MutableCourse.new().apply { title = "Maths" }.also { it.insert() }
                            val music = MutableCourse.new().apply { title = "Music" }.also { it.insert() }
                            for ((student, course) in listOf(carol to maths, carol to music, dave to maths))
                                MutableStudentCourse.new().apply { studentId = student.id; courseId = course.id }.insert()
                            val lesson = MutableLesson.new().apply { topic = "Algebra"; courseId = maths.id }.also { it.insert() }
                            assertEquals(listOf("Maths", "Music"), MutableStudent.fetch(carol.id)!!.courses().map { it.title }.toList().sorted())
                            assertEquals(listOf("Maths"), MutableStudent.fetch(dave.id)!!.courses().map { it.title }.toList())
                            assertEquals(listOf("Carol", "Dave"), MutableCourse.fetch(maths.id)!!.students().map { it.name }.toList().sorted())
                            assertEquals(listOf("Carol"), MutableCourse.fetch(music.id)!!.students().map { it.name }.toList())
                            assertEquals("Maths", MutableLesson.fetch(lesson.id)!!.course().title)
                            assertEquals(listOf("Algebra"), MutableCourse.fetch(maths.id)!!.lessons().map { it.topic }.toList())
                            assertEquals(emptyList(), MutableCourse.fetch(music.id)!!.lessons().map { it.topic }.toList())
                            // and through the read-only sibling
                            assertEquals(listOf("Maths", "Music"), Student.fetch(carol.id)!!.courses().map { it.title }.toList().sorted())
                            assertEquals(listOf("Algebra"), Course.fetch(maths.id)!!.lessons().map { it.topic }.toList())

                            // an attribute of the club schema returning main's entities, mutable from the mutable half
                            MutableTeam.new().apply { name = "Reds"; personId = alice.personId }.insert()
                            val others = MutableTeam.browse().single().others().toList()
                            assertEquals(listOf("Bob"), others.map { it.name })
                            assertIs<MutablePerson>(others.single())
                            val readOnlyOthers = Team.browse().single().others().toList()
                            assertEquals(listOf("Bob"), readOnlyOthers.map { it.name })
                            assertIsNot<com.republicate.skorm.MutableInstance>(readOnlyOthers.single())
                            // a composite on main's entity
                            val captain = Team.browse().single().captain()
                            assertIs<Person>(captain)
                            assertEquals("Alice" to "Reds", captain.name to captain.team)
                        }
                    }
                }
            }
        """.trimIndent())

        val result = GradleRunner.create()
            .withProjectDir(dir)
            .withArguments(":test")
            .forwardOutput()
            .build()
        assertTrue(result.task(":test")?.outcome in setOf(TaskOutcome.SUCCESS, TaskOutcome.FROM_CACHE))
    }
}

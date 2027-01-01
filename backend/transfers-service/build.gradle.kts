import dev.detekt.gradle.Detekt

plugins {
	id("ledgerpayments.kotlin-hexagonal-service")
}

description = "Transfer requests, idempotency keys and transfer state"

// The jOOQ code is generated from the migrations and committed, because docker build has no database to generate from (ADR 7).
val migrations = layout.projectDirectory.dir("src/main/resources/db/migration")
val committedJooq = layout.projectDirectory.dir("src/generated/kotlin")

kotlin.sourceSets.main {
	kotlin.srcDir(committedJooq)
}

val jooqCodegen = sourceSets.create("jooqCodegen")

dependencies {
	"jooqCodegenImplementation"("org.flywaydb:flyway-database-postgresql")
	"jooqCodegenImplementation"("org.jooq:jooq-codegen")
	"jooqCodegenImplementation"("org.testcontainers:testcontainers-postgresql")
	"jooqCodegenRuntimeOnly"("org.postgresql:postgresql")
	implementation("org.springframework.boot:spring-boot-starter-kafka")
	implementation("org.springframework.boot:spring-boot-starter-security-oauth2-client")
	implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
	testImplementation(project(":events-contract"))
	testImplementation("com.networknt:json-schema-validator:3.0.9")
	testImplementation("com.ninja-squad:springmockk:5.0.1")
	testImplementation("io.kotest:kotest-assertions-core:6.3.0")
	testImplementation("io.kotest:kotest-property:6.3.0")
	testImplementation("org.springframework.boot:spring-boot-starter-kafka-test")
	testImplementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server-test")
	testImplementation("org.testcontainers:testcontainers-kafka")
	testImplementation("org.wiremock:wiremock-standalone:3.13.3")
}

val generateJooq =
	tasks.register<JavaExec>("generateJooq") {
		description = "Generates the jOOQ code from the migrations into the build folder. Needs Docker."
		val generated = layout.buildDirectory.dir("generated-jooq")
		inputs.dir(migrations).withPathSensitivity(PathSensitivity.RELATIVE)
		outputs.dir(generated)
		classpath = jooqCodegen.runtimeClasspath
		mainClass = "io.github.alexandervoyuev.ledgerpayments.transfers.GenerateJooqKt"
		args(migrations.asFile.path, generated.get().asFile.path)
	}

tasks.register<Sync>("updateJooq") {
	group = "build"
	description = "Replaces the committed jOOQ code. Run it after a migration changes."
	from(generateJooq)
	into(committedJooq)
}

val checkJooq =
	tasks.register("checkJooq") {
		group = "verification"
		description = "Fails if the committed jOOQ code is not what the migrations give."
		val generated = files(generateJooq).asFileTree
		val committed = fileTree(committedJooq)
		inputs.files(generated, committed)
		doLast {
			fun contents(tree: FileTree): Map<String, String> =
				buildMap {
					tree.visit { if (!isDirectory) put(relativePath.pathString, file.readText()) }
				}
			if (contents(generated) != contents(committed)) {
				throw GradleException("The jOOQ code is out of date. Run ./gradlew :transfers-service:updateJooq and commit it.")
			}
		}
	}

tasks.check {
	dependsOn(checkJooq)
}

tasks.test {
	// SignInIT runs against this setup, so a change to it must run the tests again.
	inputs.dir("../keycloak").withPathSensitivity(PathSensitivity.RELATIVE)
}

// Nobody edits generated code, so nobody needs to hear about its style.
tasks.withType<Detekt>().configureEach {
	exclude { it.file.startsWith(committedJooq.asFile) }
}

ktlint {
	filter {
		exclude { it.file.startsWith(committedJooq.asFile) }
	}
}

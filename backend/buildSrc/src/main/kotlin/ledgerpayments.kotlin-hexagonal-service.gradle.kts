import dev.detekt.gradle.plugin.getSupportedKotlinVersion

// A hexagonal service written in Kotlin, with jOOQ for data access (ADR 7).
plugins {
	id("ledgerpayments.hexagonal-service")
	kotlin("jvm")
	kotlin("plugin.spring")
	id("dev.detekt")
	id("org.jetbrains.kotlinx.kover")
	id("org.jlleitschuh.gradle.ktlint")
}

dependencies {
	implementation("org.jetbrains.kotlin:kotlin-reflect")
	implementation("org.springframework.boot:spring-boot-starter-jooq")
	implementation("tools.jackson.module:jackson-module-kotlin")
	testImplementation("org.springframework.boot:spring-boot-starter-jooq-test")
}

// detekt and ktlint each run on the Kotlin compiler they were built with, not on the version that Spring Boot manages.
configurations.matching { it.name == "detekt" }.configureEach {
	useKotlin(getSupportedKotlinVersion())
}
configurations.matching { it.name == "ktlint" }.configureEach {
	useKotlin("2.2.21")
}

fun Configuration.useKotlin(version: String) {
	resolutionStrategy.eachDependency {
		if (requested.group == "org.jetbrains.kotlin") {
			useVersion(version)
		}
	}
}

ktlint {
	version = "1.8.0"
}

detekt {
	buildUponDefaultConfig = true
}

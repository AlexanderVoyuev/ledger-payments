plugins {
	id("ledgerpayments.hexagonal-service")
}

description = "Accounts, journal, postings and balances"

/** Lets a test move the clock of Keycloak. From Keycloak's own tests, in the version of the container. */
val keycloakTestExtension = configurations.create("keycloakTestExtension") {
	isTransitive = false
}

dependencies {
	keycloakTestExtension("org.keycloak.testframework:keycloak-test-framework-remote-providers:26.8.4")
	implementation("org.springframework.boot:spring-boot-starter-data-jpa")
	implementation("org.springframework.boot:spring-boot-starter-kafka")
	implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
	testImplementation(project(":events-contract"))
	testImplementation("com.networknt:json-schema-validator:3.0.9")
	testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
	testImplementation("org.springframework.boot:spring-boot-starter-kafka-test")
	testImplementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server-test")
	testImplementation("org.testcontainers:testcontainers-kafka")
}

tasks.test {
	// SignInIT runs against this setup, so a change to it must run the tests again.
	inputs.dir("../keycloak").withPathSensitivity(PathSensitivity.RELATIVE)
	inputs.files(keycloakTestExtension).withPathSensitivity(PathSensitivity.NONE)
	val extension: FileCollection = keycloakTestExtension
	jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Dkeycloak.test-extension=${extension.singleFile}") })
}

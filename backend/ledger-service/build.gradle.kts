plugins {
	id("ledgerpayments.hexagonal-service")
}

description = "Accounts, journal, postings and balances"

dependencies {
	implementation("org.springframework.boot:spring-boot-starter-kafka")
	implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
	testImplementation(project(":events-contract"))
	testImplementation("com.networknt:json-schema-validator:3.0.9")
	testImplementation("org.springframework.boot:spring-boot-starter-kafka-test")
	testImplementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server-test")
	testImplementation("org.testcontainers:testcontainers-kafka")
}

tasks.test {
	// SignInIT runs against this setup, so a change to it must run the tests again.
	inputs.file("../keycloak/ledger-payments-realm.json").withPathSensitivity(PathSensitivity.NONE)
}
